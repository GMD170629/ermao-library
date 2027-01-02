package com.ermao.library.features.reader

import android.provider.MediaStore
import android.util.Base64
import android.view.KeyEvent
import com.ermao.library.visual.captureStableWholeDisplay
import java.io.File
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.semantics.Role
import com.ermao.library.features.reader.application.AutoReading
import com.ermao.library.shared.modules.reader.ReaderPreferences
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.ermao.library.R
import com.ermao.library.features.reader.application.ReaderExcerptAction
import com.ermao.library.features.reader.application.ReaderExcerptRequest
import com.ermao.library.features.reader.application.ReaderSearchPhase
import com.ermao.library.features.reader.infrastructure.AndroidReaderPublicationStore
import com.ermao.library.features.reader.infrastructure.ReadiumTextTools
import com.ermao.library.features.reader.presentation.ReaderActivity
import com.ermao.library.features.reader.presentation.saveReaderImage
import com.ermao.library.shared.modules.reader.ReaderMarks
import com.ermao.library.shared.modules.reader.ReflowReaderLocation
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.ExperimentalReadiumApi

@OptIn(ExperimentalReadiumApi::class)
@RunWith(AndroidJUnit4::class)
class ReaderNoteUiInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun savingAnImagePublishesTheOriginalToPictures() {
        val bytes = Base64.decode(READER_TEST_ILLUSTRATION, Base64.DEFAULT)
        val resolver = context.contentResolver
        val uri = runBlocking {
            context.saveReaderImage("ermao-${UUID.randomUUID()}.png", "image/png") { it.write(bytes) }
        }
        try {
            val fields = arrayOf(MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.IS_PENDING)
            checkNotNull(resolver.query(uri, fields, null, null, null)).use {
                check(it.moveToFirst())
                assertEquals("Pictures/Ermao", it.getString(0).trimEnd('/'))
                assertEquals(0, it.getInt(1))
            }
            assertEquals("image/png", resolver.getType(uri))
            assertArrayEquals(bytes, checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("noteScreens") != "true") return
        compose.waitForIdle()
        val image = instrumentation.captureStableWholeDisplay()
        try {
            File(context.cacheDir, "notes-$name.png").outputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { image.recycle() }
    }

    @Test
    fun automaticPageTurnsAndComfortPanelsUseReaderControls() {
        val store = AndroidReaderPublicationStore(context)
        val id = "instrumented-comfort-" + UUID.randomUUID()
        val source = runBlocking {
            instrumentation.context.assets.open("reader-v2.epub").use {
                store.publishLocalEpub(id, "山中小记", it.withReaderSemantics())
            }
        }
        val preferences = ReaderActivity.localReaderPreferences(context)
        val before = preferences.load()
        val layers = preferences.loadLayers() ?: "{}"
        try {
            preferences.save(ReaderPreferences(), "{}")
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                fun location(): Double? {
                    var value: Double? = null
                    scenario.onActivity {
                        value = (it.controllerForTesting?.currentLocation?.value as? ReflowReaderLocation)?.progression
                    }
                    return value
                }
                fun controls() {
                    scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
                }
                fun button(tag: String) = compose.onNodeWithTag("reader-$tag")
                compose.waitUntil(15_000) { location() != null }
                val start = checkNotNull(location())
                controls()
                button("auto-open").assertIsDisplayed().performClick()
                button("auto-5").performClick()
                repeat(3) { button("auto-less").performClick() }
                capture("auto")
                button("comfort-start").assertIsDisplayed().performClick()
                button("auto-toggle").assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.reader_auto_pause)).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.reader_auto_adjust)).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.reader_auto_end)).assertIsDisplayed()
                capture("running")
                compose.waitUntil(6_000) { (location() ?: start) > start }
                scenario.onActivity { assertEquals(AutoReading.Running, it.controllerForTesting?.comfort?.state?.value?.auto) }
                button("navigator").performTouchInput { click() }
                compose.waitUntil(5_000) {
                    var paused = false
                    scenario.onActivity { paused = it.controllerForTesting?.comfort?.state?.value?.auto == AutoReading.Paused }
                    paused
                }
                compose.onNodeWithText(context.getString(R.string.reader_auto_resume)).assertIsDisplayed()
                capture("paused")
                button("auto-toggle").assertIsDisplayed()
                button("auto-adjust").performClick()
                button("auto-scroll").performClick()
                button("comfort-rate").assertIsDisplayed()
                button("auto-close").performClick()
                scenario.onActivity { assertEquals(2, it.controllerForTesting?.comfort?.state?.value?.seconds) }
                button("auto-toggle").performClick()
                scenario.onActivity { assertEquals(AutoReading.Running, it.controllerForTesting?.comfort?.state?.value?.auto) }
                button("auto-adjust").performClick()
                button("auto-scroll").performClick()
                button("comfort-start").performClick()
                button("auto-toggle").assertIsDisplayed().performClick()
                scenario.onActivity {
                    val state = checkNotNull(it.controllerForTesting?.comfort?.state?.value)
                    assertEquals(true, state.scrolling)
                    assertEquals(AutoReading.Paused, state.auto)
                }
                button("auto-stop").performClick()
                scenario.onActivity { it.controllerForTesting?.comfort?.image(READER_TEST_ILLUSTRATION) }
                button("illustration").assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.reader_notes_save_image)).assertIsEnabled()
                compose.onNodeWithText(context.getString(R.string.reader_notes_share_quote)).assertIsEnabled()
                fun imageAction(label: Int) = compose.onNodeWithContentDescription(context.getString(label)).performClick()
                val percent = java.text.NumberFormat.getPercentInstance()
                imageAction(R.string.reader_comfort_zoom_in)
                compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, percent.format(1.25))).assertIsDisplayed()
                imageAction(R.string.reader_comfort_reset_zoom)
                compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, percent.format(1.0))).assertIsDisplayed()
                button("illustration-close").performClick()
                controls()
                button("appearance").performClick()
                button("comfort-brightness").assertIsDisplayed()
                capture("light")
                capture("appearance")
                button("comfort-scope").assertDoesNotExist()
                button("comfort-fontFamily").performScrollTo().performClick()
                compose.onNodeWithText(context.getString(R.string.reader_style_chinese)).assertIsDisplayed()
                capture("fonts")
                button("action-close").performClick()
                button("settings").performClick()
                capture("settings")
                button("setting-sheet-turning").performScrollTo().performClick()
                button("preference-detail-turning").assertIsDisplayed()
                capture("settings-detail")
                button("comfort-inputBindings").performScrollTo().performClick()
                button("zone-4").assertIsDisplayed()
                capture("inputs")
                button("zone-0").performClick()
                button("action-contents").performClick()
                compose.waitUntil(5_000) { preferences.load().epub.comfort.profiles["reflowable"]?.zones?.firstOrNull() == "contents" }
                button("action-contents").assertIsSelected()
                capture("zone-bound")
                button("reset-zones").performClick()
                compose.waitUntil(5_000) { preferences.load().epub.comfort.profiles["reflowable"]?.zones.isNullOrEmpty() }
                button("tab-Mouse").performClick()
                button("comfort-wheelDown").performClick()
                button("action-next").performClick()
                compose.waitUntil(5_000) { preferences.load().epub.comfort.profiles["reflowable"]?.keys?.get("wheelDown") == "next" }
                capture("mouse")
                button("tab-Keyboard").performClick()
                button("add-key").assertIsDisplayed().performClick()
                capture("key-capture")
                button("add-key").performKeyInput { pressKey(Key.J) }
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("reader-action-appearance").fetchSemanticsNodes().isNotEmpty()
                }
                button("action-appearance").performScrollTo().assertIsDisplayed().performClick()
                compose.waitUntil(5_000) { preferences.load().epub.comfort.profiles["reflowable"]?.keys?.get("j") == "appearance" }
                capture("keyboard")
                button("action-").performScrollTo().assertIsDisplayed().performClick()
                compose.waitUntil(5_000) { "j" !in preferences.load().epub.comfort.profiles["reflowable"]?.keys.orEmpty() }
                button("bindings-close").performClick()
                button("comfort-inputBindings").assertIsDisplayed().performClick()
                button("bindings-close").performClick()
                button("comfort-inputBindings").assertIsDisplayed()
            }
        } finally {
            preferences.save(before, layers)
            runBlocking {
                deleteLocalReaderV5Position(context, source)
                store.delete(id)
            }
        }
    }

    @Test
    fun findReturnAndWriteFromTheReader() {
        val store = AndroidReaderPublicationStore(context)
        val id = "instrumented-notes-" + UUID.randomUUID()
        val source = runBlocking {
            instrumentation.context.assets.open("reader-v2.epub").use {
                store.publishLocalEpub(id, "山中小记", it.withReaderSemantics())
            }
        }
        try {
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                var tools: ReadiumTextTools? = null
                compose.waitUntil(20_000) {
                    scenario.onActivity { tools = it.controllerForTesting?.textTools as? ReadiumTextTools }
                    tools != null
                }
                val text = checkNotNull(tools)
                fun atChapter(name: String): Boolean {
                    var matches = false
                    scenario.onActivity { activity ->
                        val location = activity.controllerForTesting?.currentLocation?.value as? ReflowReaderLocation
                        matches = location?.resourceKey?.contains(name) == true && location.totalProgression != null
                    }
                    return matches
                }
                compose.waitUntil(10_000) { atChapter("chapter1.xhtml") }
                val returnLabel = context.getString(R.string.reader_toc_restore)
                compose.onAllNodesWithContentDescription(returnLabel).assertCountEquals(0)
                scenario.onActivity { check(checkNotNull(it.controllerForTesting).goToTotalProgression(0.8)) }
                compose.waitUntil(10_000) { atChapter("chapter2.xhtml") }
                capture("return")
                compose.onNodeWithContentDescription(returnLabel).assertIsDisplayed().performClick()
                compose.waitUntil(10_000) { atChapter("chapter1.xhtml") }
                compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(returnLabel).fetchSemanticsNodes().isEmpty() }
                fun controls() {
                    scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
                }
                controls()
                compose.onNodeWithTag("reader-contents").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("reader-toc-search").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("reader-toc-search").assertIsDisplayed()
                capture("contents")
                compose.onNodeWithTag("reader-search").performClick()
                compose.onNodeWithTag("reader-action-back").assertDoesNotExist()
                val field = compose.onNodeWithTag("reader-search-field")
                field.performClick().performTextInput("短笛")
                field.performImeAction()
                compose.waitUntil(10_000) { text.search.value.phase == ReaderSearchPhase.Complete }
                capture("search")
                compose.onNodeWithTag("reader-action-close").performClick()
                compose.onNodeWithTag("reader-toc-search").assertIsDisplayed()
                compose.onNodeWithTag("reader-search").assertIsDisplayed().performClick()
                compose.onNodeWithTag("reader-match-0").performScrollTo().assertIsDisplayed().performClick()
                compose.onNodeWithContentDescription(context.getString(R.string.reader_notes_next)).performClick()
                assertEquals(1, text.search.value.selected)
                compose.onNodeWithText(context.getString(R.string.reader_toc_restore)).performClick()
                compose.waitUntil(10_000) { text.search.value.selected == null }
                val draft = checkNotNull(ReaderMarks.draft(
                    text.edition, 0, 2,
                    """{"href":"OEBPS/chapter1.xhtml","type":"application/xhtml+xml","locations":{"cssSelector":"#lead"},"text":{"highlight":"春天来了"}}""",
                    "春天来了", "第一节", System.currentTimeMillis(),
                ))
                scenario.onActivity { text.request.value = ReaderExcerptRequest(ReaderExcerptAction.Mark, draft) }
                compose.onNodeWithTag("reader-mark-style").assertIsDisplayed()
                val markId = text.notes.value.book.notes.single().id
                compose.onNodeWithContentDescription(context.getString(R.string.reader_notes_green)).performClick()
                compose.onNodeWithText(context.getString(R.string.reader_notes_wavy)).performScrollTo().performClick()
                compose.onNodeWithContentDescription(context.getString(R.string.reader_notes_green)).assertIsSelected()
                compose.onNodeWithText(context.getString(R.string.reader_notes_done)).assertIsDisplayed()
                capture("mark-style")
                compose.onNodeWithText(context.getString(R.string.reader_notes_write)).performClick()
                compose.onNodeWithTag("reader-note-body").performClick().performTextInput("记住这片新绿")
                compose.onNodeWithTag("reader-note-tags").performScrollTo().performTextInput("春天，自然")
                compose.onNodeWithTag("reader-note-save").assertIsDisplayed().performClick()
                compose.waitUntil(5_000) { text.notes.value.book.notes.singleOrNull()?.value?.body == "记住这片新绿" }
                val savedMark = text.notes.value.book.notes.single()
                assertEquals(markId, savedMark.id)
                assertEquals("green", savedMark.value.color)
                assertEquals("wavy", savedMark.value.style)
                compose.waitForIdle()
                controls()
                compose.onNodeWithTag("reader-notes").performClick()
                val add = compose.onNodeWithContentDescription(context.getString(R.string.reader_add_current_location))
                val undoLabel = context.getString(R.string.undo_action)
                val undoIcons = compose.onAllNodesWithContentDescription(undoLabel)
                fun addBookmark() {
                    add.assertIsDisplayed().performClick()
                    compose.waitUntil(5_000) { undoIcons.fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithContentDescription(undoLabel).assertIsDisplayed()
                }
                addBookmark()
                compose.onNodeWithContentDescription(undoLabel).performClick()
                addBookmark()
                capture("bookmark-undo")
                compose.waitUntil(3_300) { undoIcons.fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithContentDescription(context.getString(R.string.reader_remove_current_location)).assertIsDisplayed()
                capture("bookmarks")
                compose.onNodeWithText(context.getString(R.string.reader_annotations)).performClick()
                compose.onNodeWithText("记住这片新绿").performScrollTo().assertIsDisplayed()
                capture("annotations")
                compose.onNodeWithTag("note-filters").performClick()
                capture("filters")
                compose.onNodeWithContentDescription(context.getString(R.string.reader_notes_blue)).performClick()
                compose.onNodeWithText(context.getString(R.string.reader_notes_no_marks)).assertIsDisplayed()
                compose.onNodeWithContentDescription(context.getString(R.string.reader_notes_reset)).performClick()
                compose.onNodeWithTag("note-filters").performClick()
                compose.onNodeWithText("记住这片新绿").performScrollTo().performTouchInput { longClick() }
                compose.onNodeWithText(context.getString(R.string.reader_notes_select_many)).performClick()
                compose.onNodeWithContentDescription(context.getString(R.string.reader_notes_remove_selected)).assertIsDisplayed()
                capture("batch")
                compose.onNodeWithTag("reader-notebook-selection-done").performClick()
                compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertCountEquals(2)
                compose.onNodeWithText(context.getString(R.string.reader_bookmarks)).performClick().assertIsSelected()
                compose.onNodeWithText(context.getString(R.string.reader_annotations)).performClick()
                compose.onNodeWithText("记住这片新绿").performScrollTo().performTouchInput { longClick() }
                compose.onNodeWithText(context.getString(R.string.reader_notes_edit)).performClick()
                compose.onNodeWithTag("reader-note-editor").assertIsDisplayed()
                val remove = compose.onNodeWithContentDescription(context.getString(R.string.reader_notes_remove))
                remove.assertIsDisplayed().assertTextEquals(context.getString(R.string.reader_notes_delete))
                compose.onNodeWithText(context.getString(R.string.reader_notes_go)).assertIsDisplayed()
                compose.onNodeWithTag("reader-note-save").assertIsDisplayed().assertTextEquals(context.getString(R.string.reader_notes_save))
                capture("editor")
                remove.performClick()
                compose.onNodeWithText(context.getString(R.string.reader_notes_confirm_delete)).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.reader_notes_cancel)).performClick()
                compose.onNodeWithTag("reader-note-editor").assertIsDisplayed()
                compose.onNodeWithTag("reader-note-editor-actions").performClick()
                compose.onNodeWithText(context.getString(R.string.reader_notes_image)).performClick()
                compose.onNodeWithTag("reader-quote-designer").assertIsDisplayed()
                val current = compose.onNodeWithText(context.getString(R.string.reader_notes_current))
                current.assertIsSelected()
                compose.onNodeWithText(context.getString(R.string.reader_notes_night)).performClick().assertIsSelected()
                current.performClick().assertIsSelected()
                compose.onNodeWithText(context.getString(R.string.reader_notes_source)).performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("reader-quote-preview").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("reader-quote-preview").assertIsDisplayed()
                capture("quote")
                compose.onNodeWithTag("reader-quote-close").performClick()
                compose.onNodeWithTag("reader-note-body").performScrollTo().assertIsDisplayed()
            }
        } finally {
            runBlocking {
                deleteLocalReaderV5Position(context, source)
                store.delete(id)
            }
        }
    }
}
