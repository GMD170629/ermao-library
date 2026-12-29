package com.ermao.library.features.reader.infrastructure

import com.ermao.library.features.reader.application.ReaderBookmarkChange
import com.ermao.library.shared.modules.reader.ComicPageReference
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderBookmarkSession
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncPort
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncTarget
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import java.time.Instant
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Adapts shared bookmarks to the navigator, the Android clock and Compose state. */
internal class AndroidReaderBookmarkCoordinator(
    private val bookmarkStore: AndroidReaderBookmarkStore?,
    bookmarkSyncPort: ReaderBookmarkSyncPort?,
    bookmarkSyncTarget: ReaderBookmarkSyncTarget?,
    private val currentPosition: () -> ReaderPositionReport?,
    private val bookmarkLabel: () -> String,
    private val bookmarkId: (ReaderPositionReport) -> String,
    private val navigateToPosition: (ReaderPositionReport) -> Boolean,
    private val nowEpochMillis: () -> Long = System::currentTimeMillis,
    private val supported: (ReaderBookmark) -> Boolean = { true },
    resolveComicPage: ((ReaderPositionReport) -> ComicPageReference?)? = null,
    private val resolvePdfPage: ((ReaderPositionReport) -> Int?)? = null,
) {
    private val _bookmarks = MutableStateFlow<List<ReaderBookmark>>(emptyList())
    private val _bookmarkSyncPending = MutableStateFlow(false)
    val bookmarks: StateFlow<List<ReaderBookmark>> = _bookmarks.asStateFlow()
    val bookmarkSyncPending: StateFlow<Boolean> = _bookmarkSyncPending.asStateFlow()
    private var session = bookmarkStore?.let { store ->
        ReaderBookmarkSession(
            store, bookmarkSyncPort, bookmarkSyncTarget, resolveComicPage,
            onChange = {
                _bookmarks.value = it.bookmarks.filter(supported)
                _bookmarkSyncPending.value = it.hasPending
            },
            resolvePdfPage = resolvePdfPage,
            onStorageFailure = { Logger.getLogger("ReaderBookmarks").warning("bookmark_storage_failed") },
        )
    }

    suspend fun bindPdfEdition(editionKey: String) {
        val store = bookmarkStore ?: return
        try {
            withContext(Dispatchers.IO) { store.bindPdf(editionKey) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // No valid edition binding: keep the PDF readable, but do not load, edit or sync this collection.
            session?.close()
            session = null
            Logger.getLogger("ReaderBookmarks").log(Level.WARNING, "bookmark_storage_failed", failure)
        }
    }

    fun load() { session?.load() }
    fun bind(scope: CoroutineScope) { session?.bind(scope) }
    fun refresh() { session?.refresh() }
    fun release() { session?.close() }

    fun toggleCurrentBookmark(): ReaderBookmarkChange? {
        val owner = session ?: return null
        val position = currentPosition() ?: return null
        val target = position.presentation
        val existing = if (resolvePdfPage != null) owner.pdfBookmarkAt(position) else target.currentHref?.let { href ->
            _bookmarks.value.firstOrNull { it.position.presentation.isTextBookmarkAt(href, target.totalProgression) }
        }
        val id = existing?.id ?: bookmarkId(position).takeIf(String::isNotBlank) ?: return null
        val added = owner.bookmark(id) == null
        val createdAt = Instant.ofEpochMilli(nowEpochMillis()).toString()
        if (!owner.toggle(id, position, bookmarkLabel(), createdAt)) return null
        return ReaderBookmarkChange(id, added)
    }

    fun undoBookmarkChange(change: ReaderBookmarkChange): Boolean = session?.undo(change.bookmarkId) == true

    fun renameBookmark(id: String, name: String): Boolean = session?.rename(id, name) == true

    fun removeBookmark(id: String): Boolean = session?.remove(id) == true

    fun undoBookmarkRemoval(id: String): Boolean = session?.undo(id) == true

    fun goToBookmark(id: String): Boolean {
        val entry = session?.bookmark(id) ?: return false
        return navigateToPosition(entry.position)
    }
}
