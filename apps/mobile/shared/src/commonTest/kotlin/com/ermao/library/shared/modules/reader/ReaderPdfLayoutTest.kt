package com.ermao.library.shared.modules.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderPdfLayoutTest {
    @Test
    fun localEditionMatchesAcrossReopensAndIsolatesChangesToTheOriginal() {
        val original = pdfLocalEdition("book", "resource", "asset", 100, 54321)
        assertEquals(original, pdfLocalEdition("book", "resource", "asset", 100, 54321))
        assertNotEquals(original, pdfLocalEdition("book", "resource", "asset", 100, 54322))
        assertNotEquals(original, pdfLocalEdition("book", "resource", "asset", 101, 54321))
        assertNotEquals(original, pdfLocalEdition("book", "resource", "replacement", 100, 54321))
        assertNotEquals(original, pdfLocalEdition("book", "resource", "asset", 100, null))
    }

    @Test
    fun cropIsPaddedRotatedWithThePageAndAppliedBeforeFitting() {
        val image = ByteArray(400) { -1 }
        for (y in 5 until 15) for (x in 4 until 16) image[y * 20 + x] = 20
        val detected = detectPdfCropBox(image, 20, 20)
        assertEquals(ReaderPdfBox(0.1, 0.15, 0.9, 0.85), detected)
        val prefs = ReaderPdfPreferences(fit = ReaderPdfFit.Width, cropMargins = ReaderPdfCropMargins.Auto)
        val box = pdfCropBox(prefs, detected)
        assertEquals(1.0, pdfPageScale(500.0, 800.0, 400.0, 280.0, prefs, box), 1e-9)
        assertEquals(0.5, pdfPageScale(500.0, 800.0, 400.0, 280.0, prefs.copy(fit = ReaderPdfFit.Page), box), 1e-9)
        val rotated = pdfCropBox(prefs.copy(rotation = 90), detected)
        assertEquals(0.7, rotated.width, 1e-9)
        assertEquals(0.8, rotated.height, 1e-9)
        assertEquals(5.0, pdfPageScale(500.0, 800.0, 400.0, 280.0, prefs.copy(zoom = 5.0), box), 1e-9)
        assertEquals(0.0, pdfPageScale(Double.NaN, 800.0, 400.0, 280.0, prefs, box))
    }

    @Test
    fun focusRoundTripsAndHighZoomPreservesTheGeneratedRasterLimits() {
        val focus = ReaderPdfPoint(0.23, 0.78)
        for (angle in listOf(0, 90, 180, 270)) {
            val restored = focus.rotate(angle).rotate(360 - angle)
            assertEquals(focus.x, restored.x, 1e-9)
            assertEquals(focus.y, restored.y, 1e-9)
        }
        assertEquals(ReaderPdfRaster(900, 1200), pdfRasterSize(600.0, 800.0, 1.5))
        assertNull(pdfRasterSize(0.0, 800.0, 1.0))
        assertNull(pdfRasterSize(600.0, 800.0, Double.POSITIVE_INFINITY))
        for (height in listOf(100.0, 2048.0, 12000.0)) {
            val raster = checkNotNull(pdfRasterSize(2100.0, height, 10.0))
            assertTrue(raster.width.toLong() * raster.height <= readerSafetyPdfRenderMaxPixels())
            assertTrue(maxOf(raster.width, raster.height) <= readerSafetyPdfCanvasMaxDimension())
        }
    }

    @Test
    fun emptyTinyOrInvalidSamplesLeaveTheWholePageVisible() {
        val blank = ByteArray(400) { -1 }
        assertNull(detectPdfCropBox(blank, 20, 20))
        blank[42] = 0
        assertNull(detectPdfCropBox(blank, 20, 20))
        assertNull(detectPdfCropBox(ByteArray(400), 20, 20))
        assertNull(detectPdfCropBox(blank, Int.MAX_VALUE, 1))
        val full = ReaderPdfBox(0.0, 0.0, 1.0, 1.0)
        assertEquals(full, pdfCropBox(ReaderPdfPreferences(cropMargins = ReaderPdfCropMargins.Auto), null))
        assertEquals(full, pdfCropBox(ReaderPdfPreferences(), ReaderPdfBox(0.1, 0.1, 0.9, 0.9)))
    }

    @Test
    fun cropControlsFollowModeAndQueuedEditsDoNotRevertOtherEdges() {
        val base = ReaderPreferences()
        val manual = base.copy(pdf = base.pdf.copy(cropMargins = ReaderPdfCropMargins.Manual))
        val caps = readerPlatformCapabilities(ReaderMorphology.Pdf, volumeKeys = false, pdfZoom = true, pdfFit = true)
        assertTrue(caps.supportsBookmarks && caps.supportsPdfFit && caps.supportsPdfRotation && caps.supportsPdfCropMargins)
        for (id in listOf("pdfCropLeft", "pdfCropTop", "pdfCropRight", "pdfCropBottom")) {
            val setting = ReaderSettingsCatalog.settings.single { it.id == id }
            fun availability(value: ReaderPreferences) = ReaderSettingsCatalog.resolveReaderSetting(
                setting, ReaderMorphology.Pdf, caps, value, ready = true,
            ).availability
            assertEquals(ReaderControlAvailability.NotApplicable, availability(base))
            assertEquals(ReaderControlAvailability.Available, availability(manual))
        }
        val updated = manual.copy(pdf = manual.pdf.copy(cropTop = 13))
        val current = manual.copy(pdf = manual.pdf.copy(cropLeft = 22, rotation = 270))
        assertEquals(current.pdf.copy(cropTop = 13), mergeReaderPreferenceChanges(manual, updated, current).pdf)
        assertEquals(setOf(ReaderControl.PdfCrop), changedReaderControls(manual, updated))
        assertFailsWith<IllegalArgumentException> { manual.pdf.copy(cropBottom = 41) }
        assertFailsWith<IllegalArgumentException> { manual.pdf.copy(cropRight = -1) }
    }
}
