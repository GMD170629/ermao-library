@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.ermao.library.features.reader.infrastructure

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.publication.PublicationServicesHolder
import org.readium.r2.shared.publication.html.cssSelector
import org.readium.r2.shared.publication.services.content.Content
import org.readium.r2.shared.publication.services.content.iterators.ResourceContentIteratorFactory
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.mediatype.MediaType
import org.readium.r2.shared.util.resource.Resource

/**
 * Only for renderTxtXhtml's generated h1/p blocks. Their IDs are unique by construction.
 * Avoid jsoup's document-wide uniqueness search for every paragraph in a long chapter.
 * Use the final protected resource, and materialize text only for the requested block.
 */
internal object TxtBlockIteratorFactory : ResourceContentIteratorFactory {
    override suspend fun create(
        manifest: Manifest,
        servicesHolder: PublicationServicesHolder,
        readingOrderIndex: Int,
        resource: Resource,
        mediaType: MediaType,
        locator: Locator,
    ): Content.Iterator = withContext(Dispatchers.Default) {
        val bytes = try {
            resource.read().getOrElse { throw java.io.IOException("TXT resource unavailable") }
        } finally {
            resource.close()
        }
        val document = Jsoup.parse(bytes.decodeToString())
        val blocks = document.body().children()
        val start = when {
            locator.locations.progression == 1.0 -> blocks.size
            else -> locator.locations.cssSelector?.let { selector ->
                val target = document.selectFirst(selector)
                checkNotNull(target) { "TXT block unavailable" }
                target.elementSiblingIndex()
            } ?: 0
        }
        BlockIterator(blocks, locator, start)
    }

    private class BlockIterator(
        private val blocks: List<Element>,
        private val resource: Locator,
        private val start: Int,
    ) : Content.Iterator {
        private var index: Int? = null

        override suspend fun hasNext() = (index?.plus(1) ?: start) < blocks.size
        override suspend fun hasPrevious() = (index ?: start) > 0
        override fun next() = element(index?.plus(1) ?: start)
        override fun previous() = element((index ?: start) - 1)

        private fun element(at: Int): Content.TextElement {
            val block = blocks[at]
            index = at
            val text = block.text()
            val locator = resource.copy(
                locations = Locator.Locations(
                    progression = at.toDouble() / blocks.size,
                    otherLocations = mapOf("cssSelector" to "#${block.id()}"),
                ),
                text = Locator.Text(highlight = text),
            )
            return Content.TextElement(
                locator = locator,
                role = if (block.normalName() == "h1") Content.TextElement.Role.Heading(1)
                    else Content.TextElement.Role.Body,
                segments = listOf(Content.TextElement.Segment(locator, text, emptyList())),
            )
        }
    }
}
