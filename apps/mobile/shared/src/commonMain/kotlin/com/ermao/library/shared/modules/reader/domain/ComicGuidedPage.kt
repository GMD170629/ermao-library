package com.ermao.library.shared.modules.reader.domain

/**
 * Device-local reading stop. Physical page navigation remains owned by ComicReaderRuntime.
 * A negative initial index enters from the following page. Preserve a selected source point
 * across layout changes, even if a narrow viewport collapses the page into one stop.
 */
data class ComicGuidedPage(
    val page: Int,
    val index: Int = 0,
    private val x: Double = Double.NaN,
    private val y: Double = Double.NaN,
    val panels: List<ComicPageRegion> = emptyList(),
) {
    private val selected get() = x in 0.0..1.0 && y in 0.0..1.0
    val panel get() = panels.getOrNull(index)
    val focusX get() = if (selected) x else panel?.takeIf { panels.size > 1 }?.let { (it.left + it.right) / 2 } ?: Double.NaN
    val focusY get() = if (selected) y else panel?.takeIf { panels.size > 1 }?.let { (it.top + it.bottom) / 2 } ?: Double.NaN

    fun pending() = ComicGuidedPage(page, index, focusX, focusY)

    fun resolve(regions: List<ComicPageRegion>): ComicGuidedPage {
        val stops = regions.ifEmpty { listOf(ComicPageRegion.Full) }
        val focus = pending()
        val target = when {
            focus.selected -> ComicPageRegion.panelAt(stops, focus.x, focus.y)
            index in stops.indices -> index
            else -> stops.lastIndex
        }
        return focus.copy(index = target, panels = stops)
    }

    fun step(forward: Boolean): ComicGuidedPage? {
        val next = index + if (forward) 1 else -1
        return if (next !in panels.indices) null else ComicGuidedPage(page, next, panels = panels)
    }
}
