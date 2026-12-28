package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.reader.domain.ComicPageReference
import com.ermao.library.shared.modules.reader.domain.ReaderBookmark
import com.ermao.library.shared.modules.reader.domain.ReaderBookmarkSnapshot
import com.ermao.library.shared.modules.reader.domain.ReaderBookmarkSyncTarget
import com.ermao.library.shared.modules.reader.domain.ReaderPositionReport
import com.ermao.library.shared.modules.reader.domain.orderedReaderBookmarks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

interface ReaderBookmarkStore {
    fun load(): ReaderBookmarkSnapshot?
    fun save(snapshot: ReaderBookmarkSnapshot): Boolean
}

interface ReaderBookmarkObserver {
    fun bookmarksChanged(snapshot: ReaderBookmarkSnapshot)
    fun bookmarkStorageFailed()
}

/**
 * One UI-thread owner for the local collection and its latest whole-set PUT.
 * Platform adapters supply storage and decode SDK locators against the reading order.
 */
class ReaderBookmarkSession(
    private val store: ReaderBookmarkStore,
    private val port: ReaderBookmarkSyncPort?,
    private val target: ReaderBookmarkSyncTarget?,
    private val resolveComicPage: ((ReaderPositionReport) -> ComicPageReference?)?,
    private val onChange: (ReaderBookmarkSnapshot) -> Unit,
    private val onStorageFailure: () -> Unit,
) {
    private var state = ReaderBookmarkSnapshot()
    private var scope: CoroutineScope? = null
    private var ownedScope: CoroutineScope? = null
    private var syncJob: Job? = null
    private var needsRefresh = true
    private var etag: String? = null
    private var retryRequested = false
    private var closed = false
    private var undoChange: Change? = null
    private data class Change(val id: String, val removed: ReaderBookmark?)

    val undoId: String? get() = undoChange?.id

    fun load() {
        val saved = try {
            store.load()
        } catch (_: Exception) {
            null
        } ?: return onStorageFailure()
        state = saved.copy(bookmarks = normalized(saved.bookmarks))
        onChange(state)
    }

    fun start() {
        val main = MainScope()
        ownedScope = main
        bind(main)
    }

    fun bind(parent: CoroutineScope) {
        scope = parent
        refresh()
    }

    fun close() {
        closed = true
        syncJob?.cancel()
        ownedScope?.cancel()
        scope = null
    }

    fun bookmark(id: String): ReaderBookmark? = state.bookmarks.firstOrNull { it.id == id }

    fun toggle(id: String, position: ReaderPositionReport, label: String, createdAt: String): Boolean {
        val key = resolveComicPage?.let { it(position)?.bookmarkId ?: return false } ?: id
        if (key.isBlank()) return false
        if (bookmark(key) != null) return remove(key)
        val entry = ReaderBookmark(key, position, label.take(500), createdAt)
        return mutate(key, state.bookmarks + entry, Change(key, null))
    }

    fun rename(id: String, name: String): Boolean {
        val old = bookmark(id) ?: return false
        val label = name.trim()
        if (label.isEmpty() || label.length > 500) return false
        return label == old.label || replace(old.copy(label = label), old)
    }

    /** A region refines the existing bookmark on this page, keeping the user's name and date. */
    fun saveRegion(position: ReaderPositionReport, label: String, createdAt: String): Boolean {
        val key = resolveComicPage?.invoke(position)?.bookmarkId ?: return false
        val old = bookmark(key)
        val updated = old?.copy(position = position) ?: ReaderBookmark(key, position, label.take(500), createdAt)
        return replace(updated, old)
    }

    private fun replace(entry: ReaderBookmark, old: ReaderBookmark?): Boolean =
        mutate(entry.id, state.bookmarks.filterNot { it.id == entry.id } + entry, Change(entry.id, old))

    fun remove(id: String): Boolean {
        val existing = bookmark(id) ?: return false
        return mutate(id, state.bookmarks.filterNot { it.id == id }, Change(id, existing))
    }

    fun undo(id: String): Boolean {
        val change = undoChange?.takeIf { it.id == id } ?: return false
        val retained = state.bookmarks.filterNot { it.id == id }
        val next = change.removed?.let { retained + it } ?: retained
        return mutate(id, next, null)
    }

    private fun mutate(id: String, next: List<ReaderBookmark>, change: Change?): Boolean {
        if (closed) return false
        val pendingIds = if (port == null || target == null) emptyList() else state.pendingIds?.plus(id)?.distinct()
        if (!commit(ReaderBookmarkSnapshot(normalized(next), pendingIds), change)) return false
        if (etag == null) needsRefresh = true
        requestSync()
        return true
    }

    fun refresh() {
        needsRefresh = true
        requestSync()
    }

    private fun requestSync() {
        val parent = scope ?: return
        if (port == null || target == null || closed) return
        if (syncJob?.isActive == true) {
            retryRequested = true
            return
        }
        val job = parent.launch(start = CoroutineStart.LAZY) {
            do {
                retryRequested = false
                try {
                    synchronize(port, target)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Durable changes remain pending until the next foreground/network event.
                    needsRefresh = true
                }
            } while (retryRequested && !closed)
        }
        syncJob = job
        job.start()
    }

    private suspend fun refreshFromServer(port: ReaderBookmarkSyncPort, target: ReaderBookmarkSyncTarget): Boolean {
        val remote = port.load(target)
        currentCoroutineContext().ensureActive()
        if (!remote.succeeded) return false
        // The user may have edited the list while load() was suspended.
        val merged = state.reconcile(normalized(remote.bookmarks))
        if (merged != state && !commit(merged)) {
            if (merged.hasPending) return false
            // Even if caching failed, the server's bookmarks remain readable.
            state = merged
            onChange(merged)
        }
        etag = remote.etag
        needsRefresh = false
        return true
    }

    private suspend fun synchronize(port: ReaderBookmarkSyncPort, target: ReaderBookmarkSyncTarget) {
        var rejected: String? = null
        while (!closed) {
            if (needsRefresh && state.pendingIds != null && !refreshFromServer(port, target)) return
            if (!state.hasPending) return
            retryRequested = false
            val before = state
            val response = port.replace(target, before.bookmarks, etag)
            currentCoroutineContext().ensureActive()
            if (!response.succeeded) {
                needsRefresh = true
                if (response.failureCode == "READER_BOOKMARKS_CHANGED" && etag != null && rejected != etag) {
                    rejected = etag
                    continue
                }
                return
            }
            etag = response.etag
            if (before !== state) continue
            commit(ReaderBookmarkSnapshot(normalized(response.bookmarks)))
            return
        }
    }

    private fun normalized(entries: List<ReaderBookmark>): List<ReaderBookmark> {
        val canonical = if (resolveComicPage == null) entries else entries.map { entry ->
            val page = entry.comicPage ?: resolveComicPage.invoke(entry.position)
            if (page == null) entry else entry.copy(id = page.bookmarkId, comicPage = page)
        }
        return orderedReaderBookmarks(canonical)
    }

    private fun commit(next: ReaderBookmarkSnapshot, undo: Change? = undoChange): Boolean {
        val saved = try {
            store.save(next)
        } catch (_: Exception) {
            false
        }
        if (!saved) {
            onStorageFailure()
            return false
        }
        state = next
        undoChange = undo
        onChange(next)
        return true
    }
}
