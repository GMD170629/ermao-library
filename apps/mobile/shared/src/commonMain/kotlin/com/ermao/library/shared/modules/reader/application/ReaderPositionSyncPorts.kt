package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.reader.domain.ReaderLocalProgressIdentity
import com.ermao.library.shared.modules.reader.domain.ReaderPositionLocalState
import com.ermao.library.shared.modules.reader.domain.ReaderPositionPresentationSnapshot
import com.ermao.library.shared.modules.reader.domain.ReaderSyncNamespace
import com.ermao.library.shared.modules.reader.domain.ReaderProgressMutationV5
import com.ermao.library.shared.modules.reader.domain.ReaderProgressSnapshotV5
import com.ermao.library.shared.modules.reader.domain.ReaderProgressSyncTarget
import com.ermao.library.shared.modules.reader.domain.requireReaderMutationId
import kotlinx.coroutines.flow.StateFlow

data class ReaderPositionUpload(
    val target: ReaderProgressSyncTarget,
    val mutation: ReaderProgressMutationV5,
    val expectedRevision: Long? = null,
    val expectedMutationId: String? = null,
) {
    init {
        require(expectedRevision == null || expectedRevision >= 0L)
        if (expectedMutationId != null) {
            require((expectedRevision ?: 0L) > 0L)
            requireReaderMutationId(expectedMutationId)
        }
        require(mutation.resourceId == target.resourceId) {
            "Reader mutation resource does not match its target"
        }
    }
}

data class ReaderPositionWriteResponse(
    val acceptedMutationId: String,
    val acceptedRevision: Long,
    val currentSnapshot: ReaderProgressSnapshotV5,
) {
    init {
        requireReaderMutationId(acceptedMutationId)
        require(acceptedRevision > 0)
    }
}

sealed interface ReaderPositionPushResult {
    data class Accepted(val response: ReaderPositionWriteResponse) : ReaderPositionPushResult

    /** The exact mutation remains durable and is retried after connectivity recovers. */
    data class RetryableFailure(val failureCode: String) : ReaderPositionPushResult {
        init { require(failureCode.isNotBlank()) }
    }

    /** The exact mutation remains visible but is not retried automatically. */
    data class Rejected(val failureCode: String) : ReaderPositionPushResult {
        init { require(failureCode.isNotBlank()) }
    }
}

fun interface ReaderPositionSyncPort {
    suspend fun push(upload: ReaderPositionUpload): ReaderPositionPushResult
}

sealed interface ReaderPositionQueryResult {
    data class Current(val snapshot: ReaderProgressSnapshotV5?, val etag: String?) : ReaderPositionQueryResult
    data class Unchanged(val etag: String?) : ReaderPositionQueryResult
    data class Failure(val failureCode: String, val recoverable: Boolean) : ReaderPositionQueryResult
}

fun interface ReaderPositionQueryPort {
    suspend fun load(target: ReaderProgressSyncTarget, etag: String?): ReaderPositionQueryResult
}

interface ReaderPositionServerPort : ReaderPositionSyncPort, ReaderPositionQueryPort

/** Reads durable pending presentation projections for the requested account and books. */
interface ReaderPositionPresentationQuery {
    suspend fun load(
        namespace: ReaderSyncNamespace,
        clientId: String,
        bookIds: Set<String> = emptySet(),
    ): List<ReaderPositionPresentationSnapshot>
}

const val POSITION_CHANGED = "READER_PROGRESS_CHANGED"

/** Lets the mobile catalog reopen the existing native position slot, without copying the locator. */
interface ReaderPendingAccess : ReaderPositionPresentationQuery {
    /** Display only, for downloaded files whose catalog projection may lag behind the local position. */
    suspend fun loadLocal(
        namespace: ReaderSyncNamespace,
        clientId: String,
        bookIds: Set<String>,
    ): List<ReaderPositionPresentationSnapshot>

    fun openIdentity(identity: ReaderLocalProgressIdentity): ReaderPendingSlot?
}

interface ReaderPendingSlot : ReaderPositionSyncStateStore {
    /** Check mutation identity and commit both the locator and sync state in one native transaction. */
    suspend fun resolvePending(choice: ReaderPositionChoice)
}

class ReaderPositionChoice private constructor(
    private val mutationId: String?,
    val remote: ReaderProgressSnapshotV5?,
    val keepLocal: Boolean,
    private val expected: ReaderPositionDurableState?,
) {
    constructor(mutationId: String, remote: ReaderProgressSnapshotV5?, keepLocal: Boolean) :
        this(mutationId, remote, keepLocal, null)

    /** The native store checks this precondition inside the same transaction as the locator write. */
    internal constructor(observed: ReaderPositionDurableState, remote: ReaderProgressSnapshotV5?) :
        this(null, remote, false, observed)

    fun replacement(previous: ReaderPositionDurableState): ReaderPositionDurableState? {
        if (previous.pending?.mutationId != mutationId || expected != null && previous != expected) return null
        return ReaderPositionDurableState(
            confirmedRevision = remote?.revision ?: 0L,
            confirmedMutationId = remote?.mutationId,
            pending = previous.pending.takeIf { keepLocal },
        )
    }

    fun position(clientId: String): ReaderPositionLocalState? = remote?.let {
        ReaderPositionLocalState(it.resourceId, clientId, it.capturedAtEpochMillis, it.position)
    }
}

data class ReaderPositionDurableState(
    val confirmedRevision: Long = 0,
    val pending: ReaderProgressMutationV5? = null,
    val terminalFailureCode: String? = null,
    val confirmedMutationId: String? = null,
) {
    init {
        require(confirmedRevision >= 0)
        if (confirmedMutationId != null) {
            require(confirmedRevision > 0L)
            requireReaderMutationId(confirmedMutationId)
        }
        require(terminalFailureCode == null || terminalFailureCode.isNotBlank())
    }

    fun replacing(next: ReaderProgressMutationV5): ReaderPositionDurableState =
        copy(pending = next, terminalFailureCode = terminalFailureCode?.takeIf { it == POSITION_CHANGED })

    fun acknowledged(id: String, response: ReaderPositionWriteResponse): ReaderPositionDurableState {
        if (pending?.mutationId != id || response.acceptedMutationId != id) return this
        // A replay may return another client's newer snapshot. It has not been restored on this phone.
        return ReaderPositionDurableState(
            confirmedRevision = maxOf(confirmedRevision, response.acceptedRevision),
            confirmedMutationId = if (response.acceptedRevision >= confirmedRevision) id else confirmedMutationId,
        )
    }

}

/** Durable storage for one v5 resource slot and its latest-only outbox. */
interface ReaderPositionSyncStateStore {
    suspend fun loadPosition(resourceId: String): ReaderPositionLocalState?

    suspend fun savePosition(position: ReaderPositionLocalState)

    suspend fun deletePosition(resourceId: String)

    suspend fun loadPositionSyncState(): ReaderPositionDurableState

    /** Stores the report and replaces the pending mutation in one local transaction. */
    suspend fun commitPositionAndPending(
        position: ReaderPositionLocalState,
        pending: ReaderProgressMutationV5,
    )

    /** Clears only [mutationId]; a newer pending mutation must remain durable. */
    suspend fun acknowledgePosition(
        mutationId: String,
        response: ReaderPositionWriteResponse,
    )

    suspend fun acceptRemotePosition(
        position: ReaderPositionLocalState,
        snapshot: ReaderProgressSnapshotV5,
    )

    suspend fun recordPositionTerminalFailure(mutationId: String, failureCode: String)
}

interface ReaderPositionSyncingStore {
    suspend fun load(resourceId: String): ReaderPositionLocalState?

    suspend fun save(position: ReaderPositionLocalState)

    suspend fun delete(resourceId: String)

    suspend fun awaitPendingUpload()

    suspend fun retryPendingUpload()

    suspend fun syncState(): ReaderPositionDurableState
}

/** Session-only notice. It never navigates the active Reader by itself. */
data class ReaderRemotePositionNoticeV5(val snapshot: ReaderProgressSnapshotV5) {
    val revision: Long get() = snapshot.revision
    val sourceClientId: String get() = snapshot.clientId
    val presentation: com.ermao.library.shared.modules.reader.domain.ReaderPositionPresentation
        get() = snapshot.position.presentation
}
