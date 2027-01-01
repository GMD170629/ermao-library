package com.ermao.library.shared.modules.library

import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.library.domain.AppliedFacet
import com.ermao.library.shared.modules.library.domain.BookDetailSummary
import com.ermao.library.shared.modules.library.domain.BookSummary
import com.ermao.library.shared.modules.library.domain.FacetKind
import com.ermao.library.shared.modules.library.domain.Resource
import com.ermao.library.shared.modules.library.domain.ReadingUnit
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import kotlinx.serialization.Serializable

/** Display-only normalization; imported metadata remains untouched. */
object AuthorDisplay {
    fun label(author: String?): String {
        val value = author?.trim().orEmpty()
        return if (value == "未知作者") "" else value
    }
}

enum class LibraryScope { Books, Series, Authors }

enum class LibrarySort(val wireValue: String) {
    RecentlyAdded("recent_import"),
    RecentlyRead("recent_read"),
    Title("title"),
    Author("author"),
}

enum class LibraryViewMode { Grid, List }

enum class FacetSort(val wireValue: String) {
    SeriesIndex("series_index"),
    RecentlyRead("recent_read"),
}

enum class ReadingStatus(val wireValue: String) {
    Unread("UNREAD"),
    Reading("READING"),
    Finished("FINISHED"),
}

data class LibraryFilters(
    val readingStatus: ReadingStatus? = null,
    val downloadedOnly: Boolean = false,
)

data class BooksQuery(
    val query: String = "",
    val libraryId: String? = null,
    val sort: LibrarySort = LibrarySort.RecentlyAdded,
    val viewMode: LibraryViewMode = LibraryViewMode.Grid,
    val filters: LibraryFilters = LibraryFilters(),
    val page: Int = 1,
    val pageSize: Int = 24,
) {
    init { require(page > 0 && pageSize in 1..100) }

    fun fingerprint(): String = listOf(
        query.trim(),
        libraryId.orEmpty(),
        sort.name,
        filters.readingStatus?.wireValue.orEmpty(),
        filters.downloadedOnly.toString(),
    ).joinToString("|")
}

data class LibraryOption(
    val id: String,
    val name: String,
) {
    init {
        require(id.isNotBlank())
        require(name.isNotBlank())
    }
}

data class LibraryTagOption(
    val value: String,
    val label: String,
    val count: Int,
)

data class LibraryTagOptionPage(
    val options: List<LibraryTagOption>,
    val hasMore: Boolean,
    val indexReady: Boolean,
)

data class GroupingQuery(
    val kind: FacetKind,
    val query: String = "",
    val page: Int = 1,
    val pageSize: Int = 30,
) {
    init { require(page > 0 && pageSize in 1..100) }
}

data class FacetQuery(
    val kind: FacetKind,
    val facetId: String,
    val sort: FacetSort = if (kind == FacetKind.Series) FacetSort.SeriesIndex else FacetSort.RecentlyRead,
    val page: Int = 1,
    val pageSize: Int = 24,
) {
    init { require(facetId.isNotBlank() && page > 0 && pageSize in 1..100) }
}

data class BookDetailQuery(
    val bookId: String,
    val resourceId: String? = null,
) {
    init { require(bookId.isNotBlank()) }
}

data class BookResourcePageQuery(
    val bookId: String,
    val page: Int,
    val pageSize: Int = 24,
) {
    init { require(bookId.isNotBlank() && page > 0 && pageSize in 1..100) }
}

data class BookResourcePage(
    val bookId: String,
    val resources: List<Resource>,
    val page: Int,
    val pageSize: Int,
    val total: Int,
    val totalPages: Int,
) {
    val hasNext: Boolean get() = page < totalPages
}

@Serializable
enum class BookContentSort(
    val sortWireValue: String,
    val directionWireValue: String,
) {
    NameAscending("name", "asc"),
    NameDescending("name", "desc"),
    UpdatedDescending("updated", "desc"),
    UpdatedAscending("updated", "asc"),
    TypeAscending("type", "asc"),
    SizeDescending("size", "desc"),
}

enum class BookDetailPresentation { ContentBrowser, ResourceDetail }

/** Navigation identities are supplied by the server, never inferred from resource counts. */
@Serializable
sealed interface BookContentTarget {
    @Serializable
    data object Root : BookContentTarget

    @Serializable
    data class Directory(val sourceNodeId: String) : BookContentTarget {
        init { require(sourceNodeId.isNotBlank()) }
    }

    @Serializable
    data class ResourceDetail(val resourceId: String) : BookContentTarget {
        init { require(resourceId.isNotBlank()) }
    }
}

fun bookContentTarget(node: BookContentEntry): BookContentTarget? = when {
    node.isDirectResource -> node.resourceId?.let(BookContentTarget::ResourceDetail)
    node.isSourceFolder -> BookContentTarget.Directory(node.sourceNodeId)
    else -> null
}

data class BookContentsQuery(
    val bookId: String,
    val sourceNodeId: String? = null,
    val sort: BookContentSort = BookContentSort.NameAscending,
    val page: Int = 1,
    val pageSize: Int = 100,
) {
    init { require(bookId.isNotBlank() && page > 0 && pageSize in 1..200) }
}

data class BookContentEntry(
    val sourceNodeId: String,
    val parentSourceNodeId: String?,
    val name: String,
    val title: String,
    val description: String?,
    val kind: String,
    val physicalKind: String,
    val sizeBytes: Long?,
    val observedAt: String,
    val hasChildren: Boolean,
    val resourceId: String?,
    val representativeResourceId: String?,
    val coverUrl: String?,
) {
    init {
        require(sourceNodeId.isNotBlank() && title.isNotBlank())
        require(kind == "FOLDER" || kind == "FILE")
        require(sizeBytes == null || sizeBytes >= 0)
    }

    val isDirectResource: Boolean get() = !resourceId.isNullOrBlank()
    val isSourceFolder: Boolean get() = kind == "FOLDER" && !isDirectResource
}

/** Only the displayed directory provides tie-breaks. It never adds resources to a reader session. */
object BookContentReadingOrder {
    private data class Directory(
        val namespace: PrivateDataNamespace, val book: String, val folder: String?, val sort: String, val pageSize: Int,
    )
    private data class Display(val directory: Directory, val pages: Map<Int, List<String>>)
    private val display = kotlinx.coroutines.flow.MutableStateFlow<Display?>(null)

    fun remember(
        server: String, user: String, authorization: Long, book: String, folder: String?, sort: String,
        page: Int, pageSize: Int, resourceIds: List<String>,
    ) {
        val directory = Directory(PrivateDataNamespace(server, user, authorization), book, folder, sort, pageSize)
        val pages = display.value?.takeIf { it.directory == directory }?.pages.orEmpty()
        display.value = Display(directory, pages + (page to resourceIds.toList()))
    }

    fun ranks(server: String, user: String, authorization: Long, book: String): Map<String, Int> {
        val shown = display.value ?: return emptyMap()
        if (shown.directory.book != book ||
            shown.directory.namespace != PrivateDataNamespace(server, user, authorization)) return emptyMap()
        return shown.pages.entries.sortedBy { it.key }.flatMap { it.value }.distinct()
            .withIndex().associate { it.value to it.index }
    }
}

data class BookContentsPage(
    val bookId: String,
    val currentSourceNodeId: String?,
    val currentResourceId: String?,
    val currentNode: BookContentEntry,
    val currentResourceIds: List<String>,
    val parentSourceNodeId: String?,
    val breadcrumbs: List<BookContentEntry>,
    val entries: List<BookContentEntry>,
    val page: Int,
    val pageSize: Int,
    val total: Int,
    val totalPages: Int,
)

data class ResourceReadingUnitsQuery(
    val bookId: String,
    val resourceId: String,
    val page: Int = 1,
    val pageSize: Int = 50,
) {
    init {
        require(bookId.isNotBlank() && resourceId.isNotBlank())
        require(page > 0 && pageSize in 1..500)
    }
}

@Serializable
data class ResourceReadingUnitsPage(
    val bookId: String,
    val resourceId: String,
    val units: List<ReadingUnit>,
    val page: Int,
    val pageSize: Int,
    val total: Int,
    val totalPages: Int,
    val chapterCount: Int? = null,
    val currentHref: String?,
    val currentChapterIndex: Int?,
    val currentChapterTitle: String?,
    val currentChapterSortOrder: Int?,
    val currentPageNumber: Int?,
    val progress: Double,
)

data class LibraryPage<T>(
    val items: List<T>,
    val page: Int,
    val pageSize: Int,
    val total: Int,
    val totalPages: Int,
) {
    val hasNext: Boolean get() = page < totalPages
}

data class GroupingSummary(
    val id: String,
    val name: String,
    val bookCount: Int,
    val updatedAt: String,
    val representativeBooks: List<BookSummary>,
)

data class FacetPage(
    val facet: AppliedFacet,
    val books: LibraryPage<BookSummary>,
)

data class ContinueReadingItem(
    val bookId: String,
    val title: String,
    val author: String?,
    val coverUrl: String,
    val resourceFormat: String,
    val readerType: String,
    val resumeResourceId: String?,
    val progress: Double,
    val chapter: String?,
    val lastReadAt: String?,
    val resourceTitle: String?,
    val narrator: String?,
)

data class HomeSnapshot(
    val continueReading: HomeSection<ContinueReadingItem?>,
    val recentReading: HomeSection<List<BookSummary>>,
    val recentAdded: HomeSection<List<BookSummary>>,
    val downloaded: List<BookSummary> = emptyList(),
)

sealed interface HomeSection<out T> {
    data class Content<T>(val value: T) : HomeSection<T>
    data class Failure(val error: com.ermao.library.shared.core.network.AppError) : HomeSection<Nothing>
}

data class ContentRequestContext(
    val profile: ServerProfile,
    val namespace: PrivateDataNamespace,
) {
    init { require(profile.serverIdentity == namespace.serverIdentity) }
}

sealed interface ContentResult<out T> {
    data class Content<T>(val value: T) : ContentResult<T>

    data class Failure(val error: com.ermao.library.shared.core.network.AppError) : ContentResult<Nothing>
}

interface ContentRepository {
    suspend fun loadHome(context: ContentRequestContext): ContentResult<HomeSnapshot>
    suspend fun loadContinueReading(context: ContentRequestContext): ContentResult<ContinueReadingItem?>
    suspend fun loadRecentReading(context: ContentRequestContext, limit: Int = 10): ContentResult<List<BookSummary>>
    suspend fun loadRecentAdded(context: ContentRequestContext, limit: Int = 10): ContentResult<List<BookSummary>>
    suspend fun loadBooks(context: ContentRequestContext, query: BooksQuery): ContentResult<LibraryPage<BookSummary>>
    suspend fun loadDownloaded(context: ContentRequestContext, limit: Int = 10): ContentResult<List<BookSummary>> =
        ContentResult.Content(emptyList())
    suspend fun loadLibraryOptions(context: ContentRequestContext): ContentResult<List<LibraryOption>> =
        ContentResult.Content(emptyList())
    suspend fun loadTagOptions(
        context: ContentRequestContext,
        query: String,
        limit: Int = 20,
    ): ContentResult<LibraryTagOptionPage> = ContentResult.Content(
        LibraryTagOptionPage(emptyList(), hasMore = false, indexReady = true),
    )
    suspend fun loadGroupings(context: ContentRequestContext, query: GroupingQuery): ContentResult<LibraryPage<GroupingSummary>>
    suspend fun loadFacet(context: ContentRequestContext, query: FacetQuery): ContentResult<FacetPage>
    suspend fun loadBookDetail(context: ContentRequestContext, query: BookDetailQuery): ContentResult<BookDetailSummary>
    suspend fun loadBookResources(
        context: ContentRequestContext,
        query: BookResourcePageQuery,
    ): ContentResult<BookResourcePage> = ContentResult.Failure(
        com.ermao.library.shared.core.network.AppError(
            com.ermao.library.shared.core.network.AppErrorKind.ProtocolViolation,
            "RESOURCE_PAGINATION_UNAVAILABLE",
            "Resource pagination is unavailable",
        ),
    )
    suspend fun loadBookContents(
        context: ContentRequestContext,
        query: BookContentsQuery,
    ): ContentResult<BookContentsPage> = ContentResult.Failure(
        com.ermao.library.shared.core.network.AppError(
            com.ermao.library.shared.core.network.AppErrorKind.ProtocolViolation,
            "BOOK_CONTENTS_UNAVAILABLE",
            "Book contents are unavailable",
        ),
    )
    suspend fun loadResourceReadingUnits(
        context: ContentRequestContext,
        query: ResourceReadingUnitsQuery,
    ): ContentResult<ResourceReadingUnitsPage> = ContentResult.Failure(
        com.ermao.library.shared.core.network.AppError(
            com.ermao.library.shared.core.network.AppErrorKind.ProtocolViolation,
            "READING_UNITS_UNAVAILABLE",
            "Reading units are unavailable",
        ),
    )
    suspend fun loadCover(context: ContentRequestContext, apiPath: String, etag: String? = null): ContentResult<AuthenticatedCover>
    suspend fun invalidate(namespace: PrivateDataNamespace)
}

interface BookResourcePageRepository {
    suspend fun loadBookResources(
        context: ContentRequestContext,
        query: BookResourcePageQuery,
    ): ContentResult<BookResourcePage>
}

data class AuthenticatedCover(
    val bytes: ByteArray,
    val mimeType: String?,
    val etag: String?,
    val notModified: Boolean = false,
)
