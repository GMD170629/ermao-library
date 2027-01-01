package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.downloads.CompletedDownloadArtifact
import com.ermao.library.shared.modules.downloads.DownloadNamespace
import com.ermao.library.shared.modules.downloads.DownloadReaderType
import com.ermao.library.shared.modules.library.BookContentReadingOrder
import com.ermao.library.shared.modules.reader.domain.ReaderLocalProgressIdentity
import com.ermao.library.shared.modules.reader.domain.ReaderSyncNamespace
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class VolumeIdentity(val id: String, val title: String, val number: Double?)

@Serializable
private data class VolumeOrder(val account: String, val book: String, val entries: List<VolumeIdentity>)

data class ComicVolume(
    val resourceId: String,
    val title: String,
    val percent: Int?,
    val completed: Boolean,
    val hasProgress: Boolean,
    val artifact: CompletedDownloadArtifact?,
    val number: Double?,
) {
    val downloaded get() = artifact != null
}

/** Server order and membership are authoritative. Offline navigation only uses this account's verified copies. */
class ComicVolumeNavigation private constructor(
    private val namespace: DownloadNamespace,
    private val bookId: String,
    private val resourceId: String,
    val offline: Boolean,
    val ordered: List<ComicVolume>,
    private val skipRead: Boolean,
    private val skipDuplicates: Boolean,
) {
    constructor(
        namespace: DownloadNamespace, bookId: String, resourceId: String,
        available: List<ReaderBootstrapResource>?, artifacts: List<CompletedDownloadArtifact>,
    ) : this(namespace, bookId, resourceId, available == null,
        orderedVolumes(namespace, bookId, available, artifacts), false, false)

    /** A synced directory can still describe a missing volume while the server is unreachable. */
    internal constructor(
        namespace: DownloadNamespace, bookId: String, resourceId: String,
        available: List<ReaderBootstrapResource>, artifacts: List<CompletedDownloadArtifact>, disconnected: Boolean,
    ) : this(namespace, bookId, resourceId, disconnected,
        orderedVolumes(namespace, bookId, available, artifacts), false, false)

    /** Cache only the catalog. Never persist copies, progress or a filtered sequence in it. */
    val snapshotKey: String get() = "comic-order\u0000$bookId"

    fun snapshot(): String? {
        if (offline || index < 0) return null
        val ids = ordered.map { VolumeIdentity(it.resourceId, it.title, it.number) }
        return Json.encodeToString(VolumeOrder.serializer(), VolumeOrder(namespace.stableKey, bookId, ids))
    }

    /** A missing copy is a gap. Do not silently advance from volume 1 to volume 3. */
    fun withOfflineOrder(snapshot: String?): ComicVolumeNavigation {
        if (!offline || snapshot == null) return this
        val catalog = runCatching { Json.decodeFromString(VolumeOrder.serializer(), snapshot) }.getOrNull()
            ?.takeIf { it.book == bookId && it.account == namespace.stableKey } ?: return this
        val copies = ordered.associateBy { it.resourceId }
        if (catalog.entries.none { it.id == resourceId } || catalog.entries.any { it.id.isBlank() || it.number?.isFinite() == false } ||
            catalog.entries.distinctBy { it.id }.size != catalog.entries.size) return this
        val entries = catalog.entries.map { row ->
            ComicVolume(row.id, row.title, null, false, false, copies[row.id]?.artifact, row.number)
        }
        return ComicVolumeNavigation(namespace, bookId, resourceId, true, entries, skipRead, skipDuplicates)
    }

    /** Keep the full authorized order so a preference change never has to reload the catalog. */
    fun filtered(skipRead: Boolean, skipDuplicates: Boolean): ComicVolumeNavigation =
        ComicVolumeNavigation(namespace, bookId, resourceId, offline, ordered, skipRead, skipDuplicates)

    val index = ordered.indexOfFirst { it.resourceId == resourceId }
    // Backtracking must still reach the volume that was just completed.
    val previous: ComicVolume? = (index - 1 downTo 0).firstOrNull { at ->
        !skipDuplicates || ordered[index].number == null || ordered[at].number != ordered[index].number
    }?.let(ordered::get)?.takeIf { !offline || it.downloaded }

    fun adjacent(forward: Boolean): ComicVolume? = if (forward) next else previous

    fun coverCandidate(pageIndex: Int, pageCount: Int): ComicVolume? =
        next?.takeIf { !offline && !it.downloaded && pageIndex in 0 until pageCount && pageIndex >= pageCount - 2 }

    private fun followingVolumes(): Sequence<ComicVolume> {
        if (index < 0) return emptySequence()
        val seen = mutableSetOf<Double>()
        ordered[index].number?.let(seen::add)
        return (index + 1..ordered.lastIndex).asSequence().map(ordered::get).filter { volume ->
            (!skipRead || !volume.completed) &&
                (!skipDuplicates || volume.number == null || seen.add(volume.number))
        }
    }

    private val following = followingVolumes().takeWhile { !offline || it.downloaded }.toList()
    private var cursor = 0
    var next: ComicVolume? = following.firstOrNull()
        private set
    val downloadable: List<ComicVolume>
        get() = if (offline) emptyList() else following.asSequence().drop(cursor).filterNot { it.downloaded }.toList()

    private var nextChecked = false
    private fun pendingCheck() = if (!skipRead || nextChecked) null else next

    fun pendingProgressIdentity(clientId: String): ReaderLocalProgressIdentity? = pendingCheck()?.let {
        ReaderLocalProgressIdentity(
            ReaderSyncNamespace(namespace.serverIdentity, namespace.userId, namespace.authorizationVersion),
            clientId, bookId, it.resourceId,
        )
    }

    /** A completion check must never start a sync session or change the target position. */
    @Throws(Exception::class)
    suspend fun readAdjacentProgress(store: ReaderPositionSyncStateStore) {
        val volume = pendingCheck() ?: return
        val position = if (offline) {
            store.loadPosition(volume.resourceId)?.takeIf { it.resourceId == volume.resourceId }?.position
        } else store.loadPositionSyncState().pending?.takeIf { it.resourceId == volume.resourceId }?.position
        val percent = position?.presentation?.displayPercent
        val updated = if (percent == null) volume else volume.copy(
            percent = percent.roundToInt(), completed = percent >= 100.0, hasProgress = true,
        )
        nextChecked = !updated.completed
        next = if (nextChecked) updated else following.getOrNull(++cursor)
    }
}

private fun orderedVolumes(
    namespace: DownloadNamespace, bookId: String, available: List<ReaderBootstrapResource>?,
    artifacts: List<CompletedDownloadArtifact>,
): List<ComicVolume> {
    val ranks = BookContentReadingOrder.ranks(namespace.serverIdentity, namespace.userId, namespace.authorizationVersion, bookId)
    val local = artifacts.asSequence()
        .filter { it.identity.namespace == namespace && it.identity.bookId == bookId &&
            it.descriptor.readerType == DownloadReaderType.Comic }
        .sortedByDescending { it.completedAtEpochMillis }
        .distinctBy { it.identity.resourceId }
        .associateBy { it.identity.resourceId }
    return available
        ?.filter { it.bookId == bookId && it.sourceFormat.isComic }
        ?.inReadingOrder({ it.resourceIndex }, { it.sortOrder }, { it.displayTitle }, { it.resourceId }, ranks)
        ?.map {
            ComicVolume(
                it.resourceId, it.displayTitle, it.progress.roundToInt(), it.resourceCompleted,
                it.resourceCompleted || it.progress > 0 || it.lastReadAt != null, local[it.resourceId], it.resourceIndex,
            )
        } ?: local.values.inReadingOrder(
            { it.descriptor.resourceIndex }, { it.descriptor.resourceSortOrder ?: Int.MAX_VALUE },
            { it.descriptor.resourceTitle }, { it.identity.resourceId }, ranks,
        ).map {
            ComicVolume(it.identity.resourceId, it.descriptor.resourceTitle, null, false, false, it, it.descriptor.resourceIndex)
        }
}
