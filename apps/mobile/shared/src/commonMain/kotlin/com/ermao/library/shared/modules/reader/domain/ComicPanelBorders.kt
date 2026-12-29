package com.ermao.library.shared.modules.reader.domain

import kotlin.math.abs
import kotlin.math.roundToInt

// One bit per sample across the drawing. Adjacent positions share votes to tolerate
// antialiasing, but a busy strip still only contributes one bit to a given line.
private const val STRIPS = 64
private const val END = 0xffffL // outer quarter of the line
private const val SHORT_LINE = 208

private class Border(
    val center: Int, val rise: Int, val score: Int, val support: Int, val strong: Boolean,
    val gutter: Boolean, val votes: Long, val anchored: Boolean,
) {
    // A short horizontal gap ending at a column is a corner. It cannot
    // justify extending that gap across the adjoining full-height drawing.
    private fun position(pixel: Int, range: IntRange) = (pixel - range.first) * STRIPS / (range.last - range.first + 1)

    fun crosses(column: Int, x: IntRange): Boolean {
        val at = position(column, x)
        val runs = votes and (votes shl 1) and (votes ushr 1)
        return runs.countTrailingZeroBits() + 2 < at && runs.countLeadingZeroBits() + 2 < STRIPS - at
    }

    fun endsAt(row: Int, y: IntRange): Boolean {
        val at = position(row, y)
        return abs(votes.countTrailingZeroBits() - at) <= 2 || abs(STRIPS - votes.countLeadingZeroBits() - at) <= 2
    }
}

private fun IntRange.sample(strip: Int): Int {
    val inset = (2 * minOf(strip, STRIPS - 1 - strip) + 1) * (last - first + 1) / (2 * STRIPS)
    return if (strip < STRIPS / 2) first + inset else last - inset
}

// Signed rounding must be symmetric when a page is mirrored. A rise is
// measured from the centre to one end of the proposed line.
private fun shiftAt(rise: Int, strip: Int): Int {
    val delta = rise * (2 * strip + 1 - STRIPS)
    return (delta + if (delta >= 0) STRIPS / 2 else -STRIPS / 2) / STRIPS
}

private fun longestRun(mask: Long): Int {
    var run = mask
    var length = 0
    while (run != 0L) {
        length++
        run = run and (run shl 1)
    }
    return length
}

/** Inspect both light and dark paper locally. A gutter is bounded by two rules.
 * Panels printed edge to edge may instead share just one high-contrast stroke. */
private fun border(
    gray: ByteArray, width: Int, axis: IntRange, across: IntRange, rows: Boolean, span: Int,
    depth: Int, sideRules: LongArray? = null,
): Border? {
    val length = across.last - across.first + 1
    val size = axis.last - axis.first + 1
    if (size < 2 * span || length < 88) return null
    val stride = if (rows) width else 1
    val pitch = size + 2
    val positions = IntArray(STRIPS * size * 2)
    val ends = IntArray(STRIPS)
    val sample = IntArray(size)
    var count = 0
    var crowded = 0
    var toneSum = 0
    for (s in 0 until STRIPS) {
        val cross = across.sample(s)
        val start = axis.first * stride + if (rows) cross else cross * width
        for (i in sample.indices) {
            sample[i] = gray[start + i * stride].toInt() and 255
            toneSum += sample[i]
        }
        val before = count
        for (polarity in 0..1) {
            val base = polarity * 2 * pitch + 1
            var gap = -1
            // The outside edge of an inset can be right beside the paper margin.
            val margin = if (sideRules == null) span / 2 else 4
            for (i in margin until size - margin) {
                val v = sample[i]
                if (v >= 224) {
                    if (gap < 0) gap = i
                } else if (gap >= 0) {
                    if (i - gap in 2..32) {
                        val beforeGap = (1..4).minOf { sample[gap - it] }
                        val afterGap = (0..3).minOf { sample[i + it] }
                        val middle = (gap + i - 1) / 2
                        if (maxOf(beforeGap, afterGap) < 190 && (minOf(beforeGap, afterGap) < 125 || i - gap >= 5) &&
                            middle in span / 2 until size - span / 2) positions[count++] = base + middle
                    }
                    gap = -1
                }
                if (v < 170 && v < sample[i - 1] && v <= sample[i + 1] &&
                    (1..4).any { sample[i - it] > v + 64 } && (1..4).any { sample[i + it] > v + 64 }
                ) {
                    if (i in span / 2 until size - span / 2) positions[count++] = base + pitch + i
                    if (sideRules != null) {
                        val column = axis.first + i + polarity * width
                        sideRules[column] = sideRules[column] or (1L shl s)
                    }
                }
            }
            if (polarity == 0) for (i in sample.indices) sample[i] = 255 - sample[i]
        }
        if (count - before > size / 4) crowded++
        ends[s] = count
    }
    if (count < STRIPS / 2 || crowded > STRIPS / 2) return null

    val votes = LongArray(4 * pitch)
    val limit = minOf(length, size) / 4
    fun index(mid: Int, rise: Int, strip: Int): Int {
        val cross = across.sample(strip)
        return (axis.first + mid + shiftAt(rise, strip)) * stride + if (rows) cross else cross * width
    }
    // When a shared rule meets solid ink, contrast can disappear on one
    // side. Check that the rule itself continues through those stretches.
    fun continuity(mid: Int, rise: Int, light: Boolean): Int {
        fun ink(at: Int): Int {
            val value = gray[at].toInt() and 255
            return if (light) 255 - value else value
        }
        var total = 0
        var centered = 0
        for (s in ends.indices) {
            val k = index(mid, rise, s)
            val center = ink(k)
            if (minOf(center, ink(k - stride), ink(k + stride)) < 100) total++
            if (center < 128) centered++
        }
        return if (centered < 32) 0 else total
    }
    var best: Border? = null
    for (rise in -(limit / 2)..limit / 2) {
        votes.fill(0)
        var from = 0
        for (s in ends.indices) {
            val shift = shiftAt(rise, s)
            val bit = 1L shl s
            for (j in from until ends[s]) {
                val k = positions[j] - shift
                if (k in votes.indices) votes[k] = votes[k] or bit
            }
            from = ends[s]
        }
        for (channel in 0..3) {
            val pair = channel % 2 == 0
            val offset = channel * pitch + 1
            for (mid in span until size - span) {
                val k = offset + mid
                // A cluster must peak at the proposed centre, not just sweep
                // through a screen tone or the edge of a margin.
                val exact = votes[k].countOneBits()
                if (exact < 12 || exact < votes[k - 1].countOneBits() || exact < votes[k + 1].countOneBits()) continue
                val mask = votes[k - 1] or votes[k] or votes[k + 1]
                val hits = mask.countOneBits()
                if (hits < (if (pair) 32 else if (rise == 0) 16 else 22)) continue
                if (minOf(mid, size - mid) - abs(rise) < span / 2) continue
                val left = (mask and END).countOneBits()
                val right = (mask ushr (STRIPS - 16)).countOneBits()
                val balance = minOf(left, right)
                val longest = longestRun(mask)
                if (longest < 9) continue
                // An isolated band beside the trim can be a caption. Accept
                // it only when the separator reaches both page edges.
                val edgeBand = minOf(mid, size - mid) < size / 8
                var support = hits
                val strong = if (pair) {
                    if (edgeBand && hits < 62) continue
                    // The opposite sides of a floating text box can both
                    // look like gutters, but stop inside the illustration.
                    if ((mask and 255L).countOneBits() < 2 && (mask ushr (STRIPS - 8)).countOneBits() < 2) continue
                    // A gutter can be interrupted by foreground art. A short
                    // column can also end directly at a blank page margin.
                    if (balance < 3 && (longest < 18 || abs(rise) * 2 > length / 16)) continue
                    val spans = hits >= 38 && balance >= (if (rows) 4 else 5)
                    val local = length < 320 && longest >= 40 && hits >= 46 && (rows || balance > 0)
                    local || (spans && (rows || length >= SHORT_LINE || hits >= 48))
                } else {
                    val ink = continuity(mid, rise, channel == 3)
                    val paper = if (channel == 1) toneSum else STRIPS * size * 255 - toneSum
                    val onPaper = paper >= STRIPS * size * 120
                    if (minOf(mid, size - mid) - abs(rise) < size / 8 && ink < 62) continue
                    val solid = onPaper && ink >= 56 && (ink >= 60 || longest >= 11) &&
                        (abs(rise) * 2 <= length / 15 || hits >= 36) &&
                        (ink >= 62 || (balance >= 3 && exact >= 16) || (rows && ink >= 58 && exact >= 24))
                    if (solid) support = maxOf(ink, hits)
                    else if (hits < 36 || longest < 11 || (balance < 3 && ink < 40)) continue
                    // In small regions, require a nearly continuous stroke.
                    // Door frames and text balloons can otherwise look like panels.
                    val crisp = balance >= 12 && ((hits >= 58 && ink >= 50) ||
                        (onPaper && hits >= 55 && exact >= 40 && ink > 0))
                    val diagonal = onPaper && abs(rise) * 2 >= maxOf(16, length / 20) &&
                        hits >= 44 && ink >= 43 && balance >= 4 && longest >= 22
                    if (length < SHORT_LINE) ink >= 54 && balance >= 10 && hits >= 56
                    else solid || crisp || diagonal
                }
                // A partial vertical stroke often belongs to an inset or just
                // one row. Only a well-supported row divider may in turn
                // depend on a local column to resolve an ambiguous junction.
                if (!strong) {
                    if (!rows && (balance < 8 || hits < 48)) continue
                    if (depth >= 2 || (depth == 1 && (!rows || balance < 5 || (!pair && hits < 42)))) continue
                }
                val score = hits * 3 + balance * 2 + longest / 2 + exact +
                    (if (pair) 45 else 0) - abs(rise) / 2
                if (best == null || (strong && !best.strong) || (strong == best.strong && score > best.score)) {
                    // The two sides of a gutter may disappear into the
                    // margin. Its paper colour should then reach the edge.
                    fun opensAt(s: Int): Boolean {
                        val v = gray[index(mid, rise, s)].toInt() and 255
                        return if (channel == 0) v >= 224 else v < 32
                    }
                    val anchored = support >= STRIPS - 2 ||
                        minOf(mask.countTrailingZeroBits(), mask.countLeadingZeroBits()) < 2 ||
                        (pair && (opensAt(0) || opensAt(STRIPS - 1)))
                    best = Border(axis.first + mid, rise * 2, score, support, strong, pair, mask, anchored)
                }
            }
        }
    }
    return best
}

// Furniture and other straight features inside a single closed frame
// can form convincing partial gutters. Look for all four unbroken rules.
private fun framed(gray: ByteArray, width: Int, x: IntRange, y: IntRange): Boolean {
    // The original drawing includes one sample of paper on each side.
    fun edge(at: Int, step: Int, along: IntRange, stride: Int): Boolean =
        (1..4).any { offset ->
            (0 until STRIPS).all { s ->
                val outside = at + along.sample(s) * stride
                val paper = gray[outside].toInt() and 255
                abs((gray[outside + step * offset].toInt() and 255) - paper) >= 80
            }
        }
    return edge(x.first, 1, y, width) && edge(x.last, -1, y, width) &&
        edge(y.first * width, width, x, 1) && edge(y.last * width, -width, x, 1)
}

// A run of short lines on uniform paper above or below a single illustration
// is prose. Keep it with the illustration instead of promoting it to a panel.
private fun paragraph(gray: ByteArray, width: Int, x: IntRange, y: IntRange): Boolean {
    val height = y.last - y.first + 1
    if (height < STRIPS * 2) return false
    var blank = 0
    var lines = 0
    var start = y.first
    for (row in y) {
        var ink = 0
        for (s in 0 until STRIPS) {
            if ((gray[row * width + x.sample(s)].toInt() and 255) < 192) ink++
        }
        if (ink in 2..STRIPS - 2) continue
        if (row - start in 3..height / 8) lines++
        start = row + 1
        blank++
    }
    return lines >= 6 && blank >= height / 5
}

// A side window can sit entirely inside a splash. Require two aligned vertical
// strokes, both closing edges, and drawing inside and outside the frame. Keep
// the complete source as the other stop so no part of the backdrop is lost.
private fun insetPanel(
    gray: ByteArray, width: Int, height: Int, rules: LongArray, ys: IntRange, rtl: Boolean,
): List<ComicPageRegion>? {
    fun tone(x: Int, y: Int, dark: Boolean): Int {
        val value = gray[y * width + x].toInt() and 255
        return if (dark) 255 - value else value
    }
    fun detailed(x: IntRange, y: IntRange, dark: Boolean): Boolean {
        var textured = 0
        for (row in 0 until STRIPS) {
            var ink = 0
            val line = y.sample(row)
            for (col in 0 until STRIPS) if (tone(x.sample(col), line, dark) < 170) ink++
            if (ink in 5..59) textured++
        }
        return textured >= STRIPS / 3
    }
    for (left in rules.indices) {
        if (rules[left].countOneBits() < STRIPS / 3) continue
        val l = left % width
        val dark = left >= width
        for (r in l + width / 6..minOf(l + width * 2 / 5, width - 1)) {
            if (l < width / 2 && r > width / 2) continue
            val edges = rules[left] and rules[left + r - l]
            if (edges.countOneBits() < STRIPS / 3) continue
            val start = edges.countTrailingZeroBits()
            val end = STRIPS - 1 - edges.countLeadingZeroBits()
            if (end - start > STRIPS * 4 / 5 || edges.countOneBits() * 5 < (end - start + 1) * 4) continue
            fun close(at: Int): Int? = (at - height / STRIPS..at + height / STRIPS).firstOrNull { y ->
                y in 3 until height - 3 && (l..r).count { x ->
                    val v = tone(x, y, dark)
                    v < 150 && tone(x, y - 3, dark) > v + 55 && tone(x, y + 3, dark) > v + 55
                } * 4 >= (r - l) * 3
            }
            val top = close(ys.sample(start)) ?: continue
            val bottom = close(ys.sample(end)) ?: continue
            val outside = if (l >= width / 2) 0 until l else r + 1 until width
            if (!detailed(l + 4..r - 4, top + 4..bottom - 4, dark) || !detailed(outside, ys, dark)) continue
            val inset = ComicPageRegion((l - 3.0) / width, (top - 3.0) / height,
                (r + 3.0) / width, (bottom + 3.0) / height)
            return if ((l >= width / 2) == rtl) listOf(inset, ComicPageRegion.Full)
                else listOf(ComicPageRegion.Full, inset)
        }
    }
    return null
}

/** A broken rule is usable if another frame meets it inside a child. Search
 * non-overlapping interiors so the same edge cannot be selected twice. Add
 * context only to the final display regions, including both ends of a slant. */
internal fun recoverComicPanels(
    gray: ByteArray, width: Int, height: Int, drawing: ComicPageRegion, rtl: Boolean, spreadRtl: Boolean?,
    viewportToPage: Double,
): List<ComicPageRegion> {
    val full = listOf(ComicPageRegion.Full)
    val xs = (drawing.left * width).roundToInt() until (drawing.right * width).roundToInt()
    val ys = (drawing.top * height).roundToInt() until (drawing.bottom * height).roundToInt()
    if (xs.last - xs.first < width / 3 || ys.last - ys.first < height / 3) return full
    val sideRules = LongArray(width * 2)

    fun divide(x: IntRange, y: IntRange, depth: Int, parentGap: Border? = null): List<ComicPageRegion> {
        val whole = listOf(ComicPageRegion(x.first.toDouble() / width, y.first.toDouble() / height,
            (x.last + 1.0) / width, (y.last + 1.0) / height))
        if (depth == 4) return whole
        val horizontal = border(gray, width, y, x, true, height / 10, depth)
        val vertical = border(gray, width, x, y, false, width / 6, depth, if (depth == 0) sideRules else null)
            ?.takeIf { parentGap == null || parentGap.crosses(it.center, x) }
        // Split the through line of a T first. Extending its stem through
        // a neighbouring row can cut a character or a caption in half.
        val rows = horizontal != null && (vertical == null || !vertical.strong ||
            (horizontal.strong && (horizontal.score + 12 >= vertical.score ||
                (vertical.endsAt(horizontal.center, y) && horizontal.crosses(vertical.center, x)))))
        val line = (if (rows) horizontal else vertical) ?: return whole
        val mid = line.center
        val start = line.votes.countTrailingZeroBits()
        val end = line.votes.countLeadingZeroBits()
        if (depth == 0 && line.gutter && maxOf(start, end) >= STRIPS / 8 && framed(gray, width, x, y)) return whole
        val gap = line.takeIf { it.gutter && !it.strong }
        val first = if (rows) divide(x, y.first until mid, depth + 1, gap) else divide(x.first until mid, y, depth + 1)
        val last = if (rows) divide(x, mid..y.last, depth + 1, gap) else divide(mid..x.last, y, depth + 1)
        if (first.size == 1 && last.size == 1) {
            if (!line.strong) return whole
            // An isolated stroke terminating inside both margins may be
            // the top or bottom of a title box. It needs another divider.
            if (depth == 0 && !line.anchored) return whole
            if (rows && depth == 0 &&
                (paragraph(gray, width, x, y.first until mid) || paragraph(gray, width, x, mid..y.last))) return whole
        }
        val extent = if (rows) height else width
        val edge = mid.toDouble() / extent
        val space = if (rows) minOf(mid - y.first, y.last - mid + 1) else minOf(mid - x.first, x.last - mid + 1)
        val length = if (rows) x.last - x.first + 1 else y.last - y.first + 1
        val pad = minOf(space * 0.6, abs(line.rise) / 2 + 2 +
            (STRIPS - line.support) * length / (STRIPS * 5.0)) / extent
        val before = first.map {
            when {
                rows && it.bottom == edge -> it.copy(bottom = minOf(1.0, edge + pad))
                !rows && it.right == edge -> it.copy(right = minOf(1.0, edge + pad))
                else -> it
            }
        }
        val after = last.map {
            when {
                rows && it.top == edge -> it.copy(top = maxOf(0.0, edge - pad))
                !rows && it.left == edge -> it.copy(left = maxOf(0.0, edge - pad))
                else -> it
            }
        }
        return if (!rows && (if (depth == 0) spreadRtl ?: rtl else rtl)) after + before else before + after
    }
    val regions = divide(xs, ys, 0)
    if (regions.size < 2) return insetPanel(gray, width, height, sideRules, ys, rtl) ?: full
    if (!viewportToPage.isFinite() || viewportToPage <= 0) return regions

    // Full-width strips on a portrait phone can add taps without making any
    // lettering larger. Only group neighbouring stops with little gain.
    fun lowGain(r: ComicPageRegion): Boolean =
        minOf(viewportToPage / (r.right - r.left), 1.0 / (r.bottom - r.top)) < 1.15 * minOf(viewportToPage, 1.0)
    val stops = mutableListOf<ComicPageRegion>()
    for (item in regions) {
        val prior = stops.lastOrNull()
        if (prior != null && lowGain(prior) && lowGain(item)) {
            stops[stops.lastIndex] = ComicPageRegion(minOf(prior.left, item.left), minOf(prior.top, item.top),
                maxOf(prior.right, item.right), maxOf(prior.bottom, item.bottom))
        } else stops += item
    }
    return if (stops.size < 2) full else stops
}
