package com.ermao.library.ui.components

import com.ermao.library.ui.theme.WarmPageSpacingTokens
import kotlin.test.assertEquals
import org.junit.Test

class WarmPageActionsPolicyTest {
    @Test
    fun compactIconActionsReserveRoomForTheEnglishLabelAndTrailingIcon() {
        val spacing = WarmPageSpacingTokens
        assertEquals(spacing.two, warmPageActionHorizontalPadding(hasIcon = true, spacing = spacing))
        assertEquals(spacing.three, warmPageActionHorizontalPadding(hasIcon = false, spacing = spacing))
    }
}
