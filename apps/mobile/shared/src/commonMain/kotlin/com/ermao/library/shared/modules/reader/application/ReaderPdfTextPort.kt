package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.reader.domain.ReaderPdfTextPage

/** Optional text layer for a page of the same authorized physical edition as the rendered bytes. */
fun interface ReaderPdfTextPort {
    suspend fun page(
        resourceId: String,
        assetId: String,
        byteCount: Long,
        modifiedAtMillis: Long,
        pageIndex: Int,
    ): ReaderPdfTextPage
}
