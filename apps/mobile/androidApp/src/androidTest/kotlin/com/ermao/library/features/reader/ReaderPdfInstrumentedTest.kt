package com.ermao.library.features.reader

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.view.descendants
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onAllNodesWithTag
import com.ermao.library.features.reader.application.AutoReading
import com.ermao.library.features.reader.application.PdfTextPanel
import com.ermao.library.features.reader.application.PdfTextProblem
import com.ermao.library.features.reader.application.ReaderPdfTextTools
import com.ermao.library.shared.modules.tts.TtsPlaybackState
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.ermao.library.R
import com.ermao.library.features.reader.infrastructure.AndroidReaderBookmarkStore
import com.ermao.library.features.reader.infrastructure.AndroidReaderPreferencesStore
import com.ermao.library.features.reader.infrastructure.pdfEditionKey
import com.ermao.library.features.reader.infrastructure.readerAccountStorageKey
import com.ermao.library.features.reader.infrastructure.sha256
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderBookmarkSnapshot
import com.ermao.library.shared.modules.reader.ReaderOpaqueLocator
import com.ermao.library.shared.modules.reader.ReaderPagePresentation
import com.ermao.library.shared.modules.reader.ReaderPdfCropMargins
import com.ermao.library.shared.modules.reader.ReaderPdfFit
import com.ermao.library.shared.modules.reader.ReaderPdfFlow
import com.ermao.library.shared.modules.reader.ReaderPdfPaper
import com.ermao.library.shared.modules.reader.ReaderTheme
import com.ermao.library.shared.modules.reader.ReaderThemeMode
import com.ermao.library.shared.modules.reader.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.ReaderPdfPage
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import com.ermao.library.shared.modules.reader.ReaderPositionPresentation
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.modules.reader.pdfBookmarkId
import org.junit.Rule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ermao.library.features.reader.infrastructure.AndroidPdfiumFeatureFlags
import com.ermao.library.features.reader.infrastructure.AndroidReaderPublicationStore
import com.ermao.library.features.reader.infrastructure.PdfPageImage
import com.ermao.library.features.reader.presentation.ReaderActivity
import com.ermao.library.features.reader.presentation.READER_NAVIGATOR_TEST_TAG
import com.ermao.library.features.reader.presentation.READER_SETTINGS_TEST_TAG
import com.ermao.library.shared.modules.reader.PdfReaderLocation
import com.ermao.library.shared.modules.reader.ReaderSourceFormat
import java.util.UUID
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.pdf.PdfNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

@OptIn(ExperimentalReadiumApi::class)
@RunWith(AndroidJUnit4::class)
class ReaderPdfInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val sourceId = "pdf-reader-${UUID.randomUUID()}"
    private val publicationStore = AndroidReaderPublicationStore(context)
    private lateinit var source: com.ermao.library.shared.modules.reader.LocalReaderSource

    @Before
    fun publishRealPdf() = runBlocking {
        source = instrumentation.context.assets.open("reading-notes.pdf").use { input ->
            publicationStore.publishLocalPublication(
                resourceId = sourceId,
                displayTitle = "Reading notes",
                input = input,
                sourceFormat = ReaderSourceFormat.Pdf,
            )
        }
    }

    @After
    fun removeArtifacts() = runBlocking {
        if (this@ReaderPdfInstrumentedTest::source.isInitialized) {
            deleteLocalReaderV5Position(context, source)
        }
        publicationStore.delete(sourceId)
    }

    @Test
    fun nativePdfiumRangeRolloutIsAvailable() {
        assertEquals(true, AndroidPdfiumFeatureFlags.NATIVE_PDFIUM_RANGE_V1)
    }

    @Test
    fun parserPageCountWinsWhenServerMetadataDisagrees() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source, pageCount = 99)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "PDF navigator and canonical first page") { activity ->
                activity.pdfNavigatorOrNull()?.view != null &&
                    (activity.controllerForTesting?.currentLocation?.value as? PdfReaderLocation)?.let { location ->
                        location.pageIndex == 0 && location.pageProgression == 0.0
                    } == true
            }

            scenario.onActivity { activity ->
                val controller = checkNotNull(activity.controllerForTesting)
                assertEquals(true, controller.capabilities.supportsPdfFit)
                assertEquals(1, controller.pdfPageCount)
                controller.updatePreferences(controller.preferences.value.copy(
                    pdf = ReaderPdfPreferences(fit = ReaderPdfFit.Width, zoom = 1.4, rotation = 90,
                        cropMargins = ReaderPdfCropMargins.Manual, cropLeft = 7),
                ))
            }

            runBlocking { controller(scenario).flush() }
            val persisted = runBlocking { loadLocalReaderV5Position(context, source) }
            val persistedPage = persisted?.position?.presentation?.page
            assertNotNull(persistedPage)
            assertEquals(1, persistedPage?.number)
            assertEquals(1.0, persisted?.position?.presentation?.totalProgression ?: -1.0, 0.0)

            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.recreate()
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitUntil(scenario, "recreated PDF exact location recapture") { activity ->
                (activity.controllerForTesting?.currentLocation?.value as? PdfReaderLocation)?.let { recaptured ->
                    recaptured.pageIndex == (persistedPage?.number ?: 1) - 1 &&
                        recaptured.pageProgression == 0.0
                } == true
            }
        }

        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { reopened ->
            reopened.keepReaderTestFixtureVisible()
            waitUntil(reopened, "new PDF session exact restoration") { activity ->
                (activity.controllerForTesting?.currentLocation?.value as? PdfReaderLocation)?.let { restored ->
                    val pdf = checkNotNull(activity.controllerForTesting).preferences.value.pdf
                    restored.pageIndex == 0 && restored.pageProgression == 0.0 &&
                        pdf.zoom == 1.4 && pdf.rotation == 90 && pdf.fit == ReaderPdfFit.Width && pdf.cropLeft == 7
                } == true
            }
        }
    }

    private fun remotePosition(page: Int) = ReaderPositionReport(
        ReaderOpaqueLocator.parse("""{"href":"document.pdf","type":"application/pdf","locations":{"position":$page}}"""),
        ReaderPositionPresentation(0.0, 0.0, "document.pdf", null, ReaderPagePresentation(1, 1), null),
    )

    private fun publishMixedPdf(heights: List<Int> = listOf(2000, 250, 750)): AndroidReaderPreferencesStore {
        val bytes = ByteArrayOutputStream()
        val pdf = PdfDocument()
        try {
            for ((index, height) in heights.withIndex()) {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(400, height, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawRect(100f, height / 4f, 300f, height * .75f, Paint().apply { color = Color.RED })
                pdf.finishPage(page)
            }
            pdf.writeTo(bytes)
        } finally {
            pdf.close()
        }
        source = runBlocking {
            publicationStore.publishLocalPublication(sourceId, "Mixed pages", bytes.toByteArray().inputStream(), ReaderSourceFormat.Pdf)
        }
        val file = publicationStore.resolve(source)
        val store = ReaderActivity.localReaderPreferences(context)
        store.bindPdf(source.pdfEditionKey(file.length(), file.lastModified()))
        return store
    }

    @Test
    fun autoPaperChangesOnThemeOnlyEditsAndRestoresAnExplicitOriginalAtNight() {
        val store = publishMixedPdf()
        val previous = store.load()
        try {
            store.save(previous.copy(
                appearance = previous.appearance.copy(theme = ReaderTheme.Day, themeMode = ReaderThemeMode.Manual),
                pdf = ReaderPdfPreferences(),
            ))
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                fun verify(expected: Int, saved: ReaderPdfPaper) {
                    waitUntil(scenario, "PDF page paper $expected") { activity ->
                        (activity.pdfNavigatorOrNull()?.view as? ViewGroup)?.descendants?.filterIsInstance<ImageView>()
                            ?.any {
                                val image = (it.drawable as? BitmapDrawable)?.bitmap
                                it.isShown && image != null && !image.isRecycled &&
                                    (image.getPixel(1, 1) and 0xffffff) == expected &&
                                    image.getPixel(image.width / 2, image.height / 2) == Color.RED
                            } == true
                    }
                    val reader = controller(scenario)
                    val preview = checkNotNull(runBlocking { reader.pdfPreview(0) })
                    try {
                        assertEquals(expected, preview.getPixel(1, 1) and 0xffffff)
                        assertEquals(Color.RED, preview.getPixel(preview.width / 2, preview.height / 2))
                    } finally {
                        preview.recycle()
                    }
                    assertEquals(saved, reader.preferences.value.pdf.paper)
                    assertEquals(saved, store.load().pdf.paper)
                }
                verify(0xffffff, ReaderPdfPaper.Auto)
                scenario.onActivity {
                    val reader = checkNotNull(it.controllerForTesting)
                    val current = reader.preferences.value
                    reader.updatePreferences(current.copy(appearance = current.appearance.copy(theme = ReaderTheme.Night)))
                }
                verify(ReaderNavigationPolicy.PDF_DARK_PAPER, ReaderPdfPaper.Auto)
                scenario.recreate()
                verify(ReaderNavigationPolicy.PDF_DARK_PAPER, ReaderPdfPaper.Auto)
                scenario.onActivity {
                    val reader = checkNotNull(it.controllerForTesting)
                    val current = reader.preferences.value
                    reader.updatePreferences(current.copy(pdf = current.pdf.copy(paper = ReaderPdfPaper.Original)))
                }
                verify(0xffffff, ReaderPdfPaper.Original)
                scenario.recreate()
                verify(0xffffff, ReaderPdfPaper.Original)
                assertEquals(ReaderTheme.Night, store.load().appearance.theme)
            }
        } finally {
            store.save(previous)
        }
    }

    @Test
    fun sharedReadingControlsOpenAndKeepCustomInput() {
        val store = ReaderActivity.localReaderPreferences(context)
        val original = store.load()
        try {
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                waitUntil(scenario, "reader ready") { it.controllerForTesting?.currentLocation?.value != null }
                scenario.onActivity {
                    it.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ESCAPE))
                }
                compose.onNodeWithTag("reader-settings").performClick()
                compose.onNodeWithTag("reader-setting-sheet-interface").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("reader-comfort-auto").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("reader-setting-sheet-turning").performScrollTo().performClick()
                compose.onNodeWithTag("reader-comfort-inputBindings").performScrollTo().performClick()
                compose.onNodeWithTag("reader-zone-1").performScrollTo().performClick()
                compose.onNodeWithTag("reader-action-appearance").performScrollTo().performClick()
                waitUntil(scenario, "custom zone saved") {
                    it.controllerForTesting?.preferences?.value?.epub?.comfort?.profiles?.get("pdf")?.zones?.getOrNull(1) == "appearance"
                }
                compose.onNodeWithTag("reader-bindings-close").performClick()
                compose.onNodeWithTag("reader-action-close").performClick()
                compose.onNodeWithTag("reader-appearance").performClick()
                compose.onNodeWithTag("reader-comfort-brightness").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("reader-setting-sheet-pdfAppearance").performScrollTo().performClick()
                compose.onNodeWithTag("reader-option-pdfFit-page").performScrollTo().performClick()
                waitUntil(scenario, "PDF restored") { it.controllerForTesting?.preferences?.value?.pdf?.zoom == 1.0 }
            }
        } finally {
            store.save(original)
        }
    }

    @Test
    fun pdfToolbarOmitsSpeechAndKeepsSpeechSettingsAvailable() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "PDF ready for toolbar actions") {
                it.controllerForTesting?.currentLocation?.value is PdfReaderLocation
            }
            scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
            val positions = listOf("reader-search", "reader-auto-open", "reader-pdf-scan").map { tag ->
                compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left
            }
            assertEquals(true, positions.zipWithNext().all { (left, right) -> left < right })
            compose.onNodeWithTag("reader-tts-open").assertDoesNotExist()
            compose.onNodeWithTag(READER_SETTINGS_TEST_TAG).performClick()
            compose.onNodeWithTag("reader-setting-sheet-speech").performScrollTo().performClick()
            compose.onNodeWithTag("reader-pdf-speech-start").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("reader-tts-voice").performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun offlineSpeechStopsAtTheCurrentPageAndRecognitionRequiresAnExplicitAction() {
        val store = publishMixedPdf()
        store.save(store.load().copy(pdf = ReaderPdfPreferences(paper = ReaderPdfPaper.Dark, rotation = 90)))
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "PDF text tools bound") {
                it.controllerForTesting?.currentLocation?.value is PdfReaderLocation
            }
            val reader = controller(scenario)
            val tools = reader.textTools as ReaderPdfTextTools
            scenario.onActivity {
                assertEquals(null, tools.panel.value)
                reader.playTts()
            }
            waitUntil(scenario, "offline speech reports unavailable text") {
                reader.speech?.display?.value?.state?.playbackState == TtsPlaybackState.Failed
            }
            assertEquals(PdfTextPanel.Missing(0, PdfTextProblem.Unavailable), tools.panel.value)
            assertEquals(0, (reader.currentLocation.value as PdfReaderLocation).pageIndex)
            compose.onNodeWithTag("comic-region-selection").assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.reader_comic_text)).performClick()
            compose.waitUntil(15_000L) {
                compose.onAllNodesWithTag("comic-region-selection").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("comic-region-selection").assertIsDisplayed()
            compose.onNodeWithTag("comic-recognized-text").assertDoesNotExist()
            val original = runBlocking { reader.pdfOcrSource(1, 400, 250) }
            try {
                assertEquals(400, original.width)
                assertEquals(250, original.height)
                assertEquals(Color.WHITE, original.getPixel(1, 1))
            } finally {
                original.recycle()
            }
        }
    }

    @Test
    fun timedReadingPausesForManualNavigationAndWhenLeavingTheApp() {
        val store = publishMixedPdf()
        store.save(store.load().copy(pdf = ReaderPdfPreferences(turnSeconds = 1)))
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "PDF ready for automatic turning") {
                it.controllerForTesting?.currentLocation?.value is PdfReaderLocation
            }
            val reader = controller(scenario)
            val automatic = checkNotNull(reader.pdfAutomatic)
            scenario.onActivity { automatic.start() }
            waitUntil(scenario, "timer advances to the second page") {
                (reader.currentLocation.value as? PdfReaderLocation)?.pageIndex == 1
            }
            scenario.onActivity {
                assertEquals(true, reader.goPrevious())
                assertEquals(AutoReading.Paused, automatic.state.value)
            }
            waitUntil(scenario, "manual navigation to first page") {
                (reader.currentLocation.value as? PdfReaderLocation)?.pageIndex == 0
            }
            scenario.onActivity {
                reader.updatePreferences(reader.preferences.value.copy(
                    pdf = ReaderPdfPreferences(flow = ReaderPdfFlow.Continuous, fit = ReaderPdfFit.Width, scrollSpeed = 130),
                ))
            }
            waitUntil(scenario, "continuous layout for page one") {
                store.pdfFocus(0) != null &&
                    (it.pdfNavigatorOrNull()?.view as? ViewGroup)?.descendants?.filterIsInstance<ImageView>()
                        ?.any { image -> image.isShown && image.drawable != null } == true
            }
            val start = checkNotNull(store.pdfFocus(0))
            scenario.onActivity { automatic.start() }
            waitUntil(scenario, "continuous reading has moved within the first page") {
                (store.pdfFocus(0)?.y ?: 0.0) > start.y + .02
            }
            scenario.moveToState(Lifecycle.State.STARTED)
            assertEquals(AutoReading.Paused, automatic.state.value)
        }
    }

    @Test
    fun automaticScrollKeepsLoadedPagesVisibleAndFlushAcrossThePageBoundary() {
        val store = publishMixedPdf(List(4) { 600 })
        val previous = store.load()
        try {
            store.save(previous.copy(pdf = ReaderPdfPreferences(
                flow = ReaderPdfFlow.Continuous, fit = ReaderPdfFit.Width, scrollSpeed = 130,
            )))
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                fun ViewGroup.pages() = descendants.filterIsInstance<PdfPageImage>().filter { it.page >= 0 }
                waitUntil(scenario, "first two PDF pages rendered") { activity ->
                    val root = activity.pdfNavigatorOrNull()?.view as? ViewGroup
                    root != null && root.pages().count { it.page <= 1 && it.drawable != null } == 2
                }
                val reader = controller(scenario)
                val auto = checkNotNull(reader.pdfAutomatic)
                lateinit var root: ViewGroup
                var emptyFrames = 0
                var boundaryFrames = 0
                var maxGap = 0
                val monitor = android.view.ViewTreeObserver.OnPreDrawListener {
                    val first = root.pages().firstOrNull { it.page == 0 && it.isShown }
                    val second = root.pages().firstOrNull { it.page == 1 && it.isShown }
                    if (first?.drawable == null || (second != null && second.drawable == null)) {
                        emptyFrames++
                    } else if (second != null) {
                        boundaryFrames++
                        maxGap = maxOf(maxGap, kotlin.math.abs(second.clipBounds!!.top - first.clipBounds!!.bottom))
                    }
                    true
                }
                scenario.onActivity {
                    root = it.pdfNavigatorOrNull()!!.view as ViewGroup
                    root.viewTreeObserver.addOnPreDrawListener(monitor)
                    auto.start()
                }
                try {
                    waitUntil(scenario, "second page reaches the center") {
                        val second = root.pages().firstOrNull { it.page == 1 }
                        (second?.clipBounds?.top ?: root.height) < root.height / 2 - 30
                    }
                } finally {
                    scenario.onActivity {
                        root.viewTreeObserver.removeOnPreDrawListener(monitor)
                        auto.stop()
                    }
                }
                android.util.Log.i("PdfScroll", "frames=$boundaryFrames empty=$emptyFrames gapPx=$maxGap")
                assertEquals(true, boundaryFrames > 0)
                assertEquals("Visible pages blinked out", 0, emptyFrames)
                assertEquals("PDF pages should meet", 0, maxGap)
            }
        } finally {
            store.save(previous)
        }
    }

    @Test
    fun continuousPdfTurnsWithinTallPagesPreviewsDarkPaperAndReturnsToTheSavedLine() {
        val store = publishMixedPdf()
        store.save(store.load().copy(pdf = ReaderPdfPreferences(
            fit = ReaderPdfFit.Width, flow = ReaderPdfFlow.Continuous, paper = ReaderPdfPaper.Dark, lockHorizontal = true,
        )))
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "continuous PDF first page") { activity ->
                (activity.controllerForTesting?.currentLocation?.value as? PdfReaderLocation)?.pageIndex == 0 &&
                    store.pdfFocus(0) != null &&
                    (activity.pdfNavigatorOrNull()?.view as? ViewGroup)?.descendants?.filterIsInstance<ImageView>()
                        ?.any { it.isShown && it.drawable != null } == true
            }
            val reader = controller(scenario)
            val first = checkNotNull(store.pdfFocus(0))
            val preview = checkNotNull(runBlocking { reader.pdfPreview(1) })
            try {
                assertEquals(ReaderNavigationPolicy.PDF_THUMBNAIL_LONG_EDGE, preview.width)
                assertEquals(ReaderNavigationPolicy.PDF_DARK_PAPER, preview.getPixel(1, 1) and 0xffffff)
                assertEquals(Color.RED, preview.getPixel(preview.width / 2, preview.height / 2))
            } finally {
                preview.recycle()
            }
            assertEquals(null, reader.pdfReturnPosition?.value)
            scenario.onActivity { assertEquals(true, reader.goNext()) }
            val after = checkNotNull(store.pdfFocus(0))
            assertEquals(true, after.y > first.y)
            assertEquals(first.x, after.x, .001)
            scenario.onActivity { assertEquals(true, reader.goTo(PdfReaderLocation(2, 0.0))) }
            waitUntil(scenario, "temporary page jump") { (reader.currentLocation.value as? PdfReaderLocation)?.pageIndex == 2 }
            assertEquals(0, reader.pdfReturnPosition?.value?.pageIndex)
            scenario.onActivity { assertEquals(true, reader.returnFromPdfJump()) }
            waitUntil(scenario, "return to the same line") {
                (reader.currentLocation.value as? PdfReaderLocation)?.pageIndex == 0 && store.pdfFocus(0) == after
            }
            assertEquals(null, reader.pdfReturnPosition?.value)
        }
    }

    @Test
    fun landscapeDoubleTapAlternatesBetweenWholePageAndFullWidth() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            waitUntil(scenario, "landscape PDF") {
                it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                    it.controllerForTesting?.currentLocation?.value is PdfReaderLocation
            }
            // The fixture is 300 by 200 points. Rotate to make a portrait page on a wide display.
            val whole = ReaderPdfPreferences(rotation = 90)
            scenario.onActivity {
                val reader = checkNotNull(it.controllerForTesting)
                reader.updatePreferences(reader.preferences.value.copy(pdf = whole))
            }
            fun waitForFit(expected: ReaderPdfPreferences) {
                waitUntil(scenario, "PDF fit ${expected.fit}") { activity ->
                    val surface = (activity.pdfNavigatorOrNull()?.view as? ViewGroup)
                        ?.descendants?.filterIsInstance<ImageView>()?.firstOrNull { it.clipBounds != null }
                        ?: return@waitUntil false
                    val clip = surface.clipBounds ?: return@waitUntil false
                    activity.controllerForTesting?.preferences?.value?.pdf == expected &&
                        surface.width > surface.height && clip.height() == surface.height &&
                        if (expected.fit == ReaderPdfFit.Page) kotlin.math.abs(clip.width() - surface.height * 2 / 3) <= 1
                        else clip.width() == surface.width
                }
            }
            waitForFit(whole)
            compose.onNodeWithTag(READER_NAVIGATOR_TEST_TAG).performTouchInput { doubleClick(center) }
            waitForFit(whole.copy(fit = ReaderPdfFit.Width))
            compose.onNodeWithTag(READER_NAVIGATOR_TEST_TAG).performTouchInput { doubleClick(center) }
            waitForFit(whole)
        }
    }

    @Test
    fun invalidSavedLocatorStaysIntactUntilExplicitStart() {
        val bad = remotePosition(20)
        runBlocking { saveLocalReaderV5Position(context, source, bad, 1L) }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            val error = context.getString(R.string.reader_error_location)
            compose.waitUntil(15_000) { compose.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(error).assertIsDisplayed()
            assertEquals(bad, runBlocking { loadLocalReaderV5Position(context, source)?.position })
            compose.onNodeWithText(context.getString(R.string.reader_pdf_start_over)).performClick()
            waitUntil(scenario, "user-selected PDF start") { activity ->
                (activity.controllerForTesting?.currentLocation?.value as? PdfReaderLocation)?.pageIndex == 0
            }
        }
    }

    @Test
    fun restoredForeignBookmarkIsRenamedAndRemovedByPhysicalPage() {
        val namespace = ReaderSyncNamespace("local-reader", "local-user", 0)
        val legacyStore = AndroidReaderBookmarkStore(context, namespace, sourceId)
        val mark = ReaderBookmark("foreign-id", remotePosition(1), "Saved", "2026-11-01T00:00:00Z")
        val newerAutomatic = mark.copy(id = pdfBookmarkId(0), label = "Page 1", createdAt = "2026-11-02T00:00:00Z")
        assertEquals(true, legacyStore.save(ReaderBookmarkSnapshot(listOf(mark, newerAutomatic))))
        val outline = listOf(ReaderPdfPage(23, "Invalid"), ReaderPdfPage(0, "Opening"), ReaderPdfPage(0, "Introduction"))
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source, pdfPages = outline)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "PDF bookmark") { it.controllerForTesting?.currentLocation?.value is PdfReaderLocation }
            assertEquals(ReaderBookmarkSnapshot(), legacyStore.load())
            val file = publicationStore.resolve(source)
            val store = AndroidReaderBookmarkStore(context, namespace, sourceId)
            store.bindPdf(source.pdfEditionKey(file.length(), file.lastModified()))
            scenario.onActivity { activity ->
                val reader = checkNotNull(activity.controllerForTesting)
                assertEquals(listOf("Opening", "Introduction"), reader.tableOfContents.map { it.title })
                assertEquals(mark, reader.bookmarks.value.single())
                assertEquals(0, reader.pdfBookmarkPage(reader.bookmarks.value.single()))
                fun physicalPage(value: String, href: String = "document.pdf", type: String = "application/pdf"): Int? {
                    val locator = ReaderOpaqueLocator.parse(
                        """{"href":"$href","type":"$type","locations":{"position":$value}}""",
                    )
                    return reader.pdfBookmarkPage(mark.copy(position = mark.position.copy(locator = locator)))
                }
                assertEquals(0, physicalPage("1", "publication.pdf#page=4"))
                for (invalid in listOf("1.5", "\"1\"", "0", "2", "true", "null")) {
                    assertEquals(null, physicalPage(invalid))
                }
                assertEquals(null, physicalPage("1", "unrelated.pdf"))
                assertEquals(null, physicalPage("1", type = "text/html"))
                assertEquals(true, reader.renameBookmark(mark.id, "Page title"))
                assertEquals("Page title", store.load().bookmarks.single().label)
                val change = checkNotNull(reader.toggleCurrentBookmark())
                assertEquals(mark.id, change.bookmarkId)
                assertEquals(true, reader.bookmarks.value.isEmpty())
                assertEquals(true, reader.undoBookmarkChange(change))
                assertEquals(mark.copy(label = "Page title"), store.load().bookmarks.single())
                assertEquals(true, reader.removeBookmark(mark.id))
                val addition = checkNotNull(reader.toggleCurrentBookmark())
                assertEquals(pdfBookmarkId(0), addition.bookmarkId)
                assertEquals(true, reader.undoBookmarkChange(addition))
                assertEquals(emptyList<ReaderBookmark>(), store.load().bookmarks)
            }
        }
    }

    @Test
    fun invalidLegacyBookmarkTypeLeavesPdfReadableAndTheOriginalUntouched() {
        val namespace = ReaderSyncNamespace("local-reader", "local-user", 0)
        val storage = context.getSharedPreferences(
            "reader_bookmarks_v5_${sha256(readerAccountStorageKey(namespace))}", Context.MODE_PRIVATE,
        )
        val key = sha256("${namespace.stableKey}\u0000$sourceId")
        val notesKey = "notes:${sha256(namespace.stableKey)}:$sourceId"
        check(storage.edit().putBoolean(key, true).putBoolean(notesKey, true).commit())
        try {
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                waitUntil(scenario, "PDF opens despite invalid legacy bookmark storage") {
                    it.controllerForTesting?.currentLocation?.value is PdfReaderLocation
                }
                scenario.onActivity { activity ->
                    val reader = checkNotNull(activity.controllerForTesting)
                    assertEquals(true, reader.textTools?.notes?.value?.storageFailed)
                    assertEquals(null, reader.toggleCurrentBookmark())
                    assertEquals(emptyList<ReaderBookmark>(), reader.bookmarks.value)
                }
            }
            assertEquals(true, storage.getBoolean(key, false))
            assertEquals(true, storage.getBoolean(notesKey, false))
        } finally {
            check(storage.edit().remove(key).remove(notesKey).commit())
        }
    }

    @Test
    fun pendingPdfDeletionIsClaimedByOneEditionAndNeverReplayedForTheReplacement() {
        val namespace = ReaderSyncNamespace("pdf-test-${UUID.randomUUID()}", "user", 0)
        fun store() = AndroidReaderBookmarkStore(context, namespace, sourceId)
        fun edition(modified: Long) = store().apply { bindPdf(source.pdfEditionKey(12L, modified)) }
        try {
            val deleted = ReaderBookmarkSnapshot(pendingIds = listOf("page:" + pdfBookmarkId(0)))
            assertEquals(true, store().save(deleted))
            assertEquals(deleted, edition(1L).load())
            assertEquals(ReaderBookmarkSnapshot(), store().load())
            assertEquals(ReaderBookmarkSnapshot(), edition(2L).load())
            val replacement = ReaderBookmarkSnapshot(listOf(
                ReaderBookmark(pdfBookmarkId(0), remotePosition(1), "Replacement", "2026-11-02T00:00:00Z"),
            ))
            assertEquals(true, edition(2L).save(replacement))
            assertEquals(deleted, edition(1L).load())
            assertEquals(true, edition(1L).save(ReaderBookmarkSnapshot()))
            assertEquals(replacement, edition(2L).load())
            assertEquals(ReaderBookmarkSnapshot(), edition(3L).load())
        } finally {
            AndroidReaderBookmarkStore.clearNamespace(context, namespace)
        }
    }

    @Test
    fun localViewportOnlyRestoresForItsAccountResourceVersionAndPage() {
        val server = "pdf-test-${UUID.randomUUID()}"
        fun store(user: String, modified: Long) = AndroidReaderPreferencesStore(context, server, user).also {
            it.bindPdf(source.pdfEditionKey(12L, modified))
        }
        val prefs = ReaderPdfPreferences(rotation = 270, zoom = 2.4)
        val point = ReaderPdfPoint(.25, .75)
        store("a", 1L).apply {
            save(load().copy(pdf = prefs))
            rememberPdfFocus(3, point)
        }
        assertEquals(prefs, store("a", 1L).load().pdf)
        assertEquals(point, store("a", 1L).pdfFocus(3))
        assertEquals(null, store("a", 1L).pdfFocus(1))
        assertEquals(null, store("b", 1L).pdfFocus(3))
        assertEquals(null, store("a", 2L).pdfFocus(3))
        assertEquals(ReaderPdfPreferences(), store("a", 2L).load().pdf)
        val another = store("a", 1L)
        another.bindPdf(source.copy(resourceId = "other").pdfEditionKey(12L, 1L))
        assertEquals(null, another.pdfFocus(3))
        another.bindPdf(source.copy(assetId = "another-asset").pdfEditionKey(12L, 1L))
        assertEquals(null, another.pdfFocus(3))
    }

    private fun waitUntil(
        scenario: ActivityScenario<ReaderActivity>,
        label: String,
        condition: (ReaderActivity) -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 30_000L
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            var ready = false
            scenario.onActivity { ready = condition(it) }
            if (ready) return
            SystemClock.sleep(100L)
        }
        throw AssertionError("Timed out waiting for $label")
    }

    private fun controller(scenario: ActivityScenario<ReaderActivity>) =
        checkNotNull(activity(scenario).controllerForTesting)

    private fun activity(scenario: ActivityScenario<ReaderActivity>): ReaderActivity =
        AtomicReference<ReaderActivity>().also { result -> scenario.onActivity(result::set) }.get()

    private fun ReaderActivity.pdfNavigatorOrNull(): PdfNavigatorFragment<*, *>? =
        supportFragmentManager.fragments.filterIsInstance<PdfNavigatorFragment<*, *>>().singleOrNull()
}
