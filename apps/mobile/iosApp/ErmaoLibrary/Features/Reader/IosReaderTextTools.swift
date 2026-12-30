import Combine
import Foundation
import SwiftUI
import UIKit
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared

final class IosReaderNoteStorage: NSObject, ErmaoShared.ReaderNoteStorage, @unchecked Sendable {
    private let defaults: UserDefaults
    private let prefix: String

    init(serverIdentity: String, userID: String, authorizationVersion: Int64, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        prefix = IosReaderBookmarkStore.accountPrefix(serverIdentity, userID) + "notes.\(authorizationVersion)."
    }

    func read(resourceId: String) -> String? { defaults.string(forKey: prefix + resourceId) }

    func save(resourceId: String, payload: String) -> Bool {
        defaults.set(payload, forKey: prefix + resourceId)
        return read(resourceId: resourceId) == payload
    }

    func all() -> [String] {
        defaults.dictionaryRepresentation().compactMap { key, value in key.hasPrefix(prefix) ? value as? String : nil }
    }
}

enum IosReaderExcerptAction { case mark, write, search, image }

struct IosReaderDraft: Identifiable {
    let id = UUID()
    var noteID: String?
    let value: ErmaoShared.ReaderAnnotation
}

struct IosReaderQuote: Identifiable {
    let id = UUID()
    let quote: String
    let title: String
    let author: String
}

@MainActor
protocol IosReaderTextHost: IosReaderControlSession {
    var resourceID: String { get }
    var textTools: IosReaderTextTools? { get }
    var quickActionFeedback: OperationFeedbackPresenter { get }
}

extension IosReaderTextHost {
    func renameBookmark(id: String, label: String) -> Bool {
        quickActionFeedback.clear()
        return bookmarkOwner?.rename(id: id, name: label) == true
    }
}

extension IosReflowableReaderSession: IosReaderTextHost {}
extension IosPdfReaderSession: IosReaderTextHost {}

@MainActor
final class IosReaderTextTools: ObservableObject {
    @Published private(set) var state: ErmaoShared.ReaderNotebookState
    @Published var editor: IosReaderDraft?
    @Published var picture: IosReaderQuote?
    @Published var message: String?
    @Published private(set) var query = IosReaderQuery()
    @Published private(set) var hits: [IosReaderHit] = []
    @Published private(set) var selected: Int?
    @Published private(set) var phase = IosReaderSearchPhase.idle
    @Published private(set) var syncFailed = false
    @Published private(set) var storageFailed = false
    let canSync: Bool
    let edition: String
    let author: String?
    private weak var host: (any IosReaderTextHost)?
    private var reader: IosReflowableReaderSession? { host as? IosReflowableReaderSession }
    var pdf: IosPdfReaderSession? { host as? IosPdfReaderSession }
    @Published private(set) var limited = false
    @Published private(set) var noText = false
    private let notebook: ErmaoShared.ReaderNotebook
    private var scan: Task<Void, Never>?
    private var sync: Task<Void, Never>?
    private var focusTask: Task<Void, Never>?
    private var selectionTask: Task<Void, Never>?
    private var feedbackTask: Task<Void, Never>?
    private var displayResults = false
    private var syncRequested = false
    private var pullRequested = false
    private(set) var counts: [String: Int] = [:]
    private var navigator: EPUBNavigatorViewController? { reader?.navigator }

    init(reader: any IosReaderTextHost, edition: String, title: String, bookID: String,
         author: String?, storage: IosReaderNoteStorage, port: ErmaoShared.ReaderNoteSyncPort?) {
        self.host = reader
        self.edition = edition
        self.author = author
        let book = ErmaoShared.ReaderNotebook(storage: storage, port: port, resourceId: reader.resourceID, bookId: bookID, title: title)
        notebook = book
        state = book.state
        storageFailed = book.storageFailed
        canSync = port != nil
    }

    func bind() {
        navigator?.observeDecorationInteractions(inGroup: "reader-notes") { [weak self] event in
            let id = event.decoration.id
            Task { @MainActor [weak self] in self?.edit(id) }
        }
        renderNotes(state.notes)
        synchronize()
    }

    func close() {
        sync?.cancel()
        scan?.cancel()
        focusTask?.cancel()
        selectionTask?.cancel()
        feedbackTask?.cancel()
        host = nil
    }

    func retryIfNeeded() {
        if sync == nil && (syncFailed || state.needsSync) { synchronize() }
    }

    func synchronize(pull: Bool = true) {
        guard canSync, pull || state.needsSync else { return }
        syncRequested = true
        pullRequested = pullRequested || pull
        guard sync == nil else { return }
        sync = Task { [weak self] in
            guard let self else { return }
            defer { sync = nil }
            while syncRequested, !Task.isCancelled {
                syncRequested = false
                let read = pullRequested
                pullRequested = false
                do { _ = try await notebook.synchronize(pull: read) }
                catch is CancellationError { return }
                catch { if !Task.isCancelled { syncFailed = true }; return }
                guard !Task.isCancelled else { return }
                refresh()
            }
        }
    }

    func openNote(_ id: String) async {
        if !state.notes.contains(where: { $0.id == id }) { await sync?.value }
        guard !Task.isCancelled else { return }
        guard let item = state.notes.first(where: { $0.id == id }) else {
            feedback(String(localized: "reader.notes.unknown_note"))
            return
        }
        if !(await preview(item.value, id: id)) { edit(id) }
    }

    private func refresh() {
        let previous = state
        state = notebook.state
        syncFailed = notebook.syncFailed
        storageFailed = notebook.storageFailed
        guard previous !== state else { return }
        let notes = state.notes
        // Readium cancels the pending draw for a group on every submission, even
        // when the next diff is empty. A sync receipt or comment edit must leave
        // the original draw in flight.
        guard !previous.notes.elementsEqual(notes, by: { old, new in
            old.id == new.id && old.value.anchor == new.value.anchor && old.value.quote == new.value.quote &&
                old.value.chapter == new.value.chapter && old.value.style == new.value.style && old.value.color == new.value.color
        }) else { return }
        renderNotes(notes)
    }

    private func changed(_ ok: Bool) -> Bool {
        refresh()
        if ok { synchronize(pull: false) }
        else { feedback(String(localized: "reader.notes.not_saved")) }
        return ok
    }

    func save(_ id: String, _ value: ErmaoShared.ReaderAnnotation) -> Bool {
        changed(notebook.save(id: id, value: value))
    }

    func remove(_ ids: [String]) -> Bool { changed(notebook.remove(ids: ids)) }

    func resolve(_ id: String, keep: Bool) { _ = changed(notebook.resolve(id: id, keep: keep)) }


    func edit(_ id: String) {
        guard let note = state.notes.first(where: { $0.id == id }) else { return }
        message = nil
        editor = IosReaderDraft(noteID: id, value: note.value)
    }

    func feedback(_ text: String) {
        message = text
        UIAccessibility.post(notification: .announcement, argument: text)
        feedbackTask?.cancel()
        feedbackTask = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(3)) } catch { return }
            self?.message = nil
        }
    }

    private func remember() {
        guard !query.text.isEmpty, state.history.first != query.text else { return }
        _ = notebook.remember(keyword: query.text)
        refresh()
    }

    func clearHistory() {
        _ = notebook.clearHistory()
        refresh()
    }

    func search(_ next: IosReaderQuery, immediate: Bool = false) {
        scan?.cancel()
        query = next
        selected = nil
        hits = []
        noText = false
        limited = false
        // A PDF query can materialize remote pages. Only an explicit search
        // submits the keyword, never a partially composed keyboard edit.
        phase = next.text.isEmpty || (pdf != nil && !immediate) ? .idle : .searching
        renderResults()
        guard phase == .searching else { return }
        if let pdf, let navigator = pdf.navigator {
            remember()
            let pages = next.chapterOnly ? pdf.pageIndex..<(pdf.pageIndex + 1) : 0..<pdf.canonicalPageCount
            scan = Task { [weak self] in
                let limit = Int(ReaderNavigationPolicy.shared.PDF_TEXT_MAX_HITS)
                var hasText = false
                do {
                    for index in pages {
                        let page = try await navigator.textPage(index)
                        guard let self, !Task.isCancelled else { return }
                        if !page.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { hasText = true }
                        let matches = page.search(keyword: next.text, caseSensitive: next.matchCase, exact: next.exact)
                        let items = matches.prefix(limit - hits.count).enumerated().map { offset, passage in
                            IosReaderHit(id: hits.count + offset, beginsChapter: offset == 0,
                                         chapter: IosPdfReaderSession.pageNumber(index), target: .pdf(index, passage))
                        }
                        if !items.isEmpty { hits.append(contentsOf: items) }
                        if hits.count >= limit { limited = true; break }
                    }
                    try Task.checkCancellation()
                    self?.noText = !hasText
                    self?.phase = .complete
                } catch {
                    if !Task.isCancelled { self?.phase = .failed }
                }
            }
            return
        }
        guard let reader, let navigator else { return }
        if immediate { remember() }
        let search = IosReaderBookSearch(publication: navigator.publication, contents: reader.tableOfContents,
                                         current: navigator.currentLocation, chapterID: reader.currentNavigationEntryID)
        scan = Task { [weak self] in
            do {
                if !immediate { try await Task.sleep(for: .milliseconds(280)) }
                try await search.scan(next) { [weak self] batch in
                    guard let self, !Task.isCancelled else { return }
                    hits.append(contentsOf: batch)
                    renderResults()
                }
                try Task.checkCancellation()
                self?.phase = .complete
            } catch {
                if !Task.isCancelled { self?.phase = .failed }
            }
        }
    }

    func cancelSearch() {
        scan?.cancel()
        if phase == .searching { phase = .cancelled }
    }

    func showResults(_ visible: Bool) {
        displayResults = visible
        renderResults()
    }

    func endPreview() {
        selected = nil
        showResults(false)
    }

    func previewResult(_ index: Int) async -> Bool {
        guard hits.indices.contains(index) else { return false }
        let hit = hits[index]
        switch hit.target {
        case .book(let locator):
            guard await reader?.previewText(locator) == true else { return false }
        case .pdf(let page, let passage):
            guard await pdf?.previewText(page: page, boxes: passage.boxes) == true else { return false }
        }
        guard hits.indices.contains(index), hits[index].target == hit.target else { return false }
        selected = index
        editor = nil
        reader?.objectWillChange.send()
        remember()
        renderResults()
        hideControls()
        return true
    }

    func preview(_ note: ErmaoShared.ReaderAnnotation, id: String) async -> Bool {
        if let pdf {
            let boxes = pdf.boxes(for: note)
            guard await pdf.previewText(page: Int(note.anchor.spine), boxes: boxes) else { return false }
            endPreview()
            pdf.focusNote(boxes, page: Int(note.anchor.spine), noteID: id)
            hideControls()
            return true
        }
        guard let target = locate(note), let reader, await reader.previewText(target) else { return false }
        focus(target)
        hideControls()
        return true
    }

    func openSearch(_ quote: String? = nil) {
        if let quote { search(IosReaderQuery(keyword: quote), immediate: true) }
        host?.activeControlPanel = .search
    }

    func hideControls() {
        host?.activeControlPanel = nil
        host?.controlsVisible = false
    }

    private func locate(_ note: ErmaoShared.ReaderAnnotation) -> Locator? {
        guard note.anchor.edition == edition, let publication = navigator?.publication,
              var original = try? Locator(jsonString: note.anchor.locatorJson) else { return nil }
        let native = publication.readingOrder.firstIndexWithHREF(original.href.removingFragment())
        let index = native ?? Int(note.anchor.spine)
        guard publication.readingOrder.indices.contains(index) else { return nil }
        let link = publication.readingOrder[index]
        if native == nil { original.locations = .init(progression: original.locations.progression) }
        original.href = link.url()
        original.mediaType = link.mediaType ?? original.mediaType
        original.text.highlight = note.quote
        return original
    }

    private func renderNotes(_ notes: [ReaderNote]) {
        counts = Dictionary(grouping: notes, by: { $0.value.chapter }).mapValues { $0.count }
        if let pdf { pdf.renderNotes(notes); return }
        reader?.objectWillChange.send()
        let marks = notes.compactMap { note -> ReadiumNavigator.Decoration? in
            guard let locator = locate(note.value) else { return nil }
            let hex = ReaderMarks.shared.tint(color: note.value.color)
            let tint = UIColor(SwiftUI.Color(hex: hex))
            let style: ReadiumNavigator.Decoration.Style
            switch note.value.style {
            case "underline": style = .underline(tint: tint)
            case "wavy": style = .init(id: "reader-wavy", config: hex)
            case "strike": style = .init(id: "reader-strike", config: hex)
            default: style = .highlight(tint: tint)
            }
            return ReadiumNavigator.Decoration(id: note.id, locator: locator, style: style)
        }
        navigator?.apply(decorations: marks, in: "reader-notes")
    }

    private func renderResults() {
        if let pdf {
            pdf.renderMatches(selected == nil ? [] : hits, selected: selected)
            return
        }
        let matches = displayResults || selected != nil ? hits : []
        navigator?.apply(decorations: matches.compactMap { hit in
            guard case let .book(locator) = hit.target else { return nil }
            return ReadiumNavigator.Decoration(id: "hit-\(hit.id)", locator: locator, style: .highlight(tint: .systemYellow))
        }, in: "reader-search")
        let active = selected.flatMap { hits.indices.contains($0) ? hits[$0] : nil }
        let current: [ReadiumNavigator.Decoration]
        if case .book(let locator) = active?.target {
            current = [ReadiumNavigator.Decoration(id: "active", locator: locator, style: .highlight(tint: .systemOrange, isActive: true))]
        } else { current = [] }
        navigator?.apply(decorations: current, in: "reader-search-current")
    }

    func focus(_ locator: Locator) {
        endPreview()
        focusTask?.cancel()
        navigator?.apply(decorations: [ReadiumNavigator.Decoration(id: "focus", locator: locator, style: .init(id: "reader-focus"))],
                         in: "reader-focus")
        focusTask = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(2200)) } catch { return }
            self?.navigator?.apply(decorations: [], in: "reader-focus")
        }
    }

    func quoted(_ base: Locator, selected: Bool) async -> (Locator, Int32) {
        guard let navigator,
              case let .success(raw) = await navigator.evaluateJavaScript(ReaderDocumentPresentation.shared.textQuoteScript(selected: selected)),
              let capture = raw as? [String: Any], let text = capture["highlight"] as? String, !text.isEmpty,
              let selector = capture["selector"] as? String else { return (base, -1) }
        var locator = base
        locator.locations.fragments = []
        locator.locations.otherLocations = [:]
        locator.locations.cssSelector = selector
        locator.text = .init(after: capture["after"] as? String, before: capture["before"] as? String, highlight: text)
        return (locator, (capture["offset"] as? NSNumber)?.int32Value ?? -1)
    }

    fileprivate func perform(_ action: IosReaderExcerptAction) {
        guard let navigator, let selection = navigator.currentSelection else { return }
        selectionTask?.cancel()
        selectionTask = Task { [weak self, weak navigator] in
            guard let self, let navigator else { return }
            let (locator, offset) = await quoted(selection.locator, selected: true)
            guard !Task.isCancelled, let reader, navigator === self.navigator,
                  let quote = locator.text.highlight, !quote.isEmpty,
                  let spine = navigator.publication.readingOrder.firstIndexWithHREF(locator.href.removingFragment()),
                  let json = try? locator.jsonString() else { return }
            let chapter = reader.currentChapter(for: locator)?.title ?? reader.chapterTitle ?? locator.title ?? ""
            guard let draft = ReaderMarks.shared.draft(edition: edition, spine: Int32(spine), offset: offset,
                                                       locatorJson: json, quote: quote, chapter: chapter, now: Self.now) else { return }
            navigator.clearSelection()
            switch action {
            case .search: openSearch(quote)
            case .write: editor = IosReaderDraft(value: draft)
            case .mark:
                let id = ReaderMarks.shared.doNewId()
                if save(id, draft) {
                    reader.quickActionFeedback.presentQuickAction(
                        message: String(localized: "reader.notes.marked"), id: "edit",
                        title: "reader.notes.edit_action", systemImage: "pencil"
                    ) { [weak self] in self?.edit(id) }
                } else {
                    editor = IosReaderDraft(value: draft)
                }
            case .image: picture = quoteImage(draft)
            }
        }
    }

    static var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    func copy(_ note: ErmaoShared.ReaderAnnotation) {
        UIPasteboard.general.string = note.quote
        feedback(String(localized: "reader.notes.copy_done"))
    }

    func quoteImage(_ note: ErmaoShared.ReaderAnnotation) -> IosReaderQuote {
        IosReaderQuote(
            quote: note.quote,
            title: String(localized: "reader.notes.quote_source").replacingOccurrences(of: "{title}", with: state.title),
            author: author?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        )
    }
}

extension EPUBNavigatorViewController {
    @MainActor
    static var ermaoSelectionActions: [EditingAction] {
        [
            .copy,
            EditingAction(title: String(localized: "reader.notes.mark"), action: #selector(ermaoMark(_:))),
            EditingAction(title: String(localized: "reader.notes.write"), action: #selector(ermaoWrite(_:))),
            EditingAction(title: String(localized: "reader.notes.search_in"), action: #selector(ermaoFind(_:))),
            EditingAction(title: String(localized: "reader.notes.image"), action: #selector(ermaoImage(_:))),
        ]
    }

    private var ermaoTools: IosReaderTextTools? { (delegate as? IosReflowableReaderSession)?.textTools }

    @objc private func ermaoMark(_ sender: Any?) { ermaoTools?.perform(.mark) }
    @objc private func ermaoWrite(_ sender: Any?) { ermaoTools?.perform(.write) }
    @objc private func ermaoFind(_ sender: Any?) { ermaoTools?.perform(.search) }
    @objc private func ermaoImage(_ sender: Any?) { ermaoTools?.perform(.image) }

    static func ermaoTemplates() -> [ReadiumNavigator.Decoration.Style.Id: HTMLDecorationTemplate] {
        var templates = HTMLDecorationTemplate.defaultTemplates()
        templates["reader-focus"] = HTMLDecorationTemplate(
            layout: .boxes, element: "<div style=\"outline:2px solid #459d89!important;border-radius:3px!important\"></div>"
        )
        templates["reader-strike"] = HTMLDecorationTemplate(
            layout: .boxes, element: { mark in
                let tint = mark.style.config?.base as? String ?? "#E4A724"
                return "<div class=\"ermao-strike\" style=\"--mark:\(tint)\"></div>"
            }, stylesheet: """
            .ermao-strike { background:linear-gradient(var(--mark),var(--mark)) center / 100% 2px no-repeat!important }
            .ermao-strike:is([data-writing-mode^="vertical"],[data-writing-mode^="sideways"]) { background-size:2px 100%!important }
            """
        )
        templates["reader-wavy"] = HTMLDecorationTemplate(
            layout: .boxes, element: { mark in
                let tint = mark.style.config?.base as? String ?? "#E4A724"
                return "<div class=\"ermao-wavy\" style=\"--mark:\(tint)\"></div>"
            }, stylesheet: """
            .ermao-wavy { background:radial-gradient(ellipse at 50% 0,transparent 39%,var(--mark) 43% 65%,transparent 69%)
                left bottom / 8px 5px repeat-x!important }
            .ermao-wavy:is([data-writing-mode^="vertical"],[data-writing-mode^="sideways"]) {
                background:radial-gradient(ellipse at 100% 50%,transparent 39%,var(--mark) 43% 65%,transparent 69%)
                    left top / 5px 8px repeat-y!important }
            """
        )
        return templates
    }
}
