package com.ermao.library.shared.modules.offline

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiRequest
import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.downloads.toDownloadNamespace
import com.ermao.library.shared.modules.library.infrastructure.ExternalEntryWire
import com.ermao.library.shared.modules.library.infrastructure.FacetReferenceWire
import com.ermao.library.shared.modules.library.infrastructure.ResourceWire
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal val catalogJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

internal val PrivateDataNamespace.owner: String get() = toDownloadNamespace().stableKey

internal data class CatalogCursor(
    val scope: String? = null,
    val after: Long = 0L,
    val until: Long? = null,
    val ready: Boolean = false,
    val shelvesDirty: Int = 0,
    val lastCatalogSync: Long = 0,
)

@Serializable
internal data class CatalogLibrary(val id: String, val name: String)

@Serializable
internal data class CatalogBook(
    val id: String,
    val title: String,
    val author: String? = null,
    val coverUrl: String = "",
    val sourceNodeId: String = "",
    val key: String? = null,
    val libraryId: String = "",
    val description: String? = null,
    val seriesName: String? = null,
    val seriesIndex: Double? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val facets: List<FacetReferenceWire> = emptyList(),
    val coverStatus: String = "PENDING",
    val metadataPending: Boolean = false,
    val metadataState: String? = null,
    val externalEntries: List<ExternalEntryWire> = emptyList(),
)

@Serializable
internal data class CatalogNode(
    val bookId: String,
    val id: String,
    val parentId: String? = null,
    val name: String,
    val physicalKind: String,
    val title: String? = null,
    val description: String? = null,
    val observedAt: String,
    val sizeBytes: Long? = null,
    val coverUrl: String = "",
)

@Serializable
internal data class CatalogReading(
    val resourceId: String,
    val revision: Long,
    val mutationId: String? = null,
    val progress: Double,
    val completed: Boolean,
    val lastReadAt: String? = null,
    val chapter: String? = null,
)

@Serializable
internal data class CatalogPage(
    val serverIdentity: String,
    val userId: String,
    val authzVersion: Long,
    val scope: String,
    val cursor: Long,
    val until: Long,
    val reset: Boolean,
    val libraries: List<CatalogLibrary>? = null,
    val books: List<CatalogBook>,
    val nodes: List<CatalogNode> = emptyList(),
    val resources: List<ResourceWire>,
    val reading: List<CatalogReading>,
    val removedBooks: List<String>,
    val removedResources: List<String>,
    val shelvesChanged: Boolean,
) {
    val more: Boolean get() = cursor < until
    val changes: Boolean get() = reset || nodes.isNotEmpty() || books.isNotEmpty() || resources.isNotEmpty() ||
        reading.isNotEmpty() || removedBooks.isNotEmpty() || removedResources.isNotEmpty()

    fun matches(namespace: PrivateDataNamespace): Boolean =
        serverIdentity == namespace.serverIdentity && userId == namespace.userId &&
            authzVersion == namespace.authorizationVersion

    fun validate(previous: CatalogCursor) {
        require(scope.isNotBlank() && cursor in 0L..until)
        require(reset || previous.scope == null || previous.scope == scope)
        require(reset || previous.until == null || previous.until == until)
        require(reset || cursor >= previous.after)
        require(!more || cursor > if (reset) 0L else previous.after)
        require(books.all { !it.key.isNullOrBlank() && it.id.isNotBlank() && it.title.isNotBlank() })
        require(resources.all { !it.key.isNullOrBlank() && it.id.isNotBlank() && it.bookId.isNotBlank() })
        require(reading.all { it.revision >= 0L && it.progress in 0.0..100.0 })
    }
}

internal suspend fun ApiClient.getCatalog(cursor: CatalogCursor): ApiResult<CatalogPage> =
    executeIfPresent(
        ApiRequest(
            ApiMethod.Get,
            "/api/mobile/catalog",
            CatalogPage.serializer(),
            queryParameters = buildMap {
                put("after", listOf(cursor.after.toString()))
                cursor.until?.let { put("until", listOf(it.toString())) }
                cursor.scope?.let { put("scope", listOf(it)) }
            },
        ),
    ) ?: ApiResult.Failure(AppError(AppErrorKind.NotFoundOrUnavailable, "MOBILE_CATALOG_UNAVAILABLE"))
