package com.ermao.library.features.reader.infrastructure

import com.ermao.library.shared.modules.reader.PdfRangeFailure
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderSafetyFailure
import com.ermao.library.shared.modules.reader.readerSafetyPdfRangeProtocolFailure
import com.ermao.library.shared.modules.reader.readerSafetyPdfCanvasMaxDimension
import com.ermao.library.shared.modules.reader.readerSafetyPdfPageGeometryFailure
import com.ermao.library.shared.modules.reader.readerSafetyPdfPageMaxCount
import com.ermao.library.shared.modules.reader.readerSafetyPdfRenderBudgetFailure
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.readium.r2.shared.util.data.ReadError
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertEquals
import kotlin.test.fail

class AndroidPdfSafetyValidatorTest {
    @Test
    fun `page count and geometry use the generated page rule`() {
        assertSafetyFailure(readerSafetyPdfPageGeometryFailure()) {
            AndroidPdfSafetyValidator.requirePageCount((readerSafetyPdfPageMaxCount() + 1L).toInt())
        }
        assertSafetyFailure(readerSafetyPdfPageGeometryFailure()) {
            AndroidPdfSafetyValidator.requireFinitePageGeometry(Float.NaN, 1f)
        }
    }

    @Test
    fun `render dimensions use the generated render rule`() {
        assertSafetyFailure(readerSafetyPdfRenderBudgetFailure()) {
            AndroidPdfSafetyValidator.requireRenderBudget(
                (readerSafetyPdfCanvasMaxDimension() + 1L).toInt(),
                1,
            )
        }
    }

    @Test
    fun publicationRejectionsSurviveTheReadiumErrorCallback() = runBlocking {
        val geometry = assertFailsWith<ShukuPdfiumFailure> {
            AndroidPdfSafetyValidator.requireFinitePageGeometry(1f, Float.POSITIVE_INFINITY)
        }
        val failure = checkNotNull(geometry.pdfPublicationFailure())
        val error = ReadError.Decoding(failure).pdfReaderError()
        assertEquals(ReaderErrorCode.PdfPageLimit, error.code)
        assertEquals(geometry.safeContext, error.safeContext)
        assertEquals(geometry, failure.cause)

        val transport = readerSafetyPdfRangeProtocolFailure()
        val range = PdfRangeFailure(ReaderErrorCode.RangeInvalid, false, transport)
        val rejected = checkNotNull(range.pdfPublicationFailure()).readerError
        assertEquals(ReaderErrorCode.RangeInvalid, rejected.code)
        assertEquals(transport.ruleId, rejected.safeContext["ruleId"])
    }

    @Test
    fun resourceFailuresRemainLocalAndCancelledRequestsCannotRejectTheBook() = runBlocking {
        val budget = assertFailsWith<ShukuPdfiumFailure> {
            AndroidPdfSafetyValidator.requireRenderBudget((readerSafetyPdfCanvasMaxDimension() + 1L).toInt(), 1)
        }
        assertNull(budget.pdfPublicationFailure())
        assertNull(ShukuPdfiumFailure(ReaderErrorCode.PageLoadFailed).pdfPublicationFailure())
        assertNull(ShukuPdfiumFailure(ReaderErrorCode.RenderFailed).pdfPublicationFailure())
        var reported = false
        launch {
            val geometry = assertFailsWith<ShukuPdfiumFailure> {
                AndroidPdfSafetyValidator.requireFinitePageGeometry(0f, 1f)
            }
            cancel()
            reported = geometry.pdfPublicationFailure() != null
        }.join()
        assertEquals(false, reported)
    }

    private fun assertSafetyFailure(expected: ReaderSafetyFailure, block: () -> Unit) {
        val failure = try {
            block()
            fail("Expected ShukuPdfiumFailure")
        } catch (error: ShukuPdfiumFailure) {
            error.safeContext
        }
        assertEquals(expected.ruleId, failure["ruleId"])
        assertEquals(expected.errorCode, failure["errorCode"])
    }
}
