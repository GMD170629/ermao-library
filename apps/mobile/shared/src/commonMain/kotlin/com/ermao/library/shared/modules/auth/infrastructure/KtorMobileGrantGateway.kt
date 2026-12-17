package com.ermao.library.shared.modules.auth.infrastructure

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiRequest
import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.modules.auth.application.Exchange
import com.ermao.library.shared.modules.auth.application.FnosAccount
import com.ermao.library.shared.modules.auth.application.MobileGrantGateway
import com.ermao.library.shared.modules.auth.application.PairApplication
import com.ermao.library.shared.modules.auth.application.PairingChannel
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer

internal class KtorMobileGrantGateway(
    private val provider: (ServerProfile) -> ApiClient,
    private val probeProvider: (ServerProfile) -> ApiClient,
) : MobileGrantGateway {
    override fun pairing(profile: ServerProfile): PairingChannel =
        KtorPairingChannel(provider(profile), profile.serverIdentity)

    override suspend fun fnosStatus(profile: ServerProfile) =
        request<FnosWire, FnosAccount>(profile, "/api/auth/fnos/status") {
            if (it.supported && (it.username.isNullOrBlank() || !Regex("[0-9a-f]{64}").matches(it.subject.orEmpty()))) {
                null
            } else FnosAccount(it.supported, it.bound, it.subject, it.username)
        }

    override suspend fun fnosLogin(profile: ServerProfile, subject: String) =
        request<ReceiptWire, String>(profile, "/api/auth/fnos/login", buildJsonObject {
            put("subject", subject)
        }.toString()) { it.userId.takeIf(String::isNotBlank) }

    override suspend fun bind(profile: ServerProfile, subject: String, userId: String) =
        request<AcceptedWire, Unit>(profile, "/api/auth/fnos/bind", buildJsonObject {
            put("subject", subject)
            put("userId", userId)
        }.toString()) { if (it.accepted) Unit else null }

    private suspend inline fun <reified W, T : Any> request(
        profile: ServerProfile,
        path: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        crossinline read: (W) -> T?,
    ): ApiResult<T> = withAuthClient(if (body == null) probeProvider else provider, profile) { client ->
        client.request<W, T>(path, body, headers, read)
    }
}

private class KtorPairingChannel(private val client: ApiClient, private val serverIdentity: String) : PairingChannel {
    override fun createProof() = newPairProof()

    override suspend fun join(invitation: String, device: String, challenge: String) =
        client.request<JoinWire, PairApplication>("/api/auth/pair/join", buildJsonObject {
            put("invitationId", invitation)
            put("serverIdentity", serverIdentity)
            put("device", device)
            put("challenge", challenge)
        }.toString()) { wire ->
            if (!Regex("[A-Za-z0-9_-]{43}").matches(wire.applicationId) ||
                !Regex("[0-9]{6}").matches(wire.code) || wire.pollIntervalMs <= 0 ||
                wire.remainingMs <= 0 || wire.device != device
            ) null else PairApplication(wire.applicationId, wire.code, wire.pollIntervalMs, wire.remainingMs)
        }

    override suspend fun status(exchange: Exchange) =
        client.request<StatusWire, String>("/api/auth/pair/status", headers = mapOf(
            "X-Ermao-Invitation" to exchange.invitationId, "X-Ermao-Application" to exchange.applicationId,
        )) { it.state }

    override suspend fun exchange(exchange: Exchange) =
        client.request<ReceiptWire, String>("/api/auth/pair/exchange", exchange.body()) {
            it.userId.takeIf(String::isNotBlank)
        }

    override suspend fun cancel(exchange: Exchange) =
        client.request<AcceptedWire, Unit>("/api/auth/pair/cancel", exchange.body()) {
            if (it.accepted) Unit else null
        }

    private fun Exchange.body() = buildJsonObject {
        put("invitationId", invitationId)
        put("applicationId", applicationId)
        put("verifier", verifier)
    }.toString()

    override fun close() = client.close()
}

private suspend inline fun <reified W, T : Any> ApiClient.request(
    path: String,
    body: String? = null,
    headers: Map<String, String> = emptyMap(),
    crossinline read: (W) -> T?,
): ApiResult<T> {
    val request = ApiRequest(
        if (body == null) ApiMethod.Get else ApiMethod.Post,
        path, serializer<W>(), requestBody = body, headers = headers,
    )
    return when (val result = execute(request)) {
        is ApiResult.Failure -> result
        is ApiResult.Success -> read(result.value)?.let { ApiResult.Success(it, result.metadata) }
            ?: ApiResult.Failure(AppError(AppErrorKind.ProtocolViolation, "LOGIN_RESPONSE_INVALID"))
    }
}

@Serializable
private data class JoinWire(
    val applicationId: String, val code: String, val device: String,
    val pollIntervalMs: Long, val remainingMs: Long,
)

@Serializable
private data class StatusWire(val state: String)

@Serializable
private data class ReceiptWire(val userId: String)

@Serializable
private data class AcceptedWire(val accepted: Boolean)

@Serializable
private data class FnosWire(
    val supported: Boolean,
    val bound: Boolean,
    val subject: String? = null,
    val username: String? = null,
)
