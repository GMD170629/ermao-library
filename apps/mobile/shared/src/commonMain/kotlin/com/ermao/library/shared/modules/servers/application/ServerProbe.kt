package com.ermao.library.shared.modules.servers.application

import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.modules.servers.domain.ServerCompatibilityDecision
import com.ermao.library.shared.modules.servers.domain.ServerProfile

fun interface ServerProbe {
    suspend fun probe(profile: ServerProfile): ServerProbeResult
}

sealed interface ServerProbeResult {
    data class Compatible(val serverIdentity: String) : ServerProbeResult

    data class Failure(
        val error: AppError,
        val decision: ServerCompatibilityDecision.Incompatible? = null,
    ) : ServerProbeResult {
        // An arbitrary HTTP error code is never evidence of a version mismatch.
        val versionMismatch: String?
            get() = when (decision?.reasonCode) {
                "UNSUPPORTED_PROTOCOL_VERSION", "CLIENT_UPDATE_REQUIRED",
                "UNSUPPORTED_READER_SCHEMA", "UNSUPPORTED_LIBRARY_SCHEMA" -> decision.reasonCode
                else -> null
            }
    }
}
