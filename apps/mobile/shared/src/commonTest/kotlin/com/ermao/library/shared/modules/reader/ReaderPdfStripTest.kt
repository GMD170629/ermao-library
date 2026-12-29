package com.ermao.library.shared.modules.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderPdfStripTest {
    @Test
    fun pageStartingAtTheBottomEdgeIsAlreadyTheNextNeighbor() {
        val strip = ReaderPdfStrip(20, 600.0, ReaderNavigationPolicy.PDF_PAGE_GAP.toDouble(), 600.0)
        assertEquals(listOf(0, 1), strip.window(0.0, 600.0))
        assertEquals(listOf(4, 3, 5), strip.window(strip.top(4), 600.0))
        assertEquals(listOf(4, 5, 3, 6), strip.window(strip.top(4) + 1.0, 600.0))
    }

    @Test
    fun lateMeasurementsKeepTheSameLineOnADeepPageAndTheViewportStepDoesNotWrap() {
        val strip = ReaderPdfStrip(20_000, 850.0, 8.0, 700.0)
        val target = 17_524
        val top = strip.scrollTop(target, .615, 700.0)
        val line = strip.anchor(top, 700.0)
        assertEquals(target, line.pageIndex)
        strip.setHeight(0, 110.0)
        strip.setHeight(target - 1, 2160.0)
        strip.setHeight(target, 435.0)
        strip.setHeight(target + 1, 200.0)
        val shifted = strip.scrollTop(line.pageIndex, line.fraction, 700.0)
        val visible = strip.anchor(shifted, 700.0)
        assertEquals(target, visible.pageIndex)
        assertEquals(.615, visible.fraction, 1e-8)
        assertEquals(target, strip.window(shifted, 700.0).first())
        assertEquals(shifted + 616.0, strip.turn(shifted, 700.0, true), 1e-8)
        assertEquals(0.0, strip.turn(0.0, 700.0, false))
        assertEquals(strip.totalHeight - 700, strip.turn(strip.totalHeight, 700.0, true))
        strip.resizeViewport(280.0)
        val smaller = strip.scrollTop(target, visible.fraction, 280.0)
        assertEquals(visible.fraction, strip.anchor(smaller, 280.0).fraction, 1e-8)
    }

    @Test
    fun centerPriorityBoundsTheWindowAndItsCombinedRasters() {
        val strip = ReaderPdfStrip(1000, 18.0, 8.0, 844.0)
        val window = strip.window(strip.scrollTop(438, 0.5, 844.0), 844.0)
        assertEquals(438, window.first())
        assertEquals(ReaderNavigationPolicy.PDF_WINDOW_MAX_PAGES, window.toSet().size)
        var pixels = 0L
        for (index in window) {
            val raster = checkNotNull(pdfStripRasterSize(3200.0, 3300.0, 5.0, index == 438))
            pixels += raster.width.toLong() * raster.height
            assertTrue(maxOf(raster.width, raster.height) <= readerSafetyPdfCanvasMaxDimension())
        }
        assertTrue(pixels <= readerSafetyPdfRenderMaxPixels())
        assertNull(pdfStripRasterSize(Double.NaN, 3300.0, 5.0, false))
    }

    @Test
    fun onePageCentersWithoutAnExtraGapAndRejectsInvalidMeasurements() {
        val strip = ReaderPdfStrip(1, 100.0, 8.0, 600.0)
        assertEquals(600.0, strip.totalHeight)
        assertEquals(250.0, strip.top(0))
        assertEquals(listOf(0), strip.window(0.0, 600.0))
        assertEquals(.5, strip.anchor(0.0, 600.0).fraction)
        assertEquals(0.0, strip.turn(0.0, 600.0, true))
        assertFailsWith<IllegalArgumentException> { strip.setHeight(1, 40.0) }
        assertFailsWith<IllegalArgumentException> { strip.setHeight(0, Double.POSITIVE_INFINITY) }
        assertFailsWith<IllegalArgumentException> { strip.setHeight(0, 0.0) }
        strip.setHeight(0, 1100.0)
        assertEquals(0.0, strip.top(0))
        assertEquals(500.0, strip.turn(0.0, 600.0, true))
    }

    @Test
    fun paperFollowsNightAndBlackUnlessTheUserPicksAColor() {
        for (theme in ReaderTheme.entries) {
            val expected = if (theme == ReaderTheme.Night || theme == ReaderTheme.Black) ReaderPdfPaper.Dark
                else ReaderPdfPaper.Original
            assertEquals(expected, effectivePdfPaper(ReaderPdfPreferences().paper, theme))
            for (manual in ReaderPdfPaper.entries.filterNot { it == ReaderPdfPaper.Auto }) {
                assertEquals(manual, effectivePdfPaper(manual, theme))
            }
        }
    }

    @Test
    fun settingsAreAvailableOnPdfAndConcurrentEditsPreserveTheOtherLayoutValues() {
        val base = ReaderPreferences()
        val next = base.copy(pdf = base.pdf.copy(
            flow = ReaderPdfFlow.Continuous, lockHorizontal = true, paper = ReaderPdfPaper.Dark, preserveColors = false,
        ))
        val caps = readerPlatformCapabilities(ReaderMorphology.Pdf, volumeKeys = false, pdfZoom = true, pdfFit = true)
        val changed = setOf(ReaderControl.PdfFlow, ReaderControl.PdfPaper,
            ReaderControl.PdfLockHorizontal, ReaderControl.PdfPreserveColors)
        assertEquals(changed, changedReaderControls(base, next))
        val controls = ReaderSettingsCatalog.settings.filter { it.control in changed }
        assertEquals(4, controls.size)
        for (row in controls) {
            fun state(value: ReaderPreferences) = ReaderSettingsCatalog.resolveReaderSetting(
                row, ReaderMorphology.Pdf, caps, value, ready = true,
            ).availability
            assertEquals(ReaderControlAvailability.Available, state(next))
            if (row.control == ReaderControl.PdfPreserveColors) {
                assertEquals(ReaderControlAvailability.Available, state(base))
                val original = base.copy(pdf = base.pdf.copy(paper = ReaderPdfPaper.Original))
                assertEquals(ReaderControlAvailability.NotApplicable, state(original))
            }
        }
        val other = base.copy(pdf = base.pdf.copy(zoom = 2.5, rotation = 90))
        assertEquals(next.pdf.copy(zoom = 2.5, rotation = 90), mergeReaderPreferenceChanges(base, next, other).pdf)
    }
}
