package com.ermao.library.shared.modules.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderJourneyTest {
    @Test fun lookupSuppressesCaptureUntilCommitOrMovementAfterReturn() {
        val journey = ReaderJourney()
        assertTrue(journey.begin(ReaderJump.Consult, "chapter-800#p"))
        assertFalse(journey.writable)
        journey.finish(true)
        journey.userMoved()
        assertTrue(journey.begin(ReaderJump.Direct, "chapter-120#q"))
        journey.finish(true)
        assertFalse(journey.writable)
        assertEquals("chapter-800#p", journey.destination(ReaderJump.Restore))
        assertFalse(journey.begin(ReaderJump.Remote, "chapter-120#q"))
        assertTrue(journey.begin(ReaderJump.Restore, "chapter-119"))
        journey.finish(true)
        assertFalse(journey.writable)
        journey.userMoved()
        assertTrue(journey.writable)
        assertNull(journey.destination(ReaderJump.Restore))
    }

    @Test fun rapidJumpsOfferOnlyTheFirstPositionWithoutBlockingProgress() {
        val journey = ReaderJourney()
        fun jump(kind: ReaderJump, from: String, accepted: Boolean = true): String? {
            assertTrue(journey.begin(kind, from))
            return journey.finish(accepted)
        }
        assertNull(jump(ReaderJump.Chapter, "start"))
        assertEquals("start", jump(ReaderJump.Chapter, "second"))
        assertEquals("start", jump(ReaderJump.Seek, "third"))
        assertFalse(journey.state.consulting)
        assertTrue(journey.writable)
        assertNull(jump(ReaderJump.Direct, "last"))
        assertNull(jump(ReaderJump.Chapter, "start"))
        journey.userMoved()
        assertNull(jump(ReaderJump.Chapter, "new page"))
        assertNull(jump(ReaderJump.Seek, "failed", false))
        journey.userMoved()
        assertEquals("current", jump(ReaderJump.Seek, "current"))
        assertTrue(journey.writable)
    }

    @Test fun chapterDistanceUsesTheActualReadingOrder() {
        val index = ReaderNavigationIndex(listOf("a", "b", "c").map { ReaderNavigationEntry(it, it, 0) })
        assertEquals(ReaderJump.Direct, index.chapterJump("a", "a"))
        assertEquals(ReaderJump.Chapter, index.chapterJump("a", "b"))
        assertEquals(ReaderJump.Seek, index.chapterJump("c", "a"))
    }

    @Test fun failedRestoreSurvivesSubsequentPageChangesAndFlush() {
        val journey = ReaderJourney()
        journey.restoreFailed("obsolete", "section title")
        journey.userMoved()
        journey.begin(ReaderJump.Direct, "start")
        journey.finish(true)
        assertFalse(journey.writable)
        assertEquals("section title", journey.state.context)
        assertTrue(journey.commit())
        assertTrue(journey.writable)
        assertFalse(journey.state.recovery)
        assertNull(journey.destination(ReaderJump.Restore))
    }
}
