package com.ermao.library.showcase

import androidx.compose.runtime.Composable
import com.ermao.library.ui.theme.*

private val originalScheme = appColorScheme(SharedLightColors)

// Switching the provider's values keeps the same slot, including focus, scroll and selection.
@Composable
internal fun ShowcaseTheme(revised: Boolean, content: @Composable () -> Unit) {
    ProvideWarmPageTheme(
        colors = if (revised) AppLightColors else SharedLightColors,
        radii = if (revised) WarmPageRadiusTokens else SharedRadiusTokens,
        components = if (revised) WarmPageComponentMetricTokens else SharedComponentMetrics,
        type = if (revised) WarmPageTypographyTokens else SharedTypographyTokens,
        scheme = if (revised) AppLightColorScheme else originalScheme,
        materialType = if (revised) AppMaterialTypography else SharedMaterialTypography,
        content = content,
    )
}
