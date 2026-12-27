package com.ermao.library.features.reader.infrastructure

import com.ermao.library.features.reader.application.ReaderDirectory
import com.ermao.library.features.reader.application.ReaderFootnote
import com.ermao.library.features.reader.application.ReaderFootnoteLink
import com.ermao.library.features.reader.application.ReaderTocNode
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetReflowable
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.shared.modules.reader.ReflowReaderLocation
import com.ermao.library.shared.modules.reader.readerAllowsAuthoredUserNavigation
import org.jsoup.Jsoup
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.epub.listOfAudioClips
import org.readium.r2.shared.publication.epub.listOfIllustrations
import org.readium.r2.shared.publication.epub.listOfTables
import org.readium.r2.shared.publication.epub.listOfVideoClips
import org.readium.r2.shared.publication.epub.pageList
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.decodeString
import org.readium.r2.shared.util.flatMap
import org.readium.r2.shared.util.use

internal fun readiumDirectories(book: Publication): Map<ReaderDirectory, List<ReaderTocNode>> = buildMap {
    val spine = book.readingOrder.flatMap {
        listOf(it.href.toString().substringBefore('#'), book.url(it).toString().substringBefore('#'))
    }.toSet()
    fun directory(kind: ReaderDirectory, links: List<Link>) {
        val nodes = mutableListOf<ReaderTocNode>()
        fun append(items: List<Link>, depth: Int) {
            for (item in items) {
                val title = item.title
                val href = item.href.toString()
                if (!title.isNullOrBlank() && href.substringBefore('#') in spine) {
                    nodes += ReaderTocNode(
                        ReaderTocEntry(title, ReflowReaderLocation(resourceKey = href.substringBefore('#'), progression = 0.0),
                            id = kind.name + "-" + nodes.size, target = ReaderNavigationTargetReflowable(href)),
                        depth,
                    )
                }
                append(item.children, depth + 1)
            }
        }
        append(links, 0)
        if (nodes.isNotEmpty()) put(kind, nodes)
    }
    directory(ReaderDirectory.Pages, book.pageList)
    directory(ReaderDirectory.Illustrations, book.listOfIllustrations)
    directory(ReaderDirectory.Tables, book.listOfTables)
    directory(ReaderDirectory.Audio, book.listOfAudioClips)
    directory(ReaderDirectory.Video, book.listOfVideoClips)
}

internal fun readiumFootnote(link: Link, html: String): ReaderFootnote {
    val note = Jsoup.parseBodyFragment(html).body()
    return ReaderFootnote(note.wholeText().trim(), link.href.toString(), emptyList())
}

internal suspend fun readiumFootnoteWithLinks(book: Publication, link: Link, html: String): ReaderFootnote {
    val note = Jsoup.parseBodyFragment(html).body()
    val url = book.url(link)
    // Readium's FootnoteContext sanitizes relative hrefs into bare anchors.
    // Resolve only those from the same protected Publication. Render plain text only.
    val fragment = url.fragment
    val authored = if (fragment != null && note.selectFirst("a:not([href])") != null) {
        book.get(url.removeFragment())?.use { resource ->
            resource.read().flatMap { it.decodeString() }.getOrNull()
        }?.let { Jsoup.parse(it).getElementById(fragment) }
    } else null
    val links = (authored ?: note).select("a[href]").mapNotNull { anchor ->
        val href = Url(anchor.attr("href")) ?: return@mapNotNull null
        val destination = url.removeFragment().resolve(href)
        val resolved = destination.toString()
        if (!readerAllowsAuthoredUserNavigation(resolved)) return@mapNotNull null
        if (destination !is org.readium.r2.shared.util.AbsoluteUrl && book.readingOrder.none {
            it.href.toString().substringBefore('#') == resolved.substringBefore('#')
        }) return@mapNotNull null
        ReaderFootnoteLink(anchor.text().ifBlank { resolved }, resolved)
    }
    return ReaderFootnote(note.wholeText().trim(), link.href.toString(), links)
}
