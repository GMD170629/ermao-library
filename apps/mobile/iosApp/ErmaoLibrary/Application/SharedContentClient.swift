import Foundation
@preconcurrency import ErmaoShared

/// iOS adapter for the resource-first shared library contract.
actor SharedContentClient: ContentClient, ReaderVolumeProviding {
    private let repository: any ErmaoShared.ContentRepository

    init(repository: any ErmaoShared.ContentRepository) {
        self.repository = repository
    }

    func fetchContinueReading(context: ContentRequestContext) async throws -> ContinueReadingItem? {
        let result = try await repository.loadContinueReading(context: sharedContext(context))
        let item: ErmaoShared.ContinueReadingItem? = try contentValue(result)
        guard let item else { return nil }
        return ContinueReadingItem(
            book: BookCard(
                id: item.bookId,
                title: item.title,
                author: item.author,
                cover: cover(item.coverUrl),
                progress: item.progress
            ),
            resourceTitle: item.resourceTitle,
            positionLabel: item.narrator ?? item.chapter,
            readerType: item.readerType,
            resumeResourceID: item.resumeResourceId,
            lastReadAt: item.lastReadAt.flatMap { raw in
                (try? Date.ISO8601FormatStyle(includingFractionalSeconds: true).parse(raw))
                    ?? (try? Date.ISO8601FormatStyle().parse(raw))
            }
        )
    }

    func fetchDownloaded(context: ContentRequestContext, limit: Int) async throws -> [BookCard] {
        let result = try await repository.loadDownloaded(context: context.sharedContentContext, limit: Int32(limit))
        let values: [ErmaoShared.BookSummary] = try contentValue(result)
        return values.map(mapBook)
    }

    func fetchRecentReading(context: ContentRequestContext, limit: Int) async throws -> [BookCard] {
        let result = try await repository.loadRecentReading(context: sharedContext(context), limit: Int32(limit))
        let values: [ErmaoShared.BookSummary] = try contentValue(result)
        return values.map(mapBook)
    }

    func fetchRecentAdded(context: ContentRequestContext, limit: Int) async throws -> [BookCard] {
        let result = try await repository.loadRecentAdded(context: sharedContext(context), limit: Int32(limit))
        let values: [ErmaoShared.BookSummary] = try contentValue(result)
        return values.map(mapBook)
    }

    func fetchBooks(context: ContentRequestContext, query: BooksQuery) async throws -> BookPage {
        let result = try await repository.loadBooks(context: sharedContext(context), query: sharedBooksQuery(query))
        let payload: ErmaoShared.LibraryPage<ErmaoShared.BookSummary> = try contentValue(result)
        return BookPage(
            books: try mapBooks(payload.items),
            page: Int(payload.page),
            pageSize: Int(payload.pageSize),
            total: Int(payload.total),
            totalPages: Int(payload.totalPages)
        )
    }

    func fetchLibraryOptions(context: ContentRequestContext) async throws -> [LibrarySourceOption] {
        let result = try await repository.loadLibraryOptions(context: sharedContext(context))
        let values: [ErmaoShared.LibraryOption] = try contentValue(result)
        return values.map { LibrarySourceOption(id: $0.id, name: $0.name) }
    }

    func fetchTagSuggestions(
        context: ContentRequestContext,
        query: String,
        limit: Int
    ) async throws -> [LibraryTagSuggestion] {
        let result = try await repository.loadTagOptions(
            context: sharedContext(context),
            query: query,
            limit: Int32(limit)
        )
        let page: ErmaoShared.LibraryTagOptionPage = try contentValue(result)
        return page.options.map {
            LibraryTagSuggestion(value: $0.value, label: $0.label, count: Int($0.count))
        }
    }

    func fetchGroupings(context: ContentRequestContext, query: GroupingsQuery) async throws -> GroupingPage {
        let result = try await repository.loadGroupings(context: sharedContext(context), query: sharedGroupingQuery(query))
        let payload: ErmaoShared.LibraryPage<ErmaoShared.GroupingSummary> = try contentValue(result)
        return GroupingPage(
            groups: try payload.items.map { rawValue in
                guard let group = rawValue as? ErmaoShared.GroupingSummary else {
                    throw ContentClientError.invalidResponse
                }
                return LibraryGrouping(
                    id: group.id,
                    kind: query.kind,
                    name: group.name,
                    bookCount: Int(group.bookCount),
                    representativeBooks: group.representativeBooks.map(mapBook)
                )
            },
            page: Int(payload.page),
            pageSize: Int(payload.pageSize),
            total: Int(payload.total),
            totalPages: Int(payload.totalPages)
        )
    }

    func fetchFacet(context: ContentRequestContext, query: FacetQuery) async throws -> FacetPage {
        let result = try await repository.loadFacet(context: sharedContext(context), query: sharedFacetQuery(query))
        let payload: ErmaoShared.FacetPage = try contentValue(result)
        return FacetPage(
            facet: mapFacet(payload.facet),
            books: try mapBooks(payload.books.items),
            page: Int(payload.books.page),
            pageSize: Int(payload.books.pageSize),
            total: Int(payload.books.total),
            totalPages: Int(payload.books.totalPages)
        )
    }

    func fetchBookDetail(context: ContentRequestContext, query: BookDetailQuery) async throws -> BookDetailContent {
        let result = try await repository.loadBookDetail(
            context: sharedContext(context),
            query: ErmaoShared.BookDetailQuery(bookId: query.bookID, resourceId: query.resourceID)
        )
        let value: ErmaoShared.BookDetailSummary = try contentValue(result)
        let selectedResourceID = query.resourceID
        let resources = value.resources.filter { !$0.hidden && $0.bookId == value.id }
            .map { mapResource($0, selectedResourceID: selectedResourceID) }
        let selectedProgress = value.continueResourceProgress > 0 ? value.continueResourceProgress : nil
        let readingStatus: LibraryReadingStatus = if value.completed { .finished } else if resources.contains(where: { ($0.progress ?? 0) > 0 }) { .reading } else { .unread }
        return BookDetailContent(
            book: BookCard(
                id: value.id,
                title: value.title,
                author: value.author,
                cover: cover(value.coverUrl),
                progress: selectedProgress
            ),
            description: value.description_,
            externalEntries: value.externalEntries.map { Self.mapExternalEntry($0) },
            tags: value.tags,
            seriesFacet: value.seriesFacet.map(mapFacet),
            seriesIndex: value.seriesIndex?.doubleValue,
            authorFacets: value.authorFacets.map(mapFacet),
            resources: resources,
            selectedResourceID: selectedResourceID,
            readingStatus: readingStatus,
            chapters: [],
            rootSourceNodeID: value.sourceNodeId,
            continueResourceID: value.continueResourceId,
            metadataPending: value.metadataPending,
            metadataState: value.metadataState,
            metadataOnlineState: value.metadataOnlineState,
            failedResourceImportCount: Int(value.failedResourceImportCount),
            failedFileImportCount: Int(value.failedFileImportCount)
        )
    }

    func readerVolumes(context: ContentRequestContext, bookID: String, cached: String?) async throws -> ErmaoShared.ReaderVolumeList? {
        let directory = ErmaoShared.ReaderVolumeDirectory(repository: repository, context: sharedContext(context), bookId: bookID)
        return try await directory.volumes(cached: cached)
    }

    func readerVolumeChapters(context: ContentRequestContext, bookID: String, resourceID: String,
                              page: Int, cached: String?) async throws -> ErmaoShared.ReaderVolumeChapters? {
        let directory = ErmaoShared.ReaderVolumeDirectory(repository: repository, context: sharedContext(context), bookId: bookID)
        return try await directory.chapters(resourceId: resourceID, page: Int32(page), cached: cached)
    }

    func fetchBookResources(context: ContentRequestContext, bookID: String, page: Int, pageSize: Int) async throws -> BookResourcePage {
        let result = try await repository.loadBookResources(
            context: sharedContext(context),
            query: ErmaoShared.BookResourcePageQuery(bookId: bookID, page: Int32(page), pageSize: Int32(pageSize))
        )
        let value: ErmaoShared.BookResourcePage = try contentValue(result)
        return BookResourcePage(
            resources: value.resources.filter { !$0.hidden && $0.bookId == bookID }
                .map { mapResource($0, selectedResourceID: nil) },
            page: Int(value.page),
            total: Int(value.total),
            totalPages: Int(value.totalPages)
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
        let result = try await repository.loadBookContents(
            context: sharedContext(context),
            query: ErmaoShared.BookContentsQuery(
                bookId: bookID,
                sourceNodeId: sourceNodeID,
                sort: sharedContentSort(sort),
                page: Int32(page),
                pageSize: Int32(pageSize)
            )
        )
        let value: ErmaoShared.BookContentsPage = try contentValue(result)
        return BookContentsPage(
            bookID: value.bookId,
            currentSourceNodeID: value.currentSourceNodeId,
            currentResourceID: value.currentResourceId,
            currentNode: mapContentEntry(value.currentNode),
            currentResourceIDs: value.currentResourceIds,
            parentSourceNodeID: value.parentSourceNodeId,
            breadcrumbs: value.breadcrumbs.map(mapContentEntry),
            entries: value.entries.map(mapContentEntry),
            page: Int(value.page),
            pageSize: Int(value.pageSize),
            total: Int(value.total),
            totalPages: Int(value.totalPages)
        )
    }

    func fetchBookChapters(
        context: ContentRequestContext,
        bookID: String,
        resourceID: String,
        page: Int,
        pageSize: Int
    ) async throws -> BookChapterPage {
        let result = try await repository.loadResourceReadingUnits(
            context: sharedContext(context),
            query: ErmaoShared.ResourceReadingUnitsQuery(
                bookId: bookID,
                resourceId: resourceID,
                page: Int32(page),
                pageSize: Int32(pageSize)
            )
        )
        let value: ErmaoShared.ResourceReadingUnitsPage = try contentValue(result)
        let states = chapterStates(value)
        let chapters = value.units.enumerated().compactMap { index, unit -> BookChapter? in
            guard unit.unitType.lowercased() == "chapter" else { return nil }
            let sortOrder = Int(unit.sortOrder)
            let state = states[index]
            return BookChapter(
                id: unit.id,
                title: unit.title ?? String(
                    format: String(localized: "work.chapter.fallback.format"),
                    locale: .current,
                    (page - 1) * pageSize + index + 1
                ),
                progress: state == .current ? value.progress : nil,
                isCurrent: state == .current,
                navigationKey: unit.metadata.navigationKey,
                href: unit.href,
                sortOrder: sortOrder,
                readingOrderPosition: unit.metadata.readingOrderPosition?.intValue,
                state: state
            )
        }
        return BookChapterPage(
            resourceID: value.resourceId,
            chapters: chapters,
            page: Int(value.page),
            pageSize: Int(value.pageSize),
            total: Int(value.total),
            totalPages: Int(value.totalPages)
        )
    }

    private func chapterStates(_ page: ErmaoShared.ResourceReadingUnitsPage) -> [ChapterReadingState] {
        ErmaoShared.PublicKt.resolveReaderChapterStates(
            units: page.units.map { ErmaoShared.ReaderChapterUnit(
                href: $0.href, sortOrder: $0.sortOrder,
                readingOrderPosition: $0.metadata.readingOrderPosition,
                navigationKey: $0.metadata.navigationKey
            ) },
            currentSortOrder: page.currentChapterSortOrder,
            progressPercent: page.progress
        ).map { $0 == .current ? .current : ($0 == .read ? .read : .unread) }
    }

    func fetchResourceDetail(
        context: ContentRequestContext,
        bookID: String,
        resourceID: String,
        page: Int,
        pageSize: Int
    ) async throws -> BookResourceDetailPage {
        let result = try await repository.loadResourceReadingUnits(
            context: sharedContext(context),
            query: ErmaoShared.ResourceReadingUnitsQuery(
                bookId: bookID,
                resourceId: resourceID,
                page: Int32(page),
                pageSize: Int32(pageSize)
            )
        )
        let value: ErmaoShared.ResourceReadingUnitsPage = try contentValue(result)
        let currentSortOrder = value.currentChapterSortOrder?.intValue
        let states = chapterStates(value)
        let units = value.units.enumerated().map { index, unit in
            let sortOrder = Int(unit.sortOrder)
            let chapterState: ChapterReadingState? = if unit.unitType.lowercased() != "chapter" {
                nil
            } else {
                states[index]
            }
            return BookResourceDetailUnit(
                id: unit.id,
                navigationKey: unit.metadata.navigationKey,
                title: unit.title ?? "",
                unitType: unit.unitType,
                assetID: unit.assetId,
                href: unit.href,
                sortOrder: sortOrder,
                pageNumber: unit.metadata.pageNumber?.intValue,
                previewURL: unit.previewUrl,
                level: unit.metadata.level?.intValue,
                durationMillis: unit.durationMillis?.int64Value,
                discNumber: unit.discNumber?.intValue,
                trackNumber: unit.trackNumber?.intValue,
                chapterState: chapterState,
                startMillis: unit.startMillis?.int64Value
            )
        }
        return BookResourceDetailPage(
            resourceID: value.resourceId,
            units: units,
            page: Int(value.page),
            pageSize: Int(value.pageSize),
            total: Int(value.total),
            totalPages: Int(value.totalPages),
            chapterCount: value.chapterCount?.intValue,
            currentHref: value.currentHref,
            currentChapterSortOrder: currentSortOrder,
            currentPageNumber: value.currentPageNumber?.intValue,
            progress: value.progress
        )
    }

    func fetchCoverData(context: ContentRequestContext, reference: CoverReference) async throws -> Data {
        let result = try await repository.loadCover(context: sharedContext(context), apiPath: reference.path, etag: nil)
        let value: ErmaoShared.AuthenticatedCover = try contentValue(result)
        return value.bytes.foundationData()
    }

    private func sharedContext(_ value: ContentRequestContext) -> ErmaoShared.ContentRequestContext {
        value.sharedContentContext
    }

    private func sharedBooksQuery(_ query: BooksQuery) -> ErmaoShared.BooksQuery {
        ErmaoShared.BooksQuery(
            query: query.query, libraryId: query.libraryID, sort: query.sort.shared, viewMode: .grid,
            filters: ErmaoShared.PublicKt.createLibraryFilters(
                readingStatus: query.filters.readingStatus?.shared, downloadedOnly: query.filters.downloadedOnly
            ), page: Int32(query.page), pageSize: Int32(query.pageSize)
        )
    }

    private func sharedGroupingQuery(_ query: GroupingsQuery) -> ErmaoShared.GroupingQuery {
        ErmaoShared.GroupingQuery(kind: sharedFacetKind(query.kind), query: query.query, page: Int32(query.page), pageSize: Int32(query.pageSize))
    }

    private func sharedFacetQuery(_ query: FacetQuery) -> ErmaoShared.FacetQuery {
        ErmaoShared.FacetQuery(kind: sharedFacetKind(query.kind), facetId: query.facetID, sort: sharedFacetSort(query.sort), page: Int32(query.page), pageSize: Int32(query.pageSize))
    }

    private func sharedContentSort(_ sort: BookContentSort) -> ErmaoShared.BookContentSort {
        switch sort {
        case .nameAscending: .nameascending
        case .nameDescending: .namedescending
        case .updatedDescending: .updateddescending
        case .updatedAscending: .updatedascending
        case .typeAscending: .typeascending
        case .sizeDescending: .sizedescending
        }
    }

    private func contentValue<Value>(_ result: any ErmaoShared.ContentResult) throws -> Value {
        if let failure = result as? ErmaoShared.ContentResultFailure { throw mapError(failure.error) }
        guard let content = result as? ErmaoShared.ContentResultContent<AnyObject>, let value = content.value as? Value else { throw ContentClientError.invalidResponse }
        return value
    }

    private func mapError(_ error: ErmaoShared.AppError) -> ContentClientError {
        switch error.kind.name {
        case "Unauthorized": .unauthorized
        case "Forbidden", "NotFoundOrUnavailable", "Gone": .inaccessible
        case "NetworkUnavailable", "Timeout", "ServiceUnavailable": .offline
        case "ProtocolViolation": .invalidResponse
        default: .transport
        }
    }

    private func mapBook(_ value: ErmaoShared.BookSummary) -> BookCard {
        BookCard(id: value.id, title: value.title, author: value.author, cover: cover(value.coverUrl), progress: value.progress > 0 ? value.progress : nil, completed: value.completed?.boolValue)
    }

    private func mapBooks(_ values: [Any]) throws -> [BookCard] {
        try values.map { value in
            guard let book = value as? ErmaoShared.BookSummary else {
                throw ContentClientError.invalidResponse
            }
            return mapBook(book)
        }
    }

    private func mapResource(_ value: ErmaoShared.Resource, selectedResourceID: String?) -> BookResource {
        BookResource(
            id: value.id, bookID: value.bookId, sourceNodeID: value.sourceNodeId, title: value.title,
            description: value.description_,
            externalEntries: value.externalEntries.map { Self.mapExternalEntry($0) },
            format: value.format, readerType: value.readerType,
            resourceIndex: value.resourceIndex?.doubleValue, cover: cover(value.coverUrl),
            sizeLabel: ByteCountFormatter.string(fromByteCount: value.sizeBytes, countStyle: .file),
            sizeBytes: value.sizeBytes,
            progress: value.progress > 0 ? value.progress : nil, isReadable: value.readable,
            isSelected: value.id == selectedResourceID, sortOrder: Int(value.sortOrder),
            publisher: value.publisher, publishedAt: value.publishedAt, language: value.language,
            isbn: value.isbn, identifier: value.identifier, narrator: value.narrator,
            pageCount: value.pageCount?.intValue, chapterCount: value.chapterCount?.intValue, metadataSource: nil,
            kindleSendAvailable: value.kindleSendAvailable,
            assets: value.assets.map { Self.mapResourceAsset($0) },
            importStatus: value.importStatus
        )
    }

    nonisolated static func mapExternalEntry(_ entry: ErmaoShared.ExternalEntry) -> ExternalEntryContent {
        ExternalEntryContent(
            providerID: entry.providerId, externalID: entry.externalId,
            providerName: entry.providerName, url: entry.url
        )
    }

    nonisolated static func mapResourceAsset(_ asset: ErmaoShared.Asset) -> ResourceAsset {
        ResourceAsset(
            id: asset.id, resourceID: asset.resourceId,
            path: asset.path ?? "", role: asset.role, mimeType: asset.mimeType,
            sizeBytes: asset.sizeBytes, displaySize: asset.displaySize,
            sortOrder: asset.sortOrder?.intValue, url: asset.url, downloadURL: asset.downloadUrl
        )
    }

    private func mapContentEntry(_ value: ErmaoShared.BookContentEntry) -> BookContentEntry {
        BookContentEntry(
            sourceNodeID: value.sourceNodeId,
            parentSourceNodeID: value.parentSourceNodeId,
            name: value.name,
            title: value.title,
            description: value.description_,
            kind: value.kind,
            physicalKind: value.physicalKind,
            sizeBytes: value.sizeBytes?.int64Value,
            hasChildren: value.hasChildren,
            resourceID: value.resourceId,
            representativeResourceID: value.representativeResourceId,
            cover: value.coverUrl.flatMap(cover)
        )
    }

    private func cover(_ path: String) -> CoverReference? { path.isEmpty ? nil : CoverReference(path: path) }

    private func mapFacet(_ value: ErmaoShared.AppliedFacet) -> FacetIdentity {
        FacetIdentity(id: value.id, kind: value.kind.name == "Series" ? .series : .author, name: value.name)
    }

    private func sharedFacetKind(_ value: FacetKind) -> ErmaoShared.FacetKind { value == .series ? .series : .author }

    private func sharedFacetSort(_ value: LibraryFacetSort) -> ErmaoShared.FacetSort {
        switch value { case .seriesIndex: .seriesindex; case .recentRead: .recentlyread }
    }

}

extension ContentRequestContext {
    var sharedContentContext: ErmaoShared.ContentRequestContext {
        ErmaoShared.PublicKt.createContentRequestContext(
            profileId: profileID, displayName: profileDisplayName, baseUrl: baseURL,
            serverIdentity: serverIdentity, acceptsInsecureTls: acceptsInsecureTLS,
            userId: userID, authorizationVersion: authorizationVersion
        )
    }
}
