package com.ermao.library.shared.modules.reader.domain

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Only the engine adapter reads the opaque Locator. Page numbers on the wire start at one. */
fun pdfLocatorPage(locatorHref: String?, locatorPage: Int?, pageCount: Int): Int? {
    when (locatorHref?.substringBefore('#')) {
        "document.pdf", "publication.pdf" -> Unit
        else -> return null
    }
    return locatorPage?.takeIf { it in 1..pageCount }?.minus(1)
}

fun pdfBookmarkId(pageIndex: Int): String = if (pageIndex >= 0) "pdf:position:$pageIndex" else ""

/** Device-only scope shared by the viewport and pending edits, independent of the v5 progress key. */
fun pdfLocalEdition(
    bookId: String?,
    resourceId: String,
    assetId: String?,
    byteCount: Long,
    modifiedAtMillis: Long?,
): String = listOf(
    bookId.orEmpty(), resourceId, assetId.orEmpty(), byteCount.toString(), modifiedAtMillis?.toString().orEmpty(),
).joinToString("\u0000")

fun pdfPageAtProgress(progress: Double, pageCount: Int): Int {
    if (pageCount <= 0 || progress !in 0.0..1.0) return -1
    return (progress * (pageCount - 1)).roundToInt()
}

/** Page-space focus, independent of screen dimensions and raster resolution. */
data class ReaderPdfPoint(val x: Double, val y: Double) {
    fun rotate(degrees: Int): ReaderPdfPoint = when (degrees.mod(360)) {
        90 -> ReaderPdfPoint(1.0 - y, x)
        180 -> ReaderPdfPoint(1.0 - x, 1.0 - y)
        270 -> ReaderPdfPoint(y, 1.0 - x)
        else -> this
    }
}

/** Unit coordinates, origin at the top left. Right and bottom are exclusive. */
data class ReaderPdfBox(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    init {
        require(left in 0.0..1.0 && top in 0.0..1.0 && right in 0.0..1.0 && bottom in 0.0..1.0)
        require(left < right && top < bottom)
    }

    val width: Double get() = right - left
    val height: Double get() = bottom - top
}

private val fullPage = ReaderPdfBox(0.0, 0.0, 1.0, 1.0)

/** One unsigned minimum RGB channel per pixel, sampled on white before the user rotation. */
fun detectPdfCropBox(pixels: ByteArray, width: Int, height: Int): ReaderPdfBox? {
    if (width <= 0 || height <= 0 || width.toLong() * height != pixels.size.toLong()) return null
    var left = width
    var top = height
    var right = 0
    var bottom = 0
    for (y in 0 until height) {
        for (x in 0 until width) {
            if ((pixels[y * width + x].toInt() and 255) > ReaderNavigationPolicy.PDF_CROP_WHITE_THRESHOLD) continue
            left = minOf(left, x)
            top = minOf(top, y)
            right = maxOf(right, x + 1)
            bottom = maxOf(bottom, y + 1)
        }
    }
    if (right <= left || bottom <= top) return null
    val area = (right - left).toDouble() * (bottom - top)
    if (area <= pixels.size * ReaderNavigationPolicy.PDF_CROP_MINIMUM_AREA_FRACTION) return null
    val margin = ReaderNavigationPolicy.PDF_CROP_MARGIN_FRACTION
    if (left <= width * margin && top <= height * margin &&
        right >= width * (1 - margin) && bottom >= height * (1 - margin)
    ) return null
    val pad = ReaderNavigationPolicy.PDF_CROP_PADDING_PIXELS.toDouble()
    return ReaderPdfBox(
        (left - pad).coerceAtLeast(0.0) / width,
        (top - pad).coerceAtLeast(0.0) / height,
        ((right + pad) / width).coerceAtMost(1.0),
        ((bottom + pad) / height).coerceAtMost(1.0),
    )
}

/** The original page includes its intrinsic PDF direction. Rotate the crop with the paper. */
fun pdfCropBox(preferences: ReaderPdfPreferences, detected: ReaderPdfBox?): ReaderPdfBox {
    val box = when (preferences.cropMargins) {
        ReaderPdfCropMargins.Off -> fullPage
        ReaderPdfCropMargins.Auto -> detected ?: fullPage
        ReaderPdfCropMargins.Manual -> ReaderPdfBox(
            preferences.cropLeft / 100.0, preferences.cropTop / 100.0,
            1 - preferences.cropRight / 100.0, 1 - preferences.cropBottom / 100.0,
        )
    }
    if (preferences.rotation == 0 || box == fullPage) return box
    val first = ReaderPdfPoint(box.left, box.top).rotate(preferences.rotation)
    val last = ReaderPdfPoint(box.right, box.bottom).rotate(preferences.rotation)
    return ReaderPdfBox(
        minOf(first.x, last.x), minOf(first.y, last.y), maxOf(first.x, last.x), maxOf(first.y, last.y),
    )
}

/** Dimensions already include rotation. The content bounds, not the discarded margins, fill the viewport. */
fun pdfPageScale(
    pageWidth: Double,
    pageHeight: Double,
    viewportWidth: Double,
    viewportHeight: Double,
    preferences: ReaderPdfPreferences,
    box: ReaderPdfBox,
): Double {
    if (pageWidth <= 0 || pageHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0 ||
        !pageWidth.isFinite() || !pageHeight.isFinite() || !viewportWidth.isFinite() || !viewportHeight.isFinite()
    ) return 0.0
    val widthFit = viewportWidth / (pageWidth * box.width)
    val fit = when (preferences.fit) {
        ReaderPdfFit.Width -> widthFit
        ReaderPdfFit.Page -> minOf(widthFit, viewportHeight / (pageHeight * box.height))
    }
    return (fit * preferences.zoom).takeIf { it.isFinite() } ?: 0.0
}

/** Whole-page fit may leave large margins in landscape. Compare the visible crop in screen units. */
fun pdfDoubleTapPreferences(
    preferences: ReaderPdfPreferences,
    previous: ReaderPdfPreferences?,
    contentWidth: Double,
    contentHeight: Double,
    viewportWidth: Double,
    viewportHeight: Double,
): ReaderPdfPreferences {
    if (contentWidth <= 0 || contentHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0 ||
        !contentWidth.isFinite() || !contentHeight.isFinite() || !viewportWidth.isFinite() || !viewportHeight.isFinite()
    ) return preferences
    if (abs(contentWidth - viewportWidth) > 1.0) return preferences.copy(fit = ReaderPdfFit.Width, zoom = 1.0)
    if (previous != null) {
        val scale = pdfPageScale(contentWidth, contentHeight, viewportWidth, viewportHeight, previous, fullPage)
        if (abs(contentWidth * scale - viewportWidth) > 1.0) {
            return preferences.copy(fit = previous.fit, zoom = previous.zoom)
        }
    }
    // A rotation can make the previous whole-page view identical to width fit.
    return preferences.copy(fit = ReaderPdfFit.Width, zoom = 2.0)
}

data class ReaderPdfRaster(val width: Int, val height: Int)

/** Layout may zoom beyond the raster limit. Keep the drawn page size independent of this allocation. */
fun pdfRasterSize(pageWidth: Double, pageHeight: Double, scale: Double): ReaderPdfRaster? =
    boundedRaster(pageWidth, pageHeight, scale, 1)

/** Give the focal page half of the renderer budget and divide the rest across its neighbors. */
fun pdfStripRasterSize(pageWidth: Double, pageHeight: Double, scale: Double, active: Boolean): ReaderPdfRaster? =
    boundedRaster(pageWidth, pageHeight, scale, if (active) 2 else 2 * (ReaderNavigationPolicy.PDF_WINDOW_MAX_PAGES - 1))

private fun boundedRaster(pageWidth: Double, pageHeight: Double, scale: Double, divisor: Int): ReaderPdfRaster? {
    if (pageWidth <= 0 || pageHeight <= 0 || scale <= 0 ||
        !pageWidth.isFinite() || !pageHeight.isFinite() || !scale.isFinite()
    ) return null
    val edge = ReaderSafetyPolicy.budget(ReaderSafetyBudgetName.PDF_CANVAS_MAX_DIMENSION).toDouble()
    val pixels = ReaderSafetyPolicy.budget(ReaderSafetyBudgetName.PDF_RENDER_MAX_PIXELS).toDouble() / divisor
    val bounded = minOf(scale, edge / maxOf(pageWidth, pageHeight), sqrt(pixels / pageWidth / pageHeight))
    if (bounded <= 0.0) return null
    return ReaderPdfRaster((pageWidth * bounded).toInt().coerceAtLeast(1), (pageHeight * bounded).toInt().coerceAtLeast(1))
}
