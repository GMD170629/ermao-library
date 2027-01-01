package com.ermao.library.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.ui.theme.LocalReaderEInk
import com.ermao.library.ui.theme.WarmPageThemeValues

data class WarmPageChoice<T>(
    val value: T,
    val label: String,
    val enabled: Boolean = true,
    val icon: ImageVector? = null,
)

/** Keep the whole target interactive, but draw feedback inside the visible segment. */
@Composable
internal fun <T> Modifier.selectableSegment(
    value: T,
    selected: Boolean,
    enabled: Boolean,
    role: Role,
    insets: PaddingValues,
    shape: Shape,
    color: Color,
    onSelect: (T) -> Unit,
): Modifier {
    val interactions = remember(value) { MutableInteractionSource() }
    return selectable(
        selected = selected, enabled = enabled, role = role,
        interactionSource = interactions, indication = null,
        onClick = { onSelect(value) },
    )
        .padding(insets)
        .controlFeedback(shape, interactions)
        .background(color)
}

@Composable
fun <T> WarmPageSegmentedControl(
    options: List<WarmPageChoice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showSelectionIcon: Boolean = false,
    role: Role = Role.RadioButton,
) {
    if (options.isEmpty()) return
    val theme = WarmPageThemeValues
    val target = theme.components.controls.minimumTouchTarget
    val inset = (target - Metrics.SettingSegmentHeight.dp) / 2
    val fontScale = LocalDensity.current.fontScale
    val minHeight = if (fontScale >= 1.75f && role != Role.Tab) 128.dp else target
    val group = RoundedCornerShape(theme.radii.control)
    val segment = RoundedCornerShape(theme.radii.coverCompact)
    Box(modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.matchParentSize().padding(vertical = inset).background(theme.colors.navigation, group))
        Row(Modifier.fillMaxWidth().fillMaxHeight().selectableGroup()) {
            options.forEach { option ->
                val active = selected == option.value
                val available = enabled && option.enabled
                val tint = when {
                    !available -> theme.colors.textTertiary
                    active -> theme.colors.actionAccent
                    else -> theme.colors.textSecondary
                }
                Box(
                    Modifier.weight(1f).fillMaxHeight().heightIn(min = minHeight)
                        .selectableSegment(
                            value = option.value, selected = active, enabled = available, role = role,
                            insets = PaddingValues(horizontal = theme.spacing.half, vertical = inset),
                            shape = segment,
                            color = if (active) theme.colors.accentSoft else Color.Transparent,
                            onSelect = onSelect,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        Modifier.fillMaxWidth().fillMaxHeight()
                            .padding(vertical = theme.spacing.half),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(theme.spacing.half, Alignment.CenterHorizontally),
                    ) {
                        option.icon?.let { Icon(it, null, Modifier.size(Metrics.SettingIconSize.dp), tint = tint) }
                        if (showSelectionIcon) {
                            Box(Modifier.size(Metrics.SettingCheckSize.dp)) {
                                if (active) Icon(Icons.Outlined.Check, null, tint = tint)
                            }
                        }
                        Text(option.label, style = theme.typography.label, color = tint, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

// Marks are decorative. The surrounding row owns the label and toggle semantics.
@Composable
internal fun WarmSettingsCheckMark(checked: Boolean, enabled: Boolean = true) {
    val colors = WarmPageThemeValues.colors
    Icon(if (checked) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
        null, Modifier.size(Metrics.SettingIconSize.dp),
        tint = if (checked && enabled) colors.actionAccent else colors.textSecondary)
}

@Composable
internal fun WarmSettingsSwitchMark(checked: Boolean, enabled: Boolean) {
    val colors = WarmPageThemeValues.colors
    val eInk = LocalReaderEInk.current
    Box(
        Modifier.alpha(if (enabled || eInk) 1f else 0.42f)
            .size(Metrics.SettingSwitchWidth.dp, Metrics.SettingSwitchHeight.dp)
            .background(when {
                checked -> colors.actionAccent
                eInk -> colors.surface
                else -> colors.textPrimary.copy(alpha = 0.16f)
            }, CircleShape)
            .then(if (eInk) Modifier.border(1.dp, colors.divider, CircleShape) else Modifier)
            .padding(2.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        val knob = when {
            checked -> colors.onAction
            eInk || colors.canvas.luminance() < 0.5f -> colors.textPrimary
            else -> colors.surfaceRaised
        }
        Box(Modifier.size(Metrics.SettingSwitchHeight.dp - 4.dp).background(knob, CircleShape))
    }
}
