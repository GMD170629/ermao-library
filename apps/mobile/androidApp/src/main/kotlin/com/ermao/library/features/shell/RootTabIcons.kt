package com.ermao.library.features.shell

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import com.ermao.library.R
import com.ermao.library.shared.navigation.TabId
import com.ermao.library.ui.components.WarmPageNavigationItem
import com.ermao.library.ui.theme.WarmPageComponentMetricTokens

internal val TabId.presentation: WarmPageNavigationItem<TabId>
    get() = when (this) {
        TabId.Home -> home
        TabId.Library -> library
        TabId.Shelves -> shelves
        TabId.Me -> me
    }

// Paired outlines and silhouettes on one 24-unit grid. Navigation supplies the color and semantics.
private val home = TabId.Home.item(
    R.string.tab_home,
    outline = "M3.5,10 Q3.5,8.8 4.5,8 L10.3,3.3 Q12,2 13.7,3.3 L19.5,8 Q20.5,8.8 20.5,10 " +
        "V18 Q20.5,21 17.5,21 H6.5 Q3.5,21 3.5,18 Z M12,15 V18",
    filled = "M2.5,10 Q2.5,8.3 4,7 L10,2.3 Q12,0.8 14,2.3 L20,7 Q21.5,8.3 21.5,10 " +
        "V18 Q21.5,22 17.5,22 H6.5 Q2.5,22 2.5,18 Z M11,15 A1,1 0,0 1,13,15 V18 A1,1 0,0 1,11,18 Z",
)

private val library = TabId.Library.item(
    R.string.tab_library,
    outline = "M12,6 Q8.5,3.5 3,4 Q2,4.1 2,5.5 V17 Q2,18.3 3.3,18.2 Q8,17.9 12,20.4 " +
        "Q16,17.9 20.7,18.2 Q22,18.3 22,17 V5.5 Q22,4.1 21,4 Q15.5,3.5 12,6 V20",
    filled = "M11.1,5.2 Q7.6,2.6 2.9,3.1 Q1,3.2 1,5.2 V17.4 Q1,19.2 3,19.1 Q7,18.7 11.1,21 Z " +
        "M12.9,5.2 Q16.4,2.6 21.1,3.1 Q23,3.2 23,5.2 V17.4 Q23,19.2 21,19.1 Q17,18.7 12.9,21 Z",
)

private val shelves = TabId.Shelves.item(
    R.string.tab_shelves,
    outline = "M3,5 Q3,4 4,4 H6 Q7,4 7,5 V19 Q7,20 6,20 H4 Q3,20 3,19 Z M10.5,4 V20 " +
        "M14,6 Q13.8,5 14.8,4.8 L16.8,4.3 Q17.8,4 18,5 L21.2,18 Q21.5,19 20.5,19.2 L18.5,19.7 Q17.5,20 17.2,19 Z",
    filled = "M2,4.5 Q2,3 3.5,3 H5.5 Q7,3 7,4.5 V19.5 Q7,21 5.5,21 H3.5 Q2,21 2,19.5 Z " +
        "M8.7,4.5 Q8.7,3 10.2,3 H10.6 Q12,3 12,4.5 V19.5 Q12,21 10.6,21 H10.2 Q8.7,21 8.7,19.5 Z " +
        "M13.5,6 Q13,4.4 14.5,4 L16.7,3.4 Q18.3,3 18.7,4.6 L22.1,18 Q22.5,19.6 21,20 L18.8,20.6 Q17.2,21 16.8,19.4 Z",
)

private val me = TabId.Me.item(
    R.string.tab_me,
    outline = "M16.2,7 A4.2,4.2 0,1 1,7.8,7 A4.2,4.2 0,1 1,16.2,7 Z " +
        "M4,19 Q4.8,14 12,14 Q19.2,14 20,19 Q20.3,21 18,21 H6 Q3.7,21 4,19 Z",
    filled = "M17,7 A5,5 0,1 1,7,7 A5,5 0,1 1,17,7 Z " +
        "M3,19 Q4,13.5 12,13.5 Q20,13.5 21,19 Q21.4,22 18,22 H6 Q2.6,22 3,19 Z",
)

private fun TabId.item(@StringRes label: Int, outline: String, filled: String): WarmPageNavigationItem<TabId> {
    val size = WarmPageComponentMetricTokens.controls.iconSize
    val tintMask = SolidColor(Color.Black)
    fun icon(path: String, selected: Boolean) = ImageVector.Builder(
        name = "$stableValue-$selected",
        defaultWidth = size,
        defaultHeight = size,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes(path),
        pathFillType = PathFillType.EvenOdd,
        fill = if (selected) tintMask else null,
        stroke = if (selected) null else tintMask,
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    ).build()
    return WarmPageNavigationItem(this, label, icon(filled, true), icon(outline, false), "tab-select-$stableValue")
}
