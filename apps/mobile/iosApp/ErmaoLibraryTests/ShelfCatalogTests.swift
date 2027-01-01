import XCTest
@testable import ErmaoLibrary

@MainActor
final class ShelfCatalogTests: XCTestCase {
    func testSearchAndScopePreserveMemberVisibility() {
        let catalog = [shelf("c", .collection), shelf("s", .standard, collections: ["c"]), shelf("smart", .smart)]
        XCTAssertEqual(filteredShelves(catalog, scope: .all, query: "", collectionID: nil).count, 3)
        XCTAssertEqual(filteredShelves(catalog, scope: .shelves, query: "", collectionID: nil).count, 2)
        XCTAssertEqual(filteredShelves(catalog, scope: .all, query: " S ", collectionID: "c").map(\.id), ["s"])
    }

    func testCollectionPreviewDeduplicatesAndDoesNotIncludeOtherShelves() {
        let collection = shelf("c", .collection)
        let catalog = [collection, shelf("s", .standard, collections: ["c"], books: [book("a"), book("b")]),
                       shelf("t", .smart, collections: ["c"], books: [book("a"), book("c")]),
                       shelf("other", .standard, books: [book("private")])]
        XCTAssertEqual(shelfPreview(collection, catalog: catalog).map(\.id), ["a", "b", "c"])
    }

    func testRefreshFailureClearsOldContentAndKeepsScopeQuery() async {
        let client = FakeShelfCatalogClient()
        let store = makeStore(client)
        await store.refresh()
        store.query = "s"
        store.scope = .collections
        store.query = "c"
        store.scope = .all
        XCTAssertEqual(store.query, "s")
        await client.setFailure(.offline)
        await store.refresh()
        XCTAssertEqual(store.state, .failed(.offline))
        XCTAssertTrue(store.catalog.isEmpty)
        XCTAssertEqual(store.query, "s")
    }

    func testPaginationFailurePreservesOnlyCurrentLoadedPage() async {
        let client = FakeShelfCatalogClient()
        let store = makeStore(client, id: "s")
        await store.refresh()
        await client.setFailure(.offline)
        await store.loadMore()
        XCTAssertEqual(store.detail?.page, 1)
        XCTAssertTrue(store.paginationFailed)
        await client.setFailure(nil)
        await store.loadMore()
        XCTAssertEqual(store.detail?.page, 2)
        XCTAssertEqual(store.detail?.shelf.books.count, 1)
    }

    func testUnauthorizedClearsContentAndReauthenticates() async {
        let client = FakeShelfCatalogClient()
        var count = 0
        let store = ShelfCatalogStore(context: context, client: client, shelfID: nil) { count += 1 }
        await client.setFailure(.unauthorized)
        await store.refresh()
        XCTAssertEqual(count, 1)
        XCTAssertTrue(store.catalog.isEmpty)
    }

    func testCreateDoesNotReportSuccessOnFailure() async {
        let client = FakeShelfCatalogClient()
        let store = makeStore(client)
        await client.setFailure(.transport)
        let id = await store.create(ShelfCreateDraft(name: "New"))
        XCTAssertNil(id)
        XCTAssertEqual(store.creation, .failed)
    }

    func testOnlyStandardShelfDetailsAcceptBookAdditions() async throws {
        let client = FakeShelfCatalogClient()
        let shelf = makeStore(client, id: "s")
        await shelf.loadIfNeeded()
        try await shelf.addBook("new")
        let collection = makeStore(client, id: "collection")
        await collection.loadIfNeeded()
        do {
            try await collection.addBook("new")
            XCTFail("A collection contains shelves, not books")
        } catch let error as ContentClientError {
            XCTAssertEqual(error, .inaccessible)
        }
        let added = await client.added
        XCTAssertEqual(added, ["s:new"])
    }

    func testReturningFromAShelfEditRefreshesRetainedPagesOnlyOnce() async {
        let client = FakeShelfCatalogClient()
        let store = makeStore(client, id: "s")
        await store.loadIfNeeded(membershipRevision: 4)
        await store.loadMore()
        await store.loadIfNeeded(membershipRevision: 5)
        await store.loadIfNeeded(membershipRevision: 5)
        let calls = await client.requests
        let catalogs = await client.catalogCalls
        XCTAssertEqual(calls.map(\.page), [1, 2, 1, 2])
        XCTAssertEqual(catalogs, 0)
    }

    func testShelfServerQueriesStartAtPageOneAndKeepFilterOnLoadMore() async {
        let client = FakeShelfCatalogClient()
        let store = makeStore(client, id: "s")
        await store.refresh()
        await store.loadMore()
        await store.chooseSort(.author)
        await store.applyStatus(.unread)
        XCTAssertEqual(store.detail?.shelf.count, 1)
        XCTAssertEqual(store.detail?.shelf.books.first?.id, "book-40")
        await store.loadIfNeeded()
        XCTAssertEqual(store.status, .unread)
        await store.applyStatus(nil)
        await store.loadMore()
        let calls = await client.requests
        XCTAssertEqual(calls.map(\.page), [1, 2, 1, 1, 1, 2])
        XCTAssertEqual(calls.map(\.sort), [nil, nil, .author, .author, .author, .author])
        XCTAssertEqual(calls.map(\.status), [nil, nil, nil, .unread, nil, nil])
        let catalogs = await client.catalogCalls
        XCTAssertEqual(catalogs, 0)
    }

    func testCollectionUsesFullCatalogForSearch() async {
        let client = FakeShelfCatalogClient()
        let store = makeStore(client, id: "collection")
        await store.refresh()
        store.query = "Member 30"
        XCTAssertEqual(store.visibleShelves.map(\.id), ["member-30"])
        let calls = await client.catalogCalls
        XCTAssertEqual(calls, 1)
    }

    func testShelfDisplayIsScopedAndFilterExpiresOnReopen() async throws {
        let domain = "shelf-display-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: domain))
        defer { defaults.removePersistentDomain(forName: domain) }
        let client = FakeShelfCatalogClient()
        let preferences = BookDisplayPreferences(context: context, shelfID: "s", defaults: defaults)
        let current = ShelfCatalogStore(context: context, client: client, shelfID: "s", preferences: preferences) {}
        current.chooseViewMode(.list)
        await current.chooseSort(.recentRead)
        await current.applyStatus(.reading)
        let reopened = ShelfCatalogStore(context: context, client: client, shelfID: "s", preferences: preferences) {}
        XCTAssertEqual(reopened.sort, .recentRead)
        XCTAssertEqual(reopened.viewMode, .list)
        XCTAssertNil(reopened.status)
        XCTAssertEqual(BookDisplayPreferences(context: context, shelfID: nil, defaults: defaults).read().sort, .recentAdded)
        XCTAssertNil(BookDisplayPreferences(context: context, shelfID: "other", defaults: defaults).read().sort)
        let other = ContentRequestContext(profileID: "p", profileDisplayName: "Books", serverIdentity: context.serverIdentity,
            userID: context.userID, authorizationVersion: 2, baseURL: context.baseURL, acceptsInsecureTLS: false)
        XCTAssertEqual(BookDisplayPreferences(context: other, shelfID: "s", defaults: defaults).read().viewMode, .grid)
        await reopened.chooseSort(nil)
        XCTAssertNil(preferences.read().sort)
        XCTAssertEqual(preferences.read().viewMode, .list)
    }

    func testSwitchingCreateKindSubmitsOnlyActiveFieldsAndSupportsRetry() async {
        let client = FakeShelfCatalogClient()
        let store = makeStore(client)
        var draft = ShelfCreateDraft(name: "Weekend", description: "Reading", isCollection: true, memberIDs: ["s"])
        await client.setFailure(.transport)
        let failed = await store.create(draft)
        XCTAssertNil(failed)
        XCTAssertEqual(store.creation, .failed)
        await client.setFailure(nil)
        let created = await store.create(draft)
        XCTAssertEqual(created, "created")
        draft.isCollection = false
        _ = await store.create(draft)
        XCTAssertEqual(draft.memberIDs, ["s"])
        let submitted = await client.created
        XCTAssertEqual(submitted.map(\.memberIDs), [["s"], []])
        XCTAssertTrue(ShelfCreateDraft(name: "Empty", isCollection: true).isValid)
    }

    private func makeStore(_ client: FakeShelfCatalogClient, id: String? = nil) -> ShelfCatalogStore {
        ShelfCatalogStore(context: context, client: client, shelfID: id, onUnauthorized: {})
    }
    private var context: ContentRequestContext {
        ContentRequestContext(profileID: "p", profileDisplayName: "Books", serverIdentity: "server", userID: "user",
                              authorizationVersion: 1, baseURL: "https://example.test", acceptsInsecureTLS: false)
    }
    private func shelf(_ id: String, _ kind: ShelfCatalogKind, collections: [String] = [], books: [ShelfPreview] = []) -> ShelfCatalogItem {
        ShelfCatalogItem(id: id, name: id, description: nil, kind: kind, count: books.count, books: books, collectionIDs: collections, rulesSupported: true)
    }
    private func book(_ id: String) -> ShelfPreview { ShelfPreview(id: id, title: id, author: nil, cover: nil, progress: 0) }
}

private actor FakeShelfCatalogClient: ShelfCatalogClient {
    struct Request: Sendable {
        let page: Int
        let sort: LibrarySort?
        let status: LibraryReadingStatus?
    }
    private(set) var requests: [Request] = []
    private(set) var catalogCalls = 0
    private(set) var added: [String] = []
    func addBook(context: ContentRequestContext, shelfID: String, bookID: String) throws {
        if let failure { throw failure }
        added.append("\(shelfID):\(bookID)")
    }
    private(set) var created: [ShelfCreateDraft] = []
    private var failure: ContentClientError?
    func setFailure(_ value: ContentClientError?) { failure = value }
    func catalog(context: ContentRequestContext) throws -> [ShelfCatalogItem] {
        if let failure { throw failure }
        catalogCalls += 1
        return [entry()] + (1...30).map { number in
            ShelfCatalogItem(id: "member-\(number)", name: "Member \(number)", description: nil, kind: .smart, count: 0,
                             books: [], collectionIDs: ["collection"], rulesSupported: true)
        }
    }
    private func entry() -> ShelfCatalogItem {
        ShelfCatalogItem(id: "s", name: "s", description: nil, kind: .standard, count: 2,
            books: [ShelfPreview(id: "b", title: "Book", author: nil, cover: nil, progress: 0)], collectionIDs: [], rulesSupported: true)
    }
    func detail(context: ContentRequestContext, shelfID: String, page: Int,
                sort: LibrarySort?, status: LibraryReadingStatus?) throws -> ShelfCatalogDetail {
        if let failure { throw failure }
        requests.append(Request(page: page, sort: sort, status: status))
        if shelfID == "collection" {
            return ShelfCatalogDetail(shelf: ShelfCatalogItem(id: shelfID, name: "Plan", description: nil,
                kind: .collection, count: 30, books: [], collectionIDs: [], rulesSupported: true), page: 1, totalPages: 2)
        }
        if status == .unread {
            let book = ShelfPreview(id: "book-40", title: "Unread", author: nil, cover: nil, progress: 0)
            return ShelfCatalogDetail(shelf: ShelfCatalogItem(id: shelfID, name: "s", description: nil,
                kind: .standard, count: 1, books: [book], collectionIDs: [], rulesSupported: true), page: 1, totalPages: 1)
        }
        return ShelfCatalogDetail(shelf: entry(), page: page, totalPages: 2)
    }
    func create(context: ContentRequestContext, draft: ShelfCreateDraft) throws -> String {
        if let failure { throw failure }
        created.append(draft)
        return "created"
    }
}
