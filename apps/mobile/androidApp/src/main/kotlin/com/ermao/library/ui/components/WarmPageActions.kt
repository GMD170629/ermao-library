package com.ermao.library.ui.components

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.ermao.library.ui.theme.WarmPageSpacing
import com.ermao.library.ui.theme.WarmPageThemeValues

/** Draw feedback on the visible control, even when a larger parent handles input. */
@Composable
internal fun Modifier.controlFeedback(shape: Shape, interactions: InteractionSource): Modifier =
    clip(shape).indication(interactions, LocalIndication.current)

@Composable
internal fun WarmPageInsetAction(
    onClick: () -> Unit,
    shape: Shape,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    content: @Composable (feedback: Modifier) -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    Box(
        modifier.sizeIn(minWidth = ButtonDefaults.MinWidth, minHeight = WarmPageThemeValues.components.controls.minimumTouchTarget)
            .clickable(
                interactionSource = interactions, indication = null,
                enabled = enabled, role = Role.Button, onClick = onClick,
            )
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        content(Modifier.controlFeedback(shape, interactions))
    }
}

@Composable
fun WarmPagePrimaryAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
) {
    val theme = WarmPageThemeValues
    val horizontalContentPadding = warmPageActionHorizontalPadding(
        hasIcon = leadingIcon != null || trailingIcon != null,
        spacing = theme.spacing,
    )
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        shape = RoundedCornerShape(theme.radii.pill),
        colors = ButtonDefaults.buttonColors(
            containerColor = theme.colors.actionAccent,
            contentColor = theme.colors.onAction,
            disabledContainerColor = theme.colors.divider,
            disabledContentColor = theme.colors.textTertiary,
        ),
        contentPadding = PaddingValues(
            horizontal = horizontalContentPadding,
            vertical = theme.spacing.one,
        ),
        modifier = modifier
            .heightIn(min = theme.components.controls.actionMinimumHeight)
            .loadingDescription(loading, label),
    ) {
        WarmPageActionContent(label, loading, theme.colors.onAction, leadingIcon, trailingIcon)
    }
}

@Composable
fun WarmPageSecondaryAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
) {
    val theme = WarmPageThemeValues
    val horizontalContentPadding = warmPageActionHorizontalPadding(
        hasIcon = leadingIcon != null || trailingIcon != null,
        spacing = theme.spacing,
    )
    OutlinedButton(
        onClick = onClick,
        enabled = enabled && !loading,
        shape = RoundedCornerShape(theme.radii.pill),
        border = null,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = theme.colors.accentSoft,
            contentColor = theme.colors.actionAccent,
            disabledContentColor = theme.colors.textTertiary,
        ),
        contentPadding = PaddingValues(
            horizontal = horizontalContentPadding,
            vertical = theme.spacing.one,
        ),
        modifier = modifier
            .heightIn(min = theme.components.controls.actionMinimumHeight)
            .loadingDescription(loading, label),
    ) {
        WarmPageActionContent(label, loading, theme.colors.actionAccent, leadingIcon, trailingIcon)
    }
}

@Composable
fun WarmPageIconAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color? = null,
) {
    val theme = WarmPageThemeValues
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(theme.components.controls.minimumTouchTarget),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) tint ?: theme.colors.textPrimary else theme.colors.textTertiary,
            modifier = Modifier.size(theme.components.controls.iconSize),
        )
    }
}

@Composable
private fun WarmPageActionContent(
    label: String,
    loading: Boolean,
    indicatorColor: Color,
    leadingIcon: ImageVector?,
    trailingIcon: ImageVector?,
) {
    val theme = WarmPageThemeValues
    if (loading) {
        CircularProgressIndicator(
            color = indicatorColor,
            strokeWidth = theme.metrics.coverProgressHeight,
            modifier = Modifier.size(theme.components.controls.loadingIndicatorSize),
        )
    } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(theme.spacing.one),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leadingIcon?.let { icon ->
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier
                        .size(theme.components.controls.iconSize)
                        .testTag(WARM_PAGE_ACTION_LEADING_ICON_TEST_TAG),
                )
            }
            Text(
                text = label,
                style = theme.typography.button,
                modifier = Modifier.testTag(WARM_PAGE_ACTION_LABEL_TEST_TAG),
            )
            trailingIcon?.let { icon ->
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier
                        .size(theme.components.controls.iconSize)
                        .testTag(WARM_PAGE_ACTION_TRAILING_ICON_TEST_TAG),
                )
            }
        }
    }
}

private fun Modifier.loadingDescription(loading: Boolean, label: String): Modifier =
    if (loading) semantics { contentDescription = label } else this

internal fun warmPageActionHorizontalPadding(hasIcon: Boolean, spacing: WarmPageSpacing): Dp =
    if (hasIcon) spacing.two else spacing.three

internal const val WARM_PAGE_ACTION_LABEL_TEST_TAG = "warm-page-action-label"
internal const val WARM_PAGE_ACTION_LEADING_ICON_TEST_TAG = "warm-page-action-leading-icon"
internal const val WARM_PAGE_ACTION_TRAILING_ICON_TEST_TAG = "warm-page-action-trailing-icon"
