package com.ermao.library.shared.modules.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderPdfTextTest {
    private fun glyph(text: String, x: Double = .1, y: Double = .2) =
        ReaderPdfGlyph(text, ReaderPdfBox(x, y, x + .08, y + .03))

    @Test
    fun quotesPreserveAccentAndAstralOffsetsAndRejectSplitSurrogates() {
        val page = ReaderPdfTextPage(1, listOf(glyph("📚"), glyph("Cafe\u0301", .2), glyph(" café", .3)))
        assertEquals(listOf("Cafe\u0301", "café"), page.search("cafe", false, false).map { it.quote })
        assertEquals(2, page.search("Café", true, true).single().start)
        assertEquals(8, page.search("café", true, true).single().start)
        assertTrue(page.search("Cafe", false, true).isEmpty())
        assertNull(page.range(1, 2))
        assertNull(page.range(0, 1))
        assertNull(page.select(ReaderPdfPoint(.9, .9), ReaderPdfPoint(.9, .9)))
        val middle = ReaderPdfPoint(.23, .21)
        assertEquals("Cafe\u0301", page.select(middle, middle)?.quote)
        assertEquals("📚", page.range(0, 2)?.quote)
    }

    @Test
    fun speechUsesNaturalColumnsAndOnlySkipsPageNumbersAndKnownRunningHeads() {
        val page = ReaderPdfTextPage(4, listOf(
            glyph("读书札记", y = .03), glyph("正文 1"), glyph("正文 3", .65),
            glyph("正文 2", y = .31), glyph("正文 4", .65, .31), glyph("第 5 页", .48, .95),
        ))
        assertEquals("读书札记", page.speech().first().quote)
        assertEquals(listOf("正文 1", "正文 2", "正文 3", "正文 4"),
            page.speechAfter(page.marginLines()).map { it.quote })
        assertEquals(6, page.range(0, page.text.length)?.boxes?.size)
        assertTrue(ReaderPdfTextPage(5, emptyList()).speech().isEmpty())
    }

    @Test
    fun tightChinesePunctuationDoesNotSplitAReadingLineOrMergeTheNextColumn() {
        val page = ReaderPdfTextPage(1, listOf(
            ReaderPdfGlyph("来", ReaderPdfBox(.441358, .261944, .476271, .284440)),
            ReaderPdfGlyph("，", ReaderPdfBox(.484577, .278970, .490089, .286016)),
            ReaderPdfGlyph("石", ReaderPdfBox(.521758, .263226, .555658, .284218)),
            ReaderPdfGlyph("头", ReaderPdfBox(.562914, .261846, .595614, .284464)),
            ReaderPdfGlyph("岸", ReaderPdfBox(.781, .262, .810, .284)),
        ))
        assertEquals(listOf("来，石头", "岸"), page.speech().map { it.quote })
        assertEquals(2, page.range(0, page.text.length)?.boxes?.size)
    }

    @Test
    fun sentencesKeepOriginalCoordinatesAndCrossLineMatchesKeepCrLfOffsets() {
        val page = ReaderPdfTextPage(0, listOf(
            glyph("甲。"), glyph("乙！", .19), ReaderPdfGlyph("\r", null), ReaderPdfGlyph("\n", null),
            glyph("3.14 is pi.", y = .3), glyph(" Yes?", .19, .3),
        ))
        val parts = page.speech()
        assertEquals(listOf("甲。", "乙！", "3.14 is pi.", "Yes?"), parts.map { it.quote })
        assertEquals(parts.map { it.quote }, pdfSpeechSentences(page.text))
        assertEquals(.19, parts[1].boxes.single().left)
        assertEquals("乙！\r\n3.14", page.search("乙！ 3.14", false, true).single().quote)
    }

    @Test
    fun tooLongIsNeverCutIntoALegalLookingQuote() {
        val limit = ReaderNavigationPolicy.PDF_TEXT_MAX_QUOTE_UNITS
        val page = ReaderPdfTextPage(0, listOf(glyph("甲".repeat(limit + 1))))
        assertEquals(limit, page.range(0, limit)?.quote?.length)
        assertNull(page.range(0, limit + 1))
        assertEquals(ReaderNavigationPolicy.PDF_TEXT_MAX_HITS, page.search("甲", false, false).size)
        assertFailsWith<IllegalArgumentException> {
            ReaderPdfTextPage(0, listOf(glyph("x".repeat(ReaderNavigationPolicy.PDF_TEXT_MAX_PAGE_UNITS + 1))))
        }
    }
}
