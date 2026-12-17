package com.ermao.library.shared.core.network

import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import io.ktor.http.CookieEncoding

internal fun fnosCookieKey(profileId: String) = "fnos-$profileId"

/** Only cookies selected by the OS for this exact gateway may cross the WebView boundary. */
internal suspend fun CookieVault.saveFnosSession(profile: ServerProfile, header: String): Boolean {
    val url = profile.baseUrl
    if (!url.isFnosGateway || !url.origin.startsWith("https://")) return false
    val cookies = header.split(';').mapNotNull { piece ->
        val name = piece.substringBefore('=').trim()
        val value = piece.substringAfter('=', "").trim()
        if (name.isBlank() || name.startsWith("shuku_") || value.isEmpty() ||
            piece.any { it == '\r' || it == '\n' }
        ) return@mapNotNull null
        PersistedCookie(
            name, value, CookieEncoding.RAW.name, currentEpochMillis(), null, "https", url.hostName,
            null, url.basePath, true, true, emptyMap(), url.value,
        )
    }
    if (cookies.isEmpty()) return false
    mutate(fnosCookieKey(profile.id)) { previous ->
        previous.filterNot { it.deployment == url.value } + cookies
    }
    return true
}

internal suspend fun CookieVault.forgetFnosSession(profileId: String, address: ServerBaseUrl) {
    mutate(fnosCookieKey(profileId)) { cookies -> cookies.filterNot { it.deployment == address.value } }
}

/** Cookies from earlier releases belong exclusively to the then-current deployment. */
internal suspend fun CookieVault.scopeLegacySession(profile: ServerProfile): List<PersistedCookie> {
    val stored = load(profile.id)
    if (stored.none { it.deployment == null }) return stored
    return mutate(profile.id) { cookies ->
        cookies.map { if (it.deployment == null) it.copy(deployment = profile.baseUrl.value) else it }
    }
}
