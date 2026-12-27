package com.ermao.library.features.administrativesettings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.shared.modules.administrativesettings.createOpdsEditState
import com.ermao.library.shared.modules.administrativesettings.opdsFocusCommitDelayMilliseconds
import com.ermao.library.ui.components.SettingsTextField
import com.ermao.library.ui.components.WarmPageActionSheet
import com.ermao.library.ui.components.WarmPageConfirmationSheet
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.components.WarmSettingsEmptyState
import com.ermao.library.ui.components.WarmSettingsFilterBar
import com.ermao.library.ui.components.WarmSettingsFilterOption
import com.ermao.library.ui.components.WarmSettingsGroup
import com.ermao.library.ui.components.WarmSettingsIcons
import com.ermao.library.ui.components.WarmSettingsInlineMessage
import com.ermao.library.ui.components.WarmSettingsNavigationRow
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun OpdsScreen(
    state: AdministrativePageState<OpdsSnapshot>,
    locale: AdministrativeLocale,
    onCopy: (String) -> Unit,
    onCommand: (AdministrativeCommand) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AdministrativePage(title = AdministrativeCopy.Opds, locale = locale, onBack = onBack, modifier = modifier) {
        PageStateContent(state, locale, onRetry) { confirmed ->
            var editor by remember { mutableStateOf(createOpdsEditState(confirmed.enabled, confirmed.publicBaseUrl)) }
            var addressShown by remember { mutableStateOf(false) }
            var addressFocused by remember { mutableStateOf(false) }
            var focusCommit by remember { mutableStateOf<Job?>(null) }
            val scope = rememberCoroutineScope()
            val focusManager = LocalFocusManager.current
            val busy = editor.isSubmitting || state.mutationInFlight
            val settings = WarmPageThemeValues.components.settings

            LaunchedEffect(state.snapshot, state.failure, state.mutationInFlight, state.phase) {
                if (!state.mutationInFlight) {
                    editor = if (state.failure != null) editor.reject()
                    else if (state.phase == AdministrativePagePhase.Content) editor.accept(confirmed.enabled, confirmed.publicBaseUrl)
                    else editor
                }
                if (confirmed.catalogUrl.isBlank()) addressShown = false
            }

            fun submit() {
                focusCommit?.cancel()
                if (editor.isSubmitting || state.mutationInFlight) return
                val next = editor.beginSubmission()
                val request = next.submission ?: return
                editor = next
                onCommand(AdministrativeCommand.SaveOpds(request.enabled, request.publicBaseUrl))
            }

            fun commitAfterFocusLoss() {
                if (editor.isSubmitting) return
                focusCommit?.cancel()
                focusCommit = scope.launch {
                    delay(opdsFocusCommitDelayMilliseconds())
                    focusCommit = null
                    submit()
                }
            }

            AdministrativeSwitchRow(
                AdministrativeCopy.EnableOpds.text(locale), editor.draft.enabled,
                onCheckedChange = { next ->
                    focusCommit?.cancel()
                    editor = editor.changeEnabled(next)
                    submit()
                    focusManager.clearFocus()
                },
                enabled = !busy,
                icon = WarmSettingsIcons.Opds,
            )
            SettingsTextField(
                value = editor.draft.publicBaseUrl,
                onValueChange = { editor = editor.editAddress(it) },
                label = AdministrativeCopy.PublicAddress.text(locale),
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit(); focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = settings.horizontalInset, vertical = settings.verticalInset)
                    .onFocusChanged { focus ->
                        val lostFocus = addressFocused && !focus.isFocused
                        addressFocused = focus.isFocused
                        if (focus.isFocused) focusCommit?.cancel()
                        if (lostFocus) commitAfterFocusLoss()
                    },
            )
            if (confirmed.catalogUrl.isNotBlank()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = settings.horizontalInset), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Link, null, Modifier.size(settings.iconSize))
                    Text(AdministrativeCopy.CatalogAddress.text(locale), modifier = Modifier.weight(1f).padding(start = settings.iconTitleSpacing))
                    WarmPageIconAction(Icons.Outlined.Visibility, AdministrativeCopy.ViewCatalogAddress.text(locale),
                        onClick = { addressShown = true })
                    WarmPageIconAction(Icons.Outlined.ContentCopy, AdministrativeCopy.CopyCatalogAddress.text(locale),
                        onClick = { onCopy(confirmed.catalogUrl) })
                }
            }
            WarmSettingsInlineMessage(
                (if (confirmed.catalogUrl.isNotBlank()) AdministrativeCopy.OpdsInstructions else AdministrativeCopy.OpdsEnableHint).text(locale),
            )
            if (addressShown) WarmPageActionSheet(
                title = AdministrativeCopy.CatalogAddress.text(locale),
                parentLabel = "OPDS",
                onDismiss = { addressShown = false },
            ) {
                SelectionContainer {
                    Text(confirmed.catalogUrl, Modifier.verticalScroll(rememberScrollState()))
                }
            }
        }
    }
}

@Composable
fun DetailOrderScreen(
    state: AdministrativePageState<DetailOrderSnapshot>,
    locale: AdministrativeLocale,
    onCommand: (AdministrativeCommand) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmReset by remember { mutableStateOf(false) }
    AdministrativePage(AdministrativeCopy.WorkDetailOrder, locale, onBack, modifier) {
        Text(AdministrativeCopy.HiddenEmptySections.text(locale), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        PageStateContent(state, locale, onRetry) { initial ->
            var items by remember(initial) { mutableStateOf(initial.items) }
            items.forEachIndexed { index, section ->
                ListItem(
                    headlineContent = { Text(section.label) },
                    leadingContent = { Text("${index + 1}") },
                    trailingContent = {
                        Row {
                            IconButton(enabled = index > 0, onClick = { items = items.moved(index, index - 1) }) {
                        Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = AdministrativeCopy.MoveUp.text(locale))
                    }
                            IconButton(enabled = index < items.lastIndex, onClick = { items = items.moved(index, index + 1) }) {
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = AdministrativeCopy.MoveDown.text(locale))
                    }
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                )
                AdministrativeDivider()
            }
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.OutlinedButton({ confirmReset = true }, modifier = Modifier.weight(1f)) { Text(AdministrativeCopy.RestoreDefaults.text(locale)) }
                androidx.compose.material3.Button({ onCommand(AdministrativeCommand.SaveDetailOrder(items.map(DetailSection::id))) }, enabled = !state.mutationInFlight, modifier = Modifier.weight(1f)) { Text(AdministrativeCopy.SaveOrder.text(locale)) }
            }
            if (confirmReset) AdministrativeConfirmDialog(
                AdministrativeCopy.RestoreDefaultsTitle, AdministrativeCopy.RestoreDefaultsBody, AdministrativeCopy.RestoreDefaults, locale,
                onConfirm = { confirmReset = false; items = initial.items }, onDismiss = { confirmReset = false },
            )
        }
    }
}

@Composable
fun LogsScreen(
    state: AdministrativePageState<LogsSnapshot>,
    locale: AdministrativeLocale,
    onCommand: (AdministrativeCommand) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var manageOpen by remember { mutableStateOf(false) }
    val query = state.snapshot?.query
    var search by remember(query) { mutableStateOf(query?.search.orEmpty()) }
    var level by remember(query) { mutableStateOf(query?.level) }
    AdministrativePage(
        AdministrativeCopy.SystemLogs, locale, onBack, modifier,
        toolbarActions = {
            com.ermao.library.ui.components.WarmPageIconAction(
                icon = Icons.Outlined.Settings,
                label = AdministrativeCopy.ManageLogRetention.text(locale),
                onClick = { manageOpen = true },
            )
        },
        tabs = {
            if (state.snapshot != null) {
                WarmSettingsFilterBar(
                    options = listOf(
                        WarmSettingsFilterOption<LogLevel?>(null, AdministrativeCopy.All.text(locale)),
                    ) + LogLevel.entries.map { item ->
                        WarmSettingsFilterOption<LogLevel?>(item, item.copy().text(locale))
                    },
                    selected = level,
                    onSelect = { level = it },
                    modifier = Modifier.testTag("administrative-log-filters"),
                )
            }
        },
    ) {
        PageStateContent(state, locale, onRetry) { snapshot ->
            AdministrativeTextField(search, { search = it }, AdministrativeCopy.SearchLogs, locale, textAlign = TextAlign.Start)
            Text("${AdministrativeCopy.RetentionDays.text(locale)}: ${snapshot.retentionDays}", Modifier.padding(16.dp))
            val filteredRecords = snapshot.records.filter { record ->
                (search.isBlank() || record.summary.contains(search, true)) && (level == null || record.level == level)
            }
            if (filteredRecords.isEmpty()) {
                WarmSettingsEmptyState(
                    title = AdministrativeCopy.Empty.text(locale),
                    message = AdministrativeCopy.SearchLogs.text(locale),
                )
            }
            filteredRecords.forEach { record ->
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(record.timestampLabel, style = MaterialTheme.typography.bodySmall)
                        Text(record.level.copy().text(locale), color = record.level.color())
                    }
                    Text("${record.source} · ${record.summary}")
                }
                AdministrativeDivider()
            }
            OutlinedButton(
                onClick = { onCommand(AdministrativeCommand.ExportLogs(snapshot.query.copy(search = search, level = level))) },
                enabled = !state.mutationInFlight,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(AdministrativeCopy.ExportFilteredLogs.text(locale)) }
        }
        if (manageOpen) ManageLogsDialog(state, locale, onDismiss = { manageOpen = false }, onCommand = onCommand)
    }
}

private fun LogLevel.copy(): AdministrativeCopy = when (this) {
    LogLevel.Debug -> AdministrativeCopy.DebugLog
    LogLevel.Information -> AdministrativeCopy.Information
    LogLevel.Warning -> AdministrativeCopy.Warning
    LogLevel.Error -> AdministrativeCopy.Failed
}

@Composable
private fun LogLevel.color() = when (this) {
    LogLevel.Error -> MaterialTheme.colorScheme.error
    LogLevel.Warning -> MaterialTheme.colorScheme.tertiary
    LogLevel.Debug, LogLevel.Information -> MaterialTheme.colorScheme.primary
}

@Composable
private fun ManageLogsDialog(
    state: AdministrativePageState<LogsSnapshot>,
    locale: AdministrativeLocale,
    onDismiss: () -> Unit,
    onCommand: (AdministrativeCommand) -> Unit,
) {
    var capacity by remember(state.snapshot) { mutableIntStateOf(state.snapshot?.retentionDays ?: 3) }
    var clearConfirm by remember { mutableStateOf(false) }
    WarmPageConfirmationSheet(
        title = AdministrativeCopy.ManageLogRetention.text(locale),
        parentLabel = AdministrativeCopy.SystemLogs.text(locale),
        confirmLabel = AdministrativeCopy.SaveRetention.text(locale),
        cancelLabel = AdministrativeCopy.Cancel.text(locale),
        onConfirm = { onCommand(AdministrativeCommand.SaveLogRetention(capacity)); onDismiss() },
        onDismiss = onDismiss,
        destructive = false,
    ) {
        WarmSettingsGroup {
            StepperRow(AdministrativeCopy.RetentionDays.text(locale), locale, capacity, 1..365) { capacity = it }
            WarmSettingsNavigationRow(
                title = AdministrativeCopy.ClearInformationAndWarnings.text(locale),
                icon = Icons.Outlined.DeleteSweep, destructive = true,
                onClick = { clearConfirm = true },
            )
        }
    }
    if (clearConfirm) AdministrativeConfirmDialog(
        AdministrativeCopy.ConfirmClearLogs, AdministrativeCopy.ConfirmClearLogsBody, AdministrativeCopy.Delete, locale,
        onConfirm = { clearConfirm = false; onDismiss(); onCommand(AdministrativeCommand.ClearInformationalLogs) },
        onDismiss = { clearConfirm = false },
        parent = stringResource(R.string.settings_log_manage_short),
    )
}
