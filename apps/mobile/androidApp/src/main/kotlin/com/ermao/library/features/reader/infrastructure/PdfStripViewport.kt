package com.ermao.library.features.reader.infrastructure

import com.ermao.library.shared.modules.reader.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.ReaderPdfBox
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import com.ermao.library.shared.modules.reader.ReaderPdfStrip

internal data class PdfPageGeometry(val width: Double, val height: Double, val detected: ReaderPdfBox?)

/** Android's physical viewport over the shared strip. Page coordinates always refer to the original paper. */
internal class PdfStripViewport(
    private val count: Int,
    val width: Int,
    val height: Int,
    private val gap: Double,
    initialSettings: ReaderPdfPreferences,
    initialPage: Int,
    private val initialFocus: ReaderPdfPoint?,
) {
    private val viewport = height.toDouble()
    var settings = initialSettings
        private set
    private fun newStrip() = ReaderPdfStrip(count, viewport * settings.zoom, gap, viewport)
    private var strip = newStrip()
    private val sizes = mutableMapOf<Int, PdfPageGeometry>()
    private var requested: Int? = initialPage
    private var centerX = initialFocus?.rotate(settings.rotation)?.x ?: .5
    var scrollTop = strip.scrollTop(initialPage, .5, viewport)
        private set
    val currentPage get() = requested ?: strip.anchor(scrollTop, viewport).pageIndex
    fun top(index: Int) = strip.top(index) - scrollTop
    fun pageHeight(index: Int) = strip.height(index)
    fun window(): List<Int> {
        val visible = strip.window(scrollTop, viewport)
        val center = currentPage
        return (listOf(center) + visible.filterNot { it == center }).take(ReaderNavigationPolicy.PDF_WINDOW_MAX_PAGES)
    }

    fun layout(index: Int): PdfPageLayout? {
        val size = sizes[index] ?: return null
        val focus = ReaderPdfPoint(centerX, .5).rotate(360 - settings.rotation)
        return PdfPageLayout(size.width, size.height, width, height, settings, size.detected, focus, top(index))
    }

    fun forget(index: Int) {
        // Retain the measured height in the strip when the raster is evicted.
        sizes.remove(index)
    }

    fun measure(index: Int, size: PdfPageGeometry) {
        val old = strip.anchor(scrollTop, viewport)
        sizes[index] = size
        updateHeight(index)
        val page = requested
        scrollTop = if (page == null) strip.scrollTop(old.pageIndex, old.fraction, viewport)
        else {
            val fraction = initialFocus?.let { layout(page)?.stripFraction(it) }
                ?: minOf(.5, viewport / (2 * pageHeight(page)))
            strip.scrollTop(page, fraction, viewport)
        }
    }

    private fun updateHeight(index: Int) {
        val frame = checkNotNull(layout(index))
        strip.setHeight(index, frame.clipBottom - frame.clipTop)
    }

    fun anchor(): ReaderPdfPoint? {
        if (requested != null && initialFocus != null) return initialFocus
        val frame = layout(currentPage) ?: return null
        val displayed = frame.sourceAt(width / 2.0, viewport / 2).rotate(settings.rotation)
        return ReaderPdfPoint(centerX, displayed.y.coerceIn(0.0, 1.0)).rotate(360 - settings.rotation)
    }

    fun turn(forward: Boolean): Boolean {
        val next = strip.turn(scrollTop, viewport, forward)
        if (next == scrollTop) return false
        requested = null
        scrollTop = next
        return true
    }

    fun pan(dx: Double, dy: Double): Boolean {
        val oldX = centerX
        if (!settings.lockHorizontal) centerX = layout(currentPage)?.panX(dx, centerX) ?: centerX
        val next = strip.clamp(scrollTop + dy, viewport)
        if (oldX == centerX && next == scrollTop) return false
        requested = null
        scrollTop = next
        return true
    }

    fun doubleTap(x: Double, y: Double, previous: ReaderPdfPreferences?): Boolean {
        val index = strip.pageAt(scrollTop + y)
        val next = layout(index)?.doubleTapPreferences(previous) ?: return false
        return transform(x, y, x, y, next)
    }

    fun transform(fromX: Double, fromY: Double, toX: Double, toY: Double, next: ReaderPdfPreferences): Boolean {
        val index = strip.pageAt(scrollTop + fromY)
        val old = layout(index) ?: return false
        val source = old.sourceAt(fromX, fromY)
        if (settings != next) {
            settings = next
            strip = newStrip()
            sizes.keys.forEach(::updateHeight)
        }
        requested = null
        val frame = checkNotNull(layout(index))
        centerX = frame.panX(frame.screenAt(source).x - toX, centerX)
        scrollTop = strip.clamp(strip.top(index) + frame.stripFraction(source) * strip.height(index) - toY, viewport)
        return true
    }
}
