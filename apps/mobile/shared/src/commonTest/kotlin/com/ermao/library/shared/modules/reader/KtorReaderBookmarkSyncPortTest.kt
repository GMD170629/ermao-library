package com.ermao.library.shared.modules.reader

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.modules.reader.domain.ReaderBookmarkSyncTarget
import com.ermao.library.shared.modules.reader.domain.ReaderPreferenceDelta
import com.ermao.library.shared.modules.reader.infrastructure.KtorReaderBookmarkSyncPort
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class KtorReaderBookmarkSyncPortTest {
    @Test
    fun loadMapsOpaqueBookmarkPositions() = runBlocking {
        val port = port {
            respond(
                BOOKMARKS_RESPONSE,
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }

        val result = port.load(target())

        assertTrue(result.succeeded)
        assertEquals(listOf("chapter-1.xhtml", "comic/page-3", "pdf/page-4", "asset-1"), result.bookmarks.map { it.currentHref })
        assertEquals(30.0, result.bookmarks[1].displayPercent)
        assertEquals(42_000, result.bookmarks[3].position.presentation.playback?.positionMillis)
    }

    @Test
    fun versionedCollectionIsSentAsAWritePreconditionAndStaleResponseIsRecognized() = runBlocking {
        val version = "\"reader-v5-bookmarks-one\""
        val port = port { request ->
            if (request.method.value == "GET") {
                respond(
                    BOOKMARKS_RESPONSE,
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ETag, version),
                )
            } else {
                assertEquals(version, request.headers[HttpHeaders.IfMatch])
                respond(
                    """{"ok":false,"error":{"code":"READER_BOOKMARKS_CHANGED","message":"Refresh"}}""",
                    HttpStatusCode.PreconditionFailed,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }
        }
        val loaded = port.load(target())
        assertEquals(version, loaded.etag)
        val stale = port.replace(target(), emptyList(), loaded.etag)
        assertFalse(stale.succeeded)
        assertEquals("READER_BOOKMARKS_CHANGED", stale.failureCode)
    }

    @Test
    fun incompatibleBookmarkIsIgnoredWithoutHidingOtherBookmarks() = runBlocking {
        val port = port {
            respond(
                BOOKMARKS_RESPONSE.replace("\"displayPercent\":30.0", "\"displayPercent\":101.0"),
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }

        val result = port.load(target())

        assertTrue(result.succeeded)
        assertEquals(listOf("chapter-1.xhtml", "pdf/page-4", "asset-1"), result.bookmarks.map { it.currentHref })
    }

    @Test
    fun annotationsSendOneRevisionAndPreserveTheOpaqueAnchor() = runBlocking {
        val draft = checkNotNull(ReaderMarks.draft(
            "asset:128:1234", 0, -1,
            """{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"cssSelector":"#opening"},"text":{"highlight":"春天"}}""",
            "春天", "第一章", 1000L,
        ))
        val add = ReaderNoteChange("a", "create", 0, draft)
        val remove = ReaderNoteChange("a", "remove", 1, null)
        val notes = port { request ->
            assertEquals("/api/reader/v5/resources/resource-1/annotations", request.url.encodedPath)
            val result = if (request.method.value == "PUT") {
                val serialized = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                val row = Json.decodeFromString<ReaderNoteChange>(serialized)
                assertEquals(if (row.revision == 0L) add else remove, row)
                row.copy(revision = row.revision + 1)
            } else {
                assertEquals("1", request.url.parameters["after"])
                remove.copy(revision = 2)
            }
            respond(
                """{"ok":true,"data":{"items":[${Json.encodeToString(result)}]}}""",
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }.notes
        assertEquals(add.copy(revision = 1), notes.put("resource-1", add))
        assertEquals(remove.copy(revision = 2), notes.put("resource-1", remove))
        assertEquals(listOf(remove.copy(revision = 2)), notes.changes("resource-1", 1))
    }

    @Test
    fun preferenceSyncUsesSparseResetsAndSeparateFileRequests() = runBlocking {
        val bytes = byteArrayOf(1, 2, 3)
        val reset = Json.decodeFromString<ReaderPreferenceDelta>(
            """{"book":{"epub.fontSize":null},"defaults":{"epub.lineHeight":1.8}}""",
        )
        val service = port { request ->
            val json = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            if (request.url.encodedPath.endsWith("/preferences")) {
                assertEquals("/api/reader/v5/resources/res%201/preferences", request.url.encodedPath)
                if (request.method.value == "PUT") {
                    val serialized = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                    assertEquals(reset, Json.decodeFromString<ReaderPreferenceDelta>(serialized))
                }
                respond("""{"ok":true,"data":{"defaults":{"epub.lineHeight":1.8},"book":{}}}""", HttpStatusCode.OK, json)
            } else {
                assertEquals("/api/reader/v5/preference-files/paper", request.url.encodedPath)
                if (request.method.value == "GET") {
                    respond(bytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/octet-stream"))
                } else {
                    assertEquals("PUT", request.method.value)
                    assertTrue(request.body.contentType.toString().startsWith("multipart/form-data"))
                    respond("""{"ok":true,"data":true}""", HttpStatusCode.OK, json)
                }
            }
        }.preferences
        val current = checkNotNull(service.exchange("res 1", null))
        assertEquals("1.8", current.defaults?.get("epub.lineHeight").toString())
        assertEquals(current, service.exchange("res 1", reset))
        assertTrue(service.upload("paper", bytes))
        assertTrue(checkNotNull(service.download("paper")).contentEquals(bytes))
    }

    private fun port(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) = KtorReaderBookmarkSyncPort(
        profile = profile(),
        createClient = { profile ->
            ApiClient(profile, HttpClient(MockEngine(handler)), Json { ignoreUnknownKeys = false })
        },
    )

    private fun target() = ReaderBookmarkSyncTarget("server-1", "resource-1")

    private fun profile(): ServerProfile {
        val baseUrl = (ServerBaseUrl.parse("https://books.example") as ServerBaseUrlParseResult.Valid).baseUrl
        return ServerProfile("profile-1", "Books", baseUrl, "server-1", true, TlsMode.SystemTrust)
    }

    private companion object {
        const val BOOKMARKS_RESPONSE = """
            {"ok":true,"data":{"bookmarks":[
              {"id":"reflow-1","position":{"locator":{"href":"chapter-1.xhtml"},"presentation":{"displayPercent":10.0,"totalProgression":0.1,"currentHref":"chapter-1.xhtml","chapter":{"href":"chapter-1.xhtml","title":"Chapter 1","index":0,"navigationKey":null},"page":null,"playback":null}},"label":"Chapter 1","createdAt":"2026-08-13T00:00:00Z"},
              {"id":"comic-1","position":{"locator":{"href":"comic/page-3"},"presentation":{"displayPercent":30.0,"totalProgression":0.3,"currentHref":"comic/page-3","chapter":null,"page":{"number":3,"total":10},"playback":null}},"label":"Page 3","createdAt":"2026-08-13T01:00:00Z"},
              {"id":"pdf-1","position":{"locator":{"href":"pdf/page-4"},"presentation":{"displayPercent":40.0,"totalProgression":0.4,"currentHref":"pdf/page-4","chapter":null,"page":{"number":4,"total":10},"playback":null}},"label":"Page 4","createdAt":"2026-08-13T02:00:00Z"},
              {"id":"audio-1","position":{"locator":{"href":"asset-1"},"presentation":{"displayPercent":50.0,"totalProgression":0.5,"currentHref":"asset-1","chapter":{"href":"chapter-2","title":null,"index":null,"navigationKey":null},"page":null,"playback":{"positionMillis":42000,"durationMillis":84000}}},"label":"Track 2","createdAt":"2026-08-13T03:00:00Z"}
            ]}}
        """
    }
}
