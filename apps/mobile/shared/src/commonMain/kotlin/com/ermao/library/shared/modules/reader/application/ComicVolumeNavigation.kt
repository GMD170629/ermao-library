package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.downloads.CompletedDownloadArtifact
import com.ermao.library.shared.modules.downloads.DownloadNamespace
import com.ermao.library.shared.modules.downloads.DownloadReaderType
import com.ermao.library.shared.modules.reader.domain.ReaderLocalProgressIdentity
import com.ermao.library.shared.modules.reader.domain.ReaderSyncNamespace
import kotlin.math.roundToInt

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
    fun target(fromStart: Boolean): ReaderNavigationTarget? =
        if (fromStart) ReaderNavigationTarget.Comic(0, "pages/0") else null
}

/** Server order and membership are authoritative. Offline navigation only uses this account's verified copies. */
class ComicVolumeNavigation private constructor(
    private val namespace: DownloadNamespace,
    private val bookId: String,
    private val resourceId: String,
    val offline: Boolean,
    private val ordered: List<ComicVolume>,
    private val skipRead: Boolean,
    private val skipDuplicates: Boolean,
) {
    constructor(
        namespace: DownloadNamespace, bookId: String, resourceId: String,
        available: List<ReaderBootstrapResource>?, artifacts: List<CompletedDownloadArtifact>,
    ) : this(namespace, bookId, resourceId, available == null,
        orderedVolumes(namespace, bookId, available, artifacts), false, false)

    /** Keep the full authorized order so a preference change never has to reload the catalog. */
    fun filtered(skipRead: Boolean, skipDuplicates: Boolean): ComicVolumeNavigation =
        ComicVolumeNavigation(namespace, bookId, resourceId, offline, ordered, skipRead, skipDuplicates)

    private val index = ordered.indexOfFirst { it.resourceId == resourceId }
    private fun candidates(range: IntProgression): Sequence<ComicVolume> {
        if (index < 0) return emptySequence()
        val seen = mutableSetOf<Double>()
        ordered[index].number?.let(seen::add)
        return range.asSequence().map(ordered::get).filter { volume ->
            (!skipRead || !volume.completed) &&
                (!skipDuplicates || volume.number == null || seen.add(volume.number))
        }
    }

    private val earlier = candidates(index - 1 downTo 0).iterator()
    private val following = candidates(index + 1..ordered.lastIndex).toList()
    private var cursor = 0
    var previous: ComicVolume? = earlier.nextOrNull()
        private set
    var next: ComicVolume? = following.firstOrNull()
        private set
    val downloadable: List<ComicVolume>
        get() = if (offline) emptyList() else following.asSequence().drop(cursor).filterNot { it.downloaded }.toList()

    private fun Iterator<ComicVolume>.nextOrNull() = if (hasNext()) next() else null

    private var nextChecked = false
    private var previousChecked = !skipRead
    private fun pendingCheck() = when {
        next != null && !nextChecked -> next
        !previousChecked -> previous
        else -> null
    }

    fun pendingProgressIdentity(clientId: String): ReaderLocalProgressIdentity? = pendingCheck()?.let {
        ReaderLocalProgressIdentity(
            ReaderSyncNamespace(namespace.serverIdentity, namespace.userId, namespace.authorizationVersion),
            clientId, bookId, it.resourceId,
        )
    }

    /** Look up only the displayed next volume and the neighbours needed by the skip rule.
     * Opening a sync session here would change the progress we are merely previewing. */
    @Throws(Exception::class)
    suspend fun readAdjacentProgress(store: ReaderPositionSyncStateStore) {
        val volume = pendingCheck() ?: return
        val position = if (offline) {
            store.loadPosition(volume.resourceId)?.takeIf { it.resourceId == volume.resourceId }?.position
        } else {
            store.loadPositionSyncState().pending?.takeIf { it.resourceId == volume.resourceId }?.position
        }
        val percent = position?.presentation?.displayPercent
        val updated = if (percent == null) volume else volume.copy(
            percent = percent.roundToInt(), completed = percent >= 100.0, hasProgress = true,
        )
        if (volume === next) {
            nextChecked = !skipRead || !updated.completed
            next = if (nextChecked) updated else following.getOrNull(++cursor)
        } else {
            previousChecked = !updated.completed
            previous = if (previousChecked) updated else earlier.nextOrNull()
        }
    }
}

private fun orderedVolumes(
    namespace: DownloadNamespace, bookId: String, available: List<ReaderBootstrapResource>?,
    artifacts: List<CompletedDownloadArtifact>,
): List<ComicVolume> {
    val local = artifacts.asSequence()
        .filter { it.identity.namespace == namespace && it.identity.bookId == bookId &&
            it.descriptor.readerType == DownloadReaderType.Comic }
        .sortedByDescending { it.completedAtEpochMillis }
        .distinctBy { it.identity.resourceId }
        .associateBy { it.identity.resourceId }
    return available?.asSequence()
        ?.filter { it.bookId == bookId && it.sourceFormat.isComic }
        ?.sortedWith(compareBy({ it.sortOrder }, { it.resourceId }))
        ?.map {
            ComicVolume(
                it.resourceId, it.displayTitle, it.progress.roundToInt(), it.resourceCompleted,
                it.resourceCompleted || it.progress > 0 || it.lastReadAt != null, local[it.resourceId], it.resourceIndex,
            )
        }?.toList() ?: local.values.sortedWith(compareBy(
            { it.descriptor.resourceSortOrder ?: Int.MAX_VALUE },
            { it.descriptor.resourceIndex }, { it.identity.resourceId },
        )).map {
            ComicVolume(it.identity.resourceId, it.descriptor.resourceTitle, null, false, false, it, it.descriptor.resourceIndex)
        }
}
