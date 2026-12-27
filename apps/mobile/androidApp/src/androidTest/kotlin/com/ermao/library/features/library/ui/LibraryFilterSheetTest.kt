package com.ermao.library.features.library.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ermao.library.features.content.BookReadingFilterSheet
import com.ermao.library.features.content.ReadingFilterOptions
import com.ermao.library.ui.theme.WarmPageTheme
import com.ermao.library.ui.components.WARM_PAGE_ACTION_LEADING_ICON_TEST_TAG
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryFilterSheetTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun englishOverrideIsCapturedBeforeModalComposition() {
        compose.setContent {
            val baseContext = LocalContext.current
            val baseConfiguration = LocalConfiguration.current
            val deviceDensity = LocalDensity.current
            val configuration = remember(baseConfiguration) {
                Configuration(baseConfiguration).apply {
                    setLocale(Locale.forLanguageTag("en-US"))
                    fontScale = 1f
                }
            }
            val localizedContext = remember(baseContext, configuration) {
                baseContext.createConfigurationContext(configuration)
            }
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides configuration,
                LocalDensity provides Density(deviceDensity.density, configuration.fontScale),
            ) {
                WarmPageTheme(darkTheme = false) {
                    BookReadingFilterSheet(null, {}, {})
                }
            }
        }

        compose.onNodeWithText("Reading status").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNodeWithText("Clear all").assertDoesNotExist()
        compose.onNodeWithText("Changes take effect after you apply them.").assertDoesNotExist()
        compose.onNodeWithText("Apply").assertIsDisplayed()
        compose.onNodeWithTag(WARM_PAGE_ACTION_LEADING_ICON_TEST_TAG, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("阅读状态").assertDoesNotExist()
    }

    @Test
    fun applyRunsOnceAfterTheNativeCloseTransitionWithoutCancelling() {
        var applied = 0
        var cancelled = 0
        compose.setContent {
            WarmPageTheme {
                BookReadingFilterSheet(null, { applied++ }, { cancelled++ })
            }
        }
        compose.onNodeWithTag("library-filter-apply").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(1, applied)
            assertEquals(0, cancelled)
        }
    }

    @Test
    fun compactNormalTextPinsApplyWhileAllFilterOptionsRemainReachable() {
        compose.setContent {
            val deviceDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(
                    density = deviceDensity.density,
                    fontScale = 1f,
                ),
            ) {
                WarmPageTheme(darkTheme = false) {
                    Box(
                        modifier = Modifier
                            .width(411.dp)
                            .height(210.dp),
                    ) {
                        ReadingFilterOptions(null) {}
                    }
                }
            }
        }

        compose.onNodeWithTag("book-filter-all").assertIsDisplayed().assertIsSelected()
        val initialApplyTop = compose.onNodeWithTag("library-filter-apply")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
            .top

        compose.onNodeWithText("Downloaded").assertDoesNotExist()

        compose.onNodeWithTag("book-filter-Finished").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        val scrolledApplyTop = compose.onNodeWithTag("library-filter-apply")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
            .top
        assertEquals(
            "Applying filters must remain pinned while options scroll",
            initialApplyTop,
            scrolledApplyTop,
        )
    }

    @Test
    fun narrowLargeTextKeepsOneClickTargetPerControlAndCanReachTheFinalActions() {
        compose.setContent {
            val deviceDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(
                    density = deviceDensity.density,
                    fontScale = 2f,
                ),
            ) {
                WarmPageTheme(darkTheme = false) {
                    Box(
                        modifier = Modifier
                            .width(320.dp)
                            .height(360.dp),
                    ) {
                        ReadingFilterOptions(null) {}
                    }
                }
            }
        }

        compose.onNodeWithTag("book-filter-Finished").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithTag("library-filter-apply")
            .assertIsDisplayed()
    }
}
