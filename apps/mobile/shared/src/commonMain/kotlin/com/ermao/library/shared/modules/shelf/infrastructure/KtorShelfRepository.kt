package com.ermao.library.shared.modules.shelf.infrastructure

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiClientFactory
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiRequest
import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.shelf.application.ShelfRepository
import com.ermao.library.shared.modules.shelf.domain.BookShelfChanges
import com.ermao.library.shared.modules.shelf.domain.BookShelfSelection
import com.ermao.library.shared.modules.shelf.domain.ShelfError
import com.ermao.library.shared.modules.shelf.domain.ShelfErrorKind
import com.ermao.library.shared.modules.shelf.domain.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.domain.ShelfResult
import com.ermao.library.shared.modules.shelf.domain.ShelfSummary
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

class KtorShelfRepository(
    private val clientProvider: (ServerProfile) -> ApiClient,
) : ShelfRepository {
    constructor(clients: ApiClientFactory) : this(clients::create)

    override suspend fun loadShelves(
        context: ShelfRequestContext,
        bookId: String,
    ): ShelfResult<BookShelfSelection> {
        if (bookId.isBlank()) return protocolFailure("BOOK_ID_MISSING")
        val client = clientProvider(context.profile)
        try {
            val navigation = client.execute(
                ApiRequest(
                    ApiMethod.Get, "/api/shelves/navigation", JsonObject.serializer(),
                    queryParameters = mapOf("bookId" to listOf(bookId)),
                ),
            )
            // Protocol 3: servers before navigation return a route 404. Servers
            // before book projections ignore bookId and return the old shelves list.
            // Retire both adapters when these protocol 3 versions leave support.
            val result = if (navigation is ApiResult.Failure &&
                navigation.error.kind == AppErrorKind.NotFoundOrUnavailable &&
                navigation.error.code in setOf("HTTP_404", "NOT_FOUND")
            ) {
                client.execute(ApiRequest(ApiMethod.Get, "/api/shelves", JsonObject.serializer()))
            } else navigation
            val data = when (result) {
                is ApiResult.Failure -> return ShelfResult.Failure(result.error.toShelfError())
                is ApiResult.Success -> result.value
            }
            if ("memberships" !in data) {
                val shelves = data["shelves"] as? JsonArray ?: return protocolFailure("SHELVES_MISSING")
                return loadLegacySelection(client, context, bookId, shelves)
            }
            val rows = data["memberships"] as? JsonArray ?: return protocolFailure("SHELF_MEMBERSHIPS_INVALID")
            val seen = mutableSetOf<String>()
            val shelves = rows.map { element ->
                val row = element as? JsonObject ?: return protocolFailure("SHELF_INVALID")
                val id = row.text("id") ?: return protocolFailure("SHELF_ID_MISSING")
                if (!seen.add(id)) return protocolFailure("DUPLICATE_SHELF_ID")
                val name = row.text("name") ?: return protocolFailure("SHELF_NAME_MISSING")
                val contains = (row["containsBook"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                    ?: return protocolFailure("SHELF_MEMBERSHIP_MISSING")
                ShelfSummary(id, name, contains)
            }
            return ShelfResult.Content(BookShelfSelection(context, bookId, shelves, supportsAtomicChanges = true))
        } finally {
            client.close()
        }
    }

    override suspend fun saveMemberships(
        context: ShelfRequestContext,
        selection: BookShelfSelection,
        selectedShelfIds: Set<String>,
    ): ShelfResult<Unit> {
        if (context != selection.context) return protocolFailure("SHELF_CONTEXT_CHANGED")
        val changes = selection.changes(selectedShelfIds) ?: return protocolFailure("UNKNOWN_SHELF")
        val count = changes.add.size + changes.remove.size
        if (count == 0) return ShelfResult.Content(Unit)
        val client = clientProvider(context.profile)
        try {
            if (!selection.supportsAtomicChanges) {
                return saveLegacySelection(client, selection.bookId, changes)
            }
            return submit(
                client,
                ApiRequest(
                    ApiMethod.Patch, "/api/books/${selection.bookId.encodeURLPathPart()}/shelf-memberships",
                    JsonObject.serializer(),
                    requestBody = Json.encodeToString(BookShelfChangesWire(changes.add, changes.remove)),
                ),
                count,
            )
        } finally {
            client.close()
        }
    }

    private suspend fun loadLegacySelection(
        client: ApiClient,
        context: ShelfRequestContext,
        bookId: String,
        rows: JsonArray,
    ): ShelfResult<BookShelfSelection> {
        // Older servers cannot check one book. Keep only one member list in
        // flight, and never fetch smart rules or collection details.
        val shelves = mutableListOf<ShelfSummary>()
        val seen = mutableSetOf<String>()
        for (element in rows) {
            val row = element as? JsonObject ?: return protocolFailure("SHELF_INVALID")
            when (row.text("kind")) {
                "SMART", "COLLECTION" -> continue
                "STATIC" -> Unit
                else -> return protocolFailure("SHELF_KIND_INVALID")
            }
            val id = row.text("id") ?: return protocolFailure("SHELF_ID_MISSING")
            if (!seen.add(id)) return protocolFailure("DUPLICATE_SHELF_ID")
            val name = row.text("name") ?: return protocolFailure("SHELF_NAME_MISSING")
            currentCoroutineContext().ensureActive()
            val result = client.execute(
                ApiRequest(
                    ApiMethod.Get, "/api/shelves/${id.encodeURLPathPart()}", JsonObject.serializer(),
                    queryParameters = mapOf("includeBookIds" to listOf("true"), "pageSize" to listOf("1")),
                ),
            )
            val shelf = when (result) {
                is ApiResult.Failure -> return ShelfResult.Failure(result.error.toShelfError())
                is ApiResult.Success -> result.value["shelf"] as? JsonObject ?: return protocolFailure("SHELF_MISSING")
            }
            if (shelf.text("id") != id || shelf.text("kind") != "STATIC") return protocolFailure("SHELF_CHANGED")
            val ids = shelf["bookIds"] as? JsonArray ?: return protocolFailure("SHELF_BOOK_IDS_MISSING")
            var contains = false
            for (value in ids) {
                if (value !is JsonPrimitive || !value.isString || value.content.isBlank()) {
                    return protocolFailure("SHELF_BOOK_IDS_INVALID")
                }
                if (value.content == bookId) contains = true
            }
            shelves += ShelfSummary(id, name, contains)
        }
        return ShelfResult.Content(BookShelfSelection(context, bookId, shelves, supportsAtomicChanges = false))
    }

    private suspend fun saveLegacySelection(
        client: ApiClient,
        bookId: String,
        changes: BookShelfChanges,
    ): ShelfResult<Unit> {
        // Only legacy reads select this path. Never replay a failed PATCH.
        // Keep the old destination until all additions succeed.
        for ((membership, ids) in listOf("ADD" to changes.add, "REMOVE" to changes.remove)) {
            for (id in ids) {
                currentCoroutineContext().ensureActive()
                val result = submit(
                    client,
                    ApiRequest(
                        ApiMethod.Post, "/api/library/operations/books/shelf-membership", JsonObject.serializer(),
                        requestBody = Json.encodeToString(BulkShelfMembershipWire(listOf(bookId), id, membership)),
                    ),
                    1,
                )
                if (result is ShelfResult.Failure) return result
            }
        }
        return ShelfResult.Content(Unit)
    }

    private suspend fun submit(
        client: ApiClient,
        request: ApiRequest<JsonObject>,
        count: Int,
    ): ShelfResult<Unit> = when (val result = client.execute(request)) {
        is ApiResult.Failure -> ShelfResult.Failure(result.error.toShelfError())
        is ApiResult.Success -> {
            val updated = (result.value["updated"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            if (updated == null || updated !in 0..count) protocolFailure("SHELF_UPDATE_INVALID")
            else ShelfResult.Content(Unit)
        }
    }
}

@Serializable
private data class BookShelfChangesWire(val addShelfIds: List<String>, val removeShelfIds: List<String>)

@Serializable
private data class BulkShelfMembershipWire(val ids: List<String>, val shelfId: String, val membership: String)

private fun JsonObject.text(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content

internal fun AppError.toShelfError(): ShelfError = ShelfError(
    kind = when (kind) {
        AppErrorKind.Unauthorized -> ShelfErrorKind.Unauthorized
        AppErrorKind.NetworkUnavailable, AppErrorKind.Timeout, AppErrorKind.TlsFailure -> ShelfErrorKind.Offline
        AppErrorKind.Forbidden, AppErrorKind.NotFoundOrUnavailable -> ShelfErrorKind.Inaccessible
        AppErrorKind.InvalidRequest, AppErrorKind.Validation, AppErrorKind.Conflict -> ShelfErrorKind.InvalidRequest
        AppErrorKind.ServerFailure, AppErrorKind.ServiceUnavailable, AppErrorKind.RateLimited -> ShelfErrorKind.Server
        else -> ShelfErrorKind.Protocol
    },
    code = code,
)

internal fun <T> protocolFailure(code: String): ShelfResult<T> =
    ShelfResult.Failure(ShelfError(ShelfErrorKind.Protocol, code))
