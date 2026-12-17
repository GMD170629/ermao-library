package com.ermao.library.shared.modules.servers.domain

import com.ermao.library.shared.modules.servers.application.resolveLoginAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ServerBaseUrlTest {
    @Test
    fun accountLoginResolvesHostsWithoutExpandingFnIdsOrAddingGatewayPaths() {
        val gateway = "https://my-home.fnos.net" + ServerBaseUrl.FNOS_GATEWAY_PREFIX
        val examples = mapOf(
            "My-Home" to "https://my-home",
            "fnos.net/my-home" to "https://fnos.net/my-home",
            "https://fnos.net/my-home/" to "https://fnos.net/my-home",
            "my-home.fnos.net" to "https://my-home.fnos.net",
            "fnos.net/id/extra" to "https://fnos.net/id/extra",
            gateway to gateway,
            " 192.168.50.4:3000 " to "http://192.168.50.4:3000",
            "127.0.0.1:3000/team/" to "http://127.0.0.1:3000/team",
            "localhost" to "http://localhost",
            "[::1]:3000" to "http://[::1]:3000",
            "NAS.local:443" to "https://nas.local",
            "https://10.0.0.2:8443/a" to "https://10.0.0.2:8443/a",
            "Books.EXAMPLE.com:12443/Reading" to "https://books.example.com:12443/Reading",
            "http://nas" to "http://nas",
            "https://my-home.fnos.net:3000" to "https://my-home.fnos.net:3000",
            "https://my-home.fnos.net/library" to "https://my-home.fnos.net/library",
        )
        for ((input, expected) in examples) assertEquals(expected, resolveLoginAddress(input)?.value, input)
        for (input in listOf("", "https://", "bad host", "user@nas.local", "ftp://host")) {
            assertEquals(null, resolveLoginAddress(input), input)
        }
        assertIs<ServerBaseUrlParseResult.Invalid>(ServerBaseUrl.parse("192.168.50.4:3000"))
    }

    @Test
    fun fnosIdAndDiscoveryUrlResolveToTheSamePackageWithoutChangingCustomPrefixes() {
        val path = ServerBaseUrl.FNOS_GATEWAY_PREFIX
        val expected = "https://my-home.fnos.net$path"
        for (value in listOf("My-Home", "https://fnos.net/My-Home/", expected, "my-home.fnos.net")) {
            assertEquals(expected, ServerBaseUrl.fnos(value)?.value)
        }
        val base = requireNotNull(ServerBaseUrl.fnos("https://nas.example:1443/custom"))
        assertEquals("https://nas.example:1443/custom$path/api/health", base.resolveApiPath("/api/health"))
        for (invalid in listOf("", "https://user@nas.example", "https://fnos.net/id/other", "id?secret=1", "id#foo")) {
            assertEquals(null, ServerBaseUrl.fnos(invalid))
        }
    }

    @Test
    fun exposesNormalizedHostnameForAutomaticProfileNaming() {
        val parsed = assertIs<ServerBaseUrlParseResult.Valid>(
            ServerBaseUrl.parse("https://Books.Example:8443/library"),
        )

        assertEquals("books.example", parsed.baseUrl.hostName)
    }

    @Test
    fun normalizesSchemeHostDefaultPortAndDotSegments() {
        val result = ServerBaseUrl.parse(" HTTPS://Books.Example:443/library/a/../ ")

        val valid = assertIs<ServerBaseUrlParseResult.Valid>(result)
        assertEquals("https://books.example/library", valid.baseUrl.value)
        assertEquals("https://books.example/library/api/health", valid.baseUrl.resolveApiPath("/api/health"))
    }

    @Test
    fun preservesPathCaseWithoutLowercasingTheAuthorityAsAWhole() {
        val valid = assertIs<ServerBaseUrlParseResult.Valid>(
            ServerBaseUrl.parse("https://BOOKS.example/LibraryRoot"),
        )
        assertEquals("https://books.example/LibraryRoot", valid.baseUrl.value)
    }

    @Test
    fun rejectsUnsafeOrAmbiguousAuthorities() {
        listOf(
            "https:///missing-host",
            "https://example.com:0",
            "https://example.com:65536",
            "https://example.com:not-a-port",
            "https://user@example.com",
            "https://例子.测试",
            "https://bad..example",
            "https://-bad.example",
            "https://example.com\\evil",
            "https://example.com\u0001/path",
        ).forEach { raw ->
            assertIs<ServerBaseUrlParseResult.Invalid>(ServerBaseUrl.parse(raw), raw)
        }
    }
}
