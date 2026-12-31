package com.ermao.library.features.shelves

import com.ermao.library.features.content.BookDisplayStore
import com.ermao.library.features.shelves.application.ShelfCatalogViewModel
import com.ermao.library.features.shelves.application.ShelfLoadState
import com.ermao.library.features.shelves.application.ShelfSaveState
import com.ermao.library.shared.modules.library.BookDisplayPreference
import com.ermao.library.shared.modules.library.BookDisplayPreferences
import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.LibraryViewMode
import com.ermao.library.shared.modules.library.ReadingStatus
import com.ermao.library.shared.modules.shelf.CreateShelfInput
import com.ermao.library.shared.modules.shelf.ShelfBookPreview
import com.ermao.library.shared.modules.shelf.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.ShelfCatalogPage
import com.ermao.library.shared.modules.shelf.ShelfCatalogRepository
import com.ermao.library.shared.modules.shelf.ShelfCatalogScope
import com.ermao.library.shared.modules.shelf.ShelfError
import com.ermao.library.shared.modules.shelf.ShelfErrorKind
import com.ermao.library.shared.modules.shelf.ShelfKind
import com.ermao.library.shared.modules.shelf.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.createShelfRequestContext
import com.ermao.library.shared.modules.shelf.domain.ShelfResult
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShelfCatalogViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test fun scopeSearchesRestoreIndependently() = runTest(dispatcher) {
        val model = model(Fake())
        advanceUntilIdle()
        model.search("Favorites")
        model.selectScope(ShelfCatalogScope.Collections)
        assertEquals("", model.state.value.query)
        model.search("Plan")
        model.selectScope(ShelfCatalogScope.All)
        assertEquals("Favorites", model.state.value.query)
    }

    @Test fun refreshFailureClearsPreviousPrivateContentButKeepsSearch() = runTest(dispatcher) {
        val fake = Fake()
        val model = model(fake)
        advanceUntilIdle()
        model.search("Favorites")
        fake.failure = ShelfErrorKind.Offline
        model.refresh()
        assertTrue(model.state.value.refreshing)
        assertFalse(model.state.value.loadingMore)
        advanceUntilIdle()
        assertIs<ShelfLoadState.Failed>(model.state.value.content)
        assertFalse(model.state.value.refreshing)
        assertEquals(emptyList(), model.state.value.visibleShelves)
        assertEquals("Favorites", model.state.value.query)
        fake.failure = null
        model.refresh()
        assertIs<ShelfLoadState.Loading>(model.state.value.content)
        assertFalse(model.state.value.refreshing)
        advanceUntilIdle()
        assertEquals("Favorites", model.state.value.visibleShelves.single().name)
    }

    @Test fun refreshReplacesPaginationAndRetainsPreviouslyLoadedPages() = runTest(dispatcher) {
        val fake = Fake()
        val model = model(fake, "s")
        assertFalse(model.state.value.refreshing)
        assertFalse(model.state.value.loadingMore)
        advanceUntilIdle()
        model.loadMore()
        assertTrue(model.state.value.loadingMore)
        assertFalse(model.state.value.refreshing)
        model.refresh()
        model.loadMore()
        assertTrue(model.state.value.refreshing)
        assertFalse(model.state.value.loadingMore)
        advanceUntilIdle()
        assertFalse(model.state.value.refreshing)
        assertEquals(listOf(1, 1), fake.pages)

        model.loadMore()
        advanceUntilIdle()
        model.refresh()
        advanceUntilIdle()
        assertEquals(listOf(1, 1, 2, 1, 2), fake.pages)
        assertEquals(2, assertIs<ShelfLoadState.Ready>(model.state.value.content).detail?.page)
        assertFalse(model.state.value.refreshing)
        assertFalse(model.state.value.loadingMore)
    }

    @Test fun paginationFailureKeepsLoadedBooksAndRetryDoesNotDuplicate() = runTest(dispatcher) {
        val fake = Fake()
        val model = model(fake, "s")
        advanceUntilIdle()
        fake.failure = ShelfErrorKind.Offline
        model.loadMore()
        advanceUntilIdle()
        val ready = assertIs<ShelfLoadState.Ready>(model.state.value.content)
        assertEquals(1, ready.detail?.shelf?.books?.size)
        assertEquals(ShelfErrorKind.Offline, model.state.value.paginationError?.kind)
        assertFalse(model.state.value.loadingMore)
        assertFalse(model.state.value.refreshing)
        fake.failure = null
        model.loadMore()
        assertNull(model.state.value.paginationError)
        advanceUntilIdle()
        assertEquals(1, assertIs<ShelfLoadState.Ready>(model.state.value.content).detail?.shelf?.books?.size)
        assertEquals(2, assertIs<ShelfLoadState.Ready>(model.state.value.content).detail?.page)
    }

    @Test fun returningFromAShelfEditRefreshesRetainedPagesOnlyOnce() = runTest(dispatcher) {
        val fake = Fake()
        val model = model(fake, "s")
        model.enter("visit", 0, membershipRevision = 4)
        advanceUntilIdle()
        model.loadMore()
        advanceUntilIdle()
        model.updateScrollAnchor("b", 11)
        model.enter("visit", 0, membershipRevision = 5)
        advanceUntilIdle()
        model.enter("visit", 0, membershipRevision = 5)
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 1, 2), fake.pages)
        assertEquals(11, model.state.value.scrollAnchor?.offset)
        assertEquals(0, fake.catalogLoads)
    }

    @Test fun displayChoicesAffectAllPagesAndOnlyExplicitSortAndViewPersist() = runTest(dispatcher) {
        val fake = Fake()
        val preferences = Preferences()
        val model = ShelfCatalogViewModel(fake, context(), "s", preferences) {}
        model.enter("visit", 0)
        advanceUntilIdle()
        assertEquals(0, preferences.saves)
        model.selectViewMode(LibraryViewMode.List)
        model.loadMore()
        advanceUntilIdle()
        model.selectSort(LibrarySort.Author)
        advanceUntilIdle()
        model.applyFilter(ReadingStatus.Unread)
        advanceUntilIdle()
        model.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 1, 1, 2), fake.pages)
        assertEquals(0, fake.catalogLoads)
        assertEquals(listOf(LibrarySort.Author to ReadingStatus.Unread, LibrarySort.Author to ReadingStatus.Unread), fake.queries.takeLast(2))
        model.updateScrollAnchor("b", 11)
        model.enter("visit", 0)
        assertEquals(ReadingStatus.Unread, model.state.value.status)
        assertEquals(11, model.state.value.scrollAnchor?.offset)
        model.enter("new visit", 0)
        advanceUntilIdle()
        assertNull(model.state.value.scrollAnchor)
        assertNull(model.state.value.status)
        assertEquals(LibrarySort.Author to null, fake.queries.last())
        assertEquals(LibraryViewMode.List, model.state.value.display.viewMode)
        assertEquals(2, preferences.saves)
        model.selectSort(null)
        advanceUntilIdle()
        assertNull(fake.queries.last().first)
        assertEquals(BookDisplayPreference(null, LibraryViewMode.List), preferences.display)
    }

    @Test fun failedCreateDoesNotNavigateOrPublishSuccess() = runTest(dispatcher) {
        val fake = Fake()
        val model = model(fake)
        advanceUntilIdle()
        fake.failure = ShelfErrorKind.Server
        var navigations = 0
        model.create(CreateShelfInput("New", "", ShelfKind.Static, emptyList())) { navigations++ }
        advanceUntilIdle()
        assertEquals(0, navigations)
        assertIs<ShelfSaveState.Failed>(model.state.value.saveState)
    }

    @Test fun unauthorizedPaginationClearsContentAndReauthenticates() = runTest(dispatcher) {
        val fake = Fake()
        var reauth = 0
        val model = ShelfCatalogViewModel(fake, context(), "s", Preferences()) { reauth++ }
        advanceUntilIdle()
        fake.failure = ShelfErrorKind.Unauthorized
        model.loadMore()
        advanceUntilIdle()
        assertEquals(1, reauth)
        assertIs<ShelfLoadState.Failed>(model.state.value.content)
    }

    private fun model(fake: Fake, id: String? = null) = ShelfCatalogViewModel(fake, context(), id, id?.let { Preferences() }) {}
    private fun context() = createShelfRequestContext("p", "Books", "https://example.test", "server", false, "user", 1)
    private class Preferences : BookDisplayStore {
        var display = BookDisplayPreferences.decode(null, shelf = true)
        var saves = 0
        override fun read() = display
        override fun save(value: BookDisplayPreference) {
            display = value
            saves++
        }
    }

    private class Fake : ShelfCatalogRepository {
        var catalogLoads = 0
        val queries = mutableListOf<Pair<LibrarySort?, ReadingStatus?>>()
        var failure: ShelfErrorKind? = null
        val pages = mutableListOf<Int>()
        private val shelf = ShelfCatalogEntry("s", "Favorites", null, ShelfKind.Static, 2,
            listOf(ShelfBookPreview("b", "Book", null, "", 0.0)), emptyList(), true)
        private fun <T> result(value: T): ShelfResult<T> = failure?.let { ShelfResult.Failure(ShelfError(it, "TEST")) } ?: ShelfResult.Content(value)
        override suspend fun loadCatalog(context: ShelfRequestContext): ShelfResult<List<ShelfCatalogEntry>> {
            catalogLoads++
            return result(listOf(shelf))
        }
        override suspend fun loadPage(
            context: ShelfRequestContext, shelfId: String, page: Int, sort: LibrarySort?, status: ReadingStatus?,
        ): ShelfResult<ShelfCatalogPage> {
            queries += sort to status
            pages += page
            return result(ShelfCatalogPage(shelf, emptyList(), page, 2))
        }
        override suspend fun createShelf(context: ShelfRequestContext, input: CreateShelfInput) = result("created")
    }
}
