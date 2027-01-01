package com.ermao.library.shared.modules.updates

import com.ermao.library.shared.modules.downloads.DownloadRules
import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiRequest
import com.ermao.library.shared.core.network.ApiResult
import kotlinx.serialization.Serializable

internal val stableVersion = Regex("""(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})""")
private val digest = Regex("[a-f0-9]{64}")

enum class UpdateAction { Offer, WaitForWifi, Download }

@Serializable
data class MobileUpdatePreferences(
    val autoCheck: Boolean = true,
    val autoDownload: Boolean = true,
    val wifiOnly: Boolean = true,
    val notifyReady: Boolean = true,
) {
    fun action(manual: Boolean, wifi: Boolean): UpdateAction = when {
        manual -> UpdateAction.Download
        !autoDownload -> UpdateAction.Offer
        DownloadRules.needsWifi(wifiOnly, wifi) -> UpdateAction.WaitForWifi
        else -> UpdateAction.Download
    }
}

@Serializable
data class MobileArtifact(val size: Long, val sha256: String) {
    init {
        require(size in 1..512L * 1024 * 1024 && digest.matches(sha256))
    }
}

@Serializable
data class MobilePiece(val offset: Long, val size: Long)

@Serializable
data class MobilePlan(val id: String, val sha256: String, val size: Long, val pieces: List<MobilePiece>) {
    val downloadSize: Long get() = pieces.sumOf { if (it.offset == -1L) it.size else 0L }

    internal fun validate(target: MobileArtifact, sourceSize: Long) {
        require(digest.matches(id) && sha256 == target.sha256 && size == target.size)
        var remaining = size
        for (piece in pieces) {
            require(piece.size in 1..remaining)
            require(piece.offset == -1L || piece.offset in 0..(sourceSize - piece.size))
            remaining -= piece.size
        }
        require(remaining == 0L)
    }
}

class MobileTransfer internal constructor(
    val plan: MobilePlan,
    val apiPath: String,
    val resumable: Boolean,
)

internal fun androidFullTransfer(version: String, part: String, target: MobileArtifact): MobileTransfer {
    val full = MobilePlan(target.sha256, target.sha256, target.size, listOf(MobilePiece(-1, target.size)))
    return MobileTransfer(full, "/api/updates/android/$version/$part", false)
}

internal suspend fun ApiClient.mobileTransfer(
    version: String, part: String, target: MobileArtifact, source: String?, sourceSize: Long,
): MobileTransfer {
    require(stableVersion.matches(version))
    require(if (source == null) sourceSize == 0L else digest.matches(source) && sourceSize > 0)
    val path = "/api/updates/mobile/$version/$part/${source ?: "full"}"
    val request = ApiRequest(ApiMethod.Get, "$path/plan", MobilePlan.serializer())
    val result = if (part == "ipa") execute(request) else executeIfPresent(request)
        ?: return androidFullTransfer(version, part, target)
    val plan = result.required()
    plan.validate(target, sourceSize)
    return MobileTransfer(plan, "$path/data/${plan.id}", true)
}

@Serializable
private data class ReleaseNotes(val markdown: String)

internal suspend fun ApiClient.releaseNotes(version: String, chinese: Boolean): String {
    val body = execute(ApiRequest(
        ApiMethod.Get, "/api/updates/releases/$version/notes", ReleaseNotes.serializer(),
    )).required().markdown
    val marker = "<!-- shuku:locale=${if (chinese) "zh-CN" else "en-US"}:"
    return body.substringAfter("${marker}start -->", "").substringBefore("${marker}end -->", "")
        .trim().replace(Regex("(?m)^## "), "")
}

internal fun <T> ApiResult<T>.required(): T = when (this) {
    is ApiResult.Success -> value
    is ApiResult.Failure -> throw IllegalStateException(error.code, error.cause)
}
