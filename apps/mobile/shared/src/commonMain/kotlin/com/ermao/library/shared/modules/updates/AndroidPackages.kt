package com.ermao.library.shared.modules.updates

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiRequest
import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.modules.downloads.DownloadByteSinkSession
import com.ermao.library.shared.modules.downloads.KtorDownloadsGateway
import kotlinx.serialization.Serializable

enum class AndroidPart(val key: String) {
    Base("base"), Ocr("ocr"), Translate("translate"),
}

private val stableVersion = Regex("""(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})""")
private val digest = Regex("[a-f0-9]{64}")

@Serializable
data class AndroidArtifact(val size: Long, val sha256: String) {
    init {
        require(size in 1..512L * 1024 * 1024 && digest.matches(sha256))
    }
}

@Serializable
data class AndroidRelease(
    val version: String,
    val code: Int,
    val base: AndroidArtifact,
    val ocr: AndroidArtifact,
    val translate: AndroidArtifact,
) {
    init {
        require(stableVersion.matches(version) && code in 1..2_100_000_000)
    }

    fun artifact(part: AndroidPart): AndroidArtifact = when (part) {
        AndroidPart.Base -> base
        AndroidPart.Ocr -> ocr
        AndroidPart.Translate -> translate
    }

    fun plan(
        part: AndroidPart,
        installed: Set<AndroidPart>,
        currentVersion: String,
        currentCode: Int,
    ): List<AndroidPart> {
        require(AndroidPart.Base !in installed)
        return if (part == AndroidPart.Base) {
            require(code > currentCode)
            listOf(part) + installed.sortedBy { it.key }
        } else {
            require(currentCode == code && currentVersion == version && part !in installed)
            listOf(part)
        }
    }
}

@Serializable
private data class ReleaseNotes(val markdown: String)

/** Only a signed-in library server is contacted. No URL is taken from a release document. */
class AndroidPackageClient(private val api: ApiClient) {
    private val transfers = KtorDownloadsGateway(api)

    suspend fun release(version: String? = null): AndroidRelease {
        require(version == null || stableVersion.matches(version))
        val release = api.execute(ApiRequest(
            ApiMethod.Get, "/api/updates/android/${version ?: "latest"}", AndroidRelease.serializer(),
        )).required()
        require(version == null || release.version == version)
        return release
    }

    suspend fun notes(release: AndroidRelease, chinese: Boolean): String {
        val body = api.execute(ApiRequest(
            ApiMethod.Get, "/api/updates/releases/${release.version}/notes", ReleaseNotes.serializer(),
        )).required().markdown
        val marker = "<!-- shuku:locale=${if (chinese) "zh-CN" else "en-US"}:"
        return body.substringAfter("${marker}start -->", "").substringBefore("${marker}end -->", "")
            .trim().replace(Regex("(?m)^## "), "")
    }

    suspend fun download(
        release: AndroidRelease,
        part: AndroidPart,
        begin: suspend () -> DownloadByteSinkSession,
        progress: (Long) -> Unit,
    ) {
        transfers.transferFile(
            apiPath = "/api/updates/android/${release.version}/${part.key}",
            totalBytes = release.artifact(part).size,
            sourceModifiedAtMillis = null, resumeFromBytes = 0,
            preservePartialOnCancellation = false, begin = begin, progress = progress,
        )
    }

    private fun <T> ApiResult<T>.required(): T = when (this) {
        is ApiResult.Success -> value
        is ApiResult.Failure -> throw IllegalStateException(error.code, error.cause)
    }

    fun close() = api.close()
}
