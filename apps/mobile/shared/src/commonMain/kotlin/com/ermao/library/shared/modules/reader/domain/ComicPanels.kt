package com.ermao.library.shared.modules.reader.domain

/**
 * Find gutters on the same luminance sample used for margin removal.
 * Follow rows within each page. A scanned spread may have aligned rows
 * across the binding, so resolve a distinct central gutter first.
 * Coordinates are half-open and always refer to the unsplit original page.
 */
internal fun comicPanels(
    gray: ByteArray, width: Int, height: Int, rtl: Boolean, spreadRtl: Boolean?,
    viewportToPage: Double,
): List<ComicPageRegion> {
    if (width < 1 || height < 1 || gray.size.toLong() != width.toLong() * height) {
        return listOf(ComicPageRegion.Full)
    }
    // A full-bleed illustration may occupy any of the four corners. Measure
    // uniform gutters and margins in both directions before considering the overall tone.
    fun lineTone(start: Int, stride: Int, length: Int): Int {
        val noise = length / 80
        var light = 0
        var dark = 0
        for (offset in 0 until length) {
            val value = gray[start + offset * stride].toInt() and 255
            if (value >= 32) light++
            if (value <= 223) dark++
            if (light > noise && dark > noise) return 0
        }
        return if (light > dark) 1 else -1
    }
    val tone = (0 until height).sumOf { lineTone(it * width, 1, width) } +
        (0 until width).sumOf { lineTone(it, width, height) }
    val black = if (tone != 0) tone < 0 else {
        gray.count { (it.toInt() and 255) < 32 } > gray.count { (it.toInt() and 255) > 223 }
    }
    fun ink(line: Int, cross: Int, rows: Boolean): Int {
        val value = gray[if (rows) line * width + cross else cross * width + line].toInt() and 255
        return if (black) value else 255 - value
    }
    fun minimumSpan(rows: Boolean): Int = maxOf(3, when {
        rows -> height / 14
        spreadRtl != null -> width / 14
        else -> width / 9
    })

    // Test a straight line through opposed pairs of samples. A real gutter
    // has borders on both sides for almost its full length, even on a skewed
    // scan. Sample symmetrically so flipping a scan preserves the same cuts.
    fun tiltedGutter(axis: IntRange, across: IntRange, rows: Boolean): List<IntRange>? {
        val extent = if (rows) height else width
        val minSpan = minimumSpan(rows)
        val length = across.last - across.first + 1
        val interior = axis.first + minSpan..axis.last - minSpan
        if (extent < 320 || length < 96 || interior.isEmpty()) return null
        val steps = 32
        val misses = steps / 8
        val strips = Array(steps) { step ->
            val inset = length * (2 * minOf(step, steps - 1 - step) + 1) / (2 * steps)
            val cross = if (step < steps / 2) across.first + inset else across.last - inset
            // Store twice the centre coordinate to preserve half-sample gaps.
            val centers = IntArray(interior.last - interior.first + 1)
            var count = 0
            var gap = -1
            for (line in interior) {
                if (ink(line, cross, rows) < 32) {
                    if (gap < 0) gap = line
                } else if (gap >= 0) {
                    if (line - gap <= extent / 16 &&
                        (1..4).any { ink(gap - it, cross, rows) > 92 } &&
                        (0..3).any { ink(line + it, cross, rows) > 92 }
                    ) centers[count++] = gap + line - 1
                    gap = -1
                }
            }
            centers.copyOf(count)
        }
        if (strips.count { it.isEmpty() } > misses) return null
        // Dense hatching gives almost every candidate line apparent support.
        // A gutter must be distinguishable from the surrounding texture.
        val densityLimit = maxOf(2, (interior.last - interior.first + 1) / 8)
        if (strips.count { it.size > densityLimit } > steps / 2) return null
        var best = steps - misses - 1
        var split: List<IntRange>? = null
        // With at most 'misses' interruptions, at least one of these pairs
        // lies on the gutter. Bound slope and overlap to avoid following art.
        for (a in 0..misses) {
            val b = steps - 1 - a
            for (start in strips[a]) for (end in strips[b]) {
                if (kotlin.math.abs(end - start) > minOf(length / 2, extent / 4)) continue
                var support = 0
                var low = axis.last * 2
                var high = axis.first * 2
                for (step in strips.indices) {
                    val prediction = (start * (b - step) + end * (step - a)).toDouble() / (b - a)
                    val center = strips[step].minByOrNull { kotlin.math.abs(it - prediction) }
                    if (center != null && kotlin.math.abs(center - prediction) <= 4) {
                        support++
                        low = minOf(low, center)
                        high = maxOf(high, center)
                    } else if (support + steps - step - 1 <= best) break
                }
                if (support > best) {
                    best = support
                    split = listOf(axis.first..(high + 1) / 2, low / 2..axis.last)
                    if (best == steps) return split
                }
            }
        }
        return split
    }

    fun bands(start: Int, end: Int, from: Int, to: Int, rows: Boolean): List<IntRange> {
        val extent = if (rows) height else width
        val minSpan = minimumSpan(rows)
        val noise = (to - from) / 80
        // A narrow gap in a scan can shrink to a single clean sample. Only
        // accept that line if it is bracketed by two nearly continuous rules.
        fun ruled(edge: Int, step: Int): Boolean {
            var count = 0
            for (cross in from until to) {
                if (ink(edge, cross, rows) > 92 || ink(edge + step, cross, rows) > 92) count++
            }
            return count * 4 >= (to - from) * 3
        }
        val runs = mutableListOf<IntRange>()
        var first = -1
        var last = -1
        for (line in start until end) {
            var marks = 0
            for (cross in from until to) {
                if (ink(line, cross, rows) >= 32 && ++marks > noise) break
            }
            if (marks <= noise) continue
            if (first < 0) first = line
            val gap = line - last - 1
            val thinRule = gap == 1 && extent >= 320 && last > start && line + 1 < end &&
                ruled(last, -1) && ruled(line, 1)
            if (last >= first && (gap >= 2 || thinRule)) {
                runs += first..last
                first = line
            }
            last = line
        }
        if (first < 0) return emptyList()
        runs += first..last
        // Isolated lettering and page numbers have many tiny gaps. Only
        // separate substantial runs of artwork, keeping any smaller marks
        // with their neighbour on the same side of the widest gutter.
        val result = mutableListOf<IntRange>()
        var left = -1
        first = runs.first().first
        for ((index, run) in runs.withIndex()) {
            if (run.last - run.first + 1 < minSpan) continue
            if (left >= 0) {
                val cut = (left until index).maxBy { runs[it + 1].first - runs[it].last }
                result += first..runs[cut].last
                first = runs[cut + 1].first
            }
            left = index
        }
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
        // An unbroken straight gutter takes priority over a weaker, tilted one.
        tiltedGutter(row, column, true)?.let { parts ->
            parts.forEach { visit(column, it) }
            return
        }
        tiltedGutter(column, row, false)?.let { parts ->
            (if (rtl) parts.asReversed() else parts).forEach { visit(it, row) }
            return
        }
        panels += ComicPageRegion(
            maxOf(0, column.first - 1).toDouble() / width, maxOf(0, row.first - 1).toDouble() / height,
            minOf(width, column.last + 2).toDouble() / width, minOf(height, row.last + 2).toDouble() / height,
        )
    }
    val spine = if (spreadRtl == null) null else {
        bands(0, width, 0, height, false).zipWithNext().firstOrNull { (left, right) ->
            val center = (left.last + right.first + 1) / 2
            right.first - left.last - 1 >= maxOf(2, width / 64) &&
                kotlin.math.abs(center - width / 2) <= width / 24
        }
    }
    if (spine == null) {
        visit(0 until width, 0 until height)
    } else {
        val halves = listOf(0..spine.first.last, spine.second.first until width)
        (if (spreadRtl == true) halves.asReversed() else halves).forEach { visit(it, 0 until height) }
    }
    // Only re-examine an unsplit sheet. Do not refine the leaves of an established
    // reading order or change how a previously recognized spread is traversed.
    if (panels.size == 1 && width in 320..ComicPageRegion.SAMPLE_EDGE && height in 320..ComicPageRegion.SAMPLE_EDGE) {
        return recoverComicPanels(gray, width, height, panels.single(), rtl, spreadRtl, viewportToPage)
    }
    // A title or page number on an otherwise blank sheet is not a row of panels.
    if (panels.size < 2 || panels.maxOf { it.bottom } - panels.minOf { it.top } < 0.2 ||
        panels.maxOf { it.right } - panels.minOf { it.left } < 0.2) return listOf(ComicPageRegion.Full)
    return panels
}
