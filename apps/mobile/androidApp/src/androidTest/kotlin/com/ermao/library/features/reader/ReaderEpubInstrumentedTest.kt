package com.ermao.library.features.reader

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.allViews
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.Lifecycle
import com.ermao.library.R
import com.ermao.library.features.reader.application.ReaderDirectory
import com.ermao.library.features.reader.application.ReaderSearchQuery
import com.ermao.library.features.reader.application.ReaderSearchPhase
import com.ermao.library.features.reader.infrastructure.ReadiumTextTools
import com.ermao.library.features.reader.infrastructure.AndroidReaderBookmarkStore
import com.ermao.library.features.reader.infrastructure.AndroidReaderPublicationStore
import com.ermao.library.features.reader.presentation.ReaderActivity
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderBookmarkSnapshot
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderCustomTheme
import com.ermao.library.shared.modules.reader.ReaderFontFamily
import com.ermao.library.shared.modules.reader.ReaderLocalFont
import com.ermao.library.shared.modules.reader.ReaderStyleLibrary
import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.ReaderJump
import com.ermao.library.shared.modules.reader.ReaderNavigationCompleted
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderAppearancePreferences
import com.ermao.library.shared.modules.reader.ReaderEpubPreferences
import com.ermao.library.shared.modules.reader.ReaderOpaqueLocator
import com.ermao.library.shared.modules.reader.ReaderPositionPresentation
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import com.ermao.library.shared.modules.reader.ReaderSpreadMode
import com.ermao.library.shared.modules.reader.ReaderTheme
import com.ermao.library.shared.modules.reader.ReaderTextAlignment
import com.ermao.library.shared.modules.reader.ReaderTextDesign
import com.ermao.library.shared.modules.reader.ReaderTypographyPreferences
import com.ermao.library.shared.modules.reader.LocalReaderSource
import com.ermao.library.shared.modules.reader.ReflowReaderLocation
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
    private val preferences = ReaderActivity.localReaderPreferences(context)
    private val initialPreferences = preferences.load()
    private val initialLayers = preferences.loadLayers() ?: "{}"

    @org.junit.Before
    fun resetFixturePreferences() {
        preferences.save(ReaderPreferences(), "{}")
    }

    private var published: LocalReaderSource? = null
    private val source: LocalReaderSource get() = published ?: publishRealEpub()

    private fun publishRealEpub(semantic: Boolean = false, illustrated: Boolean = false, noteParagraphs: Boolean = false) = runBlocking {
        instrumentation.context.assets.open("reader-v2.epub").use { input ->
            publicationStore.publishLocalEpub(
                resourceId = sourceId,
                displayTitle = "Reader v2 fixture",
                input = if (semantic) input.withReaderSemantics(illustrated, noteParagraphs) else input,
            )
        }.also { published = it }
    }

    @After
    fun removeReaderArtifacts() = runBlocking {
        preferences.save(initialPreferences, initialLayers)
        published?.let { deleteLocalReaderV5Position(context, it) }
        publicationStore.delete(sourceId)
    }

    private fun saveOriginalPosition() {
        val href = "OEBPS/chapter1.xhtml"
        val original = ReaderPositionReport(
            locator = ReaderOpaqueLocator.parse(
                """{"href":"$href","type":"application/xhtml+xml","locations":{"progression":0.0,"totalProgression":0.003044,"inkOffset":3214}}""",
            ),
            presentation = ReaderPositionPresentation(0.3044, 0.003044, href, null, null, null),
        )
        runBlocking { saveLocalReaderV5Position(context, source, original, capturedAtEpochMillis = 1L) }
    }

    @Test
    fun tappingControlsAndLeavingPreservesTheOriginalPositionAndCaptureTime() {
        saveOriginalPosition()
        fun saved() = runBlocking { loadLocalReaderV5Position(context, source) }
        val original = checkNotNull(saved())
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            assertTrue(runBlocking { checkNotNull(reader.textNavigation).awaitFirstPage() })
            waitUntilValue("settled SDK locator") { currentLocation(scenario).position != null }
            val bounds = android.graphics.Rect()
            scenario.onActivity { activity ->
                assertFalse(activity.controlsVisibleForTesting)
                assertTrue(checkNotNull(activity.navigatorOrNull()?.view).getGlobalVisibleRect(bounds))
            }
            val down = SystemClock.uptimeMillis()
            sendTouchEvent(MotionEvent.ACTION_DOWN, down, down, bounds.exactCenterX(), bounds.exactCenterY())
            sendTouchEvent(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), bounds.exactCenterX(), bounds.exactCenterY())
            waitUntil(scenario, "tap opened reader controls") { it.controlsVisibleForTesting }
            scenario.moveToState(Lifecycle.State.CREATED)
            runBlocking { reader.flush() }
            assertEquals(original, saved())
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitUntilValue("reader closed") { scenario.state == Lifecycle.State.DESTROYED }
        }
        assertEquals(original, saved())
    }

    @Test
    fun nativeSwipeAfterRestoreSavesTheNewPage() {
        saveOriginalPosition()
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            assertTrue(runBlocking { checkNotNull(reader.textNavigation).awaitFirstPage() })
            waitUntilValue("settled SDK locator") { currentLocation(scenario).position != null }
            val original = currentLocation(scenario)
            swipeNavigatorForward(scenario)
            waitUntilValue("swipe moved to a new page") {
                val current = currentLocation(scenario)
                current.resourceKey != original.resourceKey || current.progression != original.progression
            }
            waitUntilValue("swipe saved the new page") {
                val saved = runBlocking { loadLocalReaderV5Position(context, source) } ?: return@waitUntilValue false
                val current = currentLocation(scenario)
                val locator = org.json.JSONObject(saved.position.locator.canonicalJson)
                saved.capturedAtEpochMillis > 1L && locator.getString("href") == current.resourceKey &&
                    locator.getJSONObject("locations").optInt("position") == current.position
            }
        }
    }

    @Test
    fun importedFontAndPaperSurviveReopeningWithoutChangingTheSavedAnchor() {
        publishRealEpub(semantic = true)
        val href = "OEBPS/chapter1.xhtml"
        val saved = ReaderPositionReport(
            locator = ReaderOpaqueLocator.parse(
                """{"href":"$href","type":"application/xhtml+xml","locations":{"fragments":["start"],"cssSelector":"#start","progression":0.0},"text":{"highlight":"第一节"}}""",
            ),
            presentation = ReaderPositionPresentation(0.0, 0.0, href, null, null, null),
        )
        val assets = preferences.styleAssets
        val font = runBlocking { assets.save(java.io.File("/system/fonts/Roboto-Regular.ttf").readBytes()) }
        val paper = runBlocking {
            val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.WHITE)
            val out = java.io.ByteArrayOutputStream()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            assets.save(out.toByteArray())
        }
        val imported = ReaderStyleLibrary.saveFont(ReaderPreferences(), ReaderLocalFont(font, "本机字体"))
        val styled = ReaderStyleLibrary.saveTheme(ReaderStyleLibrary.selectFont(imported, font, false),
            ReaderCustomTheme("moon", "月夜", ReaderTheme.Night, "#19182b", "#eeeeff", "#54ccce", "none", paper))
        fun openAndVerify(first: Boolean, missing: Boolean) {
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                waitForReader(scenario)
                val reader = controller(scenario)
                assertTrue(runBlocking { checkNotNull(reader.textNavigation).awaitFirstPage() })
                assertNotNull(reader.styleAssets)
                if (first) scenario.onActivity { reader.updatePreferences(styled) }
                assertEquals(font, reader.preferences.value.epub.personal.chineseFont)
                assertEquals("moon", reader.preferences.value.epub.personal.night)
                var rendering = ""
                waitUntilValue("imported type and paper first=$first missing=$missing", { rendering }) {
                    rendering = evaluateJavascript(scenario, """
                        (() => {
                          const p = document.getElementById('plain'), ref = document.getElementById('ref');
                          if (!p || !ref) return '';
                          const found = [...document.fonts].some(f => f.family.includes('Shuku File $font') && f.status === 'loaded');
                          return [found, getComputedStyle(p).fontFamily.includes('Shuku File $font'),
                            getComputedStyle(document.documentElement).backgroundColor === 'rgba(0, 0, 0, 0)',
                            getComputedStyle(ref).color].join('|');
                        })()
                    """.trimIndent()).orEmpty().trim('"')
                    rendering == "${!missing}|${!missing}|true|rgb(84, 204, 206)"
                }
                waitUntilValue("visible image behind text and footer", { rendering }) {
                    val frame = instrumentation.uiAutomation.takeScreenshot() ?: return@waitUntilValue false
                    try {
                        val sample = listOf(frame.height / 20, frame.height / 2, frame.height - (20 * context.resources.displayMetrics.density).toInt())
                        sample.all { y ->
                            // 24% white photo over the saved #19182b theme, allowing display rounding.
                            (1..9).count { x ->
                                val pixel = frame.getPixel(frame.width * x / 10, y)
                                android.graphics.Color.red(pixel) in 78..82 &&
                                    android.graphics.Color.green(pixel) in 77..81 &&
                                    android.graphics.Color.blue(pixel) in 92..96
                            } >= 4
                        }
                    } finally { frame.recycle() }
                }
                assertFalse(checkNotNull(reader.textNavigation).visit.value.recovery)
                runBlocking { withContext(Dispatchers.Main) { reader.flush() } }
            }
            assertEquals(saved.locator, runBlocking { loadLocalReaderV5Position(context, source) }?.position?.locator)
        }
        try {
            runBlocking { saveLocalReaderV5Position(context, source, saved, capturedAtEpochMillis = 1L) }
            openAndVerify(first = true, missing = false)
            openAndVerify(first = false, missing = false)
            runBlocking { assets.remove(font) }
            openAndVerify(first = false, missing = true)
        } finally {
            runBlocking { assets.remove(font); assets.remove(paper) }
        }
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
                val expected = "\"$foreground|$background\""
                val script = """
                    (() => {
                      const paragraph = document.querySelector('p');
                      return paragraph && getComputedStyle(paragraph).color + "|" +
                        getComputedStyle(document.documentElement).backgroundColor;
                    })()
                """.trimIndent()
                waitUntilValue("rendered E Ink = $enabled", {
                    "expected=$expected observed=" + evaluateJavascript(scenario, script) +
                        " theme=" + updated.appearance.themeMode
                }) { evaluateJavascript(scenario, script) == expected }
                assertEquals(updated, controller.preferences.value)
            }
        }
    }

    @Test
    fun autoReadScrollsPausesAndCrossesChaptersWithReadium() {
        publishRealEpub(semantic = true)
        preferences.save(ReaderPreferences(epub = ReaderEpubPreferences(flow = ReaderReadingMode.ContinuousScroll)))
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            val comfort = checkNotNull(reader.comfort)
            waitUntilValue("visible chapter") { renderedText(scenario).contains("春天") }
            fun offset() = evaluateJavascript(scenario, "document.scrollingElement.scrollTop").trim('"').toDoubleOrNull() ?: -1.0
            scenario.onActivity { comfort.speed(100f); comfort.start() }
            waitUntilValue("auto-scroll advances") { offset() > 15 }
            scenario.onActivity { comfort.pause() }
            waitUntilValue("paused in navigator") {
                evaluateJavascript(scenario, "document.__ermaoReaderScroll == null") == "true"
            }
            evaluateJavascript(scenario, """
                const root = document.scrollingElement;
                root.scrollTop = root.scrollHeight - innerHeight - 30; true
            """.trimIndent())
            scenario.onActivity { comfort.start() }
            waitUntilValue("next chapter") { renderedText(scenario).contains("第二章") }
            scenario.onActivity { comfort.stop() }
        }
    }

    @Test
    fun readerComfortSavesDeviceSettingsAndOpensIllustration() {
        publishRealEpub(semantic = true, illustrated = true)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            val comfort = checkNotNull(reader.comfort)
            waitUntilValue("illustration available", {
                evaluateJavascript(scenario, "Array.from(document.images, i => [i.outerHTML, i.complete, i.naturalWidth])")
            }) {
                evaluateJavascript(scenario, "document.getElementById('picture')?.naturalWidth === 1") == "true"
            }
            tapElement(scenario, "picture")
            waitUntilValue("image overlay") { comfort.state.value.image != null }
            scenario.onActivity {
                comfort.image(null)
                comfort.inputs.light(0.64f)
                reader.updatePreferences(ReaderPreferences(epub = ReaderEpubPreferences(fontSize = 23)))
            }
            waitUntil(scenario, "window brightness") { it.window.attributes.screenBrightness == 0.64f }
            assertEquals(23, preferences.load().epub.fontSize)
            assertEquals(23, reader.preferences.value.epub.fontSize)
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            assertEquals(23, reader.preferences.value.epub.fontSize)
            scenario.onActivity { reader.updatePreferences(ReaderPreferences()) }
            assertEquals(18, reader.preferences.value.epub.fontSize)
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
            runBlocking {
                activeController.flush()
                assertEquals(null, loadLocalReaderV5Position(context, source))
            }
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
    fun consultKeepsTheExactPositionUntilCommitAcrossLifecycle() {
        fun saved() = runBlocking { loadLocalReaderV5Position(context, source) }?.position
        fun onMain(block: suspend () -> Boolean) = runBlocking {
            assertTrue(withContext(Dispatchers.Main) { block() })
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            val navigation = checkNotNull(reader.textNavigation)
            val contents = runBlocking { reader.loadTableOfContents() }
            waitUntilValue("first chapter") { renderedText(scenario).contains("第一章") }
            onMain { reader.navigateTo(contents.last()) is ReaderNavigationCompleted }
            waitUntilValue("second chapter") { renderedText(scenario).contains("第二章") }
            runBlocking { reader.flush() }
            waitUntilValue("second chapter saved") { saved()?.presentation?.currentHref?.endsWith("chapter2.xhtml") == true }
            val origin = checkNotNull(saved()).locator
            onMain { navigation.consult(contents.first()) is ReaderNavigationCompleted }
            assertTrue(navigation.visit.value.consulting)
            waitUntilValue("consulting first chapter") { renderedText(scenario).contains("第一章") }
            runBlocking { reader.flush() }
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitForReader(scenario)
            assertEquals(origin, saved()?.locator)
            onMain { navigation.travel(ReaderJump.Restore) }
            waitUntilValue("returned to second chapter") { renderedText(scenario).contains("第二章") }
            assertFalse(navigation.visit.value.consulting)
            runBlocking { reader.flush() }
            assertEquals(origin, saved()?.locator)
            onMain { navigation.consult(contents.first()) is ReaderNavigationCompleted }
            waitUntilValue("first chapter before commit") { renderedText(scenario).contains("第一章") }
            onMain { navigation.continueHere() }
            runBlocking { reader.flush() }
            waitUntilValue("committed first chapter") { saved()?.presentation?.currentHref?.endsWith("chapter1.xhtml") == true }
            assertFalse(navigation.visit.value.consulting)
            onMain { !navigation.travel(ReaderJump.Restore) }
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            waitUntilValue("committed chapter restored") { renderedText(scenario).contains("第一章") }
            assertFalse(checkNotNull(controller(scenario).textNavigation).visit.value.consulting)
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
    fun hidesMissingAndMismatchedChaptersWithoutDeletingStoredBookmarks() {
        val store = AndroidReaderBookmarkStore(context, ReaderSyncNamespace("local-reader", "local-user", 0), sourceId)
        fun mark(id: String, href: String, presented: String = href) = ReaderBookmark(
            id,
            ReaderPositionReport(
                ReaderOpaqueLocator.parse("""{"href":"$href","type":"application/xhtml+xml","locations":{"progression":0.0}}"""),
                ReaderPositionPresentation(0.0, 0.0, presented, null, null, null),
            ),
            id, "2026-12-01T10:00:00Z",
        )
        val first = "OEBPS/chapter1.xhtml"
        val saved = ReaderBookmarkSnapshot(listOf(
            mark("valid", first),
            mark("missing", "OEBPS/removed.xhtml"),
            mark("mismatch", first, "OEBPS/chapter2.xhtml"),
        ))
        try {
            assertTrue(store.save(saved))
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
                scenario.keepReaderTestFixtureVisible()
                waitForReader(scenario)
                val reader = controller(scenario)
                assertEquals(listOf("valid"), reader.bookmarks.value.map { it.id })
                scenario.onActivity { assertTrue(reader.renameBookmark("valid", "Renamed")) }
                assertEquals("Renamed", reader.bookmarks.value.single().label)
            }
            assertEquals(saved.bookmarks.map { it.id }.toSet(), store.load().bookmarks.map { it.id }.toSet())
        } finally {
            store.save(ReaderBookmarkSnapshot())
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
            val reader = controller(scenario)
            assertTrue(checkNotNull(reader.textNavigation).visit.value.recovery)
            reader.flush()
            assertEquals(removedResource, loadLocalReaderV5Position(context, source)?.position?.presentation?.currentHref)
        }
    }

    @Test
    fun missingAnchorInAnExistingChapterKeepsTheOriginalLocatorUntilConfirmation() {
        publishRealEpub(semantic = true)
        val href = "OEBPS/chapter1.xhtml"
        val saved = ReaderPositionReport(
            locator = ReaderOpaqueLocator.parse(
                """{"href":"$href","type":"application/xhtml+xml","locations":{"fragments":["removed"],"cssSelector":"#removed","progression":0.5},"text":{"highlight":"已经移走的段落"}}""",
            ),
            presentation = ReaderPositionPresentation(50.0, 0.5, href, null, null, null),
        )
        runBlocking { saveLocalReaderV5Position(context, source, saved, capturedAtEpochMillis = 1L) }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            val navigation = checkNotNull(reader.textNavigation)
            waitUntilValue("visible chapter and missing anchor") { navigation.visit.value.recovery }
            assertTrue(navigation.visit.value.context.orEmpty().contains("已经移走的段落"))
            runBlocking {
                withContext(Dispatchers.Main) { reader.flush() }
                assertEquals(saved.locator, loadLocalReaderV5Position(context, source)?.position?.locator)
            }
        }
    }

    @Test
    fun semanticAnchorsAndFootnotesStayInThePublicationAndReturnToTheExactPage() {
        publishRealEpub(semantic = true)
        saveOriginalPosition()
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            scenario.onActivity { reader.updatePreferences(ReaderPreferences()) }
            val navigation = checkNotNull(reader.textNavigation)
            val contents = runBlocking { reader.loadTableOfContents() }
            val children = contents.first().children
            assertEquals(listOf("第一节", "第二节"), children.map { it.title })
            assertEquals(setOf(ReaderDirectory.Pages, ReaderDirectory.Illustrations,
                ReaderDirectory.Tables, ReaderDirectory.Audio, ReaderDirectory.Video), navigation.directories.keys)
            assertEquals("24", navigation.directories.getValue(ReaderDirectory.Pages).single().entry.title)
            fun <T> main(block: suspend () -> T) = runBlocking { withContext(Dispatchers.Main) { block() } }
            fun saved() = runBlocking { loadLocalReaderV5Position(context, source) }?.position
            waitUntilValue("footnote reference") { evaluateJavascript(scenario, "!!document.getElementById('ref')") == "true" }
            assertTrue(runBlocking { navigation.awaitFirstPage() })
            waitUntilValue("settled SDK locator") { currentLocation(scenario).position != null }
            val origin = currentLocation(scenario)
            main { reader.flush() }
            val recorded = checkNotNull(saved()).locator
            tapElement(scenario, "ref")
            waitUntilValue("note popup", { currentLocation(scenario).toString() }) { navigation.footnote.value != null }
            val note = checkNotNull(navigation.footnote.value)
            assertTrue(note.text.contains("注释内容"))
            assertTrue(note.href.endsWith("chapter2.xhtml#n1"))
            assertEquals("参见第二节", note.links.single().title)
            assertTrue(note.links.single().href, note.links.single().href.endsWith("chapter1.xhtml#part"))
            scenario.onActivity { navigation.closeFootnote() }
            assertEquals(origin, currentLocation(scenario))
            main { reader.flush() }
            assertEquals(recorded, saved()?.locator)
            tapElement(scenario, "ref")
            waitUntilValue("reopened note") { navigation.footnote.value != null }
            assertTrue(main { navigation.followFootnote(note.links.single().href) })
            assertTrue(navigation.visit.value.consulting)
            waitUntilValue("same chapter anchor") { (currentLocation(scenario).progression ?: 0.0) > 0.4 }
            main { reader.flush() }
            assertEquals(recorded, saved()?.locator)
            assertTrue(main { navigation.travel(ReaderJump.Restore) })
            waitUntilValue("returned to reference") { currentLocation(scenario).progression == origin.progression }
            assertTrue(main { reader.navigateTo(children.last()) } is ReaderNavigationCompleted)
            waitUntilValue("nested chapter", { reader.currentNavigationEntryId?.value.orEmpty() }) {
                (currentLocation(scenario).progression ?: 0.0) > 0.4 && reader.currentNavigationEntryId?.value == children.last().id
            }
            val part = checkNotNull(currentLocation(scenario).progression)
            assertTrue(main { navigation.consult(contents.first()) } is ReaderNavigationCompleted)
            waitUntilValue("start of the same resource") { currentLocation(scenario).progression == 0.0 }
            assertTrue(main { navigation.travel(ReaderJump.Restore) })
            waitUntilValue("returned to second section", { "expected=$part actual=${currentLocation(scenario)} selected=${reader.currentNavigationEntryId?.value}" }) {
                abs((currentLocation(scenario).progression ?: 0.0) - part) < 0.001 && reader.currentNavigationEntryId?.value == children.last().id
            }
            assertTrue(main { navigation.consult(children.first()) } is ReaderNavigationCompleted)
            assertTrue(main { navigation.followFootnote(note.href) })
            waitUntilValue("footnote in original") { currentLocation(scenario).resourceKey.orEmpty().endsWith("chapter2.xhtml") }
            assertTrue(main { navigation.travel(ReaderJump.Restore) })
            waitUntilValue("returned across resources") {
                currentLocation(scenario).resourceKey.orEmpty().endsWith("chapter1.xhtml") &&
                    abs((currentLocation(scenario).progression ?: 0.0) - part) < 0.001
            }
            assertTrue(main { reader.navigateTo(contents.first()) } is ReaderNavigationCompleted)
            waitUntilValue("first jump") { currentLocation(scenario).progression == 0.0 }
            assertTrue(!navigation.visit.value.consulting)
            // Rapid TOC jumps expose a short-lived undo action without entering preview mode.
            val quickReturn = runBlocking {
                val action = async(start = CoroutineStart.UNDISPATCHED) { navigation.quickReturns.first() }
                assertTrue(withContext(Dispatchers.Main) { reader.navigateTo(children.last()) } is ReaderNavigationCompleted)
                withTimeout(TEST_TIMEOUT_MILLIS) { action.await() }
            }
            assertTrue(!navigation.visit.value.consulting)
            val beforeReturn = currentLocation(scenario)
            assertTrue(abs(checkNotNull(beforeReturn.progression) - part) < 0.001)
            assertTrue(main { quickReturn() })
            assertTrue(!navigation.visit.value.consulting)
            waitUntilValue("before rapid jumps") {
                abs((currentLocation(scenario).progression ?: 0.0) - part) < 0.001
            }
            main { reader.flush() }
            assertEquals(beforeReturn, currentLocation(scenario))
            val returned = org.json.JSONObject(checkNotNull(saved()).locator.canonicalJson)
            assertEquals(part, returned.getJSONObject("locations").getDouble("progression"), 0.001)
        }
    }

    @Test
    fun longPressMarkAndTapOpensTheAnnotation() {
        publishRealEpub(semantic = true)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            val tools = checkNotNull(reader.textTools)
            assertTrue(runBlocking { checkNotNull(reader.textNavigation).awaitFirstPage() })
            waitUntilValue("settled SDK locator") { currentLocation(scenario).position != null }
            tapElement(scenario, "lead", character = "春", longPress = true)
            waitUntilValue("selected word") { evaluateJavascript(scenario, """String(getSelection()).includes("春")""") == "true" }
            pressReaderButton(R.string.reader_notes_mark)
            waitUntilValue("saved mark") { tools.notes.value.book.notes.size == 1 }
            assertTrue(tools.notes.value.book.notes.single().value.quote.contains("春"))
            // The last style belongs to the account and can come from another book.
            pressReaderButton(R.string.reader_notes_highlight)
            waitUntilValue("rendered highlight") {
                evaluateJavascript(scenario, """!!document.querySelector('[data-group="reader-notes"] div[class*=r2-highlight]')""") == "true"
            }
            pressReaderButton(R.string.reader_notes_done)
            waitUntilValue("closed mark choices") { readerButton(R.string.reader_notes_done) == null }
            tapElement(scenario, "lead", character = "春")
            waitUntilValue("click annotation") { readerButton(R.string.reader_notes_edit) != null }
        }
    }

    @Test
    fun crossChapterSearchShowsTheMatchedParagraphAndRestoresTheOrigin() {
        publishRealEpub(semantic = true)
        fun <T> main(block: suspend () -> T) = runBlocking { withContext(Dispatchers.Main) { block() } }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            val navigation = checkNotNull(reader.textNavigation)
            val tools = checkNotNull(reader.textTools)
            assertTrue(runBlocking { navigation.awaitFirstPage() })
            val second = runBlocking { reader.loadTableOfContents() }.last()
            assertTrue(main { reader.navigateTo(second) } is ReaderNavigationCompleted)
            main { tools.search(ReaderSearchQuery("第40行"), true) }
            waitUntilValue("book results") { tools.search.value.phase == ReaderSearchPhase.Complete }
            assertEquals(1, tools.search.value.hits.size)
            assertTrue(main { tools.previewResult(0) })
            waitUntilValue("matched paragraph in the viewport") {
                evaluateJavascript(scenario, """
                    (() => {
                      const match = [...document.querySelectorAll("p")].find(p => p.textContent.includes("第40行"));
                      return !!match && [...match.getClientRects()].some(r =>
                        r.right > 0 && r.left < innerWidth && r.bottom > 0 && r.top < innerHeight);
                    })()
                """.trimIndent()) == "true"
            }
            assertTrue(main { navigation.travel(ReaderJump.Restore) })
            waitUntilValue("original chapter") { renderedText(scenario).contains("第二章") }
        }
    }

    @Test
    fun viewingNoteDoesNotDropOtherNotesInSameChapter() {
        publishRealEpub(semantic = true, noteParagraphs = true)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            val tools = reader.textTools as ReadiumTextTools
            val navigation = checkNotNull(reader.textNavigation)
            assertTrue(runBlocking { navigation.awaitFirstPage() })
            val notes = listOf("start", "short", "middle", "end").mapIndexed { index, id ->
                saveSelectedMark(scenario, tools, id, highlight = index == 3)
            }
            fun state() = evaluateJavascript(scenario, """
                (() => {
                  const group = readium.getDecorations('reader-notes');
                  const boxes = [...document.querySelectorAll('[data-group="reader-notes"] [data-writing-mode]')];
                  return group.items.length === 4 && boxes.length === 4 &&
                    boxes.every(box => box.isConnected && box.getBoundingClientRect().width > 0) &&
                    boxes.filter(box => getComputedStyle(box).backgroundImage.includes('radial-gradient')).length === 3 &&
                    boxes.some(box => getComputedStyle(box).backgroundColor.startsWith('rgba(66, 143, 228,')) &&
                    new Set(group.items.map(item => item.decoration.id)).size === 4 ||
                    [group.items.map(item => [item.decoration.id, item.range.toString()]),
                     boxes.map(box => [box.className, box.getBoundingClientRect().width, getComputedStyle(box).backgroundImage])];
                })()
            """.trimIndent())
            val saved = tools.notes.value.book.notes
            assertEquals(4, saved.size)
            waitUntilValue("all four annotations before viewing", diagnostic = ::state) { state() == "true" }
            tapElement(scenario, "note-short", character = "短")
            pressReaderButton(R.string.reader_notes_go)
            fun focusing() = evaluateJavascript(scenario, "!!document.querySelector('[data-group=\"reader-focus\"] [data-writing-mode]')")
            waitUntilValue("temporary focus") { focusing() == "true" }
            assertEquals("true", evaluateJavascript(scenario, "readium.getDecorations('reader-focus').items[0].range.toString() === '短句。'"))
            assertEquals("true", state())
            waitUntilValue("temporary focus removed") { focusing() == "false" }
            assertEquals("true", state())
            assertTrue(runBlocking { withContext(Dispatchers.Main) { navigation.travel(ReaderJump.Restore) } })
            waitUntilValue("return to original position") { !navigation.visit.value.consulting && state() == "true" }
            // Model a detached box while the SDK still owns all four ranges.
            fun detach(index: Int) {
                assertEquals("true", evaluateJavascript(scenario, """
                    (() => {
                      const box = readium.getDecorations('reader-notes').items[$index].container;
                      box.remove();
                      return !box.isConnected;
                    })()
                """.trimIndent()))
            }
            detach(0)
            scenario.onActivity { assertTrue(tools.previewNote(notes[2])) }
            waitUntilValue("restore missing box on next visit", diagnostic = ::state) {
                focusing() == "true" && state() == "true"
            }
            detach(1)
            waitUntilValue("restore during focus", diagnostic = ::state) {
                focusing() == "true" && state() == "true"
            }
            waitUntilValue("all boxes remain when focus ends", diagnostic = ::state) {
                focusing() == "false" && state() == "true"
            }
            assertEquals(saved, tools.notes.value.book.notes)
            scenario.onActivity { assertTrue(tools.remove(listOf(saved.first().id))) }
            waitUntilValue("only the deleted note disappears") {
                evaluateJavascript(scenario, """
                    (() => {
                      const items = readium.getDecorations('reader-notes').items;
                      return items.length === 3 && items.every(item => item.container.isConnected &&
                        item.decoration.id !== '${saved.first().id}') &&
                        document.querySelectorAll('[data-group="reader-notes"] [data-writing-mode]').length === 3;
                    })()
                """.trimIndent()) == "true"
            }
        }
    }

    @Test
    fun crossParagraphWaveFollowsSelectedTextOnly() {
        publishRealEpub(semantic = true, noteParagraphs = true)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            val tools = reader.textTools as ReadiumTextTools
            assertTrue(runBlocking { checkNotNull(reader.textNavigation).awaitFirstPage() })
            val note = saveSelectedMark(scenario, tools, "start", "end")
            assertEquals("第一行。短句。又一行文字。最后一行。", note.quote)
            fun bounds(group: String = "reader-notes") = evaluateJavascript(scenario, """
                (() => {
                  const items = readium.getDecorations('$group').items;
                  if (items.length !== 1) return false;
                  if ('$group' === 'reader-notes' && !items[0].clickableElements.every(el =>
                      getComputedStyle(el).backgroundImage.includes('radial-gradient'))) return false;
                  const marks = items[0].clickableElements
                    .map(el => el.getBoundingClientRect()).sort((a,b) => a.top - b.top);
                  const text = ['start','short','middle','end'].map((id,i) => {
                    const node = document.getElementById('note-' + id).firstChild;
                    const r = document.createRange();
                    r.setStart(node, i === 0 ? 2 : 0);
                    r.setEnd(node, node.length - (i === 3 ? 2 : 0));
                    return r.getBoundingClientRect();
                  });
                  const same = marks.length === text.length && text.every((line,i) => line.width > 0 &&
                    ['left','top','right'].every(edge => Math.abs(line[edge] - marks[i][edge]) < 2));
                  return same || [text,marks].map(rows => rows.map(r => [r.left,r.right]));
                })()
            """.trimIndent())
            waitUntilValue("wave matches text", diagnostic = { bounds() }) { bounds() == "true" }
            val preferences = reader.preferences.value
            scenario.onActivity { reader.updatePreferences(preferences.copy(epub = preferences.epub.copy(fontSize = 23))) }
            waitUntilValue("wave after reflow", diagnostic = { bounds() }) {
                evaluateJavascript(scenario, "Math.abs(parseFloat(getComputedStyle(document.getElementById('note-short')).fontSize) - 23) < 0.6") == "true" &&
                    bounds() == "true"
            }
            scenario.onActivity { assertTrue(tools.previewNote(note)) }
            waitUntilValue("focus and wave follow the same text", diagnostic = { bounds("reader-focus") }) {
                bounds("reader-focus") == "true" && bounds() == "true"
            }
            assertEquals(1, tools.notes.value.book.notes.size)
        }
    }

    private fun saveSelectedMark(
        scenario: ActivityScenario<ReaderActivity>,
        tools: ReadiumTextTools,
        first: String,
        last: String = first,
        highlight: Boolean = false,
    ): ReaderAnnotation {
        val select = """
            (() => {
              const a = document.getElementById('note-$first')?.firstChild;
              const b = document.getElementById('note-$last')?.firstChild;
              if (!a || !b) return false;
              const r = document.createRange();
              r.setStart(a, a === b ? 0 : 2);
              r.setEnd(b, b.length - (a === b ? 0 : 2));
              document.getSelection().removeAllRanges();
              document.getSelection().addRange(r);
              return true;
            })()
        """.trimIndent()
        waitUntilValue("select $first to $last") { evaluateJavascript(scenario, select) == "true" }
        val draft = runBlocking { withContext(Dispatchers.Main) { checkNotNull(tools.selectedExcerpt()) } }
        evaluateJavascript(scenario, "document.getSelection().removeAllRanges()")
        val mark = draft.edited("blue", if (highlight) "highlight" else "wavy", "", "", System.currentTimeMillis())
        scenario.onActivity { assertTrue(tools.save(UUID.randomUUID().toString(), mark)) }
        return mark
    }

    @Test
    fun searchConsultationAndAnnotationLifecycleUseIndependentLayers() {
        publishRealEpub(semantic = true)
        saveOriginalPosition()
        val noteId = UUID.randomUUID().toString()
        fun <T> main(block: suspend () -> T) = runBlocking { withContext(Dispatchers.Main) { block() } }
        fun saved() = runBlocking { loadLocalReaderV5Position(context, source) }?.position?.locator
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            val tools = reader.textTools as ReadiumTextTools
            val navigation = checkNotNull(reader.textNavigation)
            assertTrue(runBlocking { navigation.awaitFirstPage() })
            runBlocking { reader.loadTableOfContents() }
            waitUntilValue("settled SDK locator") { currentLocation(scenario).position != null }
            main { reader.flush() }
            val origin = saved()
            assertNotNull(origin)
            main {
                tools.search(ReaderSearchQuery("山路"), false)
                tools.search(ReaderSearchQuery("短笛", chapterOnly = true), true)
            }
            waitUntilValue("chapter results") { tools.search.value.phase != ReaderSearchPhase.Searching }
            assertEquals(ReaderSearchPhase.Complete, tools.search.value.phase)
            assertTrue(tools.search.value.hits.isEmpty())
            main { tools.search(ReaderSearchQuery("短笛"), true) }
            waitUntilValue("book results") { tools.search.value.phase != ReaderSearchPhase.Searching }
            assertEquals(36, tools.search.value.hits.size)
            assertEquals("第二节", tools.search.value.hits.first().chapter)
            assertTrue(main { tools.previewResult(0) })
            waitUntilValue("jump to first result") { (currentLocation(scenario).progression ?: 0.0) > 0.4 }
            assertTrue(navigation.visit.value.consulting)
            main { reader.flush() }
            assertEquals(origin, saved())
            assertTrue(main { tools.previewResult(30) })
            val restored = main { navigation.travel(ReaderJump.Restore) }
            assertTrue("expected=$origin, actual=${currentLocation(scenario)}, visit=${navigation.visit.value}", restored)
            waitUntilValue("exact return") { currentLocation(scenario).progression == 0.0 }
            assertEquals(null, tools.search.value.selected)
            assertEquals("短笛", tools.notes.value.book.history.first())
            val selection = evaluateJavascript(scenario, """
                (() => {
                  const node = document.getElementById("lead").firstChild;
                  const range = document.createRange();
                  range.setStart(node, node.data.indexOf("春天")); range.setEnd(node, node.data.indexOf("，"));
                  const selection = document.getSelection();
                  selection.removeAllRanges(); selection.addRange(range);
                  return selection.toString();
                })()
            """.trimIndent())
            assertTrue(selection, selection.contains("春天来了"))
            val draft = checkNotNull(main { tools.selectedExcerpt() })
            assertEquals("春天来了", draft.quote)
            assertTrue(draft.anchor.locatorJson.contains("#lead"))
            evaluateJavascript(scenario, "document.getSelection().removeAllRanges()")
            val note = draft.edited("blue", "wavy", "春日", "自然，春天", System.currentTimeMillis())
            assertTrue(main { tools.save(noteId, note) })
            waitUntilValue("rendered wave") { evaluateJavascript(scenario, "!!document.querySelector('.ermao-wavy')") == "true" }
            main { tools.search(ReaderSearchQuery("春天"), true); tools.showResults(true) }
            waitUntilValue("second search") { tools.search.value.phase == ReaderSearchPhase.Complete }
            assertTrue(main { tools.previewResult(0) })
            assertTrue(evaluateJavascript(scenario, "!!document.querySelector('.ermao-wavy')") == "true")
            assertTrue(main { navigation.travel(ReaderJump.Restore) })
            main { tools.prepareBookmark { reader.toggleCurrentBookmark() } }
            waitUntilValue("quoted bookmark") { reader.bookmarks.value.isNotEmpty() }
            val mark = reader.bookmarks.value.single()
            assertFalse(tools.bookmarkQuote(mark.position.locator.canonicalJson).isNullOrEmpty())
            assertTrue(main { reader.renameBookmark(mark.id, "重读") })
            assertEquals("重读", reader.bookmarks.value.single().label)
            val prefs = reader.preferences.value
            val enlarged = prefs.copy(epub = prefs.epub.copy(fontSize = 25, fontFamily = ReaderFontFamily.Songti))
            scenario.onActivity { reader.updatePreferences(enlarged) }
            fun waveGeometry() = evaluateJavascript(scenario, """
                (() => {
                  const paragraph = document.getElementById("lead");
                  const wave = document.querySelector(".ermao-wavy");
                  if (!paragraph || !wave) return [!!paragraph, !!wave, document.title];
                  const font = parseFloat(getComputedStyle(paragraph).fontSize);
                  const text = paragraph.firstChild;
                  const from = text.data.indexOf("春");
                  const range = document.createRange();
                  range.setStart(text, from); range.setEnd(text, from + 4);
                  const mark = wave.getBoundingClientRect(), word = range.getBoundingClientRect();
                  return Math.abs(font - 25) < 0.6 && word.width > 0 && Math.abs(mark.left - word.left) < 3 &&
                    Math.abs(mark.top - word.top) < 3 && Math.abs(mark.width - word.width) < 3 || [font, mark.toJSON(), word.toJSON()];
                })()
            """.trimIndent())
            fun waveFollowsText() = waveGeometry() == "true"
            waitUntilValue("wave follows font change", diagnostic = ::waveGeometry, condition = ::waveFollowsText)
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            waitUntil(scenario, "landscape annotation") {
                it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && currentLocationOrNull(it) != null
            }
            waitUntilValue("wave follows rotation", diagnostic = ::waveGeometry, condition = ::waveFollowsText)
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            waitUntil(scenario, "portrait annotation") {
                it.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT && currentLocationOrNull(it) != null
            }
            waitUntilValue("wave returns with text", diagnostic = ::waveGeometry, condition = ::waveFollowsText)
        }
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            val tools = checkNotNull(reader.textTools)
            val note = tools.notes.value.book.notes.single()
            assertEquals(noteId, note.id)
            assertEquals(listOf("自然", "春天"), note.value.tags)
            assertEquals("重读", reader.bookmarks.value.single().label)
            waitUntilValue("reopened wave") { evaluateJavascript(scenario, "!!document.querySelector('.ermao-wavy')") == "true" }
            assertTrue(main { tools.save(noteId, note.value.copy(style = "strike")) })
            waitUntilValue("edited strike") { evaluateJavascript(scenario, "!!document.querySelector('.ermao-strike')") == "true" }
            assertTrue(main { tools.remove(listOf(noteId)) })
            waitUntilValue("deleted decoration") { evaluateJavascript(scenario, "!!document.querySelector('.ermao-strike')") == "false" }
        }
    }

    @Test
    fun semanticTypographyUsesTheRenderedDocumentAndCanBeReverted() {
        publishRealEpub(semantic = true)
        ActivityScenario.launch<ReaderActivity>(ReaderActivity.createIntent(context, source)).use { scenario ->
            scenario.keepReaderTestFixtureVisible()
            waitForReader(scenario)
            val reader = controller(scenario)
            waitUntilValue("typography sample") { evaluateJavascript(scenario, "!!document.getElementById('plain')") == "true" }
            val preferences = ReaderPreferences(epub = ReaderEpubPreferences(
                letterSpacing = -0.02,
                typography = ReaderTypographyPreferences(textAlign = ReaderTextAlignment.Center),
                design = ReaderTextDesign(wordSpacing = 0.25, ruby = false, ligatures = false),
            ))
            scenario.onActivity { reader.updatePreferences(preferences) }
            val style = """
                (() => {
                  const p = document.querySelector('#plain');
                  if (!p) return [];
                  const s = getComputedStyle(p);
                  return [
                    parseFloat(getComputedStyle(document.querySelector('#lead')).textIndent) === 0,
                    parseFloat(s.textIndent) > 0, parseFloat(s.letterSpacing) < 0, parseFloat(s.wordSpacing) > 0,
                    s.textAlign === 'center', s.fontVariantLigatures === 'none',
                    getComputedStyle(document.querySelector('rt')).display === 'none',
                    !document.getElementById('verse').hasAttribute('data-shuku-smart-paragraph'),
                    document.querySelector('#lead').textContent.startsWith('　　春天')
                  ];
                })()
            """.trimIndent()
            fun snapshot() = evaluateJavascript(scenario, style)
            waitUntilValue("negative tracking, spacing, alignment, indentation and ruby", ::snapshot) {
                snapshot() == "[true,true,true,true,true,true,true,true,true]"
            }
            scenario.onActivity {
                reader.updatePreferences(preferences.copy(epub = preferences.epub.copy(
                    typography = preferences.epub.typography.copy(preservePublisherStyles = true),
                )))
            }
            waitUntilValue("publisher style") {
                evaluateJavascript(scenario, "!document.querySelector('[data-shuku-smart-paragraph], .shuku-smart-no-indent, .shuku-smart-auto-indent')") == "true"
            }
            assertEquals(-0.02, reader.preferences.value.epub.letterSpacing, 0.0001)
            scenario.onActivity { reader.updatePreferences(preferences) }
            waitUntilValue("restored typography", ::snapshot) { snapshot() == "[true,true,true,true,true,true,true,true,true]" }
            scenario.onActivity { reader.updatePreferences(ReaderPreferences()) }
        }
    }

    // The selection toolbar has real views, the style sheet and editor have Compose children.
    private fun readerButton(id: Int): AccessibilityNodeInfo? {
        val automation = instrumentation.uiAutomation
        val info = automation.serviceInfo
        val windows = android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        if (info.flags and windows == 0) {
            info.flags = info.flags or windows
            automation.serviceInfo = info
        }
        val label = context.getString(id)
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.text?.toString() == label && node.isVisibleToUser) return node
            return (0 until node.childCount).firstNotNullOfOrNull { i -> node.getChild(i)?.let(::find) }
        }
        return automation.windows.asSequence()
            .mapNotNull { it.root }.filter { it.packageName?.toString() == context.packageName }
            .firstNotNullOfOrNull(::find)
    }

    private fun pressReaderButton(id: Int) {
        waitUntilValue(context.getString(id)) { readerButton(id) != null }
        val bounds = android.graphics.Rect()
        checkNotNull(readerButton(id)).getBoundsInScreen(bounds)
        val down = SystemClock.uptimeMillis()
        sendTouchEvent(MotionEvent.ACTION_DOWN, down, down, bounds.exactCenterX(), bounds.exactCenterY())
        sendTouchEvent(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), bounds.exactCenterX(), bounds.exactCenterY())
    }

    private fun tapElement(scenario: ActivityScenario<ReaderActivity>, id: String, character: String = "", longPress: Boolean = false) {
        val center = org.json.JSONArray(evaluateJavascript(scenario, """
            (() => {
              const node = document.getElementById('$id');
              const range = document.createRange();
              if ('$character') {
                  const start = node.firstChild.data.indexOf('$character');
                  range.setStart(node.firstChild, start);
                  range.setEnd(node.firstChild, start + 1);
              }
              const r = ('$character' ? range : node).getBoundingClientRect();
              return [(r.left + r.width / 2) / innerWidth, (r.top + r.height / 2) / innerHeight];
            })()
        """.trimIndent()))
        val xy = FloatArray(2)
        scenario.onActivity { activity ->
            val root = checkNotNull(activity.navigatorOrNull()?.view)
            val web = root.allViews.filterIsInstance<android.webkit.WebView>().first { it.getGlobalVisibleRect(android.graphics.Rect()) }
            val location = IntArray(2)
            web.getLocationOnScreen(location)
            xy[0] = location[0] + web.width * center.getDouble(0).toFloat()
            xy[1] = location[1] + web.height * center.getDouble(1).toFloat()
        }
        val down = SystemClock.uptimeMillis()
        sendTouchEvent(MotionEvent.ACTION_DOWN, down, down, xy[0], xy[1])
        if (longPress) SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout() + 180L)
        sendTouchEvent(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), xy[0], xy[1])
        instrumentation.waitForIdleSync()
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

    private fun waitUntilValue(label: String, diagnostic: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + TEST_TIMEOUT_MILLIS
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MILLIS)
        }
        throw AssertionError("Timed out waiting for $label ${diagnostic()}")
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
