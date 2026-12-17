package com.ermao.library.shared.modules.servers.application

import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult

/** Interactive entry accepts shorthand. Persisted profiles and invitations still use complete URLs. */
fun resolveLoginAddress(input: String): ServerBaseUrl? {
    val text = input.trim().trimEnd('/')
    if (text.isEmpty()) return null
    val explicitScheme = "://" in text
    val url = if (explicitScheme) text else "https://$text"
    val parsed = (ServerBaseUrl.parse(url) as? ServerBaseUrlParseResult.Valid)?.baseUrl ?: return null
    if (!explicitScheme && parsed.isPrivateAddress() && !parsed.isFnosGateway) {
        val local = if (text.substringBefore('/').endsWith(":443")) parsed
            else (ServerBaseUrl.parse("http://$text") as? ServerBaseUrlParseResult.Valid)?.baseUrl
        return local
    }
    return parsed
}

/** Network type is a sorting hint. Every route still goes through the server probe. */
internal fun List<ServerBaseUrl>.orderedRoutes(preferLocal: Boolean): List<ServerBaseUrl> =
    distinct().sortedBy { if (it.isPrivateAddress() == preferLocal) 0 else 1 }

private fun ServerBaseUrl.isPrivateAddress(): Boolean {
    val host = hostName
    if (host == "localhost" || host.endsWith(".local") || host == "::1") return true
    if (':' in host) return host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80:")
    val parts = host.split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4) return false
    return parts[0] == 10 || parts[0] == 127 || (parts[0] == 192 && parts[1] == 168) ||
        (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 169 && parts[1] == 254)
}
