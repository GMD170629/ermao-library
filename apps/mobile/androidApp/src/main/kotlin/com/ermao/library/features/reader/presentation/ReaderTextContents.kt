package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.features.reader.application.ReaderDirectory
import com.ermao.library.features.reader.application.ReaderTextNavigation
import com.ermao.library.features.reader.application.ReaderTocNode
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetInvalid
import com.ermao.library.shared.modules.reader.ReaderOutline
import com.ermao.library.shared.modules.reader.ReaderOutlineEntry
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.ermao.library.ui.components.WarmPageToolbarIcon

private fun ReaderDirectory.title() = when (this) {
    ReaderDirectory.Chapters -> R.string.reader_toc_chapters
    ReaderDirectory.Pages -> R.string.reader_toc_pages
    ReaderDirectory.Illustrations -> R.string.reader_toc_illustrations
    ReaderDirectory.Tables -> R.string.reader_toc_tables
    ReaderDirectory.Audio -> R.string.reader_toc_audio
    ReaderDirectory.Video -> R.string.reader_toc_video
    ReaderDirectory.Volumes -> R.string.reader_toc_volumes
}

@Composable
internal fun ReaderTextContents(
    entries: List<ReaderTocNode>,
    navigation: ReaderTextNavigation?,
    currentId: String?,
    ready: Boolean,
    pending: String?,
    failed: Boolean,
    onSelect: (ReaderTocEntry) -> Unit,
    volumes: ReaderVolumes?,
    progress: Double?,
    notebook: com.ermao.library.shared.modules.reader.ReaderNotebookState? = null,
) {
    val counts = remember(notebook) { notebook?.notes.orEmpty().groupingBy { it.value.chapter }.eachCount() }
    val theme = WarmPageThemeValues
    val colors = theme.colors
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val consulting = navigation?.visit?.collectAsStateWithLifecycle()?.value?.consulting == true
    val visited = navigation?.visited?.collectAsStateWithLifecycle()?.value.orEmpty()
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(ReaderDirectory.Chapters) }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(volumes) { if (navigation != null) volumes?.load() }
    val options = buildList {
        if (entries.isNotEmpty()) add(ReaderDirectory.Chapters)
        if (volumes != null && (volumes.multiple || volumes.failed)) add(ReaderDirectory.Volumes)
        if (navigation != null) addAll(navigation.directories.keys)
    }
    val section = selected.takeIf { it in options } ?: options.firstOrNull() ?: ReaderDirectory.Chapters
    val volumeSection = section == ReaderDirectory.Volumes && volumes != null
    val nodes = if (section == ReaderDirectory.Chapters) entries else navigation?.directories?.get(section).orEmpty()
    val outline = remember(nodes) {
        ReaderOutline(nodes.map { ReaderOutlineEntry(it.entry.id, it.entry.title, it.depth, it.entry.target !is ReaderNavigationTargetInvalid) })
    }
    var folded by remember(nodes) { mutableStateOf(emptySet<String>()) }
    val visible = remember(outline, folded, query) { outline.visible(query, folded) }
    val current = remember(nodes, currentId) { nodes.indexOfFirst { it.entry.id == currentId } }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = current.coerceAtLeast(0))
    var request by remember { mutableIntStateOf(0) }
    var positioned by remember(nodes) { mutableStateOf(false) }
    LaunchedEffect(query, section) {
        if (query.isNotEmpty() || section != ReaderDirectory.Chapters) list.scrollToItem(0)
    }
    LaunchedEffect(ready, current, request, query, section) {
        if (!ready || current < 0 || positioned || query.isNotEmpty() || section != ReaderDirectory.Chapters) return@LaunchedEffect
        val index = visible.indexOf(current)
        if (index < 0) return@LaunchedEffect
        snapshotFlow { list.layoutInfo.viewportEndOffset > 0 }.first { it }
        list.scrollToItem(index)
        val layout = list.layoutInfo
        layout.visibleItemsInfo.firstOrNull { it.key == currentId }?.let { row ->
            list.scrollBy(row.offset - (layout.viewportStartOffset + layout.viewportEndOffset - row.size) / 2f)
        }
        positioned = true
    }
    fun select(node: ReaderTocNode) {
        focus.clearFocus()
        onSelect(node.entry)
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (navigation != null && options.size > 1) {
                WarmPageToolbarIcon(settingIcon(section.name), stringResource(section.title()),
                    onClick = { menu = true }, modifier = Modifier.testTag("reader-directory"))
                if (menu) ReaderActionSheet(stringResource(R.string.reader_toc_directory),
                    { menu = false }) {
                    ReaderSettingGroup(Modifier.verticalScroll(rememberScrollState())) {
                        options.forEachIndexed { index, choice ->
                            if (index > 0) ReaderSettingDivider()
                            ReaderSettingOption(choice.name, stringResource(choice.title()), choice == section) {
                                menu = false
                                if (choice != section) {
                                    focus.clearFocus()
                                    query = ""
                                    selected = choice
                                }
                            }
                        }
                    }
                }
            }
            if (!volumeSection && nodes.isNotEmpty()) {
                ReaderFindField(query,
                    if (section == ReaderDirectory.Chapters) R.string.reader_toc_search else R.string.reader_toc_search_item,
                    { query = it }, Modifier.weight(1f).testTag("reader-toc-search"), clearLabel = R.string.reader_toc_clear,
                ) {
                    val found = visible.singleOrNull()?.let(nodes::get)
                    if (found != null && found.entry.target !is ReaderNavigationTargetInvalid) select(found)
                }
                if (outline.branches.isNotEmpty() && query.isEmpty()) {
                    val collapsed = folded.size == outline.branches.size
                    WarmPageToolbarIcon(
                        if (collapsed) Icons.Filled.UnfoldMore else Icons.Filled.UnfoldLess,
                        stringResource(if (collapsed) R.string.reader_toc_expand_all else R.string.reader_toc_collapse_all),
                        onClick = { folded = if (collapsed) emptySet() else outline.branches.toSet() },
                    )
                }
                if (current >= 0) WarmPageToolbarIcon(
                    Icons.Filled.MyLocation, stringResource(R.string.reader_toc_current),
                    onClick = {
                        focus.clearFocus()
                        folded = folded - outline.ancestors(current).toSet()
                        query = ""
                        positioned = false
                        request++
                    },
                )
            }
        }
        if (volumeSection) {
            ReaderVolumeListPanel(volumes, if (consulting) null else progress, entries) { onSelect(it) }
            return@Column
        }
        if (failed) Text(stringResource(R.string.reader_navigation_failed), style = theme.typography.callout, color = colors.textPrimary)
        val centering = ready && !positioned && current >= 0 && query.isEmpty() && section == ReaderDirectory.Chapters && current in visible
        LazyColumn(Modifier.fillMaxWidth().weight(1f).alpha(if (centering) 0f else 1f)
            .testTag(READER_CONTENTS_LIST_TEST_TAG), state = list) {
            if (visible.isEmpty()) item {
                ReaderPanelEmpty(if (query.isEmpty()) settingIcon(section.name) else Icons.Outlined.Search,
                    if (query.isEmpty()) R.string.reader_contents_empty else R.string.reader_toc_no_matches)
            }
            itemsIndexed(visible, key = { _, index -> nodes[index].entry.id }) { position, index ->
                val node = nodes[index]
                val id = node.entry.id
                val branch = id in outline.branches
                val isCurrent = id == currentId
                val target = node.entry.target !is ReaderNavigationTargetInvalid
                fun toggle() {
                    folded = if (id in folded || query.isNotEmpty()) folded - id else folded + id
                    if (query.isNotEmpty()) {
                        folded = folded - outline.ancestors(index).toSet()
                        query = ""
                        scope.launch { list.scrollToItem(outline.visible("", folded).indexOf(index).coerceAtLeast(0)) }
                    }
                }
                val tint = if (isCurrent) colors.actionAccent else colors.textSecondary
                Column(Modifier.fillMaxWidth().readerGroupSurface(position == 0, position == visible.lastIndex, isCurrent)) {
                    if (position > 0) ReaderSettingDivider()
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(start = if (query.isEmpty()) (node.depth * 16).dp.coerceAtMost(96.dp) else 0.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.weight(1f).selectable(selected = isCurrent, enabled = pending == null && (target || branch),
                                role = Role.Button) { if (target) select(node) else toggle() }
                                .testTag("reader-toc:" + id).heightIn(min = Metrics.SettingRowHeight.dp)
                                .padding(horizontal = theme.spacing.oneAndHalf, vertical = theme.spacing.one),
                            horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(settingIcon(section.name), null, Modifier.size(Metrics.SettingIconSize.dp), tint = tint)
                            Text(node.entry.title, Modifier.weight(1f),
                                style = if (isCurrent || branch) theme.typography.callout.copy(fontWeight = FontWeight.SemiBold)
                                    else theme.typography.callout,
                                color = if (isCurrent) colors.actionAccent else colors.textPrimary,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (section == ReaderDirectory.Chapters) counts[node.entry.title]?.let { count ->
                                val value = java.text.NumberFormat.getIntegerInstance().format(count)
                                val label = stringResource(R.string.reader_notes_booknotes).replace("{count}", value)
                                Row(Modifier.clearAndSetSemantics { contentDescription = label },
                                    horizontalArrangement = Arrangement.spacedBy(theme.spacing.half),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.AutoMirrored.Outlined.Notes, null, Modifier.size(Metrics.SettingCheckSize.dp), tint = tint)
                                    Text(value, style = theme.typography.caption, color = tint)
                                }
                            }
                            when {
                                pending == id -> CircularProgressIndicator(Modifier.size(Metrics.SettingIconSize.dp), strokeWidth = 2.dp)
                                isCurrent -> Icon(Icons.Filled.Check, null, Modifier.size(Metrics.SettingCheckSize.dp), tint = tint)
                                id in visited -> Text(stringResource(R.string.reader_toc_visited),
                                    style = theme.typography.caption, color = colors.textSecondary)
                            }
                        }
                        if (branch && query.isEmpty()) {
                            IconButton(onClick = ::toggle, modifier = Modifier.size(READER_ANDROID_TOUCH_TARGET)) {
                                Icon(if (id in folded) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.Filled.ExpandMore,
                                    stringResource(if (id in folded) R.string.reader_toc_expand else R.string.reader_toc_fold),
                                    modifier = Modifier.size(Metrics.SettingChevronSize.dp), tint = tint)
                            }
                        }
                    }
                }
            }
        }
    }
}
