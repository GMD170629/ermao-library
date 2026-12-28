package com.ermao.library.shared.modules.reader.domain

/** Find straight gutters on the same luminance sample used for margin removal.
 * Split rows before columns. Only columns reverse for right-to-left reading.
 * Coordinates are half-open and always refer to the unsplit original page.
 */
internal fun comicPanels(gray: ByteArray, width: Int, height: Int, rtl: Boolean): List<ComicPageRegion> {
    if (width < 1 || height < 1 || gray.size.toLong() != width.toLong() * height) {
        return listOf(ComicPageRegion.Full)
    }
    val black = listOf(0, width - 1, gray.size - width, gray.lastIndex).count {
        (gray[it].toInt() and 255) < 14
    } >= 3
    fun bands(start: Int, end: Int, from: Int, to: Int, rows: Boolean): List<IntRange> {
        val extent = if (rows) height else width
        val gap = maxOf(2, extent / 128)
        val minSpan = maxOf(3, extent / 20)
        val result = mutableListOf<IntRange>()
        var first = -1
        var last = -1
        for (line in start until end) {
            var ink = 0
            for (cross in from until to) {
                val pixel = gray[if (rows) line * width + cross else cross * width + line].toInt() and 255
                if (if (black) pixel >= 14 else pixel <= 241) ink++
                if (ink > (to - from) / 100) break
            }
            if (ink <= (to - from) / 100) continue
            if (first < 0) first = line
            if (line - last - 1 >= gap && last - first + 1 >= minSpan) {
                result += first..last
                first = line
            }
            last = line
        }
        if (first < 0) return emptyList()
        if (last - first + 1 < minSpan && result.isNotEmpty()) first = result.removeAt(result.lastIndex).first
        result += first..last
        return result
    }
    val panels = mutableListOf<ComicPageRegion>()
    fun visit(x: IntRange, y: IntRange) {
        val rows = bands(y.first, y.last + 1, x.first, x.last + 1, true)
        if (rows.size > 1) {
            rows.forEach { visit(x, it) }
            return
        }
        val row = rows.firstOrNull() ?: y
        val columns = bands(x.first, x.last + 1, row.first, row.last + 1, false)
        if (columns.size > 1) {
            (if (rtl) columns.asReversed() else columns).forEach { visit(it, row) }
            return
        }
        val column = columns.firstOrNull() ?: x
        panels += ComicPageRegion(
            maxOf(0, column.first - 1).toDouble() / width, maxOf(0, row.first - 1).toDouble() / height,
            minOf(width, column.last + 2).toDouble() / width, minOf(height, row.last + 2).toDouble() / height,
        )
    }
    visit(0 until width, 0 until height)
    return if (panels.size > 1) panels else listOf(ComicPageRegion.Full)
}
