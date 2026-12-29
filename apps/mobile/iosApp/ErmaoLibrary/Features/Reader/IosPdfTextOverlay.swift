import SwiftUI
import UIKit
@preconcurrency import ErmaoShared

struct IosPdfMark {
    let boxes: [ReaderPdfBox]
    let color: UIColor
    var style = "highlight"
    var noteID: String?

    func contains(_ point: ReaderPdfPoint) -> Bool {
        boxes.contains { $0.left <= point.x && point.x <= $0.right && $0.top <= point.y && point.y <= $0.bottom }
    }
}

extension IosPdfPageLayout {
    /// Map from the uncropped physical page to the image, whose parent clips the
    /// crop. UIScrollView applies the same pan and zoom to the image and its marks.
    func imagePoint(_ x: Double, _ y: Double) -> CGPoint {
        let p = ReaderPdfPoint(x: x, y: y).rotate(degrees: rotation)
        return CGPoint(x: p.x * imageFrame.width, y: p.y * imageFrame.height)
    }
}

@MainActor
final class IosPdfMarkedImageView: UIImageView {
    private let ink = CALayer()

    func drawMarks(_ marks: [IosPdfMark], layout: IosPdfPageLayout) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        defer { CATransaction.commit() }
        ink.sublayers = nil
        guard !marks.isEmpty else { return }
        if ink.superlayer == nil { layer.addSublayer(ink) }
        ink.frame = bounds
        for mark in marks {
            let path = CGMutablePath()
            for box in mark.boxes {
                let a = layout.imagePoint(box.left, box.top)
                let b = layout.imagePoint(box.right, box.bottom)
                if mark.style == "highlight" {
                    path.addRect(CGRect(x: min(a.x, b.x), y: min(a.y, b.y),
                                        width: abs(a.x - b.x), height: abs(a.y - b.y)))
                    continue
                }
                let baseline = mark.style == "strike" ? (box.top + box.bottom) / 2 : box.bottom
                let from = layout.imagePoint(box.left, baseline)
                let to = layout.imagePoint(box.right, baseline)
                path.move(to: from)
                if mark.style == "wavy" {
                    let distance = hypot(to.x - from.x, to.y - from.y)
                    guard distance > 0 else { continue }
                    let dx = (to.x - from.x) / distance, dy = (to.y - from.y) / distance
                    var x: CGFloat = 0, rise: CGFloat = 2
                    while x < distance {
                        let next = min(x + 4, distance), mid = (x + next) / 2
                        path.addQuadCurve(to: CGPoint(x: from.x + dx * next, y: from.y + dy * next),
                                          control: CGPoint(x: from.x + dx * mid - dy * rise, y: from.y + dy * mid + dx * rise))
                        rise = -rise
                        x = next
                    }
                } else {
                    path.addLine(to: to)
                }
            }
            let shape = CAShapeLayer()
            shape.path = path
            shape.fillColor = mark.style == "highlight" ? mark.color.withAlphaComponent(0.38).cgColor : nil
            shape.strokeColor = mark.style == "highlight" ? nil : mark.color.cgColor
            shape.lineWidth = 1.5
            ink.addSublayer(shape)
        }
    }
}

struct IosPdfSelection {
    let page: Int
    let passage: ReaderPdfPassage
}

struct IosPdfTextSheet: Identifiable {
    let id = UUID()
    let page: Int
    var quote: String?
}

struct IosPdfTextDrag {
    let page: Int
    let start: ReaderPdfPoint
    var end: ReaderPdfPoint
    var loaded: ReaderPdfTextPage?
    var ended = false
}

extension IosPdfReaderSession {
    func interruptReading() {
        pause()
        speech?.stop()
        textTask?.cancel()
        textDrag = nil
        selectedText = nil
        if !focusMarks.isEmpty { focusMarks = [:]; redrawMarks() }
        if textTools?.selected != nil { textTools?.endPreview() }
    }

    func textPress(_ state: UIGestureRecognizer.State, page: Int, point: ReaderPdfPoint) {
        switch state {
        case .began:
            guard let navigator, phase == .reading else { return }
            interruptReading()
            controlsVisible = false
            textDrag = IosPdfTextDrag(page: page, start: point, end: point)
            textTask = Task { [weak self] in
                do {
                    let loaded = try await navigator.textPage(page)
                    guard let self, !Task.isCancelled, self.navigator === navigator else { return }
                    textDrag?.loaded = loaded
                    updateDrag()
                } catch {
                    if !Task.isCancelled { self?.textTools?.feedback(String(localized: "reader.pdf.text.failed")) }
                }
            }
        case .changed, .ended:
            guard textDrag?.page == page else { return }
            textDrag?.end = point
            textDrag?.ended = state == .ended
            updateDrag()
        default: interruptReading()
        }
    }

    private func updateDrag() {
        guard let drag = textDrag, let loaded = drag.loaded else { return }
        defer { if drag.ended { textDrag = nil } }
        guard let passage = loaded.select(start: drag.start, end: drag.end) else {
            focusMarks = [:]
            redrawMarks()
            if drag.ended {
                let empty = loaded.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                textTools?.feedback(empty ? String(localized: "reader.pdf.text.empty") : String(localized: "reader.pdf.text.miss"))
            }
            return
        }
        focusNote(passage.boxes, page: drag.page)
        if drag.ended { selectedText = IosPdfSelection(page: drag.page, passage: passage) }
    }

    func boxes(for note: ReaderAnnotation) -> [ReaderPdfBox] {
        guard let textEdition else { return [] }
        return PublicKt.pdfTextBoxes(anchor: note.anchor, edition: textEdition, pageCount: Int32(canonicalPageCount),
                                     expectedQuote: note.quote)
    }

    func renderNotes(_ notes: [ReaderNote]) {
        noteMarks = [:]
        for note in notes {
            let boxes = boxes(for: note.value)
            guard !boxes.isEmpty else { continue }
            let color = UIColor(Color(hex: ReaderMarks.shared.tint(color: note.value.color)))
            noteMarks[Int(note.value.anchor.spine), default: []].append(
                IosPdfMark(boxes: boxes, color: color, style: note.value.style, noteID: note.id)
            )
        }
        redrawMarks()
    }

    func renderMatches(_ hits: [IosReaderHit], selected: Int?) {
        searchMarks = [:]
        for hit in hits {
            guard case .pdf(let page, let passage) = hit.target else { continue }
            searchMarks[page, default: []].append(
                IosPdfMark(boxes: passage.boxes, color: selected == hit.id ? .systemOrange : .systemYellow)
            )
        }
        redrawMarks()
    }

    func focusNote(_ boxes: [ReaderPdfBox], page: Int, noteID: String? = nil) {
        focusMarks = boxes.isEmpty ? [:] : [page: [IosPdfMark(boxes: boxes, color: .systemBlue, noteID: noteID)]]
        redrawMarks()
    }

    private func redrawMarks() {
        // A remote edit can invalidate a previously focused note while this
        // page stays open. Selection and speech have no saved note identity.
        if let (page, marks) = focusMarks.first, let focus = marks.first, let id = focus.noteID,
           noteMarks[page]?.contains(where: { $0.noteID == id && $0.boxes == focus.boxes }) != true {
            focusMarks.removeAll()
        }
        navigator?.marks = noteMarks.merging(searchMarks, uniquingKeysWith: +).merging(focusMarks, uniquingKeysWith: +)
    }

    func previewText(page: Int, boxes: [ReaderPdfBox]) async -> Bool {
        guard let first = boxes.first, await goToPage(page, rememberOrigin: true), !Task.isCancelled else { return false }
        navigator?.restoreFocus(CGPoint(x: first.left + first.width / 2, y: first.top + first.height / 2))
        return true
    }

    func annotate(_ selection: IosPdfSelection, edit: Bool) {
        guard let textTools, let textEdition else {
            textTools?.feedback(String(localized: "reader.pdf.text.version"))
            return
        }
        let passage = selection.passage
        let anchor = PublicKt.pdfTextAnchor(edition: textEdition, pageIndex: Int32(selection.page), passage: passage)
        guard let draft = ReaderMarks.shared.draft(
            edition: textEdition, spine: Int32(selection.page), offset: passage.start, locatorJson: anchor.locatorJson,
            quote: passage.quote, chapter: Self.pageNumber(selection.page), now: IosReaderTextTools.now
        ) else {
            textTools.feedback(String(localized: "reader.notes.not_saved"))
            return
        }
        interruptReading()
        let id = ReaderMarks.shared.doNewId()
        if edit || !textTools.save(id, draft) {
            textTools.editor = IosReaderDraft(value: draft)
        } else {
            quickActionFeedback.presentQuickAction(
                message: String(localized: "reader.notes.marked"), id: "edit",
                title: "reader.notes.edit_action", systemImage: "pencil"
            ) { [weak textTools] in textTools?.edit(id) }
        }
    }
}
