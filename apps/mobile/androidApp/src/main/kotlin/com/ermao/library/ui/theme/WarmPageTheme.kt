package com.ermao.library.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.core.graphics.toColorInt
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.shared.modules.reader.ReaderTheme

private val LightError = colorOf(GeneratedDesignTokens.App.Danger)
private val LightOnError = colorOf(GeneratedDesignTokens.App.OnDanger)
private val LightErrorContainer = colorOf(GeneratedDesignTokens.App.DangerContainer)
private val LightOnErrorContainer = colorOf(GeneratedDesignTokens.App.OnDangerContainer)
private val DarkError = colorOf("#FFB4AB")
private val DarkOnError = colorOf("#690005")
private val DarkErrorContainer = colorOf("#93000A")
private val DarkOnErrorContainer = colorOf("#FFDAD6")

internal fun appColorScheme(colors: WarmPageColors) = lightColorScheme(
    primary = colors.actionAccent,
    onPrimary = colors.onAction,
    primaryContainer = colors.accentSoft,
    onPrimaryContainer = colors.textPrimary,
    secondary = colors.brandAccent,
    onSecondary = colors.surface,
    background = colors.canvas,
    onBackground = colors.textPrimary,
    surface = colors.surface,
    onSurface = colors.textPrimary,
    surfaceVariant = colors.accentSoft,
    onSurfaceVariant = colors.textSecondary,
    outline = colors.divider,
    outlineVariant = colors.divider,
    inversePrimary = colors.brandAccent,
    secondaryContainer = colors.accentSoft,
    onSecondaryContainer = colors.textPrimary,
    tertiary = colors.brandAccent,
    onTertiary = colors.surface,
    tertiaryContainer = colors.accentSoft,
    onTertiaryContainer = colors.textPrimary,
    surfaceTint = colors.actionAccent,
    inverseSurface = colors.textPrimary,
    inverseOnSurface = colors.canvas,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    scrim = colors.textPrimary,
    surfaceBright = colors.surfaceRaised,
    surfaceDim = colors.canvas,
    surfaceContainerLowest = colors.surfaceRaised,
    surfaceContainerLow = colors.canvas,
    surfaceContainer = colors.surface,
    surfaceContainerHigh = colors.surface,
    surfaceContainerHighest = colors.surfaceRaised,
)

internal fun materialTypography(type: WarmPageTypography) = Typography(
    displayLarge = type.display,
    displayMedium = type.display,
    displaySmall = type.title,
    headlineLarge = type.title,
    headlineMedium = type.sectionTitle,
    headlineSmall = type.headline,
    titleLarge = type.sectionTitle,
    titleMedium = type.headline,
    titleSmall = type.label,
    bodyLarge = type.body,
    bodyMedium = type.callout,
    bodySmall = type.caption,
    labelLarge = type.button,
    labelMedium = type.label,
    labelSmall = type.caption,
)

internal val AppLightColorScheme = appColorScheme(AppLightColors)
internal val AppMaterialTypography = materialTypography(WarmPageTypographyTokens)
internal val SharedMaterialTypography = materialTypography(SharedTypographyTokens)

@Composable
fun WarmPageTheme(
    content: @Composable () -> Unit,
) = ProvideWarmPageTheme(content = content)

@Composable
internal fun ProvideWarmPageTheme(
    colors: WarmPageColors = AppLightColors,
    radii: WarmPageRadii = WarmPageRadiusTokens,
    components: WarmPageComponentMetrics = WarmPageComponentMetricTokens,
    type: WarmPageTypography = WarmPageTypographyTokens,
    scheme: ColorScheme = AppLightColorScheme,
    materialType: Typography = AppMaterialTypography,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalWarmPageColors provides colors,
        LocalWarmPageSpacing provides WarmPageSpacingTokens,
        LocalWarmPageRadii provides radii,
        LocalWarmPageMetrics provides WarmPageMetricTokens,
        LocalWarmPageComponentMetrics provides components,
        LocalWarmPageTypography provides type,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = materialType,
            content = content,
        )
    }
}

@Composable
fun WarmPageTheme(
    // Temporary source-compatible adapter for fixtures and tests; the app palette remains light-only.
    @Suppress("UNUSED_PARAMETER") darkTheme: Boolean,
    content: @Composable () -> Unit,
) = WarmPageTheme(content)

internal val LocalReaderEInk = compositionLocalOf { false }

@Composable
fun ReaderWarmPageTheme(
    effectiveTheme: ReaderTheme,
    eInk: Boolean,
    custom: com.ermao.library.shared.modules.reader.ReaderCustomTheme? = null,
    content: @Composable () -> Unit,
) {
    val usesNightPalette = !eInk && (effectiveTheme == ReaderTheme.Night || effectiveTheme == ReaderTheme.Black)
    val base = readerColors(effectiveTheme)
    val colors = when {
        eInk -> ReaderEInkColors
        custom == null -> base
        else -> {
            fun parse(hex: String, fallback: Color) = if (hex.isEmpty()) fallback else Color(hex.toColorInt())
            val panel = parse(custom.panel, base.surface)
            val text = parse(custom.panelText, base.textPrimary)
            val accent = parse(custom.accent, base.actionAccent)
            base.copy(
                canvas = parse(custom.background, base.canvas), surface = panel, surfaceRaised = panel, navigation = panel,
                textPrimary = text, textSecondary = lerp(panel, text, .75f), textTertiary = lerp(panel, text, .6f),
                divider = lerp(panel, text, .17f), actionAccent = accent, brandAccent = accent,
                accentSoft = lerp(panel, accent, .15f), onAction = if (accent.luminance() > .179f) Color.Black else Color.White,
            )
        }
    }
    val materialColors = readerMaterialColorScheme(colors, usesNightPalette)

    CompositionLocalProvider(LocalReaderEInk provides eInk) {
        ProvideWarmPageTheme(
            colors = colors,
            radii = SharedRadiusTokens,
            components = SharedComponentMetrics,
            type = SharedTypographyTokens,
            scheme = materialColors,
            materialType = SharedMaterialTypography,
            content = content,
        )
    }
}

private fun readerMaterialColorScheme(colors: WarmPageColors, dark: Boolean): ColorScheme {
    val inverseColors = if (dark) readerColors(ReaderTheme.Day) else readerColors(ReaderTheme.Night)
    val error = if (dark) DarkError else LightError
    val onError = if (dark) DarkOnError else LightOnError
    val errorContainer = if (dark) DarkErrorContainer else LightErrorContainer
    val onErrorContainer = if (dark) DarkOnErrorContainer else LightOnErrorContainer
    return if (dark) {
        darkColorScheme(
            primary = colors.actionAccent,
            onPrimary = colors.onAction,
            primaryContainer = colors.accentSoft,
            onPrimaryContainer = colors.textPrimary,
            inversePrimary = inverseColors.actionAccent,
            secondary = colors.brandAccent,
            onSecondary = colors.surface,
            secondaryContainer = colors.accentSoft,
            onSecondaryContainer = colors.textPrimary,
            tertiary = colors.brandAccent,
            onTertiary = colors.surface,
            tertiaryContainer = colors.accentSoft,
            onTertiaryContainer = colors.textPrimary,
            background = colors.canvas,
            onBackground = colors.textPrimary,
            surface = colors.surface,
            onSurface = colors.textPrimary,
            surfaceVariant = colors.accentSoft,
            onSurfaceVariant = colors.textSecondary,
            surfaceTint = colors.actionAccent,
            inverseSurface = inverseColors.surface,
            inverseOnSurface = inverseColors.textPrimary,
            error = error,
            onError = onError,
            errorContainer = errorContainer,
            onErrorContainer = onErrorContainer,
            outline = colors.divider,
            outlineVariant = colors.divider,
            scrim = inverseColors.canvas,
            surfaceBright = colors.surfaceRaised,
            surfaceDim = colors.canvas,
            surfaceContainer = colors.surface,
            surfaceContainerHigh = colors.surfaceRaised,
            surfaceContainerHighest = colors.surfaceRaised,
            surfaceContainerLow = colors.surface,
            surfaceContainerLowest = colors.canvas,
        )
    } else {
        lightColorScheme(
            primary = colors.actionAccent,
            onPrimary = colors.onAction,
            primaryContainer = colors.accentSoft,
            onPrimaryContainer = colors.textPrimary,
            inversePrimary = inverseColors.actionAccent,
            secondary = colors.brandAccent,
            onSecondary = colors.surface,
            secondaryContainer = colors.accentSoft,
            onSecondaryContainer = colors.textPrimary,
            tertiary = colors.brandAccent,
            onTertiary = colors.surface,
            tertiaryContainer = colors.accentSoft,
            onTertiaryContainer = colors.textPrimary,
            background = colors.canvas,
            onBackground = colors.textPrimary,
            surface = colors.surface,
            onSurface = colors.textPrimary,
            surfaceVariant = colors.accentSoft,
            onSurfaceVariant = colors.textSecondary,
            surfaceTint = colors.actionAccent,
            inverseSurface = inverseColors.surface,
            inverseOnSurface = inverseColors.textPrimary,
            error = error,
            onError = onError,
            errorContainer = errorContainer,
            onErrorContainer = onErrorContainer,
            outline = colors.divider,
            outlineVariant = colors.divider,
            scrim = inverseColors.canvas,
            surfaceBright = colors.surfaceRaised,
            surfaceDim = colors.canvas,
            surfaceContainer = colors.surface,
            surfaceContainerHigh = colors.surface,
            surfaceContainerHighest = colors.surfaceRaised,
            surfaceContainerLow = colors.canvas,
            surfaceContainerLowest = colors.surfaceRaised,
        )
    }
}

object WarmPageThemeValues {
    val colors: WarmPageColors
        @Composable
        @ReadOnlyComposable
        get() = LocalWarmPageColors.current

    val spacing: WarmPageSpacing
        @Composable
        @ReadOnlyComposable
        get() = LocalWarmPageSpacing.current

    val radii: WarmPageRadii
        @Composable
        @ReadOnlyComposable
        get() = LocalWarmPageRadii.current

    val metrics: WarmPageMetrics
        @Composable
        @ReadOnlyComposable
        get() = LocalWarmPageMetrics.current

    val components: WarmPageComponentMetrics
        @Composable
        @ReadOnlyComposable
        get() = LocalWarmPageComponentMetrics.current

    val typography: WarmPageTypography
        @Composable
        @ReadOnlyComposable
        get() = LocalWarmPageTypography.current
}
