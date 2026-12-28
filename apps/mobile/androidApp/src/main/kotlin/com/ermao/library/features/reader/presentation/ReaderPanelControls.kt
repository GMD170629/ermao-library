package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.ui.theme.WarmPageThemeValues

@Composable
internal fun ReaderPanelTool(
    label: Int, icon: ImageVector, modifier: Modifier = Modifier,
    enabled: Boolean = true, expand: Boolean = false, onClick: () -> Unit,
) {
    ReaderPanelTool(stringResource(label), icon, modifier, enabled, expand, onClick)
}

@Composable
internal fun ReaderPanelTool(
    label: String, icon: ImageVector, modifier: Modifier = Modifier,
    enabled: Boolean = true, expand: Boolean = false, onClick: () -> Unit,
) {
    val theme = WarmPageThemeValues
    TextButton(
        onClick, enabled = enabled, modifier = modifier.heightIn(min = READER_ANDROID_TOUCH_TARGET),
        colors = ButtonDefaults.textButtonColors(contentColor = theme.colors.actionAccent),
        contentPadding = PaddingValues(horizontal = theme.spacing.one, vertical = theme.spacing.half),
    ) {
        Icon(icon, null, Modifier.size(Metrics.SettingIconSize.dp))
        Text(label, Modifier.padding(start = theme.spacing.half).weight(1f, fill = false),
            style = theme.typography.callout, fontSize = Metrics.SettingValueSize.sp, textAlign = TextAlign.Center)
        if (expand) Icon(Icons.Outlined.ExpandMore, null, Modifier.size(Metrics.SettingChevronSize.dp))
    }
}

@Composable
internal fun ReaderPanelIconButton(
    label: String, icon: ImageVector, modifier: Modifier = Modifier,
    enabled: Boolean = true, tint: Color = WarmPageThemeValues.colors.textSecondary, onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(READER_ANDROID_TOUCH_TARGET)) {
        Icon(icon, label, Modifier.size(Metrics.SettingIconSize.dp),
            tint = if (enabled) tint else tint.copy(alpha = 0.42f))
    }
}

@Composable
internal fun ReaderPanelEmpty(icon: ImageVector, title: Int, hint: Int? = null) {
    val theme = WarmPageThemeValues
    Column(Modifier.fillMaxWidth().padding(horizontal = theme.spacing.two, vertical = theme.spacing.three),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
        Icon(icon, null, Modifier.size(Metrics.SettingIconSize.dp), tint = theme.colors.textSecondary)
        Text(stringResource(title), style = theme.typography.callout, color = theme.colors.textPrimary,
            textAlign = TextAlign.Center)
        if (hint != null) Text(stringResource(hint), style = theme.typography.caption,
            color = theme.colors.textSecondary, textAlign = TextAlign.Center)
    }
}
