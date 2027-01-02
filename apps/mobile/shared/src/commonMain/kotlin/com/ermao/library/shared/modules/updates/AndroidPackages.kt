package com.ermao.library.shared.modules.updates

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiRequest
import com.ermao.library.shared.modules.downloads.DownloadByteSinkSession
import com.ermao.library.shared.modules.downloads.KtorDownloadsGateway
import kotlinx.serialization.Serializable

enum class AndroidPart(val key: String) {
    Base("base"), Ocr("ocr"), Translate("translate"),
}

@Serializable
data class AndroidRelease(
    val version: String,
    val code: Int,
    val base: MobileArtifact,
    val ocr: MobileArtifact,
    val translate: MobileArtifact,
) {
    init {
        require(stableVersion.matches(version) && code in 1..2_100_000_000)
    }

    fun artifact(part: AndroidPart): MobileArtifact = when (part) {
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

/** The signed-in library provides release metadata. No URL is taken from a release document. */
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

    suspend fun notes(release: AndroidRelease, chinese: Boolean): String =
        api.releaseNotes(release.version, chinese)

    suspend fun transfer(release: AndroidRelease, part: AndroidPart, source: String?, sourceSize: Long) =
        api.mobileTransfer(release.version, part.key, release.artifact(part), source, sourceSize)

    suspend fun download(
        release: AndroidRelease,
        part: AndroidPart,
        begin: suspend () -> DownloadByteSinkSession,
        progress: (Long) -> Unit,
    ) {
        if (part != AndroidPart.Base) {
            return downloadPinnedComponent(release.artifact(part), begin, progress)
        }
        download(androidFullTransfer(release.version, part.key, release.artifact(part)), 0, begin, progress)
    }

    suspend fun download(
        transfer: MobileTransfer,
        resumeFrom: Long,
        begin: suspend () -> DownloadByteSinkSession,
        progress: (Long) -> Unit,
    ) {
        require(resumeFrom in 0 until transfer.plan.downloadSize && (transfer.resumable || resumeFrom == 0L))
        transfers.transferFile(
            apiPath = transfer.apiPath, totalBytes = transfer.plan.downloadSize,
            sourceModifiedAtMillis = null, resumeFromBytes = resumeFrom,
            preservePartialOnCancellation = transfer.resumable, begin = begin, progress = progress,
        )
    }

    fun close() = api.close()
}
