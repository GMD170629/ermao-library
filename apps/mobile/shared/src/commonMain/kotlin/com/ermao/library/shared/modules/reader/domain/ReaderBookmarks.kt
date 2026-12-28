package com.ermao.library.shared.modules.reader.domain

import kotlin.time.Instant

/** A bookmark carries the same opaque position report used by progress. */
data class ReaderBookmark(
    val id: String,
    val position: ReaderPositionReport,
    val label: String,
    val createdAt: String,
    /** Derived from the active publication. Never serialized into the position or uploaded. */
    val comicPage: ComicPageReference? = null,
) {
    init {
        require(id.isNotBlank() && id.length <= 5000)
        require(label.length <= 500)
        require(createdAt.isNotBlank())
    }

    val comicName: String?
        get() {
            val number = (comicPage?.pageIndex ?: return null) + 1
            val name = label.trim()
            return name.takeUnless {
                it.isEmpty() || it == number.toString() || it.equals("Page $number", ignoreCase = true) ||
                    it.replace(" ", "") == "第${number}页"
            }
        }

    val displayPercent: Double
        get() = position.presentation.displayPercent

    val currentHref: String?
        get() = position.presentation.currentHref
}

data class ReaderBookmarkSyncTarget(
    val serverIdentity: String,
    val resourceId: String,
) {
    init {
        require(serverIdentity.isNotBlank())
        require(resourceId.isNotBlank())
    }
}

internal fun orderedReaderBookmarks(bookmarks: List<ReaderBookmark>): List<ReaderBookmark> {
    val byId = mutableMapOf<String, ReaderBookmark>()
    for (bookmark in bookmarks) {
        val previous = byId[bookmark.id]
        if (previous == null || createdAt(bookmark) >= createdAt(previous)) byId[bookmark.id] = bookmark
    }
    return byId.values.sortedWith(bookmarkOrder)
}

private fun createdAt(bookmark: ReaderBookmark): Instant =
    Instant.parseOrNull(bookmark.createdAt) ?: Instant.DISTANT_PAST

private val bookmarkOrder = compareBy<ReaderBookmark>(
    { it.comicPage?.pageIndex ?: Int.MAX_VALUE }, { it.displayPercent }, { it.createdAt }, { it.id },
)

/** A missing pendingIds field on a legacy pending snapshot means replace the entire set. */
data class ReaderBookmarkSnapshot(
    val bookmarks: List<ReaderBookmark> = emptyList(),
    val pendingIds: List<String>? = emptyList(),
) {
    val hasPending: Boolean get() = pendingIds == null || pendingIds.isNotEmpty()

    fun reconcile(remote: List<ReaderBookmark>): ReaderBookmarkSnapshot {
        val edited = pendingIds?.toSet() ?: return this
        // Confirmed entries cache the last GET/PUT. Absence in a later GET means
        // another device deleted them. Locally edited IDs (including removals) win.
        val combined = bookmarks.filter { it.id in edited } + remote.filterNot { it.id in edited }
        return copy(bookmarks = orderedReaderBookmarks(combined))
    }
}
