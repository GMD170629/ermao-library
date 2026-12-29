package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.shared.modules.reader.ReaderSourceDevice
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.DateFormat
import java.util.Date

private val categoryLabels = linkedMapOf(
    "theme" to R.string.reader_device_theme,
    "fonts" to R.string.reader_device_fonts,
    "text" to R.string.reader_device_text,
    "layout" to R.string.reader_device_layout,
    "mode" to R.string.reader_device_mode,
    "controls" to R.string.reader_device_controls,
    "status" to R.string.reader_device_status,
)

@Composable
internal fun ReaderDeviceSheet(
    sources: suspend () -> List<ReaderSourceDevice>?,
    apply: suspend (String, List<String>) -> Boolean,
    waiting: Boolean, saveFailed: Boolean, dismiss: () -> Unit, commonOnly: Boolean = false,
) {
    val deviceCategories = if (commonOnly) categoryLabels.filterKeys {
        it in com.ermao.library.shared.modules.reader.ReaderPreferenceFields.commonDeviceCategories
    } else categoryLabels
    val colors = WarmPageThemeValues.colors
    var devices by remember { mutableStateOf<List<ReaderSourceDevice>?>(null) }
    var source by remember { mutableStateOf<ReaderSourceDevice?>(null) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var retry by remember { mutableStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    LaunchedEffect(retry) {
        devices = sources()
        failed = devices == null
    }
    val device = source
    if (device != null && applying) {
        LaunchedEffect(device) {
            if (apply(device.id, selected.toList())) dismiss()
            else { failed = true; applying = false }
        }
    }
    ReaderActionSheet(stringResource(R.string.reader_comfort_sync), dismiss, R.string.reader_settings_title) {
        Column(Modifier.fillMaxWidth().testTag("reader-detail-Devices").verticalScroll(rememberScrollState())) {
            if (waiting) Text(stringResource(R.string.reader_comfort_waiting))
            if (saveFailed) Text(stringResource(R.string.reader_preferences_save_failed))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reader_device_source), Modifier.weight(1f),
                    style = WarmPageThemeValues.typography.label, color = colors.textSecondary)
                ReaderPanelTool(if (failed) R.string.reader_comfort_retry else R.string.reader_device_refresh,
                    Icons.Outlined.Refresh, enabled = failed || devices != null) {
                    failed = false
                    devices = null
                    retry++
                }
            }
            if (devices.isNullOrEmpty()) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (failed || devices != null) ReaderPanelEmpty(Icons.Outlined.Devices,
                        if (failed) R.string.reader_device_unavailable else R.string.reader_device_empty,
                        if (devices == null) null else R.string.reader_device_empty_hint)
                    else {
                        CircularProgressIndicator(Modifier.size(Metrics.SettingIconSize.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.reader_device_loading), Modifier.padding(vertical = 12.dp),
                            style = WarmPageThemeValues.typography.caption, color = colors.textSecondary)
                    }
                }
            } else {
                Text(stringResource(R.string.reader_device_hint), Modifier.padding(bottom = 12.dp),
                    style = WarmPageThemeValues.typography.caption, color = colors.textSecondary)
                ReaderSettingGroup {
                    devices?.forEachIndexed { index, item ->
                        if (index > 0) ReaderSettingDivider()
                        DeviceRow(item, change = false, enabled = true) { source = item }
                    }
                }
            }
        }
        if (device != null) {
            val back = { source = null; applying = false; failed = false }
            ReaderActionSheet(stringResource(R.string.reader_device_selection), back, R.string.reader_comfort_sync,
                closeTag = "reader-device-selection-close", parentLabel = stringResource(R.string.reader_device_sync_short)) {
                Column(Modifier.fillMaxWidth().testTag("reader-device-selection")) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        ReaderSettingGroup {
                            DeviceRow(device, change = true, enabled = !applying, onClick = back)
                        }
                        val all = selected.size == deviceCategories.size
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.reader_device_selected, selected.size), Modifier.weight(1f),
                                style = WarmPageThemeValues.typography.label, color = colors.textSecondary)
                            ReaderPanelTool(if (all) R.string.reader_device_none else R.string.reader_device_all,
                                if (all) Icons.Outlined.Deselect else Icons.Outlined.SelectAll, enabled = !applying) {
                                failed = false
                                selected = if (all) emptySet() else deviceCategories.keys
                            }
                        }
                        ReaderSettingGroup {
                            deviceCategories.entries.forEachIndexed { index, (id, label) ->
                                if (index > 0) ReaderSettingDivider()
                                ReaderSettingCheckbox(id, stringResource(label), id in selected, !applying) {
                                    failed = false
                                    selected = if (it) selected + id else selected - id
                                }
                            }
                        }
                    }
                    Text(stringResource(if (failed) R.string.reader_device_failed else R.string.reader_device_scope),
                        Modifier.fillMaxWidth().padding(vertical = 8.dp), textAlign = TextAlign.Center,
                        style = WarmPageThemeValues.typography.caption, color = if (failed) MaterialTheme.colorScheme.error else colors.textSecondary)
                    Button(onClick = { failed = false; applying = true }, enabled = selected.isNotEmpty() && !applying,
                        modifier = Modifier.fillMaxWidth().heightIn(min = READER_ANDROID_TOUCH_TARGET), shape = RoundedCornerShape(12.dp)) {
                        if (applying) CircularProgressIndicator(Modifier.size(Metrics.SettingIconSize.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Outlined.Sync, null, Modifier.size(Metrics.SettingIconSize.dp))
                        Text(stringResource(if (applying) R.string.reader_device_applying else R.string.reader_device_apply),
                            Modifier.padding(start = 4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(item: ReaderSourceDevice, change: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val locale = LocalResources.current.configuration.locales[0]
    val date = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale) }
    val kind = item.kind.takeIf { it in setOf("phone", "tablet", "desktop") } ?: "source"
    ReaderSettingLink(kind, item.displayName,
        if (change) stringResource(R.string.reader_device_change) else "",
        enabled = enabled, description = stringResource(R.string.reader_device_updated, date.format(Date(item.updated))),
        onClick = onClick)
}
