package com.ermao.library.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class WarmPageComponentMetricsTest {
    @Test
    fun androidComponentGeometryHasOneNamedSource() {
        val metrics = WarmPageComponentMetricTokens

        assertEquals(20.dp, metrics.page.compactGutter)
        assertEquals(32.dp, metrics.page.brandMarkSize)
        assertEquals(false, metrics.page.showPageArtwork)
        assertEquals(24.dp, metrics.page.sectionGap)
        assertEquals(840.dp, metrics.page.expandedBreakpoint)
        assertEquals(64.dp, metrics.topBar.rootHeight)
        assertEquals(64.dp, metrics.topBar.detailHeight)
        assertEquals(48.dp, metrics.controls.minimumTouchTarget)
        assertEquals(20.dp, metrics.controls.iconSize)
        assertEquals(20.dp, metrics.controls.toolbarIconSize)
        assertEquals(48.dp, metrics.controls.searchMinimumHeight)
        assertEquals(48.dp, metrics.controls.segmentedMinimumHeight)
        assertEquals(48.dp, metrics.menu.itemMinimumHeight)
        assertEquals(12.dp, metrics.menu.itemHorizontalPadding)
        assertEquals(24.dp, metrics.menu.iconSlotSize)
        assertEquals(54.dp, metrics.settings.rowMinimumHeight)
        assertEquals(metrics.page.compactGutter, metrics.settings.horizontalInset)
        assertEquals(8.dp, metrics.settings.verticalInset)
        assertEquals(28.dp, metrics.settings.iconSlotSize)
        assertEquals(20.dp, metrics.settings.iconSize)
        assertEquals(12.dp, metrics.settings.iconTitleSpacing)
        assertEquals(18.dp, metrics.settings.trailingSlotWidth)
        assertEquals(20.dp, metrics.settings.sectionSpacing)
        assertEquals(8.dp, metrics.settings.sectionHeaderBottomSpacing)
        assertEquals(52.dp, metrics.settings.identityAvatarSize)
        assertEquals(76.dp, metrics.settings.identityMinimumHeight)
        assertEquals(50.dp, metrics.settings.bottomActionHeight)
        assertEquals(3, metrics.grid.compactColumns)
        assertEquals(metrics.page.compactGutter, metrics.grid.horizontalGap)
        assertEquals(8.dp, metrics.grid.headerGap)
        assertEquals(2, metrics.grid.largeTextColumns)
        assertEquals(Dp.Hairline, metrics.dividerThickness)
    }

    @Test
    fun repeatedCoverCompositionGeometryIsCentralized() {
        val covers = WarmPageComponentMetricTokens.covers

        assertEquals(2.dp, covers.elevation)
        assertEquals(false, covers.showSpine)
        assertEquals(104.dp, covers.continueWidth)
        assertEquals(112.dp, covers.heroWidth)
        assertEquals(2f / 3f, covers.heroAspectRatio, 0.0001f)
        assertEquals(104.dp, covers.groupingStackWidth)
        assertEquals(78.dp, covers.groupingStackHeight)
        assertEquals(52.dp, covers.groupingCoverWidth)
        assertEquals(24.dp, covers.groupingCoverOffset)
    }

    @Test
    fun workDetailContinuousLayoutGeometryIsCentralized() {
        val metrics = WarmPageComponentMetricTokens.workDetail

        assertEquals(120.dp, metrics.heroCoverWidth)
        assertEquals(96.dp, metrics.directoryHeroCoverWidth)
        assertEquals(84.dp, metrics.horizontalVolumeWidth)
        assertEquals(56.dp, metrics.chapterRowMinimumHeight)
        assertEquals(24.dp, metrics.statusBadgeMinimumHeight)
    }
}
