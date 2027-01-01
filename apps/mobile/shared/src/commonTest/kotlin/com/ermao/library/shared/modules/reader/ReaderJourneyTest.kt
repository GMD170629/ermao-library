package com.ermao.library.shared.modules.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderJourneyTest {
    private val page = ReflowReaderLocation("chapter1.xhtml", progression = 0.25, position = 12)

    private fun ReaderJourney.turnPage() {
        trackMovement(page)
        assertTrue(movedTo(page.copy(progression = 0.26)))
    }

    @Test fun restorationReflowAndUnchangedGesturesDoNotProduceProgress() {
        val journey = ReaderJourney()
        assertFalse(journey.movedTo(page))
        assertFalse(journey.movedTo(page.copy(progression = 0.24, position = 11)))
        journey.trackMovement(page)
        assertFalse(journey.movedTo(page.copy(totalProgression = 0.005952)))
        assertFalse(journey.movedTo(page.copy(position = 13)))
        assertFalse(journey.movedTo(page.copy(position = null)))
        assertFalse(journey.movedTo(page))
        journey.stopTrackingMovement()
        assertFalse(journey.movedTo(page.copy(progression = 0.28)))
    }

    @Test fun actualMovementIncludesBackwardTurnsAndContinuousScrolling() {
        val journey = ReaderJourney()
        journey.trackMovement(page)
        val next = page.copy(progression = 0.26)
        assertTrue(journey.movedTo(next))
        assertFalse(journey.movedTo(next))
        assertTrue(journey.movedTo(next.copy(progression = 0.27)))
        journey.trackMovement(next.copy(progression = 0.27))
        assertTrue(journey.movedTo(page))
        assertTrue(journey.movedTo(page.copy(resourceKey = "chapter2.xhtml")))
        journey.trackMovement(page.copy(progression = null))
        assertTrue(journey.movedTo(page.copy(progression = null, position = 13)))
    }

    @Test fun onlyAnAcceptedJumpCanCaptureThePositionReportedWhilePending() {
        val journey = ReaderJourney()
        val target = page.copy(resourceKey = "chapter2.xhtml")
        assertTrue(journey.begin(ReaderJump.Chapter, "from"))
        journey.trackMovement(page)
        assertFalse(journey.movedTo(target))
        journey.finish(true)
        assertTrue(journey.movedTo(target))
        assertFalse(journey.movedTo(target))

        assertTrue(journey.begin(ReaderJump.Seek, "second"))
        journey.trackMovement(target)
        journey.finish(false)
        assertFalse(journey.movedTo(page))
        assertTrue(journey.begin(ReaderJump.Remote, "second"))
        journey.trackMovement(target)
        journey.finish(true)
        assertFalse(journey.movedTo(page))
    }

    @Test fun explicitLaunchTargetCanBeRecordedWithoutAPreviousViewport() {
        val journey = ReaderJourney()
        journey.trackMovement(from = null)
        assertTrue(journey.movedTo(page))
        assertFalse(journey.movedTo(page))
    }

    @Test fun lookupSuppressesCaptureUntilCommitOrMovementAfterReturn() {
        val journey = ReaderJourney()
        assertTrue(journey.begin(ReaderJump.Consult, "chapter-800#p"))
        assertFalse(journey.writable)
        journey.finish(true)
        journey.turnPage()
        assertTrue(journey.begin(ReaderJump.Direct, "chapter-120#q"))
        journey.finish(true)
        assertFalse(journey.writable)
        assertEquals("chapter-800#p", journey.destination(ReaderJump.Restore))
        assertFalse(journey.begin(ReaderJump.Remote, "chapter-120#q"))
        assertTrue(journey.begin(ReaderJump.Restore, "chapter-119"))
        journey.finish(true)
        assertFalse(journey.writable)
        journey.trackMovement(page)
        assertFalse(journey.movedTo(page))
        assertFalse(journey.writable)
        assertTrue(journey.movedTo(page.copy(progression = 0.26)))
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
        journey.turnPage()
        assertNull(jump(ReaderJump.Chapter, "new page"))
        assertNull(jump(ReaderJump.Seek, "failed", false))
        journey.turnPage()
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
        journey.turnPage()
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
