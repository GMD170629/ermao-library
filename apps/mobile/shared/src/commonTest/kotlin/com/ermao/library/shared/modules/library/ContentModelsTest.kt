package com.ermao.library.shared.modules.library

import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.modules.reader.ReaderVolumeDirectory
import com.ermao.library.shared.modules.reader.ReaderVolumeChapter
import com.ermao.library.shared.modules.reader.ReaderVolumeChapters
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetChapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking

class ContentModelsTest {
    @Test fun titleBreakPreservesOriginalSpacingAndExplicitNewlines() {
        assertEquals(5, bookSubtitleBreakOffset("水星播种：王晋康科幻中篇系列"))
        assertEquals(4, bookSubtitleBreakOffset("🌙: Moon"))
        assertEquals(6, bookSubtitleBreakOffset("Sky:  Blue"))
        for (title in listOf("Book", "10:30", "https://books.example", "Title： ", "：Subtitle", "书名：副题\n下卷")) {
            assertEquals(0, bookSubtitleBreakOffset(title))
        }
    }

    @Test
    fun recentPreviewOnlyOmitsTheExactFeaturedId() {
        val history = listOf("a", "b", "A", "c")
        assertEquals(listOf("a", "b", "c"), history.filter { isAdditionalRecentBook(it, "A") })
        assertEquals(history, history.filter { isAdditionalRecentBook(it, null) })
        assertEquals(history, history.filter { isAdditionalRecentBook(it, "other") })
    }

    @Test fun missingAuthorsHaveNoDisplayPlaceholder() {
        listOf(null, "", "  ", "\n\t", "未知作者", " 未知作者 ").forEach {
            assertEquals("", AuthorDisplay.label(it))
        }
        assertEquals("余华", AuthorDisplay.label(" 余华 "))
        assertEquals("Ursula K. Le Guin", AuthorDisplay.label("Ursula K. Le Guin"))
    }

    @Test
    fun readingResourceTitleKeepsTheOriginalTextUnlessItRepeatsTheBookIdentity() {
        val title = "Book: Subtitle"
        val author = "Author"
        val volume = "  Book_Subtitle 02 - Author  "
        assertEquals(title, readingResourceTitle("  BOOK_Subtitle - author  ", title, author))
        assertEquals(title, readingResourceTitle("book：Subtitle", title, author))
        assertEquals(volume, readingResourceTitle(volume, title, author))
        assertEquals("Book_Subtitle - Other", readingResourceTitle("Book_Subtitle - Other", title, author))
        assertEquals("  ", readingResourceTitle("  ", title, author))
        assertEquals(volume, readingResourceTitle(volume, "", author))
    }

    @Test
    fun positionTakesPriorityAndAnEquivalentResourceTitleIsNotRepeated() {
        assertEquals(
            "Chapter 12",
            selectContinuePositionLabel(
                bookTitle = "A Very Long Book Title",
                positionLabel = " Chapter 12 ",
                resourceTitle = "Resource 2",
            ),
        )
        assertNull(
            selectContinuePositionLabel(
                bookTitle = "A Very Long Book Title",
                positionLabel = null,
                resourceTitle = "  A Very Long Book Title  ",
            ),
        )
        assertEquals(
            "Resource 2",
            selectContinuePositionLabel(
                bookTitle = "A Very Long Book Title",
                positionLabel = null,
                resourceTitle = "Resource 2",
            ),
        )
        assertEquals(
            "01",
            selectContinuePositionLabel(
                bookTitle = "A Very Long Book Title",
                positionLabel = "A Very Long Book Title 01",
                resourceTitle = null,
            ),
        )
        assertNull(
            selectContinuePositionLabel(
                bookTitle = "A Very Long Book Title",
                positionLabel = " A Very Long Book Title ",
                resourceTitle = null,
            ),
        )
    }

    @Test
    fun filenameRepeatingTheTitleAndAuthorDoesNotDisplaceARealPositionOrVolume() {
        val title = "水星播种 : 王晋康科幻中篇系列"
        val author = "王晋康"
        val filename = "水星播种_王晋康科幻中篇系列 - 王晋康"

        assertNull(selectContinuePositionLabel(title, null, filename, author))
        assertNull(selectContinuePositionLabel(title, filename, "水星播种：王晋康科幻中篇系列", author))
        assertEquals("第二卷", selectContinuePositionLabel(title, filename, "第二卷", author))
        assertEquals("第一章", selectContinuePositionLabel(title, "第一章", filename, author))
        assertEquals(filename, selectContinuePositionLabel(title, null, filename))
        assertEquals(filename, selectContinuePositionLabel(title, null, filename, "另一位作者"))
        val chapter = "水星播种_王晋康科幻中篇系列 02 - 王晋康"
        assertEquals(chapter, selectContinuePositionLabel(title, chapter, null, author))
    }

    @Test
    fun titlePrefixesNeedAnExplicitBoundaryAndFullAuthorMatch() {
        assertNull(selectContinuePositionLabel("Book", "Book - Author", null, "Author"))
        assertEquals("Bookish 05", selectContinuePositionLabel("Book", "Bookish 05", null))
        assertEquals("Book01", selectContinuePositionLabel("Book", "Book01", null))
        assertEquals("Chapter 2", selectContinuePositionLabel("Book", "Book — Chapter 2", null))
        assertEquals("Author's note", selectContinuePositionLabel("Book", "Book - Author's note", null, "Author"))
    }

    @Test fun coverSizeIsCanonicalWithoutChangingOtherAssetsOrQueryValues() {
        listOf("/api/books/a/cover", "/api/resources/a%2Fb/cover", "/api/books/a/source-nodes/node/cover").forEach { path ->
            val expected = "$path?v=7&resourceId=a%2Fb&size=small"
            assertEquals(expected, smallCoverRequestPath("$path?size=medium&v=7&size=large&resourceId=a%2Fb"))
            assertEquals(expected, smallCoverRequestPath(expected))
            assertEquals("$path?size=small", smallCoverRequestPath(path))
        }
        listOf("/api/resources/a/previews/1?size=large", "/api/resources/a/content", "content://local/cover",
            "https://external.example/cover.jpg", "", "/api/books/a/cover-invalid").forEach { path ->
            assertEquals(path, smallCoverRequestPath(path))
        }
        // Preserve invalid fragments for the existing authenticated transport to reject; do not weaken validation.
        assertEquals("/api/books/a/cover?size=small#preview", smallCoverRequestPath("/api/books/a/cover#preview"))
    }

    @Test
    fun queryFingerprintDoesNotIncludePage() {
        val first = BooksQuery(
            query = "  三体  ",
            filters = LibraryFilters(readingStatus = ReadingStatus.Reading),
            page = 1,
        )
        val second = first.copy(
            page = 3,
        )

        assertEquals(first.fingerprint(), second.fingerprint())
    }

    @Test
    fun facetSortDefaultsAreFixedByFacetKind() {
        assertEquals(
            FacetSort.SeriesIndex,
            FacetQuery(com.ermao.library.shared.modules.library.domain.FacetKind.Series, "series-1").sort,
        )
        assertEquals(
            FacetSort.RecentlyRead,
            FacetQuery(com.ermao.library.shared.modules.library.domain.FacetKind.Author, "author-1").sort,
        )
    }

    @Test
    fun swiftFriendlyFilterFactoryProducesSingleReadingStatus() {
        val filters = createLibraryFilters(readingStatus = ReadingStatus.Reading)

        assertEquals(ReadingStatus.Reading, filters.readingStatus)
    }

    @Test
    fun bookContentSortsMatchWebQueryContract() {
        assertEquals("name" to "asc", BookContentSort.NameAscending.toWirePair())
        assertEquals("name" to "desc", BookContentSort.NameDescending.toWirePair())
        assertEquals("updated" to "desc", BookContentSort.UpdatedDescending.toWirePair())
        assertEquals("updated" to "asc", BookContentSort.UpdatedAscending.toWirePair())
        assertEquals("type" to "asc", BookContentSort.TypeAscending.toWirePair())
        assertEquals("size" to "desc", BookContentSort.SizeDescending.toWirePair())
    }

    @Test
    fun directoryDoesNotAcquireItsRepresentativeResourcesIdentity() {
        assertEquals(BookContentTarget.Directory("node"), bookContentTarget(node("FOLDER")))
    }

    @Test
    fun physicalFolderBoundToResourceOpensResourceDetail() {
        assertEquals(BookContentTarget.ResourceDetail("resource"), bookContentTarget(node("FOLDER", "resource")))
    }

    @Test
    fun fileBoundToResourceOpensResourceDetail() {
        assertEquals(BookContentTarget.ResourceDetail("resource"), bookContentTarget(node("FILE", "resource")))
    }

    @Test
    fun unboundFileDoesNotBecomeDirectoryOrAnotherResource() {
        assertNull(bookContentTarget(node("FILE")))
    }


    @Test
    fun rootDirectoryDoesNotDependOnResourceCount() = runBlocking {
        for (count in listOf(0, 1, 3)) {
            val repository = DetailRepository((0 until count).map { resource("resource-$it") }, node("FOLDER"))
            val snapshot = assertIs<ContentResult.Content<BookContentSnapshot>>(
                loadBookContentPage(repository, requestContext, "book", BookContentTarget.Root, BookContentSort.NameAscending, 1)
            ).value
            assertEquals(BookContentTarget.Directory("node"), snapshot.target)
        }
    }

    @Test
    fun authorizedUnboundRootFileKeepsBookContentsWithoutInventingAResource() = runBlocking {
        val repository = DetailRepository(emptyList(), node("FILE"))
        val snapshot = assertIs<ContentResult.Content<BookContentSnapshot>>(
            loadBookContentPage(repository, requestContext, "book", BookContentTarget.Root, BookContentSort.NameAscending, 1)
        ).value
        assertEquals(BookContentTarget.Root, snapshot.target)
        assertEquals("book", snapshot.book.id)
        assertEquals(emptyList(), snapshot.book.resources)
        assertEquals("FILE", snapshot.contents?.currentNode?.kind)
        assertEquals(0, repository.resourceRequests)
    }

    @Test
    fun rootResourceUsesItsIdentityEvenWhenAnotherResourceWasRecentlyRead() = runBlocking {
        val repository = DetailRepository(listOf(resource("other"), resource("bound")), node("FOLDER", "bound"))
        val snapshot = assertIs<ContentResult.Content<BookContentSnapshot>>(
            loadBookContentPage(repository, requestContext, "book", BookContentTarget.Root, BookContentSort.NameAscending, 1)
        ).value
        assertEquals(BookContentTarget.ResourceDetail("bound"), snapshot.target)
    }

    @Test
    fun requestedResourceIsHydratedWithoutSelectingAnExistingDifferentResource() = runBlocking {
        val repository = DetailRepository(listOf(resource("other")), node("FOLDER"), listOf(resource("requested")))
        val snapshot = assertIs<ContentResult.Content<BookContentSnapshot>>(
            loadBookContentPage(repository, requestContext, "book", BookContentTarget.ResourceDetail("requested"), BookContentSort.NameAscending, 1)
        ).value
        assertEquals(BookContentTarget.ResourceDetail("requested"), snapshot.target)
        assertEquals(1, repository.resourceRequests)
        assertEquals(0, repository.contentsRequests)
    }

    @Test
    fun missingResourceDoesNotFallBackToTheFirstResource() = runBlocking {
        val repository = DetailRepository(listOf(resource("other")), node("FOLDER"))
        val result = loadBookContentPage(repository, requestContext, "book", BookContentTarget.ResourceDetail("missing"), BookContentSort.NameAscending, 1)
        assertEquals("CONTENT_NOT_ACCESSIBLE", assertIs<ContentResult.Failure>(result).error.code)
    }

    @Test
    fun directoryRequestKeepsItsSortAndPage() = runBlocking {
        val repository = DetailRepository(emptyList(), node("FOLDER"))
        loadBookContentPage(repository, requestContext, "book", BookContentTarget.Directory("node"), BookContentSort.SizeDescending, 3)
        assertEquals(BookContentsQuery("book", "node", BookContentSort.SizeDescending, 3), repository.lastContentsQuery)
    }

    @Test
    fun rootHydratesContinueResourceWithoutChangingDirectoryDestination() = runBlocking {
        val repository = DetailRepository(listOf(resource("other")), node("FOLDER"), listOf(resource("resume")), "resume")
        val snapshot = assertIs<ContentResult.Content<BookContentSnapshot>>(
            loadBookContentPage(repository, requestContext, "book", BookContentTarget.Root, BookContentSort.NameAscending, 1)
        ).value
        assertEquals(BookContentTarget.Directory("node"), snapshot.target)
        assertEquals("resume", snapshot.book.continueResourceId)
        assertEquals(listOf("other", "resume"), snapshot.book.resources.map { it.id })
        assertEquals(1, repository.resourceRequests)
    }

    @Test
    fun missingOrHiddenContinueResourceDoesNotSubstituteAnotherResource() = runBlocking {
        for (later in listOf(emptyList(), listOf(resource("resume").copy(hidden = true)))) {
            val repository = DetailRepository(listOf(resource("other")), node("FOLDER"), later, "resume")
            val snapshot = assertIs<ContentResult.Content<BookContentSnapshot>>(
                loadBookContentPage(repository, requestContext, "book", BookContentTarget.Root, BookContentSort.NameAscending, 1)
            ).value
            assertEquals("resume", snapshot.book.continueResourceId)
            assertNull(snapshot.book.resources.firstOrNull { it.id == snapshot.book.continueResourceId })
        }
    }

    @Test fun readerVolumesArePagedAndOnlyReuseMatchingOfflineMetadata() = runBlocking {
        val details = DetailRepository(emptyList(), node("FOLDER"))
        var failure: AppErrorKind? = null
        val pages = mutableListOf<Int>()
        val repository = object : ContentRepository by details {
            override suspend fun loadBookResources(context: ContentRequestContext, query: BookResourcePageQuery): ContentResult<BookResourcePage> {
                failure?.let { return ContentResult.Failure(AppError(it, "TEST", "Test")) }
                pages += query.page
                val rows = if (query.page == 1) listOf(
                    resource("v1").copy(completed = true),
                    resource("hidden").copy(hidden = true),
                    resource("other").copy(bookId = "other"),
                ) else listOf(
                    resource("pdf").copy(readerType = "pdf"),
                    resource("pending").copy(readable = false),
                    resource("v2").copy(progress = 15.0),
                )
                return ContentResult.Content(BookResourcePage("book", rows, query.page, 3, 6, 2))
            }

            override suspend fun loadResourceReadingUnits(context: ContentRequestContext, query: ResourceReadingUnitsQuery) =
                ContentResult.Failure(AppError(checkNotNull(failure), "TEST", "Test"))
        }
        val directory = ReaderVolumeDirectory(repository, requestContext, "book")
        val list = checkNotNull(directory.volumes(null))
        assertEquals(listOf(1, 2), pages)
        assertEquals(listOf("v1", "v2"), list.entries.map { it.id })
        assertEquals(1, list.currentIndex("v2"))
        assertEquals(70.0, list.percent("v2", 40.0))
        assertEquals(15.0, list.entries.last().progressPercent)
        val chapters = ReaderVolumeChapters("book", "v2", 1, 2, listOf(
            ReaderVolumeChapter("group", "Part one", 0, null),
            ReaderVolumeChapter("entry", "Chapter one", 1, "ch-1"),
        ))
        failure = AppErrorKind.NetworkUnavailable
        assertEquals(list, directory.volumes(list.serialize()))
        assertNull(directory.volumes(list.copy(bookId = "other").serialize()))
        assertNull(directory.volumes("broken"))
        val cached = checkNotNull(directory.chapters("v2", 1, chapters.serialize()))
        assertNull(cached.entries[0].target())
        assertEquals(ReaderNavigationTargetChapter("ch-1"), cached.entries[1].target())
        assertNull(directory.chapters("v2", 2, chapters.serialize()))
        assertNull(directory.chapters("v1", 1, chapters.serialize()))
        failure = AppErrorKind.Forbidden
        assertNull(directory.volumes(list.serialize()))
        assertNull(directory.chapters("v2", 1, chapters.serialize()))
    }

    private val requestContext: ContentRequestContext
        get() {
            val parsed = assertIs<com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult.Valid>(
                com.ermao.library.shared.modules.servers.domain.ServerBaseUrl.parse("https://library.example")
            )
            val profile = com.ermao.library.shared.modules.servers.domain.ServerProfile(
                "profile", "Library", parsed.baseUrl, "server", true,
                com.ermao.library.shared.modules.servers.domain.TlsMode.SystemTrust,
            )
            return ContentRequestContext(profile, com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace("server", "user", 1))
        }

    private class DetailRepository(
        private val resources: List<com.ermao.library.shared.modules.library.domain.Resource>,
        private val root: BookContentEntry,
        private val laterResources: List<com.ermao.library.shared.modules.library.domain.Resource> = emptyList(),
        private val continueResourceId: String? = resources.firstOrNull()?.id,
    ) : ContentRepository {
        var resourceRequests = 0
        var contentsRequests = 0
        var lastContentsQuery: BookContentsQuery? = null
        override suspend fun loadBookDetail(context: ContentRequestContext, query: BookDetailQuery) =
            ContentResult.Content(com.ermao.library.shared.modules.library.domain.BookDetailSummary(
                id = "book", sourceNodeId = "node", title = "Book", author = null, description = null,
                tags = emptyList(), seriesName = null, seriesIndex = null, coverStatus = "READY", coverUrl = "",
                continueResourceId = continueResourceId, continueResourceProgress = 75.0,
                completed = false, resources = resources,
            ))
        override suspend fun loadBookContents(context: ContentRequestContext, query: BookContentsQuery): ContentResult<BookContentsPage> {
            contentsRequests += 1
            lastContentsQuery = query
            return ContentResult.Content(BookContentsPage(
                bookId = "book", currentSourceNodeId = root.sourceNodeId, currentResourceId = root.resourceId,
                currentNode = root, currentResourceIds = resources.map { it.id }, parentSourceNodeId = null,
                breadcrumbs = emptyList(), entries = emptyList(), page = query.page, pageSize = query.pageSize,
                total = 0, totalPages = 1,
            ))
        }
        override suspend fun loadBookResources(context: ContentRequestContext, query: BookResourcePageQuery): ContentResult<BookResourcePage> {
            resourceRequests += 1
            return ContentResult.Content(BookResourcePage("book", laterResources, 1, 24, laterResources.size, 1))
        }
        override suspend fun loadHome(context: ContentRequestContext): Nothing = error("Unexpected home request")
        override suspend fun loadContinueReading(context: ContentRequestContext): Nothing = error("Unexpected continue-reading request")
        override suspend fun loadRecentReading(context: ContentRequestContext, limit: Int): Nothing = error("Unexpected recent-reading request")
        override suspend fun loadRecentAdded(context: ContentRequestContext, limit: Int): Nothing = error("Unexpected recent-added request")
        override suspend fun loadBooks(context: ContentRequestContext, query: BooksQuery): Nothing = error("Unexpected library request")
        override suspend fun loadGroupings(context: ContentRequestContext, query: GroupingQuery): Nothing = error("Unexpected groupings request")
        override suspend fun loadFacet(context: ContentRequestContext, query: FacetQuery): Nothing = error("Unexpected facet request")
        override suspend fun loadCover(context: ContentRequestContext, apiPath: String, etag: String?): Nothing = error("Unexpected cover request")
        override suspend fun invalidate(namespace: com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace): Nothing = error("Unexpected invalidation")
    }

    private fun node(kind: String, resourceId: String? = null) = BookContentEntry(
        sourceNodeId = "node", parentSourceNodeId = null, name = "node", title = "node",
        description = null, kind = kind, physicalKind = "DIRECTORY", sizeBytes = null,
        observedAt = "2026-08-27", hasChildren = true, resourceId = resourceId,
        representativeResourceId = "representative", coverUrl = null,
    )

    private fun BookContentSort.toWirePair() = sortWireValue to directionWireValue

    private fun resource(id: String) = com.ermao.library.shared.modules.library.domain.Resource(
        id = id,
        bookId = "book",
        sourceNodeId = "node-$id",
        title = id,
        description = null,
        resourceIndex = null,
        sortOrder = 0,
        format = "epub",
        readerType = "reflowable",
        readable = true,
        kindleSendAvailable = false,
        publisher = null,
        publishedAt = null,
        language = null,
        isbn = null,
        identifier = null,
        narrator = null,
        abridged = null,
        importStatus = "READY",
        importError = null,
        coverStatus = "READY",
        coverPath = null,
        coverUrl = "",
        sizeBytes = 1,
        pageCount = null,
        chapterCount = null,
        durationMillis = null,
        trackCount = null,
        progress = 0.0,
        lastReadAt = null,
        hidden = false,
        completed = false,
        assets = emptyList(),
    )
}
