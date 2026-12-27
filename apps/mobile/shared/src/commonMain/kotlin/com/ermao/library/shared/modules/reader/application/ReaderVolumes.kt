package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.library.BookResourcePageQuery
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.ContentResult
import com.ermao.library.shared.modules.library.ResourceReadingUnitsQuery
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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
        val entries = linkedMapOf<String, ReaderVolume>()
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
                        entries[row.id] = ReaderVolume(row.id, row.title, if (row.completed) 100.0 else row.progress)
                    }
                    if (!data.hasNext || data.resources.isEmpty()) break
                    page++
                }
            }
        }
        return ReaderVolumeList(bookId, entries.values.toList())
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
