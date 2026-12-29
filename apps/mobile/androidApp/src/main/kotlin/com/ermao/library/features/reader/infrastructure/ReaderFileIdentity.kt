package com.ermao.library.features.reader.infrastructure

import com.ermao.library.shared.modules.downloads.DownloadDescriptor
import com.ermao.library.shared.modules.reader.ReaderMarks
import com.ermao.library.shared.modules.reader.ReaderSource
import com.ermao.library.shared.modules.reader.pdfLocalEdition
import java.security.MessageDigest

internal fun ReaderSource.pdfEditionKey(byteCount: Long, modifiedAtMillis: Long?): String =
    sha256(pdfLocalEdition(bookId, resourceId, assetId, byteCount, modifiedAtMillis))

// The local replica's filesystem time can identify a viewport, never a portable text anchor.
internal fun ReaderSource.pdfTextEdition(descriptor: DownloadDescriptor?, byteCount: Long): String? {
    val identity = descriptor?.identity ?: return null
    val modified = descriptor.source.sourceModifiedAtMillis ?: return null
    if (identity.bookId != bookId || identity.resourceId != resourceId || identity.assetId != assetId ||
        descriptor.source.totalBytes != byteCount) return null
    return ReaderMarks.edition(identity.assetId, byteCount, modified)
}

internal fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).toHexString()

private fun ByteArray.toHexString(): String = joinToString(separator = "") { byte -> "%02x".format(byte) }
