package com.ermao.library.features.reader

import androidx.activity.compose.setContent
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.test.assertIsDisplayed
import com.ermao.library.shared.modules.reader.ReaderTheme
import com.ermao.library.shared.modules.reader.ReaderThemeMode
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import com.ermao.library.visual.captureStableWholeDisplay
import com.ermao.library.features.audio.writeSilentPcm
import com.ermao.library.features.audio.model.AndroidAudioLaunchIntent
import com.ermao.library.features.audio.model.AndroidAudioNamespace
import com.ermao.library.features.audio.model.AndroidAudioPhase
import com.ermao.library.features.audio.model.AndroidAudioTrack
import java.io.File
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.ermao.library.R
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.ermao.library.features.reader.application.ReaderScreenController
import com.ermao.library.features.reader.infrastructure.AndroidReaderPublicationStore
import com.ermao.library.features.reader.presentation.ReaderActivity
import com.ermao.library.features.reader.presentation.ReaderLaunchMode
import com.ermao.library.shared.modules.reader.LocalReaderSource
import com.ermao.library.shared.modules.reader.ReaderSourceFormat
import com.ermao.library.shared.modules.reader.ReflowReaderLocation
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderOpaqueLocator
import com.ermao.library.shared.modules.reader.ReaderPositionPresentation
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.tts.TtsPlaybackState
import java.io.ByteArrayInputStream
import java.util.UUID
import org.json.JSONObject
import com.ermao.library.shared.modules.reader.ReaderSpeechPreferences
import com.ermao.library.shared.modules.reader.ReaderSpeechVoice
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith

/** Uses the actual system engine and Reader Activity. Does not infer audible output from Playing. */
@RunWith(AndroidJUnit4::class)
class ReaderTtsInstrumentedTest {
    @get:Rule val composeRule = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = AndroidReaderPublicationStore(context)

    private val runtime get() = (context.applicationContext as com.ermao.library.ErmaoLibraryApplication).readerPlayback

    @Test
    fun mobiWithUnresolvableSavedHrefPreservesProgressUntilChoosingToContinueAndStartingSpeech() = runBlocking {
        val id = "tts-mobi-${UUID.randomUUID()}"
        val source = InstrumentationRegistry.getInstrumentation().context.assets.open("01-basic-mobi6.mobi").use {
            store.publishLocalPublication(id, "MOBI speech", it, sourceFormat = ReaderSourceFormat.Mobi)
        }
        val saved = ReaderPositionReport(
            ReaderOpaqueLocator.parse("""{"href":"mobi/resource-3.xhtml","type":"application/xhtml+xml","locations":{"position":6}}"""),
            ReaderPositionPresentation(25.0, 0.25, "mobi/resource-3.xhtml", null, null, null),
        )
        try {
            saveLocalReaderV5Position(context, source, saved, System.currentTimeMillis())
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                var controller: ReaderScreenController? = null
                await("MOBI visible") {
                    scenario.onActivity { controller = it.controllerForTesting }
                    (controller?.currentLocation?.value as? ReflowReaderLocation)?.position != null
                }
                val reader = checkNotNull(controller)
                assertEquals(ReaderErrorCode.LocationRestoreFailed, reader.contentError?.value?.code)
                withContext(Dispatchers.Main) { reader.flush() }
                assertEquals(saved, loadLocalReaderV5Position(context, source)?.position)
                val visibleHref = (reader.currentLocation.value as ReflowReaderLocation).resourceKey
                scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
                composeRule.onNodeWithTag("reader-visit").assertIsDisplayed()
                composeRule.onNodeWithTag("reader-tts-open").assertDoesNotExist()
                composeRule.onNodeWithText(context.getString(R.string.reader_toc_commit)).performClick()
                await("MOBI recovery confirmed") { reader.contentError?.value == null }
                scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
                composeRule.onNodeWithTag("reader-tts-open").performClick()
                val display = checkNotNull(reader.speech).display
                await("MOBI speech at the visible resource") {
                    display.value.hasSpokenPosition || display.value.state.failure != null
                }
                assertEquals(TtsPlaybackState.Playing, display.value.state.playbackState)
                assertEquals(visibleHref, JSONObject(checkNotNull(display.value.state.locator).canonicalJson).getString("href"))
                composeRule.onNodeWithTag("reader-tts-stop").performClick()
                await("new position after listening") {
                    runBlocking { loadLocalReaderV5Position(context, source) }?.position?.presentation?.currentHref == visibleHref
                }
            }
        } finally {
            withContext(Dispatchers.Main) {
                runtime.current.value?.takeIf { it.session.resourceId == id }?.stop()
                runtime.candidate?.takeIf { it.session.resourceId == id }?.stop()
            }
            deleteLocalReaderV5Position(context, source)
            store.delete(id)
        }
    }

    @Test
    fun listenLaunchRestoresChapterAndDoesNotRestartOnRecreation() = withReader { scenario, reader, source ->
        val second = runBlocking { reader.loadTableOfContents() }.last()
        scenario.onActivity { assertTrue(reader.goTo(second.location)) }
        await("saved second chapter") {
            runBlocking { loadLocalReaderV5Position(context, source) }?.position?.presentation?.currentHref == "text/chapter-0002.xhtml"
        }
        scenario.close()
        val intent = ReaderActivity.createIntent(context, source, mode = ReaderLaunchMode.Listen)
        ActivityScenario.launch<ReaderActivity>(intent).use { listening ->
            listening.keepReaderTestFixtureVisible()
            await("direct listen") { runtime.current.value?.display?.value?.hasSpokenPosition == true }
            val book = checkNotNull(runtime.current.value)
            assertEquals(second.title, book.display.value.chapter)
            listening.onActivity { book.pause() }
            assertEquals(TtsPlaybackState.Paused, book.display.value.state.playbackState)
            listening.recreate()
            await("reader rebound") {
                var bound = false
                listening.onActivity { bound = it.controllerForTesting?.speech === book }
                bound
            }
            assertEquals(TtsPlaybackState.Paused, book.display.value.state.playbackState)
            listening.onActivity { book.stop() }
        }
    }

    @Test
    fun toolbarStopCommitsVisiblePageAndRestartUsesIt() = withReader { scenario, reader, source ->
        val book = checkNotNull(reader.speech)
        scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
        val before = composeRule.onNodeWithTag("reader-progress").fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithTag("reader-tts-open").performClick()
        await("first speech") { book.display.value.hasSpokenPosition }
        assertEquals(before, composeRule.onNodeWithTag("reader-progress").fetchSemanticsNode().boundsInRoot)
        val chapters = runBlocking { reader.loadTableOfContents() }
        scenario.onActivity { assertTrue(reader.goTo(chapters.last().location)) }
        await("other page") { reader.browsingWhileListening?.value == true }
        capture("browse")
        composeRule.onNodeWithTag("reader-tts-stop").performClick()
        await("visible position takes over") {
            book.display.value.state.playbackState == TtsPlaybackState.Stopped &&
                runBlocking { loadLocalReaderV5Position(context, source) }?.position?.presentation?.currentHref == "text/chapter-0002.xhtml"
        }
        assertNull(runtime.current.value)
        assertEquals("text/chapter-0002.xhtml", (reader.currentLocation.value as ReflowReaderLocation).resourceKey)
        composeRule.onNodeWithTag("reader-tts-open").performClick()
        await("restarted here") { book.display.value.hasSpokenPosition && book.display.value.chapter == chapters.last().title }
        composeRule.onNodeWithTag("reader-tts-stop").performClick()
    }

    @OptIn(ExperimentalReadiumApi::class)
    @Test
    fun gesturesAndScrollingDoNotPauseAudio() = withReader(
        "Chapter 1: Speech\n" + (1..120).joinToString("\n\n") { "第 $it 段。Read aloud without interruption." }
    ) { scenario, reader, _ ->
        val book = checkNotNull(reader.speech)
        val original = reader.preferences.value
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var width = 0
        var height = 0
        scenario.onActivity {
            width = it.window.decorView.width
            height = it.window.decorView.height
            reader.playTts()
        }
        await("playing") { book.display.value.hasSpokenPosition }
        fun gesture(x: Float, y: Float, endY: Float = y, hold: Boolean = false) {
            val start = SystemClock.uptimeMillis()
            fun point(action: Int, at: Float) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, width * x, height * at, 0)
                try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            }
            point(MotionEvent.ACTION_DOWN, y)
            if (hold) SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 200)
            if (endY != y) repeat(12) {
                SystemClock.sleep(20)
                point(MotionEvent.ACTION_MOVE, y + (endY - y) * (it + 1) / 12)
            }
            point(MotionEvent.ACTION_UP, endY)
        }
        fun controlsVisible(): Boolean {
            var visible = false
            scenario.onActivity { visible = it.controlsVisibleForTesting }
            return visible
        }
        try {
            composeRule.waitForIdle()
            assertEquals("Controls should start hidden", false, controlsVisible())
            // Raw MotionEvents bypass Compose's test clock. Advance frames while
            // the reader dispatches the input to its LaunchedEffect collector.
            gesture(.5f, .4f)
            composeRule.waitUntil(20_000) { controlsVisible() }
            composeRule.onNodeWithTag("reader-tts-stop").assertIsDisplayed()
            gesture(.5f, .4f)
            composeRule.waitUntil(20_000) { !controlsVisible() }
            assertEquals(false, reader.browsingWhileListening?.value)
            composeRule.waitForIdle()
            var navigator: EpubNavigatorFragment? = null
            scenario.onActivity { navigator = it.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>().single() }
            val active = checkNotNull(navigator)
            gesture(.22f, .12f, hold = true)
            await("long press selects title") { runBlocking(Dispatchers.Main) { active.currentSelection() != null } }
            assertEquals(TtsPlaybackState.Playing, book.display.value.state.playbackState)
            assertEquals(false, reader.browsingWhileListening?.value)
            scenario.onActivity { active.clearSelection() }
            await("selection cleared") { runBlocking(Dispatchers.Main) { active.currentSelection() == null } }
            instrumentation.waitForIdleSync()
            gesture(.9f, .4f)
            composeRule.waitUntil(20_000) { reader.browsingWhileListening?.value == true }
            assertEquals(TtsPlaybackState.Playing, book.display.value.state.playbackState)
            scenario.onActivity {
                reader.stopTts()
                reader.updatePreferences(original.copy(epub = original.epub.copy(flow = ReaderReadingMode.ContinuousScroll)))
            }
            composeRule.waitForIdle()
            SystemClock.sleep(900)
            scenario.onActivity { reader.playTts() }
            await("scroll mode listening") { book.display.value.hasSpokenPosition }
            gesture(.5f, .75f, .25f)
            composeRule.waitUntil(20_000) { reader.browsingWhileListening?.value == true }
            val position = book.display.value.state.locator
            await("speech continued") { book.display.value.state.locator != position }
            assertEquals(TtsPlaybackState.Playing, book.display.value.state.playbackState)
        } finally {
            scenario.onActivity { reader.stopTts(); reader.updatePreferences(original) }
        }
    }

    @Test
    fun listeningConsoleUsesReaderThemesAndLargeType() = withReader { scenario, reader, _ ->
        val book = checkNotNull(reader.speech)
        val original = reader.preferences.value
        scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
        composeRule.onNodeWithTag("reader-tts-open").performClick()
        await("speech") { book.display.value.hasSpokenPosition }
        try {
            composeRule.onNodeWithTag("reader-progress").assertIsDisplayed()
            capture("listen")
            for ((theme, eink) in listOf(ReaderTheme.Day to false, ReaderTheme.Night to false,
                ReaderTheme.Black to false, ReaderTheme.Black to true)) {
                scenario.onActivity {
                    reader.updatePreferences(original.copy(appearance = original.appearance.copy(
                        theme = theme, themeMode = ReaderThemeMode.Manual, eInk = eink)))
                }
                composeRule.onNodeWithTag("reader-settings").assertIsDisplayed()
                composeRule.onNodeWithTag("reader-tts-stop").assertIsDisplayed()
                composeRule.onNodeWithTag("reader-progress").assertIsDisplayed()
                capture(if (eink) "ink" else theme.wireValue)
            }
            scenario.onActivity { reader.updatePreferences(original) }
            // ActivityScenario launches a new task and destroys the existing reader.
            // Keep the same controller and apply a local type scale without changing the phone.
            scenario.onActivity { activity ->
                activity.setContent {
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 1.6f),
                    ) {
                        com.ermao.library.features.reader.presentation.ReaderScreen(
                            title = book.title, controller = reader, opening = false, openError = null,
                            controlsVisible = true, onControlsVisibleChange = {}, onClose = {}, onNavigatorContainerReady = {},
                        )
                    }
                }
            }
            composeRule.onNodeWithTag("reader-progress").assertIsDisplayed()
            composeRule.onNodeWithTag("reader-tts-stop").assertIsDisplayed()
            capture("large")
        } finally {
            scenario.onActivity { reader.stopTts(); reader.updatePreferences(original) }
        }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("speechScreens") != "true") return
        composeRule.waitForIdle()
        val image = InstrumentationRegistry.getInstrumentation().captureStableWholeDisplay()
        try {
            File(context.cacheDir, "listen-$name.png").outputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { image.recycle() }
    }

    @Test
    fun stopDuringSetupRejectsLatePlayback() = withReader { scenario, reader, _ ->
        val book = checkNotNull(reader.speech)
        repeat(2) {
            scenario.onActivity {
                reader.playTts()
                reader.stopTts()
            }
            SystemClock.sleep(1000)
            assertEquals(TtsPlaybackState.Stopped, book.display.value.state.playbackState)
            assertNull(runtime.current.value)
        }
    }

    @Test
    fun miniPlayerControlsTheSameSessionAfterReaderExit() = withReader { scenario, reader, _ ->
        val book = checkNotNull(reader.speech)
        scenario.onActivity { reader.playTts() }
        await("playing before leaving reader") { book.display.value.hasSpokenPosition }
        scenario.close()
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { host ->
            host.onActivity { activity ->
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
                activity.setContent {
                    com.ermao.library.ui.theme.WarmPageTheme {
                        com.ermao.library.features.shell.SpeechMiniPlayer(book)
                    }
                }
            }
            composeRule.onNodeWithTag("audio.miniPlayer.playPause").performClick()
            await("mini pause") { book.display.value.state.playbackState == TtsPlaybackState.Paused }
            composeRule.onNodeWithTag("audio.miniPlayer.playPause").performClick()
            await("mini resume") { book.display.value.state.playbackState == TtsPlaybackState.Playing }
            composeRule.onNodeWithTag("audio.miniPlayer.more").performClick()
            composeRule.onNodeWithTag("audio.miniPlayer.stop").performClick()
            assertNull(runtime.current.value)
        }
    }

    @Test
    fun sustainedSpeechAfterLeavingReaderCommitsSuccessiveUtterances() = withReader(
        "Chapter 1: Speech\n" + (1..100).joinToString("\n\n") { "第 $it 段，用于验证离开阅读页之后的连续朗读。" },
    ) { scenario, reader, source ->
        val book = checkNotNull(reader.speech)
        scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
        composeRule.onNodeWithTag("reader-tts-open").performClick()
        await("first speech sentence") { book.display.value.hasSpokenPosition }
        android.util.Log.i("ReaderTtsTest", "speech_panel_ready")
        composeRule.onNodeWithTag("reader-progress").assertExists()
        val first = book.display.value.state.locator
        await("playback advanced with controls shown") { book.display.value.state.locator != first }
        scenario.close()
        android.util.Log.i("ReaderTtsTest", "speech_background_started")
        val started = SystemClock.elapsedRealtime()
        var previous = book.display.value.state.locator
        var changes = 0
        while (SystemClock.elapsedRealtime() - started < 20_000) {
            SystemClock.sleep(250)
            assertEquals(TtsPlaybackState.Playing, book.display.value.state.playbackState)
            val saved = runBlocking { loadLocalReaderV5Position(context, source) }?.position?.locator
            if (saved != previous && saved == book.display.value.state.locator) {
                previous = saved
                changes++
            }
        }
        assertTrue("Expected multiple persisted sentence changes after Reader exit", changes > 1)
        runBlocking { withContext(Dispatchers.Main) { book.stop() } }
        assertNull(runtime.current.value)
    }

    @Test
    fun systemControlsAndBackgroundProgressSurviveReaderExit() = withReader { scenario, reader, source ->
        val book = checkNotNull(reader.speech)
        scenario.onActivity { reader.playTts(); reader.playTts() }
        await("startup") { book.display.value.state.playbackState == TtsPlaybackState.Playing || book.display.value.state.failure != null }
        assertEquals(TtsPlaybackState.Playing, book.display.value.state.playbackState)
        val controller = androidx.media3.session.MediaController.Builder(context,
            androidx.media3.session.SessionToken(context,
                android.content.ComponentName(context, com.ermao.library.features.audio.infrastructure.AndroidAudioPlaybackService::class.java)))
            .setApplicationLooper(android.os.Looper.getMainLooper()).buildAsync().get()
        try {
            scenario.onActivity { controller.pause() }
            await("system pause") { book.display.value.state.playbackState == TtsPlaybackState.Paused }
            scenario.onActivity { controller.play() }
            await("system play") { book.display.value.state.playbackState == TtsPlaybackState.Playing }
            scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(TtsPlaybackState.Playing, book.display.value.state.playbackState)
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.close()
            val before = book.display.value.state.locator
            await("background position advanced after exit") {
                val state = book.display.value.state
                state.locator != before && state.locator == runBlocking { loadLocalReaderV5Position(context, source) }?.position?.locator
            }
            assertEquals(book, runtime.current.value)
            runBlocking { withContext(Dispatchers.Main) { book.pause() } }
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { reopened ->
                reopened.keepReaderTestFixtureVisible()
                await("rebound same publication") {
                    var same = false
                    reopened.onActivity { same = it.controllerForTesting?.speech === book }
                    same
                }
                assertEquals(TtsPlaybackState.Paused, book.display.value.state.playbackState)
                reopened.onActivity { book.stop() }
            }
        } finally {
            runBlocking { withContext(Dispatchers.Main) { controller.release() } }
        }
    }

    @Test
    fun mediaNotificationReturnsToActiveSpeechAndFileRemovalEndsIt() = withReader(
        "Chapter 1: Long resource\n" + (1..3000).joinToString("\n\n") {
            "第 $it 段，朗读测试。A mixed language sentence in a single long resource."
        },
    ) { scenario, reader, source ->
        val book = checkNotNull(reader.speech)
        val pssBefore = android.os.Debug.getPss()
        val started = SystemClock.elapsedRealtime()
        scenario.onActivity { reader.playTts() }
        await("first speech locator") { book.display.value.hasSpokenPosition }
        val elapsed = SystemClock.elapsedRealtime() - started
        android.util.Log.i("ReaderTtsTest", "long_txt_first_locator_ms=$elapsed before_kib=$pssBefore after_kib=${android.os.Debug.getPss()}")
        val control = androidx.media3.session.MediaController.Builder(context,
            androidx.media3.session.SessionToken(context,
                android.content.ComponentName(context, com.ermao.library.features.audio.infrastructure.AndroidAudioPlaybackService::class.java)))
            .setApplicationLooper(android.os.Looper.getMainLooper()).buildAsync().get()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var returned: ReaderActivity? = null
        try {
            scenario.close()
            instrumentation.runOnMainSync { checkNotNull(control.sessionActivity).send() }
            await("media notification opened the speaking book") {
                var bound = false
                instrumentation.runOnMainSync {
                    returned = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ReaderActivity>().singleOrNull()
                    bound = returned?.controllerForTesting?.speech === book
                }
                bound
            }
            assertEquals(TtsPlaybackState.Playing, book.display.value.state.playbackState)
            instrumentation.runOnMainSync { book.pause() }
            runBlocking { store.delete(source.resourceId) }
            await("paused resource invalidated") { runtime.current.value == null }
            assertEquals("TTS_READ", book.display.value.state.failure?.code)
        } finally {
            instrumentation.runOnMainSync { returned?.finish(); control.release() }
        }
    }

    @Test
    fun readingAnotherBookKeepsSpeechUntilExplicitReplacement() = withReader { first, reader, _ ->
        val old = checkNotNull(reader.speech)
        first.onActivity { reader.playTts() }
        await("first playing") { old.display.value.state.playbackState == TtsPlaybackState.Playing }
        first.close()
        withReader { second, other, _ ->
            assertEquals(old, runtime.current.value)
            assertEquals(TtsPlaybackState.Playing, old.display.value.state.playbackState)
            assertEquals(0, decorationProbe(second).getInt("count"))
            second.onActivity { other.playTts() }
            await("replaced after preparation") { runtime.current.value === other.speech }
            assertEquals(TtsPlaybackState.Stopped, old.display.value.state.playbackState)
            second.onActivity { other.stopTts() }
        }
    }

    @Test
    fun browsingKeepsSpeechAndDurablePositionUntilStop() = withReader { scenario, reader, source ->
        val book = checkNotNull(reader.speech)
        scenario.onActivity { reader.playTts() }
        await("first spoken position") { book.display.value.hasSpokenPosition }
        val second = runBlocking { reader.loadTableOfContents() }.last()
        scenario.onActivity { assertTrue(reader.goTo(second.location)) }
        await("independent viewport") { reader.browsingWhileListening?.value == true }
        val anchor = book.display.value.state.locator
        await("speech advances while browsing") { book.display.value.state.locator != anchor }
        assertEquals(TtsPlaybackState.Playing, book.display.value.state.playbackState)
        assertEquals("text/chapter-0002.xhtml", (reader.currentLocation.value as ReflowReaderLocation).resourceKey)
        assertEquals("text/chapter-0001.xhtml", runBlocking { loadLocalReaderV5Position(context, source) }?.position?.presentation?.currentHref)
        scenario.onActivity { book.pause(); book.resume() }
        await("still browsing") { book.display.value.state.playbackState == TtsPlaybackState.Playing }
        assertTrue(reader.browsingWhileListening?.value == true)
        scenario.onActivity { reader.stopTts() }
    }

    @Test
    fun audioPreparationFailureKeepsSpeechThenSwitchesBothWays() = withReader { scenario, reader, _ ->
        val audio = (context.applicationContext as com.ermao.library.ErmaoLibraryApplication).audioPlaybackRuntime
        val book = checkNotNull(reader.speech)
        val wav = File.createTempFile("tts-switch-", ".wav", context.cacheDir)
        fun launch() = audio.launch(AndroidAudioLaunchIntent(
            namespace = AndroidAudioNamespace("tts-switch", "test", 1),
            bookId = "audio", resourceId = "audio-r", assetId = "voice",
            title = "Audio fixture", positionMillis = 0, autoplay = true,
            tracks = listOf(AndroidAudioTrack(assetId = "voice", title = "Voice",
                sourceUri = wav.toURI().toString(), mimeType = "audio/wav")),
        ))
        try {
            scenario.onActivity { reader.playTts() }
            await("speech before switch") { book.display.value.state.playbackState == TtsPlaybackState.Playing }
            scenario.onActivity { launch() }
            await("invalid audio failed") { audio.snapshot.value.phase == AndroidAudioPhase.Error }
            assertEquals(TtsPlaybackState.Playing, book.display.value.state.playbackState)
            writeSilentPcm(wav)
            scenario.onActivity { launch() }
            await("valid audio selected") { audio.snapshot.value.phase == AndroidAudioPhase.Playing }
            assertEquals(TtsPlaybackState.Stopped, book.display.value.state.playbackState)
            assertNull(runtime.current.value)
            scenario.onActivity { reader.playTts() }
            await("speech selected again") { book.display.value.state.playbackState == TtsPlaybackState.Playing }
            assertEquals(AndroidAudioPhase.Idle, audio.snapshot.value.phase)
        } finally {
            scenario.onActivity { reader.stopTts(); audio.stop() }
            wav.delete()
        }
    }

    @Test
    fun removedVoicesReturnToSystemDefaultWithoutChangingSpeed() {
        val settings = com.ermao.library.features.reader.infrastructure.AndroidReaderPreferencesStore(context, "test", "removed-voices")
        val original = settings.load()
        try {
            val expected = original.copy(speech = ReaderSpeechPreferences(speed = 1.25))
            for (id in listOf("aishell3:4", "ermao:warm")) {
                settings.save(expected.copy(speech = expected.speech.copy(voice = ReaderSpeechVoice(id, "zh-CN"))))
                assertEquals(expected, settings.load())
            }
            val device = expected.copy(speech = expected.speech.copy(voice = ReaderSpeechVoice("system-voice", "zh-CN")))
            settings.save(device)
            assertEquals(device, settings.load())
        } finally {
            settings.save(original)
        }
    }

    @Test
    fun settingsAdjustSpeedAndVoiceBeforePlaybackWithoutStartingMedia() = withReader { scenario, reader, _ ->
        val original = reader.preferences.value
        val page = reader.currentLocation.value
        scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
        composeRule.onNodeWithTag("reader-settings").performClick()
        composeRule.onNodeWithTag("reader-setting-sheet-speech").performScrollTo().performClick()
        composeRule.onNodeWithTag("reader-tts-faster").performScrollTo().performClick()
        composeRule.waitUntil(10_000) { reader.preferences.value.speech.speed > original.speech.speed }
        composeRule.onNodeWithTag("reader-tts-voice").performScrollTo()
        capture("settings")
        composeRule.onNodeWithTag("reader-tts-voice").performClick()
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodesWithTag("reader-tts-voice-1").fetchSemanticsNodes().isNotEmpty()
        }
        capture("voices")
        composeRule.onNodeWithTag("reader-tts-voice-1").performClick()
        composeRule.waitUntil(10_000) { reader.preferences.value.speech.voice != null }
        assertNull(runtime.current.value)
        assertNull(runtime.candidate)
        assertEquals(page, reader.currentLocation.value)
        composeRule.onNodeWithTag("reader-tts-voice").assertIsDisplayed()
        composeRule.onNodeWithTag("reader-action-close").performClick()
        composeRule.onNodeWithTag("reader-setting-control-reset").performScrollTo().performClick()
        composeRule.waitUntil(10_000) { reader.preferences.value.speech == ReaderSpeechPreferences() }
    }

    @Test
    fun missingVoiceAllowsRetryWithDefault() = withReader { scenario, reader, _ ->
        val speech = checkNotNull(reader.speech)
        val original = reader.preferences.value
        scenario.onActivity {
            reader.updatePreferences(original.copy(speech = ReaderSpeechPreferences(
                voice = ReaderSpeechVoice(UUID.randomUUID().toString(), "zh-CN"))))
            reader.playTts()
        }
        await("missing voice") { speech.display.value.state.failure?.code == "TTS_VOICE" }
        assertNull(runtime.current.value)
        scenario.onActivity {
            reader.updatePreferences(original)
            reader.playTts()
        }
        await("default voice") { speech.display.value.hasSpokenPosition }
        scenario.onActivity { reader.stopTts() }
    }

    @Test
    fun followsAcrossChaptersAndAppliesVoiceAndSpeed() = withReader(
        "Chapter 1: Start\n你好，Reader。\n\nChapter 2: Next\n" +
            (1..150).joinToString("\n\n") { "第 $it 段。Read aloud, one more sentence." },
    ) { scenario, reader, source ->
        val book = checkNotNull(reader.speech)
        scenario.onActivity { reader.playTts() }
        await("speech startup") { book.display.value.state.playbackState == TtsPlaybackState.Playing }
        val initial = reader.preferences.value
        try {
            val voice = runBlocking(Dispatchers.Main) { book.availableVoices() }
                .firstOrNull { !it.requiresNetwork && it.language.startsWith("zh") }
                ?.let { ReaderSpeechVoice(it.id, it.language) }
            val updated = initial.copy(speech = ReaderSpeechPreferences(1.25, voice))
            scenario.onActivity { reader.updatePreferences(updated) }
            assertEquals(updated, reader.preferences.value)
            await("automatic chapter follow") {
                (reader.currentLocation.value as? ReflowReaderLocation)?.resourceKey == "text/chapter-0002.xhtml" &&
                    runBlocking { loadLocalReaderV5Position(context, source) }?.position?.presentation?.currentHref == "text/chapter-0002.xhtml"
            }
            await("second chapter highlighted") { decorationProbe(scenario).getBoolean("visible") }
            scenario.onActivity { book.pause() }
            assertEquals(TtsPlaybackState.Paused, book.display.value.state.playbackState)
        } finally {
            scenario.onActivity { reader.updatePreferences(initial); book.stop() }
        }
    }

    @Test
    fun readerToolbarControlsStartPauseResumeAndStop() = withReader { scenario, reader, _ ->
        val state = checkNotNull(reader.speech?.display)
        scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
        composeRule.onNodeWithTag("reader-tts-open").performClick()
        await("toolbar play") { state.value.state.playbackState == TtsPlaybackState.Playing || state.value.state.failure != null }
        assertEquals(TtsPlaybackState.Playing, state.value.state.playbackState)
        scenario.onActivity { reader.speech?.pause() }
        assertEquals(TtsPlaybackState.Paused, state.value.state.playbackState)
        composeRule.onNodeWithTag("reader-tts-open").performClick()
        await("toolbar resume") { state.value.state.playbackState == TtsPlaybackState.Playing || state.value.state.failure != null }
        assertEquals(TtsPlaybackState.Playing, state.value.state.playbackState)
        composeRule.onNodeWithTag("reader-tts-stop").performClick()
        assertEquals(TtsPlaybackState.Stopped, state.value.state.playbackState)
    }

    @Test
    fun startBorrowsTheCurrentReaderChapterLocator() = withReader { scenario, reader, _ ->
        val destination = runBlocking { reader.loadTableOfContents() }.last()
        scenario.onActivity { assertTrue(reader.goTo(destination.location)) }
        await("second Reader chapter") {
            (reader.currentLocation.value as? com.ermao.library.shared.modules.reader.ReflowReaderLocation)
                ?.resourceKey == "text/chapter-0002.xhtml"
        }
        val state = checkNotNull(reader.speech?.display)
        scenario.onActivity { reader.playTts() }
        await("speech from current chapter") { state.value.state.playbackState == TtsPlaybackState.Playing || state.value.state.failure != null }
        assertEquals(TtsPlaybackState.Playing, state.value.state.playbackState)
        assertEquals("text/chapter-0002.xhtml", JSONObject(checkNotNull(state.value.state.locator).canonicalJson).getString("href"))
        scenario.onActivity { reader.stopTts() }
    }

    @OptIn(ExperimentalReadiumApi::class)
    @Test
    fun toolbarHighlightsAndPersistsTheSpokenParagraph() = withReader { scenario, reader, source ->
        runBlocking { reader.loadTableOfContents(); reader.flush() }
        assertEquals("Chapter presentation settles before speech", TtsPlaybackState.Idle,
            checkNotNull(reader.speech?.display).value.state.playbackState)
        val visual = reader.currentLocation.value
        assertNull(runBlocking { loadLocalReaderV5Position(context, source) })
        val state = checkNotNull(reader.speech?.display)
        scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)) }
        composeRule.onNodeWithTag("reader-tts-open").performClick()
        await("rendered speech paragraph highlight") {
            state.value.state.playbackState == TtsPlaybackState.Playing && decorationProbe(scenario).getBoolean("visible")
        }
        val probe = decorationProbe(scenario)
        assertEquals(1, probe.getInt("count"))
        val spokenSelector = JSONObject(checkNotNull(state.value.state.locator).canonicalJson)
            .getJSONObject("locations").getString("cssSelector")
        assertEquals(spokenSelector, probe.getString("selector"))
        scenario.onActivity { reader.speech?.pause() }
        await("paused highlight") { state.value.state.playbackState == TtsPlaybackState.Paused }
        assertTrue(decorationProbe(scenario).getBoolean("visible"))
        composeRule.onNodeWithTag("reader-tts-open").performClick()
        await("resumed highlight") { state.value.state.playbackState == TtsPlaybackState.Playing }
        scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(TtsPlaybackState.Playing, state.value.state.playbackState)
        scenario.moveToState(Lifecycle.State.RESUMED)
        await("highlight on return") { decorationProbe(scenario).getBoolean("visible") }
        composeRule.onNodeWithTag("reader-tts-stop").performClick()
        await("removed speech decoration") {
            val stopped = decorationProbe(scenario)
            stopped.getInt("count") == 0 && !stopped.getBoolean("visible")
        }
        assertEquals(TtsPlaybackState.Stopped, state.value.state.playbackState)
        assertEquals(visual, reader.currentLocation.value)
        val lastSpoken = checkNotNull(state.value.state.locator)
        val saved = checkNotNull(runBlocking { loadLocalReaderV5Position(context, source) })
        assertEquals(lastSpoken, saved.position.locator)
        assertNotNull(saved.position.presentation.chapter)
        runBlocking { reader.flush() }
        assertEquals(saved, runBlocking { loadLocalReaderV5Position(context, source) })
    }

    @OptIn(ExperimentalReadiumApi::class)
    private fun decorationProbe(scenario: ActivityScenario<ReaderActivity>): JSONObject {
        var native: EpubNavigatorFragment? = null
        scenario.onActivity { native = it.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>().single() }
        val result = runBlocking { withContext(Dispatchers.Main) {
            checkNotNull(native).evaluateJavascript("""
                (() => {
                  const items = readium.getDecorations('reader-tts').items;
                  const group = document.querySelector('[data-group="reader-tts"]');
                  const visible = group && [...group.querySelectorAll('[data-style] > *')].some(el => {
                    const r = el.getBoundingClientRect();
                    return r.width > 0 && r.height > 0 && r.right > 0 && r.bottom > 0 &&
                      r.left < innerWidth && r.top < innerHeight && getComputedStyle(el).backgroundColor !== 'rgba(0, 0, 0, 0)';
                  });
                  return {count: items.length, selector: items[0]?.decoration.locator.locations.cssSelector,
                    visible: Boolean(visible)};
                })()
            """.trimIndent())
        } }
        return JSONObject(checkNotNull(result))
    }

    @OptIn(ExperimentalReadiumApi::class)
    @Test
    fun speechStartsAtTheVisibleParagraphAfterTurningPagesWithinAChapter() = withReader(
        content = "Chapter 1: Visible start\n" + (1..120).joinToString("\n\n") {
            "Visible paragraph number $it. This paragraph belongs to the displayed page."
        },
    ) { scenario, reader, source ->
        repeat(3) {
            val before = reader.currentLocation.value
            scenario.onActivity { assertTrue(reader.goNext()) }
            await("visual next page") { reader.currentLocation.value != before }
            SystemClock.sleep(300)
        }
        var native: EpubNavigatorFragment? = null
        scenario.onActivity { native = it.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>().single() }
        val (visible, expected) = runBlocking { withContext(Dispatchers.Main) {
            val active = checkNotNull(native)
            val block = checkNotNull(active.firstVisibleElementLocator())
            val selector = checkNotNull(block.locations["cssSelector"] as? String)
            val quoted = active.evaluateJavascript("document.querySelector(${JSONObject.quote(selector)}).innerText")
            block to org.json.JSONArray("[$quoted]").getString(0)
        } }
        assertTrue("Must be away from chapter heading", expected.startsWith("Visible paragraph number"))
        val baseline = reader.currentLocation.value
        val saved = runBlocking { loadLocalReaderV5Position(context, source) }
        val state = checkNotNull(reader.speech?.display)
        scenario.onActivity { reader.playTts() }
        await("first utterance text") {
            state.value.state.failure != null || (state.value.state.playbackState == TtsPlaybackState.Playing &&
                state.value.state.locator?.canonicalJson?.let {
                    val emitted = JSONObject(it)
                    // The supplied visible-element anchor has no progression. Require a locator
                    // emitted by the content iterator, rather than accepting our own input echo.
                    emitted.getJSONObject("locations").has("progression") &&
                        emitted.optJSONObject("text")?.optString("highlight")?.isNotBlank() == true
                } == true)
        }
        scenario.onActivity { checkNotNull(reader.speech).pause() }
        val spoken = JSONObject(checkNotNull(state.value.state.locator).canonicalJson)
        assertNull(state.value.state.failure)
        assertEquals(visible.href.toString(), spoken.getString("href"))
        assertEquals("Spoken content must use the visible block, including repeated sentences",
            visible.locations["cssSelector"], spoken.getJSONObject("locations").getString("cssSelector"))
        assertTrue("First utterance must belong to visible paragraph: $spoken; expected=$expected",
            expected.contains(spoken.getJSONObject("text").getString("highlight")))
        assertEquals(baseline, reader.currentLocation.value)
        await("durable spoken locator") {
            runBlocking { loadLocalReaderV5Position(context, source) }?.position?.locator == state.value.state.locator
        }
        scenario.onActivity { reader.stopTts() }
    }

    private fun withReader(content: String? = null, block: (ActivityScenario<ReaderActivity>, ReaderScreenController, LocalReaderSource) -> Unit) = runBlocking {
        val id = "tts-reader-${UUID.randomUUID()}"
        val source: LocalReaderSource = ByteArrayInputStream(
            (content ?: ("Chapter 1: Speech\n" + "This is a long spoken paragraph for pause and resume testing. ".repeat(100) +
                "\n\nChapter 2: Current position\n" + "Speech must begin at the current Reader chapter. ".repeat(100))).toByteArray(),
        ).use { input ->
            store.publishLocalPublication(id, "Foreground TTS", input, sourceFormat = ReaderSourceFormat.Txt)
        }
        try {
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                var controller: ReaderScreenController? = null
                await("Reader ready") {
                    scenario.onActivity { controller = it.controllerForTesting }
                    controller?.currentLocation?.value != null && controller?.speech != null
                }
                val readyReader = checkNotNull(controller)
                var candidate: ReflowReaderLocation? = null
                var stableSince = SystemClock.elapsedRealtime()
                await("native Locator settles without creating progress before speech") {
                    assertEquals("Readiness must settle without starting TTS", TtsPlaybackState.Idle,
                        checkNotNull(readyReader.speech?.display).value.state.playbackState)
                    val native = readyReader.currentLocation.value as? ReflowReaderLocation
                    if (candidate != native) {
                        candidate = native
                        stableSince = SystemClock.elapsedRealtime()
                    }
                    native?.position != null && native.totalProgression != null &&
                        SystemClock.elapsedRealtime() - stableSince >= 300
                }
                assertNull(loadLocalReaderV5Position(context, source))
                block(scenario, readyReader, source)
            }
        } finally {
            withContext(Dispatchers.Main) {
                runtime.current.value?.takeIf { it.session.resourceId == id }?.stop()
                runtime.candidate?.takeIf { it.session.resourceId == id }?.stop()
            }
            deleteLocalReaderV5Position(context, source)
            store.delete(id)
        }
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        assertTrue(description, condition())
    }
}
