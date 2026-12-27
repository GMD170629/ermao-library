package com.ermao.library.shared.modules.reader.infrastructure

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiRequest
import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.modules.reader.application.ReaderNoteSyncPort
import com.ermao.library.shared.modules.reader.domain.ReaderLibraryNote
import com.ermao.library.shared.modules.reader.domain.ReaderNoteChange
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.Serializable

internal class KtorReaderNoteSyncPort(
    private val profile: ServerProfile,
    private val createClient: (ServerProfile) -> ApiClient,
) : ReaderNoteSyncPort {
    override suspend fun changes(resourceId: String, after: Long): List<ReaderNoteChange>? =
        perform(ApiRequest(
            method = ApiMethod.Get,
            apiPath = path(resourceId),
            queryParameters = mapOf("after" to listOf(after.toString())),
            responseDeserializer = NoteRows.serializer(),
        ))?.items

    override suspend fun put(resourceId: String, change: ReaderNoteChange): ReaderNoteChange? =
        perform(ApiRequest(
            method = ApiMethod.Put,
            apiPath = path(resourceId),
            requestBody = readerV5ServerWireJson.encodeToString(change),
            responseDeserializer = NoteRows.serializer(),
        ))?.items?.singleOrNull()

    override suspend fun library(): List<ReaderLibraryNote>? =
        perform(ApiRequest(
            method = ApiMethod.Get,
            apiPath = "/api/reader/v5/annotations",
            responseDeserializer = LibraryRows.serializer(),
        ))?.items

    private fun path(resourceId: String) = "/api/reader/v5/resources/${resourceId.encodeURLPathPart()}/annotations"

    private suspend fun <T> perform(request: ApiRequest<T>): T? {
        val client = createClient(profile)
        return try {
            when (val result = client.execute(request)) {
                is ApiResult.Success -> result.value
                is ApiResult.Failure -> null
            }
        } finally {
            client.close()
        }
    }
}

@Serializable
private data class NoteRows(val items: List<ReaderNoteChange>)

@Serializable
private data class LibraryRows(val items: List<ReaderLibraryNote>)
