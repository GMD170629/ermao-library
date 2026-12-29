package com.ermao.library.shared.modules.reader

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.modules.audio.AudioBootstrapContent
import com.ermao.library.shared.modules.audio.LoadAudioPublication
import com.ermao.library.shared.modules.reader.application.ReaderBootstrapRequest
import com.ermao.library.shared.modules.reader.application.ReaderBootstrapResult.Content
import com.ermao.library.shared.modules.reader.application.ReaderBootstrapResult.Failure
import com.ermao.library.shared.modules.reader.domain.ReaderSyncNamespace
import com.ermao.library.shared.modules.reader.infrastructure.KtorReaderBootstrapGateway
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KtorReaderBootstrapGatewayTest {
    @Test
    fun mapsCapturedAudioMpegBootstrapThroughApiEnvelopeAndAudioProjection() = runBlocking {
        val result = gateway(CAPTURED_AUDIO_MPEG_BOOTSTRAP).load(request())
        val bootstrap = assertIs<Content>(result,
            "Captured AUDIO bootstrap failed: ${(result as? Failure)?.failureCode}").value

        assertEquals(ReaderSourceFormat.Audio, bootstrap.resource.sourceFormat)
        assertEquals(ReaderSourceFormat.Audio, bootstrap.availableResources.single().sourceFormat)
        assertEquals("resource-1", bootstrap.availableResources.single().resourceId)
        assertEquals("asset-1", bootstrap.resource.assetId)
        assertEquals("audio/mpeg", bootstrap.assets.single().mimeType)
        assertEquals("mp3", bootstrap.assets.single().codec)
        assertEquals(120_751L, bootstrap.assets.single().sizeBytes)
        assertEquals(30_067L, bootstrap.assets.single().durationMillis)
        assertNull(bootstrap.remoteSnapshot)

        val audio = assertIs<AudioBootstrapContent>(
            LoadAudioPublication(gateway(CAPTURED_AUDIO_MPEG_BOOTSTRAP)).execute(request()),
        ).publication
        assertEquals(ReaderSourceFormat.Audio, audio.resource.sourceFormat)
        assertEquals("/api/assets/asset-1", audio.assets.single().apiPath)
        assertEquals(30_067L, audio.assets.single().durationMillis)
    }

    @Test
    fun rejectsCapturedAudioResourceFormatAndMorphologyMismatches() = runBlocking {
        val original = Json.parseToJsonElement(CAPTURED_AUDIO_MPEG_BOOTSTRAP).jsonObject
        val available = original.getValue("availableResources").jsonArray.single().jsonObject
        for ((field, value) in listOf(
            "format" to "audio", "format" to " AUDIO ", "format" to "FLAC", "format" to "UNKNOWN",
            "readerType" to "pdf", "readerType" to "Audio",
        )) {
            val invalid = JsonObject(available + (field to JsonPrimitive(value)))
            val response = JsonObject(original + ("availableResources" to JsonArray(listOf(invalid))))
            val failure = assertIs<Failure>(gateway(response.toString()).load(request()))
            assertEquals("READER_BOOTSTRAP_INVALID", failure.failureCode, "available resource $field=$value")
        }
        val resource = original.getValue("resource").jsonObject
        for ((field, value) in listOf("format" to "MP3", "readerType" to "pdf")) {
            val invalid = JsonObject(resource + (field to JsonPrimitive(value)))
            val response = JsonObject(original + ("resource" to invalid))
            val failure = assertIs<Failure>(gateway(response.toString()).load(request()))
            assertEquals("READER_BOOTSTRAP_INVALID", failure.failureCode, "current resource $field=$value")
        }
    }

    @Test
    fun rejectsCapturedAudioIdentityMismatches() = runBlocking {
        val original = Json.parseToJsonElement(CAPTURED_AUDIO_MPEG_BOOTSTRAP).jsonObject
        val available = original.getValue("availableResources").jsonArray.single().jsonObject
        val asset = original.getValue("assets").jsonArray.single().jsonObject
        val cases = listOf(
            "READER_BOOTSTRAP_USER_MISMATCH" to JsonObject(original + ("userId" to JsonPrimitive("user-2"))),
            "READER_BOOTSTRAP_IDENTITY_MISMATCH" to JsonObject(original + ("availableResources" to JsonArray(
                listOf(JsonObject(available + ("bookId" to JsonPrimitive("book-2")))),
            ))),
            "READER_BOOTSTRAP_IDENTITY_MISMATCH" to JsonObject(original + ("assets" to JsonArray(
                listOf(JsonObject(asset + ("resourceId" to JsonPrimitive("resource-2")))),
            ))),
        )
        for ((expected, response) in cases) {
            val failure = assertIs<Failure>(gateway(response.toString()).load(request()))
            assertEquals(expected, failure.failureCode)
        }
    }

    @Test
    fun rejectsCapturedAudioMissingFieldsUnknownFieldsAndInvalidTypes() = runBlocking {
        val original = Json.parseToJsonElement(CAPTURED_AUDIO_MPEG_BOOTSTRAP).jsonObject
        val asset = original.getValue("assets").jsonArray.single().jsonObject
        val cases = listOf(
            "missing required assets" to JsonObject(original - "assets"),
            "unknown bootstrap field" to JsonObject(original + ("unexpected" to JsonPrimitive(true))),
            "unknown asset field" to JsonObject(original + ("assets" to JsonArray(
                listOf(JsonObject(asset + ("unexpected" to JsonPrimitive(true)))),
            ))),
            "invalid asset size type" to JsonObject(original + ("assets" to JsonArray(
                listOf(JsonObject(asset + ("sizeBytes" to JsonArray(emptyList())))),
            ))),
        )
        for ((caseName, response) in cases) {
            val failure = assertIs<Failure>(gateway(response.toString()).load(request()))
            assertEquals("READER_BOOTSTRAP_INVALID", failure.failureCode, caseName)
        }
    }

    @Test
    fun mapsResourceIdentityAndLightweightReflowableBootstrap() = runBlocking {
        val content = assertIs<Content>(gateway(VALID_BOOTSTRAP).load(request())).value

        assertEquals("resource-1", content.target.resourceId)
        assertEquals("book-1", content.target.bookId)
        assertEquals("asset-1", content.resource.assetId)
        assertEquals(18, content.remoteSnapshot?.revision)
        assertEquals(2_222, content.remoteSnapshot?.receivedAtEpochMillis)
        assertEquals("EPUB/chapter.xhtml", content.remoteSnapshot?.position?.presentation?.currentHref)
    }

    @Test
    fun acceptsAndOrdersFixedLayoutResourceUnits() = runBlocking {
        val later = PDF_UNIT
            .replace("pdf-page-1", "pdf-page-3")
            .replace("\"index\":0", "\"index\":2")
            .replace("\"title\":\"Page 1\"", "\"title\":\"   \"")
        val response = pdfBootstrap().replace(
            PDF_UNITS,
            "\"units\":[$later,$PDF_UNIT]",
        )

        val content = assertIs<Content>(gateway(response).load(request())).value

        assertEquals(listOf("pdf-page-1", "pdf-page-3"), content.units.map { it.id })
        assertEquals(listOf("Page 1", "pdf-page-3"), content.units.map { it.title })
        assertEquals("asset-1", content.units.first().assetId)
    }

    @Test
    fun pdfUsesOutlineDestinationsIncludingSharedPagesAndIgnoresInvalidLinks() = runBlocking {
        fun unit(id: String, order: Int, target: String) =
            """{"id":"$id","index":$order,"title":"$id","href":"$target"}"""
        val destinations = listOf(
            unit("note", 2, "#page=4"),
            unit("cover", 0, "#page=1"),
            unit("references", 1, "#page=4"),
            unit("zero", 3, "#page=0"),
            unit("overflow", 4, "#page=2147483649"),
            unit("missing", 5, "page-6"),
            unit("outside", 6, "#page=13"),
            unit("malformed", 7, "#page=1junk"),
        )
        val response = pdfBootstrap().replace(PDF_UNITS, """"units":[${destinations.joinToString(",")}]""")
        val entries = assertIs<Content>(gateway(response).load(request())).value.pdfPages
        assertEquals(listOf(0, 3, 3, 12), entries.map { it.pageIndex })
        val outline = pdfTableOfContents(entries, 4)
        assertEquals(listOf("cover", "references", "note"), outline.map { it.title })
        assertEquals(listOf(0, 3, 3), outline.map { it.pageIndex })
        assertEquals(listOf("cover", "2", "3", "references"), pdfPhysicalPages(entries, 4).map { it.title })
        assertEquals(listOf("1", "2"), pdfTableOfContents(entries.takeLast(1), 2).map { it.title })
    }

    @Test
    fun opaqueLocatorSnapshotDoesNotRequireClientSideLocatorParsing() = runBlocking {
        val mismatch = VALID_BOOTSTRAP.replace(
            "\"locations\":{\"cssSelector\":\"#chapter-title\"},\"text\":{\"highlight\":\"Chapter\"}",
            "\"locations\":{\"progression\":0.8}",
        )

        val content = assertIs<Content>(gateway(mismatch).load(request())).value

        assertEquals(0.8, content.remoteSnapshot?.position?.presentation?.totalProgression)
        assertTrue(content.remoteSnapshot?.position?.locator?.canonicalJson?.contains("progression") == true)
    }

    @Test
    fun rejectsBootstrapForAnotherAuthenticatedUser() = runBlocking {
        val response = comicBootstrap().replace("\"userId\":\"user-1\"", "\"userId\":\"user-2\"")
        var comicManifestRequests = 0

        val failure = assertIs<Failure>(gateway(response) { comicManifestRequests += 1 }.load(request()))

        assertEquals("READER_BOOTSTRAP_USER_MISMATCH", failure.failureCode)
        assertEquals(0, comicManifestRequests)
    }

    @Test
    fun rejectsDisguisedMorphologiesBeforeComicManifestRequest() = runBlocking {
        val topLevelIdentity = "\"readerType\":\"reflowable\",\"sourceFormat\":\"epub\""
        val responses = listOf(
            "reflowable source advertised as comic" to VALID_BOOTSTRAP
                .replace(topLevelIdentity, "\"readerType\":\"comic\",\"sourceFormat\":\"epub\"")
                .replace(REFLOWABLE_PUBLICATION, COMIC_PUBLICATION),
            "comic source backed by reflowable resource" to VALID_BOOTSTRAP
                .replace(topLevelIdentity, "\"readerType\":\"comic\",\"sourceFormat\":\"cbz\"")
                .replace(REFLOWABLE_PUBLICATION, COMIC_PUBLICATION),
            "non-canonical comic source format" to comicBootstrap()
                .replace("\"sourceFormat\":\"cbz\"", "\"sourceFormat\":\"CBZ\""),
            "non-canonical comic resource format" to comicBootstrap()
                .replace("\"format\":\"CBZ\"", "\"format\":\"cbz\""),
            "non-canonical comic resource reader type" to comicBootstrap().replace(
                "\"format\":\"CBZ\",\"readerType\":\"comic\"",
                "\"format\":\"CBZ\",\"readerType\":\"Comic\"",
            ),
        )

        responses.forEach { (caseName, response) ->
            var comicManifestRequests = 0

            assertIs<Failure>(gateway(response) { comicManifestRequests += 1 }.load(request()))

            assertEquals(0, comicManifestRequests, caseName)
        }
    }

    @Test
    fun rejectsIdentityMismatchesBeforeComicManifestRequest() = runBlocking {
        val bootstrap = comicBootstrap()
        val responses = listOf(
            "requested resource" to bootstrap
                .replace(
                    "\"id\":\"resource-1\",\"bookId\":\"book-1\",\"sourceNodeId\":\"node-1\"",
                    "\"id\":\"resource-2\",\"bookId\":\"book-1\",\"sourceNodeId\":\"node-1\"",
                )
                .replace("/resources/resource-1/comic", "/resources/resource-2/comic"),
            "book" to bootstrap.replace(
                "\"bookId\":\"book-1\",\"sourceNodeId\":\"node-1\",\"title\":\"Resource\"",
                "\"bookId\":\"book-2\",\"sourceNodeId\":\"node-1\",\"title\":\"Resource\"",
            ),
            "asset owner" to bootstrap.replace(
                "\"resourceId\":\"resource-1\",\"sourceNodeId\":\"node-1\",\"role\":\"PRIMARY\"",
                "\"resourceId\":\"resource-2\",\"sourceNodeId\":\"node-1\",\"role\":\"PRIMARY\"",
            ),
            "unit asset" to bootstrap.replace("\"assetId\":\"asset-1\"", "\"assetId\":\"asset-2\""),
            "resource url" to bootstrap.replace(
                "\"resourceUrl\":\"/api/reader/v5/resources/resource-1/publication\"",
                "\"resourceUrl\":\"/api/reader/v5/resources/resource-2/publication\"",
            ),
        )

        responses.forEach { (caseName, response) ->
            var comicManifestRequests = 0

            val failure = assertIs<Failure>(gateway(response) { comicManifestRequests += 1 }.load(request()))

            assertEquals("READER_BOOTSTRAP_IDENTITY_MISMATCH", failure.failureCode, caseName)
            assertEquals(0, comicManifestRequests, caseName)
        }
    }

    @Test
    fun mapsMobiFamilyAndTextFormatsToTheirReaderFormats() = runBlocking {
        val variants = listOf(
            Triple("mobi", "application/x-mobipocket-ebook", ReaderFormat.Mobi),
            Triple("txt", "text/plain", ReaderFormat.Text),
        )
        variants.forEach { (wireFormat, mimeType, readerFormat) ->
            val response = VALID_BOOTSTRAP
                .replace("\"sourceFormat\":\"epub\"", "\"sourceFormat\":\"$wireFormat\"")
                .replace("\"format\":\"EPUB\"", "\"format\":\"${wireFormat.uppercase()}\"")
                .replace("application/epub+zip", mimeType)

            val content = assertIs<Content>(gateway(response).load(request())).value

            assertEquals(readerFormat, content.target.sourceFormat)
            assertEquals(wireFormat, content.resource.sourceFormat.wireValue)
        }
    }

    @Test
    fun rejectsRetiredReflowablePublicationAccess() = runBlocking {
        val response = VALID_BOOTSTRAP.replace(
            REFLOWABLE_PUBLICATION,
            """"publication":{"kind":"reflowable","manifestUrl":"/api/reader/v5/resources/resource-1/publication/manifest.json","positionsUrl":"/api/reader/v5/resources/resource-1/publication/positions.json"}""",
        )

        assertEquals(
            "READER_BOOTSTRAP_INVALID",
            assertIs<Failure>(gateway(response).load(request())).failureCode,
        )
    }

    @Test
    fun mapsPdfAndComicResourceContracts() = runBlocking {
        val pdf = pdfBootstrap()
        val pdfContent = assertIs<Content>(gateway(pdf).load(request())).value
        assertEquals(ReaderFormat.Pdf, pdfContent.target.sourceFormat)
        assertEquals("Page 1", pdfContent.pdfPages.single().title)
        assertEquals(0, pdfContent.pdfPages.single().pageIndex)

        var comicManifestRequests = 0
        val comicContent = assertIs<Content>(
            gateway(comicBootstrap().replace(
                """"availableResources":[]""",
                """"availableResources":[{"id":"resource-2","bookId":"book-1","sourceNodeId":"node-2","title":"Volume 2","resourceIndex":2.0,"sortOrder":1,"format":"CBZ","readerType":"comic","pageCount":42,"chapterCount":null,"durationMs":null,"trackCount":null,"progress":50.0,"resourceCompleted":false,"lastReadAt":"2026-12-01T10:00:00Z"}]""",
            )) { comicManifestRequests += 1 }.load(request()),
        ).value
        assertEquals(ReaderFormat.Comic, comicContent.target.sourceFormat)
        assertEquals("pages/0", comicContent.comicPages.single().resourceHref)
        assertEquals("/api/reader/v5/resources/resource-1/comic/manifest", comicContent.comicAccess?.manifestApiPath)
        assertEquals(COMIC_REVISION, comicContent.comicAccess?.revision)
        assertEquals("rtl", comicContent.comicAccess?.readingDirection)
        assertEquals(50.0, comicContent.availableResources.single().progress)
        assertEquals("2026-12-01T10:00:00Z", comicContent.availableResources.single().lastReadAt)
        assertEquals(1, comicManifestRequests)
    }

    @Test
    fun imageDirectoryUsesOnlineManifestWithoutPretendingFirstPageIsPublication() = runBlocking {
        val imageDirectory = VALID_BOOTSTRAP
            .replace("\"readerType\":\"reflowable\"", "\"readerType\":\"comic\"")
            .replace("\"sourceFormat\":\"epub\"", "\"sourceFormat\":\"image_dir\"")
            .replace("\"format\":\"EPUB\"", "\"format\":\"IMAGE_DIR\"")
            .replace("application/epub+zip", "image/png")
            .replace("\"units\":[]", COMIC_UNITS)
            .replace(REFLOWABLE_PUBLICATION, IMAGE_DIRECTORY_PUBLICATION)

        val content = assertIs<Content>(gateway(imageDirectory).load(request())).value

        assertEquals("image_dir", content.resource.sourceFormat.wireValue)
        assertEquals(ReaderFormat.Comic, content.target.sourceFormat)
        assertNull(content.resource.assetId)
    }

    @Test
    fun mapsSourceFormatAndKeepsUnknownMimeForActualReaderCapabilityDetection() = runBlocking {
        val fb2 = VALID_BOOTSTRAP
            .replace("\"sourceFormat\":\"epub\"", "\"sourceFormat\":\"fb2\"")
            .replace("\"format\":\"EPUB\"", "\"format\":\"FB2\"")
            .replace("application/epub+zip", "application/x-fictionbook+xml")
        val fb2Content = assertIs<Content>(gateway(fb2).load(request())).value
        assertEquals("fb2", fb2Content.resource.sourceFormat.wireValue)

        val unknownMime = VALID_BOOTSTRAP.replace(
            "\"mimeType\":\"application/epub+zip\"",
            "\"mimeType\":\"application/octet-stream\"",
        )
        val unknownMimeContent = assertIs<Content>(gateway(unknownMime).load(request())).value
        assertEquals("application/octet-stream", unknownMimeContent.assets.single().mimeType)

        val missingMime = VALID_BOOTSTRAP.replace(
            "\"mimeType\":\"application/epub+zip\",",
            "",
        )
        val missingMimeContent = assertIs<Content>(gateway(missingMime).load(request())).value
        assertEquals("application/octet-stream", missingMimeContent.assets.single().mimeType)
    }

    private fun pdfBootstrap(): String = VALID_BOOTSTRAP
        .replace("\"readerType\":\"reflowable\"", "\"readerType\":\"pdf\"")
        .replace("\"sourceFormat\":\"epub\"", "\"sourceFormat\":\"pdf\"")
        .replace("\"format\":\"EPUB\"", "\"format\":\"PDF\"")
        .replace("application/epub+zip", "application/pdf")
        .replace("\"pageCount\":null", "\"pageCount\":1")
        .replace("\"units\":[]", PDF_UNITS)

    @Test
    fun audioBootstrapRetainsOrderedAssetsChaptersAndSwitchableResources() = runBlocking {
        val body = VALID_BOOTSTRAP
            .replace("\"readerType\":\"reflowable\"", "\"readerType\":\"audio\"")
            .replace("\"sourceFormat\":\"epub\"", "\"sourceFormat\":\"m4b\"")
            .replace("\"format\":\"EPUB\"", "\"format\":\"M4B\"")
            .replace("application/epub+zip", "audio/mp4")
            .replace(
                "\"availableResources\":[]",
                "\"availableResources\":[{\"id\":\"resource-2\",\"bookId\":\"book-1\",\"sourceNodeId\":\"node-2\",\"title\":\"Volume 2\",\"resourceIndex\":2.0,\"sortOrder\":1,\"format\":\"M4B\",\"readerType\":\"audio\",\"pageCount\":null,\"chapterCount\":1,\"durationMs\":60000,\"trackCount\":1,\"progress\":0.0,\"resourceCompleted\":false,\"lastReadAt\":null}]",
            )
            .replace(
                "\"assets\":[{\"id\":\"asset-1\",\"title\":\"Resource\",\"resourceId\":\"resource-1\",\"sourceNodeId\":\"node-1\",\"role\":\"PRIMARY\",\"mimeType\":\"audio/mp4\",\"sizeBytes\":1234,\"durationMs\":null,\"discNumber\":null,\"trackNumber\":null,\"sortOrder\":0,\"url\":\"/api/assets/asset-1\",\"codec\":null}]",
                "\"assets\":[{\"id\":\"asset-2\",\"title\":\"Track 2\",\"resourceId\":\"resource-1\",\"sourceNodeId\":\"node-1\",\"role\":\"SUPPLEMENTARY\",\"mimeType\":\"audio/mp4\",\"sizeBytes\":1200,\"durationMs\":30000,\"discNumber\":1,\"trackNumber\":2,\"sortOrder\":1,\"url\":\"/api/assets/asset-2\",\"codec\":\"aac\"},{\"id\":\"asset-1\",\"title\":\"Track 1\",\"resourceId\":\"resource-1\",\"sourceNodeId\":\"node-1\",\"role\":\"PRIMARY\",\"mimeType\":\"audio/mp4\",\"sizeBytes\":1234,\"durationMs\":30000,\"discNumber\":1,\"trackNumber\":1,\"sortOrder\":0,\"url\":\"/api/assets/asset-1\",\"codec\":\"aac\"}]",
            )
            .replace(
                "\"units\":[]",
                "\"units\":[{\"id\":\"chapter-1\",\"index\":0,\"title\":\"Chapter 1\",\"href\":null,\"assetId\":\"asset-1\",\"startMs\":0,\"endMs\":30000,\"durationMs\":30000,\"metadata\":{}}]",
            )
        val content = assertIs<Content>(gateway(body).load(request()))

        assertEquals(listOf("asset-1", "asset-2"), content.value.assets.map { it.assetId })
        assertEquals("chapter-1", content.value.units.single().id)
        assertEquals("resource-2", content.value.availableResources.single().resourceId)
        assertEquals("Author", content.value.book.author)
    }

    private fun comicBootstrap(): String = VALID_BOOTSTRAP
        .replace("\"readerType\":\"reflowable\"", "\"readerType\":\"comic\"")
        .replace("\"sourceFormat\":\"epub\"", "\"sourceFormat\":\"cbz\"")
        .replace("\"format\":\"EPUB\"", "\"format\":\"CBZ\"")
        .replace("application/epub+zip", "application/vnd.comicbook+zip")
        .replace("\"units\":[]", COMIC_UNITS)
        .replace(REFLOWABLE_PUBLICATION, COMIC_PUBLICATION)

    private fun gateway(
        body: String,
        onComicManifestRequest: () -> Unit = {},
    ) = KtorReaderBootstrapGateway(
        createClient = { profile ->
            val comicManifest = if (body.contains("\"sourceFormat\":\"image_dir\"")) {
                IMAGE_DIRECTORY_MANIFEST
            } else {
                COMIC_MANIFEST
            }
            val engine = MockEngine {
                when {
                    it.url.encodedPath == "/api/reader/v5/resources/resource-1/bootstrap" -> respond(
                        "{\"ok\":true,\"data\":$body}",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    it.url.encodedPath.endsWith("/comic/manifest") -> {
                        onComicManifestRequest()
                        respond(
                            "{\"ok\":true,\"data\":$comicManifest}",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                    else -> respondError(HttpStatusCode.NotFound)
                }
            }
            ApiClient(profile, HttpClient(engine), Json { ignoreUnknownKeys = false; explicitNulls = false })
        },
    )

    private fun request() = ReaderBootstrapRequest(profile(), ReaderSyncNamespace("server-1", "user-1", 3), "resource-1")

    private fun profile(): ServerProfile {
        val baseUrl = (ServerBaseUrl.parse("https://books.example") as ServerBaseUrlParseResult.Valid).baseUrl
        return ServerProfile("profile-1", "Books", baseUrl, "server-1", true, TlsMode.SystemTrust)
    }

    private companion object {
        // Real backend-preflight/run-20260906-143405/bootstrap-py_4c315408330a4d5f88f09d52a2f48e49.json.
        // Original SHA-256: 147804ce13bcb001fb209ec5fddebae84fd27c825e0d32f9b94f8c6cea6c6f8f.
        // Root is data, not an envelope. Only user/book/resource/node/asset IDs and their URL
        // occurrences are normalized; format, MIME, metadata, nulls and field presence are unchanged.
        val CAPTURED_AUDIO_MPEG_BOOTSTRAP = """
            {
              "schemaVersion": 5,
              "userId": "user-1",
              "readerType": "audio",
              "sourceFormat": "audio",
              "book": {
                "id": "book-1",
                "title": "Alice's Adventures in Wonderland (version 6)",
                "author": "Lewis Carroll",
                "coverUrl": "/api/books/book-1/cover"
              },
              "resource": {
                "id": "resource-1",
                "bookId": "book-1",
                "sourceNodeId": "node-1",
                "title": "Alice's Adventures in Wonderland (version 6)",
                "resourceIndex": null,
                "sortOrder": 0,
                "format": "AUDIO",
                "readerType": "audio",
                "pageCount": null,
                "chapterCount": null,
                "durationMs": null,
                "trackCount": null,
                "progress": 0.0,
                "resourceCompleted": false,
                "lastReadAt": null
              },
              "availableResources": [
                {
                  "id": "resource-1",
                  "bookId": "book-1",
                  "sourceNodeId": "node-1",
                  "title": "Alice's Adventures in Wonderland (version 6)",
                  "resourceIndex": null,
                  "sortOrder": 0,
                  "format": "AUDIO",
                  "readerType": "audio",
                  "pageCount": null,
                  "chapterCount": null,
                  "durationMs": null,
                  "trackCount": null,
                  "progress": 0.0,
                  "resourceCompleted": false,
                  "lastReadAt": null
                }
              ],
              "assets": [
                {
                  "id": "asset-1",
                  "title": "01 - Down The Rabbit-Hole",
                  "resourceId": "resource-1",
                  "sourceNodeId": "node-1",
                  "role": "PRIMARY",
                  "mimeType": "audio/mpeg",
                  "sizeBytes": 120751,
                  "durationMs": 30067,
                  "discNumber": null,
                  "trackNumber": 1,
                  "sortOrder": 0,
                  "url": "/api/assets/asset-1",
                  "codec": "mp3"
                }
              ],
              "units": [],
              "resourceUrl": "/api/reader/v5/resources/resource-1/publication",
              "capabilities": {
                "canGoNext": true,
                "canGoPrevious": true,
                "canJumpToProgress": true,
                "canJumpToHref": false,
                "canJumpToIndex": true,
                "canZoom": false,
                "canSelectText": false,
                "supportsPagination": false,
                "supportsScrolling": false,
                "supportsSpreads": false
              },
              "publication": null,
              "progressSnapshot": null
            }
        """.trimIndent()

        const val PDF_UNIT = """{"id":"pdf-page-1","index":0,"title":"Page 1","href":"page-1","assetId":"asset-1","startMs":null,"endMs":null,"durationMs":null,"metadata":{"pageNumber":1}}"""
        const val PDF_UNITS = """"units":[$PDF_UNIT]"""
        const val COMIC_UNITS = """"units":[{"id":"comic-page-1","index":0,"title":"Page 1","href":"pages/0","assetId":"asset-1","startMs":null,"endMs":null,"durationMs":null,"metadata":{"pageIndex":0}}]"""
        const val COMIC_REVISION = "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        const val COMIC_MANIFEST = """{"schemaVersion":2,"readingDirection":"rtl","revision":"$COMIC_REVISION","kind":"comic","resourceId":"resource-1","sourceFormat":"cbz","pageCount":1,"readingOrder":[{"pageIndex":0,"resourceHref":"pages/0","title":"Page 1","mediaType":"image/jpeg","width":1200,"height":1800,"sizeBytes":1234}]}"""
        const val IMAGE_DIRECTORY_MANIFEST = """{"schemaVersion":2,"revision":"$COMIC_REVISION","kind":"comic","resourceId":"resource-1","sourceFormat":"image_dir","pageCount":1,"readingOrder":[{"pageIndex":0,"resourceHref":"pages/0","title":"Page 1","mediaType":"image/png","width":1200,"height":1800,"sizeBytes":1234}]}"""
        const val REFLOWABLE_PUBLICATION = """"publication":null"""
        const val COMIC_PUBLICATION = """"publication":{"kind":"comic","manifestUrl":"/api/reader/v5/resources/resource-1/comic/manifest","pageUrlTemplate":"/api/reader/v5/resources/resource-1/comic/pages/{pageIndex}","imageVariants":["original","data-saver"]}"""
        const val IMAGE_DIRECTORY_PUBLICATION = """"publication":{"kind":"comic","manifestUrl":"/api/reader/v5/resources/resource-1/comic/manifest","pageUrlTemplate":"/api/reader/v5/resources/resource-1/comic/pages/{pageIndex}","imageVariants":["original","data-saver"]}"""
        val VALID_BOOTSTRAP = """
            {
              "schemaVersion":5,"userId":"user-1","readerType":"reflowable","sourceFormat":"epub",
              "book":{"id":"book-1","title":"Book","author":"Author","coverUrl":"/api/books/book-1/cover"},
              "resource":{"id":"resource-1","bookId":"book-1","sourceNodeId":"node-1","title":"Resource","resourceIndex":1.0,"sortOrder":0,"format":"EPUB","readerType":"reflowable","pageCount":null,"chapterCount":1,"durationMs":null,"trackCount":null,"progress":0.0,"resourceCompleted":false,"lastReadAt":null},
              "availableResources":[],
              "assets":[{"id":"asset-1","title":"Resource","resourceId":"resource-1","sourceNodeId":"node-1","role":"PRIMARY","mimeType":"application/epub+zip","sizeBytes":1234,"durationMs":null,"discNumber":null,"trackNumber":null,"sortOrder":0,"url":"/api/assets/asset-1","codec":null}],
              "units":[],"resourceUrl":"/api/reader/v5/resources/resource-1/publication","capabilities":{},$REFLOWABLE_PUBLICATION,
              "progressSnapshot":{"schemaVersion":5,"revision":18,"clientId":"ios-client","mutationId":"0b65b4fd-29d3-4a33-8c61-3a286a3154a2","capturedAtEpochMillis":2000,"receivedAtEpochMillis":2222,"position":{"locator":{"href":"EPUB/chapter.xhtml","type":"application/xhtml+xml","locations":{"cssSelector":"#chapter-title"},"text":{"highlight":"Chapter"}},"presentation":{"displayPercent":80.0,"totalProgression":0.8,"currentHref":"EPUB/chapter.xhtml","chapter":{"href":"EPUB/chapter.xhtml","title":"Chapter","index":0,"navigationKey":null},"page":null,"playback":null}}}
            }
        """.trimIndent()
    }
}
