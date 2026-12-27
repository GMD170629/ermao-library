package com.ermao.library.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Test

class WarmPageTokensTest {
    @Test
    fun androidAppUsesTheApprovedLightPaletteWithoutChangingTheSharedPalette() {
        assertEquals(Color(0xFFFBFAF8), AppLightColors.canvas)
        assertEquals(Color(0xFF17191D), AppLightColors.textPrimary)
        assertEquals(Color(0xFFC5462D), AppLightColors.brandAccent)
        assertEquals(Color(0xFFC5462D), AppLightColors.actionAccent)
        assertEquals(Color(0xFFFEF3EF), AppLightColors.accentSoft)
        assertEquals(Color(0xFF686563), AppLightColors.textSecondary)
        assertEquals(Color(0xFF77736F), AppLightColors.textTertiary)
        assertEquals(Color(0xFFEBE6E1), AppLightColors.divider)
        assertEquals(AppLightColors.surface, AppLightColors.surfaceRaised)
        assertEquals(Color(0xFFF3F1EE), AppLightColors.navigation)
        assertEquals(Color(0xFFFF4F2A), SharedLightColors.brandAccent)
        assertEquals(Color(0xFFFF4F2A), SharedLightColors.actionAccent)
    }

    @Test
    fun bookTitlesKeepTheirOwnHierarchyAndReaderRolesRemainIndependent() {
        val type = WarmPageTypographyTokens
        assertEquals(20.sp, type.bookTitle.fontSize)
        assertEquals(FontWeight.SemiBold, type.bookTitle.fontWeight)
        assertEquals(15.sp, type.headline.fontSize)
        assertEquals(15.sp, type.body.fontSize)
        assertEquals(14.sp, type.label.fontSize)
        assertEquals(20.sp, type.title.fontSize)
        assertEquals(17.sp, type.sectionTitle.fontSize)
        assertEquals(14.sp, type.gridTitle.fontSize)
        assertEquals(FontWeight.Medium, type.gridTitle.fontWeight)
        assertEquals(15.sp, type.button.fontSize)
        assertEquals(FontWeight.SemiBold, type.button.fontWeight)
        assertEquals(12.sp, type.caption.fontSize)
        assertEquals(SharedTypographyTokens.readerBody, type.readerBody)
        assertEquals(SharedTypographyTokens.readerChapter, type.readerChapter)
        assertEquals(SharedTypographyTokens.readerAuxiliary, type.readerAuxiliary)
        assertEquals(SharedTypographyTokens.button, SharedMaterialTypography.labelLarge)
        assertEquals(12.dp, WarmPageRadiusTokens.pill)
        assertEquals(4.dp, WarmPageRadiusTokens.coverCompact)
        assertEquals(8.dp, WarmPageRadiusTokens.coverHero)
    }

    @Test
    fun readerPalettesRemainIndependentFromAppAppearance() {
        assertEquals(Color(0xFFFDF6EA), ReaderPaperColors.canvas)
        assertEquals(Color(0xFF2B2118), ReaderPaperColors.textPrimary)
        assertEquals(Color(0xFF0F172A), ReaderNightColors.canvas)
        assertEquals(Color(0xFFE2E8F0), ReaderNightColors.textPrimary)
    }

    @Test
    fun materialSchemesExplicitlyMapWarmPageSurfaceAndInteractionRoles() {
        assertEquals(AppLightColors.actionAccent, AppLightColorScheme.primary)
        assertEquals(AppLightColors.brandAccent, AppLightColorScheme.secondary)
        assertEquals(AppLightColors.brandAccent, AppLightColorScheme.tertiary)
        assertEquals(AppLightColors.canvas, AppLightColorScheme.background)
        assertEquals(AppLightColors.surface, AppLightColorScheme.surface)
        assertEquals(AppLightColors.surface, AppLightColorScheme.surfaceContainer)
        assertEquals(AppLightColors.surfaceRaised, AppLightColorScheme.surfaceContainerHighest)
        assertEquals(AppLightColors.divider, AppLightColorScheme.outlineVariant)
        assertEquals(AppLightColors.brandAccent, AppLightColorScheme.inversePrimary)
    }

    @Test
    fun everyMaterialTypographySlotUsesAnIntentionalWarmPageRole() {
        assertEquals(WarmPageTypographyTokens.display, AppMaterialTypography.displayLarge)
        assertEquals(WarmPageTypographyTokens.display, AppMaterialTypography.displayMedium)
        assertEquals(WarmPageTypographyTokens.title, AppMaterialTypography.displaySmall)
        assertEquals(WarmPageTypographyTokens.title, AppMaterialTypography.headlineLarge)
        assertEquals(WarmPageTypographyTokens.sectionTitle, AppMaterialTypography.headlineMedium)
        assertEquals(WarmPageTypographyTokens.headline, AppMaterialTypography.headlineSmall)
        assertEquals(WarmPageTypographyTokens.sectionTitle, AppMaterialTypography.titleLarge)
        assertEquals(WarmPageTypographyTokens.headline, AppMaterialTypography.titleMedium)
        assertEquals(WarmPageTypographyTokens.label, AppMaterialTypography.titleSmall)
        assertEquals(WarmPageTypographyTokens.body, AppMaterialTypography.bodyLarge)
        assertEquals(WarmPageTypographyTokens.callout, AppMaterialTypography.bodyMedium)
        assertEquals(WarmPageTypographyTokens.caption, AppMaterialTypography.bodySmall)
        assertEquals(WarmPageTypographyTokens.button, AppMaterialTypography.labelLarge)
        assertEquals(WarmPageTypographyTokens.label, AppMaterialTypography.labelMedium)
        assertEquals(WarmPageTypographyTokens.caption, AppMaterialTypography.labelSmall)
    }
}
