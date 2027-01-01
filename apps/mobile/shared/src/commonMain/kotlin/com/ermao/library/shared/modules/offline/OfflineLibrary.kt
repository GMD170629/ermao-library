package com.ermao.library.shared.modules.offline

import com.ermao.library.shared.core.network.ApiClientFactory
import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.modules.auth.Observation
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.downloads.CompletedDownloadArtifact
import com.ermao.library.shared.modules.downloads.DownloadCatalogRepository
import com.ermao.library.shared.modules.reader.application.ComicVolumeNavigation
import com.ermao.library.shared.modules.reader.application.ReaderBootstrapResource
import com.ermao.library.shared.modules.reader.application.ReaderLocalVersionQuery
import com.ermao.library.shared.modules.reader.domain.ReaderSourceFormat
import com.ermao.library.shared.modules.reader.application.ReaderPendingAccess
import com.ermao.library.shared.modules.downloads.toDownloadNamespace
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.infrastructure.KtorContentRepository
import com.ermao.library.shared.modules.reader.ReaderPositionPresentationQuery
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.modules.shelf.application.ShelfCatalogRepository
import com.ermao.library.shared.modules.shelf.application.ShelfRepository
import com.ermao.library.shared.modules.shelf.domain.ShelfErrorKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal val AppErrorKind.isDisconnection: Boolean get() = when (this) {
    AppErrorKind.NetworkUnavailable, AppErrorKind.Timeout, AppErrorKind.TlsFailure,
    AppErrorKind.ServiceUnavailable, AppErrorKind.ServerFailure -> true
    else -> false
}

enum class ServerReachability { Checking, Online, Offline, Legacy, SessionChanged, SyncFailed }

data class OfflineLibraryState(
    val namespace: PrivateDataNamespace? = null,
    val server: ServerReachability = ServerReachability.Checking,
    val revision: Long = 0,
    val ready: Boolean = false,
    val syncing: Boolean = false,
    val lastCatalogSync: Long = 0,
    val noteRetry: Long = 0,
    val pendingMemberships: Int = 0,
    val pendingProgress: Boolean = false,
    val positionConflict: OfflinePositionConflict? = null,
    val progressFailed: Boolean = false,
    val downloadMode: OfflineDownloadMode = OfflineDownloadMode.OnDemand,
    val copies: OfflineCopies = OfflineCopies(),
    val shelfOptionsRevision: Long = 0,
    val lastError: String? = null,
) {
    val offline: Boolean get() = server == ServerReachability.Offline
    val hasPendingChanges: Boolean get() = pendingProgress || progressFailed || pendingMemberships > 0
}

data class OfflineBookAvailability(
    val downloadedResourceIds: Set<String>,
    val total: Int,
) {
    val downloaded: Int get() = downloadedResourceIds.size
    fun contains(resourceId: String): Boolean = resourceId in downloadedResourceIds
}

fun interface OfflineLibraryObserver {
    fun changed(state: OfflineLibraryState)
}

private class ActiveLibrary(
    val context: ContentRequestContext,
    val downloads: DownloadCatalogRepository,
    val positions: ReaderPositionPresentationQuery?,
    val clientId: String?,
    val transfers: ShelfDownloadTarget?,
    val shelfChanges: Channel<Unit> = Channel(Channel.CONFLATED),
)

/** Shared by the shell, all screens, and the native readers for the lifetime of the process. */
class OfflineLibrary internal constructor(
    path: String,
    private val clients: ApiClientFactory,
) : ReaderLocalVersionQuery {
    internal val store = CatalogStore(CatalogDatabase(path))
    internal val remote = KtorContentRepository(clients)
    val content: com.ermao.library.shared.modules.library.ContentRepository = OfflineContentRepository(this, remote)
    private val membership = OfflineShelves(this, clients)
    val shelves: ShelfRepository get() = membership
    val shelfCatalog: ShelfCatalogRepository get() = membership
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val active = MutableStateFlow<ActiveLibrary?>(null)
    private val visible = MutableStateFlow(false)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val files = Channel<Unit>(Channel.CONFLATED)
    private val covers = Channel<Unit>(Channel.CONFLATED)
    private val prepare = Channel<Unit>(Channel.CONFLATED)
    private val mediaInUse = MutableStateFlow(false)
    private val syncLock = Mutex()
    private val localLock = Mutex()
    private val status = MutableStateFlow(OfflineLibraryState())
    val state = status.asStateFlow()
    val currentState: OfflineLibraryState get() = status.value

    init {
        jobs.launch {
            active.collectLatest { session ->
                if (session != null) {
                    refreshFiles(session)
                    for (ignored in files) refreshFiles(session)
                }
            }
        }
        jobs.launch {
            active.combine(visible) { session, foreground -> session.takeIf { foreground } }
                .collectLatest { session ->
                    if (session != null) synchronize(session)
                }
        }
    }

    fun attach(
        context: ContentRequestContext,
        downloads: DownloadCatalogRepository,
        positions: ReaderPositionPresentationQuery?,
        clientId: String?,
        transfers: ShelfDownloadTarget? = null,
    ) {
        if (active.value?.context == context) return
        active.value = null
        mediaInUse.value = false
        status.value = OfflineLibraryState(namespace = context.namespace)
        active.value = ActiveLibrary(context, downloads, positions, clientId, transfers)
    }

    fun detach() {
        active.value = null
        status.value = OfflineLibraryState()
    }

    @Throws(Exception::class)
    suspend fun purge(namespace: PrivateDataNamespace) {
        if (active.value?.context?.namespace == namespace) detach()
        syncLock.withLock { localLock.withLock { store.purge(namespace) } }
    }

    fun foreground(started: Boolean) {
        visible.value = started
        if (started) localChanged()
    }

    fun refresh() {
        wake.trySend(Unit)
        localChanged()
    }

    fun syncNow() {
        active.value?.publish { it.copy(noteRetry = it.noteRetry + 1) }
        refresh()
    }

    @Throws(Exception::class)
    suspend fun storage(
        namespace: PrivateDataNamespace, files: List<OfflineFileUsage>, nativeCoverBytes: Long,
    ): OfflineStorage {
        val session = checkNotNull(active.value?.takeIf { it.context.namespace == namespace })
        val snapshot = store.database.read { storageUsage(namespace.owner, files, nativeCoverBytes) }
        check(active.value === session)
        return snapshot
    }

    @Throws(Exception::class)
    suspend fun clearCache(namespace: PrivateDataNamespace, cache: OfflineCache) {
        localLock.withLock {
            check(active.value?.context?.namespace == namespace)
            store.database.write {
                when (cache) {
                    OfflineCache.Covers -> runSql("DELETE FROM cover WHERE owner=?", namespace.owner)
                    OfflineCache.Navigation -> runSql("DELETE FROM navigation WHERE owner=?", namespace.owner)
                }
            }
        }
    }

    fun mediaActive(active: Boolean) {
        mediaInUse.value = active
    }

    fun localChanged() {
        files.trySend(Unit)
    }

    @Throws(Exception::class)
    suspend fun shelfSummary(namespace: PrivateDataNamespace, id: String): OfflineShelfSummary? {
        val session = active.value?.takeIf { it.context.namespace == namespace } ?: return null
        val copies = currentState.copies
        return store.database.read { shelfSummary(namespace.owner, id, copies) }.takeIf { active.value === session }
    }

    @Throws(Exception::class)
    suspend fun keepShelf(namespace: PrivateDataNamespace, id: String, enabled: Boolean) =
        editShelfDownloads(namespace) { owner ->
            if (enabled) runSql("INSERT OR IGNORE INTO kept_shelf VALUES(?,?)", owner, id)
            else runSql("DELETE FROM kept_shelf WHERE owner=? AND shelf=?", owner, id)
        }

    @Throws(Exception::class)
    suspend fun downloadShelfOnce(namespace: PrivateDataNamespace, id: String) =
        editShelfDownloads(namespace) { owner -> requestShelf(owner, id, currentState.copies) }

    @Throws(Exception::class)
    suspend fun removedDownload(namespace: PrivateDataNamespace, resourceId: String) {
        editShelfDownloads(namespace) { owner -> excludeFromKeptShelves(owner, resourceId) }
        localChanged()
    }

    private suspend fun editShelfDownloads(
        namespace: PrivateDataNamespace, edit: androidx.sqlite.SQLiteConnection.(String) -> Unit,
    ) = localLock.withLock {
        val session = checkNotNull(active.value?.takeIf { it.context.namespace == namespace })
        store.database.write { edit(namespace.owner) }
        session.publish { it.copy(shelfOptionsRevision = it.shelfOptionsRevision + 1) }
        session.shelfChanges.trySend(Unit)
        Unit
    }

    @Throws(Exception::class)
    suspend fun setDownloadMode(namespace: PrivateDataNamespace, mode: OfflineDownloadMode) {
        val session = checkNotNull(active.value?.takeIf { it.context.namespace == namespace })
        localLock.withLock {
            check(active.value === session)
            store.database.write {
                runSql("INSERT OR REPLACE INTO preference(owner,downloads) VALUES(?,?)", namespace.owner, mode.key)
            }
            session.publish { it.copy(downloadMode = mode) }
        }
    }

    @Throws(Exception::class)
    suspend fun downloadPlan(namespace: PrivateDataNamespace, resourceId: String): List<String> {
        val session = active.value?.takeIf { it.context.namespace == namespace } ?: return emptyList()
        val current = currentState
        if (current.offline || current.server == ServerReachability.SessionChanged ||
            current.downloadMode == OfflineDownloadMode.OnDemand
        ) return emptyList()
        val ids = store.downloadPlan(namespace, resourceId, session.downloads)
        return ids.takeIf { session === active.value && current.downloadMode == currentState.downloadMode }.orEmpty()
    }

    override suspend fun accepts(artifact: CompletedDownloadArtifact): Boolean {
        val namespace = artifact.identity.namespace
        val current = currentState
        if (current.namespace != null && (current.namespace.toDownloadNamespace() != namespace ||
                current.server == ServerReachability.SessionChanged)
        ) return false
        return store.database.read {
            findResource(namespace.stableKey, artifact.identity.resourceId)?.matches(artifact) ?: true
        }
    }

    /** A completed transfer may have just landed, before the next catalog refresh. */
    @Throws(Exception::class)
    suspend fun missingOffline(context: ContentRequestContext, resourceId: String): Boolean {
        if (!currentState.offline) return false
        val session = active.value?.takeIf { it.context.namespace == context.namespace } ?: return true
        val namespace = context.namespace.toDownloadNamespace()
        val missing = session.downloads.listArtifacts(namespace).none {
            it.identity.namespace == namespace && it.identity.resourceId == resourceId && accepts(it)
        }
        if (missing && session === active.value) refresh()
        return missing && currentState.offline
    }

    @Throws(Exception::class)
    suspend fun localAudio(
        context: ContentRequestContext,
        resourceId: String,
        assetId: String?,
    ): CompletedDownloadArtifact? {
        val session = active.value?.takeIf { it.context.namespace == context.namespace } ?: return null
        val namespace = context.namespace.toDownloadNamespace()
        val candidates = session.downloads.listArtifacts(namespace).filter {
            it.identity.namespace == namespace && it.identity.resourceId == resourceId &&
                it.descriptor.readerType == com.ermao.library.shared.modules.downloads.DownloadReaderType.Audio &&
                (assetId == null || assetId == it.identity.assetId)
        }
        return candidates.sortedByDescending { it.completedAtEpochMillis }
            .firstOrNull { accepts(it) }?.takeIf { session === active.value }
    }

    @Throws(Exception::class)
    suspend fun comicDirectory(
        namespace: PrivateDataNamespace,
        bookId: String,
        resourceId: String,
        artifacts: List<CompletedDownloadArtifact>,
    ): ComicVolumeNavigation? {
        val session = active.value?.takeIf { it.context.namespace == namespace } ?: return null
        if (!currentState.ready || currentState.server == ServerReachability.Legacy) return null
        val rows = store.database.read { volumeRows(namespace.owner, bookId) }
        val available = rows.mapNotNull { entry ->
            val format = ReaderSourceFormat.fromWireValue(entry.format) ?: return@mapNotNull null
            if (!format.isComic || entry.hidden || !entry.readable) return@mapNotNull null
            ReaderBootstrapResource(
                entry.id, entry.title.ifBlank { entry.id }, entry.bookId, format, sortOrder = entry.sortOrder,
                resourceIndex = entry.resourceIndex, progress = entry.progress,
                resourceCompleted = entry.resourceCompleted, lastReadAt = entry.lastReadAt,
            )
        }
        if (session !== active.value || available.none { it.resourceId == resourceId }) return null
        val versions = rows.associateBy { it.id }
        return ComicVolumeNavigation(
            namespace.toDownloadNamespace(), bookId, resourceId, available,
            artifacts.filter { versions[it.identity.resourceId]?.matches(it) == true },
            disconnected = currentState.server != ServerReachability.Online,
        )
    }

    @Throws(Exception::class)
    suspend fun availability(namespace: PrivateDataNamespace, bookId: String): OfflineBookAvailability =
        store.database.read {
            val resources = rows(
                """SELECT r.id, a.resource IS NOT NULL FROM resource r
                   LEFT JOIN available a ON a.owner=r.owner AND a.resource=r.id AND a.book=r.book
                   WHERE r.owner=? AND r.book=?""",
                namespace.owner, bookId,
            ) { getText(0) to (getInt(1) != 0) }
            OfflineBookAvailability(resources.filter { it.second }.mapTo(mutableSetOf()) { it.first }, resources.size)
        }

    @Throws(Exception::class)
    suspend fun resolvePosition(conflict: OfflinePositionConflict, keepLocal: Boolean) {
        val session = active.value ?: return
        if (currentState.positionConflict !== conflict) return
        val access = session.positions as? ReaderPendingAccess ?: return
        access.resolve(conflict, keepLocal)
        session.publish {
            if (it.positionConflict === conflict) it.copy(positionConflict = null, revision = it.revision + 1) else it
        }
        refresh()
    }

    fun observe(observer: OfflineLibraryObserver): Observation {
        val job = jobs.launch(Dispatchers.Main.immediate) { state.collect(observer::changed) }
        return Observation { job.cancel() }
    }

    @Throws(Exception::class)
    suspend fun close() = withContext(Dispatchers.IO + NonCancellable) {
        detach()
        jobs.coroutineContext.job.cancelAndJoin()
        store.database.close()
    }

    internal fun memberships(namespace: PrivateDataNamespace, count: Int) {
        status.update { if (it.namespace == namespace) it.copy(pendingMemberships = count) else it }
    }

    internal fun changed(namespace: PrivateDataNamespace) {
        status.update { if (it.namespace == namespace) it.copy(revision = it.revision + 1) else it }
    }

    private fun ActiveLibrary.publish(block: (OfflineLibraryState) -> OfflineLibraryState) {
        status.update { before ->
            if (this !== active.value || before.namespace != context.namespace) return@update before
            val candidate = block(before)
            val recovered = (before.offline || before.server == ServerReachability.SyncFailed) &&
                candidate.server == ServerReachability.Online
            val after = if (recovered) candidate.copy(noteRetry = candidate.noteRetry + 1) else candidate
            val sourceChanged = before.offline != after.offline ||
                (before.server == ServerReachability.Legacy) != (after.server == ServerReachability.Legacy)
            if (sourceChanged && after.revision == before.revision) after.copy(revision = before.revision + 1)
            else after
        }
    }

    private suspend fun refreshFiles(session: ActiveLibrary) {
        val ns = session.context.namespace
        try {
            localLock.withLock {
                if (session !== active.value) return@withLock
                val tasks = session.downloads.listTasks(ns.toDownloadNamespace())
                currentCoroutineContext().ensureActive()
                val (filesChanged, copies) = store.downloads(ns, tasks)
                var changed = filesChanged
                var pendingProgress = false
                if (session.positions != null && session.clientId != null) {
                    val reader = ReaderSyncNamespace(ns.serverIdentity, ns.userId, ns.authorizationVersion)
                    val pending = session.positions.load(reader, session.clientId)
                    pendingProgress = pending.isNotEmpty()
                    val existing = if (session.positions is ReaderPendingAccess) {
                        store.localDownloadPositions(ns, reader, session.clientId, session.positions)
                    } else emptyList()
                    if (store.presentations(ns, pending, existing)) changed = true
                }
                if (changed) {
                    covers.trySend(Unit)
                    prepare.trySend(Unit)
                }
                val cursor = store.cursor(ns)
                val mode = store.database.read { preference(ns.owner) }
                memberships(ns, membership.pending(ns))
                session.publish {
                    it.copy(
                        ready = cursor.ready, lastCatalogSync = cursor.lastCatalogSync, downloadMode = mode,
                        copies = copies, pendingProgress = pendingProgress, revision = it.revision + if (changed) 1 else 0,
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            session.publish { it.copy(lastError = error.message ?: "OFFLINE_FILES") }
        }
    }

    private suspend fun prefetchCovers(session: ActiveLibrary) {
        for (ignored in covers) {
            val context = session.context
            if (currentState.server != ServerReachability.Online) continue
            try {
                for (path in store.missingCovers(context.namespace.owner)) {
                    if (session !== active.value || currentState.server != ServerReachability.Online) break
                    val response = content.loadCover(context, path, null)
                    if (response is com.ermao.library.shared.modules.library.ContentResult.Failure &&
                        response.error.kind.isDisconnection
                    ) break
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A thumbnail is optional. Retry missing versions on the next successful sync.
            }
        }
    }

    private suspend fun prepareDownloads(session: ActiveLibrary) {
        val access = session.positions as? ReaderPendingAccess ?: return
        val client = session.clientId ?: return
        mediaInUse.collectLatest { busy ->
            if (busy) return@collectLatest
            prepare.trySend(Unit)
            for (ignored in prepare) {
                if (currentState.server != ServerReachability.Online) continue
                try {
                    store.preparePositions(session.context, clients, access, client)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    session.publish { it.copy(lastError = failure.message ?: "OFFLINE_POSITION") }
                }
            }
        }
    }

    private suspend fun synchronize(session: ActiveLibrary) = coroutineScope {
        launch { prepareDownloads(session) }
        launch { prefetchCovers(session) }
        launch { prepareShelves(session) }
        var retry = 2_000L
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                session.publish { it.copy(syncing = true) }
                try {
                    syncLock.withLock {
                        if (session === active.value) synchronizeWindow(session)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    session.publish {
                        it.copy(server = ServerReachability.SyncFailed, lastError = error.message ?: "OFFLINE_SYNC")
                    }
                }
                session.publish { it.copy(syncing = false) }
                val failed = currentState.offline || currentState.server == ServerReachability.SyncFailed || currentState.progressFailed
                val delay = if (failed) retry else 60_000L
                retry = if (failed) (retry * 2).coerceAtMost(30_000L) else 2_000L
                withTimeoutOrNull(delay) { wake.receive() }
            }
        } finally {
            session.publish { it.copy(syncing = false) }
        }
    }

    private suspend fun prepareShelves(session: ActiveLibrary) {
        val target = session.transfers ?: return
        val namespace = session.context.namespace
        for (signal in session.shelfChanges) {
            if (currentState.server != ServerReachability.Online) continue
            try {
                val plan = store.shelfPlan(namespace, session.downloads)
                for (id in plan) {
                    currentCoroutineContext().ensureActive()
                    if (active.value !== session || currentState.server != ServerReachability.Online) break
                    // A changed shelf or manual removal invalidates the remaining plan, not an accepted transfer.
                    if (session.shelfChanges.tryReceive().isSuccess) {
                        session.shelfChanges.trySend(Unit)
                        break
                    }
                    target.downloadMissing(id)
                    localChanged()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                session.publish { it.copy(lastError = error.message ?: "OFFLINE_SHELF_DOWNLOAD") }
            }
        }
    }

    private suspend fun synchronizeWindow(session: ActiveLibrary) {
        val context = session.context
        val ns = context.namespace
        var cursor = store.cursor(ns)
        session.publish { it.copy(ready = cursor.ready, lastCatalogSync = cursor.lastCatalogSync) }
        val client = clients.create(context.profile)
        try {
            var catchUp = cursor.until != null
            var followed = false
            var published = false
            var dirty = false
            do {
                val result = client.getCatalog(cursor)
                currentCoroutineContext().ensureActive()
                if (result is ApiResult.Failure) {
                    val kind = result.error.kind
                    val server = when {
                        kind == AppErrorKind.Unauthorized || kind == AppErrorKind.Forbidden -> ServerReachability.SessionChanged
                        kind == AppErrorKind.NotFoundOrUnavailable -> ServerReachability.Legacy
                        kind.isDisconnection -> ServerReachability.Offline
                        else -> ServerReachability.SyncFailed
                    }
                    session.publish {
                        it.copy(server = server, lastError = result.error.code, revision = it.revision + if (dirty) 1 else 0)
                    }
                    return
                }
                val page = (result as ApiResult.Success).value
                if (!page.matches(ns)) {
                    session.publish { it.copy(server = ServerReachability.SessionChanged) }
                    return
                }
                if (page.more) catchUp = true
                if (store.apply(ns, cursor, page)) dirty = true
                cursor = store.cursor(ns)
                if (!published || !page.more) {
                    val notify = dirty
                    session.publish {
                        it.copy(
                            server = ServerReachability.Online,
                            ready = cursor.ready,
                            lastCatalogSync = cursor.lastCatalogSync,
                            revision = it.revision + if (notify) 1 else 0,
                            lastError = null,
                        )
                    }
                    published = true
                    dirty = false
                }
                if (page.more) continue
                if (!catchUp) break
                if (followed) {
                    // A busy importer can keep producing full windows. Give uploads a turn before continuing.
                    wake.trySend(Unit)
                    break
                }
                followed = true
                catchUp = false
            } while (true)
            refreshFiles(session)
            covers.trySend(Unit)
            prepare.trySend(Unit)
            val delivered = store.deliverProgress(
                context, clients, session.positions, session.clientId, currentState.positionConflict,
            )
            session.publish { it.copy(positionConflict = delivered.conflict, progressFailed = delivered.failed) }
            if (delivered.advanced) wake.trySend(Unit)
            val shelfError = membership.synchronize(context, client)
            memberships(ns, membership.pending(ns))
            if (shelfError == null) session.shelfChanges.trySend(Unit)
            if (shelfError != null) {
                val reachability = when (shelfError.kind) {
                    ShelfErrorKind.Unauthorized -> ServerReachability.SessionChanged
                    ShelfErrorKind.Offline -> ServerReachability.Offline
                    else -> ServerReachability.SyncFailed
                }
                session.publish { it.copy(server = reachability, lastError = shelfError.code) }
            }
        } finally {
            client.close()
        }
    }
}
