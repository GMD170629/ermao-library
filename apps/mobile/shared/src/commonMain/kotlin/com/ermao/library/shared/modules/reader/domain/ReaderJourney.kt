package com.ermao.library.shared.modules.reader.domain

import kotlin.time.TimeMark
import kotlin.time.TimeSource

enum class ReaderJump { Direct, Chapter, Seek, Consult, Restore, Remote }

data class ReaderVisitState(
    val consulting: Boolean = false,
    val recovery: Boolean = false,
    val context: String? = null,
    val pending: Boolean = false,
)

/** A temporary lookup protects progress. A quick return never blocks saving a new position. */
class ReaderJourney {
    private var origin: String? = null
    private var recovery = false
    private var context: String? = null
    private var lastJump: TimeMark? = null
    private var firstPosition: String? = null
    private var holding = false
    private var pending: Move? = null
    private var movementOrigin: ReflowReaderLocation? = null
    var trackingMovement = false
        private set

    private data class Move(val kind: ReaderJump, val from: String, val prior: String?)

    val writable: Boolean get() = origin == null && pending == null && !holding
    val state: ReaderVisitState get() = ReaderVisitState(
        consulting = origin != null, recovery = recovery, context = context, pending = pending != null,
    )

    private fun endSequence() {
        lastJump = null
        firstPosition = null
    }

    // Compare positions from the same live viewport. A restored locator can be
    // from another engine and may differ even before the reader moves.
    fun trackMovement(from: ReflowReaderLocation?) {
        if (pending == null) endSequence()
        movementOrigin = from
        trackingMovement = true
    }

    fun stopTrackingMovement() {
        movementOrigin = null
        trackingMovement = false
    }

    fun movedTo(location: ReflowReaderLocation): Boolean {
        if (!trackingMovement || pending != null) return false
        val previous = movementOrigin
        movementOrigin = location
        // Only an explicit launch target starts without a previous viewport.
        val moved = when {
            previous == null || previous.resourceKey != location.resourceKey -> true
            previous.progression != null && location.progression != null -> previous.progression != location.progression
            previous.position != null && location.position != null -> previous.position != location.position
            else -> false
        }
        if (moved) holding = false
        return moved
    }

    fun restoreFailed(locator: String, label: String?) {
        stopTrackingMovement()
        endSequence()
        origin = locator
        context = label
        recovery = true
    }

    fun destination(kind: ReaderJump): String? = if (kind == ReaderJump.Restore) origin else null

    fun begin(kind: ReaderJump, from: String): Boolean {
        if (pending != null || from.isBlank()) return false
        if (origin != null && kind == ReaderJump.Remote) return false
        if (kind == ReaderJump.Restore && origin == null) return false
        stopTrackingMovement()
        pending = Move(kind, from, origin)
        if (kind == ReaderJump.Consult && origin == null) origin = from
        return true
    }

    /** Only the short-lived action receives the locator from before the first jump. */
    fun finish(accepted: Boolean): String? {
        val move = pending ?: return null
        pending = null
        if (!accepted || move.kind == ReaderJump.Restore || move.kind == ReaderJump.Remote) stopTrackingMovement()
        if (!accepted) {
            origin = move.prior
            holding = true
            if (move.kind == ReaderJump.Restore) recovery = true
            return null
        }
        holding = move.kind == ReaderJump.Restore || move.kind == ReaderJump.Remote
        if (move.kind == ReaderJump.Restore) {
            origin = null
            recovery = false
            context = null
        }
        if (origin == null && (move.kind == ReaderJump.Chapter || move.kind == ReaderJump.Seek)) {
            val consecutive = lastJump?.elapsedNow()?.inWholeMilliseconds?.let { it < 4_000 } == true
            if (!consecutive) firstPosition = move.from
            lastJump = TimeSource.Monotonic.markNow()
            return firstPosition.takeIf { consecutive || move.kind == ReaderJump.Seek }
        }
        endSequence()
        return null
    }

    fun commit(): Boolean {
        if (pending != null || origin == null) return false
        origin = null
        recovery = false
        context = null
        holding = false
        return true
    }
}
