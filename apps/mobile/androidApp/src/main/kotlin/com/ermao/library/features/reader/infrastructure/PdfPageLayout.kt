package com.ermao.library.features.reader.infrastructure

import com.ermao.library.shared.modules.reader.ReaderPdfBox
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfRaster
import com.ermao.library.shared.modules.reader.pdfCropBox
import com.ermao.library.shared.modules.reader.pdfDoubleTapPreferences
import com.ermao.library.shared.modules.reader.pdfPageScale
import com.ermao.library.shared.modules.reader.pdfRasterSize
import com.ermao.library.shared.modules.reader.pdfStripRasterSize

/** Fit once in points. A new raster changes resolution, never the visible rectangle. */
internal class PdfPageLayout(
    private val pageWidth: Double,
    private val pageHeight: Double,
    val viewWidth: Int,
    val viewHeight: Int,
    val preferences: ReaderPdfPreferences,
    private val detected: ReaderPdfBox?,
    anchor: ReaderPdfPoint?,
    stripTop: Double? = null,
) {
    private val sideways = preferences.rotation % 180 != 0
    private val width = if (sideways) pageHeight else pageWidth
    private val height = if (sideways) pageWidth else pageHeight
    private val box = pdfCropBox(preferences, detected)
    private val scale = pdfPageScale(width, height, viewWidth.toDouble(), viewHeight.toDouble(), preferences, box)
    private val fullWidth = width * scale
    private val fullHeight = height * scale
    private val center = anchor?.rotate(preferences.rotation)
    private val left = offset(viewWidth, fullWidth, box.left, box.right, center?.x ?: (box.left + box.right) / 2)
    private val top = if (stripTop == null) offset(viewHeight, fullHeight, box.top, box.bottom, center?.y ?: box.top)
        else stripTop - fullHeight * box.top
    val imageOrigin = screenAt(ReaderPdfPoint(0.0, 0.0))
    val imageWidth = (pageWidth * scale).toFloat()
    val imageHeight = (pageHeight * scale).toFloat()
    val clipLeft = left + fullWidth * box.left
    val clipTop = top + fullHeight * box.top
    val clipRight = left + fullWidth * box.right
    val clipBottom = top + fullHeight * box.bottom
    val canPanHorizontally get() = clipRight - clipLeft > viewWidth + 0.5
    val canSwipePage get() = !preferences.lockHorizontal && !canPanHorizontally
    val focus get() = sourceAt(viewWidth / 2.0, viewHeight / 2.0)
    // A resize or a sharper raster can temporarily force an axis to the center.
    val focusAfterLayout = anchor ?: focus

    fun focusAfterPan(previous: ReaderPdfPoint?): ReaderPdfPoint {
        val saved = previous?.rotate(preferences.rotation) ?: return focus
        val visible = focus.rotate(preferences.rotation)
        return ReaderPdfPoint(
            if (canPanHorizontally) visible.x else saved.x,
            if (clipBottom - clipTop > viewHeight + 0.5) visible.y else saved.y,
        ).rotate(360 - preferences.rotation)
    }

    private fun offset(view: Int, full: Double, start: Double, end: Double, focus: Double): Double {
        val drawn = full * (end - start)
        if (drawn <= view) return (view - drawn) / 2 - full * start
        // Clamp in crop space so an exact fit cannot invert the interval through rounding.
        return (view / 2.0 - full * (focus - start)).coerceIn(view - drawn, 0.0) - full * start
    }

    fun contains(x: Double, y: Double) = x in clipLeft..clipRight && y in clipTop..clipBottom

    fun isVisible(point: ReaderPdfPoint): Boolean {
        val screen = screenAt(point)
        return contains(screen.x, screen.y) && screen.x in 0.0..viewWidth.toDouble() &&
            screen.y in 0.0..viewHeight.toDouble()
    }

    fun sourceAt(x: Double, y: Double): ReaderPdfPoint =
        ReaderPdfPoint((x - left) / fullWidth, (y - top) / fullHeight).rotate(360 - preferences.rotation)

    fun screenAt(point: ReaderPdfPoint): ReaderPdfPoint {
        val p = point.rotate(preferences.rotation)
        return ReaderPdfPoint(left + p.x * fullWidth, top + p.y * fullHeight)
    }

    fun doubleTapPreferences(previous: ReaderPdfPreferences?) = pdfDoubleTapPreferences(
            preferences, previous, clipRight - clipLeft, clipBottom - clipTop,
            viewWidth.toDouble(), viewHeight.toDouble(),
        )

    fun doubleTap(x: Double, y: Double, previous: ReaderPdfPreferences?) =
        transform(x, y, x, y, doubleTapPreferences(previous))

    fun stripFraction(source: ReaderPdfPoint) = (source.rotate(preferences.rotation).y - box.top) / box.height

    fun stripRaster(active: Boolean): ReaderPdfRaster = checkNotNull(pdfStripRasterSize(pageWidth, pageHeight, scale, active))

    fun panX(delta: Double, saved: Double): Double {
        if (!canPanHorizontally || delta == 0.0) return saved
        val halfView = viewWidth / (2 * fullWidth)
        return ((viewWidth / 2.0 + delta - left) / fullWidth).coerceIn(box.left + halfView, box.right - halfView)
    }

    fun transform(fromX: Double, fromY: Double, toX: Double, toY: Double, zoom: Double): PdfPageLayout =
        transform(fromX, fromY, toX, toY, preferences.copy(zoom = zoom))

    fun pan(dx: Double, dy: Double) =
        transform(if (preferences.lockHorizontal) 0.0 else dx, dy, 0.0, 0.0, preferences)

    /** Preserve the focal point across a moving pinch and across different fit modes. */
    private fun transform(
        fromX: Double, fromY: Double, toX: Double, toY: Double, next: ReaderPdfPreferences,
    ): PdfPageLayout {
        val factor = if (next.fit == preferences.fit) next.zoom / preferences.zoom
            else pdfPageScale(width, height, viewWidth.toDouble(), viewHeight.toDouble(), next, box) / scale
        val center = sourceAt(fromX + (viewWidth / 2.0 - toX) / factor, fromY + (viewHeight / 2.0 - toY) / factor)
        return PdfPageLayout(pageWidth, pageHeight, viewWidth, viewHeight, next, detected, center)
    }

    fun raster(): ReaderPdfRaster = checkNotNull(pdfRasterSize(pageWidth, pageHeight, scale))
}
