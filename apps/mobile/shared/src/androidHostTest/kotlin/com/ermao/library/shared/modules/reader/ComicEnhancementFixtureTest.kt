package com.ermao.library.shared.modules.reader

import com.ermao.library.shared.modules.reader.domain.ComicImageTreatment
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
    @Serializable private data class Volume(val id: String, val title: String, val resourceIndex: Double?, val sortOrder: Int)
    @Serializable private data class Series(
        val entries: List<Volume>, val order: List<String>, val detailPages: List<List<String>>, val detailOrder: List<String>,
    )

    @Test
    fun crossVolumeOrderAndExplicitEdges() {
        val fixture = Path.of(System.getProperty("readerComicSemanticsFixturePath"))
            .resolveSibling("reader-volume-order-v1.json")
        val series = Json.decodeFromString<Series>(Files.readString(fixture))
        val resources = series.entries.map {
            ReaderBootstrapResource(it.id, it.title, "book", ReaderSourceFormat.Cbz, sortOrder = it.sortOrder, resourceIndex = it.resourceIndex)
        }
        val namespace = com.ermao.library.shared.modules.downloads.DownloadNamespace("server", "reader", 1)
        for ((index, id) in series.order.withIndex()) {
            val volumes = ComicVolumeNavigation(namespace, "book", id, resources, emptyList())
            assertEquals(series.order, volumes.ordered.map { it.resourceId })
            assertEquals(series.order.getOrNull(index - 1), volumes.previous?.resourceId)
            assertEquals(series.order.getOrNull(index + 1), volumes.next?.resourceId)
            assertEquals(series.order.drop(index + 1), volumes.downloadable.map { it.resourceId })
        }
        val detail = com.ermao.library.shared.modules.library.BookContentReadingOrder
        val sameAccount = namespace.copy(userId = "detail")
        series.detailPages.forEachIndexed { page, ids ->
            detail.remember("server", "detail", 1, "book", null, "name-desc", page + 1, 3, ids)
        }
        val shown = ComicVolumeNavigation(sameAccount, "book", "two", resources, emptyList())
        assertEquals(series.detailOrder, shown.ordered.map { it.resourceId })
        assertEquals(series.order, ComicVolumeNavigation(namespace, "book", "two", resources, emptyList()).ordered.map { it.resourceId })
        assertEquals(ReaderPageTurnDirection.Next, ReaderVolumeSwipe.direction(-60.0, 2.0, 500.0, false))
        assertEquals(ReaderPageTurnDirection.Previous, ReaderVolumeSwipe.direction(-60.0, 2.0, 500.0, true))
        assertEquals(null, ReaderVolumeSwipe.direction(-60.0, 70.0, 500.0, true))
        for (end in listOf(false, true)) {
            val target = ReaderNavigationTargetVolumeEdge(end)
            assertEquals<ReaderNavigationTarget?>(target, decodeReaderLaunchTarget(encodeReaderLaunchTarget(target)))
        }
    }

    @Serializable
    private data class Tap(
        val x: Double, val y: Double, val layout: String, val zones: String,
        val rtl: Boolean, val vertical: Boolean, val action: String,
    )
    @Serializable private data class Area(val fragment: String, val rect: List<Double>?)
    @Serializable private data class Panels(
        val ink: List<List<Int>>, val rtl: Boolean, val background: Int, val expected: List<List<Int>>,
        val size: Int = 100, val spreadRtl: Boolean? = null,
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
    fun panelGuttersAndReadingOrderMatchFixtures() {
        val path = Path.of(System.getProperty("readerComicSemanticsFixturePath")).resolveSibling("comic-panels-v1.json")
        Json.decodeFromString<List<Panels>>(Files.readString(path)).forEach { sample ->
            val size = sample.size
            val gray = ByteArray(size * size) { sample.background.toByte() }
            sample.ink.forEach { (left, top, right, bottom) ->
                for (y in top until bottom) gray.fill(100, y * size + left, y * size + right)
            }
            val extent = size.toDouble()
            val expected = sample.expected.map { (x, y, r, b) ->
                ComicPageRegion(x / extent, y / extent, r / extent, b / extent)
            }
            assertEquals(expected, ComicPageRegion.panels(gray, size, size, sample.rtl, sample.spreadRtl))
        }
    }

    @Serializable private data class Samples(val taps: List<Tap>, val areas: List<Area>)

    @Test
    fun tapsAndAreaBookmarksFollowWebExamples() {
        val path = Path.of(System.getProperty("readerComicSemanticsFixturePath"))
            .resolveSibling("comic-enhancements-v1.json")
        val cases = Json.decodeFromString<Samples>(Files.readString(path))
        cases.taps.forEach {
            val bindings = ReaderBindings(ReaderMorphology.Comic, ReaderBindingProfile(preset = it.zones),
                ReaderBindingProfile(), it.layout, it.vertical, it.rtl)
            val expected = if (it.action == "controls") "menu" else it.action
            assertEquals(expected, bindings.tap(it.x, it.y), it.toString())
        }
        cases.areas.forEach { sample ->
            val region = ComicPageRegion.fromFragments(listOf("other", sample.fragment))
            val expected = sample.rect?.let { ComicPageRegion(it[0], it[1], it[2], it[3]) }
            assertEquals(expected, region)
            if (region != null) {
                assertEquals(expected, ComicPageRegion.selection(region.right, region.bottom, region.left, region.top))
            }
        }
        assertNull(ComicPageRegion.selection(0.2, 0.1, 0.2, 0.8))
    }

    @Test
    fun returningToPreviousVolumeLandsOnTheLastSliceEvenIfTheWidthArrivesLate() {
        val prefs = ReaderComicPreferences(widePageMode = ReaderComicWidePageMode.RightFirst)
        val reader = ComicReaderRuntime(ComicPresentationInput(3, prefs, currentPageIndex = 2, viewport = ComicViewport(401, 840, false)))
        reader.openAtVolumeEnd()
        val last = reader.recordWidePage(2)
        assertEquals(last.units.lastIndex, last.unitIndex)
        assertEquals("left", last.units[last.unitIndex].slice)
        reader.navigateToUnit(last.unitIndex - 1)
        val previous = reader.recordWidePage(0)
        assertEquals("right", previous.units[previous.unitIndex].slice)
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
