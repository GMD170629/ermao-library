package com.ermao.library.features.reader

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.Lifecycle
import com.ermao.library.features.reader.infrastructure.AndroidReaderPublicationStore
import com.ermao.library.features.reader.presentation.ReaderActivity
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderFontFamily
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderAppearancePreferences
import com.ermao.library.shared.modules.reader.ReaderEpubPreferences
import com.ermao.library.shared.modules.reader.ReaderOpaqueLocator
import com.ermao.library.shared.modules.reader.ReaderPositionPresentation
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import com.ermao.library.shared.modules.reader.ReaderSpreadMode
import com.ermao.library.shared.modules.reader.ReaderTheme
import com.ermao.library.shared.modules.reader.ReflowReaderLocation
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.shared.ExperimentalReadiumApi

@OptIn(ExperimentalReadiumApi::class)
@RunWith(AndroidJUnit4::class)
class ReaderEpubInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val sourceId = "instrumented-reader-${UUID.randomUUID()}"
    private val publicationStore = AndroidReaderPublicationStore(context)
    private lateinit var source: com.ermao.library.shared.modules.reader.LocalReaderSource

    @Before
    fun publishRealEpub() = runBlocking {
        source = instrumentation.context.assets.open("reader-v2.epub").use { input ->
            publicationStore.publishLocalEpub(
                resourceId = sourceId,
                displayTitle = "Reader v2 fixture",
                input = input,
            )
        }
    }

    @After
    fun removeReaderArtifacts() = runBlocking {
        if (this@ReaderEpubInstrumentedTest::source.isInitialized) {
            deleteLocalReaderV5Position(context, source)
        }
        publicationStore.delete(sourceId)
    }

    @Test
    fun allThreeBundledFontChoicesLoadInTheAndroidWebView() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)

            listOf(
                ReaderFontFamily.Pingfang to "Shuku Sans",
                ReaderFontFamily.Songti to "Shuku Songti",
                ReaderFontFamily.Kaiti to "Shuku Kaiti",
            ).forEach { (family, nativeFamily) ->
                scenario.onActivity { activity ->
                    val controller = checkNotNull(activity.controllerForTesting)
                    controller.updatePreferences(
                        controller.preferences.value.copy(
                            epub = controller.preferences.value.epub.copy(fontFamily = family),
                        ),
                    )
                }
                waitUntilValue("bundled font $nativeFamily") {
                    evaluateJavascript(
                        scenario,
                        """
                            (() => {
                              const paragraph = document.querySelector('p');
                              return paragraph &&
                                getComputedStyle(paragraph).fontFamily.includes('$nativeFamily') &&
                                [...document.fonts].some(font =>
                                  font.family.includes('$nativeFamily') && font.status === 'loaded'
                                );
                            })()
                        """.trimIndent(),
                    ) == "true"
                }
            }
        }
    }

    @Test
    fun opensRendersNavigatesAndAppliesPreferencesWithReadium() {
        // This fixture's active markup must remain inert on initial and managed-file opens.
        fun verifyActiveContentIsInert(scenario: ActivityScenario<ReaderActivity>) {
            val result = evaluateJavascript(
                scenario,
                """
                    (() => {
                      const link = [...document.querySelectorAll('a')].find(a => a.textContent.includes('危险链接'));
                      if (!link) return false;
                      link.click();
                      const clean = [document, parent.document].every(doc =>
                        ['epubScriptExecuted', 'epubHandlerExecuted', 'epubUrlExecuted', 'epubFrameExecuted']
                          .every(key => !doc.documentElement.dataset[key]));
                      // This WebView may expose no DOM storage; it must never contain the fixture's write.
                      const storage = localStorage === null || localStorage.getItem('epub-pwn') === null;
                      // Match authored fixture URLs, not Readium's injected local https://readium_assets CSS.
                      const nodes = [...document.querySelectorAll('iframe,[onload],[onclick],a[href^="javascript:"],img[src*="attacker.invalid"],link[href*="attacker.invalid"],meta[http-equiv="refresh"]')]
                        .map(node => node.outerHTML);
                      const requests = performance.getEntriesByType('resource').filter(entry =>
                        entry.name.includes('attacker.invalid') || entry.name.includes('/api/epub-pwn')).map(entry => entry.name);
                      const locationSafe = !location.href.includes('attacker.invalid');
                      const readable = document.body.innerText.includes('第二章');
                      return clean && storage && nodes.length === 0 && requests.length === 0 && locationSafe && readable
                        ? true : JSON.stringify({clean, storage, nodes, requests, locationSafe, readable});
                    })()
                """.trimIndent(),
            )
            assertEquals("Active fixture must be inert and readable", "true", result)
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            scenario.onActivity { activity -> assertFalse(activity.controlsVisibleForTesting) }
            val initial = currentLocation(scenario)
            assertNotNull(initial.resourceKey)
            assertTrue(renderedText(scenario).contains("第一章"))
            val tableOfContents = runBlocking { controller(scenario).loadTableOfContents() }

            scenario.onActivity { activity ->
                val controller = checkNotNull(activity.controllerForTesting)
                assertTrue(tableOfContents.isNotEmpty())
                val secondChapter = tableOfContents.last().location
                assertTrue(controller.goTo(secondChapter))
            }
            waitUntil(scenario, "second chapter location") {
                (it.controllerForTesting?.currentLocation?.value as? ReflowReaderLocation)
                    ?.resourceKey
                    ?.contains("chapter2.xhtml") == true
            }
            waitUntilValue("second chapter rendering") { renderedText(scenario).contains("第二章") }

            val previous = currentLocation(scenario)
            scenario.onActivity { activity ->
                assertTrue(checkNotNull(activity.controllerForTesting).goPrevious())
            }
            waitUntil(scenario, "previous navigation") { currentLocationOrNull(it) != previous }
            scenario.onActivity { activity ->
                checkNotNull(activity.controllerForTesting).updatePreferences(
                    ReaderPreferences(
                        appearance = ReaderAppearancePreferences(theme = ReaderTheme.Night),
                        epub = ReaderEpubPreferences(
                            fontSize = 25,
                            lineHeight = 1.6,
                            fontFamily = com.ermao.library.shared.modules.reader.ReaderFontFamily.Songti,
                        ),
                    ),
                )
            }
            waitUntil(scenario, "Readium preferences") { activity ->
                val navigator = activity.navigatorOrNull() ?: return@waitUntil false
                abs(navigator.settings.value.fontSize - (25.0 / 16.0)) < 0.01 &&
                    navigator.settings.value.theme == Theme.DARK &&
                    abs((navigator.settings.value.lineHeight ?: 0.0) - 1.6) < 0.01
            }
            try {
                waitUntilValue("computed WebView preferences") {
                    evaluateJavascript(
                        scenario,
                        """
                        (() => {
                          const viewport = document.querySelector('meta[name="viewport"]');
                          const paragraph = document.querySelector('p');
                          if (!viewport || !paragraph) return false;
                          const rootStyle = getComputedStyle(document.documentElement);
                          const paragraphStyle = getComputedStyle(paragraph);
                          const fontSize = Number.parseFloat(paragraphStyle.fontSize);
                          const lineHeight = Number.parseFloat(paragraphStyle.lineHeight);
                          return viewport.content.includes('width=device-width') &&
                            window.innerWidth < 600 &&
                            Math.abs(fontSize - 25) < 0.6 &&
                            Math.abs(lineHeight / fontSize - 1.6) < 0.05 &&
                            paragraphStyle.fontFamily.includes('Shuku Songti') &&
                            [...document.fonts].some(font => font.family.includes('Shuku Songti') && font.status === 'loaded') &&
                            paragraphStyle.color === 'rgb(226, 232, 240)' &&
                            rootStyle.backgroundColor === 'rgb(15, 23, 42)';
                        })()
                        """.trimIndent(),
                    ) == "true"
                }
            } catch (error: AssertionError) {
                val diagnostic = evaluateJavascript(
                    scenario,
                    """
                        (() => {
                          const viewport = document.querySelector('meta[name="viewport"]');
                          const paragraph = document.querySelector('p');
                          const rootStyle = getComputedStyle(document.documentElement);
                          const paragraphStyle = paragraph && getComputedStyle(paragraph);
                          return JSON.stringify({
                            viewport: viewport && viewport.content,
                            innerWidth: window.innerWidth,
                            fontSize: paragraphStyle && paragraphStyle.fontSize,
                            lineHeight: paragraphStyle && paragraphStyle.lineHeight,
                            fontFamily: paragraphStyle && paragraphStyle.fontFamily,
                            fonts: [...document.fonts].map(font => ({family: font.family, status: font.status})),
                            baseUri: document.baseURI,
                            fontFaces: [...document.styleSheets].flatMap(sheet => {
                              try { return [...sheet.cssRules].filter(rule => rule.type === CSSRule.FONT_FACE_RULE).map(rule => rule.cssText); }
                              catch (_) { return []; }
                            }),
                            fontResources: performance.getEntriesByType('resource')
                              .map(entry => entry.name)
                              .filter(name => name.includes('/fonts/')),
                            color: paragraphStyle && paragraphStyle.color,
                            backgroundColor: rootStyle.backgroundColor
                          });
                        })()
                    """.trimIndent(),
                )
                throw AssertionError("Computed WebView preferences did not settle: $diagnostic", error)
            }

            scenario.onActivity { activity ->
                val preferences = checkNotNull(activity.controllerForTesting).preferences.value
                assertEquals(1.6, preferences.epub.lineHeight, 0.01)
                val controller = checkNotNull(activity.controllerForTesting)
                assertTrue(controller.goTo(tableOfContents.last().location))
            }
            waitUntil(scenario, "security fixture chapter location") {
                currentLocationOrNull(it)?.resourceKey?.contains("chapter2.xhtml") == true
            }
            waitUntilValue("security fixture chapter rendering") {
                renderedText(scenario).contains("第二章")
            }
            verifyActiveContentIsInert(scenario)
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { reopened ->
            reopened.keepReaderTestFixtureVisible()
            waitForReader(reopened)
            val contents = runBlocking { controller(reopened).loadTableOfContents() }
            reopened.onActivity { activity ->
                assertTrue(checkNotNull(activity.controllerForTesting).goTo(contents.last().location))
            }
            waitUntilValue("reopened security fixture body") { renderedText(reopened).contains("第二章") }
            verifyActiveContentIsInert(reopened)
        }
    }

    @Test
    fun eInkOverridesBlackAndRestoresItWithoutReopening() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val controller = controller(scenario)
            val initial = controller.preferences.value
            val black = initial.copy(appearance = initial.appearance.copy(theme = ReaderTheme.Black))
            for (enabled in listOf(false, true, false)) {
                val updated = black.copy(appearance = black.appearance.copy(eInk = enabled))
                runBlocking {
                    withContext(Dispatchers.Main) {
                        assertEquals(com.ermao.library.shared.modules.reader.ReaderCommandCompleted, controller.applyPreferences(updated))
                    }
                }
                val background = if (enabled) "rgb(255, 255, 255)" else "rgb(0, 0, 0)"
                val foreground = if (enabled) "rgb(0, 0, 0)" else "rgb(248, 250, 252)"
                waitUntilValue("rendered E Ink = $enabled") {
                    evaluateJavascript(
                        scenario,
                        """
                        (() => {
                          const paragraph = document.querySelector('p');
                          return !!paragraph && getComputedStyle(paragraph).color === '$foreground' &&
                            getComputedStyle(document.documentElement).backgroundColor === '$background';
                        })()
                        """.trimIndent(),
                    ) == "true"
                }
                assertEquals(updated, controller.preferences.value)
            }
        }
    }

    @Test
    fun continuousScrollSupportsViewportTurnsAndPreservesThePagedSpreadPreference() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            scenario.onActivity { activity ->
                val controller = checkNotNull(activity.controllerForTesting)
                controller.updatePreferences(
                    controller.preferences.value.copy(
                        epub = controller.preferences.value.epub.copy(
                            flow = ReaderReadingMode.ContinuousScroll,
                            spreadMode = ReaderSpreadMode.Double,
                        ),
                    ),
                )
            }
            waitUntil(scenario, "continuous scroll preferences") { activity ->
                val controller = activity.controllerForTesting ?: return@waitUntil false
                activity.navigatorOrNull()?.settings?.value?.scroll == true &&
                    controller.preferences.value.epub.spreadMode == ReaderSpreadMode.Double
            }
            // Flow changes must not rewrite the stored paged-layout choice. Verify the
            // effective scrolling layout itself has no horizontal page overflow.
            assertEquals(
                "true",
                evaluateJavascript(
                    scenario,
                    "document.documentElement.scrollWidth <= document.documentElement.clientWidth + 1",
                ),
            )
            evaluateJavascript(
                scenario,
                "document.body.style.minHeight = '400vh'; document.scrollingElement.scrollTop = 0; true",
            )

            scenario.onActivity { activity ->
                assertTrue(checkNotNull(activity.controllerForTesting).goNext())
            }
            waitUntilValue("continuous scroll forward viewport turn") {
                evaluateJavascript(scenario, "document.scrollingElement.scrollTop").trim('"').toDoubleOrNull()
                    ?.let { it > 1.0 } == true
            }
            val advanced = evaluateJavascript(scenario, "document.scrollingElement.scrollTop")
                .trim('"')
                .toDouble()

            scenario.onActivity { activity ->
                assertTrue(checkNotNull(activity.controllerForTesting).goPrevious())
            }
            waitUntilValue("continuous scroll backward viewport turn") {
                evaluateJavascript(scenario, "document.scrollingElement.scrollTop").trim('"').toDoubleOrNull()
                    ?.let { it < advanced - 1.0 } == true
            }

            swipeNavigatorForward(scenario)
            waitUntil(scenario, "continuous scroll native swipe") {
                currentLocationOrNull(it)?.resourceKey?.contains("chapter2.xhtml") == true
            }
            evaluateJavascript(scenario, "document.body.style.minHeight = '400vh'; scrollTo(0, 0)")
            scenario.onActivity { assertTrue(checkNotNull(it.controllerForTesting).goPrevious()) }
            waitUntil(scenario, "previous chapter") {
                currentLocationOrNull(it)?.resourceKey?.contains("chapter1.xhtml") == true
            }
            waitUntilValue("previous chapter bottom") {
                evaluateJavascript(
                    scenario,
                    "scrollY > 0 && Math.abs(document.scrollingElement.scrollHeight - innerHeight - scrollY) <= 1",
                ) == "true"
            }
            // The first movement after crossing a chapter boundary belongs to the reader.
            evaluateJavascript(scenario, "scrollBy(0, -innerHeight); window.firstOffset = scrollY")
            SystemClock.sleep(500)
            assertEquals(
                "true",
                evaluateJavascript(scenario, "Math.abs(scrollY - window.firstOffset) <= 1"),
            )
            evaluateJavascript(scenario, "scrollTo(0, document.scrollingElement.scrollHeight)")
            scenario.onActivity { assertTrue(checkNotNull(it.controllerForTesting).goNext()) }
            waitUntil(scenario, "next chapter") {
                currentLocationOrNull(it)?.resourceKey?.contains("chapter2.xhtml") == true
            }
            assertEquals("true", evaluateJavascript(scenario, "scrollY <= 1"))
            assertEquals("true", evaluateJavascript(scenario, "scrollBy(0, innerHeight); scrollY > 1"))
            SystemClock.sleep(500)
            assertEquals("true", evaluateJavascript(scenario, "scrollY > 1"))
        }
    }

    @Test
    fun loadsContentsOnceAndSeeksUsingWholePublicationProgress() {
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val activeController = controller(scenario)
            waitUntil(scenario, "EPUB contents prepared after first page") {
                activeController.tableOfContents.isNotEmpty()
            }
            val preparedContents = activeController.tableOfContents

            val firstContents = runBlocking { activeController.loadTableOfContents() }
            val cachedContents = runBlocking { activeController.loadTableOfContents() }
            assertTrue(firstContents.isNotEmpty())
            assertSame(preparedContents, firstContents)
            assertSame(firstContents, cachedContents)

            waitUntil(scenario, "initial whole-publication progression") {
                currentLocationOrNull(it)?.totalProgression != null
            }
            val initial = currentLocation(scenario)
            val initialTotal = checkNotNull(initial.totalProgression)
            val seekAccepted = AtomicBoolean(false)
            scenario.onActivity { activity ->
                seekAccepted.set(checkNotNull(activity.controllerForTesting).goToTotalProgression(0.8))
            }
            assertTrue(seekAccepted.get())
            waitUntil(scenario, "whole-publication seek") {
                val location = currentLocationOrNull(it)
                location?.resourceKey?.contains("chapter2.xhtml") == true &&
                    (location.totalProgression ?: -1.0) > initialTotal
            }
            waitUntilValue("whole-publication seek rendering") { renderedText(scenario).contains("第二章") }
            val moved = currentLocation(scenario)
            assertNotNull(moved.totalProgression)
            assertTrue(checkNotNull(moved.totalProgression) > initialTotal)
            runBlocking { activeController.flush() }
            val persisted = runBlocking { loadLocalReaderV5Position(context, source) }?.position?.presentation
            assertTrue(checkNotNull(persisted?.totalProgression) > initialTotal)
        }
    }

    @Test
    fun savesClosesAndRestoresTheExactReaderLocation() {
        val saved = ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val tableOfContents = runBlocking { controller(scenario).loadTableOfContents() }
            scenario.onActivity { activity ->
                val controller = checkNotNull(activity.controllerForTesting)
                assertTrue(controller.goTo(tableOfContents.last().location))
            }
            waitUntil(scenario, "saved chapter location") {
                currentLocationOrNull(it)?.let { location ->
                    location.resourceKey?.contains("chapter2.xhtml") == true &&
                        location.totalProgression != null
                } == true
            }
            waitUntilValue("saved chapter rendering") { renderedText(scenario).contains("第二章") }
            val locationBeforeLifecycleChanges = currentLocation(scenario)

            scenario.moveToState(Lifecycle.State.CREATED)
            waitUntilValue("background progress flush") {
                runBlocking { loadLocalReaderV5Position(context, source) }
                    ?.position
                    ?.presentation
                    ?.currentHref
                    ?.contains("chapter2.xhtml") == true
            }
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitForReader(scenario)
            assertEquals(locationBeforeLifecycleChanges.resourceKey, currentLocation(scenario).resourceKey)

            scenario.onActivity {
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            waitUntil(scenario, "landscape reader restoration") {
                it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                    currentLocationOrNull(it)?.resourceKey?.contains("chapter2.xhtml") == true
            }
            scenario.onActivity {
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            waitUntil(scenario, "portrait reader restoration") {
                it.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                    currentLocationOrNull(it)?.resourceKey?.contains("chapter2.xhtml") == true
            }

            val locationAfterLifecycleChanges = currentLocation(scenario)
            assertEquals(locationBeforeLifecycleChanges.resourceKey, locationAfterLifecycleChanges.resourceKey)
            assertTrue(
                abs(
                    (locationBeforeLifecycleChanges.totalProgression ?: 0.0) -
                        (locationAfterLifecycleChanges.totalProgression ?: 0.0),
                ) < MAX_LIFECYCLE_PROGRESSION_DRIFT,
            )
            runBlocking { controller(scenario).flush() }
            locationAfterLifecycleChanges
        }

        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { reopened ->
            reopened.keepReaderTestFixtureVisible()
            waitForReader(reopened)
            waitUntil(reopened, "restored chapter location") {
                currentLocationOrNull(it)?.resourceKey?.contains("chapter2.xhtml") == true
            }
            val restored = currentLocation(reopened)
            assertEquals(saved.resourceKey, restored.resourceKey)
            assertNotEquals(0.0, restored.totalProgression ?: 0.0, 0.0001)
            assertNotNull(restored.resourceKey)
        }
    }

    @Test
    fun ignoresSavedProgressWhenTheExactResourceNoLongerExists() = runBlocking {
        val removedResource = "legacy/removed-chapter.xhtml"
        saveLocalReaderV5Position(
            context = context,
            source = source,
            position = ReaderPositionReport(
                locator = ReaderOpaqueLocator.parse(
                    """{"href":"$removedResource","type":"application/xhtml+xml","locations":{"progression":0.5},"text":{"highlight":"这是第二章，用于验证下一页或目录跳转后的阅读器状态。"}}""",
                ),
                presentation = ReaderPositionPresentation(
                    displayPercent = 50.0,
                    totalProgression = 0.5,
                    currentHref = removedResource,
                    chapter = null,
                    page = null,
                    playback = null,
                ),
            ),
            capturedAtEpochMillis = 1L,
        )

        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            waitUntil(scenario, "reader default location") { currentLocationOrNull(it) != null }
            assertFalse(currentLocation(scenario).resourceKey.orEmpty().contains("chapter2.xhtml"))
        }
    }

    private fun waitForReader(scenario: ActivityScenario<ReaderActivity>) {
        waitUntil(scenario, "Reader and navigator") { activity ->
            activity.controllerForTesting != null && activity.navigatorOrNull()?.view != null
        }
    }

    private fun waitUntil(
        scenario: ActivityScenario<ReaderActivity>,
        label: String,
        condition: (ReaderActivity) -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + TEST_TIMEOUT_MILLIS
        val diagnostic = AtomicReference("activity unavailable")
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            val matched = AtomicReference(false)
            scenario.onActivity { activity ->
                matched.set(condition(activity))
                val location = currentLocationOrNull(activity)
                diagnostic.set(
                    "orientation=${activity.resources.configuration.orientation}, " +
                        "resource=${location?.resourceKey}",
                )
            }
            if (matched.get()) return
            SystemClock.sleep(POLL_MILLIS)
        }
        throw AssertionError("Timed out waiting for $label; ${diagnostic.get()}")
    }

    private fun waitUntilValue(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + TEST_TIMEOUT_MILLIS
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MILLIS)
        }
        throw AssertionError("Timed out waiting for $label")
    }

    private fun currentLocation(scenario: ActivityScenario<ReaderActivity>): ReflowReaderLocation =
        AtomicReference<ReflowReaderLocation>().also { result ->
            scenario.onActivity { result.set(checkNotNull(currentLocationOrNull(it))) }
        }.get()

    private fun currentLocationOrNull(activity: ReaderActivity): ReflowReaderLocation? =
        activity.controllerForTesting?.currentLocation?.value as? ReflowReaderLocation

    private fun controller(scenario: ActivityScenario<ReaderActivity>) =
        AtomicReference<com.ermao.library.features.reader.application.ReaderScreenController>().also { result ->
            scenario.onActivity { result.set(checkNotNull(it.controllerForTesting)) }
        }.get()

    private fun renderedText(scenario: ActivityScenario<ReaderActivity>): String =
        evaluateJavascript(scenario, "document.body ? document.body.innerText : ''")

    private fun evaluateJavascript(scenario: ActivityScenario<ReaderActivity>, script: String): String {
        val navigator = AtomicReference<EpubNavigatorFragment>().also { result ->
            scenario.onActivity { result.set(checkNotNull(it.navigatorOrNull())) }
        }.get()
        return runBlocking {
            withContext(Dispatchers.Main) { navigator.evaluateJavascript(script).orEmpty() }
        }
    }

    private fun swipeNavigatorForward(scenario: ActivityScenario<ReaderActivity>) {
        val coordinates = AtomicReference<FloatArray>()
        scenario.onActivity { activity ->
            val view = checkNotNull(activity.navigatorOrNull()?.view)
            check(view.width > 0 && view.height > 0)
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            coordinates.set(
                floatArrayOf(
                    location[0] + view.width * 0.8f,
                    location[0] + view.width * 0.2f,
                    location[1] + view.height * 0.5f,
                ),
            )
        }
        val (startX, endX, y) = coordinates.get().toList()
        val downTime = SystemClock.uptimeMillis()
        sendTouchEvent(MotionEvent.ACTION_DOWN, downTime, downTime, startX, y)
        repeat(8) { step ->
            SystemClock.sleep(16)
            val eventTime = SystemClock.uptimeMillis()
            val fraction = (step + 1) / 9f
            sendTouchEvent(
                MotionEvent.ACTION_MOVE,
                downTime,
                eventTime,
                startX + (endX - startX) * fraction,
                y,
            )
        }
        SystemClock.sleep(16)
        sendTouchEvent(MotionEvent.ACTION_UP, downTime, SystemClock.uptimeMillis(), endX, y)
        instrumentation.waitForIdleSync()
    }

    private fun sendTouchEvent(action: Int, downTime: Long, eventTime: Long, x: Float, y: Float) {
        MotionEvent.obtain(downTime, eventTime, action, x, y, 0).also { event ->
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.sendPointerSync(event)
            event.recycle()
        }
    }

    private fun ReaderActivity.navigatorOrNull(): EpubNavigatorFragment? =
        supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>().singleOrNull()

    private companion object {
        const val TEST_TIMEOUT_MILLIS = 20_000L
        const val POLL_MILLIS = 100L
        const val MAX_LIFECYCLE_PROGRESSION_DRIFT = 0.02
    }
}
