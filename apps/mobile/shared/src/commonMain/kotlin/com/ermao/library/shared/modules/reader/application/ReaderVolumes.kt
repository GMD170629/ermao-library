package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.library.BookContentReadingOrder
import com.ermao.library.shared.modules.library.BookResourcePageQuery
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.ContentResult
import com.ermao.library.shared.modules.library.ResourceReadingUnitsQuery
import com.ermao.library.shared.modules.reader.domain.ReaderPageTurnDirection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Same input as readerSwipeIntent on the web, measured in logical pixels/points. */
object ReaderVolumeSwipe {
    fun direction(along: Double, across: Double, elapsedMs: Double, rtl: Boolean): ReaderPageTurnDirection? {
        val distance = kotlin.math.abs(along)
        if (elapsedMs > 900 || distance < 48 || distance <= kotlin.math.abs(across) * 1.15) return null
        return if ((along < 0) != rtl) ReaderPageTurnDirection.Next else ReaderPageTurnDirection.Previous
    }
}

/** Decimal volume numbers are authoritative. Unnumbered extras keep the detail order
 * after the numbered volumes. A stable ID resolves otherwise identical entries. */
internal fun <T> Iterable<T>.inReadingOrder(
    number: (T) -> Double?, detail: (T) -> Int, title: (T) -> String, id: (T) -> String,
    ranks: Map<String, Int>,
): List<T> {
    val ordered = sortedWith(compareBy<T> { number(it) ?: Double.POSITIVE_INFINITY }
        .thenBy(detail).thenBy { title(it).lowercase() }.thenBy(id))
    if (ranks.isEmpty()) return ordered
    // Reorder only known slots within one exact volume number. Unvisited pages retain their positions.
    val shown = ordered.filter { id(it) in ranks }
        .sortedWith(compareBy<T> { number(it) ?: Double.POSITIVE_INFINITY }.thenBy { ranks[id(it)] }).iterator()
    return ordered.map { if (id(it) in ranks) shown.next() else it }
}

@Serializable
data class ReaderVolume(val id: String, val title: String, val progressPercent: Double)

@Serializable
data class ReaderVolumeList(val bookId: String, val entries: List<ReaderVolume>) {
    fun serialize(): String = Json.encodeToString(serializer(), this)
    fun currentIndex(resourceId: String): Int = entries.indexOfFirst { it.id == resourceId }

    // A saved locator always belongs to one resource. This is a display-only, equal-weight average.
    fun percent(currentId: String, currentPercent: Double): Double =
        if (entries.isEmpty()) 0.0 else entries.sumOf {
            if (it.id == currentId && currentPercent.isFinite()) currentPercent.coerceIn(0.0, 100.0)
            else it.progressPercent
        } / entries.size
}

@Serializable
data class ReaderVolumeChapter(val id: String, val title: String, val depth: Int, val navigationKey: String?) {
    fun target(): ReaderNavigationTarget? =
        readingUnitLaunchTarget("reflowable", null, null, navigationKey) as? ReaderNavigationTarget.Chapter
}

@Serializable
data class ReaderVolumeChapters(
    val bookId: String,
    val resourceId: String,
    val page: Int,
    val totalPages: Int,
    val entries: List<ReaderVolumeChapter>,
) {
    fun serialize(): String = Json.encodeToString(serializer(), this)
}

/** Scoped to one account and book. Only a connectivity failure may use the account's cached directory. */
class ReaderVolumeDirectory(
    private val repository: ContentRepository,
    private val context: ContentRequestContext,
    val bookId: String,
) {
    init { require(bookId.isNotBlank()) }

    @Throws(Exception::class)
    suspend fun volumes(cached: String?): ReaderVolumeList? {
        data class Entry(val volume: ReaderVolume, val number: Double?, val order: Int)
        val entries = linkedMapOf<String, Entry>()
        var page = 1
        while (true) {
            when (val result = repository.loadBookResources(context, BookResourcePageQuery(bookId, page, 100))) {
                is ContentResult.Failure -> return if (result.error.kind.allowsVerifiedOfflineReaderFallback()) {
                    cached?.let { runCatching { Json.decodeFromString(ReaderVolumeList.serializer(), it) }.getOrNull() }
                        ?.takeIf { it.bookId == bookId }
                } else null
                is ContentResult.Content -> {
                    val data = result.value
                    if (data.bookId != bookId || data.page != page) return null
                    for (row in data.resources) {
                        if (row.bookId != bookId || row.hidden || row.readerType.lowercase() != "reflowable" || !row.readable) continue
                        entries[row.id] = Entry(
                            ReaderVolume(row.id, row.title, if (row.completed) 100.0 else row.progress),
                            row.resourceIndex, row.sortOrder,
                        )
                    }
                    if (!data.hasNext || data.resources.isEmpty()) break
                    page++
                }
            }
        }
        val account = context.namespace
        val ordered = entries.values.inReadingOrder(
            { it.number }, { it.order }, { it.volume.title }, { it.volume.id },
            BookContentReadingOrder.ranks(account.serverIdentity, account.userId, account.authorizationVersion, bookId),
        )
        return ReaderVolumeList(bookId, ordered.map { it.volume })
    }

    @Throws(Exception::class)
    suspend fun chapters(resourceId: String, page: Int, cached: String?): ReaderVolumeChapters? {
        val result = repository.loadResourceReadingUnits(context, ResourceReadingUnitsQuery(bookId, resourceId, page))
        return when (result) {
            is ContentResult.Failure -> if (result.error.kind.allowsVerifiedOfflineReaderFallback()) {
                cached?.let { runCatching { Json.decodeFromString(ReaderVolumeChapters.serializer(), it) }.getOrNull() }
                    ?.takeIf { it.bookId == bookId && it.resourceId == resourceId && it.page == page }
            } else null
            is ContentResult.Content -> {
                val data = result.value
                if (data.bookId != bookId || data.resourceId != resourceId || data.page != page) return null
                ReaderVolumeChapters(bookId, resourceId, page, data.totalPages, data.units.mapNotNull { unit ->
                    if (unit.resourceId != resourceId || unit.unitType.lowercase() != "chapter") return@mapNotNull null
                    val title = unit.title?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                    ReaderVolumeChapter(unit.id, title, unit.metadata.level?.coerceAtLeast(0) ?: 0,
                        unit.metadata.navigationKey.takeUnless { unit.href.isNullOrBlank() })
                })
            }
        }
    }
}
