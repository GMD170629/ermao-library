package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.shared.modules.reader.ReaderSettingDefinition
import com.ermao.library.ui.components.WarmPageToolbarIcon
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.NumberFormat
import kotlin.math.roundToInt

internal fun ReaderSettingDefinition.presetAmount(number: Double): String =
    NumberFormat.getNumberInstance().format(number) + when (unit) {
        "", "×" -> unit
        else -> " $unit"
    }

@Composable
internal fun ReaderPresetSetting(
    setting: ReaderSettingDefinition, label: String, saved: Double, chinese: Boolean,
    available: Boolean, description: String?, negativeLetterSpacingEnabled: Boolean, change: (String) -> Unit,
) {
    val minimum = if (setting.id == "letterSpacing" && !negativeLetterSpacingEnabled) 0.0 else setting.minimum
    val current = saved.coerceAtLeast(minimum)
    val adjustable = setting.step > 0
    val choice = setting.options.firstOrNull { it.value.toDouble() == current }
    val summary = if (adjustable || choice == null) setting.presetAmount(current)
        else if (chinese) choice.chinese else choice.english
    var choosing by remember(setting.id) { mutableStateOf(false) }
    ReaderSettingLink(setting.id, label, summary, Modifier.testTag("reader-setting-control-${setting.id}"),
        available, description) { choosing = true }
    if (!choosing) return

    val theme = WarmPageThemeValues
    val dismiss = { choosing = false }
    ReaderActionSheet(label, dismiss, actions = {
        WarmPageToolbarIcon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, stringResource(R.string.navigate_back), dismiss)
    }) {
        var dragging by remember { mutableStateOf<Double?>(null) }
        val value = dragging ?: current
        val options = setting.options.filter { it.value.toDouble() >= minimum }
        ReaderSettingGroup(Modifier.verticalScroll(rememberScrollState())) {
            options.forEachIndexed { index, option ->
                if (index > 0) ReaderSettingDivider()
                val number = option.value.toDouble()
                val selected = number == value
                ReaderPresetRow(if (chinese) option.chinese else option.english,
                    if (adjustable) setting.presetAmount(number) else null, selected,
                    Modifier.testTag("reader-option-${setting.id}-${option.value}")
                        .selectable(selected, enabled = available, role = Role.RadioButton) {
                            if (number != saved) change(option.value)
                            dismiss()
                        })
            }
            if (adjustable) {
                ReaderSettingDivider()
                val display = setting.presetAmount(value)
                ReaderPresetRow(stringResource(R.string.reader_comfort_custom), display,
                    options.none { it.value.toDouble() == value })
                Row(Modifier.fillMaxWidth().padding(horizontal = theme.spacing.oneAndHalf).padding(bottom = theme.spacing.half),
                    horizontalArrangement = Arrangement.spacedBy(theme.spacing.one),
                    verticalAlignment = Alignment.CenterVertically) {
                    val format = NumberFormat.getNumberInstance()
                    Text(format.format(minimum), style = theme.typography.label, color = theme.colors.textSecondary)
                    ReaderSlider(
                        value = value.toFloat(),
                        onValueChange = { proposed ->
                            val next = numberSettingValue(setting, proposed.toDouble())
                            val snapped = next.toDouble()
                            if (snapped != (dragging ?: current)) {
                                dragging = snapped
                                change(next)
                            }
                        },
                        onValueChangeFinished = { dragging = null },
                        onDragCancelled = { dragging = null },
                        enabled = available,
                        valueRange = minimum.toFloat()..setting.maximum.toFloat(),
                        steps = ((setting.maximum - minimum) / setting.step).roundToInt() - 1,
                        modifier = Modifier.weight(1f).testTag("reader-slider-${setting.id}")
                            .semantics { contentDescription = label; stateDescription = display },
                    )
                    Text(format.format(setting.maximum), style = theme.typography.label, color = theme.colors.textSecondary)
                }
            }
        }
    }
}

@Composable
private fun ReaderPresetRow(label: String, amount: String?, selected: Boolean, modifier: Modifier = Modifier) {
    val theme = WarmPageThemeValues
    Row(modifier.fillMaxWidth().heightIn(min = maxOf(READER_ANDROID_TOUCH_TARGET, Metrics.SettingRowHeight.dp))
        .padding(horizontal = theme.spacing.oneAndHalf),
        horizontalArrangement = Arrangement.spacedBy(theme.spacing.one),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = theme.typography.label, fontSize = Metrics.SettingLabelSize.sp,
            color = if (selected) theme.colors.actionAccent else theme.colors.textPrimary)
        if (selected) Icon(Icons.Outlined.Check, null, Modifier.size(Metrics.SettingCheckSize.dp),
            tint = theme.colors.actionAccent)
        Spacer(Modifier.weight(1f))
        if (amount != null) Text(amount, style = theme.typography.label, fontSize = Metrics.SettingValueSize.sp,
            color = if (selected) theme.colors.actionAccent else theme.colors.textSecondary)
    }
}
