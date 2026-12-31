package com.ermao.library.shared.modules.updates

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MobileUpdatesTest {
    private val target = MobileArtifact(9, "a".repeat(64))
    private val plan = MobilePlan("b".repeat(64), target.sha256, target.size,
        listOf(MobilePiece(8, 6), MobilePiece(-1, 3)))

    @Test
    fun validateEveryByteBeforeOpeningFiles() {
        plan.validate(target, 14)
        assertEquals(3L, plan.downloadSize)
        assertFails { plan.validate(target, 13) }
        assertFails { plan.validate(target.copy(sha256 = "c".repeat(64)), 14) }
        assertFails { plan.copy(id = "../other").validate(target, 14) }
        for (piece in listOf(MobilePiece(-2, 9), MobilePiece(-1, 0), MobilePiece(-1, 10),
            MobilePiece(-1, 8), MobilePiece(Long.MAX_VALUE, 9))) {
            assertFails { plan.copy(pieces = listOf(piece)).validate(target, 14) }
        }
    }

    @Test
    fun automaticPreferencesNeverBlockAnExplicitDownload() {
        val settings = MobileUpdatePreferences()
        assertTrue(settings.autoCheck && settings.notifyReady)
        assertEquals(UpdateAction.WaitForWifi, settings.action(false, false))
        assertEquals(UpdateAction.Download, settings.action(false, true))
        assertEquals(UpdateAction.Download, settings.copy(wifiOnly = false).action(false, false))
        val disabled = settings.copy(autoDownload = false)
        assertEquals(UpdateAction.Offer, disabled.action(false, true))
        assertEquals(UpdateAction.Download, disabled.action(true, false))
    }

    @Test
    fun unsignedIpaUsesVersionNumbersAndAuthenticatedDeploymentPath() = runBlocking {
        val next = IosRelease("1.10.0", target)
        assertTrue(next.newerThan("1.9.8"))
        assertFalse(next.newerThan("1.10.0"))
        assertFalse(next.newerThan("2.0.0"))
        assertFalse(next.newerThan("invalid"))
        val baseUrl = (ServerBaseUrl.parse("https://library.example/base") as ServerBaseUrlParseResult.Valid).baseUrl
        val profile = ServerProfile("p", "server", baseUrl, "s", true, TlsMode.SystemTrust)
        val source = "d".repeat(64)
        val prefix = "/base/api/updates/mobile/1.10.0/ipa/$source"
        val client = IosPackageClient(ApiClient(profile, HttpClient(MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/base/api/updates/ios/latest" -> Json.encodeToString(IosRelease.serializer(), next)
                "$prefix/plan" -> Json.encodeToString(MobilePlan.serializer(), plan)
                else -> error("unexpected path")
            }
            respond("""{"ok":true,"data":$body}""", headers = headersOf(
                HttpHeaders.ContentType to listOf("application/json"),
                HttpHeaders.SetCookie to listOf("session=test; Path=/base; Secure")))
        }) { install(HttpCookies) }, Json))
        try {
            val request = client.request(client.latest(), source, 14)
            assertEquals("https://library.example$prefix/data/${plan.id}", request.url)
            assertEquals(plan, request.plan)
            assertEquals("session=test", request.cookie)
            assertFails { client.request(next, "not-a-digest", 14) }
        } finally {
            client.close()
        }
        Unit
    }
}
