package com.ermao.library.shared.modules.reader

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.modules.reader.infrastructure.KtorReaderPdfTextPort
import com.ermao.library.shared.modules.reader.infrastructure.PdfTextWire
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ReaderPdfTextPortTest {
    private val base = (ServerBaseUrl.parse("https://books.example") as ServerBaseUrlParseResult.Valid).baseUrl
    private val profile = ServerProfile("profile-1", "Books", base, "server-1", true, TlsMode.SystemTrust)

    @Test
    fun authorizedEditionAndPageOnlyAreRequestedAndAnEmptyPageIsDifferentFromAFailure() = runBlocking {
        val port = KtorReaderPdfTextPort(profile) {
            ApiClient(profile, HttpClient(MockEngine { request ->
                assertEquals("GET", request.method.value)
                assertEquals("98765:123456", request.headers["X-Asset-Version"])
                assertEquals("a & b", request.url.parameters["assetId"])
                assertEquals(ReaderNavigationPolicy.PDF_TEXT_MAX_PAGE_UNITS.toString(), request.url.parameters["maxUnits"])
                val headers = headersOf(HttpHeaders.ContentType, "application/json")
                when (request.url.encodedPath) {
                    "/api/reader/v5/resources/book%201/pdf/pages/1/text" ->
                        respond("""{"ok":true,"data":{"text":"📚 书","boxes":[[0.2,0.3,0.4,0.6],null,[0.6,0.3,0.7,0.6]]}}""", headers = headers)
                    "/api/reader/v5/resources/book%201/pdf/pages/2/text" ->
                        respond("""{"ok":true,"data":{"text":"","boxes":[]}}""", headers = headers)
                    else -> respond("""{"ok":false,"error":{"code":"ASSET_VERSION_CHANGED","message":"Changed"}}""",
                        HttpStatusCode.PreconditionFailed, headers)
                }
            }), Json)
        }
        val page = port.page("book 1", "a & b", 98765, 123456, 1)
        assertEquals(1, page.pageIndex)
        assertEquals(3, page.search("书", false, true).single().start)
        assertEquals("", port.page("book 1", "a & b", 98765, 123456, 2).text)
        val failure = assertFailsWith<IllegalStateException> { port.page("book 1", "a & b", 98765, 123456, 3) }
        assertEquals("ASSET_VERSION_CHANGED", failure.message)
    }

    @Test
    fun malformedPageIsRejectedRatherThanAnchoringAtBadCoordinates() {
        for (bad in listOf(
            PdfTextWire("a", emptyList()),
            PdfTextWire("😀", listOf(null, null)),
            PdfTextWire("a", listOf(listOf(0.0, .3, .5))),
            PdfTextWire("a", listOf(listOf(.5, .4, .4, .9))),
            PdfTextWire("a", listOf(listOf(0.0, .3, Double.NaN, .5))),
        )) assertFailsWith<IllegalArgumentException> { bad.toPage(0) }
    }
}
