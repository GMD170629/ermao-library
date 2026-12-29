package com.ermao.library.features.reader.infrastructure

import com.ermao.library.features.reader.application.pdfForDisplay
import com.ermao.library.shared.modules.reader.ReaderPdfPaper
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderSettingsCatalog
import com.ermao.library.shared.modules.reader.ReaderTheme
import com.ermao.library.shared.modules.reader.ReaderThemeMode
import com.ermao.library.shared.modules.reader.ReaderPdfBox
import com.ermao.library.shared.modules.reader.ReaderPdfCropMargins
import com.ermao.library.shared.modules.reader.ReaderPdfFit
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import com.ermao.library.shared.modules.reader.ReaderPdfRaster
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class PdfPageLayoutTest {
    private fun layout(page: ReaderPdfPreferences, focus: ReaderPdfPoint? = null) =
        PdfPageLayout(600.0, 1200.0, 600, 900, page, ReaderPdfBox(.1, .1, .9, .9), focus)

    @Test
    fun paperResolvesForTheCurrentDisplayWithoutChangingTheBookPreference() {
        val paper = ReaderSettingsCatalog.androidSettings.single { it.id == "pdfPaper" }
        val defaults = ReaderPreferences()
        val follow = defaults.copy(appearance = defaults.appearance.copy(themeMode = ReaderThemeMode.System))
        assertEquals("auto", paper.value(follow))
        assertEquals(ReaderPdfPaper.Dark, follow.pdfForDisplay(systemDark = true).paper)
        assertEquals(ReaderPdfPaper.Original, follow.pdfForDisplay(systemDark = false).paper)
        val black = defaults.copy(appearance = defaults.appearance.copy(theme = ReaderTheme.Black))
        assertEquals(ReaderPdfPaper.Dark, black.pdfForDisplay(systemDark = false).paper)
        val original = paper.change(black, "original")
        assertEquals(ReaderPdfPaper.Original, original.pdfForDisplay(systemDark = true).paper)
        assertEquals(ReaderPdfPaper.Warm, paper.change(black, "warm").pdfForDisplay(systemDark = true).paper)
        assertEquals(ReaderPdfPaper.Dark, paper.change(defaults, "dark").pdfForDisplay(systemDark = false).paper)
        assertEquals(black, paper.change(original, "auto"))
        assertEquals(ReaderPdfPaper.Auto, follow.pdf.paper)
    }

    @Test
    fun speechFollowsLinesBeyondTheViewportEvenWhenInsideThePage() {
        val page = layout(ReaderPdfPreferences(fit = ReaderPdfFit.Width))
        assertTrue(page.isVisible(ReaderPdfPoint(.3, .2)))
        assertFalse(page.isVisible(ReaderPdfPoint(.3, .90)))
        val moved = layout(page.preferences, ReaderPdfPoint(.3, .9))
        assertTrue(moved.isVisible(ReaderPdfPoint(.3, .90)))
    }

    @Test
    fun fitAndCropUseTheDrawnPageAndKeepWalkableHeightAtWidthFit() {
        val whole = layout(ReaderPdfPreferences())
        assertEquals(ReaderPdfRaster(450, 900), whole.raster())
        assertEquals(75.0, whole.clipLeft, .0001)
        val width = layout(ReaderPdfPreferences(fit = ReaderPdfFit.Width))
        assertEquals(0.0, width.clipTop, .0001)
        assertEquals(1200.0, width.clipBottom, .0001)
        assertFalse(width.canPanHorizontally)
        val end = width.transform(100.0, 2000.0, 0.0, 0.0, 1.0)
        assertEquals(900.0, end.clipBottom, .0001)
        assertEquals(0.0, end.clipLeft, .0001)
        val crop = layout(ReaderPdfPreferences(fit = ReaderPdfFit.Width, cropMargins = ReaderPdfCropMargins.Auto))
        assertEquals(ReaderPdfRaster(750, 1500), crop.raster())
        assertEquals(.1, crop.sourceAt(0.0, 0.0).x, .0001)
    }

    @Test
    fun horizontalLockInPagedModePreservesTheColumnAndPreventsFlingPageTurns() {
        val locked = ReaderPdfPreferences(fit = ReaderPdfFit.Width, lockHorizontal = true)
        val first = layout(locked)
        assertFalse(first.canSwipePage)
        assertTrue(layout(locked.copy(lockHorizontal = false)).canSwipePage)
        assertTrue(first.pan(180.0, 115.0).focus.y > first.focus.y)
        val zoomed = layout(locked.copy(zoom = 2.0), ReaderPdfPoint(.596, .565))
        val panned = zoomed.pan(83.0, 65.0)
        assertEquals(zoomed.focus.x, panned.focus.x, .001)
        assertTrue(panned.focus.y > zoomed.focus.y)
        val pinch = panned.transform(240.0, 420.0, 300.0, 450.0, 2.5)
        assertTrue(pinch.focus.x < panned.focus.x)
    }

    @Test
    fun asymmetricCropAtExactFitDoesNotInvertPanBounds() {
        val prefs = ReaderPdfPreferences(fit = ReaderPdfFit.Width, cropMargins = ReaderPdfCropMargins.Manual,
            cropLeft = 22, cropRight = 39)
        val cropped = PdfPageLayout(600.0, 1200.0, 300, 900, prefs, null, null)
        assertEquals(0.0, cropped.clipLeft, .0001)
        assertEquals(300.0, cropped.clipRight, .0001)
        assertFalse(cropped.canPanHorizontally)
    }

    @Test
    fun precisePinchKeepsAnUnrotatedSourcePointUnderTheMovingCentroidAndRestoresFocus() {
        for (angle in listOf(0, 90, 180, 270)) {
            val page = ReaderPdfPreferences(zoom = 3.5, rotation = angle,
                cropMargins = ReaderPdfCropMargins.Manual, cropTop = 8, cropRight = 12)
            val before = layout(page, ReaderPdfPoint(.4, .45))
            val anchor = before.sourceAt(270.0, 405.0)
            val after = before.transform(270.0, 405.0, 305.0, 424.0, 4.5)
            val restored = layout(after.preferences, after.focus)
            assertEquals(305.0, restored.screenAt(anchor).x, .001)
            assertEquals(424.0, restored.screenAt(anchor).y, .001)
            assertTrue(after.canPanHorizontally)
        }
    }

    @Test
    fun landscapeToPortraitAndBackKeepsThePannedSourcePointAcrossCenteredRedraws() {
        val settings = ReaderPdfPreferences(zoom = 2.03)
        fun layout(wide: Boolean, anchor: ReaderPdfPoint?) =
            PdfPageLayout(800.0, 600.0, if (wide) 844 else 390, if (wide) 390 else 844, settings, null, anchor)
        val initial = layout(true, ReaderPdfPoint(.5, .5))
        val selected = initial.transform(
            .096 * (initial.clipRight - initial.clipLeft), .065 * (initial.clipBottom - initial.clipTop),
            0.0, 0.0, settings.zoom,
        ).focus
        assertEquals(.596, selected.x, .0001)
        assertEquals(.565, selected.y, .0001)
        val portrait = layout(false, selected)
        assertEquals(.5, portrait.focus.y, .0001)
        val highResolution = layout(false, portrait.focusAfterLayout)
        assertEquals(selected, highResolution.focusAfterLayout)
        val restored = layout(true, highResolution.focusAfterLayout)
        assertEquals(.596, restored.focus.x, .0001)
        assertEquals(.565, restored.focus.y, .0001)
    }

    @Test
    fun portraitPageKeepsHorizontalAnchorWhenTemporarilyCenteredInLandscape() {
        val settings = ReaderPdfPreferences(zoom = 2.03)
        val selected = ReaderPdfPoint(.596, .565)
        val landscape = PdfPageLayout(600.0, 800.0, 844, 390, settings, null, selected)
        assertEquals(.5, landscape.focus.x, .0001)
        val portrait = PdfPageLayout(600.0, 800.0, 390, 844, settings, null, landscape.focusAfterLayout)
        assertEquals(.596, portrait.focus.x, .0001)
        assertEquals(.565, portrait.focus.y, .0001)
        val moved = landscape.transform(42.0, 16.0, 0.0, 0.0, settings.zoom)
        val panned = moved.focusAfterPan(selected)
        assertEquals(selected.x, panned.x, .0001)
        assertEquals(moved.focus.y, panned.y, .0001)
        assertTrue(panned.y > selected.y)
        val newPage = PdfPageLayout(600.0, 800.0, 390, 844, settings, null, null)
        assertEquals(newPage.focus, newPage.focusAfterLayout)
    }

    @Test
    fun landscapeDoubleTapFillsTheViewportAroundTheTapAndRestoresTheWholePage() {
        val original = PdfPageLayout(600.0, 800.0, 844, 390, ReaderPdfPreferences(), null, null)
        assertEquals(292.5, original.clipRight - original.clipLeft, .001)
        val anchor = original.sourceAt(422.0, 107.0)
        val width = original.doubleTap(422.0, 107.0, previous = null)
        assertEquals(ReaderPdfFit.Width, width.preferences.fit)
        assertEquals(1.0, width.preferences.zoom)
        assertEquals(844.0, width.clipRight - width.clipLeft, .001)
        assertEquals(107.0, width.screenAt(anchor).y, .001)
        val reopened = PdfPageLayout(600.0, 800.0, 844, 390, width.preferences, null, width.focus)
        assertEquals(107.0, reopened.screenAt(anchor).y, .001)
        val restored = width.doubleTap(422.0, 107.0, original.preferences)
        assertEquals(original.preferences, restored.preferences)
        assertEquals(292.5, restored.clipRight - restored.clipLeft, .001)
        assertEquals(107.0, restored.screenAt(anchor).y, .001)
    }

    @Test
    fun doubleTapUsesTheCroppedRotatedWidthAndRemembersAnEarlierGestureZoom() {
        val settings = ReaderPdfPreferences(rotation = 90, zoom = 1.6,
            cropMargins = ReaderPdfCropMargins.Manual, cropTop = 20, cropBottom = 10)
        val original = PdfPageLayout(800.0, 600.0, 844, 390, settings, null, null)
        val width = original.doubleTap(422.0, 195.0, null)
        assertEquals(844.0, width.clipRight - width.clipLeft, .001)
        assertEquals(settings, width.doubleTap(422.0, 195.0, settings).preferences)
        assertEquals(2.0, width.doubleTap(422.0, 195.0, width.preferences).preferences.zoom)
    }

    @Test
    fun highResolutionIsBoundedByTheSameLimitsAsTheNativeRenderer() {
        val square = PdfPageLayout(900.0, 900.0, 2304, 3072, ReaderPdfPreferences(zoom = 5.0), null, null)
        val tall = layout(ReaderPdfPreferences(fit = ReaderPdfFit.Width, zoom = 5.0))
        for (page in listOf(square, tall)) {
            val raster = page.raster()
            assertTrue(raster.height > 3000)
            AndroidPdfSafetyValidator.requireRenderBudget(raster.width, raster.height)
        }
        assertEquals(5.0, tall.preferences.zoom)
        assertEquals(3000.0, tall.clipRight - tall.clipLeft, .0001)
    }
}
