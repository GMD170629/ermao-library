package com.ermao.library.shared.modules.shelf.infrastructure

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.modules.shelf.createShelfRequestContext
import com.ermao.library.shared.modules.shelf.domain.BookShelfSelection
import com.ermao.library.shared.modules.shelf.domain.ShelfErrorKind
import com.ermao.library.shared.modules.shelf.domain.ShelfResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

class KtorShelfRepositoryTest {
    @Test
    fun oneNavigationAndOnePatchChangeOnlyEditedShelves() = runBlocking {
        val harness = Harness(MEMBERSHIPS, UPDATED)
        val selection = harness.load()

        assertEquals(true, selection.supportsAtomicChanges)
        assertEquals(listOf("Favorites", "Plans", "Keep"), selection.shelves.map { it.name })
        assertEquals(setOf("first", "keep"), selection.initialShelfIds)
        val navigation = harness.requests.single()
        assertEquals(HttpMethod.Get, navigation.method)
        assertEquals("/base/api/shelves/navigation", navigation.path)
        assertEquals("book-1", navigation.bookId)
        assertEquals(null, navigation.includeIds)

        assertIs<ShelfResult.Content<Unit>>(
            harness.repository.saveMemberships(context(), selection, setOf("second", "keep")),
        )
        assertEquals(2, harness.requests.size)
        val patch = harness.requests.last()
        assertEquals(HttpMethod.Patch, patch.method)
        assertEquals("/base/api/books/book-1/shelf-memberships", patch.path)
        assertEquals("""{"addShelfIds":["second"],"removeShelfIds":["first"]}""", patch.body)
    }

    @Test
    fun addingFromShelfPreservesMembershipsAndSkipsDuplicates() = runBlocking {
        val add = Harness(MEMBERSHIPS, UPDATED_ONE)
        assertIs<ShelfResult.Content<Unit>>(add.repository.addBook(context(), "second", "book-1"))
        assertEquals(2, add.requests.size)
        assertEquals("""{"addShelfIds":["second"],"removeShelfIds":[]}""", add.requests.last().body)

        val existing = Harness(MEMBERSHIPS)
        assertIs<ShelfResult.Content<Unit>>(existing.repository.addBook(context(), "first", "book-1"))
        assertEquals(HttpMethod.Get, existing.requests.single().method)
    }

    @Test
    fun emptyPickerAndUnchangedSelectionDoNotRequestDetailsOrWrites() = runBlocking {
        for (data in listOf(MEMBERSHIPS, """{"ok":true,"data":{"memberships":[]}}""")) {
            val harness = Harness(data)
            val selection = harness.load()
            assertIs<ShelfResult.Content<Unit>>(
                harness.repository.saveMemberships(context(), selection, selection.initialShelfIds),
            )
            assertEquals(1, harness.requests.size)
        }
    }

    @Test
    fun changedNamespaceOrUnknownShelfCannotWriteThePreviousSelection() = runBlocking {
        val harness = Harness(MEMBERSHIPS)
        val selection = harness.load()
        val changed = context().copy(namespace = context().namespace.copy(authorizationVersion = 8))
        assertIs<ShelfResult.Failure>(harness.repository.saveMemberships(changed, selection, emptySet()))
        assertIs<ShelfResult.Failure>(harness.repository.saveMemberships(context(), selection, setOf("foreign")))
        assertEquals(1, harness.requests.size)
    }

    @Test
    fun malformedProjectionDoesNotTurnIntoAnUncheckedOrLegacySelection() = runBlocking {
        for (rows in listOf(
            """[{"id":"a","name":"A"}]""",
            """[{"id":"a","name":"A","containsBook":"false"}]""",
            """[{"id":"a","name":"A","containsBook":true},{"id":"a","name":"B","containsBook":false}]""",
            "null",
        )) {
            val harness = Harness("""{"ok":true,"data":{"memberships":$rows,"shelves":[]}}""")
            val failed = assertIs<ShelfResult.Failure>(harness.repository.loadShelves(context(), "book-1"))
            assertEquals(ShelfErrorKind.Protocol, failed.error.kind)
            assertEquals(1, harness.requests.size)
        }
    }

    @Test
    fun oldProtocolThreeServerReadsOnlyEditableDetailsAndKeepsTheOldWriteContract() = runBlocking {
        val harness = Harness(SHELVES, STATIC_DETAIL, UPDATED_ONE)
        val selection = harness.load()
        assertEquals(false, selection.supportsAtomicChanges)
        assertEquals("Favorites", selection.shelves.single().name)
        assertEquals(true, selection.shelves.single().containsBook)
        assertEquals(
            listOf("/base/api/shelves/navigation", "/base/api/shelves/shelf-1"),
            harness.requests.map(Request::path),
        )
        assertEquals("true", harness.requests.last().includeIds)

        assertIs<ShelfResult.Content<Unit>>(
            harness.repository.saveMemberships(context(), selection, emptySet()),
        )
        val request = harness.requests.last()
        assertEquals(HttpMethod.Post, request.method)
        assertEquals("/base/api/library/operations/books/shelf-membership", request.path)
        assertEquals("""{"ids":["book-1"],"shelfId":"shelf-1","membership":"REMOVE"}""", request.body)
    }

    @Test
    fun legacyFailedAdditionStopsBeforeRemovingTheOldDestination() = runBlocking {
        val harness = Harness(
            """{"ok":true,"data":{"shelves":[{"id":"shelf-1","name":"Old","kind":"STATIC"},{"id":"new","name":"New","kind":"STATIC"}]}}""",
            STATIC_DETAIL, """{"ok":true,"data":{"shelf":{"id":"new","kind":"STATIC","bookIds":[]}}}""",
            """{"ok":false,"error":{"code":"FAILED"}}""",
            lastStatus = HttpStatusCode.InternalServerError,
        )
        val selection = harness.load()
        assertIs<ShelfResult.Failure>(harness.repository.saveMemberships(context(), selection, setOf("new")))
        assertEquals(4, harness.requests.size)
        assertEquals("""{"ids":["book-1"],"shelfId":"new","membership":"ADD"}""", harness.requests.last().body)
    }

    @Test
    fun oldProtocolThreeServerUsesLegacyListOnlyWhenNavigationIsMissing() = runBlocking {
        val harness = Harness(SHELVES, STATIC_DETAIL, navigationStatus = HttpStatusCode.NotFound)
        assertEquals(setOf("shelf-1"), harness.load().initialShelfIds)
        assertEquals(
            listOf("/base/api/shelves/navigation", "/base/api/shelves", "/base/api/shelves/shelf-1"),
            harness.requests.map(Request::path),
        )
    }

    @Test
    fun authorizationMissingBookAndServerErrorsNeverTriggerLegacyReads() = runBlocking {
        for (status in listOf(
            HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden, HttpStatusCode.NotFound, HttpStatusCode.InternalServerError,
        )) {
            val harness = Harness(navigationStatus = status, navigationCode = if (status.value == 404) "BOOK_NOT_FOUND" else "FAILED")
            assertIs<ShelfResult.Failure>(harness.repository.loadShelves(context(), "book-1"))
            assertEquals(listOf("/base/api/shelves/navigation"), harness.requests.map(Request::path))
        }
    }

    @Test
    fun failedOrInvalidPatchIsNeverReplayedAsLegacyWrites() = runBlocking {
        for ((status, body) in listOf(
            HttpStatusCode.NotFound to """{"ok":false,"error":{"code":"HTTP_404"}}""",
            HttpStatusCode.InternalServerError to """{"ok":false,"error":{"code":"FAILED"}}""",
            HttpStatusCode.OK to """{"ok":true,"data":{"updated":"1"}}""",
            HttpStatusCode.OK to """{"ok":true,"data":{"updated":3}}""",
        )) {
            val harness = Harness(MEMBERSHIPS, body, lastStatus = status)
            val selection = harness.load()
            assertIs<ShelfResult.Failure>(harness.repository.saveMemberships(context(), selection, setOf("second", "keep")))
            assertEquals(listOf(HttpMethod.Get, HttpMethod.Patch), harness.requests.map(Request::method))
        }
    }

    private suspend fun Harness.load() = assertIs<ShelfResult.Content<BookShelfSelection>>(
        repository.loadShelves(context(), "book-1"),
    ).value

    private fun context() = createShelfRequestContext(
        profileId = "profile-1",
        displayName = "Books",
        baseUrl = "https://books.example/base",
        serverIdentity = "server-fixture",
        acceptsInsecureTls = false,
        userId = "user-1",
        authorizationVersion = 7,
    )

    private class Harness(
        vararg responses: String,
        navigationStatus: HttpStatusCode = HttpStatusCode.OK,
        navigationCode: String = "HTTP_${navigationStatus.value}",
        lastStatus: HttpStatusCode = HttpStatusCode.OK,
    ) {
        val requests = mutableListOf<Request>()
        private val pending = ArrayDeque(responses.toList())
        val repository = KtorShelfRepository { profile ->
            ApiClient(
                profile,
                HttpClient(MockEngine { request ->
                    requests += Request(
                        request.method,
                        request.url.encodedPath,
                        request.url.parameters["bookId"],
                        request.url.parameters["includeBookIds"],
                        (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty(),
                    )
                    if (request.url.encodedPath.endsWith("/navigation") && navigationStatus != HttpStatusCode.OK) respond(
                        """{"ok":false,"error":{"code":"$navigationCode","message":"Unavailable"}}""",
                        navigationStatus,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    ) else respond(
                        pending.removeFirst(),
                        if (pending.isEmpty()) lastStatus else HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }),
                Json { ignoreUnknownKeys = false; explicitNulls = false },
            )
        }
    }

    private data class Request(
        val method: HttpMethod, val path: String, val bookId: String?, val includeIds: String?, val body: String,
    )

    private companion object {
        const val MEMBERSHIPS = """{"ok":true,"data":{"memberships":[{"id":"first","name":"Favorites","containsBook":true},{"id":"second","name":"Plans","containsBook":false},{"id":"keep","name":"Keep","containsBook":true}]}}"""
        const val UPDATED = """{"ok":true,"data":{"updated":2}}"""
        const val UPDATED_ONE = """{"ok":true,"data":{"updated":1,"changedValues":1,"operation":{"id":"op-1"}}}"""
        const val SHELVES = """{"ok":true,"data":{"shelves":[{"id":"shelf-1","name":"Favorites","kind":"STATIC"},{"id":"smart-1","name":"Smart","kind":"SMART"},{"id":"collection-1","name":"Collection","kind":"COLLECTION"}]}}"""
        const val STATIC_DETAIL = """{"ok":true,"data":{"shelf":{"id":"shelf-1","name":"Favorites","kind":"STATIC","bookIds":["book-1"]}}}"""
    }
}
