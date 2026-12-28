package com.ermao.library.shared.modules.reader.domain

/** Normalized source rectangle. All coordinates refer to the original, unsplit illustration. */
data class ComicPageRegion(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val valid: Boolean
        get() = left in 0.0..1.0 && top in 0.0..1.0 && right in 0.0..1.0 && bottom in 0.0..1.0 &&
            right > left && bottom > top

    /** W3C media fragment, in original image coordinates even in a cropped or split view. */
    fun fragment(): String {
        require(valid)
        return "xywh=percent:" + listOf(left, top, right - left, bottom - top).joinToString(",") {
            (it * 100.0).toString()
        }
    }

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

        fun panels(gray: ByteArray, width: Int, height: Int, rtl: Boolean): List<ComicPageRegion> =
            comicPanels(gray, width, height, rtl)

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
