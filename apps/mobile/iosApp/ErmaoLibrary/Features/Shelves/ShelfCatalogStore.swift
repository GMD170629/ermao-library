import Foundation
import Combine

enum ShelfCatalogLoadState: Equatable {
    case loading
    case ready(catalog: [ShelfCatalogItem], detail: ShelfCatalogDetail?)
    case failed(ContentClientError)
}

enum ShelfCreationState: Equatable { case idle, saving, failed }

@MainActor
final class ShelfCatalogStore: ObservableObject {
    @Published private(set) var state: ShelfCatalogLoadState = .loading
    @Published var scope: ShelfCatalogScope = .all
    @Published private var queries: [ShelfCatalogScope: String] = [:]
    @Published private(set) var sort: LibrarySort?
    @Published private(set) var viewMode: LibraryViewMode = .grid
    @Published private(set) var status: LibraryReadingStatus?
    @Published private(set) var refreshing = false
    @Published private(set) var replacingBooks = false
    @Published private(set) var loadingMore = false
    @Published private(set) var paginationFailed = false
    @Published private(set) var creation: ShelfCreationState = .idle
    private let context: ContentRequestContext
    private let client: any ShelfCatalogClient
    private let shelfID: String?
    private let preferences: BookDisplayPreferences?
    private let onUnauthorized: @MainActor () -> Void
    private var generation = UUID()
    private var observedMembershipRevision: Int?

    init(context: ContentRequestContext, client: any ShelfCatalogClient, shelfID: String?,
         preferences: BookDisplayPreferences? = nil, onUnauthorized: @escaping @MainActor () -> Void) {
        self.context = context
        self.client = client
        self.shelfID = shelfID
        self.onUnauthorized = onUnauthorized
        self.preferences = preferences
        if let saved = preferences?.read() {
            sort = saved.sort
            viewMode = saved.viewMode
        }
    }

    func chooseViewMode(_ mode: LibraryViewMode) {
        guard mode != viewMode else { return }
        viewMode = mode
        preferences?.save(sort: sort, viewMode: mode)
    }

    func chooseSort(_ order: LibrarySort?) async {
        guard order != sort else { return }
        sort = order
        preferences?.save(sort: order, viewMode: viewMode)
        await refresh(fromFirstPage: true)
    }

    func applyStatus(_ filter: LibraryReadingStatus?) async {
        guard status != filter else { return }
        status = filter
        await refresh(fromFirstPage: true)
    }

    var query: String {
        get { queries[scope] ?? "" }
        set { queries[scope] = newValue }
    }
    var catalog: [ShelfCatalogItem] {
        if case .ready(let catalog, _) = state { return catalog }
        return []
    }
    var detail: ShelfCatalogDetail? {
        if case .ready(_, let detail) = state { return detail }
        return nil
    }
    var visibleShelves: [ShelfCatalogItem] { filteredShelves(catalog, scope: scope, query: query, collectionID: shelfID) }

    func loadIfNeeded(membershipRevision: Int = 0) async {
        // A retained navigation destination can miss changes while a book is open.
        let changed = observedMembershipRevision.map { $0 != membershipRevision } ?? false
        if case .loading = state {
            await refresh()
        } else if changed {
            await refresh()
        }
        if !Task.isCancelled { observedMembershipRevision = membershipRevision }
    }

    func refresh(fromFirstPage: Bool = false) async {
        let requestID = UUID()
        generation = requestID
        replacingBooks = fromFirstPage || replacingBooks
        let previousPage = replacingBooks ? 1 : (detail?.page ?? 1)
        let order = sort
        let filter = status
        refreshing = true
        loadingMore = false
        paginationFailed = false
        defer {
            if generation == requestID {
                refreshing = false
                replacingBooks = false
            }
        }
        do {
            var catalog: [ShelfCatalogItem] = []
            var detail: ShelfCatalogDetail?
            if let shelfID {
                detail = try await client.detail(context: context, shelfID: shelfID, page: 1, sort: order, status: filter)
                guard generation == requestID, !Task.isCancelled else { return }
                if detail?.shelf.kind == .collection {
                    // The first detail page is not the complete set of authorized collection members.
                    catalog = try await client.catalog(context: context)
                } else if previousPage > 1 {
                    for page in 2...previousPage {
                        guard let current = detail, page <= current.totalPages else { break }
                        let next = try await client.detail(context: context, shelfID: shelfID, page: page, sort: order, status: filter)
                        guard generation == requestID, !Task.isCancelled else { return }
                        detail = merging(current, next)
                    }
                }
            } else {
                catalog = try await client.catalog(context: context)
            }
            guard generation == requestID, !Task.isCancelled else { return }
            state = .ready(catalog: catalog, detail: detail)
            loadingMore = false
        } catch {
            guard generation == requestID, !Task.isCancelled else { return }
            fail(error)
        }
    }

    func loadMore() async {
        guard let current = detail, current.shelf.kind != .collection, current.page < current.totalPages, !refreshing, !loadingMore else { return }
        let requestID = generation
        loadingMore = true; paginationFailed = false
        defer { if generation == requestID { loadingMore = false } }
        do {
            let next = try await client.detail(context: context, shelfID: current.shelf.id, page: current.page + 1,
                                               sort: sort, status: status)
            guard generation == requestID, !Task.isCancelled else { return }
            state = .ready(catalog: catalog, detail: merging(current, next))
            loadingMore = false
        } catch {
            guard generation == requestID, !Task.isCancelled else { return }
            loadingMore = false
            if let issue = error as? ContentClientError, issue == .unauthorized || issue == .inaccessible { fail(issue) }
            else { paginationFailed = true }
        }
    }

    private func merging(_ current: ShelfCatalogDetail, _ next: ShelfCatalogDetail) -> ShelfCatalogDetail {
        var result = next
        var seen = Set<String>()
        result.shelf.books = (current.shelf.books + next.shelf.books).filter { seen.insert($0.id).inserted }
        return result
    }

    func addBook(_ bookID: String) async throws {
        guard let shelfID, detail?.shelf.kind == .standard else { throw ContentClientError.inaccessible }
        try await client.addBook(context: context, shelfID: shelfID, bookID: bookID)
    }

    func create(_ draft: ShelfCreateDraft) async -> String? {
        guard creation != .saving, draft.isValid else { return nil }
        creation = .saving
        do {
            let id = try await client.create(context: context, draft: draft.submission)
            guard !Task.isCancelled else { creation = .idle; return nil }
            await refresh()
            creation = .idle
            return id
        } catch {
            guard !Task.isCancelled else { creation = .idle; return nil }
            creation = .failed
            if error as? ContentClientError == .unauthorized { onUnauthorized() }
            return nil
        }
    }

    func clearCreationError() { if creation != .saving { creation = .idle } }

    private func fail(_ error: Error) {
        let issue = error as? ContentClientError ?? .transport
        state = .failed(issue)
        if issue == .unauthorized { onUnauthorized() }
    }
}
