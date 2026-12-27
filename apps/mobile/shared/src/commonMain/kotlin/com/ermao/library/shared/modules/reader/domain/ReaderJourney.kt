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

    private data class Move(val kind: ReaderJump, val from: String, val prior: String?)

    val writable: Boolean get() = origin == null && pending == null && !holding
    val state: ReaderVisitState get() = ReaderVisitState(
        consulting = origin != null, recovery = recovery, context = context, pending = pending != null,
    )

    private fun endSequence() {
        lastJump = null
        firstPosition = null
    }

    fun userMoved() {
        if (pending == null) {
            holding = false
            endSequence()
        }
    }

    fun restoreFailed(locator: String, label: String?) {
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
        pending = Move(kind, from, origin)
        if (kind == ReaderJump.Consult && origin == null) origin = from
        return true
    }

    /** Only the short-lived action receives the locator from before the first jump. */
    fun finish(accepted: Boolean): String? {
        val move = pending ?: return null
        pending = null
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
