package com.ermao.library.shared.modules.audio.application

import com.ermao.library.shared.modules.audio.domain.AudioAsset
import com.ermao.library.shared.modules.audio.domain.AudioPublication
import com.ermao.library.shared.modules.audio.domain.AudioResource
import com.ermao.library.shared.modules.downloads.DownloadDescriptor
import com.ermao.library.shared.modules.reader.ReaderSourceFormat
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace

/** Builds the shared identity projection for a platform-verified completed local artifact. */
class LocalAudioPublicationFactory {
    fun create(
        namespace: ReaderSyncNamespace,
        bookId: String,
        bookTitle: String,
        author: String?,
        resourceId: String,
        resourceTitle: String,
        assetId: String,
        sourceApiPath: String,
        mimeType: String,
        sizeBytes: Long,
        durationMillis: Long,
    ): AudioPublication {
        val track = AudioAsset(assetId, resourceId, resourceTitle, sourceApiPath, mimeType, sizeBytes,
            durationMillis.coerceAtLeast(0), null, null, 0, null)
        return publication(namespace, bookId, bookTitle, author, resourceTitle, listOf(track))
    }

    fun fromDownload(namespace: ReaderSyncNamespace, descriptor: DownloadDescriptor, durationMillis: Long): AudioPublication {
        val resourceId = descriptor.identity.resourceId
        val members = descriptor.bundleMembers
        val tracks = members.map { member ->
            AudioAsset(
                assetId = member.assetId, resourceId = resourceId,
                title = member.trackTitle?.takeIf { it.isNotBlank() } ?: descriptor.resourceTitle,
                apiPath = member.source.apiPath, mimeType = member.source.mimeType, sizeBytes = member.source.totalBytes,
                durationMillis = member.durationMillis ?: durationMillis.coerceAtLeast(0).takeIf { members.size == 1 },
                discNumber = null, trackNumber = null, sortOrder = member.sequenceIndex, codec = null,
            )
        }
        return publication(namespace, descriptor.identity.bookId, descriptor.bookTitle, descriptor.bookAuthor,
            descriptor.resourceTitle, tracks)
    }

    private fun publication(
        namespace: ReaderSyncNamespace, bookId: String, bookTitle: String, author: String?,
        resourceTitle: String, tracks: List<AudioAsset>,
    ): AudioPublication {
        val resource = AudioResource(
            resourceId = tracks.first().resourceId, title = resourceTitle,
            sourceFormat = if (tracks.size > 1) ReaderSourceFormat.AudiobookDir else ReaderSourceFormat.Audio,
            sortOrder = 0,
            durationMillis = if (tracks.all { it.durationMillis != null }) tracks.sumOf { it.durationMillis!! } else null,
            trackCount = tracks.size, chapterCount = 0,
        )
        return AudioPublication(namespace, bookId, bookTitle, author, null, resource, listOf(resource), tracks, emptyList())
    }
}
