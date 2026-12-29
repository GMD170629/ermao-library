package com.ermao.library.shared.modules.reader.infrastructure

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiRequest
import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.modules.reader.application.ReaderPdfTextPort
import com.ermao.library.shared.modules.reader.domain.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.domain.ReaderPdfBox
import com.ermao.library.shared.modules.reader.domain.ReaderPdfGlyph
import com.ermao.library.shared.modules.reader.domain.ReaderPdfTextPage
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

internal class KtorReaderPdfTextPort(
    private val profile: ServerProfile,
    private val createClient: (ServerProfile) -> ApiClient,
) : ReaderPdfTextPort {
    override suspend fun page(
        resourceId: String,
        assetId: String,
        byteCount: Long,
        modifiedAtMillis: Long,
        pageIndex: Int,
    ): ReaderPdfTextPage {
        require(resourceId.isNotBlank() && resourceId != "." && resourceId != ".." && assetId.isNotBlank())
        require(byteCount > 0 && pageIndex >= 0)
        val client = createClient(profile)
        try {
            val result = client.execute(ApiRequest(
                method = ApiMethod.Get,
                apiPath = "/api/reader/v5/resources/${resourceId.encodeURLPathPart()}/pdf/pages/$pageIndex/text",
                headers = mapOf("X-Asset-Version" to "$byteCount:$modifiedAtMillis"),
                queryParameters = mapOf(
                    "assetId" to listOf(assetId),
                    "maxUnits" to listOf(ReaderNavigationPolicy.PDF_TEXT_MAX_PAGE_UNITS.toString()),
                ),
                responseDeserializer = PdfTextWire.serializer(),
            ))
            currentCoroutineContext().ensureActive()
            return when (result) {
                is ApiResult.Success -> result.value.toPage(pageIndex)
                is ApiResult.Failure -> throw IllegalStateException(result.error.code, result.error.cause)
            }
        } finally {
            client.close()
        }
    }
}

@Serializable
internal data class PdfTextWire(val text: String, val boxes: List<List<Double>?>) {
    // One entry per Unicode scalar. A non-BMP character occupies two Kotlin UTF-16 offsets.
    fun toPage(pageIndex: Int): ReaderPdfTextPage {
        require(text.length <= ReaderNavigationPolicy.PDF_TEXT_MAX_PAGE_UNITS && boxes.size <= text.length)
        var index = 0
        val glyphs = boxes.map { coords ->
            val box = coords?.let {
                require(it.size == 4)
                ReaderPdfBox(it[0], it[1], it[2], it[3])
            }
            val start = index
            require(start < text.length && !text[start].isLowSurrogate())
            index++
            if (text[start].isHighSurrogate()) {
                require(text.getOrNull(index)?.isLowSurrogate() == true)
                index++
            }
            ReaderPdfGlyph(text.substring(start, index), box)
        }
        require(index == text.length)
        return ReaderPdfTextPage(pageIndex, glyphs)
    }
}
