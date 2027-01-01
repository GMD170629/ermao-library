package com.ermao.library.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.ui.theme.WarmPageThemeValues

/**
 * One native window per action. Keeping the calling layer composed preserves its
 * focus, scroll position and form state for the return trip.
 */
@Composable
fun WarmPageActionSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
    closeLabel: String = stringResource(R.string.close_action),
    closeTag: String = "settings-action-close",
    titleModifier: Modifier = Modifier,
    canHide: () -> Boolean = { true },
    dismissEnabled: Boolean = true,
    showSystemBars: Boolean = true,
    contentInset: Dp = GeneratedDesignTokens.ReaderControls.ContentInset.dp,
    actions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val theme = WarmPageThemeValues
    // The native dialog owns a window, but its text must follow the caller's locale and type scale.
    val configuration = LocalConfiguration.current
    val resources = LocalResources.current
    val density = LocalDensity.current
    WarmPageModalBottomSheet(
        onDismissRequest = onDismiss,
        skipPartiallyExpanded = true,
        canDismiss = { dismissEnabled && canHide() },
        showSystemBars = showSystemBars,
    ) {
        val closeLayer = LocalWarmPageModalSheetDismiss.current ?: onDismiss
        CompositionLocalProvider(
            LocalConfiguration provides configuration,
            LocalResources provides resources,
            LocalDensity provides density,
        ) {
            Column(
                modifier.fillMaxWidth().imePadding()
                    .then(if (expanded) Modifier.fillMaxHeight() else Modifier)
                    .semantics { paneTitle = title },
            ) {
                WarmPageSheetHeader(title, closeLayer, closeLabel, closeTag, dismissEnabled, titleModifier, actions)
                Box(Modifier.weight(1f, fill = expanded).fillMaxWidth()
                    .padding(horizontal = contentInset, vertical = theme.spacing.one)) {
                    content()
                }
            }
        }
    }
}

@Composable
internal fun WarmPageSheetHeader(
    title: String,
    onClose: () -> Unit,
    closeLabel: String = stringResource(R.string.close_action),
    closeTag: String = "settings-action-close",
    enabled: Boolean = true,
    titleModifier: Modifier = Modifier,
    actions: @Composable () -> Unit = {},
) {
    val theme = WarmPageThemeValues
    val slot = theme.components.controls.minimumTouchTarget
    Box(Modifier.fillMaxWidth().padding(horizontal = theme.spacing.one), contentAlignment = Alignment.Center) {
        Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) { actions() }
        Text(
            title, titleModifier.padding(horizontal = slot).semantics { heading() },
            style = theme.typography.sectionTitle,
            fontSize = GeneratedDesignTokens.ReaderControls.SettingTitleSize.sp,
            textAlign = TextAlign.Center,
        )
        IconButton(onClose, Modifier.align(Alignment.CenterEnd).size(slot).testTag(closeTag), enabled = enabled) {
            Icon(Icons.Default.Close, closeLabel, Modifier.size(GeneratedDesignTokens.ReaderControls.SettingIconSize.dp))
        }
    }
    HorizontalDivider(color = theme.colors.divider)
}

@Composable
internal fun WarmPageActionRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(WarmPageThemeValues.spacing.one), content = content)
}

@Composable
internal fun RowScope.WarmPageActionButton(
    label: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true,
    destructive: Boolean = false, onClick: () -> Unit,
) {
    val theme = WarmPageThemeValues
    val tint = if (destructive) MaterialTheme.colorScheme.error else theme.colors.actionAccent
    val surface = theme.colors.textPrimary.copy(alpha = 0.06f)
    TextButton(
        onClick = onClick, enabled = enabled,
        modifier = modifier.weight(1f).fillMaxHeight().heightIn(min = theme.components.controls.minimumTouchTarget),
        shape = RoundedCornerShape(theme.radii.control),
        colors = ButtonDefaults.textButtonColors(containerColor = surface, contentColor = tint,
            disabledContainerColor = surface, disabledContentColor = tint.copy(alpha = 0.45f)),
        contentPadding = PaddingValues(horizontal = theme.spacing.half, vertical = theme.spacing.one),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(GeneratedDesignTokens.ReaderControls.SettingIconSize.dp))
        Text(label, modifier = Modifier.padding(start = theme.spacing.half), style = theme.typography.callout,
            textAlign = TextAlign.Center)
    }
}

/** Confirmation and input prompts keep their action row above the keyboard. */
@Composable
fun WarmPageConfirmationSheet(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmIcon: ImageVector = Icons.Default.Check,
    cancelLabel: String = stringResource(R.string.cancel),
    confirmEnabled: Boolean = true,
    destructive: Boolean = true,
    busy: Boolean = false,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val theme = WarmPageThemeValues
    WarmPageActionSheet(title, onDismiss, dismissEnabled = !busy) {
        val cancel = LocalWarmPageModalSheetDismiss.current ?: onDismiss
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(theme.spacing.one),
                content = content,
            )
            WarmPageActionRow {
                WarmPageActionButton(cancelLabel, Icons.Default.Close, enabled = !busy, onClick = cancel)
                WarmPageActionButton(confirmLabel, confirmIcon, enabled = confirmEnabled && !busy,
                    destructive = destructive, onClick = onConfirm)
            }
        }
    }
}
