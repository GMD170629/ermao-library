package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.reader.domain.ReaderComicImageVariant
import com.ermao.library.shared.modules.reader.domain.RemoteComicReaderSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One remote publication. Readium, the current-page overlay and export share the same bytes.
 * A fallback original satisfies a saver request, but an explicit original never changes the
 * requested quality of any neighbour. Leaving the presentation releases the overlay bytes.
 */
class ComicPageDelivery(private val upstream: ComicPageServerPort) : ComicPageServerPort {
    private class Slot {
        val lock = Mutex()
        val original = MutableStateFlow<ComicPageReadResult.Content?>(null)
        val fallback = MutableStateFlow(false)
    }
    private val window = MutableStateFlow<Map<Int, Slot>>(emptyMap())

    fun present(indices: List<Int>) {
        window.update { old ->
            if (indices.size == old.size && indices.all(old::containsKey)) old
            else indices.associateWith { old[it] ?: Slot() }
        }
    }

    fun hasOriginal(index: Int): Boolean = window.value[index]?.original?.value != null

    fun wasFallback(index: Int): Boolean = window.value[index]?.fallback?.value == true

    override suspend fun preview(source: RemoteComicReaderSource, pageIndex: Int): ByteArray? =
        upstream.preview(source, pageIndex)

    override suspend fun read(
        source: RemoteComicReaderSource, pageIndex: Int, variant: ReaderComicImageVariant,
    ): ComicPageReadResult {
        val slot = window.value[pageIndex] ?: return upstream.read(source, pageIndex, variant)
        return slot.lock.withLock {
            if (variant == ReaderComicImageVariant.Original || slot.fallback.value) {
                slot.original.value?.let { return@withLock it }
            }
            val result = upstream.read(source, pageIndex, variant)
            if (result is ComicPageReadResult.Content && result.actualVariant == ReaderComicImageVariant.Original) {
                slot.original.value = result
                slot.fallback.value = variant == ReaderComicImageVariant.DataSaver
            }
            result
        }
    }
}

/**
 * One speculative cover, scoped to the current reading session. The normal launch still
 * selects and authorizes the source. Only an explicit forward turn can use this handoff.
 */
class ComicVolumeOpening(
    val request: ReaderBootstrapRequest,
    private val bookId: String,
    val variant: ReaderComicImageVariant,
) {
    private val lock = Mutex()
    private var manifest: ReaderBootstrapResult.Content? = null
    private var cover: ComicPageReadResult.Content? = null
    private var revision: String? = null

    @Throws(Exception::class)
    suspend fun prepare(gateway: ReaderBootstrapGateway, server: ComicPageServerPort) = lock.withLock {
        val result = gateway.load(request) as? ReaderBootstrapResult.Content ?: return@withLock
        if (result.value.book.bookId != bookId || result.value.resource.resourceId != request.resourceId) return@withLock
        val publication = BootstrapReaderPublication(gateway).resolve(request, result.value)
            as? ReaderPublicationBootstrapResult.Content ?: return@withLock
        val source = publication.source as? RemoteComicReaderSource ?: return@withLock
        val first = source.pages.firstOrNull() ?: return@withLock
        manifest = result
        revision = source.revision
        cover = server.read(source, first.pageIndex, variant) as? ComicPageReadResult.Content
    }

    fun bootstrapGateway(fallback: ReaderBootstrapGateway): ReaderBootstrapGateway = ReaderBootstrapGateway { target ->
        val prepared = if (target != request) null else lock.withLock { manifest.also { manifest = null } }
        prepared ?: fallback.load(target)
    }

    fun pageServer(fallback: ComicPageServerPort): ComicPageServerPort = object : ComicPageServerPort by fallback {
        override suspend fun read(
            source: RemoteComicReaderSource, pageIndex: Int, variant: ReaderComicImageVariant,
        ): ComicPageReadResult {
            val first = lock.withLock {
                if (source.resourceId != request.resourceId || source.bookId != bookId || source.namespace != request.namespace ||
                    source.revision != revision || source.comicPassword != null || variant != this@ComicVolumeOpening.variant ||
                    cover?.pageIndex != pageIndex) return@withLock null
                cover.also { cover = null }
            }
            return first ?: fallback.read(source, pageIndex, variant)
        }
    }
}
