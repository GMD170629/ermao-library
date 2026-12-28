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
