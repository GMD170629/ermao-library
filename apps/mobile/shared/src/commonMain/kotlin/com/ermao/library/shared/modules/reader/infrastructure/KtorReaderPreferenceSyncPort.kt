package com.ermao.library.shared.modules.reader.infrastructure

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiMultipartFile
import com.ermao.library.shared.core.network.ApiMultipartRequest
import com.ermao.library.shared.core.network.ApiRequest
import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.modules.reader.application.ReaderPreferenceSyncPort
import com.ermao.library.shared.modules.reader.domain.ReaderDeviceSnapshot
import com.ermao.library.shared.modules.reader.domain.ReaderSourceDevice
import com.ermao.library.shared.modules.reader.domain.ReaderPreferenceDelta
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString

internal class KtorReaderPreferenceSyncPort(
    private val profile: ServerProfile,
    private val createClient: (ServerProfile) -> ApiClient,
) : ReaderPreferenceSyncPort {
    private suspend fun <T> request(call: suspend (ApiClient) -> ApiResult<T>): T? {
        val client = createClient(profile)
        return try {
            when (val result = call(client)) {
                is ApiResult.Success -> result.value
                is ApiResult.Failure -> null
            }
        } finally {
            client.close()
        }
    }

    private val devicesPath = "/api/reader/v5/device-settings"

    override suspend fun devices() = request { client ->
        client.execute(ApiRequest(
            method = ApiMethod.Get, apiPath = devicesPath,
            responseDeserializer = ListSerializer(ReaderSourceDevice.serializer()),
        ))
    }

    override suspend fun snapshot(id: String) = request { client ->
        client.execute(ApiRequest(
            method = ApiMethod.Get, apiPath = devicesPath + "/" + id.encodeURLPathPart(),
            responseDeserializer = ReaderDeviceSnapshot.serializer(),
        ))
    }

    override suspend fun publish(id: String, value: ReaderDeviceSnapshot) = request { client ->
        client.execute(ApiRequest(
            method = ApiMethod.Put, apiPath = devicesPath + "/" + id.encodeURLPathPart(),
            responseDeserializer = ListSerializer(String.serializer()),
            requestBody = readerV5ServerWireJson.encodeToString(value),
        ))
    }

    override suspend fun exchange(resourceId: String, patch: ReaderPreferenceDelta?) = request { client ->
        client.execute(ApiRequest(
            method = if (patch == null) ApiMethod.Get else ApiMethod.Put,
            apiPath = "/api/reader/v5/resources/${resourceId.encodeURLPathPart()}/preferences",
            responseDeserializer = ReaderPreferenceDelta.serializer(),
            requestBody = patch?.let { readerV5ServerWireJson.encodeToString(it) },
        ))
    }

    private fun path(id: String) = "/api/reader/v5/preference-files/${id.encodeURLPathPart()}"

    override suspend fun download(id: String) = request { client ->
        client.loadAuthenticatedBinary(path(id), maximumBytes = Int.MAX_VALUE)
    }?.bytes

    override suspend fun upload(id: String, bytes: ByteArray) = request { client ->
        client.executeMultipart(ApiMultipartRequest(
            method = ApiMethod.Put,
            apiPath = path(id),
            responseDeserializer = Boolean.serializer(),
            file = ApiMultipartFile("file", id, "application/octet-stream", bytes),
        ))
    } == true
}
