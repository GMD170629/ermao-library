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
    weak var reader: IosReflowableReaderSession?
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

    init(reader: IosReflowableReaderSession, edition: String, title: String, bookID: String,
         author: String?, storage: IosReaderNoteStorage, port: ErmaoShared.ReaderNoteSyncPort?) {
        self.reader = reader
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
        renderNotes()
        synchronize()
    }

    func close() {
        sync?.cancel()
        scan?.cancel()
        focusTask?.cancel()
        selectionTask?.cancel()
        feedbackTask?.cancel()
        reader = nil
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
        if !(await preview(item.value)) { edit(id) }
    }

    private func refresh(render: Bool = true) {
        state = notebook.state
        syncFailed = notebook.syncFailed
        storageFailed = notebook.storageFailed
        if render { renderNotes() }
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
        refresh(render: false)
    }

    func clearHistory() {
        _ = notebook.clearHistory()
        refresh(render: false)
    }

    func search(_ next: IosReaderQuery, immediate: Bool = false) {
        scan?.cancel()
        query = next
        selected = nil
        hits = []
        phase = next.text.isEmpty ? .idle : .searching
        renderResults()
        guard !next.text.isEmpty, let reader, let navigator else { return }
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
        guard hits.indices.contains(index), let reader else { return false }
        let hit = hits[index]
        guard await reader.previewText(hit.locator), hits.indices.contains(index),
              hits[index].locator == hit.locator else { return false }
        selected = index
        editor = nil
        reader.objectWillChange.send()
        remember()
        renderResults()
        hideControls()
        return true
    }

    func preview(_ note: ErmaoShared.ReaderAnnotation) async -> Bool {
        guard let target = locate(note), let reader, await reader.previewText(target) else { return false }
        focus(target)
        hideControls()
        return true
    }

    func openSearch(_ quote: String? = nil) {
        if let quote { search(IosReaderQuery(keyword: quote), immediate: true) }
        reader?.activeControlPanel = .search
    }

    func hideControls() {
        reader?.activeControlPanel = nil
        reader?.controlsVisible = false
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

    private func renderNotes() {
        counts = Dictionary(grouping: state.notes, by: { $0.value.chapter }).mapValues { $0.count }
        reader?.objectWillChange.send()
        let marks = state.notes.compactMap { note -> ReadiumNavigator.Decoration? in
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
        let matches = displayResults || selected != nil ? hits : []
        navigator?.apply(decorations: matches.map {
            ReadiumNavigator.Decoration(id: "hit-\($0.id)", locator: $0.locator, style: .highlight(tint: .systemYellow))
        }, in: "reader-search")
        let active = selected.flatMap { hits.indices.contains($0) ? hits[$0] : nil }
        navigator?.apply(decorations: active.map {
            [ReadiumNavigator.Decoration(id: "active", locator: $0.locator, style: .highlight(tint: .systemOrange, isActive: true))]
        } ?? [], in: "reader-search-current")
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
