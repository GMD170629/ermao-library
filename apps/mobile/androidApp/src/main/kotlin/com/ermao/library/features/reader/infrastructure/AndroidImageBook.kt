package com.ermao.library.features.reader.infrastructure

import com.ermao.library.shared.modules.reader.ComicPageIndex
import com.ermao.library.shared.modules.reader.ImageBookChapter
import com.ermao.library.shared.modules.reader.ReaderComicPage
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.getOrElse

/** Page links reference the already opened, protected publication. No files are extracted. */
internal class AndroidImageBook private constructor(
    val publication: Publication,
    val pages: List<ReaderComicPage>,
    val images: List<Link>,
    private val chapters: List<Link>,
    val initialPage: Int,
    val initialOffset: Double,
    private val releasePublication: () -> Unit,
) {
    private var released = false

    fun release() {
        if (released) return
        released = true
        releasePublication()
    }

    fun locator(index: Int, pageIndex: ComicPageIndex): Locator? {
        val chapter = publication.locatorFromLink(chapters[index]) ?: return null
        return chapter.copy(
            mediaType = requireNotNull(images[index].mediaType),
            locations = chapter.locations.copy(
                position = index + 1, progression = 0.0,
                otherLocations = chapter.locations.otherLocations +
                    (ImageBookChapter.progressionKey to pageIndex.chapterProgression(index)),
            ),
        )
    }

    companion object {
        suspend fun inspect(
            publication: Publication,
            current: Locator?,
            release: () -> Unit,
        ): AndroidImageBook? = withContext(Dispatchers.IO) {
            val assets = publication.resources.associateBy { URI(it.url().toString()).path }
            val pages = mutableListOf<ReaderComicPage>()
            val images = mutableListOf<Link>()
            val chapters = mutableListOf<Link>()
            for (chapter in publication.readingOrder) {
                ensureActive()
                val href = chapter.url().toString()
                val resource = publication.get(chapter) ?: error("Image book chapter is missing")
                val data = try {
                    resource.read().getOrElse { error("Unable to read image book chapter") }
                } finally {
                    resource.close()
                }
                val document = Jsoup.parse(data.inputStream(), null, "")
                val body = document.body()
                body.getAllElements().filter { ImageBookChapter.ignoreElement(it.normalName()) }.forEach { it.remove() }
                if (ImageBookChapter.hasText(body.text())) return@withContext null
                for (node in body.select("img, image")) {
                    val raw = sequenceOf("src", "href", "xlink:href").map(node::attr)
                        .firstOrNull { it.isNotBlank() } ?: return@withContext null
                    val target = URI(href).resolve(raw.replace(" ", "%20")).normalize()
                    if (target.isAbsolute || target.authority != null) return@withContext null
                    val link = assets[target.path] ?: return@withContext null
                    val type = link.mediaType?.toString() ?: return@withContext null
                    if (!ImageBookChapter.isImage(type)) return@withContext null
                    pages += ReaderComicPage(pages.size, href, type)
                    chapters += chapter
                    images += link
                }
            }
            if (pages.isEmpty()) return@withContext null
            val index = ComicPageIndex(pages.map { it.resourceHref })
            val savedImage = current?.takeIf { ImageBookChapter.isImage(it.mediaType.toString()) }
            val initial = if (savedImage != null) {
                index.resolve(savedImage.href.toString(), savedImage.locations.position ?: 0)
            } else current?.let { index.resolveChapter(it.href.toString(), it.locations.progression ?: 0.0) }
            AndroidImageBook(
                publication, pages, images, chapters, initial?.pageIndex ?: 0,
                savedImage?.locations?.progression ?: 0.0, release,
            )
        }
    }
}
