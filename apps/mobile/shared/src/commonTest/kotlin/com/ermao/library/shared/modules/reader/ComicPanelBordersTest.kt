package com.ermao.library.shared.modules.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ComicPanelBordersTest {
    private val size = ComicPageRegion.SAMPLE_EDGE
    private val full = listOf(ComicPageRegion.Full)

    @Test
    fun savedSourcePointPrefersTheInsetOrTheNearestOverlappingPanelCenter() {
        val inset = ComicPageRegion(0.7, 0.2, 0.9, 0.4)
        for (regions in listOf(full + inset, listOf(inset) + full)) {
            assertEquals(inset, regions[ComicPageRegion.panelAt(regions, 0.8, 0.3)])
            assertEquals(ComicPageRegion.Full, regions[ComicPageRegion.panelAt(regions, 0.2, 0.3)])
        }
        val rows = listOf(ComicPageRegion.Full.copy(bottom = 0.93), ComicPageRegion.Full.copy(top = 0.84))
        assertEquals(1, ComicPageRegion.panelAt(rows, 0.5, 0.92))
        assertEquals(1, ComicPageRegion.panelAt(rows, 0.5, 0.85))
        assertEquals(0, ComicPageRegion.panelAt(rows, 0.5, 0.465))
    }

    @Test
    fun panelCursorSurvivesGroupingDirectionAndBackwardEntryWithoutAdvancingTheBook() {
        val left = ComicPageRegion.Full.copy(right = 0.48)
        val right = ComicPageRegion.Full.copy(left = 0.52)
        val forward = ComicGuidedPage(3).resolve(listOf(left, right))
        assertEquals(null, forward.step(false))
        val last = requireNotNull(forward.step(true))
        assertEquals(3, last.page)
        assertEquals(right, last.panel)
        assertEquals(null, last.step(true))
        assertEquals(last, ComicGuidedPage(3, -1).resolve(listOf(left, right)))
        val collapsed = last.pending().resolve(full)
        assertEquals(0, collapsed.index)
        assertEquals(right, collapsed.resolve(listOf(right, left)).panel)
        assertEquals(left, collapsed.resolve(listOf(right, left)).step(true)?.panel)
        assertTrue(ComicGuidedPage(4).resolve(emptyList()).focusX.isNaN())
        assertEquals(right, ComicGuidedPage(5, 0, 0.8, 0.2).resolve(listOf(left, right)).panel)
    }

    private fun sample(pixel: (Int, Int) -> Int) = ByteArray(size * size) { i ->
        pixel(i % size, i / size).toByte()
    }

    private fun panels(page: ByteArray, rtl: Boolean = true, ratio: Double = 0.72, spread: Boolean? = null) =
        ComicPageRegion.panels(page, size, size, rtl, spread, ratio)

    @Test
    fun interruptedSlantedGutterKeepsTheCrossingAndFindsTheLocalColumn() {
        val page = sample { x, y ->
            val line = 232 + x / 9
            when {
                y in line..line + 15 && x !in 180..265 -> 255
                y > line + 16 && x in 256..262 -> 255
                else -> 93
            }
        }
        val result = panels(page)
        assertEquals(3, result.size)
        val (top, right, left) = result
        assertTrue(top.bottom >= 0.57 && right.top < 0.45 && left.top < 0.45)
        assertTrue(right.left in 0.45..0.55 && left.right in 0.45..0.55)
        assertEquals(listOf(top, left, right), panels(page, rtl = false))
        assertEquals(result, panels(ByteArray(page.size) { page[it].toInt().inv().toByte() }))
    }

    @Test
    fun sharedStrokeOnlyGroupsUnhelpfulStopsAndLeavesEstablishedGuttersAlone() {
        fun sheet(gutter: Boolean, local: Boolean) = sample { x, y ->
            when {
                x !in 12..499 || y !in 9..500 -> 255
                y in 249..251 -> if (gutter) 255 else 0
                local && y > 251 && x in 190..201 -> 255
                else -> 139
            }
        }
        val touching = sheet(gutter = false, local = false)
        assertEquals(full, panels(touching))
        assertEquals(2, panels(touching, ratio = 2.7).size)
        assertEquals(3, panels(sheet(gutter = false, local = true)).size)
        val clear = sheet(gutter = true, local = false)
        val original = listOf(
            ComicPageRegion(11.0 / size, 8.0 / size, 501.0 / size, 250.0 / size),
            ComicPageRegion(11.0 / size, 251.0 / size, 501.0 / size, 502.0 / size),
        )
        assertEquals(original, panels(clear))
        assertEquals(original, panels(clear, ratio = 2.7))
    }

    @Test
    fun sharedVerticalStrokeRespectsSpreadOrderAndKeepsBothColumns() {
        val page = sample { x, y ->
            when {
                x !in 10..501 || y !in 11..500 -> 255
                x in 240..241 -> 0
                x < 240 && y in 288..295 -> 255
                else -> 132
            }
        }
        val rtl = panels(page)
        assertEquals(3, rtl.size)
        val (right, upper, lower) = rtl
        assertTrue(right.left > 0.4 && upper.right < 0.55 && lower.top > 0.5)
        assertEquals(listOf(upper, lower, right), panels(page, spread = false))
        assertEquals(rtl, panels(page, rtl = false, spread = true))
    }

    @Test
    fun aFramedSideSceneRetainsTheFullDrawingAndAPlainCaptionDoesNotAddAStop() {
        fun window(scene: Boolean) = sample { x, y ->
            val inside = x in 298..470 && y in 40..340
            when {
                x !in 12..499 || y !in 9..501 -> 255
                inside && (x < 300 || x >= 469 || y <= 41 || y >= 339) -> 0
                inside && !scene -> if (y in 143..166 && x % 7 < 2) 0 else 255
                (x * 3 + y * 5) % 58 < 14 -> 116
                else -> 204
            }
        }
        val inset = panels(window(true))
        assertEquals(2, inset.size)
        assertEquals(ComicPageRegion.Full, inset.last())
        assertTrue(inset.first().valid && inset.first().left in 0.55..0.60 && inset.first().bottom in 0.65..0.70)
        assertEquals(inset.reversed(), panels(window(true), rtl = false))
        assertEquals(full, panels(window(false)))
    }

    @Test
    fun isolatedOuterFramesAndRepeatedShadingDoNotCreatePanels() {
        val frame = sample { x, y ->
            if ((x in 50..462 && (y == 50 || y == 462)) || (y in 50..462 && (x == 50 || x == 462))) 0 else 215
        }
        val hatching = sample { x, y -> if ((x + (y % 20) / 4) % 6 == 0) 0 else 255 }
        for (page in listOf(frame, hatching, ByteArray(size * size), ByteArray(size * size) { -1 })) {
            assertEquals(full, panels(page))
            assertEquals(full, panels(page, ratio = 2.7))
        }
    }

    @Test
    fun aColumnEndingAtAnInterruptedRowCannotCutThroughTheOtherRow() {
        val page = sample { x, y ->
            when {
                y in 228..238 && x < 284 -> 255
                y > 238 && x in 142..148 -> 255
                else -> 105
            }
        }
        val split = panels(page)
        assertEquals(3, split.size)
        val (top, right, left) = split
        assertEquals(0.0, top.left)
        assertEquals(1.0, top.right)
        assertTrue(right.top > 0.3 && left.top > 0.3)
        assertTrue(right.left in 0.24..0.31 && left.right in 0.26..0.33)
        assertEquals(listOf(top, left, right), panels(page, rtl = false))

        // The vertical rule stops short and the horizontal one only
        // closes the narrow window. Neither spans the composition.
        val window = sample { x, y ->
            if ((x in 153..161 && y < 366) || (y in 364..372 && x < 162)) 255 else 105
        }
        assertEquals(full, panels(window))
        assertEquals(full, panels(window, ratio = 2.6))

        val corner = sample { x, y ->
            if ((y in 228..238 && x < 284) || (y > 238 && x in 280..288)) 255 else 105
        }
        assertEquals(full, panels(corner))
        assertEquals(full, panels(corner, ratio = 2.6))
    }

    @Test
    fun aFloatingCaptionOrInteriorStrokeCannotDivideTheWholeDrawing() {
        // A white paper edge distinguishes ink from an existing black gutter.
        fun stroke(thickness: Int) = sample { x, y ->
            when {
                x !in 8..503 || y !in 8..503 -> 255
                y in 172 until 172 + thickness && x in 22..476 -> 0
                else -> 182
            }
        }
        val box = sample { x, y ->
            if (x in 82..429 && (y in 174..180 || y in 349..355)) 255 else 104
        }
        for (page in listOf(stroke(1), stroke(2), box)) {
            assertEquals(full, panels(page, ratio = 2.6))
            assertEquals(full, panels(ByteArray(page.size) { page[it].toInt().inv().toByte() }, ratio = 2.6))
        }
    }

    @Test
    fun aPartialBarInsideAClosedFrameIsNotAThroughGutter() {
        fun drawing(through: Boolean) = sample { x, y ->
            when {
                x !in 36..475 || y !in 32..479 -> 255
                x !in 39..472 || y !in 35..476 -> 0
                y in 360..369 && (if (through) x !in 261..308 else x < 410) -> 255
                else -> 125
            }
        }
        assertEquals(full, panels(drawing(false), ratio = 2.6))
        assertEquals(2, panels(drawing(true), ratio = 2.6).size)
    }

    @Test
    fun aColumnStartingAtAHorizontalSeamKeepsTheRowAboveItIntact() {
        val page = sample { x, y ->
            when {
                x !in 8..503 || y !in 8..503 -> 255
                y == 220 -> 0
                y == 278 + x / 260 && x < 458 -> 0
                y >= 280 && x in 241..250 -> 255
                else -> 165
            }
        }
        val stops = panels(page, ratio = 2.7)
        assertEquals(4, stops.size)
        assertEquals(stops.first().left, stops[1].left)
        assertEquals(stops.first().right, stops[1].right)
        assertTrue(stops[2].top > 0.5 && stops[3].top > 0.5)
    }

    @Test
    fun aCaptionStripOrParagraphNextToAnIllustrationStaysOnThePage() {
        val caption = sample { x, y ->
            when {
                x in 50..461 && (y in 454..456 || y in 486..488) -> 0
                y in 454..488 && (x in 50..52 || x in 459..461) -> 0
                else -> 182
            }
        }
        val prose = sample { x, y ->
            when {
                // A paper margin establishes the page polarity, so the
                // dark rule is not an existing full-width black gutter.
                x !in 20..491 || y !in 12..499 -> 255
                y in 328..330 -> 0
                y < 328 && y % 16 < 10 && (x + y * 3) % 11 < 3 -> 0
                y < 328 -> 215
                else -> 149
            }
        }
        for (page in listOf(caption, prose)) {
            assertEquals(full, panels(page))
            assertEquals(full, panels(page, ratio = 2.6))
        }
    }
}
