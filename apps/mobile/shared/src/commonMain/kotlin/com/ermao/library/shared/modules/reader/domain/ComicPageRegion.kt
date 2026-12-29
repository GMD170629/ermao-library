package com.ermao.library.shared.modules.reader.domain

/** Normalized source rectangle. All coordinates refer to the original, unsplit illustration. */
data class ComicPageRegion(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val valid: Boolean
        get() = left in 0.0..1.0 && top in 0.0..1.0 && right in 0.0..1.0 && bottom in 0.0..1.0 &&
            right > left && bottom > top

    fun slice(side: String): ComicPageRegion = when (side) {
        "left" -> if (left < 0.5) copy(right = minOf(right, 0.5)) else Full.copy(right = 0.5)
        "right" -> if (right > 0.5) copy(left = maxOf(left, 0.5)) else Full.copy(left = 0.5)
        else -> this
    }

    companion object {
        val Full = ComicPageRegion(0.0, 0.0, 1.0, 1.0)
        const val SAMPLE_EDGE = 512

        fun fromFragments(fragments: List<String>): ComicPageRegion? {
            val prefix = "xywh=percent:"
            val text = fragments.firstOrNull { it.startsWith(prefix) } ?: return null
            val fields = text.removePrefix(prefix).split(',')
            if (fields.size != 4) return null
            val values = fields.map { (it.toDoubleOrNull() ?: return null) / 100.0 }
            val (x, y, width, height) = values
            if (x + width > 1.0 + 1e-12 || y + height > 1.0 + 1e-12) return null
            return ComicPageRegion(x, y, minOf(1.0, x + width), minOf(1.0, y + height)).takeIf { it.valid }
        }

        fun selection(startX: Double, startY: Double, endX: Double, endY: Double): ComicPageRegion? =
            ComicPageRegion(
                minOf(startX, endX).coerceIn(0.0, 1.0), minOf(startY, endY).coerceIn(0.0, 1.0),
                maxOf(startX, endX).coerceIn(0.0, 1.0), maxOf(startY, endY).coerceIn(0.0, 1.0),
            ).takeIf { it.valid }

        /** viewportToPage is (available width / height) divided by the unsampled page aspect.
         * Zero requests the source regions without grouping stops for a particular screen. */
        fun panels(
            gray: ByteArray, width: Int, height: Int, rtl: Boolean, spreadRtl: Boolean? = null,
            viewportToPage: Double = 0.0,
        ): List<ComicPageRegion> = comicPanels(gray, width, height, rtl, spreadRtl, viewportToPage)

        /** Resolve a tap or saved centre in source coordinates, including insets and overlapping gutters. */
        fun panelAt(panels: List<ComicPageRegion>, x: Double, y: Double): Int {
            fun square(value: Double) = value * value
            fun ComicPageRegion.distance() =
                square(maxOf(0.0, left - x, x - right)) + square(maxOf(0.0, top - y, y - bottom))
            fun ComicPageRegion.centerDistance() =
                square((left + right) / 2 - x) + square((top + bottom) / 2 - y)
            fun ComicPageRegion.contains(rect: ComicPageRegion) =
                left <= rect.left && top <= rect.top && right >= rect.right && bottom >= rect.bottom
            fun ComicPageRegion.area() = (right - left) * (bottom - top)
            var best = 0
            for (i in 1 until panels.size) {
                val a = panels[i]
                val b = panels[best]
                val da = a.distance()
                val db = b.distance()
                if (when {
                    da != 0.0 || db != 0.0 -> da < db
                    a.contains(b) || b.contains(a) -> a.area() < b.area()
                    else -> a.centerDistance() < b.centerDistance()
                }) best = i
            }
            return best
        }

        /** Walk only contiguous, uniformly pale or dark edge lines. Keep one sample of space around ink. */
        fun detect(gray: ByteArray, width: Int, height: Int): ComicPageRegion {
            if (width < 1 || height < 1 || gray.size.toLong() != width.toLong() * height) return Full
            fun margin(length: Int, lines: Int, start: Int, along: Int, across: Int): Int {
                val first = gray[start].toInt() and 255
                if (first in 14..241) return 0
                var offset = start
                for (line in 0 until lines) {
                    var cursor = offset
                    for (index in 0 until length) {
                        val value = gray[cursor].toInt() and 255
                        if (if (first < 14) value >= 14 else value <= 241) return (line - 1).coerceAtLeast(0)
                        cursor += along
                    }
                    offset += across
                }
                return 0
            }
            val left = margin(height, width, 0, width, 1)
            val right = width - margin(height, width, width - 1, width, -1)
            val top = margin(width, height, 0, 1, width)
            val bottom = height - margin(width, height, gray.size - width, 1, -width)
            if (right <= left || bottom <= top) return Full
            return ComicPageRegion(left.toDouble() / width, top.toDouble() / height,
                right.toDouble() / width, bottom.toDouble() / height)
        }
    }
}
