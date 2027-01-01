package com.ermao.library.features.downloads.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.ermao.library.R
import com.ermao.library.features.content.ui.LocalOfflineCatalog
import com.ermao.library.features.downloads.downloadBytes
import com.ermao.library.shared.modules.offline.OfflineCache
import com.ermao.library.shared.modules.offline.OfflineStorage
import com.ermao.library.shared.modules.offline.OfflineStorageGroup
import com.ermao.library.ui.components.*
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class GroupBy { Book, Shelf, Library }
private class Removal(val message: String, val cache: Boolean, val execute: suspend () -> Boolean)

@Composable
internal fun StorageScreen(
    onBack: () -> Unit,
    load: suspend () -> OfflineStorage,
    clear: suspend (OfflineCache) -> Unit,
    remove: suspend (OfflineStorageGroup) -> Boolean,
) {
    val theme = WarmPageThemeValues
    val scope = rememberCoroutineScope()
    val catalog = LocalOfflineCatalog.current
    var grouping by rememberSaveable { mutableStateOf(GroupBy.Book) }
    var snapshot by remember(catalog.namespace) { mutableStateOf<OfflineStorage?>(null) }
    var pending by remember(catalog.namespace) { mutableStateOf<Removal?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var incomplete by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(catalog.namespace, catalog.copies, revision, busy) {
        if (busy) return@LaunchedEffect
        failed = false
        try {
            snapshot = load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    WarmSettingsScaffold(
        role = WarmSettingsScaffoldRole.Detail, title = stringResource(R.string.offline_storage_title),
        onBack = onBack, modifier = Modifier.testTag("offline-storage"),
        actions = {
            IconButton(onClick = { revision++ }, enabled = !busy) {
                Icon(Icons.Outlined.Refresh, stringResource(R.string.shelves_refresh))
            }
        },
    ) { padding ->
        val data = snapshot
        when {
            failed -> DownloadError({ revision++ }, Modifier.padding(padding))
            data == null -> DownloadLoading(Modifier.padding(padding))
            else -> {
                val groups = when (grouping) {
                    GroupBy.Book -> data.books
                    GroupBy.Shelf -> data.shelves
                    GroupBy.Library -> data.libraries
                }
                val inset = Modifier.padding(horizontal = theme.components.settings.horizontalInset)
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding).testTag("offline-storage-list"),
                    contentPadding = PaddingValues(bottom = theme.components.page.contentBottomInset),
                ) {
                    item {
                        WarmSettingsSection(null) {
                            WarmSettingsValueRow(stringResource(R.string.offline_storage_total), downloadBytes(data.total))
                            WarmSettingsDivider()
                            WarmSettingsValueRow(stringResource(R.string.offline_storage_ebooks), downloadBytes(data.ebooks))
                            WarmSettingsDivider()
                            WarmSettingsValueRow(stringResource(R.string.offline_storage_comics), downloadBytes(data.comics))
                            WarmSettingsDivider()
                            WarmSettingsValueRow(stringResource(R.string.offline_storage_audio), downloadBytes(data.audio))
                            if (data.partial > 0) {
                                WarmSettingsDivider()
                                WarmSettingsValueRow(stringResource(R.string.offline_storage_incomplete), downloadBytes(data.partial))
                            }
                        }
                    }
                    item {
                        WarmSettingsSection(stringResource(R.string.offline_storage_caches)) {
                            OfflineCache.entries.forEach { kind ->
                                val covers = kind == OfflineCache.Covers
                                val bytes = if (covers) data.covers else data.navigation
                                val size = downloadBytes(bytes)
                                val message = stringResource(
                                    if (covers) R.string.offline_storage_clear_covers else R.string.offline_storage_clear_navigation, size,
                                )
                                if (!covers) WarmSettingsDivider()
                                WarmSettingsValueRow(
                                    stringResource(if (covers) R.string.offline_storage_covers else R.string.offline_storage_navigation),
                                    size, enabled = !busy && bytes > 0, trailingIcon = Icons.Outlined.Delete,
                                    trailingLabel = stringResource(R.string.offline_storage_clear),
                                    onClick = { pending = Removal(message, true) { clear(kind); true } },
                                )
                            }
                        }
                    }
                    item {
                        Text(
                            stringResource(R.string.offline_storage_manage), style = theme.typography.sectionTitle,
                            color = theme.colors.textPrimary, modifier = inset.padding(top = theme.components.settings.sectionSpacing),
                        )
                        WarmPageSegmentedControl(
                            options = listOf(
                                WarmPageChoice(GroupBy.Book, stringResource(R.string.offline_storage_books)),
                                WarmPageChoice(GroupBy.Shelf, stringResource(R.string.offline_storage_shelves)),
                                WarmPageChoice(GroupBy.Library, stringResource(R.string.offline_storage_libraries)),
                            ),
                            selected = grouping, onSelect = { grouping = it }, modifier = inset.fillMaxWidth(),
                        )
                        Text(
                            stringResource(if (groups.isEmpty()) R.string.offline_storage_empty else R.string.offline_storage_description),
                            style = theme.typography.caption, color = theme.colors.textSecondary,
                            modifier = inset.padding(vertical = theme.spacing.one),
                        )
                    }
                    items(groups, key = { grouping.name + it.key }) { group ->
                        val name = group.name.ifBlank { stringResource(R.string.offline_storage_unknown) }
                        val size = downloadBytes(group.bytes)
                        val message = stringResource(R.string.offline_storage_remove, name, group.count, size)
                        WarmSettingsValueRow(
                            name, size, enabled = !busy, trailingIcon = Icons.Outlined.Delete,
                            trailingLabel = stringResource(R.string.downloads_remove_action),
                            onClick = { pending = Removal(message, false) { remove(group) } },
                        )
                        WarmSettingsDivider()
                    }
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(padding))
    }
    pending?.let { action ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(if (action.cache) R.string.offline_storage_clear else R.string.downloads_remove_title)) },
            text = { Text(action.message) },
            confirmButton = {
                OutlinedButton(onClick = {
                    pending = null
                    busy = true
                    scope.launch {
                        try {
                            incomplete = !action.execute()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            incomplete = true
                        } finally {
                            busy = false
                            revision++
                        }
                    }
                }) { Text(stringResource(if (action.cache) R.string.offline_storage_clear else R.string.downloads_remove_action)) }
            },
            dismissButton = { OutlinedButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel_action)) } },
        )
    }
    if (incomplete) AlertDialog(
        onDismissRequest = { incomplete = false },
        text = { Text(stringResource(R.string.offline_storage_incomplete_result)) },
        confirmButton = { TextButton(onClick = { incomplete = false }) { Text(stringResource(android.R.string.ok)) } },
    )
}
