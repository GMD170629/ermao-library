package com.ermao.library.features.reader.presentation

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ermao.library.R
import com.ermao.library.shared.modules.reader.ReaderPreferenceFields
import com.ermao.library.features.reader.infrastructure.AndroidReaderDeviceIdentity
import com.ermao.library.features.reader.infrastructure.androidSettingsLabel
import com.ermao.library.shared.modules.reader.ReaderSourceDevice
import com.ermao.library.ui.theme.WarmPageTheme
import com.ermao.library.visual.captureStableWholeDisplay
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderDeviceSheetInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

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
    fun formatsReportedModelsWithoutDeviceOverrides() {
        assertEquals("Google Pixel 8", androidSettingsLabel("google", "Google", "Pixel 8"))
        assertEquals("Samsung Galaxy Tab", androidSettingsLabel("samsung", "Samsung", "Samsung Galaxy Tab"))
        assertEquals("Acme AB-123", androidSettingsLabel("unknown", "Acme", "AB-123"))
        assertEquals("Android", androidSettingsLabel("", "unknown", "unknown"))
    }

    @Test
    fun englishSyncScopeKeepsCloseButtonAndDeviceVisibleOnNarrowScreens() {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(Locale.US) }
        val resources = context.createConfigurationContext(configuration).resources
        val device = "Windows · Chrome"
        val date = System.currentTimeMillis()
        compose.setContent {
            val density = LocalDensity.current
            val narrow = maxOf(density.density, resources.displayMetrics.widthPixels / 320f)
            CompositionLocalProvider(
                LocalResources provides resources, LocalConfiguration provides configuration,
                LocalDensity provides Density(narrow, 1.15f),
            ) {
                WarmPageTheme(darkTheme = true) {
                    ReaderDeviceSheet(
                        sources = { listOf(ReaderSourceDevice("pc", device, date)) },
                        apply = { _, _ -> false }, waiting = false, saveFailed = false, dismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText(device).assertIsDisplayed().performClick()
        val title = resources.getString(R.string.reader_device_selection)
        val heading = compose.onNodeWithText(title, useUnmergedTree = true)
        val results = mutableListOf<TextLayoutResult>()
        heading.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertTrue("$title was truncated", (0 until layout.lineCount).none { layout.isLineEllipsized(it) })
        val button = compose.onNodeWithTag("reader-device-selection-close").assertIsDisplayed()
        assertTrue(heading.fetchSemanticsNode().boundsInRoot.right <= button.fetchSemanticsNode().boundsInRoot.left)
        compose.onNodeWithText(resources.getString(R.string.reader_device_change)).assertIsDisplayed()
        val updated = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.US).format(Date(date))
        capture("sync-en")
        compose.onNode(
            hasText(resources.getString(R.string.reader_device_updated, updated)) and
                hasAnyAncestor(hasTestTag("reader-device-selection")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        button.performClick()
        compose.onNodeWithTag("reader-device-selection").assertDoesNotExist()
        compose.onNodeWithText(device).assertIsDisplayed()
    }

    @Test
    fun refreshChooseSwitchAndRetrySelectedSettings() {
        val visible = mutableStateOf(true)
        var refreshes = 0
        val attempts = mutableListOf<Pair<String, List<String>>>()
        val time = System.currentTimeMillis()
        val reported = AndroidReaderDeviceIdentity(context).settingsName()
        compose.setContent {
            WarmPageTheme(darkTheme = false) {
                if (visible.value) ReaderDeviceSheet(
                    sources = {
                        if (refreshes++ == 0) emptyList() else listOf(
                            ReaderSourceDevice("phone", reported, time),
                            ReaderSourceDevice("tablet", "iPad Air", time),
                            ReaderSourceDevice("pc", "Windows · Chrome", time - 3600000),
                        )
                    },
                    apply = { id, settings -> attempts.add(id to settings); attempts.size > 1 },
                    waiting = false, saveFailed = false, dismiss = { visible.value = false },
                )
            }
        }
        fun row(id: Int) = compose.onNodeWithText(context.getString(id))
        fun category(id: String) = ReaderPreferenceFields.deviceCategoryOptions.first { it.value == id }.let {
            compose.onNodeWithText(if (context.resources.configuration.locales[0].language == "zh") it.chinese else it.english)
        }
        row(R.string.reader_device_empty).assertIsDisplayed()
        capture("sync-empty")
        compose.onNodeWithContentDescription(context.getString(R.string.reader_device_refresh)).performClick()
        compose.onNodeWithText("iPad Air").assertIsDisplayed()
        compose.onNodeWithText(reported.substringBeforeLast(" · ")).assertIsDisplayed()
        capture("sync-source")
        compose.onNodeWithText("iPad Air").performClick()
        row(R.string.reader_device_apply).assertIsNotEnabled()
        compose.onNodeWithContentDescription(context.getString(R.string.reader_device_all)).performClick()
        category("status").assertIsOn()
        category("screen").assertIsOn()
        capture("sync-all")
        compose.onNodeWithTag("reader-device-selection-close").performClick()
        compose.onNodeWithText("iPad Air").assertIsDisplayed().performClick()
        category("status").assertIsOn()
        compose.onNodeWithContentDescription(context.getString(R.string.reader_device_none)).performClick()
        row(R.string.reader_device_apply).assertIsNotEnabled()
        category("text").performScrollTo().performClick()
        row(R.string.reader_device_change).performScrollTo().performClick()
        compose.onNodeWithText("Windows · Chrome").performClick()
        category("text").assertIsOn()
        capture("sync-choice")
        row(R.string.reader_device_apply).assertIsDisplayed().performClick()
        row(R.string.reader_device_failed).assertIsDisplayed()
        category("text").assertIsOn()
        row(R.string.reader_device_apply).performClick()
        row(R.string.reader_device_apply).assertDoesNotExist()
        assertEquals(List(2) { "pc" to listOf("text") }, attempts)
    }
}
