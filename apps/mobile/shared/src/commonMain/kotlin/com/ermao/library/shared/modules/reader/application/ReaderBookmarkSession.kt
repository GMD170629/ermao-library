package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.reader.domain.ComicPageReference
import com.ermao.library.shared.modules.reader.domain.ReaderBookmark
import com.ermao.library.shared.modules.reader.domain.ReaderBookmarkSnapshot
import com.ermao.library.shared.modules.reader.domain.ReaderBookmarkSyncTarget
import com.ermao.library.shared.modules.reader.domain.ReaderPositionReport
import com.ermao.library.shared.modules.reader.domain.orderedPdfBookmarks
import com.ermao.library.shared.modules.reader.domain.orderedReaderBookmarks
import com.ermao.library.shared.modules.reader.domain.pdfBookmarkId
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
    private val resolvePdfPage: ((ReaderPositionReport) -> Int?)? = null,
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
        state = saved.copy(bookmarks = normalized(saved.bookmarks, saved.pendingIds.orEmpty().toSet()))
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

    fun pdfBookmarkAt(position: ReaderPositionReport): ReaderBookmark? {
        val resolve = resolvePdfPage ?: return null
        val index = resolve(position) ?: return null
        return state.bookmarks.firstOrNull { resolve(it.position) == index }
    }

    fun toggle(id: String, position: ReaderPositionReport, label: String, createdAt: String): Boolean {
        val key = when {
            resolvePdfPage != null -> {
                pdfBookmarkAt(position)?.let { return remove(it.id) }
                val newId = pdfBookmarkId(resolvePdfPage.invoke(position) ?: return false)
                // An older record may have a misleading wire ID. Never remove it by ID alone.
                if (bookmark(newId) != null) return false
                newId
            }
            resolveComicPage != null -> resolveComicPage.invoke(position)?.bookmarkId ?: return false
            else -> id
        }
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
        val pendingIds = if (port == null || target == null) emptyList() else state.pendingIds?.let { pending ->
            // A PDF edit follows a physical page even when another device reuses its wire ID.
            val changed = bookmark(id) ?: next.firstOrNull { it.id == id }
            val page = changed?.let { resolvePdfPage?.invoke(it.position) }
            (pending + (page?.let(::pdfEditKey) ?: id)).distinct()
        }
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
        val merged = reconcile(remote.bookmarks) ?: return false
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

    private fun pdfEditKey(page: Int) = "page:" + pdfBookmarkId(page)

    private fun reconcile(remote: List<ReaderBookmark>): ReaderBookmarkSnapshot? {
        val resolve = resolvePdfPage ?: return state.reconcile(normalized(remote))
        val pending = state.pendingIds?.toSet() ?: return state
        if (pending.isEmpty()) return ReaderBookmarkSnapshot(orderedPdfBookmarks(remote, resolve))
        // Older snapshots only carried wire IDs. Upgrade entries that still have a Locator.
        val legacy = pending.filterNot { it.startsWith("page:pdf:position:") }.toSet()
        val local = state.bookmarks.filter { it.id in legacy || resolve(it.position)?.let(::pdfEditKey) in pending }
        val pagesById = local.associate { it.id to resolve(it.position) }
        val edits = (pending - pagesById.keys) + pagesById.map { (id, page) -> page?.let(::pdfEditKey) ?: id }
        val retained = mutableListOf<ReaderBookmark>()
        for (item in remote) {
            val page = resolve(item.position)
            // Two additions cannot be sent under the same wire ID. Preserve the pending edit.
            if (item.id in pagesById && pagesById[item.id] != page) return null
            if (item.id !in legacy && page?.let(::pdfEditKey) !in edits) retained.add(item)
        }
        return ReaderBookmarkSnapshot(orderedPdfBookmarks(local + retained, resolve), edits.toList())
    }

    private fun normalized(entries: List<ReaderBookmark>, pending: Set<String> = emptySet()): List<ReaderBookmark> {
        resolvePdfPage?.let { return orderedPdfBookmarks(entries, it, pending) }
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
