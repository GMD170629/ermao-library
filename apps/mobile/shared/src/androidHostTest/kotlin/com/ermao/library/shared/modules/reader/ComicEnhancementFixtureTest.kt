package com.ermao.library.shared.modules.reader

import com.ermao.library.shared.modules.reader.domain.ComicImageTreatment
import com.ermao.library.shared.modules.reader.domain.ComicTapZones
import com.ermao.library.shared.modules.reader.domain.ComicPresentationInput
import com.ermao.library.shared.modules.reader.domain.ComicViewport
import com.ermao.library.shared.modules.reader.domain.comicPresentationPlan
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class ComicEnhancementFixtureTest {
    @Serializable
    private data class Tap(
        val x: Double, val y: Double, val layout: String, val zones: String,
        val rtl: Boolean, val vertical: Boolean, val action: String,
    )
    @Serializable private data class Area(val fragment: String, val rect: List<Double>?)
    @Serializable private data class Panels(
        val ink: List<List<Int>>, val rtl: Boolean, val background: Int, val expected: List<List<Int>>,
    )

    @Serializable private data class Page(val href: String, val position: Int, val index: Int)
    @Serializable private data class Chapter(val href: String, val progression: Double, val index: Int)
    @Serializable private data class ImageBook(
        val readingOrder: List<String>, val pages: List<Page>, val chapters: List<Chapter>,
    )

    @Test
    fun imageBooksUseSpineLinksAndPhysicalPositionsAcrossLayouts() {
        val path = Path.of(System.getProperty("readerComicSemanticsFixturePath"))
            .resolveSibling("comic-image-books-v1.json")
        val sample = Json.decodeFromString<ImageBook>(Files.readString(path))
        val index = ComicPageIndex(sample.readingOrder)
        for (page in sample.pages) {
            val ref = index.resolve(page.href, page.position)
            assertEquals(page.index, ref?.pageIndex)
            assertEquals("comic:position:${sample.readingOrder[page.index]}:${page.index}", ref?.bookmarkId)
        }
        for (chapter in sample.chapters) {
            val ref = index.resolveChapter(chapter.href, chapter.progression)
            assertEquals(chapter.index, ref?.pageIndex)
            assertEquals(ref, index.resolveChapter(chapter.href, index.chapterProgression(chapter.index)))
        }
        assertEquals(false, ImageBookChapter.hasText(" \u00a0\u200b\ufeff\n"))
        assertEquals(true, ImageBookChapter.hasText(" ...文字"))
        assertEquals("chapterProgression", ImageBookChapter.progressionKey)
        assertEquals(0.75, ImageBookChapter.savedProgression(0.75))
        assertEquals(0.0, ImageBookChapter.savedProgression(Double.NaN))
        assertEquals(0.0, ImageBookChapter.savedProgression(1.2))
    }

    @Test
    fun childArchivesKeepTheirStartPageAndOuterComicInfoTakesPriority() {
        val paths = listOf("2.cbz!/2.png", "2.cbz!/10.png", "10.cb7!/1.cbz!/01.png", "10.cb7!/1.cbz!/02.png", "05.png")
        val groups = ComicArchiveOrder.sections(paths)
        assertEquals(listOf("2.cbz", "10.cb7 › 1.cbz"), groups.map { it.name })
        assertEquals(listOf(0, 2), groups.map { it.firstPage })
        val order = ComicArchiveOrder(listOf("2.cbz!/ComicInfo.xml", "2.cbz!/1.png", "ComicInfo.xml"))
        assertEquals(2, order.comicInfoIndex)
    }

    @Test
    fun panelGuttersAndReadingOrderMatchWeb() {
        val path = Path.of(System.getProperty("readerComicSemanticsFixturePath")).resolveSibling("comic-panels-v1.json")
        Json.decodeFromString<List<Panels>>(Files.readString(path)).forEach { sample ->
            val gray = ByteArray(10_000) { sample.background.toByte() }
            sample.ink.forEach { (left, top, right, bottom) ->
                for (y in top until bottom) gray.fill(100, y * 100 + left, y * 100 + right)
            }
            val expected = sample.expected.map { (x, y, r, b) -> ComicPageRegion(x / 100.0, y / 100.0, r / 100.0, b / 100.0) }
            assertEquals(expected, ComicPageRegion.panels(gray, 100, 100, sample.rtl))
        }
    }

    @Serializable private data class Samples(val taps: List<Tap>, val areas: List<Area>)

    @Test
    fun tapsAndAreaBookmarksFollowWebExamples() {
        val path = Path.of(System.getProperty("readerComicSemanticsFixturePath"))
            .resolveSibling("comic-enhancements-v1.json")
        val cases = Json.decodeFromString<Samples>(Files.readString(path))
        cases.taps.forEach {
            assertEquals(it.action, ComicTapZones.action(it.x, it.y, it.layout, it.zones, it.rtl, it.vertical), it.toString())
        }
        cases.areas.forEach { sample ->
            val region = ComicPageRegion.fromFragments(listOf("other", sample.fragment))
            val expected = sample.rect?.let { ComicPageRegion(it[0], it[1], it[2], it[3]) }
            assertEquals(expected, region)
            if (region != null) {
                assertEquals(expected, ComicPageRegion.fromFragments(listOf(region.fragment())))
                assertEquals(expected, ComicPageRegion.selection(region.right, region.bottom, region.left, region.top))
            }
        }
        assertNull(ComicPageRegion.selection(0.2, 0.1, 0.2, 0.8))
    }

    @Test
    fun stripMarginsAndGapsAreIndependentFromSpreadAndToneControls() {
        val prefs = ReaderComicPreferences(stripInset = 24, stripGap = 18, brightness = 80, contrast = 125, whiteBalance = true)
        val input = ComicPresentationInput(4, prefs, viewport = ComicViewport(401, 840, false))
        val paged = comicPresentationPlan(input)
        assertEquals(401, paged.effectivePageWidth)
        assertEquals(0, paged.pageGap)
        val strip = comicPresentationPlan(input.copy(preferences = prefs.copy(flow = ReaderReadingMode.ContinuousScroll)))
        assertEquals(353, strip.effectivePageWidth)
        assertEquals(18, strip.pageGap)
        val treatment = ComicImageTreatment(prefs)
        assertEquals(1.16, treatment.blue, 1e-8)
        assertEquals(-0.125, treatment.offset)
        for (lines in listOf(false, true)) assertEquals(ComicImageTreatment.divisor(lines), ComicImageTreatment.kernel(lines).sum())
    }
}
