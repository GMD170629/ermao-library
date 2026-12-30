import Foundation
import SwiftUI
import XCTest
@preconcurrency import class ErmaoShared.KotlinInt
@preconcurrency import class ErmaoShared.Asset
@preconcurrency import class ErmaoShared.PublicKt
@preconcurrency import class ErmaoShared.ReaderChapterPresentation
@preconcurrency import class ErmaoShared.ReaderPositionPresentation
@preconcurrency import class ErmaoShared.ReaderPositionReport
@testable import ErmaoLibrary

@MainActor
final class ContentStoreTests: XCTestCase {
    func testHomePreviewExcludesOnlyFeaturedIDAndPreservesHistory() {
        let books = [work("a"), work("b"), work("c")]
        XCTAssertEqual(HomeStore.recentPreview(books, excluding: "b").map(\.id), ["a", "c"])
        XCTAssertTrue(HomeStore.recentPreview([work("a")], excluding: "a").isEmpty)
        XCTAssertEqual(HomeStore.recentPreview(books + books, excluding: nil).map(\.id), ["a", "b", "c"])
        XCTAssertEqual(books.map(\.id), ["a", "b", "c"])
        let audio = ContinueReadingItem(book: books[0], resourceTitle: nil, positionLabel: "Track 2", readerType: "AUDIO")
        XCTAssertTrue(audio.isAudio)
        XCTAssertEqual(audio.position, "Track 2")
    }

    func testBookRootIdentitySurvivesItsBoundAudioResource() {
        let resource = BookResource(id: "audio", bookID: "book", sourceNodeID: "root",
            title: "Old resource title", format: "AUDIOBOOK_DIR", sizeLabel: nil,
            progress: 0, isReadable: true, isSelected: true)
        func detail(description: String?, cover: CoverReference?) -> BookDetailContent {
            BookDetailContent(book: BookCard(id: "book", title: "Updated book", author: "Author", cover: cover, progress: nil),
                description: description, tags: [], seriesFacet: nil, authorFacets: [], resources: [resource],
                selectedResourceID: "audio", readingStatus: .unread, chapters: [])
        }
        let original = detail(description: "Updated introduction", cover: CoverReference(path: "/api/books/book/cover?v=new"))
        let root = bookDetailPageIdentity(original, isBookRoot: true, selectedResourceID: "audio", currentNode: nil)
        XCTAssertEqual(root.book.title, "Updated book")
        XCTAssertEqual(root.description, "Updated introduction")
        XCTAssertEqual(root.book.cover?.path, "/api/books/book/cover?v=new")
        XCTAssertEqual(root.resources.first?.id, "audio")
        let explicitResource = bookDetailPageIdentity(original, isBookRoot: false, selectedResourceID: "audio", currentNode: nil)
        XCTAssertEqual(explicitResource.book.title, "Old resource title")
        XCTAssertNil(explicitResource.description)
        XCTAssertNil(explicitResource.book.cover)
        let empty = bookDetailPageIdentity(detail(description: nil, cover: nil), isBookRoot: true, selectedResourceID: "audio", currentNode: nil)
        XCTAssertNil(empty.description)
        XCTAssertNil(empty.book.cover)
    }

    func testSharedContentAssetMappingPreservesAbsolutePathAndKeepsUrlOnlyCompatibility() {
        func asset(path: String?, url: String) -> ErmaoShared.Asset {
            ErmaoShared.Asset(
                id: path == nil ? "asset-url-only" : "asset-with-path",
                title: "Book 1.epub",
                path: path,
                resourceId: "resource-paths",
                sourceNodeId: "source-asset",
                role: "PRIMARY",
                mimeType: "application/epub+zip",
                sizeBytes: 1024,
                displaySize: "1 KB",
                mtimeMillis: nil,
                durationMillis: nil,
                codec: nil,
                bitrate: nil,
                sampleRate: nil,
                channels: nil,
                discNumber: nil,
                trackNumber: nil,
                sortOrder: nil,
                url: url,
                downloadUrl: "\(url)?download=true",
                sourceFormat: "EPUB"
            )
        }

        let mapped = [
            asset(path: "/books/中文目录/Book 1.epub", url: "/api/assets/asset-with-path/content"),
            asset(path: nil, url: "/api/assets/asset-url-only/content")
        ].map { SharedContentClient.mapResourceAsset($0) }

        XCTAssertEqual(mapped.map(\.path), ["/books/中文目录/Book 1.epub", ""])
        XCTAssertEqual(
            mapped.map(\.url),
            ["/api/assets/asset-with-path/content", "/api/assets/asset-url-only/content"]
        )
        XCTAssertEqual(
            mapped.map(\.downloadURL),
            [
                "/api/assets/asset-with-path/content?download=true",
                "/api/assets/asset-url-only/content?download=true"
            ]
        )
    }

    func testCoverRequestsAndCacheKeysUseTheSameSmallVariant() {
        let raw = "/api/books/book/cover?v=7&size=medium"
        let small = PublicKt.smallCoverRequestPath(apiPath: raw)
        XCTAssertEqual(small, "/api/books/book/cover?v=7&size=small")
        XCTAssertEqual(PublicKt.smallCoverRequestPath(apiPath: small), small)
        XCTAssertEqual(PublicKt.smallCoverRequestPath(apiPath: "/api/resources/book/previews/1"), "/api/resources/book/previews/1")
    }

    func testWorkDescriptionPlainTextDoesNotUseUIKitHTMLRendering() {
        let value = WorkDescriptionPlainText.normalize(
            """
            <p>Hello&nbsp;<strong>reader</strong></p>
            <script>throw new Error('not visible')</script>
            <style>.hidden { display: none }</style>
            <div>Next &amp; &#x4E2D;&#25991;</div>
            """
        )

        XCTAssertEqual(value, "Hello reader\n\nNext & 中文")
    }

    func testWorkDescriptionPlainTextKeepsUnknownAndMalformedTextSafe() {
        XCTAssertEqual(
            WorkDescriptionPlainText.normalize("Text &unknown; <not closed"),
            "Text &unknown; <not closed"
        )
        XCTAssertNil(WorkDescriptionPlainText.normalize("<script>only script</script>"))
    }

    func testResourceIndexUsesServerValueAndFallsBackToOneBasedPosition() {
        let base = BookResource(
            id: "resource-1",
            bookID: "book-1",
            sourceNodeID: "media-1",
            title: "Resource",
            format: "EPUB",
            sizeLabel: nil,
            progress: nil,
            isReadable: true,
            isSelected: false
        )

        XCTAssertEqual(base.displayIndex(position: 0), "01")
        XCTAssertEqual(
            BookResource(
                id: "resource-3",
                bookID: "book-1",
                sourceNodeID: "media-1",
                title: "Resource 3",
                format: "EPUB",
                resourceIndex: 3,
                sizeLabel: nil,
                progress: nil,
                isReadable: true,
                isSelected: false
            ).displayIndex(position: 0),
            "03"
        )
        XCTAssertEqual(
            BookResource(
                id: "resource-1-5",
                bookID: "book-1",
                sourceNodeID: "media-1",
                title: "Resource 1.5",
                format: "EPUB",
                resourceIndex: 1.5,
                sizeLabel: nil,
                progress: nil,
                isReadable: true,
                isSelected: false
            ).displayIndex(position: 0),
            "1.5"
        )
    }

    func testWorkContentPresentationMatchesWebDirectoryAndResourceRules() {
        func entry(
            id: String,
            title: String,
            kind: String,
            resourceID: String? = nil,
            representativeResourceID: String? = nil,
            coverPath: String? = nil
        ) -> BookContentEntry {
            BookContentEntry(
                sourceNodeID: id,
                parentSourceNodeID: "root",
                name: title,
                title: title,
                description: nil,
                kind: kind,
                physicalKind: kind == "FOLDER" ? "DIRECTORY" : "REGULAR_FILE",
                sizeBytes: nil,
                hasChildren: kind == "FOLDER",
                resourceID: resourceID,
                representativeResourceID: representativeResourceID,
                cover: coverPath.map { CoverReference(path: $0) }
            )
        }
        func resource(
            id: String,
            title: String,
            coverPath: String?,
            resourceIndex: Double? = nil
        ) -> BookResource {
            BookResource(
                id: id,
                bookID: "book-1",
                sourceNodeID: "node-\(id)",
                title: title,
                format: "CBZ",
                resourceIndex: resourceIndex,
                cover: coverPath.map { CoverReference(path: $0) },
                sizeLabel: nil,
                progress: 25,
                isReadable: true,
                isSelected: false
            )
        }

        let root = entry(id: "root", title: "Star Harbor", kind: "FOLDER")
        let detail = BookDetailContent(
            book: BookCard(
                id: "book-1",
                title: "Star Harbor",
                author: "Author",
                cover: CoverReference(path: "/book-cover"),
                progress: nil
            ),
            description: nil,
            tags: [],
            seriesFacet: nil,
            authorFacets: [],
            resources: [
                resource(id: "representative-1", title: "Representative 1", coverPath: "/representative-cover"),
                resource(id: "representative-2", title: "Representative 2", coverPath: "/ignored-cover"),
                resource(id: "direct", title: "01 Launch", coverPath: "/resource-cover", resourceIndex: 7),
            ],
            selectedResourceID: nil,
            readingStatus: .unread,
            chapters: []
        )
        let page = BookContentsPage(
            bookID: "book-1",
            currentSourceNodeID: "root",
            currentResourceID: nil,
            currentNode: root,
            currentResourceIDs: ["direct"],
            parentSourceNodeID: nil,
            breadcrumbs: [],
            entries: [
                entry(id: "direct-node", title: "01 Launch.cbz", kind: "FILE", resourceID: "direct"),
                entry(
                    id: "directory-1",
                    title: "Single Volumes",
                    kind: "FOLDER",
                    representativeResourceID: "representative-1"
                ),
                entry(
                    id: "directory-2",
                    title: "Color Edition",
                    kind: "FOLDER",
                    representativeResourceID: "representative-2",
                    coverPath: "/entry-cover"
                ),
                entry(id: "directory-3", title: "Extras", kind: "FOLDER"),
            ],
            page: 1,
            pageSize: 100,
            total: 4,
            totalPages: 1
        )

        let items = workContentItemPresentations(page: page, detail: detail)

        XCTAssertEqual(items.map(\.kind), [.sourceDirectory, .sourceDirectory, .sourceDirectory, .readableResource])
        XCTAssertEqual(items.map(\.title), ["Single Volumes", "Color Edition", "Extras", "01 Launch"])
        XCTAssertEqual(items.map(\.cover?.path), [nil, "/entry-cover", nil, "/resource-cover"])
        XCTAssertEqual(items.map(\.indexLabel), ["01", "02", "03", "07"])
    }

    func testWorkContentBreadcrumbsUseBookTitleOnceAndOnlyApiBreadcrumbsAfterIt() {
        let root = BookContentEntry(
            sourceNodeID: "root",
            parentSourceNodeID: nil,
            name: "Star Harbor",
            title: "Star Harbor",
            description: nil,
            kind: "FOLDER",
            physicalKind: "DIRECTORY",
            sizeBytes: nil,
            hasChildren: true,
            resourceID: nil,
            representativeResourceID: nil,
            cover: nil
        )
        let directory = BookContentEntry(
            sourceNodeID: "single-volumes",
            parentSourceNodeID: "root",
            name: "Single Volumes",
            title: "Single Volumes",
            description: nil,
            kind: "FOLDER",
            physicalKind: "DIRECTORY",
            sizeBytes: nil,
            hasChildren: true,
            resourceID: nil,
            representativeResourceID: nil,
            cover: nil
        )
        let rootPage = BookContentsPage(
            bookID: "book-1",
            currentSourceNodeID: "root",
            currentResourceID: nil,
            currentNode: root,
            currentResourceIDs: [],
            parentSourceNodeID: nil,
            breadcrumbs: [],
            entries: [],
            page: 1,
            pageSize: 100,
            total: 0,
            totalPages: 1
        )
        let nestedPage = BookContentsPage(
            bookID: "book-1",
            currentSourceNodeID: directory.sourceNodeID,
            currentResourceID: nil,
            currentNode: directory,
            currentResourceIDs: [],
            parentSourceNodeID: root.sourceNodeID,
            breadcrumbs: [directory],
            entries: [],
            page: 1,
            pageSize: 100,
            total: 0,
            totalPages: 1
        )

        XCTAssertEqual(workContentBreadcrumbs(bookTitle: "Star Harbor", page: rootPage).map(\.title), ["Star Harbor"])
        XCTAssertEqual(
            workContentBreadcrumbs(bookTitle: "Star Harbor", page: nestedPage).map(\.title),
            ["Star Harbor", "Single Volumes"]
        )
    }

    func testLibraryRefreshKeepsVisibleContentWhenCancelled() async throws {
        let client = RefreshContentClient()
        let store = LibraryStore(context: contentContext, client: client, onUnauthorized: {})
        store.reload()
        try await waitUntil { await client.bookCount == 1 }
        await client.finishBooks(0)
        try await waitUntil { if case .ready = store.current.results { return true }; return false }
        let refresh = Task { await store.refresh() }
        try await waitUntil { await client.hasRequests(options: 1, books: 2) }
        guard case .ready = store.current.results else {
            return XCTFail("Refreshing must keep the visible list")
        }
        refresh.cancel()
        await client.finishOptions(0, options: [])
        await client.finishBooks(1)
        await refresh.value
        guard case .ready = store.current.results else {
            return XCTFail("Cancelling refresh must keep the visible list")
        }
    }

    func testLibraryRefreshRecoversFailedOptionsAndWaitsForBothRequests() async throws {
        let client = RefreshContentClient()
        let store = LibraryStore(context: contentContext, client: client, onUnauthorized: {})
        let initialOptions = Task { await store.loadLibraryOptionsIfNeeded() }
        defer { initialOptions.cancel() }
        try await waitUntil { await client.optionCount == 1 }
        await client.finishOptions(0, error: .offline)
        var finished = false
        let refresh = Task { await store.refresh(); finished = true }
        try await waitUntil { await client.hasRequests(options: 2, books: 1 )}
        await client.finishBooks(0)
        try await waitUntil { if case .ready = store.current.results { return true }; return false }
        XCTAssertFalse(finished)
        await client.finishOptions(1, options: [LibrarySourceOption(id: "comic", name: "漫画")])
        await refresh.value
        XCTAssertTrue(finished)
        XCTAssertEqual(store.libraryOptions.map(\.id), ["comic"])
    }

    func testLibraryRefreshUpdatesLoadedOptionsAndPreservesQuery() async throws {
        let client = RefreshContentClient()
        let store = LibraryStore(context: contentContext, client: client, onUnauthorized: {})
        let initialOptions = Task { await store.loadLibraryOptionsIfNeeded() }
        defer { initialOptions.cancel() }
        try await waitUntil { await client.optionCount == 1 }
        await client.finishOptions(0, options: [LibrarySourceOption(id: "old", name: "旧库"), LibrarySourceOption(id: "keep", name: "旧名")])
        try await waitUntil { store.libraryOptions.count == 2 }
        store.setQuery("keyword")
        store.applyFilters(LibraryFilters(readingStatus: .reading))
        try await waitUntil { await client.bookCount >= 1 }
        // Let the existing search debounce settle before measuring the refresh.
        try await Task.sleep(for: .milliseconds(350))
        let previousCount = await client.bookCount
        for index in 0..<previousCount { await client.finishBooks(index) }
        let refresh = Task { await store.refresh() }
        try await waitUntil { await client.hasRequests(options: 2, books: previousCount + 1 )}
        let query = await client.queries[previousCount]
        XCTAssertEqual(query.query, "keyword")
        XCTAssertEqual(query.filters.readingStatus, .reading)
        XCTAssertEqual(query.sort, .recentAdded)
        XCTAssertEqual(query.page, 1)
        await client.finishOptions(1, options: [LibrarySourceOption(id: "keep", name: "新名"), LibrarySourceOption(id: "new", name: "新库")])
        await client.finishBooks(previousCount)
        await refresh.value
        XCTAssertEqual(store.libraryOptions.map(\.name), ["新名", "新库"])
    }

    func testLibraryRefreshFailuresKeepIndependentSuccessfulState() async throws {
        let client = RefreshContentClient()
        let store = LibraryStore(context: contentContext, client: client, onUnauthorized: {})
        let first = Task { await store.refresh() }
        try await waitUntil { await client.hasRequests(options: 1, books: 1 )}
        await client.finishOptions(0, options: [LibrarySourceOption(id: "comic", name: "漫画")])
        await client.finishBooks(0, error: .offline)
        await first.value
        XCTAssertEqual(store.libraryOptions.map(\.id), ["comic"])
        let second = Task { await store.refresh() }
        try await waitUntil { await client.hasRequests(options: 2, books: 2 )}
        await client.finishOptions(1, error: .offline)
        await client.finishBooks(1)
        await second.value
        XCTAssertEqual(store.libraryOptions.map(\.id), ["comic"])
        guard case .ready = store.current.results else { return XCTFail("Books must refresh independently") }
    }

    func testLibraryRefreshRejectsOldOptions() async throws {
        let client = RefreshContentClient()
        let store = LibraryStore(context: contentContext, client: client, onUnauthorized: {})
        let initialOptions = Task { await store.loadLibraryOptionsIfNeeded() }
        defer { initialOptions.cancel() }
        try await waitUntil { await client.optionCount == 1 }
        let refresh = Task { await store.refresh() }
        try await waitUntil { await client.hasRequests(options: 2, books: 1 )}
        await client.finishOptions(1, options: [LibrarySourceOption(id: "new", name: "新库")])
        await client.finishBooks(0)
        await refresh.value
        await client.finishOptions(0, options: [LibrarySourceOption(id: "old", name: "旧库")])
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(store.libraryOptions.map(\.id), ["new"])
        let cancelled = await client.cancelledOptions
        XCTAssertEqual(cancelled, 0)
    }

    func testLibraryRefreshRemovedSelectionReloadsAllAndRejectsOldFailure() async throws {
        let client = RefreshContentClient()
        let store = LibraryStore(context: contentContext, client: client, onUnauthorized: {})
        store.selectLibrary("removed")
        try await waitUntil { await client.bookCount == 1 }
        await client.finishBooks(0)
        var finished = false
        let refresh = Task { await store.refresh(); finished = true }
        try await waitUntil { await client.hasRequests(options: 1, books: 2 )}
        await client.finishOptions(0, options: [])
        try await waitUntil { await client.bookCount == 3 }
        XCTAssertNil(store.selectedLibraryID)
        let query = await client.queries[2]
        XCTAssertNil(query.libraryID)
        await client.finishBooks(2)
        try await waitUntil { if case .ready = store.current.results { return true }; return false }
        XCTAssertFalse(finished)
        await client.finishBooks(1, error: .offline)
        await refresh.value
        guard case .ready = store.current.results else { return XCTFail("All-library result must win") }
    }

    func testLibraryScopesKeepIndependentQueriesAndFilters() async {
        let client = ContentClientStub()
        let store = LibraryStore(
            context: contentContext,
            client: client,
            onUnauthorized: {}
        )

        store.setQuery("three body")
        store.applyFilters(LibraryFilters(readingStatus: .reading))
        store.selectScope(.series)
        store.setQuery("trilogy")
        store.selectScope(.books)

        XCTAssertEqual(store.current.query, "three body")
        XCTAssertEqual(store.current.filters.readingStatus, .reading)
        store.selectScope(.series)
        XCTAssertEqual(store.current.query, "trilogy")
        XCTAssertTrue(store.current.filters.isEmpty)
    }

    func testSelectingAnUnloadedScopePublishesItsLoadingStateImmediately() {
        let store = LibraryStore(
            context: contentContext,
            client: ContentClientStub(),
            onUnauthorized: {}
        )

        store.selectScope(.series)

        XCTAssertEqual(store.selectedScope, .series)
        guard case .loading = store.current.results else {
            return XCTFail("Scope switching must not expose the target scope's idle intermediate state")
        }
    }

    func testScopeSelectionPreservesTheTargetScopesHistoricalScrollAnchor() {
        let store = LibraryStore(
            context: contentContext,
            client: ContentClientStub(),
            onUnauthorized: {}
        )

        store.selectScope(.series)
        store.rememberAnchor("group:middle")
        store.selectScope(.books)
        store.selectScope(.series)

        XCTAssertEqual(store.current.scrollAnchor, "group:middle")
    }

    func testLibraryRestoresOnlyExplicitDisplayPreferencesAndHomeDoesNotOverwriteThem() throws {
        let domain = "book-display-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: domain))
        defer { defaults.removePersistentDomain(forName: domain) }
        let preferences = BookDisplayPreferences(context: contentContext, shelfID: nil, defaults: defaults)
        let client = RacingContentClient()
        let library = LibraryStore(context: contentContext, client: client, displayPreferences: preferences, onUnauthorized: {})
        XCTAssertNil(defaults.persistentDomain(forName: domain)?.keys.first)
        library.setSort(.author)
        library.setViewMode(.list)
        library.applyFilters(LibraryFilters(readingStatus: .reading))
        let home = LibraryStore(context: contentContext, client: client, onUnauthorized: {})
        home.setSort(.recentRead)
        let reopened = LibraryStore(context: contentContext, client: client, displayPreferences: preferences, onUnauthorized: {})
        XCTAssertEqual(reopened.current.sort, .author)
        XCTAssertEqual(reopened.current.viewMode, .list)
        XCTAssertNil(reopened.current.filters.readingStatus)
    }

    func testReapplyingCurrentCollectionSortPreservesLoadedResultsAndScrollAnchor() async throws {
        let client = RacingContentClient()
        let store = LibraryStore(
            context: contentContext,
            client: client,
            onUnauthorized: {}
        )

        store.reload()
        try await waitUntil {
            guard case .ready = store.current.results else { return false }
            return await client.booksRequestCount == 1
        }
        store.rememberAnchor("work:unfiltered")

        store.setSort(.recentAdded)
        try await Task.sleep(for: .milliseconds(350))

        let requestCount = await client.booksRequestCount
        XCTAssertEqual(requestCount, 1)
        XCTAssertEqual(store.current.scrollAnchor, "work:unfiltered")
        guard case .ready = store.current.results else {
            return XCTFail("Returning from detail must keep the visible collection")
        }
    }

    func testLibraryReentryKeepsLoadedResultsWithoutStartingAnotherRequest() async throws {
        let client = RacingContentClient()
        let store = LibraryStore(
            context: contentContext,
            client: client,
            onUnauthorized: {}
        )

        store.reloadIfNeeded()
        try await waitUntil {
            guard case .ready = store.current.results else { return false }
            return await client.booksRequestCount == 1
        }
        store.rememberAnchor("work:unfiltered")

        store.reloadIfNeeded()
        try await Task.sleep(for: .milliseconds(50))

        let requestCount = await client.booksRequestCount
        XCTAssertEqual(requestCount, 1)
        XCTAssertEqual(store.current.scrollAnchor, "work:unfiltered")
        guard case .ready(let items, _) = store.current.results else {
            return XCTFail("Returning from detail must keep the loaded library visible")
        }
        XCTAssertEqual(items.compactMap(\.bookValue).map(\.id), ["unfiltered"])
    }

    func testApplyingFiltersDoesNotCancelInFlightContentRequestAndRejectsItsStaleResult() async throws {
        let client = RacingContentClient()
        let store = LibraryStore(
            context: contentContext,
            client: client,
            onUnauthorized: {}
        )

        store.reload()
        try await waitUntil { await client.booksRequestCount == 1 }

        store.applyFilters(LibraryFilters(readingStatus: .reading))
        try await waitUntil { await client.booksRequestCount == 2 }
        try await waitUntil {
            guard case .ready(let items, _) = store.current.results else { return false }
            return items.compactMap(\.bookValue).map(\.id) == ["filtered"]
        }
        try await Task.sleep(for: .milliseconds(350))

        guard case .ready(let items, _) = store.current.results else {
            return XCTFail("Expected the filtered request to remain visible")
        }
        XCTAssertEqual(items.compactMap(\.bookValue).map(\.id), ["filtered"])
        let cancellationCount = await client.cancelledBooksRequestCount
        XCTAssertEqual(cancellationCount, 0)
    }

    func testReturningToGroupingScopeRevalidatesServerContent() async throws {
        let client = MutableGroupingContentClient()
        let store = LibraryStore(
            context: contentContext,
            client: client,
            onUnauthorized: {}
        )

        store.selectScope(.series)
        try await waitUntil {
            store.current.groupingNames == ["Series 1"]
        }

        store.selectScope(.authors)
        try await waitUntil {
            store.current.groupingNames == ["Author 1"]
        }
        await client.setSeriesName("Series 2")
        store.selectScope(.series)
        try await waitUntil {
            store.current.groupingNames == ["Series 2"]
        }

        let seriesRequestCount = await client.seriesRequestCount
        XCTAssertEqual(seriesRequestCount, 2)
    }

    func testGroupingProtocolFailureShowsFailureWithoutFallback() async throws {
        let store = LibraryStore(
            context: contentContext,
            client: FailingGroupingContentClient(error: .invalidResponse),
            onUnauthorized: {}
        )

        store.selectScope(.series)
        try await waitUntil {
            if case .failure = store.current.results { return true }
            return false
        }

        guard case .failure = store.current.results else {
            return XCTFail("A protocol failure must not be presented as cached content")
        }
    }

    func testGroupingNetworkFailureShowsFailureWithoutPersistentFallback() async throws {
        let store = LibraryStore(
            context: contentContext,
            client: FailingGroupingContentClient(error: .offline),
            onUnauthorized: {}
        )

        store.selectScope(.series)
        try await waitUntil {
            if case .failure = store.current.results { return true }
            return false
        }
    }

    func testSwitchingBookLayoutsKeepsInitialAndNextPageRequests() async throws {
        let client = RefreshContentClient()
        let store = LibraryStore(context: contentContext, client: client, onUnauthorized: {})
        store.reload()
        try await waitUntil { await client.bookCount == 1 }
        store.setViewMode(.list)
        await client.finishBooks(0, id: "first", totalPages: 2)
        try await waitUntil { store.current.loadedPage == 1 }
        store.loadNextPageIfNeeded(visibleItemID: LibraryResultItem.bookRowID("first"))
        try await waitUntil { await client.bookCount == 2 }
        let pendingKey = store.current.paginationRequestKey
        XCTAssertNotNil(pendingKey)
        store.setViewMode(.grid)
        XCTAssertTrue(store.current.isLoadingNextPage)
        XCTAssertEqual(store.current.paginationRequestKey, pendingKey)
        store.loadNextPageIfNeeded(visibleItemID: LibraryResultItem.bookRowID("first"))
        await client.finishBooks(1, id: "second", totalPages: 2)
        try await waitUntil { store.current.loadedPage == 2 }
        let requests = await client.queries
        XCTAssertEqual(requests.map(\.page), [1, 2])
        guard case .ready(let items, _) = store.current.results else { return XCTFail("Expected both pages") }
        XCTAssertEqual(items.map(\.id), ["book:first", "book:second"])
        XCTAssertFalse(store.current.isLoadingNextPage)
    }

    func testPaginationFailureKeepsTheAcceptedFirstPage() async throws {
        let store = LibraryStore(
            context: contentContext,
            client: PaginationFailureContentClient(),
            onUnauthorized: {}
        )
        store.reload()
        try await waitUntil {
            if case .ready(let items, _) = store.current.results { return items.map(\.id) == ["book:page-1"] }
            return false
        }

        store.loadNextPageIfNeeded(visibleItemID: "book:page-1")
        try await waitUntil { store.current.hasPaginationError }

        guard case .ready(let items, _) = store.current.results else { return XCTFail("Expected accepted page") }
        XCTAssertEqual(items.map(\.id), ["book:page-1"])
        XCTAssertEqual(store.current.loadedPage, 1)
    }

    func testTypedRoutesReuseExistingEntityInsteadOfStackingDuplicates() {
        var paths = RootTabPaths()
        paths.open(.work(bookID: "one"), in: .library)
        paths.open(.facet(kind: .author, facetID: "author"), in: .library)
        paths.open(.work(bookID: "one"), in: .library)

        XCTAssertEqual(paths.path(for: .library), [.work(bookID: "one")])
    }

    func testAuthenticatedCoverCacheIsNamespacedAndPersistsAtomically() async throws {
        let cache = AuthenticatedCoverCache(rootDirectory: temporaryDirectory())
        let cover = Data([0x89, 0x50, 0x4E, 0x47])

        try await cache.save(cover, namespace: "server|user|1", key: "cover|work-1")

        let loaded = try await cache.load(namespace: "server|user|1", key: "cover|work-1")
        let differentNamespace = try await cache.load(namespace: "server|user|2", key: "cover|work-1")
        XCTAssertEqual(loaded, cover)
        XCTAssertNil(differentNamespace)
    }

    func testRemovingCurrentNamespaceDoesNotRemoveAnotherUsersCache() async throws {
        let cache = AuthenticatedCoverCache(rootDirectory: temporaryDirectory())
        let current = Data("current".utf8)
        let other = Data("other".utf8)
        try await cache.save(current, namespace: "server|current-user|1", key: "cover|home")
        try await cache.save(other, namespace: "server|other-user|1", key: "cover|home")

        try await cache.removeNamespace("server|current-user|1")

        let removed = try await cache.load(namespace: "server|current-user|1", key: "cover|home")
        let retained = try await cache.load(namespace: "server|other-user|1", key: "cover|home")
        XCTAssertNil(removed)
        XCTAssertEqual(retained, other)
    }

    func testAuthenticatedCoverCacheEvictsLeastRecentlyUsedEntryAtCapacity() async throws {
        let cache = AuthenticatedCoverCache(rootDirectory: temporaryDirectory())
        for index in 0...200 {
            try await cache.save(
                Data([UInt8(index % 255)]),
                namespace: "server|user|1",
                key: "cover|work-\(index)"
            )
            try await Task.sleep(for: .milliseconds(1))
        }

        let oldest = try await cache.load(namespace: "server|user|1", key: "cover|work-0")
        let newest = try await cache.load(namespace: "server|user|1", key: "cover|work-200")
        XCTAssertNil(oldest)
        XCTAssertEqual(newest, Data([200]))
    }

    func testAuthenticatedCoverCacheDeletesLegacyPageCacheWithoutParsingPayloads() throws {
        let root = temporaryDirectory()
        let legacyRoot = temporaryDirectory()
        try FileManager.default.createDirectory(at: legacyRoot, withIntermediateDirectories: true)
        try Data("legacy-page-payload".utf8).write(
            to: legacyRoot.appendingPathComponent("snapshot.json")
        )

        _ = AuthenticatedCoverCache(rootDirectory: root, legacyRootDirectory: legacyRoot)

        XCTAssertFalse(FileManager.default.fileExists(atPath: legacyRoot.path))
    }

    func testDirectoryRootDoesNotCollapseWhenItHasOneReadableResource() async throws {
        let client = DetailBrowserContentClient(resourceCount: 1)
        let store = BookDetailStore(
            context: contentContext, client: client, bookID: "browser-work", onUnauthorized: {}
        )

        store.load()
        try await waitUntil { store.contentsPage?.entries.map(\.title) == ["Volume One"] }

        XCTAssertNil(store.resourceDetailPage)
        let contentsCount = await client.contentsRequestCount
        XCTAssertEqual(contentsCount, 1)
        let chapterCount = await client.chapterRequestCount
        XCTAssertEqual(chapterCount, 0)
    }

    func testBookResumeTargetDoesNotSelectOrCollapseDirectoryAndSurvivesRefresh() async throws {
        let client = DetailBrowserContentClient(resourceCount: 2)
        let store = BookDetailStore(context: contentContext, client: client, bookID: "browser-work", onUnauthorized: {})
        store.load()
        try await waitUntil { store.contentsPage != nil && !store.isLoadingContentBrowser }
        guard case .ready(let initial) = store.state else { return XCTFail("Expected book detail") }
        XCTAssertEqual(initial.continueResource?.id, "resource-1")
        XCTAssertEqual(initial.continueResource?.progress, 40)
        XCTAssertEqual(initial.readingResource(isBookRoot: true, selectedResourceID: nil)?.id, "resource-1")
        XCTAssertEqual(initial.readingResource(isBookRoot: false, selectedResourceID: "resource-2")?.id, "resource-2")
        XCTAssertNil(initial.readingResource(isBookRoot: false, selectedResourceID: nil))
        XCTAssertNil(store.selectedResourceID)

        ReaderProgressPresentationCenter.shared.publish(
            namespaceKey: contentContext.namespaceKey, bookID: "browser-work", resourceID: "resource-2",
            position: try positionReport(href: "chapter.xhtml", fragment: "one", percent: 75, chapterIndex: 0),
            capturedAtEpochMillis: 2_000
        )
        store.refreshIfLoaded()
        try await waitUntil { await client.contentsRequestCount == 2 && !store.isLoadingContentBrowser }
        guard case .ready(let refreshed) = store.state else { return XCTFail("Expected refreshed book detail") }
        XCTAssertEqual(refreshed.continueResource?.id, "resource-2")
        XCTAssertEqual(refreshed.continueResource?.progress, 75)
        XCTAssertNil(store.selectedResourceID)
        XCTAssertNil(store.resourceDetailPage)
        store.refreshAfterBookReadingStatusChange()
        try await waitUntil { await client.contentsRequestCount == 3 && !store.isLoadingContentBrowser }
        guard case .ready(let afterBookStatusChange) = store.state else { return XCTFail("Expected book state reload") }
        XCTAssertNil(afterBookStatusChange.resources.first { $0.id == "resource-2" }?.progress)
        XCTAssertEqual(afterBookStatusChange.continueResourceID, "resource-1")
    }

    func testDirectoryRootUsesTheSamePageWhenItHasMultipleResources() async throws {
        let client = DetailBrowserContentClient(resourceCount: 2)
        let store = BookDetailStore(
            context: contentContext, client: client, bookID: "browser-work", onUnauthorized: {}
        )

        store.load()
        try await waitUntil { store.contentsPage?.entries.map(\.title) == ["Volume One"] }

        XCTAssertNil(store.resourceDetailPage)
        let contentsCount = await client.contentsRequestCount
        XCTAssertEqual(contentsCount, 1)
        let chapterCount = await client.chapterRequestCount
        XCTAssertEqual(chapterCount, 0)
    }

    func testExplicitResourceDestinationLoadsResourceDetailWithoutOpeningReader() async throws {
        let client = DetailBrowserContentClient(resourceCount: 2)
        let store = BookDetailStore(
            context: contentContext, client: client, bookID: "browser-work",
            destination: .resource(resourceID: "resource-2"), onUnauthorized: {}
        )

        store.load()
        try await waitUntil { store.resourceDetailPage?.resourceID == "resource-2" }

        XCTAssertNil(store.contentsPage)
        XCTAssertEqual(store.selectedResourceID, "resource-2")
        let contentsCount = await client.contentsRequestCount
        XCTAssertEqual(contentsCount, 0)
    }

    func testReaderProgressImmediatelyUpdatesVisibleWorkDetailAndChapterStates() async throws {
        let initial = BookDetailContent(
            book: work("reader-work"),
            description: nil,
            tags: [],
            seriesFacet: nil,
            authorFacets: [],
            resources: [
                BookResource(
                    id: "resource-1",
                    bookID: "reader-work",
                    sourceNodeID: "media-1",
                    title: "Resource 1",
                    format: "EPUB",
                    sizeLabel: nil,
                    progress: nil,
                    isReadable: true,
                    isSelected: true
                ),
                BookResource(
                    id: "resource-2",
                    bookID: "reader-work",
                    sourceNodeID: "media-1",
                    title: "Resource 2",
                    format: "EPUB",
                    sizeLabel: nil,
                    progress: nil,
                    isReadable: true,
                    isSelected: false
                )
            ],
            selectedResourceID: "resource-1",
            readingStatus: .unread,
            chapters: [
                BookChapter(id: "chapter-1", title: "Chapter 1", progress: nil, isCurrent: false, href: "Text/all.xhtml#one", sortOrder: 1),
                BookChapter(id: "chapter-2", title: "Chapter 2", progress: nil, isCurrent: false, href: "Text/all.xhtml#two", sortOrder: 2),
            ]
        )
        let store = BookDetailStore(
            context: contentContext,
            client: ProgressContentClient(content: initial),
            bookID: "reader-work",
            destination: .resource(resourceID: "resource-1"),
            onUnauthorized: {}
        )
        store.load()
        try await waitUntil {
            if case .ready = store.state { return true }
            return false
        }

        ReaderProgressPresentationCenter.shared.publish(
            namespaceKey: contentContext.namespaceKey,
            bookID: "reader-work",
            resourceID: "resource-1",
            position: try positionReport(
                href: "Text/all.xhtml",
                fragment: "two",
                percent: 42,
                chapterIndex: 1
            ),
            capturedAtEpochMillis: 1_000
        )

        guard case .ready(let content) = store.state else {
            return XCTFail("Expected work detail to remain ready")
        }
        XCTAssertEqual(content.book.progress, 42)
        XCTAssertEqual(content.resources.first?.progress, 42)
        XCTAssertEqual(content.chapters.map(\.state), [.read, .current])

        ReaderProgressPresentationCenter.shared.publish(
            namespaceKey: contentContext.namespaceKey,
            bookID: "reader-work",
            resourceID: "resource-2",
            position: try positionReport(
                href: "Text/all.xhtml",
                fragment: "one",
                percent: 75,
                chapterIndex: 0
            ),
            capturedAtEpochMillis: 2_000
        )

        guard case .ready(let unchanged) = store.state else {
            return XCTFail("Expected work detail to remain ready")
        }
        XCTAssertEqual(unchanged.book.progress, 42)
        XCTAssertEqual(unchanged.resources.first(where: { $0.id == "resource-2" })?.progress, 75)
        XCTAssertEqual(unchanged.continueResource?.id, "resource-2")
        XCTAssertEqual(unchanged.chapters.map(\.state), [.read, .current])

        ReaderProgressPresentationCenter.shared.publish(
            namespaceKey: contentContext.namespaceKey,
            bookID: "reader-work",
            resourceID: "resource-1",
            position: try positionReport(
                href: "Text/all.xhtml",
                fragment: "one",
                percent: 55,
                chapterIndex: 0
            ),
            capturedAtEpochMillis: 1_500
        )

        guard case .ready(let reordered) = store.state else {
            return XCTFail("Expected work detail to remain ready")
        }
        XCTAssertEqual(reordered.book.progress, 55)
        XCTAssertEqual(reordered.continueResource?.id, "resource-2")
        XCTAssertEqual(reordered.chapters.map(\.state), [.current, .unread])
    }

    func testReaderProgressUsesPublicationReadingOrderPositionWhenHrefIsSplit() async throws {
        let initial = BookDetailContent(
            book: work("position-work"),
            description: nil,
            tags: [],
            seriesFacet: nil,
            authorFacets: [],
            resources: [
                BookResource(
                    id: "resource-position",
                    bookID: "position-work",
                    sourceNodeID: "media-position",
                    title: "Resource",
                    format: "EPUB",
                    sizeLabel: nil,
                    progress: nil,
                    isReadable: true,
                    isSelected: true
                )
            ],
            selectedResourceID: "resource-position",
            readingStatus: .unread,
            chapters: [
                BookChapter(
                    id: "chapter-1",
                    title: "Chapter 1",
                    progress: nil,
                    isCurrent: false,
                    href: "Text/part0003.xhtml",
                    sortOrder: 1,
                    readingOrderPosition: 3
                ),
                BookChapter(
                    id: "chapter-2",
                    title: "Chapter 2",
                    progress: nil,
                    isCurrent: false,
                    href: "Text/part0008_split_000.xhtml",
                    sortOrder: 2,
                    readingOrderPosition: 10
                ),
                BookChapter(
                    id: "chapter-3",
                    title: "Chapter 3",
                    progress: nil,
                    isCurrent: false,
                    href: "Text/part0009.xhtml",
                    sortOrder: 3,
                    readingOrderPosition: 13
                ),
            ]
        )
        let store = BookDetailStore(
            context: contentContext,
            client: ProgressContentClient(content: initial),
            bookID: "position-work",
            destination: .resource(resourceID: "resource-position"),
            onUnauthorized: {}
        )
        store.load()
        try await waitUntil {
            if case .ready = store.state { return true }
            return false
        }

        ReaderProgressPresentationCenter.shared.publish(
            namespaceKey: contentContext.namespaceKey,
            bookID: "position-work",
            resourceID: "resource-position",
            position: try positionReport(
                href: "Text/part0008_split_001.xhtml",
                position: 11,
                percent: 15.2,
                chapterIndex: 1
            ),
            capturedAtEpochMillis: 3_000
        )

        guard case .ready(let content) = store.state else {
            return XCTFail("Expected work detail to remain ready")
        }
        XCTAssertEqual(content.book.progress, 15.2)
        XCTAssertEqual(content.chapters.map(\.state), [.read, .current, .unread])
    }

    private func positionReport(
        href: String,
        fragment: String? = nil,
        position: Int? = nil,
        percent: Double,
        chapterIndex: Int
    ) throws -> ReaderPositionReport {
        let currentHref = fragment.map { "\(href)#\($0)" } ?? href
        var locations: [String: Any] = ["cssSelector": "#visible"]
        if let fragment { locations["fragments"] = [fragment] }
        if let position { locations["position"] = position }
        let locator: [String: Any] = [
            "href": href,
            "type": "application/xhtml+xml",
            "locations": locations,
            "text": ["highlight": ""],
        ]
        let data = try JSONSerialization.data(withJSONObject: locator, options: [.sortedKeys])
        let json = try XCTUnwrap(String(data: data, encoding: .utf8))
        return ReaderPositionReport(
            locator: try PublicKt.createReaderOpaqueLocator(payloadJson: json),
            presentation: ReaderPositionPresentation(
                displayPercent: percent,
                totalProgression: percent / 100,
                currentHref: currentHref,
                chapter: ReaderChapterPresentation(
                    href: currentHref,
                    title: "Chapter \(chapterIndex + 1)",
                    index: KotlinInt(int: Int32(chapterIndex)),
                    navigationKey: nil
                ),
                page: nil,
                playback: nil
            )
        )
    }

    private var contentContext: ContentRequestContext {
        ContentRequestContext(
            profileID: "profile",
            profileDisplayName: "Library",
            serverIdentity: "server",
            userID: "user",
            authorizationVersion: 1,
            baseURL: "https://books.example.com",
            acceptsInsecureTLS: false
        )
    }

    private func temporaryDirectory() -> URL {
        FileManager.default.temporaryDirectory
            .appendingPathComponent("ermao-content-tests-\(UUID().uuidString)", isDirectory: true)
    }

    private func groupingPage(name: String) -> GroupingPage {
        GroupingPage(
            groups: [
                LibraryGrouping(
                    id: "series",
                    kind: .series,
                    name: name,
                    bookCount: 1,
                    representativeBooks: []
                )
            ],
            page: 1,
            pageSize: 30,
            total: 1,
            totalPages: 1
        )
    }

    private func waitUntil(
        attempts: Int = 100,
        condition: @escaping @MainActor () async -> Bool
    ) async throws {
        for _ in 0..<attempts {
            if await condition() { return }
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTFail("Timed out waiting for asynchronous content state")
    }
}

private extension LibraryScopeState {
    var groupingNames: [String] {
        guard case .ready(let items, _) = results else { return [] }
        return items.compactMap {
            guard case .grouping(let grouping) = $0 else { return nil }
            return grouping.name
        }
    }
}

private extension LibraryResultItem {
    var bookValue: BookCard? {
        guard case .book(let book) = self else { return nil }
        return book
    }


    var groupingValue: LibraryGrouping? {
        guard case .grouping(let grouping) = self else { return nil }
        return grouping
    }
}

private actor FailingGroupingContentClient: ContentClient {
    private let error: ContentClientError

    init(error: ContentClientError) {
        self.error = error
    }

    func fetchContinueReading(context: ContentRequestContext) async throws -> ContinueReadingItem? { nil }
    func fetchRecentReading(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchRecentAdded(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchBooks(context: ContentRequestContext, query: BooksQuery) async throws -> BookPage { throw error }
    func fetchGroupings(context: ContentRequestContext, query: GroupingsQuery) async throws -> GroupingPage { throw error }
    func fetchFacet(context: ContentRequestContext, query: FacetQuery) async throws -> FacetPage { throw error }
    func fetchBookDetail(context: ContentRequestContext, query: BookDetailQuery) async throws -> BookDetailContent { throw error }
    func fetchCoverData(context: ContentRequestContext, reference: CoverReference) async throws -> Data { throw error }
}

private actor RacingContentClient: ContentClient {
    private(set) var booksRequestCount = 0
    private(set) var cancelledBooksRequestCount = 0

    func fetchContinueReading(context: ContentRequestContext) async throws -> ContinueReadingItem? { nil }
    func fetchRecentReading(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchRecentAdded(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }

    func fetchBooks(context: ContentRequestContext, query: BooksQuery) async throws -> BookPage {
        booksRequestCount += 1
        do {
            try await Task.sleep(for: query.filters.isEmpty ? .milliseconds(300) : .milliseconds(20))
        } catch {
            cancelledBooksRequestCount += 1
            throw error
        }
        let id = query.filters.isEmpty ? "unfiltered" : "filtered"
        return BookPage(books: [work(id)], page: 1, pageSize: query.pageSize, total: 1, totalPages: 1)
    }

    func fetchGroupings(context: ContentRequestContext, query: GroupingsQuery) async throws -> GroupingPage {
        GroupingPage(groups: [], page: 1, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchFacet(context: ContentRequestContext, query: FacetQuery) async throws -> FacetPage {
        FacetPage(facet: FacetIdentity(id: query.facetID, kind: query.kind, name: "Facet"), books: [], page: 1, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchBookDetail(context: ContentRequestContext, query: BookDetailQuery) async throws -> BookDetailContent { throw ContentClientError.inaccessible }
    func fetchCoverData(context: ContentRequestContext, reference: CoverReference) async throws -> Data { Data() }
}

private actor PaginationFailureContentClient: ContentClient {
    func fetchContinueReading(context: ContentRequestContext) async throws -> ContinueReadingItem? { nil }
    func fetchRecentReading(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchRecentAdded(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }

    func fetchBooks(context: ContentRequestContext, query: BooksQuery) async throws -> BookPage {
        guard query.page == 1 else { throw ContentClientError.offline }
        return BookPage(
            books: [work("page-1")],
            page: 1,
            pageSize: query.pageSize,
            total: 2,
            totalPages: 2
        )
    }

    func fetchGroupings(context: ContentRequestContext, query: GroupingsQuery) async throws -> GroupingPage {
        GroupingPage(groups: [], page: 1, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchFacet(context: ContentRequestContext, query: FacetQuery) async throws -> FacetPage {
        FacetPage(
            facet: FacetIdentity(id: query.facetID, kind: query.kind, name: "Facet"),
            books: [],
            page: 1,
            pageSize: query.pageSize,
            total: 0,
            totalPages: 1
        )
    }
    func fetchBookDetail(context: ContentRequestContext, query: BookDetailQuery) async throws -> BookDetailContent {
        throw ContentClientError.inaccessible
    }
    func fetchCoverData(context: ContentRequestContext, reference: CoverReference) async throws -> Data { Data() }
}

private actor MutableGroupingContentClient: ContentClient {
    private var seriesName = "Series 1"
    private(set) var seriesRequestCount = 0

    func setSeriesName(_ name: String) { seriesName = name }
    func fetchContinueReading(context: ContentRequestContext) async throws -> ContinueReadingItem? { nil }
    func fetchRecentReading(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchRecentAdded(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchBooks(context: ContentRequestContext, query: BooksQuery) async throws -> BookPage {
        BookPage(books: [], page: 1, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchGroupings(context: ContentRequestContext, query: GroupingsQuery) async throws -> GroupingPage {
        let name: String
        switch query.kind {
        case .series:
            seriesRequestCount += 1
            name = seriesName
        case .author:
            name = "Author 1"
        }
        let group = LibraryGrouping(
            id: query.kind == .series ? "series" : "author",
            kind: query.kind,
            name: name,
            bookCount: 1,
            representativeBooks: []
        )
        return GroupingPage(groups: [group], page: 1, pageSize: query.pageSize, total: 1, totalPages: 1)
    }
    func fetchFacet(context: ContentRequestContext, query: FacetQuery) async throws -> FacetPage {
        FacetPage(facet: FacetIdentity(id: query.facetID, kind: query.kind, name: "Facet"), books: [], page: 1, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchBookDetail(context: ContentRequestContext, query: BookDetailQuery) async throws -> BookDetailContent { throw ContentClientError.inaccessible }
    func fetchCoverData(context: ContentRequestContext, reference: CoverReference) async throws -> Data { Data() }
}

private actor ContentClientStub: ContentClient {
    func fetchContinueReading(context: ContentRequestContext) async throws -> ContinueReadingItem? { nil }
    func fetchRecentReading(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchRecentAdded(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchBooks(context: ContentRequestContext, query: BooksQuery) async throws -> BookPage {
        BookPage(books: [work("book-\(query.page)")], page: query.page, pageSize: query.pageSize, total: 1, totalPages: 1)
    }
    func fetchGroupings(context: ContentRequestContext, query: GroupingsQuery) async throws -> GroupingPage {
        GroupingPage(groups: [], page: query.page, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchFacet(context: ContentRequestContext, query: FacetQuery) async throws -> FacetPage {
        FacetPage(
            facet: FacetIdentity(id: query.facetID, kind: query.kind, name: "Facet"),
            books: [],
            page: query.page,
            pageSize: query.pageSize,
            total: 0,
            totalPages: 1
        )
    }
    func fetchBookDetail(context: ContentRequestContext, query: BookDetailQuery) async throws -> BookDetailContent {
        throw ContentClientError.inaccessible
    }
    func fetchCoverData(context: ContentRequestContext, reference: CoverReference) async throws -> Data { Data() }
}

private actor ProgressContentClient: ContentClient {
    let content: BookDetailContent

    init(content: BookDetailContent) {
        self.content = content
    }

    func fetchContinueReading(context: ContentRequestContext) async throws -> ContinueReadingItem? { nil }
    func fetchRecentReading(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchRecentAdded(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchBooks(context: ContentRequestContext, query: BooksQuery) async throws -> BookPage {
        BookPage(books: [], page: 1, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchGroupings(context: ContentRequestContext, query: GroupingsQuery) async throws -> GroupingPage {
        GroupingPage(groups: [], page: 1, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchFacet(context: ContentRequestContext, query: FacetQuery) async throws -> FacetPage {
        FacetPage(facet: FacetIdentity(id: query.facetID, kind: query.kind, name: "Facet"), books: [], page: 1, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchBookDetail(context: ContentRequestContext, query: BookDetailQuery) async throws -> BookDetailContent { content }
    func fetchCoverData(context: ContentRequestContext, reference: CoverReference) async throws -> Data { Data() }
}

private actor DetailBrowserContentClient: ContentClient {
    let resourceCount: Int
    private(set) var contentsRequestCount = 0
    private(set) var chapterRequestCount = 0

    init(resourceCount: Int) {
        self.resourceCount = resourceCount
    }

    func fetchContinueReading(context: ContentRequestContext) async throws -> ContinueReadingItem? { nil }
    func fetchRecentReading(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchRecentAdded(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchBooks(context: ContentRequestContext, query: BooksQuery) async throws -> BookPage {
        BookPage(books: [], page: 1, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchGroupings(context: ContentRequestContext, query: GroupingsQuery) async throws -> GroupingPage {
        GroupingPage(groups: [], page: 1, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchFacet(context: ContentRequestContext, query: FacetQuery) async throws -> FacetPage {
        FacetPage(
            facet: FacetIdentity(id: query.facetID, kind: query.kind, name: "Facet"),
            books: [],
            page: 1,
            pageSize: query.pageSize,
            total: 0,
            totalPages: 1
        )
    }
    func fetchBookDetail(context: ContentRequestContext, query: BookDetailQuery) async throws -> BookDetailContent {
        let resources = (1...resourceCount).map { index in
            BookResource(
                id: "resource-\(index)",
                bookID: query.bookID,
                sourceNodeID: "node-\(index)",
                title: "Volume \(index)",
                format: "EPUB",
                sizeLabel: nil,
                progress: index == 1 ? 40 : nil,
                isReadable: true,
                isSelected: index == 1
            )
        }
        return BookDetailContent(
            book: work(query.bookID),
            description: "Description",
            tags: ["Science Fiction"],
            seriesFacet: FacetIdentity(id: "series-1", kind: .series, name: "Hainish Cycle"),
            authorFacets: [FacetIdentity(id: "author-1", kind: .author, name: "Ursula K. Le Guin")],
            resources: resources,
            selectedResourceID: resources.first?.id,
            readingStatus: .reading,
            chapters: [],
            continueResourceID: "resource-1"
        )
    }
    func fetchBookContents(
        context: ContentRequestContext,
        bookID: String,
        sourceNodeID: String?,
        sort: BookContentSort,
        page: Int,
        pageSize: Int
    ) async throws -> BookContentsPage {
        contentsRequestCount += 1
        let root = contentEntry(id: "root", title: "Browser Work", kind: "FOLDER", hasChildren: true)
        let volume = contentEntry(
            id: "node-1",
            title: "Volume One",
            kind: "FILE",
            hasChildren: false,
            resourceID: "resource-1"
        )
        return BookContentsPage(
            bookID: bookID,
            currentSourceNodeID: nil,
            currentResourceID: nil,
            currentNode: root,
            currentResourceIDs: [],
            parentSourceNodeID: nil,
            breadcrumbs: [],
            entries: [volume],
            page: page,
            pageSize: pageSize,
            total: 1,
            totalPages: 1
        )
    }
    func fetchBookChapters(
        context: ContentRequestContext,
        bookID: String,
        resourceID: String,
        page: Int,
        pageSize: Int
    ) async throws -> BookChapterPage {
        chapterRequestCount += 1
        return BookChapterPage(
            resourceID: resourceID,
            chapters: [
                BookChapter(id: "chapter-1", title: "Opening", progress: nil, isCurrent: false, sortOrder: 1, state: .read),
                BookChapter(id: "chapter-2", title: "Arrival", progress: 40, isCurrent: true, sortOrder: 2, state: .current),
            ],
            page: page,
            pageSize: pageSize,
            total: 2,
            totalPages: 1
        )
    }

    func fetchResourceDetail(
        context: ContentRequestContext,
        bookID: String,
        resourceID: String,
        page: Int,
        pageSize: Int
    ) async throws -> BookResourceDetailPage {
        let chapterPage = try await fetchBookChapters(
            context: context,
            bookID: bookID,
            resourceID: resourceID,
            page: page,
            pageSize: pageSize
        )
        return BookResourceDetailPage(
            resourceID: resourceID,
            units: chapterPage.chapters.map { chapter in
                BookResourceDetailUnit(
                    id: chapter.id, title: chapter.title, unitType: "chapter", assetID: nil,
                    href: chapter.href, sortOrder: chapter.sortOrder, pageNumber: nil, previewURL: nil,
                    level: 0, durationMillis: nil, discNumber: nil, trackNumber: nil,
                    chapterState: chapter.state
                )
            },
            page: chapterPage.page,
            pageSize: chapterPage.pageSize,
            total: chapterPage.total,
            totalPages: chapterPage.totalPages,
            chapterCount: chapterPage.total,
            currentHref: chapterPage.chapters.first(where: \.isCurrent)?.href,
            currentChapterSortOrder: chapterPage.chapters.first(where: \.isCurrent)?.sortOrder,
            currentPageNumber: nil,
            progress: chapterPage.chapters.first(where: \.isCurrent)?.progress ?? 0
        )
    }
    func fetchCoverData(context: ContentRequestContext, reference: CoverReference) async throws -> Data { Data() }

    private func contentEntry(
        id: String,
        title: String,
        kind: String,
        hasChildren: Bool,
        resourceID: String? = nil
    ) -> BookContentEntry {
        BookContentEntry(
            sourceNodeID: id,
            parentSourceNodeID: nil,
            name: title,
            title: title,
            description: nil,
            kind: kind,
            physicalKind: kind == "FOLDER" ? "DIRECTORY" : "FILE",
            sizeBytes: nil,
            hasChildren: hasChildren,
            resourceID: resourceID,
            representativeResourceID: resourceID,
            cover: nil
        )
    }
}

private func work(_ id: String) -> BookCard {
    BookCard(
        id: id,
        title: "Title \(id)",
        author: "Author",
        cover: nil,
        progress: nil
    )
}

private actor RefreshContentClient: ContentClient {
    func fetchContinueReading(context: ContentRequestContext) async throws -> ContinueReadingItem? { nil }
    func fetchRecentReading(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    func fetchRecentAdded(context: ContentRequestContext, limit: Int) async throws -> [BookCard] { [] }
    private(set) var queries: [BooksQuery] = []
    private var bookContinuations: [Int: CheckedContinuation<BookPage, Error>] = [:]
    private var optionContinuations: [Int: CheckedContinuation<[LibrarySourceOption], Error>] = [:]
    private(set) var optionCount = 0
    private(set) var cancelledOptions = 0
    var bookCount: Int { queries.count }
    func hasRequests(options: Int, books: Int) -> Bool { optionCount == options && queries.count == books }

    func fetchLibraryOptions(context: ContentRequestContext) async throws -> [LibrarySourceOption] {
        let index = optionCount
        optionCount += 1
        let result: [LibrarySourceOption] = try await withCheckedThrowingContinuation { optionContinuations[index] = $0 }
        if Task.isCancelled { cancelledOptions += 1 }
        return result
    }
    func fetchBooks(context: ContentRequestContext, query: BooksQuery) async throws -> BookPage {
        let index = queries.count
        queries.append(query)
        return try await withCheckedThrowingContinuation { bookContinuations[index] = $0 }
    }
    func finishOptions(_ index: Int, options: [LibrarySourceOption] = [], error: ContentClientError? = nil) {
        guard let continuation = optionContinuations.removeValue(forKey: index) else { return }
        if let error { continuation.resume(throwing: error) } else { continuation.resume(returning: options) }
    }
    func finishBooks(_ index: Int, error: ContentClientError? = nil, id: String = "fresh", totalPages: Int = 1) {
        guard let continuation = bookContinuations.removeValue(forKey: index) else { return }
        if let error { continuation.resume(throwing: error) } else {
            continuation.resume(returning: BookPage(books: [work(id)], page: queries[index].page, pageSize: 24,
                                                    total: totalPages, totalPages: totalPages))
        }
    }
    func fetchGroupings(context: ContentRequestContext, query: GroupingsQuery) async throws -> GroupingPage {
        GroupingPage(groups: [], page: query.page, pageSize: query.pageSize, total: 0, totalPages: 1)
    }
    func fetchFacet(context: ContentRequestContext, query: FacetQuery) async throws -> FacetPage {
        FacetPage(
            facet: FacetIdentity(id: query.facetID, kind: query.kind, name: "Facet"),
            books: [],
            page: query.page,
            pageSize: query.pageSize,
            total: 0,
            totalPages: 1
        )
    }
    func fetchBookDetail(context: ContentRequestContext, query: BookDetailQuery) async throws -> BookDetailContent {
        throw ContentClientError.inaccessible
    }
    func fetchCoverData(context: ContentRequestContext, reference: CoverReference) async throws -> Data { Data() }
}

extension ContentStoreTests {
    func testDetailExpansionKeepsHeaderAndScrollExtent() async throws {
        var frames: [String: CGRect] = [:]
        func content(_ expanded: Bool) -> AnyView {
            AnyView(VStack(alignment: .leading, spacing: 0) {
                HStack {
                    Color.red.aspectRatio(BookCoverLayout.aspectRatio, contentMode: .fit)
                        .frame(width: BookCoverLayout.horizontalCardWidth)
                        .bookContentAnchor("cover")
                    BookIdentityTitle(title: "A book title", role: .sectionTitle)
                        .bookContentAnchor("title")
                }
                Text(String(repeating: "长篇简介，随屏幕宽度换行。", count: 80))
                    .lineLimit(expanded ? nil : 3).fixedSize(horizontal: false, vertical: true)
                Color.blue.frame(height: 600).bookContentAnchor("contents")
            }.coordinateSpace(name: "book-content-scroll")
                .onPreferenceChange(BookContentAnchorFrames.self) { frames = $0 })
        }
        let controller = BookDetailScrollView<AnyView>.Controller(content: content(false))
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = controller
        window.isHidden = false
        defer { window.isHidden = true; window.rootViewController = nil }
        let scroll = try XCTUnwrap(controller.view.subviews.compactMap { $0 as? UIScrollView }.first)
        var collapsedHeight: CGFloat?
        for expanded in [false, true, false] {
            let previousHeight = scroll.contentSize.height
            controller.host.rootView = content(expanded)
            controller.view.setNeedsLayout()
            for _ in 0..<50 {
                if let bottom = frames["contents"]?.maxY, scroll.contentSize.height != previousHeight,
                   abs(scroll.contentSize.height - bottom) < 1 { break }
                try await Task.sleep(for: .milliseconds(10))
            }
            if let collapsedHeight {
                if expanded { XCTAssertGreaterThan(scroll.contentSize.height, collapsedHeight) }
                else { XCTAssertEqual(scroll.contentSize.height, collapsedHeight, accuracy: 1) }
            } else { collapsedHeight = scroll.contentSize.height }
            let cover = try XCTUnwrap(frames["cover"])
            let title = try XCTUnwrap(frames["title"])
            let bottom = try XCTUnwrap(frames["contents"]).maxY
            XCTAssertEqual(cover.height, BookCoverLayout.horizontalCardHeight, accuracy: 1)
            XCTAssertEqual(cover.minY, 0, accuracy: 1)
            XCTAssertEqual(title.midY, cover.midY, accuracy: 1)
            XCTAssertEqual(scroll.contentSize.height, bottom, accuracy: 1)
        }
    }
}
