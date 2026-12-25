package com.ermao.library.shared.modules.auth.application

import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.modules.auth.PairingObserver
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import kotlin.time.TimeSource
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

data class FnosAccount(val supported: Boolean, val bound: Boolean, val subject: String?, val username: String?) {
    internal fun signInError(base: ServerBaseUrl): AppError? = when {
        !supported || subject == null -> mobileError("FNOS_IDENTITY_UNAVAILABLE", "baseUrl" to base.value)
        !bound -> mobileError("FNOS_BINDING_REQUIRED", "baseUrl" to base.value, "username" to username.orEmpty())
        else -> null
    }
}
data class PairApplication(val applicationId: String, val code: String, val pollIntervalMs: Long, val remainingMs: Long)
class PairProof(val verifier: String, val challenge: String)
class Exchange(val invitationId: String, val applicationId: String, val verifier: String)

/** One connection scope from join through exchange or cancellation. */
interface PairingChannel : AutoCloseable {
    fun createProof(): PairProof
    suspend fun join(invitation: String, device: String, challenge: String): ApiResult<PairApplication>
    suspend fun status(exchange: Exchange): ApiResult<String>
    suspend fun exchange(exchange: Exchange): ApiResult<String>
    suspend fun cancel(exchange: Exchange): ApiResult<Unit>
}

interface MobileGrantGateway {
    fun pairing(profile: ServerProfile): PairingChannel
    suspend fun fnosStatus(profile: ServerProfile): ApiResult<FnosAccount>
    suspend fun fnosLogin(profile: ServerProfile, subject: String): ApiResult<String>
    suspend fun bind(profile: ServerProfile, subject: String, userId: String): ApiResult<Unit>
}

@Serializable
private class InvitationPayload(
    val v: Int,
    val kind: String,
    val invitationId: String,
    val serverIdentity: String,
    val endpoints: List<String>,
)

internal class PhoneInvitation(
    val id: String,
    val server: String,
    val endpoints: List<ServerBaseUrl>,
) {
    companion object {
        fun parse(text: String): PhoneInvitation? {
            val payload = try {
                Json.decodeFromString<InvitationPayload>(text.trim())
            } catch (_: SerializationException) {
                return null
            }
            if (payload.v != 1 || payload.kind != "ermao.pair" || payload.serverIdentity.isBlank() ||
                !Regex("[A-Za-z0-9_-]{43}").matches(payload.invitationId) || payload.endpoints.isEmpty()
            ) return null
            val urls = payload.endpoints.map {
                (ServerBaseUrl.parse(it) as? ServerBaseUrlParseResult.Valid)?.baseUrl ?: return null
            }.distinct()
            return PhoneInvitation(payload.invitationId, payload.serverIdentity, urls)
        }
    }
}

internal fun AppError.canRetryRoute(): Boolean = kind == AppErrorKind.NetworkUnavailable ||
    kind == AppErrorKind.Timeout || kind == AppErrorKind.ServiceUnavailable || kind == AppErrorKind.ServerFailure

internal fun AppError.needsFnosSession() = code == "FNOS_LOGIN_REQUIRED"

internal fun mobileError(code: String, vararg parameters: Pair<String, String>) = AppError(
    AppErrorKind.InvalidRequest, code, parameters = mapOf(*parameters),
)

/** One verifier per phone. Only the short comparison code leaves this operation for display. */
internal class PhoneGrant(
    private val gateway: PairingChannel,
    private val invitation: PhoneInvitation,
    private val device: String,
    private val observer: PairingObserver,
) {
    private var active: Exchange? = null

    suspend fun authorize(): ApiResult<String?> {
        val proof = gateway.createProof()
        val application = when (val joined = gateway.join(invitation.id, device, proof.challenge)) {
            is ApiResult.Failure -> return joined
            is ApiResult.Success -> joined.value
        }
        val request = Exchange(invitation.id, application.applicationId, proof.verifier)
        active = request
        val started = TimeSource.Monotonic.markNow()
        observer.onCode(application.code)
        var uncertain: ApiResult.Failure? = null
        while (true) {
            val available = application.remainingMs - started.elapsedNow().inWholeMilliseconds
            if (available <= 0 && uncertain == null) {
                return ApiResult.Failure(mobileError("PAIR_EXPIRED"))
            }
            delay(minOf(application.pollIntervalMs, available.coerceAtLeast(0)))
            when (val status = gateway.status(request)) {
                is ApiResult.Failure -> {
                    if (!status.error.canRetryRoute() || status.error.needsFnosSession() ||
                        started.elapsedNow().inWholeMilliseconds >= application.remainingMs
                    ) return status
                }
                is ApiResult.Success -> when (status.value) {
                    "waiting" -> if (uncertain != null) return uncertain else continue
                    "approved" -> {
                        // Never repeat a write after an ambiguous response.
                        if (uncertain != null) return uncertain
                        when (val issued = gateway.exchange(request)) {
                            is ApiResult.Success -> return issued
                            is ApiResult.Failure -> {
                                if (!issued.error.canRetryRoute()) return issued
                                uncertain = issued
                            }
                        }
                    }
                    "consumed" -> {
                        // /me must still verify the new cookie before any profile is committed.
                        if (uncertain != null) return ApiResult.Success(null)
                        return ApiResult.Failure(mobileError("PAIR_CLOSED"))
                    }
                    "rejected", "expired", "cancelled" -> {
                        active = null
                        return ApiResult.Failure(mobileError("PAIR_" + status.value.uppercase()))
                    }
                    else -> return ApiResult.Failure(mobileError("PAIR_FAILED"))
                }
            }
        }
    }

    suspend fun finish(delivered: Boolean) {
        try {
            val request = active
            active = null
            if (!delivered && request != null) withContext(NonCancellable) { gateway.cancel(request) }
        } finally {
            gateway.close()
        }
    }
}
