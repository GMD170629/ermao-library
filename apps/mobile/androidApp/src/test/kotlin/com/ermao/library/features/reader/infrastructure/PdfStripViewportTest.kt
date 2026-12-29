package com.ermao.library.features.reader.infrastructure

import com.ermao.library.shared.modules.reader.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.ReaderPdfCropMargins
import com.ermao.library.shared.modules.reader.ReaderPdfFit
import com.ermao.library.shared.modules.reader.ReaderPdfFlow
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PdfStripViewportTest {
    private val preferences = ReaderPdfPreferences(flow = ReaderPdfFlow.Continuous, fit = ReaderPdfFit.Width, zoom = 2.0)
    private val page = PdfPageGeometry(400.0, 900.0, null)
    private val point = ReaderPdfPoint(.596, .565)

    @Test
    fun lateOpenAndNeighborMeasurementKeepTheSameLineEvenWhenAQueuedPageIsEvicted() {
        val view = PdfStripViewport(20_000, 400, 600, 8.0, preferences, 16_900, point)
        assertEquals(16_900, view.window().first())
        assertTrue(view.window().size <= ReaderNavigationPolicy.PDF_WINDOW_MAX_PAGES)
        view.measure(16_900, page)
        assertTrue(view.pan(0.0, 28.0))
        val line = checkNotNull(view.layout(16_900)).sourceAt(202.0, 344.0)
        view.measure(16_899, PdfPageGeometry(900.0, 125.0, null))
        view.measure(16_901, PdfPageGeometry(300.0, 1800.0, null))
        val restored = checkNotNull(view.layout(16_900)).screenAt(line)
        assertEquals(202.0, restored.x, .001)
        assertEquals(344.0, restored.y, .001)
        val height = view.pageHeight(16_899)
        view.forget(16_899)
        assertEquals(height, view.pageHeight(16_899))
        assertTrue(view.pan(0.0, 500_000.0))
        assertTrue(view.currentPage > 17_000)
        assertTrue(16_900 !in view.window())
        assertTrue(view.window().size <= ReaderNavigationPolicy.PDF_WINDOW_MAX_PAGES)
    }

    @Test
    fun naturalScrollAndViewportTurnsCanReachBothShortEdgesAndReturnToTheSameLine() {
        val settings = preferences.copy(zoom = 1.0)
        fun opened(index: Int, focus: ReaderPdfPoint? = null) =
            PdfStripViewport(3, 400, 600, 8.0, settings, index, focus).apply {
                measure(1, page)
                measure(0, PdfPageGeometry(400.0, 100.0, null))
                measure(2, PdfPageGeometry(400.0, 120.0, null))
            }
        val view = opened(0)
        assertEquals(250.0, view.top(0), .001)
        assertFalse(view.turn(false))
        assertTrue(view.turn(true))
        assertEquals(1, view.currentPage)
        val line = checkNotNull(view.anchor())
        val topBefore = view.top(1)
        assertTrue(view.turn(true))
        assertEquals(2, view.currentPage)
        assertEquals(240.0, view.top(2), .001)
        assertFalse(view.turn(true))
        val returned = opened(1, line)
        assertEquals(topBefore, returned.top(1), .001)
        assertTrue(view.turn(false))
        assertEquals(1, view.currentPage)
        assertTrue(view.turn(false))
        assertEquals(0, view.currentPage)
        assertTrue(view.pan(0.0, 10_000.0))
        assertEquals(2, view.currentPage)
        assertTrue(view.pan(0.0, -10_000.0))
        assertEquals(0, view.currentPage)
    }

    @Test
    fun turnsUseViewportOverlapAndStopAtDocumentEdges() {
        val view = PdfStripViewport(2, 400, 600, 8.0, preferences, 0, null)
        view.measure(0, page)
        view.measure(1, PdfPageGeometry(900.0, 400.0, null))
        assertFalse(view.turn(false))
        assertTrue(view.turn(true))
        assertEquals(528.0, view.scrollTop, .001)
        assertEquals(0, view.currentPage)
        assertTrue(view.turn(false))
        assertEquals(0.0, view.scrollTop, .001)
        assertTrue(view.pan(0.0, 100_000.0))
        assertEquals(1, view.currentPage)
        assertFalse(view.turn(true))
    }

    @Test
    fun lockedOneFingerDragKeepsTheColumnAndPinchCanMoveIt() {
        val settings = preferences.copy(lockHorizontal = true)
        val view = PdfStripViewport(5, 400, 600, 8.0, settings, 2, point)
        view.measure(2, page)
        assertFalse(view.pan(200.0, 0.0))
        assertTrue(view.pan(110.0, 70.0))
        val panned = checkNotNull(view.anchor())
        assertEquals(point.x, panned.x, .001)
        assertTrue(panned.y > point.y)
        val before = checkNotNull(view.layout(2)).sourceAt(145.0, 250.0)
        assertTrue(view.transform(145.0, 250.0, 184.0, 287.0, settings.copy(zoom = 3.0)))
        val after = checkNotNull(view.layout(2)).screenAt(before)
        assertEquals(184.0, after.x, .001)
        assertEquals(287.0, after.y, .001)
        assertNotEquals(point.x, checkNotNull(view.anchor()).x)
    }

    @Test
    fun rotatedCroppedPageRestoresTheOriginalSourcePointWhenTheViewportChanges() {
        val settings = preferences.copy(zoom = 3.5, rotation = 90, cropMargins = ReaderPdfCropMargins.Manual,
            cropLeft = 13, cropBottom = 8)
        val view = PdfStripViewport(10, 400, 600, 8.0, settings, 3, point)
        view.measure(3, page)
        assertTrue(view.pan(17.0, 84.0))
        val anchor = checkNotNull(view.anchor())
        val reopened = PdfStripViewport(10, 844, 390, 8.0, settings, 3, anchor)
        reopened.measure(3, page)
        reopened.measure(2, PdfPageGeometry(870.0, 200.0, null))
        val position = checkNotNull(reopened.layout(3)).screenAt(anchor)
        assertEquals(422.0, position.x, .001)
        assertEquals(195.0, position.y, .001)
    }

    @Test
    fun doubleTapWidthAndReturnKeepTheTappedLineStableAndSingleShortPagesAreCentered() {
        val settings = preferences.copy(fit = ReaderPdfFit.Page, zoom = 1.0)
        val view = PdfStripViewport(5, 844, 390, 8.0, settings, 2, null)
        view.measure(2, PdfPageGeometry(600.0, 800.0, null))
        val before = checkNotNull(view.layout(2)).sourceAt(422.0, 140.0)
        assertTrue(view.doubleTap(422.0, 140.0, null))
        assertEquals(ReaderPdfFit.Width, view.settings.fit)
        assertEquals(140.0, checkNotNull(view.layout(2)).screenAt(before).y, .001)
        assertTrue(view.doubleTap(422.0, 140.0, settings))
        assertEquals(settings, view.settings)
        val short = PdfStripViewport(1, 400, 600, 8.0, settings, 0, null)
        short.measure(0, PdfPageGeometry(800.0, 200.0, null))
        assertEquals(250.0, short.top(0), .001)
        assertFalse(short.turn(true))
    }
}
