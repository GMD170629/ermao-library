package com.ermao.library.features.reader.infrastructure

import com.ermao.library.archive.infrastructure.ArchiveCore
import com.ermao.library.archive.infrastructure.ArchiveCoreException
import com.ermao.library.archive.infrastructure.ArchiveCorePage
import com.ermao.library.shared.modules.reader.ComicArchiveOrder
import com.ermao.library.shared.modules.reader.ReaderError
import com.ermao.library.shared.modules.reader.readerErrorCodeForFailure
import com.ermao.library.shared.modules.reader.readerSafetyComicArchiveDetectorFailure
import com.ermao.library.shared.modules.reader.ReaderComicPage
import com.ermao.library.shared.modules.reader.readerSafetyComicExpandedMaxBytes
import com.ermao.library.shared.modules.reader.readerSafetyComicPageMaxBytes
import com.ermao.library.shared.modules.reader.readerSafetyComicPageMaxCount
import com.ermao.library.shared.modules.reader.readerSafetyComicPageMimeType
import java.io.File
import java.util.Locale
import org.readium.r2.shared.publication.Layout
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.LocalizedString
import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.publication.Metadata
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.ReadingProgression
import org.readium.r2.shared.publication.services.PerResourcePositionsService
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.data.ReadError
import org.readium.r2.shared.util.mediatype.MediaType
import org.readium.r2.shared.util.resource.Resource

/** Opens original ZIP/RAR/7z comics through the bounded native archive core. */
internal class CbzReadiumPublicationFactory {
    data class Index(val pages: List<ReaderComicPage>, val readingDirection: String?)

    fun index(
        file: File,
        pageHints: List<ReaderComicPage> = emptyList(),
        readDirection: Boolean = true,
        password: String? = null,
    ): Index = openArchive(file, password).use { archive ->
        val order = ComicArchiveOrder(archive.pages.map { it.path })
        val direction = order.comicInfoIndex?.takeIf { readDirection }?.let { index ->
            try {
                order.readingDirection(archive.readPage(index).decodeToString())
            } catch (error: ArchiveCoreException) {
                java.util.logging.Logger.getLogger("MobileReader").log(
                    java.util.logging.Level.WARNING, "Could not read the optional ComicInfo declaration", error,
                )
                null
            }
        }
        Index(indexPages(archive, order, pageHints), direction)
    }

    fun open(file: File, title: String, pageHints: List<ReaderComicPage>, password: String? = null): Publication {
        val archive = openArchive(file, password)
        try {
            val order = ComicArchiveOrder(archive.pages.map { it.path })
            val localPages = indexPages(archive, order, pageHints)
            val resources = localPages.associate { page ->
                val source = archive.pages[order.pageIndices[page.pageIndex]]
                requireNotNull(Url(page.resourceHref)) to ArchivePageResource(archive, source)
            }
            val readingOrder = localPages.mapIndexed { index, page ->
                Link(
                    href = requireNotNull(Url(page.resourceHref)),
                    mediaType = requireNotNull(MediaType(page.mediaType)),
                    title = page.title,
                    rels = if (index == 0) setOf("cover") else emptySet(),
                )
            }
            return Publication(
                manifest = Manifest(
                    metadata = Metadata(
                        identifier = "urn:shuku:comic:${file.nameWithoutExtension}",
                        type = "https://schema.org/ComicStory",
                        conformsTo = setOf(Publication.Profile.DIVINA),
                        localizedTitle = LocalizedString(title),
                        readingProgression = ReadingProgression.LTR,
                        layout = Layout.FIXED,
                    ),
                    readingOrder = readingOrder,
                    tableOfContents = readingOrder,
                ),
                container = ArchivePageContainer(archive, resources),
                servicesBuilder = Publication.ServicesBuilder(
                    positions = PerResourcePositionsService.createFactory(
                        fallbackMediaType = requireNotNull(MediaType("image/*")),
                    ),
                ),
            )
        } catch (error: Throwable) {
            archive.close()
            throw error
        }
    }

    private fun indexPages(
        archive: ArchiveCore,
        order: ComicArchiveOrder,
        pageHints: List<ReaderComicPage>,
    ): List<ReaderComicPage> = order.pageIndices.mapIndexed { index, sourceIndex ->
        val page = archive.pages[sourceIndex]
        val extension = page.path.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase(Locale.ROOT)
            .takeIf(String::isNotEmpty)
            ?.let { ".$it" }
        // The extension only supplies an adapter hint.  The actual image decoder owns
        // capability; unfamiliar metadata must still reach it as a generic image.
        val mediaType = extension?.let(::readerSafetyComicPageMimeType) ?: "image/*"
        ReaderComicPage(
            pageIndex = index,
            resourceHref = "pages/$index",
            mediaType = mediaType,
            title = ComicArchiveOrder.pageTitle(page.path, pageHints.getOrNull(index)?.title),
        )
    }

    private fun openArchive(file: File, password: String?): ArchiveCore = try {
        ArchiveCore.open(
            file = file,
            maximumEntries = readerSafetyComicPageMaxCount().toInt(),
            maximumPageBytes = readerSafetyComicPageMaxBytes(),
            maximumExpandedBytes = readerSafetyComicExpandedMaxBytes(),
            password = password,
        )
    } catch (error: ArchiveCoreException) {
        val failure = readerSafetyComicArchiveDetectorFailure(error.stableCode)
        throw ReaderOpenFailure(
            ReaderError(
                code = readerErrorCodeForFailure(failure?.errorCode ?: error.stableCode, recoverable = false),
                safeContext = failure?.let {
                    mapOf("ruleId" to it.ruleId, "errorCode" to it.errorCode)
                }.orEmpty(),
            ),
            cause = error,
        )
    }
}

private class ArchivePageResource(
    private val archive: ArchiveCore,
    private val page: ArchiveCorePage,
) : Resource {
    override val sourceUrl: AbsoluteUrl? = null

    override suspend fun properties(): Try<Resource.Properties, ReadError> = Try.success(Resource.Properties())

    override suspend fun length(): Try<Long, ReadError> = Try.success(page.sizeBytes)

    override suspend fun read(range: LongRange?): Try<ByteArray, ReadError> = try {
        val bytes = archive.readPage(page.index)
        val start = (range?.first ?: 0L).coerceAtLeast(0L)
        if (range == null) {
            Try.success(bytes)
        } else if (range.isEmpty() || start >= bytes.size) {
            Try.success(byteArrayOf())
        } else {
            val endExclusive = range.last.coerceAtMost(bytes.lastIndex.toLong()) + 1L
            Try.success(bytes.copyOfRange(start.toInt(), endExclusive.toInt()))
        }
    } catch (error: OutOfMemoryError) {
        Try.failure(ReadError.OutOfMemory(error))
    } catch (error: Exception) {
        Try.failure(ReadError.Decoding(error))
    }

    override fun close() = Unit
}

private class ArchivePageContainer(
    private val archive: ArchiveCore,
    private val resources: Map<Url, Resource>,
) : Container<Resource> {
    override val sourceUrl: AbsoluteUrl? = null
    override val entries: Set<Url> = resources.keys
    override fun get(url: Url): Resource? = resources[url]

    override fun close() {
        resources.values.forEach(Resource::close)
        archive.close()
    }
}

/** Compatibility helper for persisted pre-v4 comic href diagnostics. */
internal fun encodeComicArchiveEntryHref(name: String): String = buildString {
    name.encodeToByteArray().forEach { byte ->
        val value = byte.toInt() and 0xFF
        val character = value.toChar()
        if ((character.isLetterOrDigit() && value < 128) || character in "-._~/") {
            append(character)
        } else {
            append('%')
            append(value.toString(16).uppercase(Locale.ROOT).padStart(2, '0'))
        }
    }
}
