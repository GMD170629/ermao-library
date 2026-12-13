package com.ermao.library.features.shelves

import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ermao.library.R
import com.ermao.library.features.shelves.application.ShelfCatalogUiState
import com.ermao.library.features.shelves.application.ShelfLoadState
import com.ermao.library.features.shelves.application.ShelfSaveState
import com.ermao.library.features.shelves.ui.ShelfCatalogScreen
import com.ermao.library.shared.modules.library.createContentRequestContext
import com.ermao.library.shared.modules.shelf.CreateShelfInput
import com.ermao.library.shared.modules.shelf.ShelfBookPreview
import com.ermao.library.shared.modules.shelf.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.ShelfCatalogPage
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
        saveFixtureDisplay("shelf-catalog", "shelves")
        compose.onNodeWithText(weekend.name).performClick()
        compose.onNodeWithTag("shelf-detail").assertIsDisplayed()
        compose.onNodeWithText(travel.name).assertIsDisplayed()
        compose.onNodeWithText("最近加入的散文与随笔").assertIsDisplayed()
        compose.onNodeWithText("自然笔记").assertDoesNotExist()
        saveFixtureDisplay("shelf-catalog", "collection")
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
        val member = hasText(travel.name) and hasAnyAncestor(hasTestTag("shelves-create-fields"))
        fields.performScrollToNode(member)
        compose.onNode(member).performClick().assertIsOn()
        submit.assertIsEnabled().performClick()
        submit.assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.cancel_action)).assertIsNotEnabled()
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
                    onClearSaveError = {},
                )
            }
        }
    }

}
