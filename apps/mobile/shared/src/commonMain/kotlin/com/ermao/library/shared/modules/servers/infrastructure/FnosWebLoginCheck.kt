package com.ermao.library.shared.modules.servers.infrastructure

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiClientFactory
import com.ermao.library.shared.core.network.InMemoryCookieVault
import com.ermao.library.shared.core.network.saveFnosSession
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode
import kotlinx.coroutines.CancellationException

/** Owned by one transient browser. Only the normal sign-in flow persists a verified session. */
class FnosWebLoginCheck internal constructor(
    address: String,
    private val clientFor: (InMemoryCookieVault, ServerProfile) -> ApiClient,
) {
    constructor(address: String) : this(address, { vault, profile -> ApiClientFactory(vault).createProbe(profile) })

    private val base = (ServerBaseUrl.parse(address) as? ServerBaseUrlParseResult.Valid)?.baseUrl
        ?.takeIf { it.isFnosGateway && it.origin.startsWith("https://") }
    private var rejected: String? = null

    @Throws(CancellationException::class)
    suspend fun verify(header: String): Boolean {
        val url = base ?: return false
        if (header.isBlank() || header == rejected) return false
        val vault = InMemoryCookieVault()
        val profile = ServerProfile("web", url.hostName, url, "pending", false, TlsMode.SystemTrust)
        if (!vault.saveFnosSession(profile, header)) return false
        val probe = KtorServerProbe { clientFor(vault, it) }
        val error = probe.healthError(profile)
        if (error?.code == "FNOS_LOGIN_REQUIRED" || error?.code == "FNOS_UNEXPECTED_PAGE") rejected = header
        return error == null
    }
}
