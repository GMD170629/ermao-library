package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.reader.domain.ReaderAnnotation
import com.ermao.library.shared.modules.reader.domain.ReaderLibraryNote
import com.ermao.library.shared.modules.reader.domain.ReaderMarks
import com.ermao.library.shared.modules.reader.domain.ReaderNoteChange
import com.ermao.library.shared.modules.reader.domain.ReaderNotebookState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/** Scoped to an authenticated server, user and authorization version, independent of file editions. */
interface ReaderNoteStorage {
    fun read(resourceId: String): String?
    fun save(resourceId: String, payload: String): Boolean
    fun all(): List<String>
}

interface ReaderNoteSyncPort {
    suspend fun changes(resourceId: String, after: Long): List<ReaderNoteChange>?
    suspend fun put(resourceId: String, change: ReaderNoteChange): ReaderNoteChange?
    suspend fun library(): List<ReaderLibraryNote>?
}

data class ReaderNoteGroup(val key: String, val title: String, val notes: List<ReaderLibraryNote>)

data class ReaderNoteLibrary(val notes: List<ReaderLibraryNote>, val offline: Boolean) {
    // Count and export before grouping so that a note with two tags is still one note.
    fun filtered(query: String, color: String, style: String): ReaderNoteLibrary {
        val keyword = query.trim()
        if (keyword.isEmpty() && color.isEmpty() && style.isEmpty()) return this
        val visible = notes.filter { note ->
            (color.isEmpty() || note.color == color) && (style.isEmpty() || note.style == style) &&
                (keyword.isEmpty() || (listOf(note.title, note.chapter, note.quote, note.body) + note.tags)
                    .any { it.contains(keyword, ignoreCase = true) })
        }
        return copy(notes = visible)
    }

    // Keep the shelf's recency order within each group. Two books may have the same title.
    fun sections(grouping: String, day: (Long) -> String): List<ReaderNoteGroup> {
        val groups = linkedMapOf<String, MutableList<ReaderLibraryNote>>()
        for (note in notes) {
            val keys = when (grouping) {
                "books" -> listOf(note.bookId)
                "topics" -> note.tags.distinct().ifEmpty { listOf("") }
                else -> listOf(day(note.updatedAt))
            }
            for (key in keys) groups.getOrPut(key) { mutableListOf() }.add(note)
        }
        return groups.map { (key, rows) ->
            ReaderNoteGroup(key, if (grouping == "books") rows.first().title else key, rows)
        }
    }
}

private fun decode(raw: String): ReaderNotebookState? =
    runCatching { Json.decodeFromString<ReaderNotebookState>(raw) }.getOrNull()

/** One owner per open resource. Edits commit locally before a transfer is attempted. */
class ReaderNotebook(
    private val storage: ReaderNoteStorage,
    private val port: ReaderNoteSyncPort?,
    private val resourceId: String,
    bookId: String,
    title: String,
) {
    private val transfer = Mutex()
    private val saved = storage.read(resourceId)
    private val restored = saved?.let(::decode)?.takeIf { it.resourceId == resourceId }
    private val unreadable = saved != null && restored == null
    var state = restored?.copy(title = title, bookId = bookId)
        ?: ReaderNotebookState(resourceId, bookId, title)
        private set
    var storageFailed = unreadable
        private set
    var syncFailed = false
        private set

    private fun commit(next: ReaderNotebookState): Boolean {
        if (unreadable) return false
        if (next === state) return true
        val stored = storage.save(resourceId, Json.encodeToString(next))
        storageFailed = !stored
        if (stored) state = next
        return stored
    }

    fun save(id: String, value: ReaderAnnotation): Boolean {
        val next = state.change(id, value)
        return next !== state && commit(next)
    }

    fun remove(ids: List<String>): Boolean {
        if (state.conflicts.any { it.id in ids }) return false
        return commit(ids.fold(state) { current, id -> current.change(id, null) })
    }

    fun resolve(id: String, keep: Boolean): Boolean = commit(state.resolve(id, keep))

    fun remember(keyword: String): Boolean {
        val word = keyword.trim()
        return word.isEmpty() || commit(state.copy(history = listOf(word) + state.history.filterNot { it == word }))
    }

    fun clearHistory(): Boolean = commit(state.copy(history = emptyList()))

    @Throws(CancellationException::class)
    suspend fun synchronize(pull: Boolean): Boolean = transfer.withLock {
        val server = port ?: return@withLock true
        val ok = try {
            exchange(server, pull)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        syncFailed = !ok && !storageFailed
        ok
    }

    private suspend fun exchange(server: ReaderNoteSyncPort, pull: Boolean): Boolean {
        if (pull) {
            val changes = server.changes(resourceId, state.cursor) ?: return false
            if (changes.any { it.revision <= state.cursor } || !commit(state.accept(changes, pulled = true))) return false
        }
        while (true) {
            val entry = state.entries.firstOrNull { it.pending != null && !it.conflict } ?: return true
            val change = entry.pending ?: return false
            if (entry.sent != change.mutationId && !commit(state.copy(entries = state.entries.map {
                    if (it.id == entry.id) it.copy(sent = change.mutationId) else it
                }))) return false
            val remote = server.put(resourceId, change) ?: return false
            if (remote.id != change.id || remote.revision <= change.revision) return false
            if (!commit(state.accept(listOf(remote), pulled = false))) return false
        }
    }
}

class ReaderNoteShelf(
    private val storage: ReaderNoteStorage,
    private val port: ReaderNoteSyncPort?,
) {
    @Throws(CancellationException::class)
    suspend fun flush(excluding: String? = null) {
        if (port == null) return
        storage.all().mapNotNull(::decode).filter { it.needsSync && it.resourceId != excluding }.forEach {
            ReaderNotebook(storage, port, it.resourceId, it.bookId, it.title).synchronize(pull = true)
        }
    }

    @Throws(CancellationException::class)
    suspend fun library(): ReaderNoteLibrary {
        val remote = try {
            port?.library()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val results = remote.orEmpty().associateByTo(mutableMapOf()) { it.resourceId to it.id }
        storage.all().mapNotNull(::decode).forEach { book ->
            val pending = book.entries.filter { it.pending != null }.mapTo(mutableSetOf()) { it.id }
            pending.forEach { results.remove(book.resourceId to it) }
            book.libraryEntries().forEach { note ->
                if (remote == null || note.id in pending) results[note.resourceId to note.id] = note
            }
        }
        return ReaderNoteLibrary(results.values.sortedByDescending { it.updatedAt }, offline = remote == null)
    }
}
