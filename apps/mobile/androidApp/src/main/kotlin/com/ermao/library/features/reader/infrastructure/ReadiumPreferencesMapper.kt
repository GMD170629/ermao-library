package com.ermao.library.features.reader.infrastructure

import android.content.res.Configuration
import android.content.res.Resources
import androidx.core.graphics.toColorInt
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.shared.modules.reader.ReaderFontFamily
import com.ermao.library.shared.modules.reader.ReaderPageMargin
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import com.ermao.library.shared.modules.reader.ReaderReadingProgression as SharedReaderReadingProgression
import com.ermao.library.shared.modules.reader.ReaderSpreadMode
import com.ermao.library.shared.modules.reader.ReaderTextAlignment
import com.ermao.library.shared.modules.reader.ReaderTheme
import com.ermao.library.shared.modules.reader.ReaderIllustrationFilter
import com.ermao.library.shared.modules.reader.ReaderStyleLibrary
import org.readium.r2.navigator.preferences.ImageFilter
import com.ermao.library.shared.modules.reader.ReaderWritingMode
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.preferences.Color
import org.readium.r2.navigator.preferences.ColumnCount
import org.readium.r2.navigator.preferences.FontFamily
import org.readium.r2.navigator.preferences.TextAlign
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.navigator.preferences.ReadingProgression

@OptIn(ExperimentalReadiumApi::class)
internal class ReadiumPreferencesMapper(private val resources: Resources) {
    fun toReadium(
        preferences: ReaderPreferences,
        supportsTextLayout: Boolean,
    ): EpubPreferences {
        val epub = preferences.epub
        val theme = if (supportsTextLayout) effectiveTheme(preferences)
            else preferences.appearance.resolvedTheme(systemDark)
        val design = if (supportsTextLayout) epub.design else null
        val custom = ReaderStyleLibrary.active(epub.personal, theme).takeIf { supportsTextLayout }
        val colors = if (preferences.appearance.eInk) {
            ThemeColors(GeneratedDesignTokens.Reader.EInk.Canvas, GeneratedDesignTokens.Reader.EInk.TextPrimary)
        } else custom?.let { ThemeColors(it.background, it.color) } ?: theme.colors
        return EpubPreferences(
            backgroundColor = if (supportsTextLayout && !preferences.appearance.eInk &&
                (ReaderStyleLibrary.texture(epub.personal, custom) != "none" || ReaderStyleLibrary.paperImage(epub.personal, custom).isNotEmpty())
            ) Color(android.graphics.Color.TRANSPARENT) else color(colors.background),
            columnCount = when (epub.spreadMode) {
                ReaderSpreadMode.Auto -> ColumnCount.AUTO
                ReaderSpreadMode.Single -> ColumnCount.ONE
                ReaderSpreadMode.Double -> ColumnCount.TWO
            },
            fontFamily = fontFamily(epub.fontFamily),
            fontSize = epub.fontSize / READIUM_CSS_ROOT_FONT_SIZE,
            fontWeight = epub.fontWeight / NORMAL_FONT_WEIGHT,
            hyphens = design?.hyphens,
            ligatures = design?.ligatures,
            wordSpacing = design?.wordSpacing,
            typeScale = design?.headingScale?.takeIf { it > 0 },
            imageFilter = if (theme == ReaderTheme.Night || theme == ReaderTheme.Black) when (design?.imageFilter) {
                ReaderIllustrationFilter.Darken -> ImageFilter.DARKEN
                ReaderIllustrationFilter.Invert -> ImageFilter.INVERT
                else -> null
            } else null,
            lineHeight = epub.lineHeight,
            letterSpacing = epub.letterSpacing.coerceAtLeast(0.0),
            pageMargins = if (design?.customMargins == true) 0.0 else when (epub.pageMargin) {
                ReaderPageMargin.Narrow -> 0.5
                ReaderPageMargin.Standard -> 1.0
                ReaderPageMargin.Wide -> 1.5
            },
            paragraphIndent = epub.typography.paragraphIndent,
            paragraphSpacing = epub.typography.paragraphSpacing,
            publisherStyles = epub.typography.preservePublisherStyles,
            readingProgression = if (supportsTextLayout) when (epub.readingProgression) {
                SharedReaderReadingProgression.LeftToRight -> ReadingProgression.LTR
                SharedReaderReadingProgression.RightToLeft -> ReadingProgression.RTL
            } else null,
            scroll = epub.flow == ReaderReadingMode.ContinuousScroll ||
                (supportsTextLayout && epub.writingMode == ReaderWritingMode.Vertical),
            textAlign = when (epub.typography.textAlign) {
                ReaderTextAlignment.PublisherDefault -> null
                ReaderTextAlignment.Start -> TextAlign.START
                ReaderTextAlignment.Center -> TextAlign.CENTER
                ReaderTextAlignment.Right -> TextAlign.RIGHT
                ReaderTextAlignment.Justify -> TextAlign.JUSTIFY
            },
            textColor = color(colors.foreground),
            theme = when (theme) {
                ReaderTheme.Warm -> Theme.SEPIA
                ReaderTheme.Night, ReaderTheme.Black -> Theme.DARK
                ReaderTheme.Day, ReaderTheme.Green -> Theme.LIGHT
            },
            verticalText = if (supportsTextLayout) epub.writingMode == ReaderWritingMode.Vertical else null,
        )
    }

    val systemDark: Boolean get() = resources.configuration.isNightMode

    fun effectiveTheme(preferences: ReaderPreferences): ReaderTheme =
        if (preferences.appearance.eInk) ReaderTheme.Day
        else ReaderStyleLibrary.theme(preferences, systemDark)

    fun speechHighlight(preferences: ReaderPreferences): Int {
        val accent = if (preferences.appearance.eInk) GeneratedDesignTokens.Reader.EInk.Accent
        else when (effectiveTheme(preferences)) {
            ReaderTheme.Day -> GeneratedDesignTokens.Reader.Day.Accent
            ReaderTheme.Warm -> GeneratedDesignTokens.Reader.Warm.Accent
            ReaderTheme.Green -> GeneratedDesignTokens.Reader.Green.Accent
            ReaderTheme.Night -> GeneratedDesignTokens.Reader.Night.Accent
            ReaderTheme.Black -> GeneratedDesignTokens.Reader.Black.Accent
        }
        return accent.toColorInt()
    }

    private fun fontFamily(value: ReaderFontFamily): FontFamily = FontFamily(
        when (value) {
            ReaderFontFamily.Pingfang -> "Shuku Sans"
            ReaderFontFamily.Songti -> "Shuku Songti"
            ReaderFontFamily.Kaiti -> "Shuku Kaiti"
        },
    )

    private fun color(value: String): Color = Color(value.toColorInt())

    private val ReaderTheme.colors: ThemeColors
        get() = when (this) {
            ReaderTheme.Day -> ThemeColors(
                GeneratedDesignTokens.Reader.Day.Canvas,
                GeneratedDesignTokens.Reader.Day.TextPrimary,
            )
            ReaderTheme.Warm -> ThemeColors(
                GeneratedDesignTokens.Reader.Warm.Canvas,
                GeneratedDesignTokens.Reader.Warm.TextPrimary,
            )
            ReaderTheme.Green -> ThemeColors(
                GeneratedDesignTokens.Reader.Green.Canvas,
                GeneratedDesignTokens.Reader.Green.TextPrimary,
            )
            ReaderTheme.Night -> ThemeColors(
                GeneratedDesignTokens.Reader.Night.Canvas,
                GeneratedDesignTokens.Reader.Night.TextPrimary,
            )
            ReaderTheme.Black -> ThemeColors(
                GeneratedDesignTokens.Reader.Black.Canvas,
                GeneratedDesignTokens.Reader.Black.TextPrimary,
            )
        }

    private data class ThemeColors(val background: String, val foreground: String)

    companion object {
        private const val READIUM_CSS_ROOT_FONT_SIZE = 16.0
        private const val NORMAL_FONT_WEIGHT = 400.0
    }
}

private val Configuration.isNightMode: Boolean
    get() = uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
