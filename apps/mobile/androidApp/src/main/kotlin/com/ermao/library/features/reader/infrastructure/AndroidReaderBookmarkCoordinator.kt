package com.ermao.library.features.reader.infrastructure

import com.ermao.library.features.reader.application.ReaderBookmarkChange
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncPort
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncTarget
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.reader.ReaderPositionReportJson
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The single Android owner for Reader v5 bookmark state and synchronization.
 *
 * A session supplies only format-specific position creation, identity and
 * navigation callbacks. The stored shape remains the existing opaque v5
 * position report, so EPUB, comic and PDF share one persistence contract.
 */
internal class AndroidReaderBookmarkCoordinator(
    private val bookmarkStore: AndroidReaderBookmarkStore?,
    private val bookmarkSyncPort: ReaderBookmarkSyncPort?,
    private val bookmarkSyncTarget: ReaderBookmarkSyncTarget?,
    private val currentPosition: () -> ReaderPositionReport?,
    private val bookmarkLabel: () -> String,
    private val bookmarkId: (ReaderPositionReport) -> String,
    private val navigateToPosition: (ReaderPositionReport) -> Boolean,
    private val nowEpochMillis: () -> Long = System::currentTimeMillis,
    private val supported: (ReaderBookmark) -> Boolean = { true },
) {
    private val positionJson = ReaderPositionReportJson()
    private val bookmarkSyncMutex = Mutex()
    private val _bookmarks = MutableStateFlow<List<ReaderBookmark>>(emptyList())
    private val _bookmarkSyncPending = MutableStateFlow(false)

    private var bookmarkRecords: List<AndroidReaderBookmarkRecord> = emptyList()
    private var removedBookmark: AndroidReaderBookmarkRecord? = null
    private var bookmarkScope: CoroutineScope? = null
    private var syncJob: Job? = null

    val bookmarks: StateFlow<List<ReaderBookmark>> = _bookmarks.asStateFlow()
    val bookmarkSyncPending: StateFlow<Boolean> = _bookmarkSyncPending.asStateFlow()

    /** Loads the durable local snapshot before the navigator is shown. */
    fun load() {
        val state = runCatching { bookmarkStore?.load() }.getOrNull() ?: return
        _bookmarks.value = state.bookmarks.mapNotNull(AndroidReaderBookmarkRecord::shared).filter(supported)
        bookmarkRecords = _bookmarks.value.map { it.record() }
        _bookmarkSyncPending.value = state.pending?.all { record -> record.shared()?.let(supported) == true } == true
    }

    /** Starts the existing refresh/outbox lifecycle on the session scope. */
    fun bind(scope: CoroutineScope) {
        bookmarkScope = scope
        if (bookmarkStore == null || bookmarkSyncPort == null || bookmarkSyncTarget == null) return
        syncJob?.cancel()
        syncJob = scope.launch {
            if (!_bookmarkSyncPending.value) refreshBookmarksFromServer()
            flushBookmarkOutbox()
        }
    }

    fun release() {
        syncJob?.cancel()
        syncJob = null
        bookmarkScope = null
    }

    fun toggleCurrentBookmark(): ReaderBookmarkChange? {
        if (bookmarkStore == null) return null
        val position = currentPosition() ?: return null
        val target = position.presentation
        val existingTextMark = target.currentHref?.let { href ->
            _bookmarks.value.firstOrNull { it.position.presentation.isTextBookmarkAt(href, target.totalProgression) }
        }
        val id = existingTextMark?.id ?: bookmarkId(position).takeIf(String::isNotBlank) ?: return null
        val existing = bookmarkRecords.firstOrNull { it.id == id }
        val added = existing == null
        val next = if (existing != null) {
            removedBookmark = existing
            bookmarkRecords.filterNot { it.id == id }
        } else {
            bookmarkRecords + AndroidReaderBookmarkRecord(
                id = id,
                positionJson = positionJson.encode(position),
                label = bookmarkLabel().take(MAXIMUM_BOOKMARK_LABEL_LENGTH),
                createdAt = Instant.ofEpochMilli(nowEpochMillis()).toString(),
            )
        }
        commitBookmarkMutation(next)
        return ReaderBookmarkChange(id, added)
    }

    fun undoBookmarkChange(change: ReaderBookmarkChange): Boolean =
        if (change.added) {
            if (bookmarkRecords.none { it.id == change.bookmarkId }) {
                false
            } else {
                commitBookmarkMutation(bookmarkRecords.filterNot { it.id == change.bookmarkId })
                true
            }
        } else {
            undoBookmarkRemoval(change.bookmarkId)
        }

    fun removeBookmark(id: String) {
        removedBookmark = bookmarkRecords.firstOrNull { it.id == id } ?: return
        commitBookmarkMutation(bookmarkRecords.filterNot { it.id == id })
    }

    fun undoBookmarkRemoval(id: String): Boolean {
        val bookmark = removedBookmark?.takeIf { it.id == id } ?: return false
        if (bookmarkRecords.any { it.id == id }) return false
        removedBookmark = null
        commitBookmarkMutation(bookmarkRecords + bookmark)
        return true
    }

    fun rename(id: String, label: String): Boolean {
        if (label.isBlank() || label.length > MAXIMUM_BOOKMARK_LABEL_LENGTH || bookmarkRecords.none { it.id == id }) return false
        commitBookmarkMutation(bookmarkRecords.map { if (it.id == id) it.copy(label = label.trim()) else it })
        return true
    }

    fun goToBookmark(id: String): Boolean {
        val record = bookmarkRecords.firstOrNull { it.id == id } ?: return false
        val position = runCatching { positionJson.decode(record.positionJson) }.getOrNull() ?: return false
        return navigateToPosition(position)
    }

    private fun commitBookmarkMutation(next: List<AndroidReaderBookmarkRecord>) {
        val store = bookmarkStore ?: return
        val ordered = next.sortedWith(compareBy<AndroidReaderBookmarkRecord>({
            runCatching { positionJson.decode(it.positionJson).presentation.displayPercent }
                .getOrDefault(0.0)
        }, { it.createdAt }, { it.id }))
        val hasSyncTarget = bookmarkSyncPort != null && bookmarkSyncTarget != null
        store.save(
            AndroidReaderBookmarkState(
                bookmarks = ordered,
                pending = ordered.takeIf { hasSyncTarget },
            ),
        )
        bookmarkRecords = ordered
        _bookmarks.value = ordered.mapNotNull(AndroidReaderBookmarkRecord::shared)
        _bookmarkSyncPending.value = hasSyncTarget
        if (hasSyncTarget) bookmarkScope?.launch { flushBookmarkOutbox() }
    }

    private suspend fun refreshBookmarksFromServer() {
        val store = bookmarkStore ?: return
        val port = bookmarkSyncPort ?: return
        val target = bookmarkSyncTarget ?: return
        val response = port.load(target)
        if (!response.succeeded) return
        val state = store.load()
        if (state.pending?.all { it.shared()?.let(supported) == true } == true) return
        val merged = response.bookmarks.filter(supported)
        val records = merged.map { it.record() }
        store.save(AndroidReaderBookmarkState(records, null))
        bookmarkRecords = records
        _bookmarks.value = merged
        _bookmarkSyncPending.value = false
    }

    private suspend fun flushBookmarkOutbox() = bookmarkSyncMutex.withLock {
        val store = bookmarkStore ?: return@withLock
        val port = bookmarkSyncPort ?: return@withLock
        val target = bookmarkSyncTarget ?: return@withLock
        while (true) {
            val before = store.load()
            val pending = before.pending ?: break
            val decoded = pending.mapNotNull(AndroidReaderBookmarkRecord::shared).filter(supported)
            if (decoded.size != pending.size) break
            val response = port.replace(target, decoded)
            if (!response.succeeded) break
            val latest = store.load()
            if (latest.pending != pending) continue
            val accepted = response.bookmarks.filter(supported)
            val acknowledged = accepted.map { it.record() }
            store.save(AndroidReaderBookmarkState(acknowledged, null))
            bookmarkRecords = acknowledged
            _bookmarks.value = accepted
            _bookmarkSyncPending.value = false
            break
        }
    }

    private companion object {
        const val MAXIMUM_BOOKMARK_LABEL_LENGTH = 500
    }
}

private val bookmarkPositionJson = ReaderPositionReportJson()

private fun AndroidReaderBookmarkRecord.shared(): ReaderBookmark? = runCatching {
    Instant.parse(createdAt)
    ReaderBookmark(
        id = id,
        position = bookmarkPositionJson.decode(positionJson),
        label = label,
        createdAt = createdAt,
    )
}.getOrNull()

private fun ReaderBookmark.record(): AndroidReaderBookmarkRecord = AndroidReaderBookmarkRecord(
    id = id,
    positionJson = bookmarkPositionJson.encode(position),
    label = label,
    createdAt = createdAt,
)
