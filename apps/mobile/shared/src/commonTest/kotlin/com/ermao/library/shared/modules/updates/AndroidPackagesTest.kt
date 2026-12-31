package com.ermao.library.shared.modules.updates

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.modules.downloads.DownloadByteSinkSession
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
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidPackagesTest {
    private val artifact = MobileArtifact(131072L, "a".repeat(64))
    private val release = AndroidRelease("2.0.0", 32, artifact, artifact, artifact)
    private val profile = ServerProfile(
        "profile", "Books",
        (ServerBaseUrl.parse("https://books.example/base") as ServerBaseUrlParseResult.Valid).baseUrl,
        "server", true, TlsMode.SystemTrust,
    )

    @Test
    fun installOnlyRequestedFeatureAndKeepExistingSplitsOnUpgrade() {
        val installed = setOf(AndroidPart.Ocr)
        assertEquals(listOf(AndroidPart.Translate), release.plan(AndroidPart.Translate, installed, "2.0.0", 32))
        assertEquals(listOf(AndroidPart.Base, AndroidPart.Ocr), release.plan(AndroidPart.Base, installed, "1.9.2", 28))
        assertEquals(listOf(AndroidPart.Base), release.plan(AndroidPart.Base, emptySet(), "1.9.2", 28))
        assertFails { release.plan(AndroidPart.Base, installed, "2.0.0", 32) }
        assertFails { release.plan(AndroidPart.Ocr, installed, "2.0.0", 32) }
        assertFails { release.plan(AndroidPart.Translate, installed, "1.9.2", 28) }
        assertFails { release.plan(AndroidPart.Translate, installed, "1.9.2", 32) }
        assertFails { release.copy(version = "../../other") }
        assertFails { artifact.copy(sha256 = "invalid") }
        assertFails { artifact.copy(size = 0) }
    }

    @Test
    fun versionChecksUseLibraryAndMatchRequestedVersion() = runBlocking {
        val client = AndroidPackageClient(ApiClient(profile, HttpClient(MockEngine { request ->
            assertEquals("books.example", request.url.host)
            assertTrue(request.url.encodedPath.startsWith("/base/api/updates/android/"))
            respond("""{"ok":true,"data":${Json.encodeToString(AndroidRelease.serializer(), release)}}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }), Json))
        try {
            assertEquals(release, client.release())
            assertEquals(release, client.release("2.0.0"))
            assertFails { client.release("1.9.2") }
            assertFails { client.release("../") }
        } finally {
            client.close()
        }
        Unit
    }

    @Test
    fun onlyMissingPlanEndpointFallsBackToPublishedAndroidArtifact() = runBlocking {
        for (status in listOf(HttpStatusCode.NotFound, HttpStatusCode.Unauthorized, HttpStatusCode.OK)) {
            val client = AndroidPackageClient(ApiClient(profile, HttpClient(MockEngine {
                respond("""{"detail":"Not Found"}""", status)
            }), Json))
            try {
                if (status == HttpStatusCode.NotFound) {
                    val transfer = client.transfer(release, AndroidPart.Translate, "e".repeat(64), 12)
                    assertFalse(transfer.resumable)
                    assertEquals(artifact.size, transfer.plan.downloadSize)
                    assertEquals("/api/updates/android/2.0.0/translate", transfer.apiPath)
                } else {
                    assertFails { client.transfer(release, AndroidPart.Translate, null, 0) }
                }
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun readBeforeSlowTailAndAbortOnCancellation() = runBlocking {
        for (cancel in listOf(true, false)) {
            val first = CompletableDeferred<Unit>()
            val body = ByteChannel(autoFlush = true)
            val client = AndroidPackageClient(ApiClient(profile, HttpClient(MockEngine { request ->
                assertEquals("https://books.example/base/api/updates/android/2.0.0/ocr", request.url.toString())
                respond(body, headers = headersOf(HttpHeaders.ContentLength, artifact.size.toString()))
            }), Json))
            var received = 0L
            var aborted = false
            var committed = false
            val sink = object : DownloadByteSinkSession {
                override suspend fun write(bytes: ByteArray) {
                    assertTrue(bytes.size in 1..65536)
                    received += bytes.size
                    first.complete(Unit)
                }
                override suspend fun commit(expectedTotalBytes: Long): String {
                    assertEquals(expectedTotalBytes, received)
                    committed = true
                    return "ok"
                }
                override suspend fun abort() { aborted = true }
            }
            val pending = async { client.download(release, AndroidPart.Ocr, { sink }) {} }
            try {
                body.writeFully(byteArrayOf(1, 2, 3))
                withTimeout(5000) { first.await() }
                assertEquals(3L, received)
                assertFalse(pending.isCompleted)
                if (cancel) {
                    pending.cancelAndJoin()
                } else {
                    body.writeFully(ByteArray(artifact.size.toInt() - 3))
                    body.flushAndClose()
                    pending.await()
                }
                assertEquals(cancel, aborted)
                assertEquals(!cancel, committed)
            } finally {
                pending.cancel()
                body.flushAndClose()
                client.close()
            }
        }
    }
}
