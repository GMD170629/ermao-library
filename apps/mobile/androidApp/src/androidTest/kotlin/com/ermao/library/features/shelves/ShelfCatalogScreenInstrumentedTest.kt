package com.ermao.library.features.shelves

import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import com.ermao.library.shared.modules.shelf.BookShelfSelection
import com.ermao.library.shared.modules.shelf.ShelfRepository
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ermao.library.R
import com.ermao.library.features.shell.BookDetailRoute
import com.ermao.library.features.shell.ShelfDetailRoute
import com.ermao.library.features.shell.ShelvesRoot
import com.ermao.library.features.shelves.application.ShelfCatalogUiState
import com.ermao.library.features.shelves.application.ShelfLoadState
import com.ermao.library.features.shelves.application.ShelfSaveState
import com.ermao.library.features.shelves.ui.ShelfCatalogScreen
import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.LibraryViewMode
import com.ermao.library.shared.modules.library.ReadingStatus
import com.ermao.library.shared.modules.library.createContentRequestContext
import com.ermao.library.shared.modules.shelf.CreateShelfInput
import com.ermao.library.shared.modules.shelf.ShelfBookPreview
import com.ermao.library.shared.modules.shelf.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.ShelfCatalogPage
import com.ermao.library.shared.modules.shelf.ShelfCatalogRepository
import com.ermao.library.shared.modules.shelf.domain.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.domain.ShelfResult
import com.ermao.library.shared.modules.shelf.ShelfError
import com.ermao.library.shared.modules.shelf.ShelfErrorKind
import com.ermao.library.shared.modules.shelf.ShelfKind
import com.ermao.library.ui.theme.WarmPageTheme
import com.ermao.library.visual.saveFixtureDisplay
import com.ermao.library.visual.fixtureRepository
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShelfCatalogScreenInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val request = createContentRequestContext(
        "shelf-fixture", "Shelf fixture", "https://shelf-fixture.invalid", "shelf-fixture", false, "fixture", 1,
    )
    private val books = listOf("海风来信", "遥远的灯塔", "雨季的岛屿", "山中笔记").mapIndexed { index, title ->
        ShelfBookPreview("book-$index", title, "林青", "/api/books/book-$index/cover", 0.0)
    }
    private val travel = ShelfCatalogEntry(
        "travel", "旅行与风物", null, ShelfKind.Static, 28,
        books.take(3), listOf("weekend"), true,
    )
    private val weekend = ShelfCatalogEntry(
        "weekend", "周末阅读", null, ShelfKind.Collection, 2, emptyList(), emptyList(), true,
    )
    private val catalog = listOf(
        travel, weekend,
        ShelfCatalogEntry("recent", "最近加入的散文与随笔", "近 30 天加入", ShelfKind.Smart, 7,
            books.takeLast(2), listOf(weekend.id), true),
        ShelfCatalogEntry("nature", "自然笔记", null, ShelfKind.Static, 1, books.takeLast(1), emptyList(), true),
        ShelfCatalogEntry("empty", "想读的诗集", null, ShelfKind.Static, 0, emptyList(), emptyList(), true),
    )
    private val state = mutableStateOf(ShelfCatalogUiState(content = ShelfLoadState.Ready(catalog, null)))

    @Test
    fun existingShelvesAndCollectionUseCatalogCountsAndMemberPreviews() {
        showCatalog()
        compose.onNodeWithText(context.getString(R.string.shelves_count_books, "28")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.shelves_count_collection, "2")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.shelves_count_smart, "7")).assertIsDisplayed()
        // Idle composition may still be awaiting the authenticated cover decoder.
        compose.waitUntil(timeoutMillis = 5_000) {
            books.all { book ->
                compose.onAllNodesWithContentDescription(
                    context.getString(R.string.cover_content_description, book.title),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isNotEmpty()
            }
        }
        compose.onNodeWithTag("book-display").assertDoesNotExist()
        saveFixtureDisplay("shelf-catalog", "shelves")
        compose.onNodeWithText(weekend.name).performClick()
        compose.onNodeWithTag("shelf-detail").assertIsDisplayed()
        compose.onNodeWithText(travel.name).assertIsDisplayed()
        compose.onNodeWithText("最近加入的散文与随笔").assertIsDisplayed()
        compose.onNodeWithText("自然笔记").assertDoesNotExist()
        compose.onNodeWithTag("book-display").assertDoesNotExist()
        saveFixtureDisplay("shelf-catalog", "collection")
    }

    @Test
    fun shelfDisplayChangesViewAndOrderAndReturnsOneLevelAtATime() {
        showCatalog()
        compose.onNodeWithText(travel.name).performClick()
        compose.onNodeWithTag("shelf-works-grid").assertIsDisplayed()
        compose.onNodeWithTag("book-display").performClick()
        compose.onNodeWithTag("book-display-sort").performClick()
        compose.onNodeWithTag("book-sort-default").assertIsSelected()
        saveFixtureDisplay("shelf-catalog", "shelf-sort")
        compose.onNodeWithTag("book-sort-RecentlyRead").performClick()
        compose.onNodeWithText(context.getString(R.string.library_view_list)).performClick()
        compose.runOnIdle {
            assertEquals(LibrarySort.RecentlyRead, state.value.display.sort)
            assertEquals(LibraryViewMode.List, state.value.display.viewMode)
        }
        compose.onNodeWithTag("book-display-filter").performClick()
        compose.onNodeWithTag("book-filter-Reading").performClick()
        compose.onNodeWithTag("book-filter-close").performClick()
        compose.onNodeWithTag("book-display-filter").performClick()
        compose.onNodeWithTag("book-filter-all").assertIsSelected()
        compose.onNodeWithTag("book-filter-Reading").performClick().assertIsSelected()
        compose.waitForIdle()
        saveFixtureDisplay("shelf-catalog", "shelf-filter")
        compose.onNodeWithTag("library-filter-apply").performClick()
        compose.runOnIdle { assertEquals(ReadingStatus.Reading, state.value.status) }
        compose.onNodeWithTag("book-display-close").performClick()
        compose.onNodeWithTag("shelf-works-list").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.shelves_add_book)).assertIsDisplayed()
        saveFixtureDisplay("shelf-catalog", "shelf-list")
        compose.onNodeWithTag("book-filter-clear").performClick()
        compose.runOnIdle { assertEquals(null, state.value.status) }
    }

    @Test
    fun bookDetailRoundTripRetainsFilterAndPositionButNewVisitRestoresOnlyDisplayChoices() {
        val library = List(24) { index -> ShelfBookPreview("visit-$index", "图书 $index", "林青", "", 32.0) }
        val pageRequests = mutableListOf<Pair<LibrarySort?, ReadingStatus?>>()
        var refreshes = 0
        // Display choices persist across runs, so exercise a new shelf on each visit test.
        val shelf = travel.copy(id = "visit-${java.util.UUID.randomUUID()}", books = library, count = library.size)
        val fake = object : ShelfCatalogRepository, ShelfRepository {
            override suspend fun loadShelves(context: ShelfRequestContext, bookId: String) = error("Unexpected lookup")
            override suspend fun saveMemberships(
                context: ShelfRequestContext, selection: BookShelfSelection, selectedShelfIds: Set<String>,
            ) = error("Unexpected write")
            override suspend fun loadCatalog(context: ShelfRequestContext) = ShelfResult.Content(listOf(shelf))
            override suspend fun loadPage(
                context: ShelfRequestContext, shelfId: String, page: Int, sort: LibrarySort?, status: ReadingStatus?,
            ): ShelfResult<ShelfCatalogPage> {
                pageRequests += sort to status
                return ShelfResult.Content(ShelfCatalogPage(shelf, emptyList(), 1, 1))
            }
            override suspend fun createShelf(context: ShelfRequestContext, input: CreateShelfInput) = error("Unexpected create")
        }
        compose.setContent {
            WarmPageTheme {
                val stack = rememberNavBackStack(ShelvesRoot)
                NavDisplay(
                    backStack = stack, onBack = { stack.removeLastOrNull() },
                    entryProvider = entryProvider {
                        entry<ShelvesRoot> {
                            TextButton({ stack.add(ShelfDetailRoute(shelf.id)) }, Modifier.testTag("visit-shelf")) {
                                Text(shelf.name)
                            }
                        }
                        entry<ShelfDetailRoute> {
                            ShelfCatalogRoute(
                                fake, fixtureRepository, request, shelf.id,
                                onUnauthorized = { error("Unexpected authentication") },
                                onBack = { stack.removeLastOrNull() }, onOpenShelf = {},
                                onOpenBook = { stack.add(BookDetailRoute(it)) },
                                onRefreshCatalog = { refreshes++ }, memberships = fake, onBookAdded = {},
                            )
                        }
                        entry<BookDetailRoute> { route ->
                            TextButton({ stack.removeLastOrNull() }, Modifier.testTag("return-to-shelf")) { Text(route.bookId) }
                        }
                    },
                )
            }
        }
        compose.onNodeWithTag("visit-shelf").performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.shelves_refresh)).assertDoesNotExist()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("shelf-works-grid").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("shelf-works-grid").performTouchInput { swipeDown() }
        compose.waitUntil(5_000) { refreshes == 1 }
        compose.runOnIdle { assertEquals(1, refreshes) }
        compose.onNodeWithTag("book-display").performClick()
        compose.onNodeWithText(context.getString(R.string.library_view_list)).performClick()
        compose.onNodeWithTag("book-display-sort").performClick()
        compose.onNodeWithTag("book-sort-Author").performClick()
        compose.onNodeWithTag("book-display-filter").performClick()
        compose.onNodeWithTag("book-filter-Reading").performClick()
        compose.onNodeWithTag("library-filter-apply").performClick()
        compose.onNodeWithTag("book-display-close").performClick()
        compose.onNodeWithTag("shelf-works-list").performScrollToIndex(12)
        compose.onNodeWithTag("book-visit-12").assertIsDisplayed().performClick()
        compose.onNodeWithTag("return-to-shelf").performClick()
        compose.onNodeWithTag("book-filter-clear").assertIsDisplayed()
        compose.onNodeWithTag("book-visit-12").assertIsDisplayed()
        compose.runOnIdle { assertEquals(LibrarySort.Author to ReadingStatus.Reading, pageRequests.last()) }
        compose.onNodeWithTag("warm-page-navigation").performClick()
        compose.onNodeWithTag("visit-shelf").performClick()
        compose.onNodeWithTag("book-filter-clear").assertDoesNotExist()
        compose.onNodeWithTag("shelf-works-list").assertIsDisplayed()
        compose.onNodeWithTag("book-visit-0").assertIsDisplayed()
        compose.runOnIdle { assertEquals(LibrarySort.Author to null, pageRequests.last()) }
    }

    @Test
    fun emptyCollectionAndSwitchingBackToShelfSubmitOnlyTheCurrentForm() {
        val attempts = mutableListOf<CreateShelfInput>()
        showCatalog { attempts += it }
        compose.onNodeWithContentDescription(context.getString(R.string.shelves_create)).performClick()
        val type = hasAnyAncestor(hasTestTag("shelves-create-type"))
        compose.onNode(type and hasText(context.getString(R.string.shelves_collections))).performClick()
        compose.onNodeWithTag("shelves-create-name").performTextReplacement("周末书单")
        val submit = compose.onNodeWithTag("shelves-create-submit")
        submit.performClick()
        compose.runOnIdle {
            assertEquals(CreateShelfInput("周末书单", "", ShelfKind.Collection, emptyList()), attempts.single())
        }
        compose.onNodeWithTag("shelves-create-members").performClick()
        compose.onNodeWithTag("shelves-member-travel").performClick()
        compose.onNodeWithTag("shelves-members-close").performClick()
        compose.onNode(type and hasText(context.getString(R.string.tab_shelves))).performClick()
        compose.onNodeWithTag("shelves-create-members").assertDoesNotExist()
        submit.performClick()
        compose.runOnIdle {
            assertEquals(2, attempts.size)
            assertEquals(CreateShelfInput("周末书单", "", ShelfKind.Static, emptyList()), attempts.last())
        }
    }

    @Test
    fun collectionCreatePreservesMultilineInputAndMembersAfterFailure() {
        val attempts = mutableListOf<CreateShelfInput>()
        showCatalog { input ->
            attempts.add(input)
            state.value = state.value.copy(saveState = ShelfSaveState.Saving)
        }
        compose.onNodeWithContentDescription(context.getString(R.string.shelves_create)).performClick()
        val submit = compose.onNodeWithTag("shelves-create-submit")
        submit.assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.shelves_required), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.shelves_optional), useUnmergedTree = true).assertIsDisplayed()
        saveFixtureDisplay("shelf-catalog", "create-shelf")
        val fields = compose.onNodeWithTag("shelves-create-fields")
        val collectionType = hasText(context.getString(R.string.shelves_collections)) and
            hasAnyAncestor(hasTestTag("shelves-create-type"))
        compose.onNode(collectionType).performClick().assertIsSelected()
        val name = "风景书单"
        val description = "给周末的自己\n山海之间"
        fields.performScrollToNode(hasTestTag("shelves-create-name"))
        compose.onNodeWithTag("shelves-create-name").performTextReplacement(" $name ")
        fields.performScrollToNode(hasTestTag("shelves-create-description"))
        compose.onNodeWithTag("shelves-create-description").performTextReplacement(description)
        val picker = compose.onNodeWithTag("shelves-create-members")
        fields.performScrollToNode(hasTestTag("shelves-create-members"))
        picker.performClick()
        compose.onNodeWithTag("shelves-member-weekend").assertDoesNotExist()
        compose.onNodeWithTag("shelves-member-travel").performClick().assertIsOn()
        val search = compose.onNodeWithTag("shelves-members-search")
        search.performTextReplacement("随笔")
        compose.onNodeWithTag("shelves-member-travel").assertDoesNotExist()
        compose.onNodeWithTag("shelves-member-recent").performClick().assertIsOn()
        search.performTextReplacement("")
        compose.onNodeWithTag("shelves-member-travel").assertIsOn()
        compose.waitForIdle()
        saveFixtureDisplay("shelf-catalog", "choose-shelves")
        compose.onNodeWithTag("shelves-members-close").performClick()
        compose.runOnIdle { assertEquals(emptyList<CreateShelfInput>(), attempts) }
        picker.assertTextContains(context.getString(R.string.shelves_selected, "2")).performClick()
        compose.onNodeWithTag("shelves-member-travel").assertIsOn()
        compose.onNodeWithTag("shelves-member-recent").assertIsOn().performClick()
        compose.onNodeWithTag("shelves-members-done").performClick()
        picker.assertTextContains(context.getString(R.string.shelves_selected, "1"))
        compose.onNodeWithTag("shelves-create-name").assertTextContains(" $name ")
        compose.onNodeWithTag("shelves-create-description").assertTextContains(description)
        compose.waitForIdle()
        saveFixtureDisplay("shelf-catalog", "create-collection")
        submit.assertIsEnabled().performClick()
        submit.assertIsNotEnabled()
        compose.onNodeWithTag("shelves-create-close").assertIsNotEnabled()
        val expected = CreateShelfInput(name, description, ShelfKind.Collection, listOf(travel.id))
        compose.runOnIdle {
            assertEquals(listOf(expected), attempts)
            state.value = state.value.copy(saveState = ShelfSaveState.Failed(ShelfError(ShelfErrorKind.Server, "TEST")))
        }
        compose.onNodeWithText(context.getString(R.string.shelves_create_failed)).assertIsDisplayed()
        fields.performScrollToNode(hasTestTag("shelves-create-description"))
        compose.onNodeWithTag("shelves-create-description").assertTextContains(description)
        saveFixtureDisplay("shelf-catalog", "create-collection-failed")
        submit.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(expected, expected), attempts) }
    }

    private fun showCatalog(onCreate: (CreateShelfInput) -> Unit = { error("Unexpected create") }) {
        compose.setContent {
            WarmPageTheme {
                val ready = state.value.content as ShelfLoadState.Ready
                ShelfCatalogScreen(
                    state = state.value,
                    isRoot = ready.detail == null,
                    repository = fixtureRepository,
                    context = request,
                    onSearch = {}, onScope = {}, onRefresh = {}, onLoadMore = {}, onBack = {},
                    onOpenShelf = { id ->
                        val shelf = catalog.single { it.id == id }
                        state.value = state.value.copy(content = ready.copy(
                            detail = ShelfCatalogPage(shelf, catalog.filter { id in it.collectionIds }, 1, 1),
                        ))
                    },
                    onOpenBook = {},
                    onCreate = { input, _ -> onCreate(input) },
                    onClearSaveError = {}, onAddBook = {},
                    onSelectSort = { state.value = state.value.copy(display = state.value.display.copy(sort = it)) },
                    onSelectViewMode = { state.value = state.value.copy(display = state.value.display.copy(viewMode = it)) },
                    onApplyFilter = { state.value = state.value.copy(status = it) },
                    onScrollAnchorChanged = { _, _ -> },
                )
            }
        }
    }

}
