package com.ermao.library.shared.modules.reader.domain

/** A focus in visible (cropped, rotated) page coordinates. Gaps can extend just past 0 or 1. */
data class ReaderPdfStripAnchor(val pageIndex: Int, val fraction: Double)

/**
 * Geometry only. Unseen pages use an estimate, so opening a late page never needs
 * dimensions or bitmaps of preceding pages. Keep the anchor across measurements
 * and solve for the new scroll offset before committing the platform layout.
 */
class ReaderPdfStrip(
    val pageCount: Int,
    private val estimatedHeight: Double,
    private val gap: Double,
    viewportHeight: Double,
) {
    private var visibleHeight = viewportHeight

    init {
        require(pageCount > 0 && estimatedHeight.isFinite() && estimatedHeight > 0 && gap.isFinite() && gap >= 0)
        require(viewportHeight.isFinite() && viewportHeight > 0)
    }

    fun resizeViewport(height: Double) {
        require(height.isFinite() && height > 0)
        visibleHeight = height
    }

    private val measured = mutableMapOf<Int, Double>()
    // A sparse Fenwick tree of differences from the initial estimate.
    private val deltas = mutableMapOf<Int, Double>()

    // Even a short cover or colophon must cross the center line during natural scrolling.
    private fun edgeInset(index: Int) = maxOf(0.0, (visibleHeight - height(index)) / 2)
    val totalHeight: Double get() = top(pageCount - 1) + height(pageCount - 1) + edgeInset(pageCount - 1)

    fun height(pageIndex: Int): Double {
        require(pageIndex in 0 until pageCount)
        return measured[pageIndex] ?: estimatedHeight
    }

    fun setHeight(pageIndex: Int, height: Double) {
        require(height.isFinite() && height > 0.0)
        val change = height - height(pageIndex)
        if (change == 0.0) return
        measured[pageIndex] = height
        var node = pageIndex + 1
        while (node in 1..pageCount) {
            deltas[node] = (deltas[node] ?: 0.0) + change
            node += node and -node
        }
    }

    fun top(pageIndex: Int): Double {
        require(pageIndex in 0 until pageCount)
        var offset = edgeInset(0) + pageIndex * (estimatedHeight + gap)
        var node = pageIndex
        while (node > 0) {
            offset += deltas[node] ?: 0.0
            node -= node and -node
        }
        return offset
    }

    fun pageAt(offset: Double): Int {
        require(offset.isFinite())
        var lower = 0
        var upper = pageCount
        while (upper - lower > 1) {
            val middle = lower + (upper - lower) / 2
            if (offset >= top(middle) - gap / 2) lower = middle else upper = middle
        }
        return lower
    }

    fun clamp(scrollTop: Double, viewportHeight: Double): Double {
        require(scrollTop.isFinite() && viewportHeight.isFinite() && viewportHeight >= 0)
        return scrollTop.coerceIn(0.0, maxOf(0.0, totalHeight - viewportHeight))
    }

    fun anchor(scrollTop: Double, viewportHeight: Double): ReaderPdfStripAnchor {
        val center = clamp(scrollTop, viewportHeight) + minOf(totalHeight, viewportHeight) / 2
        val index = pageAt(center)
        return ReaderPdfStripAnchor(index, (center - top(index)) / height(index))
    }

    fun scrollTop(pageIndex: Int, fraction: Double, viewportHeight: Double): Double =
        clamp(top(pageIndex) + fraction * height(pageIndex) - viewportHeight / 2, viewportHeight)

    fun turn(scrollTop: Double, viewportHeight: Double, forward: Boolean): Double {
        val delta = viewportHeight * ReaderNavigationPolicy.SCROLL_VIEWPORT_FRACTION
        return clamp(clamp(scrollTop, viewportHeight) + if (forward) delta else -delta, viewportHeight)
    }

    /** Visible pages first, then one adjacent page on each side if the window still has room. */
    fun window(scrollTop: Double, viewportHeight: Double): List<Int> {
        val start = clamp(scrollTop, viewportHeight)
        val center = anchor(start, viewportHeight).pageIndex
        val first = pageAt(start)
        val end = start + viewportHeight
        val boundary = pageAt(end)
        val last = if (boundary > first && top(boundary) >= end) boundary - 1 else boundary
        val limit = ReaderNavigationPolicy.PDF_WINDOW_MAX_PAGES
        return buildList {
            add(center)
            var distance = 1
            while (size < limit && (distance <= center - first || distance <= last - center)) {
                if (distance <= center - first) add(center - distance)
                if (size < limit && distance <= last - center) add(center + distance)
                distance++
            }
            if (size < limit && first > 0) add(first - 1)
            if (size < limit && last < pageCount - 1) add(last + 1)
        }
    }
}
