package com.ermao.library.features.reader

import android.content.Context
import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import com.ermao.library.features.reader.infrastructure.RemoteComicReadiumPublicationFactory
import com.ermao.library.shared.modules.reader.ComicDoubleTapAction
import com.ermao.library.shared.modules.reader.ComicPageDelivery
import com.ermao.library.shared.modules.reader.ComicPageServerPort
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderComicImageVariant
import com.ermao.library.shared.modules.reader.RemoteComicPage
import com.ermao.library.shared.modules.reader.RemoteComicReaderSource
import com.ermao.library.shared.modules.reader.application.ComicPageReadResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import android.view.MotionEvent
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.longClick
import com.ermao.library.features.reader.application.AutoReading
import com.ermao.library.features.reader.application.ComicPageActions
import com.ermao.library.shared.modules.reader.ReaderComicTapLayout
import androidx.compose.ui.test.swipe
import com.ermao.library.shared.modules.reader.ReaderComicDirection
import com.ermao.library.shared.modules.reader.ReaderComicSpreadMode
import com.ermao.library.shared.modules.reader.ReaderComicWidePageMode
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ermao.library.R
import com.ermao.library.features.reader.infrastructure.AndroidReaderPublicationStore
import com.ermao.library.features.reader.infrastructure.AndroidReaderBookmarkStore
import com.ermao.library.features.reader.presentation.ReaderActivity
import com.ermao.library.shared.modules.reader.ComicReaderLocation
import com.ermao.library.shared.modules.reader.ReaderComicPage
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderBookmarkSnapshot
import com.ermao.library.shared.modules.reader.ReaderOpaqueLocator
import com.ermao.library.shared.modules.reader.ReaderPagePresentation
import com.ermao.library.shared.modules.reader.ReaderPositionPresentation
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.modules.reader.ReaderSourceFormat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.json.JSONObject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ermao.library.features.reader.infrastructure.ComicNavigatorFragment

@RunWith(AndroidJUnit4::class)
class ReaderCbzInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val sourceId = "cbz-reader-${UUID.randomUUID()}"
    private val publicationStore = AndroidReaderPublicationStore(context)
    private val bookmarkStore = AndroidReaderBookmarkStore(
        context, ReaderSyncNamespace("local-reader", "local-user", 0), sourceId,
    )
    private val mismatchedServerHints = listOf(
        ReaderComicPage(0, "server/not-local.png", "image/png", title = "Server title"),
    )
    private lateinit var source: com.ermao.library.shared.modules.reader.LocalReaderSource

    @Before
    fun publishCbz() = runBlocking {
        source = ByteArrayInputStream(buildArchive()).use { input ->
            publicationStore.publishLocalPublication(
                resourceId = sourceId,
                displayTitle = "CBZ Book",
                input = input,
                sourceFormat = ReaderSourceFormat.Cbz,
            )
        }
    }

    @After
    fun removeArtifacts() = runBlocking {
        if (this@ReaderCbzInstrumentedTest::source.isInitialized) {
            deleteLocalReaderV5Position(context, source)
        }
        publicationStore.delete(sourceId)
        bookmarkStore.save(ReaderBookmarkSnapshot())
        Unit
    }

    private fun publishContainer(name: String, format: ReaderSourceFormat) {
        source = runBlocking {
            instrumentation.context.assets.open("comic-containers/$name").use { input ->
                publicationStore.publishLocalPublication(sourceId, name, input, format)
            }
        }
    }

    @Test
    fun chineseTextToolsUseTheInstalledChineseTranslationModel() {
        for (language in listOf("zh-CN", "zh-TW")) {
            assertEquals("zh", com.ermao.library.features.reader.infrastructure.comicTranslationLanguage(language))
        }
    }

    @Test
    fun sharedReadingControlsOpenAndKeepCustomInput() {
        val store = ReaderActivity.localReaderPreferences(context)
        val original = store.load()
        val originalDoubleTap = store.doubleTapAction
        try {
            store.doubleTapAction = ComicDoubleTapAction.Off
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
                compose.onNodeWithTag("reader-comic-double-tap-off").performScrollTo().assertIsSelected()
                for (action in listOf(ComicDoubleTapAction.Zoom, ComicDoubleTapAction.Guide, ComicDoubleTapAction.Off)) {
                    compose.onNodeWithTag("reader-comic-double-tap-${action.wireValue}")
                        .performScrollTo().performClick().assertIsSelected()
                    assertEquals(action, store.doubleTapAction)
                }
                compose.onNodeWithTag("reader-comfort-inputBindings").performScrollTo().performClick()
                compose.onNodeWithTag("reader-zone-1").performScrollTo().performClick()
                compose.onNodeWithTag("reader-action-appearance").performScrollTo().performClick()
                waitUntil(scenario, "custom zone saved") {
                    it.controllerForTesting?.preferences?.value?.epub?.comfort?.profiles?.get("comic")?.zones?.getOrNull(1) == "appearance"
                }
                compose.onNodeWithTag("reader-bindings-close").performClick()
                compose.onNodeWithTag("reader-action-close").performClick()
                compose.onNodeWithTag("reader-appearance").performClick()
                compose.onNodeWithTag("reader-comfort-brightness").performScrollTo().assertIsDisplayed()
            }
        } finally {
            store.doubleTapAction = originalDoubleTap
            store.save(original)
        }
    }

    @Test
    fun localComicTextRecognitionAllowsEditingAndCopying() {
        source = runBlocking {
            ByteArrayInputStream(buildArchive(0..0, lettering = true)).use { input ->
                publicationStore.publishLocalPublication(sourceId, "Text", input, ReaderSourceFormat.Cbz)
            }
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            compose.onNodeWithTag("comic-viewport").performTouchInput { longClick() }
            compose.onNodeWithText(context.getString(R.string.reader_comic_text)).performClick()
            val language = compose.onNodeWithContentDescription(context.getString(R.string.reader_comic_text_source))
            compose.waitUntil(10_000) { language.isDisplayed() }
            language.performClick()
            val english = compose.onNode(hasText(context.getString(R.string.reader_comic_text_english)) and hasAnyAncestor(isPopup()))
            compose.waitUntil(5_000) { english.isDisplayed() }
            english.performClick()
            val selection = compose.onNodeWithTag("comic-region-selection")
            val previewBounds = selection.fetchSemanticsNode().boundsInRoot
            selection.performTouchInput { swipe(center * 0.04f, androidx.compose.ui.geometry.Offset(width * 0.98f, height * 0.4f), 420) }
            assertEquals(previewBounds, selection.fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithText(context.getString(R.string.reader_comic_text_clear)).performClick()
            compose.onNodeWithText(context.getString(R.string.reader_comic_text_page)).assertIsDisplayed()
            selection.performTouchInput { swipe(center * 0.04f, androidx.compose.ui.geometry.Offset(width * 0.98f, height * 0.4f), 420) }
            compose.onNodeWithText(context.getString(R.string.reader_comic_text_area)).performClick()
            val result = compose.onNodeWithTag("comic-recognized-text")
            compose.waitUntil(20_000) { result.isDisplayed() }
            val value = result.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
            assertTrue(value.contains("HELLO") && !value.contains("OUTSIDE"))
            result.performTextReplacement("Hello, reader!")
            compose.onNodeWithText(context.getString(R.string.reader_comic_text_copy)).performClick()
            scenario.onActivity { activity ->
                val clip = activity.getSystemService(android.content.ClipboardManager::class.java).primaryClip
                assertEquals("Hello, reader!", clip?.getItemAt(0)?.text?.toString())
            }
            // ML Kit cannot produce traditional Chinese. A separate tap is
            // required before any text can leave the device.
            val destination = compose.onNodeWithContentDescription(context.getString(R.string.reader_comic_text_target))
            destination.performScrollTo().performClick()
            val traditional = compose.onNodeWithText(context.getString(R.string.reader_comic_text_traditional))
            compose.waitUntil(5_000) { traditional.isDisplayed() }
            traditional.performClick()
            compose.onNodeWithText(context.getString(R.string.reader_comic_text_translate)).performScrollTo().performClick()
            val external = compose.onNodeWithText(context.getString(R.string.reader_comic_text_external))
            external.performScrollTo().assertIsDisplayed()
            external.performTouchInput { swipe(center, center.copy(y = -height * 4f), 300) }
            compose.onNodeWithText(context.getString(R.string.reader_comic_text_browser)).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun pureEpubUsesTheComicNavigatorAndRestoresTheChapter() = imageLayout("pictures.epub", ReaderSourceFormat.Epub)

    @Test
    fun pureMobiUsesTheComicNavigatorAndRestoresTheChapter() = imageLayout("pictures.mobi", ReaderSourceFormat.Mobi)

    private fun imageLayout(name: String, format: ReaderSourceFormat) {
        publishContainer(name, format)
        fun toggleLayout(scenario: ActivityScenario<ReaderActivity>) {
            scenario.onActivity {
                it.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ESCAPE))
            }
            waitUntil(scenario, "reader controls") { it.controlsVisibleForTesting }
            compose.onNodeWithTag("reader-settings").performClick()
            compose.onNodeWithTag("reader-image-book-layout").performClick()
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "ebook ready") {
                it.controllerForTesting?.currentLocation?.value is com.ermao.library.shared.modules.reader.ReflowReaderLocation
            }
            toggleLayout(scenario)
            waitForPage(scenario, 0)
            lateinit var navigator: ComicNavigatorFragment
            scenario.onActivity {
                navigator = checkNotNull(it.comicNavigatorOrNull())
                val controller = checkNotNull(it.controllerForTesting)
                assertEquals(4, controller.tableOfContents.size)
                assertEquals(4, controller.tableOfContents.map { entry -> entry.id }.distinct().size)
                val before = controller.preferences.value
                controller.updatePreferences(before.copy(comic = before.comic.copy(
                    spreadMode = ReaderComicSpreadMode.Double, widePageMode = ReaderComicWidePageMode.RightFirst,
                )))
                assertTrue(controller.goTo(checkNotNull(controller.tableOfContents[2].location)))
            }
            waitUntil(scenario, "third image split") {
                val plan = it.comicNavigatorOrNull()?.presentation?.value?.plan
                plan != null && plan.currentPageIndex == 2 && plan.units[plan.unitIndex].slice == "right"
            }
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                assertTrue(controller.goNext())
                assertTrue(controller.goNext())
            }
            waitForPage(scenario, 3)
            val image = runBlocking { navigator.preview(ReaderComicPage(3, "pages/3", "image/png")) }
            assertTrue("Last page is ochre", Color.red(checkNotNull(image).getPixel(10, 10)) > 150)
            toggleLayout(scenario)
            waitUntil(scenario, "ebook restored") {
                val location = it.controllerForTesting?.currentLocation?.value as? com.ermao.library.shared.modules.reader.ReflowReaderLocation
                location != null && (format != ReaderSourceFormat.Epub || location.resourceKey?.endsWith("2.xhtml") == true)
            }
            toggleLayout(scenario)
            waitForPage(scenario, 3)
            runBlocking { scenarioActivity(scenario).controllerForTesting?.flush() }
        }
        val saved = runBlocking { loadLocalReaderV5Position(context, source) }
        assertEquals(4, saved?.position?.presentation?.page?.number)
        val locations = org.json.JSONObject(requireNotNull(saved).position.locator.canonicalJson).getJSONObject("locations")
        assertEquals(4, locations.getInt("position"))
        assertEquals(if (format == ReaderSourceFormat.Mobi) 0.75 else 0.0, locations.getDouble("chapterProgression"), 0.0)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "ebook reopened") {
                it.controllerForTesting?.currentLocation?.value is com.ermao.library.shared.modules.reader.ReflowReaderLocation
            }
            toggleLayout(scenario)
            waitForPage(scenario, 3)
            runBlocking { scenarioActivity(scenario).controllerForTesting?.flush() }
            assertEquals(saved.capturedAtEpochMillis, runBlocking { loadLocalReaderV5Position(context, source) }?.capturedAtEpochMillis)
        }
    }

    @Test
    fun nestedSevenZipReadsAvifAndHeicBeforeTheLoosePage() {
        publishContainer("nested.cb7", ReaderSourceFormat.Cb7)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            lateinit var navigator: ComicNavigatorFragment
            scenario.onActivity { activity ->
                navigator = checkNotNull(activity.comicNavigatorOrNull())
                val controller = checkNotNull(activity.controllerForTesting)
                assertEquals(3, controller.tableOfContents.size)
                assertEquals(ReaderComicDirection.RightToLeft, controller.preferences.value.comic.direction)
            }
            runBlocking {
                listOf("avif", "heic", "png").forEachIndexed { index, ext ->
                    val bitmap = checkNotNull(navigator.preview(ReaderComicPage(index, "pages/$index", "image/$ext")))
                    assertEquals(96, bitmap.width)
                    assertEquals(120, bitmap.height)
                    val color = bitmap.getPixel(48, 60)
                    when (index) {
                        0 -> assertTrue("AVIF red", Color.red(color) > 180 && Color.blue(color) < 80)
                        1 -> assertTrue("HEIC blue", Color.blue(color) > 180 && Color.red(color) < 80)
                        else -> assertTrue("PNG green", Color.green(color) > 140 && Color.red(color) < 80)
                    }
                }
            }
            scenario.onActivity { activity ->
                val controller = checkNotNull(activity.controllerForTesting)
                assertTrue(controller.goTo(controller.tableOfContents[2].location))
            }
            waitForPage(scenario, 2)
            showControls(scenario)
            compose.onNodeWithTag("reader-contents").performClick()
            compose.onNodeWithText("2.cbz").performClick()
            waitForPage(scenario, 0)
        }
    }

    @Test
    fun lockedZipPromptsAgainAfterAWrongPassword() = checkPasswordDialog("locked.cbz", ReaderSourceFormat.Cbz)

    @Test
    fun lockedRarPromptsAgainAfterAWrongPassword() = checkPasswordDialog("locked.cbr", ReaderSourceFormat.Cbr)

    private fun checkPasswordDialog(name: String, format: ReaderSourceFormat) {
        publishContainer(name, format)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            val field = compose.onNodeWithTag("comic-password")
            compose.waitUntil(15_000) { runCatching { field.assertIsDisplayed() }.isSuccess }
            field.performTextReplacement("wrong")
            compose.onNodeWithTag("comic-unlock").performClick()
            val rejected = context.getString(com.ermao.library.R.string.reader_comic_password_error)
            compose.waitUntil(15_000) { runCatching { compose.onNodeWithText(rejected).assertIsDisplayed() }.isSuccess }
            field.performTextReplacement("reader-fixture")
            compose.onNodeWithTag("comic-unlock").performClick()
            waitForPage(scenario, 0)
            scenario.onActivity { assertEquals(1, it.controllerForTesting?.tableOfContents?.size) }
        }
    }

    @Test
    fun comicInfoAndAttachmentsDoNotShiftBookmarksOrOriginalPageImages() {
        source = runBlocking {
            publicationStore.publishLocalPublication(
                sourceId, "RTL Book", buildArchive(0..1, includeMetadata = true).inputStream(), ReaderSourceFormat.Cbz,
            )
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            lateinit var navigator: ComicNavigatorFragment
            scenario.onActivity { activity ->
                val controller = checkNotNull(activity.controllerForTesting)
                assertEquals(2, controller.tableOfContents.size)
                assertEquals(ReaderComicDirection.RightToLeft, controller.preferences.value.comic.direction)
                navigator = checkNotNull(activity.comicNavigatorOrNull())
                assertTrue(controller.goTo(ComicReaderLocation("pages/1", 1)))
            }
            waitForPage(scenario, 1)
            runBlocking {
                listOf(Color.rgb(46, 94, 115), Color.rgb(169, 68, 43)).forEachIndexed { index, expected ->
                    val page = ReaderComicPage(index, "pages/$index", "image/png")
                    val image = checkNotNull(navigator.preview(page))
                    assertEquals(expected, image.getPixel(image.width / 2, image.height / 2))
                }
            }
        }
    }

    @Test
    fun aSingleLongImageUsesTheArchiveSizeEvenWhenTheReaderSkipsTheFinalEntry() {
        val bytes = buildArchive(13..13)
        source = runBlocking {
            publicationStore.publishLocalPublication(
                sourceId, "Long page", bytes.inputStream(), ReaderSourceFormat.Cbz,
            )
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            scenario.onActivity { assertEquals(1, it.controllerForTesting?.tableOfContents?.size) }
        }
    }

    @Test
    fun anOverBudgetLocalArchiveShowsTheReaderErrorAndDoesNotWriteProgress() {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { archive ->
            archive.putNextEntry(ZipEntry("page.png"))
            archive.write(ByteArray(256 * 1024))
            archive.closeEntry()
        }
        source = runBlocking {
            publicationStore.publishLocalPublication(
                sourceId, "Invalid archive", buffer.toByteArray().inputStream(), ReaderSourceFormat.Cbz,
            )
        }
        val message = context.getString(R.string.reader_error_comic_memory)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            compose.waitUntil(20_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(message).assertIsDisplayed()
            scenario.onActivity { assertEquals(null, it.comicNavigatorOrNull()) }
        }
        assertEquals(null, runBlocking { loadLocalReaderV5Position(context, source) })
    }

    @Test
    fun localArchiveDefinesPageOrderEvenWhenServerHintsDisagree() {
        ActivityScenario.launch<ReaderActivity>(
            ReaderActivity.createIntent(context, source, mismatchedServerHints),
        ).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "CBZ first page") {
                it.comicNavigatorOrNull()?.view != null &&
                    (it.controllerForTesting?.currentLocation?.value as? ComicReaderLocation)?.pageIndex == 0
            }
            scenario.onActivity { activity -> assertTrue(checkNotNull(activity.controllerForTesting).goNext()) }
            waitUntil(scenario, "CBZ second page") {
                (it.controllerForTesting?.currentLocation?.value as? ComicReaderLocation)?.let { location ->
                    location.pageIndex == 1 && location.resourceHref == "pages/1"
                } == true
            }
            runBlocking { scenarioActivity(scenario).controllerForTesting?.flush() }
        }

        val persisted = runBlocking { loadLocalReaderV5Position(context, source) }
        assertEquals(2, persisted?.position?.presentation?.page?.number)
        assertEquals("pages/1", persisted?.position?.presentation?.currentHref)

        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "restored CBZ second page") {
                (it.controllerForTesting?.currentLocation?.value as? ComicReaderLocation)?.let { location ->
                    location.pageIndex == 1 && location.resourceHref == "pages/1"
                } == true
            }
        }
    }

    @Test
    fun bookmarkControlsReflectTheCurrentPageAndUndoADeletion() {
        val web = position("pages/17", 18)
        runBlocking { saveLocalReaderV5Position(context, source, web, System.currentTimeMillis()) }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 17)
            compose.onNodeWithTag("comic-viewport").assertIsDisplayed()
            showControls(scenario)
            val add = context.getString(R.string.reader_comic_bookmark_add_current)
            val remove = context.getString(R.string.reader_comic_bookmark_remove_current)
            val page = context.getString(R.string.reader_comic_page, 18)
            compose.onNodeWithContentDescription(add).assertDoesNotExist()
            compose.onNodeWithContentDescription(remove).assertDoesNotExist()
            compose.onNodeWithTag("reader-notes").assertIsDisplayed().performClick()
            compose.onNodeWithContentDescription(context.getString(R.string.reader_add_current_location)).performClick()
            compose.onNodeWithContentDescription(context.getString(R.string.reader_remove_current_location)).assertIsDisplayed()
            val pageBookmark = compose.onNodeWithText(page, substring = true)
            pageBookmark.assertIsDisplayed().assertIsSelected()
            compose.onNodeWithContentDescription(context.getString(R.string.reader_bookmark_remove)).performClick()
            compose.onNodeWithText(context.getString(R.string.reader_bookmarks_empty)).assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.undo_action)).assertIsDisplayed().performClick()
            pageBookmark.assertIsDisplayed().assertIsSelected()
            assertEquals(1, bookmarkStore.load().bookmarks.size)
            assertEquals(web, runBlocking { loadLocalReaderV5Position(context, source) }?.position)
        }
    }

    @Test
    fun keyboardJumpKeepsThePageAndLegacyRegionBookmarksStillOpen() {
        val original = position("pages/17", 18)
        val json = JSONObject(original.locator.canonicalJson)
        json.getJSONObject("locations").put("fragments", org.json.JSONArray().put("xywh=percent:20,20,45,36"))
        val legacy = original.copy(locator = ReaderOpaqueLocator.parse(json.toString()))
        assertTrue(bookmarkStore.save(ReaderBookmarkSnapshot(listOf(
            ReaderBookmark("comic:position:pages/17:17", legacy, "Map", "2026-12-01T10:10:00Z"),
        ))))
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            scenario.onActivity { it.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_G)) }
            val input = compose.onNodeWithTag("comic-page-number")
            val jump = compose.onNodeWithContentDescription(context.getString(R.string.reader_comic_jump))
            input.performTextReplacement("45")
            jump.performClick()
            compose.onNodeWithText(context.getString(R.string.reader_comic_jump_error, 42)).assertIsDisplayed()
            waitForPage(scenario, 0)
            input.performTextReplacement("18")
            jump.performClick()
            waitForPage(scenario, 17)
            compose.onNodeWithTag("comic-viewport").performTouchInput { longClick() }
            compose.onNodeWithText(context.getString(R.string.reader_comic_text)).assertIsDisplayed()
            for (removed in listOf("临时合页", "交换左右页", "View pages together", "Swap pages")) {
                compose.onNodeWithText(removed).assertDoesNotExist()
            }
            compose.onNodeWithTag("reader-action-close").performClick()
            waitForPage(scenario, 17)
            showControls(scenario)
            compose.onNodeWithContentDescription(context.getString(R.string.reader_comic_tools)).performClick()
            compose.onNodeWithTag("comic-page-number").assertDoesNotExist()
            compose.onNodeWithContentDescription(context.getString(R.string.reader_comic_jump)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.reader_comic_text)).assertIsDisplayed()
            for (removed in listOf("逐格阅读", "框选局部画面", "Panel view", "Select an area")) {
                compose.onNodeWithText(removed).assertDoesNotExist()
            }
            compose.onNodeWithTag("reader-action-close").performClick()
            val bookmark = bookmarkStore.load().bookmarks.single()
            assertEquals(legacy, bookmark.position)
            compose.onNodeWithTag("reader-notes").performClick()
            compose.onNodeWithContentDescription(context.getString(R.string.reader_comic_bookmark_rename)).performClick()
            compose.onNodeWithText(context.getString(R.string.reader_comic_bookmark_name)).performTextReplacement("City map")
            compose.onNodeWithText(context.getString(R.string.reader_comic_bookmark_save)).performClick()
            compose.onNodeWithText("City map").performClick()
            scenario.onActivity { activity ->
                val actions = activity.controllerForTesting as ComicPageActions
                assertTrue("Missing saved selection: " + actions.pageTarget.value, actions.pageTarget.value?.region?.valid == true)
            }
            val returnToPage = compose.onNodeWithText(context.getString(R.string.reader_comic_full))
            compose.waitUntil(5_000) { returnToPage.isDisplayed() }
            returnToPage.assertIsDisplayed().performClick()
            waitForPage(scenario, 17)
            val renamed = bookmarkStore.load().bookmarks.single()
            assertEquals(bookmark.position, renamed.position)
            assertEquals("City map", renamed.label)
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitUntil(scenario, "area bookmark restored") { it.controllerForTesting?.bookmarks?.value?.singleOrNull()?.comicName == "City map" }
            scenario.onActivity { activity ->
                val controller = checkNotNull(activity.controllerForTesting)
                assertTrue(controller.goToBookmark(controller.bookmarks.value.single().id))
                assertTrue((controller as ComicPageActions).pageTarget.value?.region?.valid == true)
            }
            waitForPage(scenario, 17)
        }
    }

    @Test
    fun verticalSwipeAndTimedTurnsStopOnTouchWithoutChangingSettings() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                val before = controller.preferences.value
                controller.updatePreferences(before.copy(comic = before.comic.copy(
                    verticalPaging = true, turnSeconds = 1, brightness = 80, contrast = 120, whiteBalance = true,
                    descreen = true, sharpen = true, flashOnTurn = true, tapLayout = ReaderComicTapLayout.Grid,
                )))
            }
            compose.waitForIdle()
            compose.onNodeWithTag("comic-viewport").performTouchInput {
                swipe(Offset(center.x, height * 0.9f), Offset(center.x, height * 0.1f), 460)
            }
            waitForPage(scenario, 1)
            showControls(scenario)
            compose.onNodeWithTag("reader-auto-open").performClick()
            compose.onNodeWithTag("reader-auto-page").assertIsDisplayed()
            compose.onNodeWithTag("reader-comfort-start").performClick()
            compose.waitUntil(5_000) { compose.onNodeWithTag("reader-auto-bar").isDisplayed() }
            scenario.onActivity {
                assertTrue("Automatic reading was not started", (it.controllerForTesting as ComicPageActions).automatic.state.value == AutoReading.Running)
            }
            compose.mainClock.advanceTimeBy(1100)
            waitForPage(scenario, 2)
            tapViewport(scenario)
            compose.mainClock.advanceTimeBy(2500)
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                assertEquals(AutoReading.Paused, (controller as ComicPageActions).automatic.state.value)
                assertTrue(controller.preferences.value.comic.verticalPaging)
                assertEquals(2, (controller.currentLocation.value as ComicReaderLocation).pageIndex)
            }
            compose.onNodeWithTag("reader-auto-adjust").performClick()
            compose.onNodeWithTag("reader-auto-10").performClick()
            compose.onNodeWithTag("reader-comfort-start").performClick()
            compose.waitUntil(5_000) { compose.onNodeWithTag("reader-auto-toggle").isDisplayed() }
            compose.onNodeWithTag("reader-auto-toggle").performClick()
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                assertEquals(10, controller.preferences.value.comic.turnSeconds)
                assertEquals(AutoReading.Paused, (controller as ComicPageActions).automatic.state.value)
            }
            compose.onNodeWithTag("reader-auto-adjust").performClick()
            compose.onNodeWithTag("reader-auto-scroll").performClick()
            compose.onNodeWithTag("reader-comfort-rate").assertIsDisplayed()
            // An active strip schedules a frame continuously. Drive only the sheet transition here.
            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithTag("reader-comfort-start").performClick()
                compose.mainClock.advanceTimeBy(600)
                scenario.onActivity {
                    val controller = checkNotNull(it.controllerForTesting)
                    assertEquals(ReaderReadingMode.Paged, controller.preferences.value.comic.flow)
                    val playback = (controller as ComicPageActions).automatic
                    assertEquals(true, playback.scrolling)
                    assertEquals(AutoReading.Running, playback.state.value)
                }
                compose.onNodeWithTag("reader-auto-stop").assertIsDisplayed().performClick()
                compose.mainClock.advanceTimeBy(100)
            } finally {
                compose.mainClock.autoAdvance = true
            }
            compose.onNodeWithTag("reader-auto-bar").assertDoesNotExist()
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                assertEquals(ReaderReadingMode.Paged, controller.preferences.value.comic.flow)
                assertEquals(null, (controller as ComicPageActions).automatic.scrolling)
            }
        }
    }

    @Test
    fun stripSpacingAndAutoScrollKeepTheLineInsideOneLongImage() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                val before = controller.preferences.value
                controller.updatePreferences(before.copy(comic = before.comic.copy(
                    flow = ReaderReadingMode.ContinuousScroll, stripInset = 12, stripGap = 18, scrollSpeed = 120,
                )))
                assertTrue(controller.goTo(ComicReaderLocation("pages/13", 13, progression = 0.22)))
            }
            waitUntil(scenario, "strip anchor measured") {
                val state = it.comicNavigatorOrNull()?.presentation?.value
                state?.plan?.pageGap == 18 && (state.position?.withinPage ?: 0.0) in 0.215..0.225
            }
            scenario.onActivity { (it.controllerForTesting as ComicPageActions).automatic.start() }
            compose.mainClock.advanceTimeBy(1250)
            scenario.onActivity { (it.controllerForTesting as ComicPageActions).automatic.stop() }
            waitUntil(scenario, "automatic scrolling advanced the reading line") {
                val current = it.controllerForTesting?.currentLocation?.value as? ComicReaderLocation
                current?.pageIndex == 13 && current.progression > 0.225
            }
        }
    }

    @Test
    fun invalidRestoreNeverFallsBackToFirstPageOrReplacesTheSavedLocator() {
        val invalid = position("pages/missing")
        runBlocking { saveLocalReaderV5Position(context, source, invalid, System.currentTimeMillis()) }
        val message = context.getString(R.string.reader_error_location)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            compose.waitUntil(20_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(message).assertIsDisplayed()
            scenario.onActivity { assertEquals(null, it.comicNavigatorOrNull()) }
        }
        assertEquals(invalid, runBlocking { loadLocalReaderV5Position(context, source) }?.position)
    }

    @Test
    fun restoresAndJumpsToPhysicalPageEighteenAcrossNativeAndWebLocators() {
        val web = position("pages/17", 18)
        val linkOnly = position("pages/17")
        val bad = position("pages/missing")
        runBlocking { saveLocalReaderV5Position(context, source, web, System.currentTimeMillis()) }
        assertTrue(bookmarkStore.save(ReaderBookmarkSnapshot(listOf(
            ReaderBookmark("web-digest", web, "Web", "2026-12-01T10:10:00Z"),
            ReaderBookmark("old-native", linkOnly, "Native", "2026-12-01T10:11:00Z"),
            ReaderBookmark("missing", bad, "Unknown", "2026-12-01T10:12:00Z"),
        ))))
        val id = "comic:position:pages/17:17"
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 17)
            runBlocking {
                scenarioActivity(scenario).controllerForTesting?.flush()
                assertEquals(web, loadLocalReaderV5Position(context, source)?.position)
            }
            scenario.onActivity { activity ->
                val controller = checkNotNull(activity.controllerForTesting)
                assertEquals(listOf(id, "missing"), controller.bookmarks.value.map { it.id })
                assertEquals(linkOnly, controller.bookmarks.value.first().position)
                assertFalse(controller.goToBookmark("missing"))
                assertTrue(controller.goTo(ComicReaderLocation(resourceHref = "pages/1", pageIndex = 1)))
            }
            waitForPage(scenario, 1)
            scenario.onActivity {
                assertTrue(checkNotNull(it.controllerForTesting).goToBookmark(id))
                assertEquals(17, it.comicNavigatorOrNull()?.presentation?.value?.plan?.currentPageIndex)
            }
            waitForPage(scenario, 17)
            scenario.onActivity { activity ->
                val controller = checkNotNull(activity.controllerForTesting)
                val removal = checkNotNull(controller.toggleCurrentBookmark())
                assertFalse(removal.added)
                assertTrue(controller.undoBookmarkChange(removal))
                assertTrue(controller.removeBookmark(id))
                val addition = checkNotNull(controller.toggleCurrentBookmark())
                assertTrue(addition.added)
                assertEquals(id, addition.bookmarkId)
                val position = controller.bookmarks.value.first().position
                assertEquals(18, position.presentation.page?.number)
                val locator = JSONObject(position.locator.canonicalJson)
                assertEquals("pages/17", locator.getString("href"))
                // Exercise the actual Readium locatorFromLink shape on the device.
                assertFalse(locator.getJSONObject("locations").has("position"))
            }
            runBlocking { scenarioActivity(scenario).controllerForTesting?.flush() }
        }
        val saved = checkNotNull(runBlocking { loadLocalReaderV5Position(context, source) })
        assertEquals(18, saved.position.presentation.page?.number)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 17)
            scenario.onActivity { activity ->
                val controller = checkNotNull(activity.controllerForTesting)
                assertEquals(17, controller.bookmarks.value.first().comicPage?.pageIndex)
                assertTrue(controller.removeBookmark(id))
                assertEquals(listOf("missing"), controller.bookmarks.value.map { it.id })
            }
        }
    }

    private fun tapViewport(scenario: ActivityScenario<ReaderActivity>, count: Int = 1) {
        compose.onNodeWithTag("comic-viewport").assertIsDisplayed()
        val viewport = checkNotNull(scenarioActivity(scenario).comicNavigatorOrNull()?.view)
        val origin = IntArray(2)
        viewport.getLocationOnScreen(origin)
        repeat(count) { index ->
            if (index > 0) SystemClock.sleep(85)
            val start = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(
                    start, SystemClock.uptimeMillis(), action,
                    origin[0] + viewport.width / 2f, origin[1] + viewport.height / 2f, 0,
                )
                try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            }
        }
        compose.mainClock.advanceTimeBy(400)
    }

    private fun showControls(scenario: ActivityScenario<ReaderActivity>) {
        tapViewport(scenario)
        waitUntil(scenario, "comic controls") { it.controlsVisibleForTesting }
    }

    @Test
    fun previewReleaseAndScrubCancelKeepTheOriginalLocationUntilSelection() {
        val web = position("pages/17", 18)
        runBlocking { saveLocalReaderV5Position(context, source, web, System.currentTimeMillis()) }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 17)
            showControls(scenario)
            val slider = compose.onNodeWithTag("reader-progress")
            slider.performTouchInput {
                down(center)
                moveTo(Offset(width * 0.8f, centerY), delayMillis = 80)
            }
            compose.onNodeWithTag("reader-comic-preview-card").assertIsDisplayed()
            waitForPage(scenario, 17)
            slider.performTouchInput { cancel() }
            compose.onNodeWithTag("reader-comic-preview-card").assertDoesNotExist()
            compose.onNodeWithTag("reader-contents").performClick()
            val thumbnail = compose.onNodeWithTag("reader-comic-preview-18")
            thumbnail.assertIsDisplayed().performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(800)
            compose.onNodeWithTag("reader-comic-preview-card").assertIsDisplayed()
            thumbnail.performTouchInput { up() }
            compose.onNodeWithTag("reader-comic-preview-card").assertDoesNotExist()
            compose.onNodeWithTag("reader-comic-preview-17").assertIsSelected()
            assertEquals(web, runBlocking { loadLocalReaderV5Position(context, source) }?.position)
            thumbnail.performClick()
            waitForPage(scenario, 18)
        }
    }

    @Test
    fun rightToLeftControlsRespectDirectionAndDisableOnlyActualBoundaries() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                val before = controller.preferences.value
                controller.updatePreferences(before.copy(comic = before.comic.copy(direction = ReaderComicDirection.RightToLeft)))
            }
            showControls(scenario)
            val previous = compose.onNodeWithContentDescription(context.getString(R.string.reader_previous))
            val next = compose.onNodeWithContentDescription(context.getString(R.string.reader_next))
            previous.assertIsNotEnabled()
            assertTrue(next.fetchSemanticsNode().boundsInRoot.left < previous.fetchSemanticsNode().boundsInRoot.left)
            next.assertIsEnabled().performClick()
            waitForPage(scenario, 1)
            previous.assertIsEnabled().performClick()
            waitForPage(scenario, 0)
            scenario.onActivity {
                assertTrue(checkNotNull(it.controllerForTesting).goTo(ComicReaderLocation("pages/41", 41)))
            }
            waitForPage(scenario, 41)
            next.assertIsNotEnabled()
            previous.assertIsEnabled()
            compose.onNodeWithTag("reader-comic-end").assertDoesNotExist()
            compose.onNodeWithTag("reader-comic-volumes").assertDoesNotExist()
            compose.onNodeWithTag("reader-contents").assertIsDisplayed()
        }
    }

    @Test
    fun magnifiedDragPansThenANewSwipeAtTheEdgeTurnsOnePage() {
        val store = ReaderActivity.localReaderPreferences(context)
        val original = store.doubleTapAction
        try {
            store.doubleTapAction = ComicDoubleTapAction.Zoom
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                waitForPage(scenario, 0)
                val view = compose.onNodeWithTag("comic-viewport")
                tapViewport(scenario, count = 2)
                compose.waitForIdle()
                assertFalse(scenarioActivity(scenario).controlsVisibleForTesting)
                view.performTouchInput { swipe(Offset(width * 0.92f, centerY), Offset(width * 0.08f, centerY), 360) }
                compose.waitForIdle()
                assertEquals(0, scenarioActivity(scenario).comicNavigatorOrNull()?.presentation?.value?.plan?.currentPageIndex)
                view.performTouchInput { swipe(Offset(width * 0.8f, centerY), Offset(width * 0.2f, centerY), 330) }
                waitForPage(scenario, 1)
            }
        } finally {
            store.doubleTapAction = original
        }
    }

    @Test
    fun pinchAndReversePanInRightToLeftNeedANewOutwardSwipeToAdvance() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                val before = controller.preferences.value
                controller.updatePreferences(before.copy(comic = before.comic.copy(direction = ReaderComicDirection.RightToLeft)))
            }
            val view = compose.onNodeWithTag("comic-viewport")
            view.performTouchInput {
                down(0, Offset(width * 0.3f, centerY))
                down(1, Offset(width * 0.7f, centerY))
                repeat(10) { index ->
                    val delta = (index + 1) * 0.02f
                    updatePointerTo(0, Offset(width * (0.3f - delta), centerY))
                    updatePointerTo(1, Offset(width * (0.7f + delta), centerY))
                    move()
                }
                up(1)
                up(0)
            }
            compose.waitForIdle()
            view.performTouchInput { swipe(Offset(width * 0.05f, centerY), Offset(width * 0.95f, centerY), 350) }
            compose.waitForIdle()
            assertEquals(0, scenarioActivity(scenario).comicNavigatorOrNull()?.presentation?.value?.plan?.currentPageIndex)
            // Move away from the edge and back in one contact. This is still a pan.
            view.performTouchInput {
                down(center)
                moveTo(Offset(width * 0.25f, centerY), 120)
                moveTo(Offset(width * 0.9f, centerY), 160)
                up()
            }
            compose.waitForIdle()
            assertEquals(0, scenarioActivity(scenario).comicNavigatorOrNull()?.presentation?.value?.plan?.currentPageIndex)
            view.performTouchInput { swipe(Offset(width * 0.15f, centerY), Offset(width * 0.85f, centerY), 300) }
            waitForPage(scenario, 1)
        }
    }

    @Test
    fun guidedStopsKeepOnePhysicalPageAndReturnToTheLastPanelWhenPagingBack() {
        source = runBlocking {
            publicationStore.publishLocalPublication(
                sourceId, "Guided", buildArchive(0..1, panels = true).inputStream(), ReaderSourceFormat.Cbz,
            )
        }
        fun waitForStop(scenario: ActivityScenario<ReaderActivity>, page: Int, index: Int, count: Int) {
            waitUntil(scenario, "guided page $page, panel $index of $count") {
                val controller = it.controllerForTesting ?: return@waitUntil false
                val guide = (controller as ComicPageActions).guide.value
                (controller.currentLocation.value as? ComicReaderLocation)?.pageIndex == page &&
                    guide?.page == page && guide.index == index && guide.panels.size == count
            }
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            showControls(scenario)
            compose.onNodeWithTag("reader-comic-guide").assertIsDisplayed().performClick()
            waitForStop(scenario, 0, 0, 4)
            for (index in 1..3) {
                scenario.onActivity { assertTrue(checkNotNull(it.controllerForTesting).goNext()) }
                waitForStop(scenario, 0, index, 4)
            }
            scenario.onActivity { assertTrue(checkNotNull(it.controllerForTesting).goNext()) }
            waitForStop(scenario, 1, 0, 1)
            scenario.onActivity { assertTrue(checkNotNull(it.controllerForTesting).goPrevious()) }
            waitForStop(scenario, 0, 3, 4)
            runBlocking { scenarioActivity(scenario).controllerForTesting?.flush() }
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForStop(scenario, 0, 3, 4)
            showControls(scenario)
            compose.onNodeWithTag("reader-comic-guide").assertIsSelected().performClick()
            waitUntil(scenario, "guided mode closed") { (it.controllerForTesting as ComicPageActions).guide.value == null }
            waitForPage(scenario, 0)
        }
    }

    @Test
    fun decodedWidePageSplitsAndManualPairingKeepsPhysicalNavigation() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                val before = controller.preferences.value
                controller.updatePreferences(before.copy(comic = before.comic.copy(
                    spreadMode = ReaderComicSpreadMode.Double, widePageMode = ReaderComicWidePageMode.RightFirst,
                )))
                assertTrue(controller.goTo(ComicReaderLocation("pages/4", 4)))
            }
            waitUntil(scenario, "right half of page five") {
                val plan = it.comicNavigatorOrNull()?.presentation?.value?.plan
                plan != null && plan.logicalPageIndices == listOf(4) && plan.units[plan.unitIndex].slice == "right"
            }
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                val navigator = checkNotNull(it.comicNavigatorOrNull())
                assertTrue(controller.goNext())
                val second = checkNotNull(navigator.presentation.value?.plan)
                assertEquals("left", second.units[second.unitIndex].slice)
                assertEquals(4, second.currentPageIndex)
                assertTrue(controller.goNext())
                assertEquals(listOf(5, 6), navigator.presentation.value?.plan?.logicalPageIndices)
                assertTrue(controller.toggleComicSingle(5))
                assertEquals(listOf(5), navigator.presentation.value?.plan?.logicalPageIndices)
                assertTrue(controller.goNext())
                assertEquals(listOf(6, 7), navigator.presentation.value?.plan?.logicalPageIndices)
                assertTrue(controller.toggleComicSingle(5))
                assertEquals(listOf(5, 6), navigator.presentation.value?.plan?.logicalPageIndices)
                controller.updatePreferences(controller.preferences.value.copy(comic = controller.preferences.value.comic.copy(
                    spreadMode = ReaderComicSpreadMode.Single,
                )))
                assertEquals(listOf(6), navigator.presentation.value?.plan?.logicalPageIndices)
            }
        }
    }

    @Test
    fun onlineJumpIgnoresLatePageAndDoesNotLoadItsNeighbours() {
        val remote = RemoteComicReaderSource(
            sourceId, "Comic", "book", null, ReaderSyncNamespace("test", "reader", 1),
            ReaderSourceFormat.ImageDir, "/api/reader/v5/resources/$sourceId/comic/manifest",
            "/api/reader/v5/resources/$sourceId/comic/pages/{pageIndex}", "sha256:" + "a".repeat(64),
            List(100) { RemoteComicPage(it, "pages/$it", "image/png", 64, 96) },
        )
        fun imageBytes(color: Int): ByteArray = ByteArrayOutputStream().use { output ->
            val image = Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888)
            image.eraseColor(color)
            check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
            image.recycle()
            output.toByteArray()
        }
        val red = imageBytes(Color.RED)
        val blue = imageBytes(Color.BLUE)
        val requested = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val release = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val delivery = ComicPageDelivery(object : ComicPageServerPort {
            override suspend fun read(
                source: RemoteComicReaderSource, pageIndex: Int, variant: ReaderComicImageVariant,
            ): ComicPageReadResult {
                requested.add(pageIndex)
                if (pageIndex == 89) {
                    // Simulate an upstream that finishes delivering the stale body despite cancellation.
                    withContext(NonCancellable) { release.await(); returned.complete(Unit) }
                }
                return ComicPageReadResult.Content(pageIndex, "image/png", variant, if (pageIndex == 19) blue else red)
            }
        })
        val publication = RemoteComicReadiumPublicationFactory(delivery).open(remote, ReaderComicImageVariant.Original)
        val navigator = ComicNavigatorFragment()
        val turns = mutableListOf<Boolean>()
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            try {
                scenario.onActivity { host ->
                    val root = android.widget.FrameLayout(host).apply { id = android.view.View.generateViewId() }
                    host.addContentView(root, android.view.ViewGroup.LayoutParams(-1, -1))
                    val actions = object : ComicPageActions by (host.controllerForTesting as ComicPageActions) {
                        override fun turnVolume(forward: Boolean): Boolean {
                            turns.add(forward)
                            return true
                        }
                    }
                    navigator.configure(
                        publication, remote.pages.map { ReaderComicPage(it.pageIndex, it.resourceHref, it.mediaType) },
                        ReaderPreferences(), 2, { _, _ -> }, actions,
                        "Book", "Volume", delivery::present, { error(it.code.toString()) },
                    )
                    host.supportFragmentManager.beginTransaction().add(root.id, navigator).commitNow()
                }
                compose.waitUntil(10_000) { 1 in requested && 3 in requested }
                scenario.onActivity { assertTrue(navigator.goTo(89, animated = false)) }
                compose.waitUntil(10_000) { 89 in requested }
                val started = SystemClock.elapsedRealtime()
                scenario.onActivity { assertTrue(navigator.goTo(19, animated = false)) }
                val page = compose.onNodeWithContentDescription(context.getString(R.string.reader_comic_page, 20))
                compose.waitUntil(10_000) { page.isDisplayed() }
                val elapsed = SystemClock.elapsedRealtime() - started
                release.complete(Unit)
                compose.waitUntil(10_000) { returned.isCompleted && 18 in requested && 20 in requested }
                val pixels = page.assertIsDisplayed().captureToImage().toPixelMap()
                val center = pixels[pixels.width / 2, pixels.height / 2]
                assertTrue("Expected blue page 20 after delayed red page 90", center.blue > 0.9f && center.red < 0.1f)
                assertEquals(19, (navigator.currentLocation.value as ComicReaderLocation).pageIndex)
                assertEquals(listOf(89, 19), requested.dropWhile { it != 89 }.take(2))
                assertFalse(88 in requested || 90 in requested)
                scenario.onActivity {
                    assertTrue(navigator.goTo(remote.pages.lastIndex, animated = false))
                    assertTrue(turns.isEmpty())
                    assertTrue(navigator.goForward(animated = false))
                    assertEquals(listOf(true), turns)
                    assertTrue(navigator.goTo(0, animated = false))
                    assertEquals(listOf(true), turns)
                    assertTrue(navigator.goBackward(animated = false))
                    assertEquals(listOf(true, false), turns)
                }
                android.util.Log.i("ComicPageTest", "page20Ms=$elapsed staleBodyBytes=${red.size} requested=$requested")
            } finally {
                release.complete(Unit)
                scenario.onActivity { host ->
                    host.supportFragmentManager.beginTransaction().remove(navigator).commitNow()
                    navigator.release()
                }
                publication.close()
            }
        }
    }

    @Test
    fun brokenPageInASpreadCanBeRetriedWithoutBlockingTheNextPage() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                val before = controller.preferences.value
                controller.updatePreferences(before.copy(comic = before.comic.copy(spreadMode = ReaderComicSpreadMode.Double)))
                assertTrue(controller.goTo(ComicReaderLocation("pages/4", 4)))
            }
            waitUntil(scenario, "wide page starts the next pair on page six") {
                it.comicNavigatorOrNull()?.presentation?.value?.plan?.logicalPageIndices == listOf(4)
            }
            scenario.onActivity { assertTrue(checkNotNull(it.controllerForTesting).goTo(ComicReaderLocation("pages/7", 7))) }
            val retry = context.getString(R.string.reader_comic_retry, 8)
            compose.waitUntil(10_000) { compose.onNodeWithText(retry).isDisplayed() }
            scenario.onActivity { (it.controllerForTesting as ComicPageActions).automatic.start() }
            waitUntil(scenario, "automatic reading stops on an unreadable spread") {
                (it.controllerForTesting as ComicPageActions).automatic.state.value == AutoReading.Off
            }
            waitForPage(scenario, 7)
            compose.onNodeWithText(context.getString(R.string.reader_comic_copy_issue)).assertIsDisplayed().performClick()
            scenario.onActivity {
                val text = it.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                assertTrue("CBZ Book" in text && "8" in text && text.contains("comic", ignoreCase = true))
            }
            compose.onNodeWithText(retry).assertIsDisplayed().performClick()
            compose.waitUntil(10_000) { compose.onNodeWithText(retry).isDisplayed() }
            waitForPage(scenario, 7)
            scenario.onActivity {
                val navigator = checkNotNull(it.comicNavigatorOrNull())
                assertEquals(listOf(7, 8), navigator.presentation.value?.plan?.logicalPageIndices)
                assertTrue(checkNotNull(it.controllerForTesting).goNext())
            }
            waitForPage(scenario, 9)
        }
    }

    @Test
    fun longPageScrollSavesAndRestoresAnImageRelativeLine() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 0)
            scenario.onActivity {
                val controller = checkNotNull(it.controllerForTesting)
                val before = controller.preferences.value
                controller.updatePreferences(before.copy(comic = before.comic.copy(flow = ReaderReadingMode.ContinuousScroll)))
                assertTrue(controller.goTo(ComicReaderLocation("pages/13", 13, progression = 0.32)))
            }
            waitUntil(scenario, "tall page measured") {
                val value = it.comicNavigatorOrNull()?.currentProgress ?: return@waitUntil false
                value > 13.34 / 42 && value < 13.55 / 42
            }
            scenario.onActivity { assertTrue(checkNotNull(it.controllerForTesting).goNext()) }
            waitUntil(scenario, "page turn advanced within the tall page") {
                val value = it.comicNavigatorOrNull()?.currentProgress ?: return@waitUntil false
                val current = it.comicNavigatorOrNull()?.presentation?.value?.position ?: return@waitUntil false
                val initial = com.ermao.library.shared.modules.reader.ComicScrollPosition(
                    0.32 * current.height, current.height, current.viewport,
                )
                kotlin.math.abs(current.withinPage - initial.nextOffset(true)) < 0.001 && value > 13.34 / 42
            }
            // Page 14 is solid across the viewport. The overlap must keep the page's pixels.
            val pixels = compose.onNodeWithTag("comic-viewport").captureToImage().toPixelMap()
            val center = pixels.width / 2
            val pageColor = pixels[center, pixels.height / 2]
            assertTrue(pageColor.red > pageColor.green && pageColor.green > pageColor.blue)
            assertTrue((pixels.height / 20 until pixels.height / 4).all { pixels[center, it] == pageColor })
            runBlocking { scenarioActivity(scenario).controllerForTesting?.flush() }
            val advanced = checkNotNull(runBlocking { loadLocalReaderV5Position(context, source) })
            assertEquals(
                checkNotNull(scenarioActivity(scenario).comicNavigatorOrNull()).currentProgress,
                advanced.position.presentation.totalProgression, 0.001,
            )
            compose.onNodeWithTag("comic-viewport").performTouchInput {
                swipe(Offset(centerX, height * 0.75f), Offset(centerX, height * 0.35f), 750)
            }
            compose.waitForIdle()
            waitUntil(scenario, "scroll advanced inside the same page") {
                val loc = it.controllerForTesting?.currentLocation?.value as? ComicReaderLocation
                loc?.pageIndex == 13 && loc.progression > 0.52
            }
            runBlocking { scenarioActivity(scenario).controllerForTesting?.flush() }
        }
        val saved = checkNotNull(runBlocking { loadLocalReaderV5Position(context, source) })
        val location = JSONObject(saved.position.locator.canonicalJson).getJSONObject("locations")
        val offset = location.getDouble("progression")
        assertTrue(offset > 0.34 && offset < 0.85)
        assertEquals(14, location.getInt("position"))
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForPage(scenario, 13)
            waitUntil(scenario, "restored tall page measured") {
                val value = it.comicNavigatorOrNull()?.currentProgress ?: return@waitUntil false
                kotlin.math.abs(value - saved.position.presentation.totalProgression) < 0.001
            }
            val restored = scenarioActivity(scenario).controllerForTesting?.currentLocation?.value as ComicReaderLocation
            assertEquals(offset, restored.progression, 0.001)
        }
    }

    private fun position(href: String, number: Int? = null): ReaderPositionReport {
        val locations = JSONObject().put("progression", 0.0)
        if (number != null) locations.put("position", number)
        return ReaderPositionReport(
            locator = ReaderOpaqueLocator.parse(
                JSONObject().put("href", href).put("type", "image/png").put("locations", locations)
                    .put("custom", "keep").toString(),
            ),
            presentation = ReaderPositionPresentation(
                displayPercent = 0.0, totalProgression = 0.0, currentHref = "pages/0",
                page = ReaderPagePresentation(number = 1, total = 42), chapter = null, playback = null,
            ),
        )
    }

    private fun waitForPage(scenario: ActivityScenario<ReaderActivity>, index: Int) =
        waitUntil(scenario, "CBZ page ${index + 1}") {
            (it.controllerForTesting?.currentLocation?.value as? ComicReaderLocation)?.pageIndex == index &&
                it.comicNavigatorOrNull()?.view != null
        }

    private fun buildArchive(
        indices: IntRange = 0..41, includeMetadata: Boolean = false, lettering: Boolean = false, panels: Boolean = false,
    ): ByteArray = ByteArrayOutputStream().use { output ->
        ZipOutputStream(output).use { archive ->
            if (indices.count() == 1) archive.setLevel(0)
            if (includeMetadata) {
                archive.putNextEntry(ZipEntry("ComicInfo.xml"))
                archive.write("<ComicInfo><Manga>YesAndRightToLeft</Manga></ComicInfo>".encodeToByteArray())
                archive.closeEntry()
                archive.putNextEntry(ZipEntry("credits.txt"))
                archive.write("Credits".encodeToByteArray())
                archive.closeEntry()
            }
            val images = mutableMapOf<Pair<Int, Int>, ByteArray>()
            indices.forEach { index ->
                archive.putNextEntry(ZipEntry("images/page-${(index + 1).toString().padStart(3, '0')}.png"))
                if (index == 7) {
                    archive.write("broken-page".encodeToByteArray())
                } else {
                    val height = when (index) { 4 -> 260; 13 -> 6200; else -> 720 }
                    val color = if (index % 2 == 0) Color.rgb(46, 94, 115) else Color.rgb(169, 68, 43)
                    val data = images.getOrPut(height to color) {
                        val image = Bitmap.createBitmap(480, height, Bitmap.Config.ARGB_8888)
                        image.eraseColor(Color.WHITE)
                        val canvas = android.graphics.Canvas(image)
                        val paint = android.graphics.Paint().apply { this.color = color }
                        canvas.drawRect(20f, 20f, 460f, height - 20f, paint)
                        if (panels && index == 0) {
                            paint.color = Color.WHITE
                            canvas.drawRect(231f, 0f, 249f, height.toFloat(), paint)
                            canvas.drawRect(0f, 351f, 480f, 369f, paint)
                        }
                        if (lettering) {
                            image.eraseColor(Color.WHITE)
                            paint.color = Color.BLACK
                            paint.isAntiAlias = true
                            paint.textSize = 62f
                            canvas.drawText("HELLO", 36f, 130f, paint)
                            canvas.drawText("OUTSIDE", 36f, 540f, paint)
                        }
                        if (height == 260) {
                            paint.color = Color.rgb(169, 68, 43)
                            canvas.drawRect(240f, 20f, 460f, 240f, paint)
                        }
                        val stream = ByteArrayOutputStream()
                        check(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
                        image.recycle()
                        stream.toByteArray()
                    }
                    archive.write(data)
                }
                archive.closeEntry()
            }
        }
        output.toByteArray()
    }

    private fun waitUntil(
        scenario: ActivityScenario<ReaderActivity>,
        label: String,
        condition: (ReaderActivity) -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 20_000L
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            compose.mainClock.advanceTimeByFrame()
            if (condition(scenarioActivity(scenario))) return
            SystemClock.sleep(100L)
        }
        val activity = scenarioActivity(scenario)
        val shown = activity.comicNavigatorOrNull()?.presentation?.value?.plan?.currentPageIndex
        val position = activity.controllerForTesting?.currentLocation?.value
        val progress = activity.comicNavigatorOrNull()?.currentProgress
        throw AssertionError("Timed out waiting for $label (navigator index=$shown, position=$position, progress=$progress)")
    }

    private fun scenarioActivity(scenario: ActivityScenario<ReaderActivity>): ReaderActivity =
        AtomicReference<ReaderActivity>().also { result -> scenario.onActivity(result::set) }.get()

    private fun ReaderActivity.comicNavigatorOrNull(): ComicNavigatorFragment? =
        supportFragmentManager.fragments.filterIsInstance<ComicNavigatorFragment>().singleOrNull()
}
