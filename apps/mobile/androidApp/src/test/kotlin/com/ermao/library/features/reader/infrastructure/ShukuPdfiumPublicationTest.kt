package com.ermao.library.features.reader.infrastructure

import com.ermao.library.shared.modules.reader.LocalReaderSource
import com.ermao.library.shared.modules.reader.ReaderFormat
import com.ermao.library.shared.modules.reader.ReaderPdfPage
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.modules.reader.RemoteByteRangeReaderSource
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class ShukuPdfiumPublicationTest {
    @Test
    fun streamedAndDownloadedCopiesShareAnEditionButNotWithTheReplacement() {
        val remote = RemoteByteRangeReaderSource("doc", "PDF", "book", "asset",
            ReaderSyncNamespace("server", "account", 0), "/api/file", 1234L)
        val local = LocalReaderSource("doc", "Downloaded", ReaderFormat.Pdf, "book", "asset")
        val key = remote.pdfEditionKey(remote.expectedSizeBytes, 1000L)
        assertEquals(key, local.pdfEditionKey(1234L, 1000L))
        assertNotEquals(key, local.pdfEditionKey(1234L, 1001L))
        assertNotEquals(key, local.pdfEditionKey(1235L, 1000L))
        assertNotEquals(key, local.copy(assetId = "replacement").pdfEditionKey(1234L, 1000L))
    }

    @Test
    fun mapsCanonicalZeroBasedPagesToOneBasedReadiumPositions() {
        val positions = createCanonicalPdfPositionSpecs(
            listOf(
                ReaderPdfPage(0, "Cover"),
                ReaderPdfPage(1, "Chapter"),
                ReaderPdfPage(2, "Back"),
            ),
        )

        assertEquals(listOf(1, 2, 3), positions.map(CanonicalPdfPositionSpec::position))
        assertEquals(listOf(0.0, 0.5, 1.0), positions.map(CanonicalPdfPositionSpec::totalProgression))
    }

    @Test
    fun rejectsNonContiguousCanonicalPageIndices() {
        assertFailsWith<IllegalArgumentException> {
            createCanonicalPdfPositionSpecs(
                listOf(ReaderPdfPage(0, "First"), ReaderPdfPage(2, "Third")),
            )
        }
    }
}
