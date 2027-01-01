package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.library.AuthenticatedCover
import com.ermao.library.shared.modules.library.BookContentsPage
import com.ermao.library.shared.modules.library.BookContentsQuery
import com.ermao.library.shared.modules.library.BookDetailQuery
import com.ermao.library.shared.modules.library.BookResourcePage
import com.ermao.library.shared.modules.library.BookResourcePageQuery
import com.ermao.library.shared.modules.library.BooksQuery
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.ContentResult
import com.ermao.library.shared.modules.library.ContinueReadingItem
import com.ermao.library.shared.modules.library.FacetPage
import com.ermao.library.shared.modules.library.FacetQuery
import com.ermao.library.shared.modules.library.GroupingQuery
import com.ermao.library.shared.modules.library.GroupingSummary
import com.ermao.library.shared.modules.library.HomeSection
import com.ermao.library.shared.modules.library.HomeSnapshot
import com.ermao.library.shared.modules.library.LibraryOption
import com.ermao.library.shared.modules.library.LibraryPage
import com.ermao.library.shared.modules.library.LibraryTagOptionPage
import com.ermao.library.shared.modules.library.ResourceReadingUnitsPage
import com.ermao.library.shared.modules.library.ResourceReadingUnitsQuery
import com.ermao.library.shared.modules.library.application.BookResourceSelection
import com.ermao.library.shared.modules.library.domain.BookDetailSummary
import com.ermao.library.shared.modules.library.domain.Resource
import com.ermao.library.shared.modules.library.domain.BookSummary
import com.ermao.library.shared.modules.library.domain.hasVersionedCover
import com.ermao.library.shared.modules.library.infrastructure.ResourceWire
import kotlinx.coroutines.CancellationException

internal const val summaryColumns = "b.payload,coalesce(s.progress,0),coalesce(s.status,'UNREAD')"
internal const val summaries = "book b LEFT JOIN book_state s ON s.owner=b.owner AND s.book=b.id"
internal const val downloaded = "EXISTS(SELECT 1 FROM available a WHERE a.owner=b.owner AND a.book=b.id)"

internal fun SQLiteStatement.summary(): BookSummary {
    val book = catalogJson.decodeFromString<CatalogBook>(getText(0))
    return BookSummary(book.id, book.title, book.author, book.coverUrl, getDouble(1), getText(2) == "FINISHED")
}

internal fun SQLiteConnection.recent(owner: String, limit: Int, read: Boolean = false, local: Boolean = false) =
    rows(
        "SELECT $summaryColumns FROM $summaries WHERE b.owner=?" +
            (when {
                local -> " AND $downloaded"
                !read -> " AND b.recordKey IS NOT NULL"
                else -> ""
            }) +
            (if (read) " AND s.lastRead IS NOT NULL ORDER BY s.lastRead DESC,b.id DESC"
            else " ORDER BY b.added DESC,b.id DESC") + " LIMIT ?",
        owner, limit,
    ) { summary() }

private fun SQLiteConnection.resume(owner: String): ContinueReadingItem? = rows(
    """SELECT b.payload,r.payload,p.progress,p.lastRead,p.chapter
       FROM position p JOIN resource r ON r.owner=p.owner AND r.id=p.id
       JOIN book b ON b.owner=r.owner AND b.id=r.book
       WHERE p.owner=? AND p.lastRead IS NOT NULL AND p.completed=0
       ORDER BY p.lastRead DESC,r.id DESC LIMIT 1""",
    owner,
) {
    val book = catalogJson.decodeFromString<CatalogBook>(getText(0))
    val volume = catalogJson.decodeFromString<ResourceWire>(getText(1))
    ContinueReadingItem(
        book.id, book.title, book.author, book.coverUrl, volume.format, volume.readerType,
        volume.id, getDouble(2), textOrNull(4), longOrNull(3).instant(), volume.title, volume.narrator,
    )
}.firstOrNull()

private class UnavailableEntry : Exception()
private fun <T : Any> T?.required(): T = this ?: throw UnavailableEntry()
private fun inaccessible() = ContentResult.Failure(AppError(AppErrorKind.NotFoundOrUnavailable, "CONTENT_NOT_ACCESSIBLE"))

internal class OfflineContentRepository(
    private val library: OfflineLibrary,
    private val remote: ContentRepository,
) : ContentRepository, BookResourceSelection {
    private val store get() = library.store

    private suspend fun <T> projected(
        context: ContentRequestContext,
        online: suspend () -> ContentResult<T>,
        localOnly: Boolean = false,
        query: SQLiteConnection.(String) -> T,
    ): ContentResult<T> {
        val state = library.currentState
        if (state.namespace != null && state.namespace != context.namespace) {
            return ContentResult.Failure(AppError(AppErrorKind.Cancelled, "SESSION_CHANGED"))
        }
        if (state.server == ServerReachability.SessionChanged) {
            return ContentResult.Failure(AppError(AppErrorKind.Unauthorized, "SESSION_CHANGED"))
        }
        if (localOnly || state.server != ServerReachability.Legacy) {
            val local = try {
                store.database.read {
                    val owner = context.namespace.owner
                    if (localOnly || state.offline || checkpoint(owner).ready ||
                        rows("SELECT 1 FROM book WHERE owner=? LIMIT 1", owner) { true }.isNotEmpty()
                    ) ContentResult.Content(query(owner)) else null
                }
            } catch (_: UnavailableEntry) {
                if (state.offline || localOnly || store.cursor(context.namespace).ready) return inaccessible()
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (state.offline || localOnly) return ContentResult.Failure(
                    AppError(AppErrorKind.StorageFailure, "OFFLINE_READ", cause = error),
                )
                null
            }
            if (local != null) return local
        }
        return online()
    }

    override suspend fun loadHome(context: ContentRequestContext): ContentResult<HomeSnapshot> =
        projected(context, {
            val online = remote.loadHome(context)
            val copies = try {
                store.database.read { recent(context.namespace.owner, 10, local = true) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            when (online) {
                is ContentResult.Content -> ContentResult.Content(online.value.copy(downloaded = copies))
                is ContentResult.Failure -> if (online.error.kind.isDisconnection && copies.isNotEmpty()) {
                    ContentResult.Content(HomeSnapshot(
                        HomeSection.Content(null), HomeSection.Content(emptyList()), HomeSection.Content(emptyList()), copies,
                    ))
                } else online
            }
        }) { owner ->
            HomeSnapshot(
                HomeSection.Content(resume(owner)),
                HomeSection.Content(recent(owner, 10, read = true)),
                HomeSection.Content(recent(owner, 10)),
                recent(owner, 10, local = true),
            )
        }

    override suspend fun loadContinueReading(context: ContentRequestContext): ContentResult<ContinueReadingItem?> =
        projected(context, { remote.loadContinueReading(context) }) { resume(it) }

    override suspend fun loadRecentReading(context: ContentRequestContext, limit: Int): ContentResult<List<BookSummary>> =
        projected(context, { remote.loadRecentReading(context, limit) }) { recent(it, limit, read = true) }

    override suspend fun loadRecentAdded(context: ContentRequestContext, limit: Int): ContentResult<List<BookSummary>> =
        projected(context, { remote.loadRecentAdded(context, limit) }) { recent(it, limit) }

    override suspend fun loadDownloaded(context: ContentRequestContext, limit: Int): ContentResult<List<BookSummary>> =
        projected(context, { remote.loadDownloaded(context, limit) }, localOnly = true) {
            recent(it, limit, local = true)
        }

    override suspend fun loadBooks(context: ContentRequestContext, query: BooksQuery) =
        projected(context, { remote.loadBooks(context, query) }, localOnly = query.filters.downloadedOnly) {
            books(it, query)
        }

    override suspend fun loadLibraryOptions(context: ContentRequestContext): ContentResult<List<LibraryOption>> =
        projected(context, { remote.loadLibraryOptions(context) }) { options(it) }

    override suspend fun loadTagOptions(
        context: ContentRequestContext, query: String, limit: Int,
    ): ContentResult<LibraryTagOptionPage> =
        projected(context, { remote.loadTagOptions(context, query, limit) }) { tags(it, query, limit) }

    override suspend fun loadGroupings(
        context: ContentRequestContext, query: GroupingQuery,
    ): ContentResult<LibraryPage<GroupingSummary>> =
        projected(context, { remote.loadGroupings(context, query) }) { groups(it, query) }

    override suspend fun loadFacet(context: ContentRequestContext, query: FacetQuery): ContentResult<FacetPage> =
        projected(context, { remote.loadFacet(context, query) }) { facet(it, query).required() }

    override suspend fun loadBookDetail(
        context: ContentRequestContext, query: BookDetailQuery,
    ): ContentResult<BookDetailSummary> =
        projected(context, { remote.loadBookDetail(context, query) }) { bookDetail(it, query).required() }

    override suspend fun loadBookResources(
        context: ContentRequestContext, query: BookResourcePageQuery,
    ): ContentResult<BookResourcePage> =
        projected(context, { remote.loadBookResources(context, query) }) { resourcePage(it, query).required() }

    override suspend fun selectResources(
        context: ContentRequestContext, bookId: String, ids: Set<String>,
    ): List<Resource>? {
        val state = library.currentState
        if (state.namespace != context.namespace || state.server == ServerReachability.SessionChanged ||
            state.server == ServerReachability.Legacy || (!state.ready && !state.offline)
        ) return null
        return store.database.read { volumes(context.namespace.owner, bookId, ids) }
    }

    override suspend fun loadBookContents(
        context: ContentRequestContext, query: BookContentsQuery,
    ): ContentResult<BookContentsPage> =
        projected(context, { remote.loadBookContents(context, query) }) { contents(it, query).required() }

    override suspend fun loadResourceReadingUnits(
        context: ContentRequestContext, query: ResourceReadingUnitsQuery,
    ): ContentResult<ResourceReadingUnitsPage> {
        val state = library.currentState
        if (state.namespace != null && state.namespace != context.namespace ||
            state.server == ServerReachability.SessionChanged
        ) return inaccessible()
        val owner = context.namespace.owner
        val part = "units:" + query.page + ":" + query.pageSize
        val local = store.database.read {
            rows(
                """SELECT r.version,n.payload,p.progress,p.chapter,r.payload
                   FROM resource r JOIN position p ON p.owner=r.owner AND p.id=r.id
                   LEFT JOIN navigation n ON n.owner=r.owner AND n.resource=r.id AND n.part=?
                   WHERE r.owner=? AND r.book=? AND r.id=?""",
                part, owner, query.bookId, query.resourceId,
            ) {
                val cached = textOrNull(1)?.let { catalogJson.decodeFromString<ResourceReadingUnitsPage>(it) }
                val progress = getDouble(2)
                val chapter = textOrNull(3)
                val resource = catalogJson.decodeFromString<ResourceWire>(getText(4))
                getText(0) to (cached?.copy(progress = progress, currentChapterTitle = chapter ?: cached.currentChapterTitle)
                    ?: ResourceReadingUnitsPage(
                        query.bookId, query.resourceId, emptyList(), query.page, query.pageSize, 0, 1,
                        resource.chapterCount, null, null, chapter, null, null, progress,
                    ))
            }.firstOrNull()
        }
        if (state.offline || (local != null && local.second.units.isNotEmpty())) {
            return local?.let { ContentResult.Content(it.second) } ?: inaccessible()
        }
        if (state.ready && local == null && state.server != ServerReachability.Legacy) return inaccessible()
        val response = remote.loadResourceReadingUnits(context, query)
        if (local == null) return response
        if (response is ContentResult.Content) {
            store.database.write {
                runSql(
                    """INSERT OR REPLACE INTO navigation(owner,resource,part,payload)
                       SELECT owner,id,?,? FROM resource WHERE owner=? AND book=? AND id=? AND version=?""",
                    part, catalogJson.encodeToString(response.value), owner, query.bookId, query.resourceId, local.first,
                )
            }
        } else if (response is ContentResult.Failure && response.error.kind.isDisconnection) {
            return ContentResult.Content(local.second)
        }
        return response
    }

    override suspend fun loadCover(
        context: ContentRequestContext,
        apiPath: String,
        etag: String?,
    ): ContentResult<AuthenticatedCover> {
        val owner = context.namespace.owner
        val state = library.currentState
        if (state.namespace != context.namespace || state.server == ServerReachability.SessionChanged) return inaccessible()
        val cached = store.cover(owner, apiPath)
        if (cached != null && (library.currentState.offline || hasVersionedCover(apiPath))) {
            return ContentResult.Content(cached)
        }
        if (library.currentState.offline) {
            return ContentResult.Failure(AppError(AppErrorKind.NetworkUnavailable, "COVER_NOT_DOWNLOADED"))
        }
        return when (val result = remote.loadCover(context, apiPath, cached?.etag ?: etag)) {
            is ContentResult.Content -> {
                if (result.value.notModified && cached != null) ContentResult.Content(cached)
                else if (library.currentState.namespace != context.namespace) inaccessible()
                else result.also { store.saveCover(owner, apiPath, it.value) }
            }
            is ContentResult.Failure -> if (cached != null && result.error.kind.isDisconnection) {
                ContentResult.Content(cached)
            } else result
        }
    }

    override suspend fun invalidate(namespace: PrivateDataNamespace) {
        if (library.currentState.namespace == namespace) library.refresh()
    }
}
