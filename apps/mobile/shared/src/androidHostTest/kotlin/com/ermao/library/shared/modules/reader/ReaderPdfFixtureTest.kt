package com.ermao.library.shared.modules.reader

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

@Serializable
private data class PdfReaderFixture(
    val pageCount: Int,
    val bookmarks: List<Bookmark>,
    val seeks: List<Seek>,
    val manual: ReaderPdfPreferences,
    val rotations: List<Rotation>,
    val doubleTaps: List<DoubleTap>,
    val paper: List<Paper>,
    val strip: Strip,
    val text: Text,
) {
    @Serializable data class Bookmark(val href: String, val position: Int?, val id: String?)
    @Serializable data class Seek(val progress: Double, val pageIndex: Int)
    @Serializable data class Text(val anchor: ReaderTextAnchor, val invalidRects: List<JsonArray>)
    @Serializable data class Paper(val rgb: List<Int>, val warm: List<Int>, val dark: List<Int>, val mono: List<Int>)
    @Serializable data class Strip(
        val viewport: Double, val heights: List<Double>, val tops: List<Double>, val maxScroll: Double,
        val positions: List<List<Int>>,
    )
    @Serializable data class Rotation(val rotation: Int, val box: List<Double>)
    @Serializable data class DoubleTap(
        val content: List<Double>,
        val viewport: List<Double>,
        val current: ReaderPdfPreferences,
        val previous: ReaderPdfPreferences?,
        val target: ReaderPdfPreferences,
    )
}

class ReaderPdfFixtureTest {
    private val data by lazy {
        val path = Path.of(System.getProperty("readerPdfFixturePath"))
        Json.decodeFromString<PdfReaderFixture>(Files.readString(path))
    }

    @Test
    fun multilineAnchorSurvivesRoundTripButNotAnEditionChangeOrAnInvalidRectangle() {
        val sample = data.text
        val anchor = sample.anchor
        val page = ReaderPdfTextPage(1, listOf(
            ReaderPdfGlyph("前言", null),
            ReaderPdfGlyph("潮", ReaderPdfBox(.12, .18, .22, .23)),
            ReaderPdfGlyph("水", ReaderPdfBox(.22, .18, .31, .23)),
            ReaderPdfGlyph("\n", null),
            ReaderPdfGlyph("退", ReaderPdfBox(.12, .25, .21, .30)),
            ReaderPdfGlyph("去", ReaderPdfBox(.21, .25, .29, .30)),
        ))
        val passage = page.select(ReaderPdfPoint(.26, .28), ReaderPdfPoint(.14, .2))!!
        val edition = ReaderMarks.edition("asset-1", 98765, 123456)
        assertEquals(anchor, pdfTextAnchor(edition, page.pageIndex, passage))
        assertEquals(passage.boxes, pdfTextBoxes(anchor, edition, data.pageCount, passage.quote))
        assertEquals(emptyList(), pdfTextBoxes(anchor, edition, data.pageCount, "另一段文字"))
        assertEquals(emptyList(), pdfTextBoxes(anchor, edition + "0", data.pageCount, passage.quote))
        assertEquals(emptyList(), pdfTextBoxes(anchor.copy(spine = 0), edition, data.pageCount, passage.quote))
        assertEquals(emptyList(), pdfTextBoxes(anchor, edition, 1, passage.quote))
        for (invalid in sample.invalidRects) {
            val locations = anchor.locator.getValue("locations").jsonObject
            val locator = JsonObject(anchor.locator + ("locations" to JsonObject(locations + ("pdfRects" to invalid))))
            assertEquals(emptyList(), pdfTextBoxes(anchor.copy(locator = locator), edition, data.pageCount, passage.quote))
        }
    }

    @Test
    fun paperTintsScansAndTextButPreservesSaturatedIllustrations() {
        fun argb(rgb: List<Int>) = rgb.fold(255) { value, component -> (value shl 8) or component }
        for ((paper, colors) in listOf(
            ReaderPdfPaper.Original to true, ReaderPdfPaper.Warm to true,
            ReaderPdfPaper.Dark to true, ReaderPdfPaper.Dark to false,
        )) {
            val pixels = data.paper.map { argb(it.rgb) }.toIntArray()
            applyPdfPaperArgb(pixels, paper, colors)
            assertEquals(data.paper.map {
                argb(when {
                    paper == ReaderPdfPaper.Original -> it.rgb
                    paper == ReaderPdfPaper.Warm -> it.warm
                    colors -> it.dark
                    else -> it.mono
                })
            }, pixels.toList())
        }
    }

    @Test
    fun shortCoverAndColophonReachTheCenterOnBothEngines() {
        val sample = data.strip
        val strip = ReaderPdfStrip(sample.heights.size, sample.viewport,
            ReaderNavigationPolicy.PDF_PAGE_GAP.toDouble(), sample.viewport)
        sample.heights.forEachIndexed(strip::setHeight)
        assertEquals(sample.tops, sample.heights.indices.map(strip::top))
        assertEquals(sample.maxScroll, strip.totalHeight - sample.viewport)
        for ((offset, page) in sample.positions) {
            assertEquals(page - 1, strip.anchor(offset.toDouble(), sample.viewport).pageIndex, "at $offset")
        }
    }

    @Test
    fun matchesWebOnLocatorIdentityPageRoundingAndManualRotation() {
        data.bookmarks.forEach {
            val page = pdfLocatorPage(it.href, it.position, data.pageCount)
            assertEquals(it.id, page?.let(::pdfBookmarkId), it.toString())
        }
        data.seeks.forEach {
            assertEquals(it.pageIndex, pdfPageAtProgress(it.progress, data.pageCount))
            assertEquals(0, pdfPageAtProgress(it.progress, 1))
        }
        data.rotations.forEach {
            val preferences = data.manual.copy(rotation = it.rotation, cropMargins = ReaderPdfCropMargins.Manual)
            val box = pdfCropBox(preferences, null)
            listOf(box.left, box.top, box.right, box.bottom).forEachIndexed { i, actual ->
                assertEquals(it.box[i], actual, 1e-9)
            }
        }
        data.doubleTaps.forEach {
            val current = it.current.copy(rotation = 270, cropMargins = ReaderPdfCropMargins.Manual, cropLeft = 12)
            val target = pdfDoubleTapPreferences(
                current, it.previous, it.content[0], it.content[1], it.viewport[0], it.viewport[1],
            )
            assertEquals(current.copy(fit = it.target.fit, zoom = it.target.zoom), target, it.toString())
        }
    }
}
