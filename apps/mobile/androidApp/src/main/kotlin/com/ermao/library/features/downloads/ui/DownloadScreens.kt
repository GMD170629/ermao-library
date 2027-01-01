package com.ermao.library.features.downloads.ui

import com.ermao.library.features.downloads.forCatalog
import com.ermao.library.features.content.ui.LocalOfflineCatalog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.ermao.library.R
import com.ermao.library.features.content.BookIdentityLayout
import com.ermao.library.features.content.BookIdentityTitle
import com.ermao.library.features.content.bookFrontispiece
import com.ermao.library.features.content.bookPaperColor
import com.ermao.library.features.downloads.DownloadCompleteIcon
import com.ermao.library.features.downloads.DownloadResourceLayout
import com.ermao.library.features.downloads.DownloadResourceRow
import com.ermao.library.features.downloads.downloadBytes
import com.ermao.library.features.downloads.downloadManagementItem
import com.ermao.library.features.downloads.downloadManagementStatusLabel
import com.ermao.library.features.downloads.application.DownloadCenterUiState
import com.ermao.library.features.downloads.application.DownloadedBookUiState
import com.ermao.library.features.downloads.model.AndroidDownloadRecord
import com.ermao.library.features.downloads.model.DownloadedBookGroup
import com.ermao.library.shared.modules.downloads.DownloadManagementAction
import com.ermao.library.shared.modules.downloads.DownloadManagementOutcome
import com.ermao.library.shared.modules.downloads.DownloadManagementPolicy
import com.ermao.library.shared.modules.downloads.DownloadManagementResult
import com.ermao.library.shared.modules.downloads.DownloadManagementStatus
import com.ermao.library.shared.modules.library.AuthorDisplay
import com.ermao.library.shared.modules.offline.OfflineDownloadMode
import com.ermao.library.ui.components.*
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.launch
import java.text.NumberFormat

@Composable
fun DownloadCenterScreen(
    state: DownloadCenterUiState, onBack: () -> Unit,
    onQueryChanged: (String) -> Unit, onClearQuery: () -> Unit,
    onOpenBook: (String) -> Unit, onRetry: () -> Unit,
    modifier: Modifier = Modifier, showBackNavigation: Boolean = true,
    downloadMode: OfflineDownloadMode = OfflineDownloadMode.OnDemand,
    onSetDownloadMode: (suspend (OfflineDownloadMode) -> Unit)? = null,
    onOpenStorage: (() -> Unit)? = null,
    cover: @Composable (DownloadedBookGroup) -> Unit = { ContentListCoverPlaceholder() },
) {
    val theme = WarmPageThemeValues
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    WarmSettingsScaffold(
        role = WarmSettingsScaffoldRole.Detail, title = stringResource(R.string.downloads_title),
        onBack = onBack.takeIf { showBackNavigation },
        navigationContentDescription = stringResource(R.string.navigate_back),
        modifier = modifier.testTag("downloads-center"),
    ) { padding ->
        when {
            state.isLoading -> DownloadLoading(Modifier.padding(padding))
            state.errorCode != null -> DownloadError(onRetry, Modifier.padding(padding))
            else -> Column(Modifier.fillMaxSize().padding(padding)) {
                WarmPageSearchField(
                    value = state.query, onValueChange = onQueryChanged,
                    placeholder = stringResource(R.string.downloads_search),
                    onClear = onClearQuery, clearLabel = stringResource(R.string.clear_action),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = theme.components.page.compactGutter).testTag("downloads-search"),
                )
                Row(
                    modifier = Modifier.padding(horizontal = theme.components.page.compactGutter, vertical = theme.spacing.oneAndHalf),
                    horizontalArrangement = Arrangement.spacedBy(theme.spacing.one),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f).testTag("downloads-storage").then(
                            if (onOpenStorage == null) Modifier else Modifier.clickable(onClick = onOpenStorage, role = Role.Button)
                                .heightIn(min = theme.components.controls.minimumTouchTarget)
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(theme.spacing.one),
                    ) {
                        Icon(Icons.Outlined.Storage, null, Modifier.size(theme.components.settings.iconSize), tint = theme.colors.textSecondary)
                        Text(
                            if (onOpenStorage == null) stringResource(R.string.downloads_used_space, downloadBytes(state.totalCompletedBytes))
                            else stringResource(R.string.offline_storage_title),
                            style = theme.typography.label, color = theme.colors.textSecondary,
                        )
                        if (onOpenStorage != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = theme.colors.textSecondary)
                    }
                    if (onSetDownloadMode != null) AutoDownloadButton(downloadMode, onSetDownloadMode)
                }
                LazyColumn(
                    modifier = Modifier.weight(1f).testTag("settings-page-scroll"),
                    contentPadding = PaddingValues(bottom = theme.components.page.contentBottomInset),
                ) {
                    if (state.books.isEmpty()) item {
                        WarmSettingsEmptyState(
                            title = stringResource(if (state.query.isBlank()) R.string.downloads_empty else R.string.downloads_search_empty),
                            modifier = Modifier.testTag("settings-empty"),
                        )
                    }
                    itemsIndexed(state.books, key = { _, book -> book.bookId }) { index, book ->
                        if (index > 0) DownloadDivider()
                        DownloadBookRow(book, cover = { cover(book) }) {
                            focusManager.clearFocus()
                            keyboard?.hide()
                            onOpenBook(book.bookId)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoDownloadButton(mode: OfflineDownloadMode, setMode: suspend (OfflineDownloadMode) -> Unit) {
    val theme = WarmPageThemeValues
    val scope = rememberCoroutineScope()
    var visible by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    TextButton(onClick = { visible = true; failed = false }) {
        Text(stringResource(R.string.download_settings), style = theme.typography.label)
    }
    if (visible) WarmPageActionSheet(
        title = stringResource(R.string.download_settings),
        onDismiss = { visible = false },
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            DownloadSettingsRows(mode, saving, failed) { value ->
                failed = false
                if (value != mode) {
                    saving = true
                    scope.launch {
                        try {
                            setMode(value)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            saving = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadSettingsRows(
    mode: OfflineDownloadMode,
    saving: Boolean,
    failed: Boolean,
    onModeChange: (OfflineDownloadMode) -> Unit,
) {
    val app = LocalContext.current.applicationContext as com.ermao.library.ErmaoLibraryApplication
    val updates by app.backgroundUpdates.state.collectAsState()
    val downloads = app.deviceDownloads
    val limit by downloads.limitGB.collectAsState()
    var choosingLimit by remember { mutableStateOf(false) }
    var choosingMode by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val unlimited = stringResource(R.string.download_unlimited)
    fun label(size: Long) = if (size == 0L) unlimited else "$size GB"
    val sizes = listOf(0L, 1L, 5L, 10L, 20L, 50L, 100L)
    val modes = OfflineDownloadMode.entries.map { value ->
        val title = when (value) {
            OfflineDownloadMode.OnDemand -> R.string.offline_on_demand
            OfflineDownloadMode.Current -> R.string.offline_current
            OfflineDownloadMode.CurrentAndNext -> R.string.offline_current_next
        }
        WarmSettingsChoice(value.name, value, stringResource(title))
    }
    WarmSettingsGroup {
        WarmSettingsSwitchRow(stringResource(R.string.download_wifi), updates.preferences.wifiOnly,
            downloads::setWifiOnly, supporting = stringResource(R.string.download_wifi_hint))
        WarmSettingsDivider()
        WarmSettingsNavigationRow(
            title = stringResource(R.string.download_limit),
            onClick = { choosingLimit = true },
            summary = stringResource(R.string.download_limit_hint),
            status = label(limit),
        )
        WarmSettingsDivider()
        WarmSettingsNavigationRow(
            title = stringResource(R.string.offline_downloads),
            onClick = { choosingMode = true },
            summary = stringResource(if (failed) R.string.offline_download_save_failed else R.string.offline_download_explanation),
            status = modes.first { it.value == mode }.label,
            enabled = !saving,
        )
    }
    if (choosingMode) WarmSettingsChoiceSheet(
        title = stringResource(R.string.offline_downloads),
        options = modes,
        selected = mode,
        onSelect = onModeChange,
        onDismissRequest = { choosingMode = false },
    )
    if (choosingLimit) {
        WarmSettingsChoiceSheet(
            title = stringResource(R.string.download_limit),
            options = sizes.map { WarmSettingsChoice<Long?>(it.toString(), it, label(it)) } +
                WarmSettingsChoice<Long?>("custom", null, stringResource(R.string.download_custom)),
            selected = limit.takeIf { it in sizes },
            onSelect = { size ->
                if (size == null) editing = true else downloads.setLimit(size)
            },
            onDismissRequest = { choosingLimit = false },
        )
    } else if (editing) {
        var custom by remember { mutableStateOf(if (limit in sizes) "" else limit.toString()) }
        val value = custom.toLongOrNull()?.takeIf { it in 1..Long.MAX_VALUE / 1_000_000_000L }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(stringResource(R.string.download_limit)) },
            text = {
                SettingsTextField(
                    value = custom, onValueChange = { custom = it },
                    label = stringResource(R.string.download_custom),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton(enabled = value != null, onClick = {
                    value?.let(downloads::setLimit)
                    editing = false
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun DownloadBookRow(book: DownloadedBookGroup, cover: @Composable () -> Unit, onClick: () -> Unit) {
    val theme = WarmPageThemeValues
    val copies = LocalOfflineCatalog.current.copies
    val counts = book.resources.map { resource ->
        val record = resource.artifacts.maxBy { it.updatedAtEpochMillis }.forCatalog(copies)
        val status = DownloadManagementPolicy.project(downloadManagementItem(record.resourceId, record, false, true)).status
        status to record.errorCode.takeIf { status == DownloadManagementStatus.Paused }
    }.groupingBy { it }.eachCount()
    val onlyStatus = counts.keys.singleOrNull()
    val summary = if (copies.book(book.bookId)?.status == com.ermao.library.shared.modules.offline.OfflineCopyStatus.Outdated) {
        stringResource(R.string.offline_outdated)
    } else if (onlyStatus != null) {
        downloadManagementStatusLabel(onlyStatus.first, onlyStatus.second)
    } else {
        val numbers = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0])
        counts.entries.sortedBy { it.key.first.ordinal }.map { (status, count) ->
            "${numbers.format(count)} ${downloadManagementStatusLabel(status.first, status.second)}"
        }.joinToString(" · ")
    }
    ContentListRow(
        title = book.title, cover = cover,
        modifier = Modifier.testTag("settings-row-book-${book.bookId}")
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.downloads_view_resources), onClick = onClick)
            .padding(horizontal = theme.components.page.compactGutter, vertical = theme.spacing.half),
        actions = {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                modifier = Modifier.size(theme.components.settings.trailingSlotWidth),
                tint = theme.colors.textTertiary,
            )
        },
    ) {
        DownloadAuthor(book)
        Row(horizontalArrangement = Arrangement.spacedBy(theme.spacing.half), verticalAlignment = Alignment.CenterVertically) {
            if (onlyStatus?.first == DownloadManagementStatus.Completed) DownloadCompleteIcon()
            Text(
                "${resourceCount(book)} · $summary",
                style = theme.typography.caption,
                color = theme.colors.textSecondary,
            )
        }
    }
}

@Composable
private fun DownloadAuthor(book: DownloadedBookGroup) {
    val author = AuthorDisplay.label(book.author)
    if (author.isNotEmpty()) {
        Text(author, style = WarmPageThemeValues.typography.label, color = WarmPageThemeValues.colors.textSecondary)
    }
}

@Composable
private fun resourceCount(book: DownloadedBookGroup): String =
    pluralStringResource(R.plurals.downloads_resource_count, book.resources.size, book.resources.size)

@Composable
private fun DownloadDivider() = HorizontalDivider(
    color = WarmPageThemeValues.colors.divider,
    modifier = Modifier.padding(horizontal = WarmPageThemeValues.components.page.compactGutter),
)

@Composable
fun DownloadedBookScreen(
    state: DownloadedBookUiState, onBack: () -> Unit, onOpenResource: (AndroidDownloadRecord) -> Unit,
    onAction: suspend (DownloadManagementAction, AndroidDownloadRecord) -> DownloadManagementResult,
    onRetry: () -> Unit, modifier: Modifier = Modifier,
    downloadMode: OfflineDownloadMode = OfflineDownloadMode.OnDemand,
    onSetDownloadMode: (suspend (OfflineDownloadMode) -> Unit)? = null,
    cover: @Composable (DownloadedBookGroup) -> Unit = { ContentListCoverPlaceholder() },
) {
    val theme = WarmPageThemeValues
    var pendingRemoval by remember { mutableStateOf<AndroidDownloadRecord?>(null) }
    var busy by remember { mutableStateOf(false) }
    var actionFailure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun perform(action: DownloadManagementAction, record: AndroidDownloadRecord) {
        if (busy) return
        busy = true
        actionFailure = null
        scope.launch {
            try {
                val result = onAction(action, record)
                if (result.outcome == DownloadManagementOutcome.Failed) actionFailure = result.failureCode ?: "DOWNLOAD_FAILED"
                if (action == DownloadManagementAction.Open && result.outcome == DownloadManagementOutcome.Completed) onOpenResource(record)
            } finally { busy = false }
        }
    }
    WarmSettingsScaffold(
        role = WarmSettingsScaffoldRole.Detail, title = stringResource(R.string.book_download_title),
        onBack = onBack, navigationContentDescription = stringResource(R.string.navigate_back),
        modifier = modifier.testTag("downloads-book"),
        topBarContainerColor = if (state.book != null && state.errorCode == null && !state.isLoading) bookPaperColor() else null,
    ) { padding ->
        val book = state.book
        when {
            state.isLoading -> DownloadLoading(Modifier.padding(padding))
            state.errorCode != null -> DownloadError(onRetry, Modifier.padding(padding))
            book == null -> WarmSettingsEmptyState(
                title = stringResource(R.string.downloads_unavailable_title), message = stringResource(R.string.downloads_unavailable_message),
                modifier = Modifier.padding(padding).testTag("settings-empty"),
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).testTag("settings-page-scroll"),
                contentPadding = PaddingValues(bottom = theme.components.page.contentBottomInset),
            ) {
                item {
                    BookIdentityLayout(
                        compactCoverWidth = theme.components.workDetail.directoryHeroCoverWidth,
                        modifier = Modifier.bookFrontispiece(horizontalBleed = theme.spacing.none)
                            .padding(theme.components.page.compactGutter),
                        cover = { coverModifier ->
                            Box(coverModifier.aspectRatio(theme.metrics.coverAspectRatio).clearAndSetSemantics { }) {
                                cover(book)
                            }
                        },
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
                            BookIdentityTitle(book.title, modifier = Modifier.semantics { heading() })
                            DownloadAuthor(book)
                            Text(resourceCount(book), style = theme.typography.caption, color = theme.colors.textSecondary)
                        }
                    }
                }
                actionFailure?.let { code -> item {
                    Text(downloadFailureSummary(code), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(theme.components.page.compactGutter).testTag("downloads-action-error"))
                } }
                val files = book.artifacts
                val layout = if (files.size == 1) DownloadResourceLayout.SingleFile else DownloadResourceLayout.FileList
                items(files, key = AndroidDownloadRecord::taskId) { stored ->
                    val record = stored.forCatalog(LocalOfflineCatalog.current.copies)
                    val management = DownloadManagementPolicy.project(downloadManagementItem(record.resourceId, record, false, true))
                    DownloadDivider()
                    DownloadResourceRow(
                        resourceId = record.resourceId, resourceTitle = record.resourceTitle,
                        format = record.format, sizeBytes = record.expectedBytes, management = management, record = record,
                        depth = 0, selectionMode = false, selected = false, isSubmitting = busy, onToggleSelection = {},
                        onSubmitAction = { perform(it, record) }, onRequestRemoval = { pendingRemoval = record },
                        onOpenDownloaded = { perform(DownloadManagementAction.Open, it) },
                        modifier = Modifier.testTag("settings-row-resource-${record.assetId}"),
                        layout = layout,
                    )
                }
            }
        }
    }
    pendingRemoval?.let { record ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null }, title = { Text(stringResource(R.string.downloads_remove_title)) },
            text = { Text(stringResource(R.string.downloads_remove_message, record.resourceTitle)) },
            confirmButton = {
                OutlinedButton(onClick = { pendingRemoval = null; perform(DownloadManagementAction.Remove, record) }) {
                    Icon(Icons.Outlined.Delete, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.downloads_remove_action))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingRemoval = null }) {
                    Icon(Icons.Outlined.Close, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.cancel_action))
                }
            },
        )
    }
}

@Composable
internal fun DownloadLoading(modifier: Modifier) = WarmSettingsContentState(
    kind = WarmSettingsContentStateKind.Loading, title = stringResource(R.string.content_loading_title),
    message = stringResource(R.string.downloads_loading), modifier = modifier,
)
@Composable
internal fun DownloadError(onRetry: () -> Unit, modifier: Modifier) = WarmSettingsContentState(
    kind = WarmSettingsContentStateKind.Error, title = stringResource(R.string.content_error_title),
    message = stringResource(R.string.downloads_error), actionLabel = stringResource(R.string.retry_action),
    onAction = onRetry, modifier = modifier,
)
@Composable
internal fun downloadFailureSummary(errorCode: String?): String = stringResource(
    when (errorCode) {
        "DOWNLOAD_USAGE_FAILED" -> R.string.downloads_error
        "DOWNLOAD_INTERRUPTED" -> R.string.downloads_failed_interrupted
        "INSUFFICIENT_SPACE", "DOWNLOAD_INSUFFICIENT_SPACE", "DOWNLOAD_STORAGE_FAILURE" -> R.string.downloads_failed_storage
        "ASSET_VERSION_CHANGED" -> R.string.reader_error_publication_changed
        "OFFLINE_UPDATE_NEEDED" -> R.string.offline_update_hint
        "NETWORK_UNAVAILABLE", "TIMEOUT", "SERVICE_UNAVAILABLE", "SERVER_FAILURE" -> R.string.downloads_failed_network
        else -> R.string.downloads_failed_generic
    },
)
