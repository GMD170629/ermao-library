package com.ermao.library.features.reader.presentation

import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.centerLeft
import androidx.compose.ui.test.centerRight
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.click
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.mutableStateOf
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.ermao.library.R
import com.ermao.library.ui.theme.WarmPageTheme
import com.ermao.library.features.reader.application.ReaderBookmarkChange
import com.ermao.library.features.reader.application.ReaderResumeNotice
import com.ermao.library.features.reader.application.ReaderScreenController
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ComicReaderLocation
import com.ermao.library.shared.modules.reader.PdfReaderLocation
import com.ermao.library.shared.modules.reader.ReaderCapabilities
import com.ermao.library.shared.modules.reader.ReaderControl
import com.ermao.library.shared.modules.reader.ReaderError
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderLocation
import com.ermao.library.shared.modules.reader.ReaderMorphology
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.shared.modules.reader.ReflowReaderLocation
import com.ermao.library.shared.modules.reader.readerPlatformCapabilities
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderScreenContentsInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun readerHidesStatusBarWithControlsAndRestoresItOnExit() {
        val visible = mutableStateOf(true)
        val controls = mutableStateOf(false)
        val morphology = mutableStateOf(ReaderMorphology.Reflowable)
        compose.setContent {
            if (visible.value) {
                ReaderScreen(
                    title = "Immersive reader fixture",
                    controller = androidx.compose.runtime.remember(morphology.value) {
                        DeferredContentsController(morphology = morphology.value)
                    },
                    opening = false,
                    openError = null,
                    controlsVisible = controls.value,
                    onControlsVisibleChange = { controls.value = it },
                    onClose = { visible.value = false },
                    onNavigatorContainerReady = {},
                )
            }
        }
        showTestHostOverKeyguard()
        fun statusBarVisible(): Boolean {
            var result = true
            instrumentation.runOnMainSync {
                val activity = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED).single()
                result = androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)
                    ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.statusBars()) ?: true
            }
            return result
        }
        for (kind in listOf(ReaderMorphology.Reflowable, ReaderMorphology.Pdf, ReaderMorphology.Comic)) {
            compose.runOnIdle { morphology.value = kind }
            compose.waitUntil(5_000) { !statusBarVisible() }
            compose.runOnIdle { controls.value = true }
            compose.waitForIdle()
            assertTrue(!statusBarVisible())
            compose.onNodeWithContentDescription(instrumentation.targetContext.getString(R.string.reader_close)).assertIsDisplayed()
            compose.onNodeWithContentDescription(instrumentation.targetContext.getString(R.string.reader_bookmark)).assertDoesNotExist()
            compose.onNodeWithTag("reader-notes").assertIsDisplayed()
            compose.runOnIdle { controls.value = false }
        }
        compose.runOnIdle { visible.value = false }
        compose.waitUntil(5_000) { statusBarVisible() }
    }

    @Test
    fun comicContentsUseOneBasedPagesAndKeepTheLastPageReachable() {
        val controller = DeferredContentsController(morphology = ReaderMorphology.Comic)
        compose.setContent {
            ReaderScreen(
                title = "Large comic contents fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()
        controller.releaseContents()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag(READER_CONTENTS_LIST_TEST_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("1", substring = false).assertIsDisplayed()
        compose.onNodeWithText("0", substring = false).assertDoesNotExist()
        compose.onNodeWithText(
            instrumentation.targetContext.getString(R.string.reader_comic_toc_detail, 1, 1000),
        ).assertIsDisplayed()
        val lastPageLabel = java.text.NumberFormat.getIntegerInstance().format(1000)
        compose.onNodeWithText(lastPageLabel, substring = false).assertDoesNotExist()
        compose.onNodeWithTag("reader-comic-pages").performScrollToIndex(999)
        compose.onNodeWithText(lastPageLabel, substring = false).assertIsDisplayed().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            (controller.currentLocation.value as? ComicReaderLocation)?.pageIndex == 999
        }
        assertEquals(1, controller.chapterNavigationCalls.get())
        assertEquals(0, controller.nextPageCalls.get())
    }

    @Test
    fun pdfContentsUseAvailablePageTargets() {
        val controller = DeferredContentsController(morphology = ReaderMorphology.Pdf)
        compose.setContent {
            ReaderScreen(
                title = "PDF page fixture", controller = controller, opening = false, openError = null,
                controlsVisible = true, onControlsVisibleChange = {}, onClose = {}, onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()
        controller.releaseContents()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("reader-pdf-pages").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("1").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("2").performClick()
        compose.waitUntil(5_000) { (controller.currentLocation.value as? PdfReaderLocation)?.pageIndex == 1 }
        assertEquals(1, controller.chapterNavigationCalls.get())
    }

    @Test
    fun pdfRejectionClosesTheFinderAndKeepsTheRetryContainer() {
        val controller = DeferredContentsController(morphology = ReaderMorphology.Pdf)
        var retried = false
        compose.setContent {
            ReaderScreen(
                title = "Rejected PDF", controller = controller, opening = false, openError = null,
                controlsVisible = true, onControlsVisibleChange = {}, onClose = {}, onNavigatorContainerReady = {},
                onRetryOpen = { retried = true },
            )
        }
        showTestHostOverKeyguard()
        controller.releaseContents()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        compose.onNodeWithTag("reader-pdf-pages").assertIsDisplayed()
        compose.runOnIdle { controller.contentError.value = ReaderError(ReaderErrorCode.PdfPageLimit) }
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.reader_error_pdf_page_limit)).assertIsDisplayed()
        compose.onNodeWithTag("reader-pdf-pages").assertDoesNotExist()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).assertDoesNotExist()
        compose.onNodeWithTag(READER_READY_TEST_TAG).assertDoesNotExist()
        compose.onNodeWithTag(READER_NAVIGATOR_TEST_TAG).assertExists()
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.reader_retry_open)).performClick()
        assertTrue(retried)
    }

    @Test
    fun pdfFinderUsesPhysicalPagesAndCancellingTheThumbnailPreviewDoesNotNavigate() {
        val controller = DeferredContentsController(morphology = ReaderMorphology.Pdf)
        compose.setContent {
            ReaderScreen(
                title = "PDF page fixture", controller = controller, opening = false, openError = null,
                controlsVisible = true, onControlsVisibleChange = {}, onClose = {}, onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()
        controller.releaseContents()
        val slider = compose.onNodeWithTag(READER_PROGRESS_TEST_TAG)
        slider.performTouchInput { down(center) }
        compose.onNodeWithTag("reader-pdf-preview-card").assertIsDisplayed()
        slider.performTouchInput { cancel() }
        compose.onNodeWithTag("reader-pdf-preview-card").assertDoesNotExist()
        assertEquals(0, controller.seekCalls.get())
        assertEquals(0, (controller.currentLocation.value as PdfReaderLocation).pageIndex)
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("reader-pdf-page-number").fetchSemanticsNodes().isNotEmpty() }
        val field = compose.onNodeWithTag("reader-pdf-page-number")
        val jump = compose.onNodeWithTag("reader-pdf-jump")
        field.performTextInput("1001")
        jump.assertIsNotEnabled()
        field.performTextReplacement("812")
        jump.assertIsEnabled().performClick()
        compose.waitUntil(5_000) { (controller.currentLocation.value as? PdfReaderLocation)?.pageIndex == 811 }
        assertEquals(1, controller.chapterNavigationCalls.get())
    }

    @Test
    fun contentsSheetOpensBeforeFirstLoadAndReusesTheLoadedLazyList() {
        val controller = DeferredContentsController()
        val done = instrumentation.targetContext.getString(R.string.reader_done)
        compose.setContent {
            ReaderScreen(
                title = "Large contents fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        compose.onNodeWithTag(READER_SHEET_TEST_TAG).assertIsDisplayed()
        compose.onNodeWithTag(READER_CONTENTS_LOADING_TEST_TAG).assertIsDisplayed()
        compose.onNodeWithTag(READER_PROGRESS_TEST_TAG).assertDoesNotExist()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).assertIsDisplayed()
        compose.onNodeWithTag("reader-notes").assertIsDisplayed()
        compose.onNodeWithTag("reader-appearance").assertIsDisplayed()
        compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).assertIsDisplayed()
        assertEquals(1, controller.loadCalls.get())

        controller.releaseContents()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Chapter 1").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Chapter 1").assertIsDisplayed()
        compose.onNodeWithText("Chapter 1000").assertDoesNotExist()

        compose.onNodeWithContentDescription(done).performClick()
        assertStableSheetAndProgress()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        compose.onNodeWithText("Chapter 1").assertIsDisplayed()
        compose.onNodeWithTag(READER_CONTENTS_LOADING_TEST_TAG).assertDoesNotExist()
        assertEquals(1, controller.loadCalls.get())
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        assertStableSheetAndProgress()
    }

    @Test
    fun currentNavigationEntryIsCenteredAfterAsyncLoadAndOnlyRecenteredOnReopen() {
        val controller = DeferredContentsController(initialNavigationEntryId = "chapter-500.xhtml")
        compose.setContent {
            ReaderScreen(
                title = "Navigation selection fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        compose.onNodeWithTag(READER_CONTENTS_LOADING_TEST_TAG).assertIsDisplayed()
        controller.releaseContents()

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("reader-toc:chapter-500.xhtml")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        val list = compose.onNodeWithTag(READER_CONTENTS_LIST_TEST_TAG)
        val selected = compose.onNodeWithTag("reader-toc:chapter-500.xhtml")
        selected.assertIsDisplayed().assertIsSelected()
        val listBounds = list.getUnclippedBoundsInRoot()
        val selectedBounds = selected.getUnclippedBoundsInRoot()
        val listCenter = (listBounds.top.value + listBounds.bottom.value) / 2f
        val selectedCenter = (selectedBounds.top.value + selectedBounds.bottom.value) / 2f
        assertTrue(
            "TOC selection was not centered: list=$listCenter selected=$selectedCenter",
            abs(listCenter - selectedCenter) <= 96f,
        )

        // A user scroll must remain where the user left it; the one-time
        // centering effect is scoped to this sheet opening.
        // Search and actions stay above the lazy list, so the first row is chapter one.
        list.performScrollToIndex(0)
        compose.onNodeWithTag("reader-toc:chapter-1.xhtml").assertIsDisplayed()
        compose.onAllNodesWithTag("reader-toc:chapter-500.xhtml").assertCountEquals(0)
        compose.onNodeWithTag("reader-toc-search").performTextInput("第八百章")
        compose.onNodeWithTag("reader-toc:chapter-800.xhtml").assertIsDisplayed()
        compose.onAllNodesWithTag("reader-toc:chapter-1.xhtml").assertCountEquals(0)
        compose.onNodeWithContentDescription(instrumentation.targetContext.getString(R.string.reader_toc_current)).performClick()
        compose.onNodeWithTag("reader-toc:chapter-500.xhtml").assertIsDisplayed().assertIsSelected()

        val done = instrumentation.targetContext.getString(R.string.reader_done)
        compose.onNodeWithContentDescription(done).performClick()
        assertStableSheetAndProgress()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("reader-toc:chapter-500.xhtml")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNodeWithTag("reader-toc:chapter-500.xhtml").assertIsDisplayed().assertIsSelected()
        assertStableSheetWithoutProgress()
    }

    @Test
    fun contentsSheetKeepsAllPanelTabsAvailableWhileSwitchingNativePanels() {
        val controller = DeferredContentsController()
        compose.setContent {
            ReaderScreen(
                title = "Native panel fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        controller.releaseContents()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(READER_CONTENTS_LIST_TEST_TAG)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNodeWithTag(READER_CONTENTS_LIST_TEST_TAG).assertIsDisplayed()
        assertStableSheetWithoutProgress()
        assertPanelTabsDisplayed()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).assertIsSelected()

        compose.onNodeWithTag("reader-settings").performClick()
        compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).assertIsSelected()
        compose.onNodeWithTag(READER_PREFERENCES_SCROLL_TEST_TAG).assertIsDisplayed()
        assertStableSheetWithoutProgress()
        assertPanelTabsDisplayed()

        compose.onNodeWithTag("reader-notes").performClick()
        compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).assertIsNotFocused()
        compose.onNodeWithTag("reader-notes").assertIsSelected()
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.reader_annotations))
            .assertIsDisplayed()
        assertStableSheetWithoutProgress()
        assertPanelTabsDisplayed()
    }

    private fun assertPanelTabsDisplayed() {
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).assertIsDisplayed()
        compose.onNodeWithTag("reader-notes").assertIsDisplayed()
        compose.onNodeWithTag("reader-appearance").assertIsDisplayed()
        compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).assertIsDisplayed()
    }

    private fun assertStableSheet() {
        compose.onAllNodesWithTag(READER_SHEET_TEST_TAG).assertCountEquals(1)
        compose.onNodeWithTag(READER_SHEET_TEST_TAG).assertIsDisplayed()
    }

    private fun assertStableSheetAndProgress() {
        assertStableSheet()
        compose.onNodeWithTag(READER_PROGRESS_TEST_TAG).assertIsDisplayed()
    }

    @Test
    fun nativeSheetKeepsIdentityWhileSwitchingProgressAndPanelContent() {
        val controller = DeferredContentsController()
        compose.setContent {
            ReaderScreen(
                title = "Persistent native sheet fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        assertStableSheetAndProgress()
        val sheetId = compose.onNodeWithTag(READER_SHEET_TEST_TAG).fetchSemanticsNode().id
        val footer = compose.onNodeWithTag("reader-footer")
        val footerId = footer.fetchSemanticsNode().id
        val bounds = footer.getUnclippedBoundsInRoot()
        val settings = compose.onNodeWithTag(READER_SETTINGS_TEST_TAG)
        val tabBounds = settings.getUnclippedBoundsInRoot()
        fun assertFixedFooter() {
            assertEquals(footerId, footer.fetchSemanticsNode().id)
            assertEquals(bounds, footer.getUnclippedBoundsInRoot())
            assertEquals(compose.onRoot().getUnclippedBoundsInRoot().bottom, bounds.bottom)
            assertEquals(tabBounds, settings.getUnclippedBoundsInRoot())
        }
        assertFixedFooter()

        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        assertStableSheetWithoutProgress()
        assertFixedFooter()
        assertEquals(sheetId, compose.onNodeWithTag(READER_SHEET_TEST_TAG).fetchSemanticsNode().id)

        val done = instrumentation.targetContext.getString(R.string.reader_done)
        compose.onNodeWithContentDescription(done).performTouchInput { click() }
        assertStableSheetAndProgress()
        assertFixedFooter()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).assertIsNotFocused()
        assertEquals(sheetId, compose.onNodeWithTag(READER_SHEET_TEST_TAG).fetchSemanticsNode().id)
        compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).performClick()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).assertIsNotFocused()
        assertStableSheetWithoutProgress()
        assertFixedFooter()
        assertEquals(sheetId, compose.onNodeWithTag(READER_SHEET_TEST_TAG).fetchSemanticsNode().id)
    }

    private fun assertStableSheetWithoutProgress() {
        assertStableSheet()
        compose.onNodeWithTag(READER_PROGRESS_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun readerSwipeExpandsThenScrollsWithFixedFooter() {
        val controller = DeferredContentsController()
        compose.setContent {
            ReaderScreen(
                title = "Native scroll fixture", controller = controller, opening = false,
                openError = null, controlsVisible = true, onControlsVisibleChange = {},
                onClose = {}, onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        controller.releaseContents()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(READER_CONTENTS_LIST_TEST_TAG).fetchSemanticsNodes().isNotEmpty() }
        val list = compose.onNodeWithTag(READER_CONTENTS_LIST_TEST_TAG)
        val partialTop = list.getUnclippedBoundsInRoot().top.value
        val footer = compose.onNodeWithTag(READER_CONTENTS_TEST_TAG)
        val footerTop = footer.getUnclippedBoundsInRoot().top.value
        list.performTouchInput { swipe(Offset(width / 2f, height * 0.9f), Offset(width / 2f, height * 0.2f), 600) }
        compose.waitForIdle()
        assertEquals(footerTop, footer.getUnclippedBoundsInRoot().top.value, 1f)
        val handle = compose.onNodeWithTag("reader-sheet-handle", useUnmergedTree = true)
        val distance = compose.onRoot().getUnclippedBoundsInRoot().let { (it.bottom - it.top).value } *
            instrumentation.targetContext.resources.displayMetrics.density * 0.42f
        compose.waitForIdle()
        logNativeSheetObservation("after_expand_swipe")
        assertNativeSheetAtExpandedAnchor()
        val expandedTop = list.getUnclippedBoundsInRoot().top.value
        assertTrue("Panel swipe did not expand the sheet", expandedTop < partialTop)
        compose.onNodeWithTag("reader-toc:chapter-1.xhtml").assertIsDisplayed()
        assertPanelTabsDisplayed()
        logNativeSheetObservation("before_scroll_swipe")
        list.performTouchInput {
            val start = Offset(width / 2f, height * 0.8f)
            val end = Offset(width / 2f, height * 0.2f)
            Log.i("ANDROID03Sheet", "stage=scroll_input widthPx=$width heightPx=$height startPx=$start endPx=$end durationMs=600")
            swipe(start, end, 600)
        }
        logNativeSheetObservation("after_scroll_swipe")
        compose.onAllNodesWithTag("reader-toc:chapter-1.xhtml").assertCountEquals(0)
        list.performScrollToIndex(0)
        list.performTouchInput { swipe(Offset(width / 2f, height * 0.15f), Offset(width / 2f, height * 0.75f), 600) }
        compose.waitForIdle()
        assertEquals(expandedTop, list.getUnclippedBoundsInRoot().top.value, 1f)
        handle.performTouchInput { swipe(center, center + Offset(0f, distance), 600) }
        compose.waitForIdle()
        logNativeSheetObservation("after_collapse_swipe")
        assertTrue("Sheet did not return to partial height", list.getUnclippedBoundsInRoot().top.value > expandedTop)
        assertPanelTabsDisplayed()
        assertEquals(0, controller.previousPageCalls.get())
        assertEquals(0, controller.nextPageCalls.get())
    }

    private fun assertNativeSheetAtExpandedAnchor() {
        val root = compose.onRoot()
        val sheet = compose.onNodeWithTag(READER_SHEET_TEST_TAG)
        val expandedHandleMatcher = SemanticsMatcher("Native sheet exposes Collapse without Expand") { node ->
            node.config.contains(SemanticsActions.Collapse) && !node.config.contains(SemanticsActions.Expand)
        }
        val expandedHandles = compose.onAllNodes(expandedHandleMatcher, useUnmergedTree = true)
        val handle = compose.onNode(expandedHandleMatcher, useUnmergedTree = true)
        // Native offset placement rounds to pixels; this is tighter than the existing 1 dp bounds checks.
        val roundingToleranceDp = 1f / instrumentation.targetContext.resources.displayMetrics.density
        // The full-height sheet's Expanded anchor is offset zero. Use unclipped bounds so clipping
        // cannot make an intermediate sheet position appear aligned with the root.
        compose.waitUntil(timeoutMillis = 5_000) {
            expandedHandles.fetchSemanticsNodes().size == 1 &&
                abs(handle.getUnclippedBoundsInRoot().top.value - root.getUnclippedBoundsInRoot().top.value) <= roundingToleranceDp &&
                abs(sheet.getUnclippedBoundsInRoot().bottom.value - root.getUnclippedBoundsInRoot().bottom.value) <= roundingToleranceDp
        }
        expandedHandles.assertCountEquals(1)
        val rootBounds = root.getUnclippedBoundsInRoot()
        val handleBounds = handle.getUnclippedBoundsInRoot()
        val sheetBounds = sheet.getUnclippedBoundsInRoot()
        assertEquals("Expanded drag handle top", rootBounds.top.value, handleBounds.top.value, roundingToleranceDp)
        assertEquals("Expanded sheet bottom", rootBounds.bottom.value, sheetBounds.bottom.value, roundingToleranceDp)
        Log.i(
            "ANDROID03Sheet",
            "stage=expanded_anchor_verified collapse=true expand=false rootUnclippedDp=$rootBounds " +
                "handleUnclippedDp=$handleBounds sheetUnclippedDp=$sheetBounds roundingToleranceDp=$roundingToleranceDp",
        )
    }

    private fun logNativeSheetObservation(stage: String) {
        Log.i(
            "ANDROID03Sheet",
            "stage=$stage elapsedMs=${SystemClock.elapsedRealtime()} " +
                "testClockMs=${compose.mainClock.currentTime} autoAdvance=${compose.mainClock.autoAdvance} " +
                "density=${instrumentation.targetContext.resources.displayMetrics.density}",
        )
        listOf(
            "root" to compose.onRoot(),
            "sheet" to compose.onNodeWithTag(READER_SHEET_TEST_TAG),
            "list" to compose.onNodeWithTag(READER_CONTENTS_LIST_TEST_TAG),
        ).forEach { (name, interaction) ->
            val node = interaction.fetchSemanticsNode()
            Log.i(
                "ANDROID03Sheet",
                "stage=$stage node=$name id=${node.id} clippedPx=${node.boundsInRoot} " +
                    "unclippedDp=${interaction.getUnclippedBoundsInRoot()}",
            )
        }
        // M3 actions describe currentValue/allowed transitions, not a settled anchor.
        val nativeNodes = compose.onAllNodes(
            SemanticsMatcher("Native sheet actions or state") { node ->
                node.config.contains(SemanticsActions.Expand) ||
                    node.config.contains(SemanticsActions.Collapse) ||
                    node.config.contains(SemanticsProperties.StateDescription) ||
                    node.config.contains(SemanticsProperties.PaneTitle)
            },
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        Log.i("ANDROID03Sheet", "stage=$stage nativeNodeCount=${nativeNodes.size}")
        nativeNodes.forEach { node ->
            val state = if (node.config.contains(SemanticsProperties.StateDescription)) {
                node.config[SemanticsProperties.StateDescription]
            } else null
            Log.i(
                "ANDROID03Sheet",
                "stage=$stage nativeId=${node.id} clippedPx=${node.boundsInRoot} " +
                    "expand=${node.config.contains(SemanticsActions.Expand)} " +
                    "collapse=${node.config.contains(SemanticsActions.Collapse)} stateDescription=$state",
            )
        }
        val firstChapter = compose.onAllNodesWithTag("reader-toc:chapter-1.xhtml").fetchSemanticsNodes()
        Log.i(
            "ANDROID03Sheet",
            "stage=$stage chapter1NodeCount=${firstChapter.size} " +
                "chapter1ClippedPx=${firstChapter.map { it.boundsInRoot }}",
        )
    }

    @Test
    fun nativeSheetFooterBoundsStayFixedAcrossIntermediateDragMoves() {
        val controller = DeferredContentsController()
        compose.setContent {
            ReaderScreen(
                title = "Native drag bounds fixture", controller = controller, opening = false,
                openError = null, controlsVisible = true, onControlsVisibleChange = {},
                onClose = {}, onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()
        compose.onNodeWithTag(READER_CONTENTS_TEST_TAG).performClick()
        controller.releaseContents()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag(READER_CONTENTS_LIST_TEST_TAG).fetchSemanticsNodes().isNotEmpty()
        }

        val footer = compose.onNodeWithTag(READER_CONTENTS_TEST_TAG)
        val initialFooter = footer.getUnclippedBoundsInRoot()
        fun assertFooterStable(step: String) {
            val actual = footer.getUnclippedBoundsInRoot()
            assertEquals("$step footer left", initialFooter.left.value, actual.left.value, 1f)
            assertEquals("$step footer top", initialFooter.top.value, actual.top.value, 1f)
            assertEquals("$step footer right", initialFooter.right.value, actual.right.value, 1f)
            assertEquals("$step footer bottom", initialFooter.bottom.value, actual.bottom.value, 1f)
        }

        val list = compose.onNodeWithTag(READER_CONTENTS_LIST_TEST_TAG)
        val listBounds = list.getUnclippedBoundsInRoot()
        val initialListTop = listBounds.top.value
        val density = instrumentation.targetContext.resources.displayMetrics.density
        val handle = compose.onNodeWithTag("reader-sheet-handle", useUnmergedTree = true)
        fun handleCenter(): Offset {
            val bounds = handle.getUnclippedBoundsInRoot()
            return Offset((bounds.left + bounds.right).value * density / 2, (bounds.top + bounds.bottom).value * density / 2)
        }
        val start = handleCenter()
        val dragTargets = listOf(
            Offset(start.x, start.y - 40f * density),
            Offset(start.x, start.y - 80f * density),
            Offset(start.x, start.y - 120f * density),
        )
        compose.onRoot().performTouchInput { down(start) }
        var previousExpandTop = initialListTop
        try {
            dragTargets.forEachIndexed { index, target ->
                compose.onRoot().performTouchInput { moveTo(target, delayMillis = 32) }
                compose.waitForIdle()
                assertFooterStable("expand move ${index + 1}")
                val currentTop = list.getUnclippedBoundsInRoot().top.value
                if (index > 0) {
                    assertTrue(
                        "expand move ${index + 1} did not move the sheet upward: previous=$previousExpandTop current=$currentTop",
                        currentTop <= previousExpandTop,
                    )
                }
                previousExpandTop = currentTop
            }
        } finally {
            compose.onRoot().performTouchInput { up() }
        }
        compose.waitForIdle()
        assertFooterStable("expand end")
        assertTrue(
            "held expand did not move the sheet upward: initial=$initialListTop final=$previousExpandTop",
            previousExpandTop < initialListTop,
        )

        // Settle at the full-height anchor before sampling the downward drag.
        val distance = compose.onRoot().getUnclippedBoundsInRoot().let { (it.bottom - it.top).value } * density * 0.42f
        list.performScrollToIndex(0)
        compose.waitForIdle()
        val expandedListBounds = list.getUnclippedBoundsInRoot()
        val expandedTopBeforeCollapse = expandedListBounds.top.value
        val collapseStart = handleCenter()
        val collapseTargets = listOf(
            Offset(collapseStart.x, collapseStart.y + 40f * density),
            Offset(collapseStart.x, collapseStart.y + 80f * density),
            Offset(collapseStart.x, collapseStart.y + 120f * density),
        )
        compose.onRoot().performTouchInput { down(collapseStart) }
        var previousCollapseTop = expandedTopBeforeCollapse
        try {
            collapseTargets.forEachIndexed { index, target ->
                compose.onRoot().performTouchInput { moveTo(target, delayMillis = 32) }
                compose.waitForIdle()
                assertFooterStable("collapse move ${index + 1}")
                val currentTop = list.getUnclippedBoundsInRoot().top.value
                if (index > 0) {
                    assertTrue(
                        "collapse move ${index + 1} did not move the sheet downward: previous=$previousCollapseTop current=$currentTop",
                        currentTop >= previousCollapseTop,
                    )
                }
                previousCollapseTop = currentTop
            }
        } finally {
            compose.onRoot().performTouchInput { up() }
        }
        compose.waitForIdle()
        assertFooterStable("collapse end")
        assertTrue(
            "held collapse did not move the sheet downward: initial=$expandedTopBeforeCollapse final=$previousCollapseTop",
            previousCollapseTop > expandedTopBeforeCollapse,
        )
    }

    @Test
    fun progressSliderCommitsOneSeekForACompletedUserChange() {
        val controller = DeferredContentsController()
        compose.setContent {
            ReaderScreen(
                title = "Progress fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag(READER_PROGRESS_TEST_TAG)
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress -> setProgress(0.8f) }
        compose.waitUntil(timeoutMillis = 5_000) { controller.seekCalls.get() == 1 }
        assertEquals(1, controller.seekCalls.get())
        assertTrue(checkNotNull(controller.lastSeek.get()) > 0.5)
    }

    @Test
    fun reflowableProgressArrowsNavigateChaptersInsteadOfPages() {
        // Chapter navigation follows the engine's explicit TOC identity, not href guessing.
        val controller = DeferredContentsController(initialNavigationEntryId = "chapter-1.xhtml")
        val previousChapter = instrumentation.targetContext.getString(R.string.reader_previous_chapter)
        val nextChapter = instrumentation.targetContext.getString(R.string.reader_next_chapter)
        compose.setContent {
            ReaderScreen(
                title = "Chapter arrow fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        controller.releaseContents()
        // The outline loads off the UI thread after the gate opens.
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(nextChapter) and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithContentDescription(previousChapter).assertIsNotEnabled()
        compose.onNodeWithContentDescription(nextChapter).assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { controller.chapterNavigationCalls.get() == 1 }

        assertEquals(0, controller.previousPageCalls.get())
        assertEquals(0, controller.nextPageCalls.get())
        assertEquals("chapter-2.xhtml", controller.currentLocation.value?.let { (it as ReflowReaderLocation).resourceKey })
    }

    @Test
    fun progressSliderRespondsToARealDragGestureAndCommitsOnce() {
        val controller = DeferredContentsController()
        compose.setContent {
            ReaderScreen(
                title = "Progress drag fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag(READER_PROGRESS_TEST_TAG).performTouchInput {
            swipe(
                start = centerLeft + Offset(30f, 0f),
                end = centerRight - Offset(30f, 0f),
                durationMillis = 500,
            )
        }

        val preview = compose.onNodeWithTag(READER_PROGRESS_TEST_TAG)
            .fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo]
        assertTrue("Slider preview remained at ${preview.current}", preview.current > 0.5f)
        compose.waitUntil(timeoutMillis = 5_000) { controller.seekCalls.get() == 1 }
        assertEquals(1, controller.seekCalls.get())
        assertTrue(checkNotNull(controller.lastSeek.get()) > 0.5)
    }

    @Test
    fun rejectedProgressSeekRestoresTheOriginalValueAndShowsAnError() {
        val controller = DeferredContentsController().apply { seekAccepted = false }
        val errorMessage = instrumentation.targetContext.getString(R.string.reader_progress_seek_failed)
        compose.setContent {
            ReaderScreen(
                title = "Rejected progress fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag(READER_PROGRESS_TEST_TAG)
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress -> setProgress(0.8f) }
        compose.onNodeWithText(errorMessage).assertIsDisplayed()
        val range = compose.onNodeWithTag(READER_PROGRESS_TEST_TAG)
            .fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0f, range.current, 0.0001f)
        assertEquals(1, controller.seekCalls.get())
    }

    @Test
    fun progressStatusLivesBelowTheReadingBodyAndNotInsideVisibleControls() {
        val controller = DeferredContentsController()
        val controlsVisible = mutableStateOf(false)
        val progress = instrumentation.targetContext.getString(R.string.reader_progress_percent, 0)
        compose.setContent {
            ReaderScreen(
                title = "Passive progress fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = controlsVisible.value,
                onControlsVisibleChange = { controlsVisible.value = it },
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag(READER_PASSIVE_STATUS_TEST_TAG).assertIsDisplayed()
        compose.onNodeWithText(progress).assertIsDisplayed()

        val viewport = compose.onNodeWithTag(READER_NAVIGATOR_TEST_TAG)
        val pagedBottom = viewport.getUnclippedBoundsInRoot().bottom
        val preferences = controller.preferences.value
        compose.runOnIdle {
            controller.updatePreferences(preferences.copy(
                epub = preferences.epub.copy(flow = ReaderReadingMode.ContinuousScroll),
            ))
        }
        assertEquals(pagedBottom, viewport.getUnclippedBoundsInRoot().bottom)
        compose.onNodeWithText(progress).assertIsDisplayed()

        compose.runOnIdle { controlsVisible.value = true }
        compose.onNodeWithTag(READER_PASSIVE_STATUS_TEST_TAG).assertDoesNotExist()
        compose.onNodeWithText(progress).assertDoesNotExist()
        compose.onNodeWithTag(READER_PROGRESS_TEST_TAG).assertIsDisplayed()
    }

    private fun openSettings(controller: DeferredContentsController, fontScale: Float? = null) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides (fontScale?.let { Density(density.density, it) } ?: density)) {
                ReaderScreen(
                    title = "Single-page settings fixture",
                    controller = controller,
                    opening = false,
                    openError = null,
                    controlsVisible = true,
                    onControlsVisibleChange = {},
                    onClose = {},
                    onNavigatorContainerReady = {},
                )
            }
        }
        showTestHostOverKeyguard()
        compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).performClick()
    }

    @Test
    fun choiceFeedbackFollowsRoundedSegmentsWithoutShrinkingTouchTargets() {
        val compact = mutableStateOf(true)
        val selected = mutableStateOf("a")
        compose.setContent {
            WarmPageTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ReaderChoiceRow(
                        options = listOf(ReaderCompactOption("a", "A", tag = "a"), ReaderCompactOption("b", "B", tag = "b")),
                        value = selected.value, enabled = true, role = Role.Tab, compact = compact.value,
                        onChange = { selected.value = it },
                    )
                }
            }
        }
        showTestHostOverKeyguard()
        for (small in listOf(true, false)) {
            compose.runOnIdle { compact.value = small }
            val button = compose.onNodeWithTag("b")
            val bounds = button.getUnclippedBoundsInRoot()
            assertTrue(bounds.bottom - bounds.top >= 48.dp)
            val before = button.captureToImage().toPixelMap()
            val x = before.width / 4
            val y = before.height / 2
            button.performMouseInput { enter(center) }
            try {
                compose.waitUntil(timeoutMillis = 3_000) {
                    button.captureToImage().toPixelMap()[x, y] != before[x, y]
                }
                val hover = button.captureToImage().toPixelMap()
                val inset = if (small) with(compose.density) { 10.dp.roundToPx() } else 0
                assertEquals("Rounded corner", before[1, inset + 1], hover[1, inset + 1])
                if (small) {
                    assertEquals("Above segment", before[x, inset / 2], hover[x, inset / 2])
                    assertEquals("Below segment", before[x, before.height - inset / 2], hover[x, before.height - inset / 2])
                }
            } finally {
                button.performMouseInput { exit() }
            }
            button.performTouchInput { click(Offset(center.x, 1f)) }
            button.assertIsSelected()
            compose.onNodeWithTag("a").performTouchInput { click(Offset(center.x, height - 2f)) }.assertIsSelected()
        }
    }

    @Test
    fun pdfPaperOptionsFitInBothLanguagesAndAllowRestoringAutomaticPaper() {
        val locale = mutableStateOf(java.util.Locale.US)
        val controller = DeferredContentsController(morphology = ReaderMorphology.Pdf)
        val setting = com.ermao.library.shared.modules.reader.ReaderSettingsCatalog.androidSettings.single { it.id == "pdfPaper" }
        compose.setContent {
            val configuration = android.content.res.Configuration(LocalConfiguration.current).apply { setLocale(locale.value) }
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalDensity provides Density(LocalDensity.current.density, 1.3f),
            ) {
                ReaderScreen(
                    title = "PDF paper", controller = controller, opening = false, openError = null,
                    controlsVisible = true, onControlsVisibleChange = {}, onClose = {}, onNavigatorContainerReady = {},
                )
            }
        }
        showTestHostOverKeyguard()
        compose.onNodeWithTag("reader-appearance").performClick()
        compose.onNodeWithTag("reader-setting-sheet-pdfAppearance").performScrollTo().performClick()
        for (language in listOf(java.util.Locale.US, java.util.Locale.SIMPLIFIED_CHINESE)) {
            compose.runOnIdle { locale.value = language }
            for (option in setting.options.reversed()) {
                val label = if (language.language == "zh") option.chinese else option.english
                val layouts = mutableListOf<TextLayoutResult>()
                val withinSetting = hasText(label) and hasAnyAncestor(hasTestTag("reader-setting-pdfPaper"))
                compose.onNode(withinSetting, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                assertTrue("$label overflow", !layouts.single().hasVisualOverflow)
                compose.onNode(withinSetting).performClick().assertIsSelected()
                assertEquals(option.value, setting.value(controller.preferences.value))
            }
        }
    }

    @Test
    fun largeReaderSettingLabelsFitAndSwitchRemainsTouchable() {
        val controller = DeferredContentsController()
        val initiallyOn = controller.preferences.value.display.showClock
        openSettings(controller, fontScale = 1.3f)
        compose.onNodeWithTag("reader-setting-sheet-interface").performScrollTo().performClick()
        assertSettingLabelFits("progressStyle")
        assertSettingLabelFits("showClock")
        compose.onNodeWithTag("reader-setting-control-showClock").assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(centerRight - Offset(30.dp.toPx(), 0f)) }
        compose.waitUntil { controller.preferences.value.display.showClock != initiallyOn }
        compose.onNodeWithTag("reader-action-close").performClick()
        compose.onNodeWithTag("reader-setting-sheet-layout").performScrollTo().performClick()
        assertSettingLabelFits("textFlow")
    }

    @Test
    fun androidReaderSettingsFollowSharedReflowableSpreadCatalog() {
        openSettings(DeferredContentsController())
        compose.onNodeWithTag("reader-setting-section-card-interface").assertIsDisplayed()
        compose.onNodeWithTag("reader-setting-sheet-interface").performScrollTo().performClick()
        assertSettingLabelFits("progressStyle")
        compose.onNodeWithTag("reader-setting-textSpread").assertDoesNotExist()
        compose.onNodeWithTag("reader-action-close").performClick()
        compose.onNodeWithTag("reader-setting-sheet-layout").performScrollTo().performClick()
        assertSettingLabelFits("textFlow")
        compose.onNodeWithTag("reader-setting-textSpread").performScrollTo().assertIsDisplayed()
    }

    private fun assertSettingLabelFits(id: String) {
        val setting = com.ermao.library.shared.modules.reader.ReaderSettingsCatalog.androidSettings.single { it.id == id }
        val label = localized(setting.chinese, setting.english)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("reader-setting-$id")), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertTrue(
            "$id is clipped: box=${layout.size}, text=${layout.multiParagraph.width}×${layout.multiParagraph.height}, " +
                "last baseline=${layout.lastBaseline}, lines=${layout.lineCount}",
            !layout.hasVisualOverflow,
        )
        if (label == setting.chinese) assertEquals("$id split a short Chinese label", 1, layout.lineCount)
    }

    @Test
    fun fixedReaderControlsHideTechnicalDisabledReason() {
        val controller = DeferredContentsController()
        compose.setContent {
            ReaderScreen(
                title = "Fixed control fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).performClick()
        val notImplemented = com.ermao.library.shared.modules.reader.ReaderSettingsCatalog
            .availabilityReasons.getValue("notImplemented")
            .let { localized(it.chinese, it.english) }
        compose.onNodeWithTag("reader-setting-sheet-turning").performScrollTo().performClick()
        compose.onNodeWithTag("reader-setting-control-swipePageTurn")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()

        assertTrue(compose.onAllNodesWithText(notImplemented).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun unsupportedAndTemporaryReaderControlsUseCanonicalReasons() {
        val controller = DeferredContentsController(
            unavailable = setOf(ReaderControl.Swipe), supportsSmartOptimization = false,
        )
        val notImplemented = com.ermao.library.shared.modules.reader.ReaderSettingsCatalog
            .availabilityReasons.getValue("notImplemented")
            .let { localized(it.chinese, it.english) }
        val publicationConstraint = com.ermao.library.shared.modules.reader.ReaderSettingsCatalog
            .availabilityReasons.getValue("publicationConstraint")
        val constraintCopy = if (
            instrumentation.targetContext.resources.configuration.locales[0].language == "zh"
        ) {
            publicationConstraint.chinese
        } else {
            publicationConstraint.english
        }
        compose.setContent {
            ReaderScreen(
                title = "Unavailable control fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).performClick()
        compose.onNodeWithTag("reader-setting-sheet-optimization").performScrollTo().performClick()
        compose.onNodeWithTag("reader-setting-control-optimization")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        assertTrue(compose.onAllNodesWithText(notImplemented).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("reader-action-close").performClick()
        compose.onNodeWithTag("reader-setting-sheet-turning").performScrollTo().performClick()
        compose.onNodeWithTag("reader-setting-control-swipePageTurn")
            .performScrollTo()
            .assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText(constraintCopy).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun advancedReaderSettingsKeepGroupedSectionsAndRestoreParentPosition() {
        val controller = DeferredContentsController()
        compose.setContent {
            ReaderScreen(
                title = "Advanced settings fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag("reader-appearance").performClick()
        val advanced = compose.onNodeWithTag("reader-advanced-settings")
            .performScrollTo()
            .assertIsDisplayed()
        val before = advanced.fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithTag("reader-preference-detail-advanced").assertDoesNotExist()
        advanced.performClick()
        compose.onNodeWithTag("reader-setting-section-card-paragraph")
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithTag("reader-action-close").performClick()
        compose.onNodeWithTag("reader-preference-detail-advanced").assertDoesNotExist()
        assertEquals(before, advanced.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test
    fun readerSettingsPreserveSwitchSegmentedChoiceSheetAndResetInteractions() {
        val initial = ReaderPreferences().copy(
            display = ReaderPreferences().display.copy(showClock = false),
        )
        val controller = DeferredContentsController(initialPreferences = initial)
        val reset = com.ermao.library.shared.modules.reader.ReaderSettingsCatalog.settings
            .first { it.id == "reset" }
            .let { setting -> localized(setting.chinese, setting.english) }
        compose.setContent {
            ReaderScreen(
                title = "Settings interaction fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).performClick()
        compose.onNodeWithTag("reader-setting-sheet-optimization").performScrollTo().performClick()
        val optimization = compose.onNodeWithTag("reader-setting-control-optimization")
        optimization.performScrollTo().assertIsEnabled().assertIsOn().performClick()
        compose.waitUntil { !controller.preferences.value.epub.optimization.enabled }
        optimization.assertIsOff()
        compose.onNodeWithTag("reader-action-close").performClick()
        compose.onNodeWithTag("reader-appearance").performClick()
        compose.onNodeWithTag("reader-advanced-settings").performScrollTo().performClick()
        val ruby = compose.onNodeWithTag("reader-setting-control-ruby")
        ruby.performScrollTo().assertIsOn().performClick()
        compose.waitUntil { !controller.preferences.value.epub.design.ruby }
        ruby.assertIsOff()
        compose.onNodeWithTag("reader-action-close").performClick()
        compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).performClick()
        compose.onNodeWithTag("reader-setting-sheet-interface").performScrollTo().performClick()
        compose.onNodeWithTag("reader-setting-control-showClock").performScrollTo().performClick()
        compose.waitUntil { controller.preferences.value.display.showClock }
        compose.onNodeWithTag("reader-setting-control-showClock").assertIsOn()
        compose.onNodeWithTag("reader-setting-control-progressStyle").performScrollTo().performClick()
        compose.onNodeWithTag("reader-option-progressStyle-percent").performScrollTo().performClick()
        compose.onNodeWithTag("reader-option-progressStyle-percent").assertDoesNotExist()
        compose.waitUntil {
            controller.preferences.value.display.progressStyle.wireValue == "percent"
        }

        compose.onNodeWithTag("reader-action-close").performClick()
        compose.onNodeWithTag("reader-setting-sheet-layout").performScrollTo().performClick()
        compose.onNodeWithTag("reader-option-textFlow-scrolled").performScrollTo().performClick()
        compose.waitUntil { controller.preferences.value.epub.flow.wireValue == "scrolled" }
        compose.onNodeWithTag("reader-action-close").performClick()
        compose.onNodeWithText(reset).performScrollTo().performClick()
        compose.waitUntil { controller.preferences.value == ReaderPreferences() }
    }

    @Test
    fun customPaperColorCanBePreviewedAndSavedWithoutTypingAColorCode() {
        val context = instrumentation.targetContext
        val controller = DeferredContentsController(
            styleAssets = com.ermao.library.features.reader.infrastructure.AndroidReaderStyleAssets(context, "style-editor-test"),
        )
        compose.setContent {
            ReaderScreen(
                title = "Theme fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()
        compose.onNodeWithTag("reader-appearance").performClick()
        compose.onNodeWithTag("reader-sheet-toggle").assertDoesNotExist()
        compose.onNodeWithTag("reader-comfort-fontFamily").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.reader_style_chinese)).assertIsDisplayed()
        compose.onNodeWithTag("reader-action-close").performClick()
        val paper = compose.onNodeWithTag("reader-paper")
        paper.performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.reader_paper_grid)).performScrollTo().performClick()
        compose.waitUntil { controller.preferences.value.epub.personal.paper == "grid" }
        assertTrue(controller.preferences.value.epub.personal.themes.isEmpty())
        paper.performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.reader_style_follow)).performScrollTo().performClick()
        compose.waitUntil { controller.preferences.value.epub.personal.paper == "theme" }
        compose.onNodeWithTag("reader-theme-strip").performScrollTo()
        compose.onNodeWithContentDescription(context.getString(R.string.reader_style_newtheme)).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.reader_style_panel)).performScrollTo().performClick()
        compose.onNodeWithTag("reader-color-wheel").performTouchInput { click(center + Offset(width / 4f, 0f)) }
        compose.onNodeWithText(context.getString(R.string.reader_style_apply)).performClick()
        compose.onNodeWithText(context.getString(R.string.reader_style_background)).performScrollTo().performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.reader_style_brightness))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        compose.onNodeWithTag("reader-color-wheel").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.reader_style_apply)).performClick()
        compose.onNodeWithText(context.getString(R.string.reader_style_night)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.reader_style_save)).performScrollTo().performClick()
        compose.waitUntil { controller.preferences.value.epub.personal.themes.isNotEmpty() }
        val personal = controller.preferences.value.epub.personal
        val theme = personal.themes.single()
        assertEquals("#000000", theme.background)
        assertTrue(theme.panel.matches(Regex("#[0-9A-Fa-f]{6}")))
        assertEquals(theme.id, personal.night)
    }

    @Test
    fun eInkSwitchKeepsThePreviousThemeAndFontControls() {
        val defaults = ReaderPreferences()
        val black = defaults.copy(appearance = defaults.appearance.copy(
            theme = com.ermao.library.shared.modules.reader.ReaderTheme.Black,
        ))
        val controller = DeferredContentsController(initialPreferences = black)
        compose.setContent {
            ReaderScreen(
                title = "E Ink fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()
        compose.onNodeWithTag("reader-appearance").performClick()
        val toggle = compose.onNodeWithTag("reader-setting-control-eInk")
        toggle.performScrollTo().assertIsOff().performClick()
        compose.waitUntil { controller.preferences.value.appearance.eInk }
        toggle.assertIsOn()
        val font = compose.onNodeWithTag("reader-setting-control-fontSize")
        font.performScrollTo().performClick()
        compose.onNodeWithTag("reader-option-fontSize-22").performScrollTo().performClick()
        compose.waitUntil { controller.preferences.value.epub.fontSize == 22 }
        compose.onNodeWithText("22 px").performScrollTo().assertIsDisplayed()
        font.performClick()
        compose.onNodeWithTag("reader-slider-fontSize").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress -> setProgress(23f) }
        compose.waitUntil { controller.preferences.value.epub.fontSize == 23 }
        compose.onNodeWithTag("reader-action-close").performClick()
        compose.onNodeWithText("23 px").assertIsDisplayed()
        toggle.performScrollTo().performClick()
        compose.waitUntil { !controller.preferences.value.appearance.eInk }
        toggle.assertIsOff()
        assertEquals(black.copy(epub = black.epub.copy(fontSize = 23)), controller.preferences.value)
    }

    @Test
    fun readerPageWidthUsesCanonicalNarrowViewportState() {
        val controller = DeferredContentsController()
        val pageWidth = com.ermao.library.shared.modules.reader.ReaderSettingsCatalog.settings
            .first { it.id == "textPageWidth" }
            .let { setting -> localized(setting.chinese, setting.english) }
        compose.setContent {
            ReaderScreen(
                title = "Number setting fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag("reader-appearance").performClick()
        assertSettingLabelFits("fontSize")
        compose.onNodeWithTag("reader-setting-sheet-measure").performScrollTo().performClick()
        assertSettingLabelFits("textPageWidth")
        compose.onNodeWithTag("reader-setting-textPageWidth").performScrollTo()
        compose.onNodeWithContentDescription(pageWidth).assertIsNotEnabled()
        val narrowViewport = com.ermao.library.shared.modules.reader.ReaderSettingsCatalog
            .availabilityReasons.getValue("narrowViewport")
            .let { localized(it.chinese, it.english) }
        compose.onNodeWithText(narrowViewport).assertDoesNotExist()
        assertEquals(ReaderPreferences().epub.pageWidth, controller.preferences.value.epub.pageWidth)
    }

    @Test
    fun notesTabsSwitchWhenAnnotationsAreSupported() {
        val controller = DeferredContentsController(supportsAnnotations = true)
        compose.setContent {
            ReaderScreen(
                title = "Notes fixture",
                controller = controller,
                opening = false,
                openError = null,
                controlsVisible = true,
                onControlsVisibleChange = {},
                onClose = {},
                onNavigatorContainerReady = {},
            )
        }
        showTestHostOverKeyguard()

        compose.onNodeWithTag("reader-notes").performClick()
        val annotations = instrumentation.targetContext.getString(R.string.reader_annotations)
        compose.onNodeWithText(annotations).performClick()
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.reader_annotations_empty))
            .assertIsDisplayed()
    }

    private fun showTestHostOverKeyguard() {
        instrumentation.runOnMainSync {
            listOf(Stage.RESUMED, Stage.PAUSED, Stage.STOPPED).forEach { stage ->
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage).forEach { activity ->
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
        instrumentation.waitForIdleSync()
    }

    private fun localized(chinese: String, english: String): String =
        if (instrumentation.targetContext.resources.configuration.locales[0].language == "zh") chinese else english

    private class DeferredContentsController(
        private val unavailable: Set<ReaderControl> = emptySet(),
        initialPreferences: ReaderPreferences = ReaderPreferences(),
        supportsAnnotations: Boolean = false,
        supportsSmartOptimization: Boolean = true,
        initialNavigationEntryId: String? = null,
        override val styleAssets: com.ermao.library.features.reader.application.ReaderStyleAssets? = null,
        override val morphology: ReaderMorphology = ReaderMorphology.Reflowable,
    ) : ReaderScreenController {
        private val loadGate = CompletableDeferred<Unit>()
        private val contentsMutex = Mutex()
        private var contentsLoaded = false
        val loadCalls = AtomicInteger()
        val seekCalls = AtomicInteger()
        val previousPageCalls = AtomicInteger()
        val nextPageCalls = AtomicInteger()
        val chapterNavigationCalls = AtomicInteger()
        val lastSeek = AtomicReference<Double?>()
        var seekAccepted = true
        private val entries = (1..1_000).map { number ->
            val href = "chapter-$number.xhtml"
            ReaderTocEntry(
                title = "Chapter $number",
                location = if (morphology == ReaderMorphology.Comic) {
                    ComicReaderLocation(resourceHref = "pages/${number - 1}", pageIndex = number - 1)
                } else if (morphology == ReaderMorphology.Pdf) {
                    PdfReaderLocation(pageIndex = number - 1, pageProgression = 0.0)
                } else ReflowReaderLocation(
                    resourceKey = href,
                    progression = 0.0,
                    totalProgression = (number - 1).toDouble() / 999.0,
                    position = number,
                ),
                id = href,
                index = number - 1,
            )
        }

        override val capabilities = readerPlatformCapabilities(
            morphology = morphology, volumeKeys = true, pdfZoom = false, pdfFit = morphology == ReaderMorphology.Pdf,
        )
            .copy(supportsAnnotations = supportsAnnotations, supportsSmartOptimization = supportsSmartOptimization)
        private val locationState = MutableStateFlow<ReaderLocation?>(entries.first().location)
        override val currentLocation: StateFlow<ReaderLocation?> = locationState
        override val contentError = MutableStateFlow<ReaderError?>(null)
        private val preferenceState = MutableStateFlow(initialPreferences)
        override val preferences: StateFlow<ReaderPreferences> = preferenceState
        private val navigationEntryIdState = MutableStateFlow(initialNavigationEntryId)
        override val currentNavigationEntryId: StateFlow<String?>? = navigationEntryIdState
        override val resumeNotice: StateFlow<ReaderResumeNotice?> = MutableStateFlow(null)
        override val resumeActionFailed: StateFlow<Boolean> = MutableStateFlow(false)
        override val bookmarks: StateFlow<List<ReaderBookmark>> = MutableStateFlow(emptyList())
        override val bookmarkSyncPending: StateFlow<Boolean> = MutableStateFlow(false)
        // Comic and PDF sessions expose their page targets at preparation time. Only text loads its outline on demand.
        override val tableOfContents: List<ReaderTocEntry> =
            if (morphology == ReaderMorphology.Reflowable) emptyList() else entries

        override suspend fun loadTableOfContents(): List<ReaderTocEntry> = contentsMutex.withLock {
            if (!contentsLoaded) {
                loadCalls.incrementAndGet()
                loadGate.await()
                contentsLoaded = true
            }
            entries
        }

        override fun unavailableControls(preferences: ReaderPreferences): Set<ReaderControl> = unavailable

        fun releaseContents() {
            loadGate.complete(Unit)
        }

        override fun goPrevious(): Boolean { previousPageCalls.incrementAndGet(); return false }
        override fun goNext(): Boolean { nextPageCalls.incrementAndGet(); return false }
        override fun goTo(location: ReaderLocation): Boolean {
            chapterNavigationCalls.incrementAndGet()
            locationState.value = location
            return true
        }
        override fun goToTotalProgression(totalProgression: Double): Boolean {
            seekCalls.incrementAndGet()
            lastSeek.set(totalProgression)
            return seekAccepted
        }
        override fun dismissResumeNotice() = Unit
        override fun returnToResumeNotice() = false
        override fun updatePreferences(updated: ReaderPreferences) {
            preferenceState.value = updated
        }
        override fun toggleCurrentBookmark(): ReaderBookmarkChange? = null
        override fun removeBookmark(id: String) = false
        override fun goToBookmark(id: String) = false
        override suspend fun flush() = Unit
        override suspend fun close() = Unit
    }
}
