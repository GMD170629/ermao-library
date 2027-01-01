package com.ermao.library.features.downloads.ui

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ermao.library.R
import com.ermao.library.features.downloads.application.DownloadCenterUiState
import com.ermao.library.features.downloads.application.DownloadedBookUiState
import com.ermao.library.features.downloads.model.AndroidDownloadNamespace
import com.ermao.library.features.downloads.model.AndroidDownloadRecord
import com.ermao.library.features.downloads.model.AndroidDownloadStatus
import com.ermao.library.features.downloads.model.DownloadedBookGroup
import com.ermao.library.features.downloads.model.DownloadedResourceGroup
import com.ermao.library.shared.modules.downloads.DownloadManagementAction
import com.ermao.library.shared.modules.downloads.DownloadManagementOutcome
import com.ermao.library.shared.modules.downloads.DownloadManagementResult
import com.ermao.library.shared.modules.offline.OfflineCache
import com.ermao.library.shared.modules.offline.OfflineDownloadMode
import com.ermao.library.shared.modules.offline.OfflineStorage
import com.ermao.library.shared.modules.offline.OfflineStorageGroup
import com.ermao.library.ui.theme.AppLightColors
import com.ermao.library.ui.theme.WarmPageTheme
import com.ermao.library.visual.saveFixtureDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadScreensTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun mixedLibraryNavigatesDirectlyToResourcesAndKeepsActionsScoped() {
        val done = sampleRecord().copy(bookTitle = "三体", author = "刘慈欣", resourceTitle = "三体")
        val running = done.copy(taskId = "running", resourceId = "running", assetId = "running",
            resourceTitle = "三体 II：黑暗森林", status = AndroidDownloadStatus.Downloading,
            verified = false, localReference = null, transferredBytes = 1269)
        val failed = running.copy(taskId = "failed", resourceId = "failed", assetId = "failed",
            resourceTitle = "三体 III：死神永生", status = AndroidDownloadStatus.FailedRetryable)
        val records = listOf(done, running, failed)
        val book = sampleBook(done).copy(title = "三体", author = "刘慈欣", resources = records.map {
            DownloadedResourceGroup(it.resourceId, it.resourceTitle, listOf(it))
        })
        val selected = mutableStateOf(false)
        val query = mutableStateOf("")
        val actions = mutableListOf<Pair<com.ermao.library.shared.modules.downloads.DownloadManagementAction, String>>()
        var opened = 0
        compose.setContent {
            WarmPageTheme {
                if (!selected.value) DownloadCenterScreen(
                    state = DownloadCenterUiState(isLoading = false, query = query.value, books = listOf(book), totalCompletedBytes = done.expectedBytes),
                    onBack = {}, onQueryChanged = { query.value = it }, onClearQuery = { query.value = "" },
                    onOpenBook = { selected.value = true }, onRetry = {},
                ) else DownloadedBookScreen(
                    state = DownloadedBookUiState(isLoading = false, book = book),
                    onBack = { selected.value = false }, onRetry = {}, onOpenResource = { opened++ },
                    onAction = { action, id ->
                        actions += action to id.resourceId
                        com.ermao.library.shared.modules.downloads.DownloadManagementResult(id.resourceId, action,
                            com.ermao.library.shared.modules.downloads.DownloadManagementOutcome.Completed)
                    },
                )
            }
        }
        compose.onNodeWithTag("downloads-search").performTextInput("三体")
        compose.onNodeWithTag("downloads-search").performImeAction()
        compose.waitForIdle()
        saveFixtureDisplay("download-ui", "download-center")
        compose.onNodeWithTag("settings-row-book-book-1").performClick()
        compose.onNodeWithTag("download-resource-status-running", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("download-resource-status-failed", useUnmergedTree = true).assertIsDisplayed()
        compose.waitForIdle()
        saveFixtureDisplay("download-ui", "download-book")
        records.forEach { assertActionFill(it.resourceId, AppLightColors.accentSoft) }
        compose.onNodeWithTag("settings-row-resource-running").performClick()
        compose.onNodeWithTag("settings-row-resource-failed").performClick()
        compose.runOnIdle { assertEquals(0, opened) }
        compose.onNodeWithTag("download-resource-primary-failed", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals("failed", actions.single().second) }
        compose.onNodeWithTag("download-resource-remove-resource-1", useUnmergedTree = true).performClick()
        compose.onNodeWithText(string(R.string.cancel_action)).performClick()
        compose.runOnIdle { assertEquals(1, actions.size) }
        compose.onNodeWithTag("settings-row-resource-asset-1").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, opened) }
        compose.onNodeWithTag("warm-page-navigation").performClick()
        compose.onNodeWithTag("downloads-search").assertIsDisplayed()
        compose.runOnIdle { assertEquals("三体", query.value) }
    }

    private fun assertActionFill(resourceId: String, expected: Color) {
        val pixels = compose.onNodeWithTag("download-resource-primary-$resourceId")
            .assertIsDisplayed().captureToImage().toPixelMap()
        // Sample halfway down the leading padding, away from both the icon and the rounded edge.
        assertEquals(expected.toArgb(), pixels[pixels.height / 8, pixels.height / 2].toArgb())
    }

    @Test
    fun emptyDownloadCenterKeepsSearchAndSecondaryNavigationVisible() {
        var backCount = 0
        val query = mutableStateOf("")

        compose.setContent {
            WarmPageTheme {
                DownloadCenterScreen(
                    state = DownloadCenterUiState(isLoading = false, query = query.value),
                    onBack = { backCount++ },
                    onQueryChanged = { query.value = it },
                    onClearQuery = { query.value = "" },
                    onOpenBook = {},
                    onRetry = {},



                )
            }
        }

        compose.onNodeWithTag("downloads-center").assertIsDisplayed()
        compose.onNodeWithTag("settings-page-scroll").assertIsDisplayed()
        compose.onNodeWithTag("downloads-search").assertIsDisplayed().performTextInput("missing")
        compose.onNodeWithTag("settings-empty").assertIsDisplayed()
        compose.onNodeWithTag("warm-page-navigation").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, backCount) }
    }

    @Test
    fun downloadCenterErrorUsesStandardRetryStateAndLoadingStateIsNotInteractive() {
        val state = mutableStateOf(DownloadCenterUiState(isLoading = true))
        var retryCount = 0

        compose.setContent {
            WarmPageTheme {
                DownloadCenterScreen(
                    state = state.value,
                    onBack = {},
                    onQueryChanged = {},
                    onClearQuery = {},
                    onOpenBook = {},
                    onRetry = { retryCount++ },



                )
            }
        }

        compose.onNodeWithTag("settings-loading").assertIsDisplayed()
        compose.onNodeWithTag("downloads-search").assertDoesNotExist()

        compose.runOnIdle {
            state.value = DownloadCenterUiState(
                isLoading = false,
                errorCode = "DOWNLOAD_CATALOG_UNAVAILABLE",
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag("settings-error").assertIsDisplayed()
        compose.onNodeWithText(string(R.string.retry_action))
            .assertIsDisplayed()
            .performClick()
        compose.runOnIdle { assertEquals(1, retryCount) }
    }

    @Test
    fun populatedDownloadCenterUsesNavigationRowsAndBookCallback() {
        val book = sampleBook()
        var openedBook: String? = null
        var storageOpened = false

        compose.setContent {
            WarmPageTheme {
                DownloadCenterScreen(
                    state = DownloadCenterUiState(
                        isLoading = false,
                        books = listOf(book),
                        totalCompletedBytes = book.totalBytes,
                    ),
                    onBack = {},
                    onQueryChanged = {},
                    onClearQuery = {},
                    onOpenBook = { openedBook = it },
                    onRetry = {},
                    onOpenStorage = { storageOpened = true },
                )
            }
        }

        compose.onNodeWithTag("downloads-storage").performClick()
        compose.runOnIdle { assertTrue(storageOpened) }
        compose.onNodeWithTag("settings-row-book-book-1")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()
        compose.runOnIdle { assertEquals("book-1", openedBook) }
    }

    @Test
    fun downloadSettingsShowCurrentChoicesAndPersistCustomLimit() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as
            com.ermao.library.ErmaoLibraryApplication
        val previous = app.deviceDownloads.limitGB.value
        val mode = mutableStateOf(OfflineDownloadMode.OnDemand)
        try {
            compose.setContent {
                WarmPageTheme {
                    DownloadCenterScreen(
                        state = DownloadCenterUiState(isLoading = false),
                        onBack = {}, onQueryChanged = {}, onClearQuery = {}, onOpenBook = {}, onRetry = {},
                        downloadMode = mode.value, onSetDownloadMode = { mode.value = it },
                    )
                }
            }
            compose.onNodeWithContentDescription(string(R.string.download_settings)).performClick()
            compose.onNodeWithText(string(R.string.download_wifi)).assertIsDisplayed().assertHasClickAction()
            compose.onNodeWithText(string(R.string.offline_on_demand)).assertIsDisplayed()
            compose.onNodeWithText(string(R.string.offline_current_next)).assertDoesNotExist()
            compose.onNodeWithText(string(R.string.offline_downloads)).performClick()
            compose.onNodeWithTag("settings-choice-sheet").assertIsDisplayed()
            compose.onNodeWithText(string(R.string.offline_current_next)).performClick()
            compose.runOnIdle { assertEquals(OfflineDownloadMode.CurrentAndNext, mode.value) }
            compose.onNodeWithText(string(R.string.offline_on_demand)).assertDoesNotExist()
            compose.onNodeWithText(string(R.string.offline_current_next)).assertIsDisplayed()
            compose.onNodeWithText(string(R.string.download_limit)).performClick()
            compose.onNodeWithTag("settings-choice-sheet").assertIsDisplayed()
            compose.onNodeWithText(string(R.string.download_custom)).performScrollTo().performClick()
            compose.onNodeWithText(string(R.string.download_custom)).performTextReplacement("17")
            compose.onNodeWithText(string(android.R.string.ok)).performClick()
            compose.onNodeWithText("17 GB").assertIsDisplayed()
            compose.runOnIdle { assertEquals(17L, app.deviceDownloads.limitGB.value) }
        } finally {
            compose.runOnIdle { app.deviceDownloads.setLimit(previous) }
        }
    }

    @Test
    fun bookSummaryDistinguishesNetworkWaitAndLimitFromPause() {
        val reason = mutableStateOf<String?>("DOWNLOAD_WAITING_WIFI")
        compose.setContent {
            val record = sampleRecord().copy(status = AndroidDownloadStatus.Paused, verified = false,
                transferredBytes = 100, localReference = null, errorCode = reason.value)
            WarmPageTheme {
                DownloadCenterScreen(
                    state = DownloadCenterUiState(isLoading = false, books = listOf(sampleBook(record))),
                    onBack = {}, onQueryChanged = {}, onClearQuery = {}, onOpenBook = {}, onRetry = {},
                )
            }
        }
        compose.onNodeWithText(string(R.string.download_wait_wifi), substring = true).assertIsDisplayed()
        compose.runOnIdle { reason.value = "DOWNLOAD_LIMIT_REACHED" }
        compose.onNodeWithText(string(R.string.download_limit_reached), substring = true).assertIsDisplayed()
        compose.runOnIdle { reason.value = null }
        compose.onNodeWithText(string(R.string.multi_download_paused), substring = true).assertIsDisplayed()
    }

    @Test
    fun storageRequiresConfirmationAndSeparatesSharedDownloadsFromCaches() {
        val book = OfflineStorageGroup("b", "Offline book", 1500, listOf("one", "two"))
        val shelf = book.copy(key = "s", name = "Shared shelf")
        val library = book.copy(key = "l", name = "My library")
        var data = OfflineStorage(1500, 0, 0, 200, 400, 100, listOf(library), listOf(shelf), listOf(book))
        val cleared = mutableListOf<OfflineCache>()
        val removed = mutableListOf<OfflineStorageGroup>()
        compose.setContent {
            WarmPageTheme {
                StorageScreen(
                    onBack = {}, load = { data },
                    clear = { cleared.add(it); data = data.copy(covers = 0) },
                    remove = { removed.add(it); true },
                )
            }
        }
        fun clickRow(name: String) {
            compose.onNodeWithTag("offline-storage-list").performScrollToNode(hasText(name))
            compose.onNodeWithText(name).performClick()
        }
        clickRow(string(R.string.offline_storage_covers))
        compose.onNodeWithText(string(R.string.cancel_action)).performClick()
        compose.runOnIdle { assertTrue(cleared.isEmpty()) }
        clickRow(string(R.string.offline_storage_covers))
        compose.onNode(hasText(string(R.string.offline_storage_clear)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf(OfflineCache.Covers), cleared) }
        clickRow(string(R.string.offline_storage_libraries))
        clickRow(library.name)
        compose.onNodeWithText(string(R.string.cancel_action)).performClick()
        compose.runOnIdle { assertTrue(removed.isEmpty()) }
        clickRow(string(R.string.offline_storage_shelves))
        clickRow(shelf.name)
        compose.onNodeWithText(string(R.string.downloads_remove_action)).performClick()
        compose.runOnIdle { assertEquals(listOf(shelf), removed) }
    }

    @Test
    fun downloadedBookUsesSecondaryScaffoldAndResourceNavigationRows() {
        val record = sampleRecord()
        var openedAsset: String? = null
        compose.setContent {
            WarmPageTheme {
                DownloadedBookScreen(
                    state = DownloadedBookUiState(
                        isLoading = false,
                        book = sampleBook(record),
                    ),
                    onBack = {},
                    onRetry = {},
                    onAction = { action, id -> com.ermao.library.shared.modules.downloads.DownloadManagementResult(id.resourceId, action, com.ermao.library.shared.modules.downloads.DownloadManagementOutcome.Completed) },
                    onOpenResource = { openedAsset = it.assetId },
                )
            }
        }

        compose.onNodeWithTag("downloads-book").assertIsDisplayed()
        compose.onNodeWithTag("settings-page-scroll").assertIsDisplayed()
        compose.onNodeWithTag("settings-row-resource-asset-1")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()
        compose.runOnIdle { assertEquals("asset-1", openedAsset) }
    }

    @Test
    fun downloadedBookKeepsCoverIdentityAndWrapsTheFullFileName() {
        val record = sampleRecord().copy(
            resourceTitle = "The Sample Book - " + "第二卷 难以忘记的旅行与回忆 ".repeat(4) + "完整珍藏版.epub",
        )
        val book = sampleBook(record)
        var coverBook: DownloadedBookGroup? = null
        compose.setContent {
            WarmPageTheme {
                DownloadedBookScreen(
                    state = DownloadedBookUiState(isLoading = false, book = book),
                    onBack = {}, onRetry = {}, onOpenResource = {},
                    onAction = { _, _ -> error("Rendering must not submit a download action") },
                    cover = { rendered -> SideEffect { coverBook = rendered } },
                )
            }
        }
        compose.onNodeWithText(string(R.string.book_download_title)).assertIsDisplayed()
        compose.onNodeWithText(book.title, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(book.author, useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(book, coverBook) }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("download-resource-title-${record.resourceId}", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals(record.resourceTitle, layout.layoutInput.text.text)
        assertTrue(layout.lineCount > 1)
        assertFalse(layout.hasVisualOverflow)
        compose.onNodeWithText(string(R.string.work_download_open_offline)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun visibleOfflineActionWaitsForVerifiedHandoffAndRemovalNeedsConfirmation() {
        val record = sampleRecord()
        val actions = mutableListOf<DownloadManagementAction>()
        val opened = mutableListOf<String>()
        compose.setContent {
            WarmPageTheme {
                DownloadedBookScreen(
                    state = DownloadedBookUiState(isLoading = false, book = sampleBook(record)),
                    onBack = {}, onRetry = {}, onOpenResource = { opened += it.assetId },
                    onAction = { action, requested ->
                        actions += action
                        DownloadManagementResult(
                            requested.resourceId, action,
                            if (actions.size == 1) DownloadManagementOutcome.Failed else DownloadManagementOutcome.Completed,
                        )
                    },
                )
            }
        }
        val open = compose.onNodeWithTag("download-resource-primary-${record.resourceId}")
        assertActionFill(record.resourceId, AppLightColors.actionAccent)
        open.assertIsDisplayed().assertHasClickAction().performClick()
        compose.onNodeWithTag("downloads-action-error").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(DownloadManagementAction.Open), actions)
            assertTrue(opened.isEmpty())
        }
        open.performClick()
        compose.runOnIdle { assertEquals(listOf(record.assetId), opened) }
        compose.onNodeWithTag("downloads-action-error").assertDoesNotExist()
        compose.onNodeWithTag("download-resource-remove-${record.resourceId}").performClick()
        compose.onNodeWithText(string(R.string.downloads_remove_title)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, actions.size) }
        compose.onNodeWithText(string(R.string.downloads_remove_action)).performClick()
        compose.runOnIdle {
            assertEquals(listOf(DownloadManagementAction.Open, DownloadManagementAction.Open, DownloadManagementAction.Remove), actions)
            assertEquals(listOf(record.assetId), opened)
        }
    }

    @Test
    fun downloadedBookEmptyStateIsStableAndDoesNotExposeResourceRows() {
        compose.setContent {
            WarmPageTheme {
                DownloadedBookScreen(
                    state = DownloadedBookUiState(isLoading = false, book = null),
                    onBack = {},
                    onRetry = {},
                    onAction = { action, id -> com.ermao.library.shared.modules.downloads.DownloadManagementResult(id.resourceId, action, com.ermao.library.shared.modules.downloads.DownloadManagementOutcome.Completed) },
                    onOpenResource = {},
                )
            }
        }

        compose.onNodeWithTag("downloads-book").assertIsDisplayed()
        compose.onNodeWithTag("settings-empty").assertIsDisplayed()
        compose.onNodeWithTag("settings-row-resource-asset-1").assertDoesNotExist()
    }

    private fun sampleBook(record: AndroidDownloadRecord = sampleRecord()): DownloadedBookGroup =
        DownloadedBookGroup(
            bookId = "book-1",
            title = "The Sample Book",
            author = "Sample Author",
            coverUrl = "",
            resources = listOf(
                DownloadedResourceGroup(
                    resourceId = "resource-1",
                    title = "EPUB",
                    artifacts = listOf(record),
                ),
            ),
        )

    private fun sampleRecord(): AndroidDownloadRecord = AndroidDownloadRecord(
        taskId = "task-1",
        namespace = AndroidDownloadNamespace("server-1", "user-1", 1),
        bookId = "book-1",
        bookTitle = "The Sample Book",
        author = "Sample Author",
        coverUrl = "",
        resourceId = "resource-1",
        resourceTitle = "EPUB",
        format = "EPUB",
        readerType = "reflowable",
        assetId = "asset-1",
        sourceApiPath = "/api/books/book-1/resources/resource-1",
        sourceMimeType = "application/epub+zip",
        expectedBytes = 2048,
        transferredBytes = 2048,
        status = AndroidDownloadStatus.Completed,
        localReference = "/private/book-1.epub",
        verified = true,
        createdAtEpochMillis = 1,
        updatedAtEpochMillis = 2,
    )

    private fun string(resourceId: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(resourceId)
}
