package com.ermao.library.shared.modules.servers.infrastructure

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.PersistentCookiesStorage
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

class FnosWebLoginCheckTest {
    @Test
    fun checksChangedCookiesAgainstOnlyTheRequestedGatewayWithoutWaitingForNavigation() = runBlocking {
        val address = "https://home.example:12443" + ServerBaseUrl.FNOS_GATEWAY_PREFIX
        val sent = mutableListOf<String?>()
        val check = FnosWebLoginCheck(address) { vault, profile ->
            val engine = MockEngine { request ->
                assertEquals("$address/api/health", request.url.toString())
                sent += request.headers[HttpHeaders.Cookie]
                val body = when (sent.size) {
                    1 -> "invalid token"
                    2 -> "<html>login</html>"
                    3 -> """{"ok":true,"data":{"service":"other","status":"ok"}}"""
                    else -> """{"ok":true,"data":{"service":"ermao-books","status":"ok"}}"""
                }
                respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }
            ApiClient(profile, HttpClient(engine) {
                install(HttpCookies) {
                    storage = PersistentCookiesStorage(profile.id, vault, profile.baseUrl, probeOnly = true)
                }
            }, Json)
        }
        assertFalse(check.verify(""))
        assertFalse(check.verify("shuku_session=ignored"))
        assertFalse(check.verify("language=en"))
        assertFalse(check.verify("language=en"))
        assertFalse(check.verify("nas=waiting"))
        assertFalse(check.verify("nas=waiting"))
        assertFalse(check.verify("nas=other"))
        assertTrue(check.verify("nas=valid; shuku_session=ignored"))
        assertEquals(listOf("language=en", "nas=waiting", "nas=other", "nas=valid"), sent.toList())
        for (invalid in listOf("http://home.example" + ServerBaseUrl.FNOS_GATEWAY_PREFIX, "https://other.example")) {
            assertFalse(FnosWebLoginCheck(invalid).verify("nas=valid"))
        }
    }
}
