package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection

/** Measured by the owner of the original file or page bundle, never the remote advertised size. */
data class OfflineFileUsage(
    val taskId: String, val bookId: String, val bookTitle: String, val readerType: String,
    val savedBytes: Long, val partialBytes: Long,
)

data class OfflineStorageGroup(
    val key: String, val name: String, val bytes: Long, val taskIds: List<String>,
) {
    val count: Int get() = taskIds.size
}

data class OfflineStorage(
    val ebooks: Long, val comics: Long, val audio: Long, val partial: Long,
    val covers: Long, val navigation: Long,
    val libraries: List<OfflineStorageGroup>, val shelves: List<OfflineStorageGroup>,
    val books: List<OfflineStorageGroup>,
) {
    val total: Long get() = ebooks + comics + audio + partial + covers + navigation
}

enum class OfflineCache { Covers, Navigation }

internal fun SQLiteConnection.storageUsage(
    owner: String, files: List<OfflineFileUsage>, nativeCoverBytes: Long,
): OfflineStorage {
    val measured = files.distinctBy { it.taskId }
    val saved = measured.filter { it.savedBytes > 0 }
    val books = saved.groupBy { it.bookId }
    val libraryNames = rows("SELECT id,name FROM library WHERE owner=?", owner) { getText(0) to getText(1) }.toMap()
    val libraryByBook = mutableMapOf<String, String>()
    val shelfHeaders = headers(owner)
    val memberships = mutableMapOf<String, MutableSet<String>>()
    // Look up memberships only for books that actually occupy space on this device.
    books.keys.chunked(250).forEach { ids ->
        val keys = ids.joinToString(",") { "?" }
        rows("SELECT id,library FROM book WHERE owner=? AND id IN ($keys)", owner, *ids.toTypedArray()) {
            libraryByBook[getText(0)] = getText(1)
        }
        rows("SELECT shelf,book FROM effective_member WHERE owner=? AND book IN ($keys)", owner, *ids.toTypedArray()) {
            memberships.getOrPut(getText(0)) { mutableSetOf() }.add(getText(1))
        }
    }
    for (header in shelfHeaders) {
        val ids = memberships[header.id] ?: continue
        for (parent in header.collectionIds) memberships.getOrPut(parent) { mutableSetOf() }.addAll(ids)
    }
    fun group(key: String, name: String, items: List<OfflineFileUsage>) =
        OfflineStorageGroup(key, name, items.sumOf { it.savedBytes }, items.map { it.taskId })
    fun List<OfflineStorageGroup>.largestFirst() = sortedWith(compareByDescending<OfflineStorageGroup> { it.bytes }.thenBy { it.name })
    val comics = saved.filter { it.readerType.equals("comic", true) }.sumOf { it.savedBytes }
    val audio = saved.filter { it.readerType.equals("audio", true) }.sumOf { it.savedBytes }
    return OfflineStorage(
        ebooks = saved.sumOf { it.savedBytes } - comics - audio, comics = comics, audio = audio,
        partial = measured.sumOf { it.partialBytes },
        covers = nativeCoverBytes + rows("SELECT coalesce(sum(length(data)),0) FROM cover WHERE owner=?", owner) { getLong(0) }.single(),
        navigation = rows("SELECT coalesce(sum(length(CAST(payload AS BLOB))),0) FROM navigation WHERE owner=?", owner) {
            getLong(0)
        }.single(),
        libraries = saved.groupBy { libraryByBook[it.bookId].orEmpty() }.map { (id, items) ->
            group(id, libraryNames[id].orEmpty(), items)
        }.largestFirst(),
        shelves = shelfHeaders.mapNotNull { shelf ->
            val ids = memberships[shelf.id] ?: return@mapNotNull null
            group(shelf.id, shelf.name, ids.flatMap { books[it].orEmpty() })
        }.largestFirst(),
        books = books.map { (id, items) -> group(id, items.first().bookTitle, items) }.largestFirst(),
    )
}
