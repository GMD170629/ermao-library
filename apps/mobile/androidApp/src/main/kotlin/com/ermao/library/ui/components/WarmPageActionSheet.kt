package com.ermao.library.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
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
import androidx.compose.runtime.compositionLocalOf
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
import androidx.compose.ui.text.style.TextOverflow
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
internal val LocalWarmPageSheetTitle = compositionLocalOf<String?> { null }

@Composable
fun WarmPageActionSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    parentLabel: String? = LocalWarmPageSheetTitle.current,
    expanded: Boolean = false,
    closeLabel: String = stringResource(R.string.close_action),
    closeTag: String = "settings-action-close",
    backLabel: String = stringResource(R.string.navigate_back),
    backTag: String = "settings-action-back",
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
        // Keep the expanded anchor independent of the sheet's animated offset. Material
        // consumes top insets as it moves, so a fractional height inside it can keep
        // resizing the sheet and restarting its spring after a fling.
        modifier = if (expanded) {
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
        } else Modifier,
        skipPartiallyExpanded = true,
        canDismiss = { dismissEnabled && canHide() },
        showSystemBars = showSystemBars,
    ) {
        val closeLayer = LocalWarmPageModalSheetDismiss.current ?: onDismiss
        val backColor = if (dismissEnabled) theme.colors.actionAccent else theme.colors.textTertiary
        CompositionLocalProvider(
            LocalWarmPageSheetTitle provides title,
            LocalConfiguration provides configuration,
            LocalResources provides resources,
            LocalDensity provides density,
        ) {
            Column(
                modifier.fillMaxWidth().imePadding()
                    .then(if (expanded) Modifier.fillMaxHeight() else Modifier)
                    .semantics { paneTitle = title },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = theme.spacing.one),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        if (parentLabel != null) TextButton(
                            onClick = closeLayer, enabled = dismissEnabled,
                            contentPadding = PaddingValues(horizontal = theme.spacing.half, vertical = theme.spacing.one),
                            modifier = Modifier.heightIn(min = theme.components.controls.minimumTouchTarget).testTag(backTag),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, backLabel,
                                Modifier.size(theme.spacing.two), tint = backColor)
                            Text(parentLabel, style = theme.typography.label, color = backColor,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Text(title, Modifier.weight(1.6f).semantics { heading() },
                        style = theme.typography.sectionTitle,
                        fontSize = GeneratedDesignTokens.ReaderControls.SettingTitleSize.sp,
                        textAlign = TextAlign.Center)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            actions()
                            IconButton(closeLayer, Modifier.testTag(closeTag), enabled = dismissEnabled) {
                                Icon(Icons.Default.Close, closeLabel,
                                    Modifier.size(GeneratedDesignTokens.ReaderControls.SettingIconSize.dp))
                            }
                        }
                    }
                }
                HorizontalDivider(color = theme.colors.divider)
                Box(Modifier.weight(1f, fill = expanded).fillMaxWidth()
                    .padding(horizontal = contentInset, vertical = theme.spacing.one)) {
                    content()
                }
            }
        }
    }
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
    parentLabel: String? = LocalWarmPageSheetTitle.current,
    confirmIcon: ImageVector = Icons.Default.Check,
    cancelLabel: String = stringResource(R.string.cancel),
    confirmEnabled: Boolean = true,
    destructive: Boolean = true,
    busy: Boolean = false,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val theme = WarmPageThemeValues
    WarmPageActionSheet(title, onDismiss, parentLabel = parentLabel, dismissEnabled = !busy) {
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
