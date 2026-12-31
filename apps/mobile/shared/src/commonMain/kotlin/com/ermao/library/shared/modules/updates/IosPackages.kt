package com.ermao.library.shared.modules.updates

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiRequest
import io.ktor.client.plugins.cookies.cookies
import io.ktor.http.Url
import io.ktor.http.renderCookieHeader
import kotlinx.serialization.Serializable

@Serializable
data class IosRelease(val version: String, val ipa: MobileArtifact) {
    init { require(stableVersion.matches(version)) }

    fun newerThan(current: String): Boolean {
        if (!stableVersion.matches(current)) return false
        val installed = current.split('.').map(String::toInt)
        for ((index, part) in version.split('.').withIndex()) {
            val difference = part.toInt() - installed[index]
            if (difference != 0) return difference > 0
        }
        return false
    }
}

/** Only the native background session needs these headers. Never persist them in a task description. */
class IosUpdateRequest internal constructor(
    val plan: MobilePlan, val url: String, val cookie: String,
)

class IosPackageClient internal constructor(private val api: ApiClient) {
    @Throws(Exception::class)
    suspend fun latest(): IosRelease = api.execute(
        ApiRequest(ApiMethod.Get, "/api/updates/ios/latest", IosRelease.serializer()),
    ).required()

    @Throws(Exception::class)
    suspend fun notes(release: IosRelease, chinese: Boolean): String =
        api.releaseNotes(release.version, chinese)

    @Throws(Exception::class)
    suspend fun request(release: IosRelease, source: String?, sourceSize: Long): IosUpdateRequest {
        val transfer = api.mobileTransfer(release.version, "ipa", release.ipa, source, sourceSize)
        val url = api.resolveAuthenticatedApiPath(transfer.apiPath)
        val cookies = api.authenticatedHttpClient().cookies(Url(url))
        return IosUpdateRequest(transfer.plan, url, cookies.joinToString("; ") { renderCookieHeader(it) })
    }

    fun close() = api.close()
}
