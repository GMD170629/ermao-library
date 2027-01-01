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
import com.ermao.library.shared.modules.reader.ReaderPreferenceFields
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.DateFormat
import java.util.Date
import com.ermao.library.ui.components.WarmPageToolbarIcon

@Composable
internal fun ReaderDeviceSheet(
    sources: suspend () -> List<ReaderSourceDevice>?,
    apply: suspend (String, List<String>) -> Boolean,
    waiting: Boolean, saveFailed: Boolean, dismiss: () -> Unit, commonOnly: Boolean = false,
) {
    val chinese = LocalResources.current.configuration.locales[0].language == "zh"
    val fields = if (commonOnly) ReaderPreferenceFields.commonDeviceCategories else ReaderPreferenceFields.deviceCategories
    val deviceCategories = ReaderPreferenceFields.deviceCategoryOptions.filter { it.value in fields }
        .associate { it.value to (if (chinese) it.chinese else it.english) }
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
    ReaderActionSheet(stringResource(R.string.reader_comfort_sync), dismiss) {
        Column(Modifier.fillMaxWidth().testTag("reader-detail-Devices").verticalScroll(rememberScrollState())) {
            if (waiting) Text(stringResource(R.string.reader_comfort_waiting))
            if (saveFailed) Text(stringResource(R.string.reader_preferences_save_failed))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reader_device_source), Modifier.weight(1f),
                    style = WarmPageThemeValues.typography.label, color = colors.textSecondary)
                WarmPageToolbarIcon(
                    Icons.Outlined.Refresh, stringResource(if (failed) R.string.reader_comfort_retry else R.string.reader_device_refresh),
                    enabled = failed || devices != null,
                    onClick = {
                        failed = false
                        devices = null
                        retry++
                    },
                )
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
            ReaderActionSheet(stringResource(R.string.reader_device_selection), back,
                closeTag = "reader-device-selection-close") {
                Column(Modifier.fillMaxWidth().testTag("reader-device-selection")) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        ReaderSettingGroup {
                            DeviceRow(device, change = true, enabled = !applying, onClick = back)
                        }
                        val all = selected.size == deviceCategories.size
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.reader_device_selected, selected.size), Modifier.weight(1f),
                                style = WarmPageThemeValues.typography.label, color = colors.textSecondary)
                            WarmPageToolbarIcon(
                                if (all) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                                stringResource(if (all) R.string.reader_device_none else R.string.reader_device_all),
                                enabled = !applying,
                                onClick = {
                                    failed = false
                                    selected = if (all) emptySet() else deviceCategories.keys
                                },
                            )
                        }
                        ReaderSettingGroup {
                            deviceCategories.entries.forEachIndexed { index, (id, label) ->
                                if (index > 0) ReaderSettingDivider()
                                ReaderSettingCheckbox(id, label, id in selected, !applying) {
                                    failed = false
                                    selected = if (it) selected + id else selected - id
                                }
                            }
                        }
                    }
                    Text(stringResource(when {
                        failed -> R.string.reader_device_failed
                        "controls" in selected -> R.string.reader_device_controls_scope
                        else -> R.string.reader_device_scope
                    }),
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
