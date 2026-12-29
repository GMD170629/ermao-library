import CryptoKit
import Foundation
@preconcurrency import ErmaoShared

struct IosReaderBookmarkRecord: Codable, Equatable, Identifiable, Sendable {
    let id: String
    let positionDocument: String
    let label: String
    let createdAt: String
    var pdfPageIndex: Int?
    private(set) var comicPageIndex: Int?
    private(set) var comicName: String?

    private enum CodingKeys: String, CodingKey {
        case id, positionDocument, label, createdAt
    }

    init(_ bookmark: ErmaoShared.ReaderBookmark) {
        id = bookmark.id
        positionDocument = ErmaoShared.PublicKt.createReaderPositionReportJson().encode(position: bookmark.position)
        label = bookmark.label
        createdAt = bookmark.createdAt
        comicName = bookmark.comicName
        comicPageIndex = bookmark.comicPage.map { Int($0.pageIndex) }
    }

    func shared() throws -> ErmaoShared.ReaderBookmark {
        let position = try ErmaoShared.PublicKt.createReaderPositionReportJson().decode(payload: positionDocument)
        guard !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !createdAt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              label.utf16.count <= 500 else {
            throw IosReaderFailure(code: .persistenceFailed)
        }
        return ErmaoShared.ReaderBookmark(
            id: id, position: position, label: label, createdAt: createdAt, comicPage: nil
        )
    }

    var displayLabel: String {
        if let comicName { return comicName }
        guard let comicPageIndex else { return label }
        return String(format: String(localized: "reader.comic.page.format"), locale: .current, comicPageIndex + 1)
    }

    var percent: Double {
        (try? ErmaoShared.PublicKt.createReaderPositionReportJson()
            .decode(payload: positionDocument))?.presentation.displayPercent ?? 0
    }
}

private struct IosReaderBookmarkState: Codable {
    var bookmarks: [IosReaderBookmarkRecord] = []
    var pending: [IosReaderBookmarkRecord]?
    var pendingIds: [String]?

    private struct Item: Decodable {
        let record: IosReaderBookmarkRecord?
        init(from decoder: Decoder) throws { record = try? IosReaderBookmarkRecord(from: decoder) }
    }

    init(bookmarks: [IosReaderBookmarkRecord], pending: [IosReaderBookmarkRecord]?, pendingIds: [String]?) {
        self.bookmarks = bookmarks
        self.pending = pending
        self.pendingIds = pendingIds
    }

    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        let items = try values.decode([Item].self, forKey: .bookmarks)
        bookmarks = items.compactMap(\.record)
        if bookmarks.count == items.count {
            pending = try? values.decode([IosReaderBookmarkRecord].self, forKey: .pending)
            pendingIds = try? values.decode([String].self, forKey: .pendingIds)
        }
    }
}

final class IosReaderBookmarkStore: ErmaoShared.ReaderBookmarkStore, @unchecked Sendable {
    private let defaults: UserDefaults
    private let key: String
    let notes: IosReaderNoteStorage

    static func accountPrefix(_ server: String, _ user: String) -> String {
        let digest = SHA256.hash(data: Data("\(server)\0\(user)".utf8)).map { String(format: "%02x", $0) }.joined()
        return "reader.bookmarks.v5.\(digest)."
    }

    init(
        serverIdentity: String,
        userID: String,
        resourceID: String,
        pdfEdition: String? = nil,
        authorizationVersion: Int64 = 0,
        defaults: UserDefaults = .standard
    ) {
        self.defaults = defaults
        let prefix = Self.accountPrefix(serverIdentity, userID)
        if let pdfEdition {
            // A resource-only queue cannot identify the PDF edition that its deletions belong to.
            key = prefix + "pdf." + pdfEdition
        } else {
            let resourceDigest = SHA256.hash(data: Data(resourceID.utf8)).map { String(format: "%02x", $0) }.joined()
            key = prefix + resourceDigest
        }
        notes = IosReaderNoteStorage(serverIdentity: serverIdentity, userID: userID,
                                     authorizationVersion: authorizationVersion, defaults: defaults)
    }

    func visited(edition: String) -> Set<String> {
        Set(defaults.stringArray(forKey: key + ".visits." + edition) ?? [])
    }

    func saveVisited(_ ids: Set<String>, edition: String) {
        defaults.set(Array(ids), forKey: key + ".visits." + edition)
    }

    func load() -> ErmaoShared.ReaderBookmarkSnapshot? {
        guard let data = defaults.data(forKey: key) else {
            return ErmaoShared.ReaderBookmarkSnapshot(bookmarks: [], pendingIds: [])
        }
        guard let state = try? JSONDecoder().decode(IosReaderBookmarkState.self, from: data) else { return nil }
        let entries = state.bookmarks.compactMap { try? $0.shared() }
        if entries.count != state.bookmarks.count {
            return ErmaoShared.ReaderBookmarkSnapshot(bookmarks: entries, pendingIds: [])
        }
        // Old versions stored a full pending list, including [] after removing the last item.
        return ErmaoShared.ReaderBookmarkSnapshot(
            bookmarks: entries, pendingIds: state.pending == nil ? (state.pendingIds ?? []) : nil
        )
    }

    func save(snapshot: ErmaoShared.ReaderBookmarkSnapshot) -> Bool {
        if snapshot.bookmarks.isEmpty && !snapshot.hasPending {
            defaults.removeObject(forKey: key)
            return defaults.object(forKey: key) == nil
        }
        let records = snapshot.bookmarks.map(IosReaderBookmarkRecord.init)
        let state = IosReaderBookmarkState(
            bookmarks: records, pending: snapshot.pendingIds == nil ? records : nil,
            pendingIds: snapshot.pendingIds
        )
        guard let data = try? JSONEncoder().encode(state) else { return false }
        defaults.set(data, forKey: key)
        return defaults.data(forKey: key) == data
    }

    static func clearNamespace(
        serverIdentity: String,
        userID: String,
        defaults: UserDefaults = .standard
    ) {
        let prefix = accountPrefix(serverIdentity, userID)
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix(prefix) {
            defaults.removeObject(forKey: key)
        }
    }
}

@MainActor
private final class IosReaderBookmarkEvents: @preconcurrency ErmaoShared.ReaderBookmarkObserver {
    weak var owner: IosReaderBookmarks?

    func bookmarksChanged(snapshot: ErmaoShared.ReaderBookmarkSnapshot) {
        owner?.update(snapshot)
    }

    func bookmarkStorageFailed() {
        owner?.storageFailed?()
    }
}

/// The shared session owns edits and synchronization. Swift only binds the view and SDK locator.
@MainActor
final class IosReaderBookmarks {
    private let session: ErmaoShared.ReaderBookmarkSession?
    private let resolvePdfPage: ((ErmaoShared.ReaderPositionReport) -> KotlinInt?)?
    private(set) var records: [IosReaderBookmarkRecord] = []
    private(set) var pending = false
    var changed: (() -> Void)?
    var storageFailed: (() -> Void)?

    init(
        store: IosReaderBookmarkStore?,
        port: ErmaoShared.ReaderBookmarkSyncPort?,
        target: ErmaoShared.ReaderBookmarkSyncTarget?,
        resolvePdfPage: ((ErmaoShared.ReaderPositionReport) -> KotlinInt?)? = nil,
        resolveComicPage: ((ErmaoShared.ReaderPositionReport) -> ErmaoShared.ComicPageReference?)? = nil
    ) {
        self.resolvePdfPage = resolvePdfPage
        let observer = IosReaderBookmarkEvents()
        session = store.map {
            if let resolvePdfPage {
                return ErmaoShared.PublicKt.createReaderPdfBookmarkSession(
                    store: $0, port: port, target: target, resolvePdfPage: resolvePdfPage, observer: observer
                )
            }
            return ErmaoShared.PublicKt.createReaderBookmarkSession(
                store: $0, port: port, target: target, resolveComicPage: resolveComicPage, observer: observer
            )
        }
        observer.owner = self
    }

    fileprivate func update(_ state: ErmaoShared.ReaderBookmarkSnapshot) {
        changed?()
        records = state.bookmarks.map {
            var record = IosReaderBookmarkRecord($0)
            record.pdfPageIndex = resolvePdfPage?($0.position)?.intValue
            return record
        }
        pending = state.hasPending
    }

    func start() {
        session?.load()
        session?.start()
    }

    func refresh() { session?.refresh() }
    func close() { session?.close() }

    func toggle(
        id: String, position: ErmaoShared.ReaderPositionReport, label: String,
        feedback: OperationFeedbackPresenter? = nil
    ) {
        guard session?.toggle(
            id: id, position: position, label: label, createdAt: ISO8601DateFormatter().string(from: Date())
        ) == true else { storageFailed?(); return }
        if let feedback { offerUndo(feedback, added: bookmark(id: id) != nil) }
    }

    func pdfBookmarkAt(_ position: ErmaoShared.ReaderPositionReport) -> ErmaoShared.ReaderBookmark? {
        session?.pdfBookmarkAt(position: position)
    }

    func rename(id: String, name: String) -> Bool { session?.rename(id: id, name: name) == true }

    func remove(id: String, feedback: OperationFeedbackPresenter? = nil) {
        guard session?.remove(id: id) == true else { return }
        if let feedback { offerUndo(feedback, added: false) }
    }

    private func offerUndo(_ feedback: OperationFeedbackPresenter, added: Bool) {
        let message = added ? String(localized: "reader.bookmark.added") : String(localized: "reader.bookmark.removed")
        feedback.presentQuickAction(
            message: message, id: "undo", title: "common.undo", systemImage: "arrow.uturn.backward"
        ) { [weak self] in self?.undo() }
    }

    var canUndo: Bool { session?.undoId != nil }
    func undo() {
        guard let id = session?.undoId else { return }
        _ = session?.undo(id: id)
    }

    func bookmark(id: String) -> ErmaoShared.ReaderBookmark? { session?.bookmark(id: id) }
}
