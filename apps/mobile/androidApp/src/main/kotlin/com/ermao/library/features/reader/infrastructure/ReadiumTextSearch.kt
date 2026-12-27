@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.ermao.library.features.reader.infrastructure

import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.data.ReadError
import org.readium.r2.shared.util.data.decodeString
import org.readium.r2.shared.util.flatMap
import org.readium.r2.shared.util.mediatype.MediaType
import org.readium.r2.shared.util.resource.Resource
import org.readium.r2.shared.util.resource.content.ResourceContentExtractor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.search.SearchIterator
import org.readium.r2.shared.publication.services.search.SearchService
import org.readium.r2.shared.publication.services.search.StringSearchService

/** Readium's ICU algorithm ties case and accent sensitivity together. Match independently
 * and map normalized hits back to the publication's original UTF-16 coordinates. */
internal object ReaderLiteralSearch : StringSearchService.Algorithm {
    override val options = SearchService.Options(caseSensitive = false, diacriticSensitive = false, exact = false)
    private val accents = Regex("\\p{M}+")
    private val clusters = Regex("\\P{M}\\p{M}*|\\p{M}+")

    override suspend fun findRanges(
        query: String, options: SearchService.Options, text: String, locale: Locale,
    ): List<IntRange> {
        fun fold(source: String): String {
            val normalized = if (options.exact == true || options.diacriticSensitive == true) {
                Normalizer.normalize(source, Normalizer.Form.NFC)
            } else {
                Normalizer.normalize(source, Normalizer.Form.NFD).replace(accents, "")
            }
            return if (options.caseSensitive == true) normalized else normalized.lowercase(Locale.ROOT)
        }
        val keyword = fold(query.trim())
        if (keyword.isEmpty()) return emptyList()
        val target = fold(text)
        val offsets = if (target.length == text.length) null else IntArray(target.length + 1).also { map ->
            var offset = 0
            for (part in clusters.findAll(text)) {
                currentCoroutineContext().ensureActive()
                repeat(fold(part.value).length) { if (offset < map.lastIndex) map[offset++] = part.range.first }
            }
            map[map.lastIndex] = text.length
        }
        val ranges = mutableListOf<IntRange>()
        var index = target.indexOf(keyword)
        while (index >= 0) {
            currentCoroutineContext().ensureActive()
            val start = offsets?.get(index) ?: index
            val end = offsets?.get(index + keyword.length) ?: (index + keyword.length)
            if (start < end) ranges += start until end
            index = target.indexOf(keyword, index + keyword.length)
        }
        return ranges
    }
}

internal class ReadiumTextSearch(private val context: Publication.Service.Context) : SearchService {
    override val options get() = ReaderLiteralSearch.options

    override suspend fun search(query: String, options: SearchService.Options?): SearchIterator {
        val index = options?.otherOptions?.get("spine")?.toIntOrNull()
        val manifest = context.manifest
        val scoped = if (index == null) context else Publication.Service.Context(
            manifest.copy(readingOrder = listOf(manifest.readingOrder[index])),
            context.container,
            context.services,
        )
        val text = ReadiumSpineText()
        val service = StringSearchService.createDefaultFactory(
            snippetLength = 48, searchAlgorithm = ReaderLiteralSearch, extractorFactory = text,
        )(scoped)
        return ReadiumSpineIterator(service.search(query, options), text)
    }
}

internal class ReadiumSpineIterator(iterator: SearchIterator, val text: ReadiumSpineText) : SearchIterator by iterator

/** StringSearchService returns a batch per reading-order item. Retain just its paragraph
 * boundaries so exact hits in repeated text stay anchored to their own paragraph. */
internal class ReadiumSpineText : ResourceContentExtractor.Factory, ResourceContentExtractor {
    private data class Block(val start: Int, val element: Element)
    private val blocks = mutableListOf<Block>()
    private val ids = mutableMapOf<String, Int>()
    private var text = ""

    override suspend fun createExtractor(resource: Resource, mediaType: MediaType): ResourceContentExtractor? =
        if (mediaType == MediaType.HTML || mediaType == MediaType.XHTML) this else null

    override suspend fun extractText(resource: Resource): Try<String, ReadError> =
        resource.read().flatMap { it.decodeString().mapFailure(ReadError::Decoding) }.map { html ->
            blocks.clear()
            ids.clear()
            val body = Jsoup.parse(html).body()
            val builder = StringBuilder()
            NodeTraversor.traverse(object : NodeVisitor {
                override fun head(node: Node, depth: Int) {
                    if (node is Element && node.id().isNotBlank()) ids[node.id()] = builder.length
                    if (node !is TextNode) return
                    var block = node.parent() ?: return
                    while (block !== body && !block.isBlock) block = block.parent() ?: return
                    if (blocks.lastOrNull()?.element !== block) {
                        if (node.isBlank) return
                        if (builder.isNotEmpty()) builder.append('\n')
                        blocks += Block(builder.length, block)
                    }
                    builder.append(node.wholeText)
                }
                override fun tail(node: Node, depth: Int) = Unit
            }, body)
            builder.toString().also { text = it }
        }

    fun start(fragment: String): Double? = ids[fragment]?.let { it.toDouble() / text.length.coerceAtLeast(1) }

    fun paragraph(locator: Locator): Locator {
        val position = ((locator.locations.progression ?: return locator) * text.length).roundToInt()
        val index = blocks.binarySearchBy(position) { it.start }.let { if (it < 0) -it - 2 else it }
        val block = blocks.getOrNull(index) ?: return locator
        val end = position + (locator.text.highlight?.length ?: return locator)
        val limit = blocks.getOrNull(index + 1)?.let { it.start - 1 } ?: text.length
        if (end > limit) return locator
        return locator.copy(
            locations = locator.locations.copy(otherLocations = mapOf("cssSelector" to block.element.cssSelector())),
            text = locator.text.copy(
                before = text.substring(maxOf(block.start, position - 48), position),
                after = text.substring(end, minOf(limit, end + 48)),
            ),
        )
    }
}
