package com.ermao.library.features.library.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ermao.library.ui.theme.WarmPageTheme
import com.ermao.library.R
import com.ermao.library.features.content.BookReadingFilterSheet
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryFilterSheetHeaderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun narrowLargeTextKeepsTitleReadableWithoutRemovedActions() {
        compose.setContent {
            val deviceDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(
                    density = deviceDensity.density,
                    fontScale = 2f,
                ),
            ) {
                WarmPageTheme(darkTheme = false) {
                    Box(Modifier.width(320.dp)) {
                        BookReadingFilterSheet(null, {}, {})
                    }
                }
            }
        }

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(context.getString(R.string.library_filter_reading)).assertIsDisplayed()
        compose.onNodeWithTag("book-filter-back").assertDoesNotExist()
        compose.onNodeWithTag("book-filter-close").assertIsDisplayed()
        compose.onNodeWithTag("library-filter-cancel").assertDoesNotExist()
        compose.onNodeWithTag("library-filter-clear").assertDoesNotExist()
    }
}
