package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.features.downloads.AccountDownloads
import com.ermao.library.features.downloads.DownloadStatus
import com.ermao.library.features.reader.application.ReaderTocNode
import com.ermao.library.shared.modules.reader.ReaderNavigationTarget
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetInvalid
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.shared.modules.reader.ReaderVolume
import com.ermao.library.shared.modules.reader.ReaderVolumeChapters
import com.ermao.library.shared.modules.reader.ReaderVolumeDirectory
import com.ermao.library.shared.modules.reader.ReaderVolumeList
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.NumberFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ReaderVolumes(
    val currentId: String,
    val downloads: AccountDownloads,
    private val directory: ReaderVolumeDirectory,
    private val read: (String) -> String?,
    private val save: (String, String?) -> Unit,
    private val open: (String, ReaderNavigationTarget?) -> Unit,
) {
    var list by mutableStateOf<ReaderVolumeList?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var switching by mutableStateOf(false)
        private set
    var switchFailed by mutableStateOf(false)
    private val loading = Mutex()
    val index: Int get() = list?.currentIndex(currentId) ?: -1
    val previous: ReaderVolume? get() = list?.entries?.getOrNull(index - 1)
    val next: ReaderVolume? get() = if (index < 0) null else list?.entries?.getOrNull(index + 1)
    val multiple: Boolean get() = previous != null || next != null

    suspend fun load() = loading.withLock {
        if (list != null) return@withLock
        failed = false
        val key = directory.bookId
        try {
            val result = directory.volumes(read(key))
            save(key, result?.serialize())
            list = result
            failed = result == null
            if (result != null && multiple) downloads.refreshLocalArtifactFacts(result.entries.map { it.id }.toSet())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }

    suspend fun chapters(id: String, page: Int): ReaderVolumeChapters? {
        val key = listOf(directory.bookId, id, page).joinToString("\u0000")
        return try {
            val result = directory.chapters(id, page, read(key))
            save(key, result?.serialize())
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    fun select(id: String, target: ReaderNavigationTarget? = null) {
        if (switching || id == currentId || list?.entries?.none { it.id == id } != false) return
        switching = true
        switchFailed = false
        open(id, target)
    }

    fun stayed(error: Boolean) {
        switching = false
        switchFailed = error
    }
}

private fun volumeProgress(percent: Double) = NumberFormat.getPercentInstance().apply {
    maximumFractionDigits = 1
}.format(percent / 100.0)

@Composable
private fun VolumePreparation(downloads: AccountDownloads, id: String) {
    val theme = WarmPageThemeValues
    val records by downloads.recordsByResource.collectAsStateWithLifecycle()
    val failures by downloads.failureByResource.collectAsStateWithLifecycle()
    val active by downloads.activeResourceIds.collectAsStateWithLifecycle()
    val record = records[id]
    when {
        record?.status == DownloadStatus.Completed && record.verified ->
            Text(stringResource(R.string.reader_toc_offline), color = theme.colors.textSecondary, style = theme.typography.caption)
        id in active -> {
            val total = record?.expectedBytes ?: 0L
            if (record != null && total > 0) Text(volumeProgress(record.transferredBytes * 100.0 / total), style = theme.typography.caption)
            else CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            ReaderPanelIconButton(stringResource(R.string.reader_toc_cancel), Icons.Default.Close) {
                downloads.cancelDownload(id)
            }
        }
        failures.containsKey(id) || record?.status == DownloadStatus.FailedRetryable || record?.status == DownloadStatus.FailedTerminal ->
            ReaderPanelIconButton(stringResource(R.string.reader_toc_retry), Icons.Outlined.Refresh) {
                downloads.requestDownload(id)
            }
        else -> ReaderPanelIconButton(stringResource(R.string.reader_toc_download), Icons.Default.Download) {
            downloads.requestDownload(id)
        }
    }
}

@Composable
internal fun ReaderVolumeListPanel(
    volumes: ReaderVolumes,
    progress: Double?,
    currentEntries: List<ReaderTocNode>,
    onSelect: (ReaderTocEntry) -> Unit,
) {
    val theme = WarmPageThemeValues
    val colors = theme.colors
    val list = volumes.list
    var request by remember { mutableIntStateOf(0) }
    if (list == null) {
        LaunchedEffect(request) { volumes.load() }
        if (volumes.failed) TextButton(onClick = { request++ }) { Text(stringResource(R.string.reader_toc_preview_failed)) }
        else Text(stringResource(R.string.reader_toc_loading), color = colors.textSecondary)
        return
    }
    val active = volumes.index
    val state = rememberLazyListState(initialFirstVisibleItemIndex = active.coerceAtLeast(0))
    var expanded by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableIntStateOf(1) }
    var chapters by remember { mutableStateOf<ReaderVolumeChapters?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(expanded, page, request) {
        val id = expanded ?: return@LaunchedEffect
        if (id == volumes.currentId) return@LaunchedEffect
        failed = false
        chapters = null
        val result = volumes.chapters(id, page)
        if (id == expanded && (result == null || result.page == page)) {
            chapters = result
            failed = result == null
        }
    }
    val currentPercent = progress ?: list.entries.getOrNull(active)?.progressPercent ?: 0.0
    val total = list.percent(volumes.currentId, currentPercent)
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            ReaderPanelTool(R.string.reader_toc_previous, Icons.AutoMirrored.Filled.ArrowBack, Modifier.weight(1f),
                enabled = volumes.previous != null && !volumes.switching) { volumes.previous?.let { volumes.select(it.id) } }
            Text(stringResource(R.string.reader_toc_work) + " " + volumeProgress(total), style = theme.typography.caption, color = colors.textSecondary)
            ReaderPanelTool(R.string.reader_toc_next, Icons.AutoMirrored.Filled.ArrowForward, Modifier.weight(1f),
                enabled = volumes.next != null && !volumes.switching) { volumes.next?.let { volumes.select(it.id) } }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = state) {
            list.entries.forEachIndexed { index, volume ->
                val current = index == active
                val shown = expanded == volume.id
                item(key = "volume-" + volume.id) {
                    if (index > 0) ReaderSettingDivider()
                    Row(Modifier.fillMaxWidth().readerGroupSurface(index == 0, index == list.entries.lastIndex, current)
                        .heightIn(min = Metrics.SettingRowHeight.dp), verticalAlignment = Alignment.CenterVertically) {
                        fun toggle() {
                            expanded = if (shown) null else volume.id
                            page = 1
                            chapters = null
                            failed = false
                        }
                        IconButton(onClick = ::toggle) {
                            Icon(if (shown) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, tint = colors.textSecondary,
                                modifier = Modifier.size(Metrics.SettingChevronSize.dp), contentDescription = stringResource(if (shown) R.string.reader_toc_hide_contents else R.string.reader_toc_open_contents))
                        }
                        Column(Modifier.weight(1f).clickable(enabled = !volumes.switching) {
                            if (current) toggle() else volumes.select(volume.id)
                        }.heightIn(min = READER_ANDROID_TOUCH_TARGET).padding(vertical = theme.spacing.one)) {
                            Text(volume.title, style = theme.typography.callout, color = if (current) colors.actionAccent else colors.textPrimary,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (current) stringResource(R.string.reader_toc_current_volume) + " · " + volumeProgress(currentPercent)
                                else volumeProgress(volume.progressPercent), color = colors.textSecondary, style = theme.typography.caption)
                        }
                        VolumePreparation(volumes.downloads, volume.id)
                    }
                }
                if (!shown) return@forEachIndexed
                if (current && currentEntries.isNotEmpty()) {
                    items(currentEntries, key = { "active-" + it.entry.id }) { node ->
                        VolumeChapter(node.entry.title, node.depth, node.entry.target !is ReaderNavigationTargetInvalid) { onSelect(node.entry) }
                    }
                } else if (current || chapters?.entries?.isEmpty() == true) {
                    item { Text(stringResource(R.string.reader_contents_empty), color = colors.textSecondary) }
                } else if (failed) {
                    item { TextButton(onClick = { request++ }) { Text(stringResource(R.string.reader_toc_preview_failed)) } }
                } else if (chapters == null) {
                    item { Text(stringResource(R.string.reader_toc_loading), color = colors.textSecondary) }
                } else {
                    val preview = chapters ?: return@forEachIndexed
                    items(preview.entries, key = { "preview-" + it.id }) { chapter ->
                        val target = chapter.target()
                        VolumeChapter(chapter.title, chapter.depth, target != null && !volumes.switching) { volumes.select(volume.id, target) }
                    }
                    if (preview.totalPages > 1) item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                            TextButton(enabled = page > 1, onClick = { page-- }) { Text(stringResource(R.string.reader_previous)) }
                            Text("$page / ${preview.totalPages}", color = colors.textSecondary)
                            TextButton(enabled = page < preview.totalPages, onClick = { page++ }) { Text(stringResource(R.string.reader_next)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VolumeChapter(title: String, depth: Int, enabled: Boolean, select: () -> Unit) {
    val theme = WarmPageThemeValues
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = select)
        .heightIn(min = Metrics.SettingRowHeight.dp)
        .padding(start = (32 + depth * 16).dp.coerceAtMost(96.dp), end = theme.spacing.one),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
        Icon(settingIcon("Chapters"), null, Modifier.size(Metrics.SettingIconSize.dp), tint = theme.colors.textSecondary)
        Text(title, color = if (enabled) theme.colors.textPrimary else theme.colors.textSecondary, style = theme.typography.callout,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ReaderVolumePrompts(volumes: ReaderVolumes, atEnd: Boolean) {
    var dismissed by remember(atEnd) { mutableStateOf(false) }
    LaunchedEffect(volumes, atEnd) { if (atEnd) volumes.load() }
    val next = volumes.next
    if (volumes.switchFailed) {
        AlertDialog(onDismissRequest = { volumes.switchFailed = false },
            text = { Text(stringResource(R.string.reader_toc_volume_failed)) },
            confirmButton = { TextButton(onClick = { volumes.switchFailed = false }) { Text(stringResource(R.string.reader_done)) } })
    } else if (atEnd && !dismissed && next != null) {
        ReaderActionSheet(stringResource(R.string.reader_toc_read_next), { dismissed = true }) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(next.title, Modifier.weight(1f))
                    VolumePreparation(volumes.downloads, next.id)
                }
                ReaderActionRow {
                    ReaderActionButton(stringResource(R.string.reader_toc_stay), Icons.Default.Close) { dismissed = true }
                    ReaderActionButton(stringResource(R.string.reader_toc_read_next), Icons.AutoMirrored.Filled.MenuBook, enabled = !volumes.switching) {
                        dismissed = true
                        volumes.select(next.id)
                    }
                }
            }
        }
    }
}
