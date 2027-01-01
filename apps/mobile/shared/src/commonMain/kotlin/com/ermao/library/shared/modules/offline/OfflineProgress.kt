package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import com.ermao.library.shared.core.network.ApiClientFactory
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.reader.domain.ReaderPositionPresentationSnapshot
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.reader.application.POSITION_CHANGED
import com.ermao.library.shared.modules.reader.application.ReaderPendingAccess
import com.ermao.library.shared.modules.reader.application.ReaderPositionChoice
import com.ermao.library.shared.modules.reader.application.ReaderPositionPresentationQuery
import com.ermao.library.shared.modules.reader.application.ReaderPositionQueryResult
import com.ermao.library.shared.modules.reader.application.ReaderPositionSyncCoordinator
import com.ermao.library.shared.modules.reader.domain.ReaderLocalProgressIdentity
import com.ermao.library.shared.modules.reader.domain.ReaderPositionPresentation
import com.ermao.library.shared.modules.reader.domain.ReaderProgressSnapshotV5
import com.ermao.library.shared.modules.reader.domain.ReaderProgressSyncTarget
import com.ermao.library.shared.modules.reader.domain.ReaderSourceFormat
import com.ermao.library.shared.modules.reader.domain.ReaderSyncNamespace
import com.ermao.library.shared.modules.reader.infrastructure.KtorReaderPositionSyncPort
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only the two presentation summaries are exported. The opaque locator stays in the reader. */
class OfflinePositionConflict internal constructor(
    val title: String,
    val local: String,
    val other: String?,
    internal val identity: ReaderLocalProgressIdentity,
    internal val mutationId: String,
    internal val snapshot: ReaderProgressSnapshotV5?,
)

private fun ReaderPositionPresentation.label(): String {
    val elapsed = playback?.positionMillis?.div(1000L)?.let {
        (it / 60L).toString() + ":" + (it % 60L).toString().padStart(2, '0')
    }
    val pageLabel = page?.let { listOfNotNull(it.number, it.total).joinToString(" / ") }
    return listOfNotNull(
        chapter?.title?.takeIf { it.isNotBlank() }, elapsed ?: pageLabel, displayPercent.toInt().toString() + "%",
    ).joinToString(" · ")
}

internal data class ProgressDelivery(
    val advanced: Boolean,
    val conflict: OfflinePositionConflict?,
    val failed: Boolean,
)

internal data class LocalPositionBaseline(val book: String, val revision: Long?) {
    fun accepts(saved: ReaderPositionPresentationSnapshot): Boolean =
        saved.bookId == book && (revision == null || (saved.confirmedRevision ?: 0L) > revision)
}

// A freshly received remote value (including a reset) must be reconciled before local receipts
// can supersede it. Only synthetic pre-upgrade rows have no server baseline at all.
internal fun SQLiteConnection.localPositionBaselines(owner: String): Map<String, LocalPositionBaseline> = rows(
    """SELECT a.resource,a.book,CASE WHEN r.recordKey IS NOT NULL THEN p.revision END
       FROM available a JOIN resource r ON a.owner=r.owner AND a.resource=r.id AND a.book=r.book
       LEFT JOIN reading p ON p.owner=a.owner AND p.resource=a.resource
       WHERE a.owner=? AND (r.recordKey IS NULL OR p.prepared=1)""", owner,
) { getText(0) to LocalPositionBaseline(getText(1), longOrNull(2)) }.toMap()

internal suspend fun CatalogStore.localDownloadPositions(
    namespace: PrivateDataNamespace, reader: ReaderSyncNamespace, clientId: String, positions: ReaderPendingAccess,
): List<ReaderPositionPresentationSnapshot> {
    val baselines = database.read { localPositionBaselines(namespace.owner) }
    if (baselines.isEmpty()) return emptyList()
    val books = baselines.values.mapTo(mutableSetOf()) { it.book }
    return positions.loadLocal(reader, clientId, books).filter { baselines[it.resourceId]?.accepts(it) == true }
}

/** Foreground catch-up reuses the same durable slot, serializer and delivery lock as an open reader. */
internal suspend fun CatalogStore.deliverProgress(
    context: ContentRequestContext,
    clients: ApiClientFactory,
    positions: ReaderPositionPresentationQuery?,
    clientId: String?,
    previous: OfflinePositionConflict?,
): ProgressDelivery {
    if (positions !is ReaderPendingAccess || clientId == null) return ProgressDelivery(false, null, false)
    val ns = context.namespace
    val reader = ReaderSyncNamespace(ns.serverIdentity, ns.userId, ns.authorizationVersion)
    val server = KtorReaderPositionSyncPort(clients, context.profile)
    var advanced = false
    var failed = false
    var conflict: OfflinePositionConflict? = null
    for (entry in positions.load(reader, clientId)) {
        currentCoroutineContext().ensureActive()
        val volume = database.read { findResource(ns.owner, entry.resourceId) } ?: continue
        if (volume.bookId != entry.bookId) continue
        val format = ReaderSourceFormat.fromWireValue(volume.format)?.readerFormat ?: continue
        val target = ReaderProgressSyncTarget(reader, entry.bookId, entry.resourceId, format)
        val identity = ReaderLocalProgressIdentity(reader, clientId, entry.bookId, entry.resourceId)
        val slot = positions.openIdentity(identity)
        if (slot == null) {
            failed = true
            continue
        }
        coroutineScope {
            val coordinator = ReaderPositionSyncCoordinator(slot, server, this)
            coordinator.retryPending(target)
            coordinator.awaitIdle()
        }
        val state = slot.loadPositionSyncState()
        val pending = state.pending
        if (pending == null) {
            advanced = true
        } else if (state.terminalFailureCode == POSITION_CHANGED) {
            if (conflict != null) continue
            val stamp = database.read {
                rows("SELECT revision,mutation FROM reading WHERE owner=? AND resource=?", ns.owner, volume.id) {
                    getLong(0) to textOrNull(1)
                }.firstOrNull()
            }
            if (previous != null && previous.identity == identity && previous.mutationId == pending.mutationId &&
                (previous.snapshot?.revision ?: 0L) == stamp?.first && previous.snapshot?.mutationId == stamp.second
            ) {
                conflict = previous
                continue
            }
            val latest = server.load(target, null)
            if (latest is ReaderPositionQueryResult.Current) {
                conflict = OfflinePositionConflict(
                    volume.title, pending.position.presentation.label(), latest.snapshot?.position?.presentation?.label(),
                    identity, pending.mutationId, latest.snapshot,
                )
            } else failed = true
        } else {
            failed = true
        }
    }
    return ProgressDelivery(advanced, conflict, failed)
}

internal suspend fun ReaderPendingAccess.resolve(conflict: OfflinePositionConflict, keepLocal: Boolean) {
    val slot = openIdentity(conflict.identity) ?: return
    slot.resolvePending(ReaderPositionChoice(conflict.mutationId, conflict.snapshot, keepLocal))
}

private data class DownloadedPosition(
    val book: String, val id: String, val format: String, val revision: Long, val mutation: String?,
)

/** The catalog holds only the change stamp. The exact locator stays in the existing native Reader slot. */
internal suspend fun CatalogStore.preparePositions(
    context: ContentRequestContext,
    clients: ApiClientFactory,
    positions: ReaderPendingAccess,
    clientId: String,
) {
    val ns = context.namespace
    val reader = ReaderSyncNamespace(ns.serverIdentity, ns.userId, ns.authorizationVersion)
    val server = KtorReaderPositionSyncPort(clients, context.profile)
    val rows = database.read {
        rows(
            """SELECT a.book,a.resource,json_extract(r.payload,'$.format'),p.revision,p.mutation
               FROM available a JOIN reading p ON p.owner=a.owner AND p.resource=a.resource
               JOIN resource r ON r.owner=a.owner AND r.id=a.resource AND r.book=a.book
               WHERE a.owner=? AND p.prepared=0 ORDER BY p.lastRead DESC""", ns.owner,
        ) { DownloadedPosition(getText(0), getText(1), getText(2), getLong(3), textOrNull(4)) }
    }
    for (entry in rows) {
        currentCoroutineContext().ensureActive()
        val format = ReaderSourceFormat.fromWireValue(entry.format)?.readerFormat ?: continue
        val slot = positions.openIdentity(ReaderLocalProgressIdentity(reader, clientId, entry.book, entry.id)) ?: continue
        val observed = slot.loadPositionSyncState()
        if (observed.pending != null) continue
        val matches = observed.confirmedRevision == entry.revision && observed.confirmedMutationId == entry.mutation
        if (!matches || entry.revision > 0 && slot.loadPosition(entry.id) == null) {
            val target = ReaderProgressSyncTarget(reader, entry.book, entry.id, format)
            val result = server.load(target, null)
            currentCoroutineContext().ensureActive()
            if (result !is ReaderPositionQueryResult.Current) continue
            val remote = result.snapshot
            if ((remote?.revision ?: 0L) != entry.revision ||
                (entry.mutation != null && remote?.mutationId != entry.mutation)
            ) continue // The server moved on while this page was being applied. Wait for the next delta.
            slot.resolvePending(ReaderPositionChoice(observed, remote))
            val latest = slot.loadPositionSyncState()
            if (latest.pending != null || latest.confirmedRevision != entry.revision ||
                latest.confirmedMutationId != remote?.mutationId
            ) continue
        }
        database.write {
            runSql(
                "UPDATE reading SET prepared=1 WHERE owner=? AND resource=? AND revision=? AND mutation IS ?",
                ns.owner, entry.id, entry.revision, entry.mutation,
            )
        }
    }
}
