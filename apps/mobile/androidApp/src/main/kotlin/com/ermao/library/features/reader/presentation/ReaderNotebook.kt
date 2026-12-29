package com.ermao.library.features.reader.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.features.reader.application.ReaderNotesSnapshot
import com.ermao.library.features.reader.application.ReaderTextTools
import com.ermao.library.shared.core.feedback.OperationFeedbackKind
import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderMarks
import com.ermao.library.shared.modules.reader.ReaderNoteEntry
import com.ermao.library.shared.modules.reader.ReaderNoteLibrary
import com.ermao.library.shared.modules.reader.ReaderNoteShelf
import com.ermao.library.ui.components.WarmPageActionMenu
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.components.WarmPageMenuAction
import com.ermao.library.ui.components.WarmPageMenuItem
import com.ermao.library.ui.components.WarmPageMenuOption
import com.ermao.library.ui.components.WarmPagePopup
import com.ermao.library.ui.components.WarmPageSingleChoiceMenu
import com.ermao.library.ui.components.WarmPageSnackbarHost
import com.ermao.library.ui.components.WarmSettingsScaffold
import com.ermao.library.ui.components.WarmSettingsScaffoldRole
import com.ermao.library.ui.components.showFeedback
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.DateFormat
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

internal fun noteColor(value: String) = Color(ReaderMarks.tint(value).toColorInt())

internal fun noteLabel(value: String): Int = when (value) {
    "yellow" -> R.string.reader_notes_yellow
    "green" -> R.string.reader_notes_green
    "blue" -> R.string.reader_notes_blue
    "pink" -> R.string.reader_notes_pink
    "purple" -> R.string.reader_notes_purple
    "highlight" -> R.string.reader_notes_highlight
    "underline" -> R.string.reader_notes_underline
    "wavy" -> R.string.reader_notes_wavy
    else -> R.string.reader_notes_strike
}

private fun noteDate(millis: Long, locale: java.util.Locale) =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(millis))

@Composable
internal fun ReaderBookmarkList(
    tools: ReaderTextTools?,
    bookmarks: List<ReaderBookmark>,
    onJump: (String) -> Unit,
    onRename: (String, String) -> Boolean,
    onRemove: (String) -> Unit,
    comicPage: Int? = null,
    pdfPages: Map<String, Int> = emptyMap(),
    pdfPage: Int? = null,
    action: @Composable () -> Unit,
) {
    val theme = WarmPageThemeValues
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<ReaderBookmark?>(null) }
    val locale = LocalResources.current.configuration.locales[0]
    val searchable = tools != null || pdfPage != null || pdfPages.isNotEmpty()
    val rows = remember(tools, bookmarks) {
        bookmarks.map { it to tools?.bookmarkQuote(it.position.locator.canonicalJson).orEmpty() }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
        if (searchable) ReaderFindField(query,
            if (pdfPage != null || pdfPages.isNotEmpty()) R.string.reader_pdf_bookmark_filter else R.string.reader_notes_bookmark_filter,
            { query = it }, Modifier.weight(1f))
        Box(if (!searchable) Modifier.fillMaxWidth() else Modifier.widthIn(max = 166.dp), contentAlignment = Alignment.Center) {
            action()
        }
    }
    val filtered = rows.filter { (bookmark, quote) ->
        val page = pdfPages[bookmark.id]
        val term = query.trim()
        if (page != null) bookmark.label.contains(term, true) || (page + 1).toString().contains(term)
        else listOf(bookmark.label, bookmark.position.presentation.chapter?.title.orEmpty(), quote).any { it.contains(term, true) }
    }
    val list = rememberLazyListState()
    LaunchedEffect(list) { snapshotFlow { query }.drop(1).collect { list.scrollToItem(0) } }
    LazyColumn(Modifier.fillMaxWidth(), state = list) {
        if (filtered.isEmpty()) item {
            ReaderPanelEmpty(Icons.Outlined.Search, R.string.reader_notes_no_bookmarks)
        }
        itemsIndexed(filtered, key = { _, item -> item.first.id }) { index, (bookmark, quote) ->
            val page = bookmark.comicPage?.pageIndex
            val pdf = pdfPages[bookmark.id]
            val active = (page != null && comicPage == page) || (pdf != null && pdfPage == pdf)
            val number = page?.let { stringResource(R.string.reader_comic_page, it + 1) }
                ?: pdf?.let { stringResource(R.string.reader_pdf_page, it + 1) }
            val title = when {
                page != null -> bookmark.comicName ?: number.orEmpty()
                pdf != null && (bookmark.label.isBlank() || bookmark.label == (pdf + 1).toString()) -> number.orEmpty()
                else -> bookmark.label
            }
            Column(Modifier.fillMaxWidth().readerGroupSurface(index == 0, index == filtered.lastIndex, active)) {
                if (index > 0) ReaderSettingDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).clickable { onJump(bookmark.id) }.semantics { if (number != null) selected = active }
                            .heightIn(min = Metrics.SettingRowHeight.dp).padding(theme.spacing.oneAndHalf),
                        horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
                    ) {
                        Icon(Icons.Outlined.Bookmark, null, Modifier.padding(top = 2.dp).size(Metrics.SettingIconSize.dp),
                            tint = if (active) theme.colors.actionAccent else theme.colors.textSecondary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
                            Text(title, style = theme.typography.callout, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val excerpt = quote.trim().takeUnless { it.isEmpty() || it == bookmark.label.trim() }
                            if (excerpt != null) Text(excerpt, style = theme.typography.label,
                                color = theme.colors.textSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            val date = remember(bookmark.createdAt, locale) {
                                runCatching { noteDate(Instant.parse(bookmark.createdAt).toEpochMilli(), locale) }.getOrNull()
                            }
                            val chapter = bookmark.position.presentation.chapter?.title?.takeUnless {
                                it == bookmark.label || it == excerpt
                            }
                            val progress = stringResource(R.string.reader_progress_percent, bookmark.displayPercent.toInt())
                            Text(listOfNotNull(number?.takeUnless { it == title }, chapter, progress, date).joinToString(" · "),
                                style = theme.typography.caption, color = theme.colors.textSecondary)
                        }
                    }
                    if (searchable || page != null) ReaderPanelIconButton(
                        stringResource(if (page != null) R.string.reader_comic_bookmark_rename else R.string.reader_notes_bookmark_rename), Icons.Default.Edit,
                    ) { editing = bookmark }
                    ReaderPanelIconButton(stringResource(R.string.reader_bookmark_remove), Icons.Default.Delete) {
                        onRemove(bookmark.id)
                    }
                }
            }
        }
    }
    editing?.let { bookmark ->
        val comic = bookmark.comicPage != null
        var name by remember(bookmark) { mutableStateOf(if (comic) bookmark.comicName.orEmpty() else bookmark.label) }
        var failed by remember { mutableStateOf(false) }
        ReaderActionSheet(stringResource(if (comic) R.string.reader_comic_bookmark_rename else R.string.reader_notes_bookmark_rename),
            { editing = null }, if (tools == null) R.string.reader_bookmarks else R.string.reader_notes) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                OutlinedTextField(name, { name = it; failed = false }, Modifier.fillMaxWidth(), singleLine = true, isError = failed,
                    label = { Text(stringResource(if (comic) R.string.reader_comic_bookmark_name else R.string.reader_notes_bookmark_label)) },
                    supportingText = { if (failed) Text(stringResource(R.string.reader_notes_failure)) })
                ReaderPanelTool(if (comic) R.string.reader_comic_bookmark_save else R.string.reader_notes_save, Icons.Outlined.Save, enabled = name.isNotBlank()) {
                    if (onRename(bookmark.id, name)) editing = null else failed = true
                }
            }
        }
    }
}

@Composable
private fun NoteSearch(
    hint: Int, query: String, search: (String) -> Unit,
    color: String, style: String, setColor: (String) -> Unit, setStyle: (String) -> Unit,
    readerPanel: Boolean = false,
) {
    val theme = WarmPageThemeValues
    val focus = LocalFocusManager.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val count = listOf(color, style).count { it.isNotEmpty() }
    Column(Modifier.fillMaxWidth()) {
        ReaderFindField(query, hint, search, readerPanel = readerPanel, trailingAction = {
            VerticalDivider(Modifier.height(theme.components.controls.iconSize), color = theme.colors.divider)
            Box {
                val label = if (count == 0) stringResource(R.string.reader_notes_filters)
                    else stringResource(R.string.reader_notes_active_filters).replace("{count}", count.toString())
                val toggle = {
                    focus.clearFocus()
                    expanded = !expanded
                }
                val button = Modifier.testTag("note-filters").semantics { selected = expanded }
                val tint = if (expanded || count > 0) theme.colors.actionAccent else theme.colors.textSecondary
                if (readerPanel) ReaderPanelIconButton(label, Icons.Outlined.Tune, button, tint = tint, onClick = toggle)
                else WarmPageIconAction(Icons.Default.Tune, label, toggle, modifier = button, tint = tint)
                if (count > 0) Badge(
                    Modifier.align(Alignment.TopEnd).padding(top = theme.spacing.one, end = theme.spacing.one),
                    containerColor = theme.colors.actionAccent,
                )
            }
        })
        if (expanded) ReaderMarkChoices(color, style, true, setColor, setStyle, compact = readerPanel) {
            val label = stringResource(R.string.reader_notes_reset)
            val reset = { setColor(""); setStyle("") }
            if (readerPanel) ReaderPanelIconButton(label, Icons.Default.RestartAlt, enabled = count > 0, onClick = reset)
            else WarmPageIconAction(Icons.Default.RestartAlt, label, reset, enabled = count > 0, tint = theme.colors.textSecondary)
        }
    }
}

@Composable
private fun NoteAction(label: Int, onClick: () -> Unit, enabled: Boolean = true, expand: Boolean = false) {
    val theme = WarmPageThemeValues
    TextButton(onClick, enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = theme.colors.textSecondary)) {
        Text(stringResource(label), style = theme.typography.callout)
        if (expand) Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(theme.components.controls.iconSize))
    }
}

@Composable
private fun NoteToolbar(
    count: Int,
    status: Int?,
    explanation: Int?,
    retry: (() -> Unit)?,
    export: (Boolean) -> Unit,
    readerPanel: Boolean = false,
    action: @Composable () -> Unit,
) {
    val theme = WarmPageThemeValues
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            val total = stringResource(if (readerPanel && count == 1) R.string.reader_notes_single_mark
                else R.string.reader_notes_marks_count).replace("{count}", java.text.NumberFormat.getIntegerInstance().format(count))
            val message = if (status == null) total else total + " · " + stringResource(status)
            val detail = explanation?.let { stringResource(it) }
            Text(message, Modifier.weight(1f, fill = false).semantics {
                if (detail != null) stateDescription = detail
            }, style = theme.typography.caption, color = theme.colors.textSecondary)
            if (retry != null && readerPanel) ReaderPanelTool(R.string.reader_notes_retry, Icons.Outlined.Refresh, onClick = retry)
            else if (retry != null) TextButton(retry, contentPadding = PaddingValues(horizontal = theme.spacing.one),
                colors = ButtonDefaults.textButtonColors(contentColor = theme.colors.actionAccent)) {
                Text(stringResource(R.string.reader_notes_retry), style = theme.typography.caption)
            }
        }
        action()
        Box {
            if (readerPanel) ReaderPanelTool(R.string.reader_notes_export_file, Icons.Outlined.Download,
                enabled = count > 0) { menu = true }
            else NoteAction(R.string.reader_notes_export_file, { menu = true }, enabled = count > 0)
            WarmPageActionMenu(
                expanded = menu,
                actions = listOf(
                    WarmPageMenuAction(true, stringResource(R.string.reader_notes_export_md)),
                    WarmPageMenuAction(false, stringResource(R.string.reader_notes_export_txt)),
                ),
                onSelect = { menu = false; export(it) },
                onDismiss = { menu = false },
            )
        }
    }
}

@Composable
private fun GroupHeading(title: String, count: Int?) {
    val theme = WarmPageThemeValues
    Row(Modifier.fillMaxWidth().padding(top = theme.spacing.one), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = theme.typography.label, color = theme.colors.textPrimary,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (count != null) Text(java.text.NumberFormat.getIntegerInstance().format(count),
            style = theme.typography.caption, color = theme.colors.textSecondary)
    }
}

@Composable
private fun NoteRow(
    title: String, quote: String, comment: String, tags: List<String>, color: String, style: String,
    date: Long, previousEdition: Boolean, selected: Boolean?, open: () -> Unit, copy: () -> Unit,
    edit: (() -> Unit)? = null, manage: (() -> Unit)? = null,
    readerPanel: Boolean = false,
) {
    val theme = WarmPageThemeValues
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .padding(vertical = if (selected == null) theme.spacing.none else theme.spacing.half)
                .background(if (selected == true) theme.colors.accentSoft else Color.Transparent,
                    RoundedCornerShape(theme.radii.control))
                .combinedClickable(onClick = open, onLongClick = if (selected == null) ({ menu = true }) else null,
                    onLongClickLabel = stringResource(R.string.reader_notes_more))
                .semantics { if (selected != null) this.selected = selected }
                .then(if (readerPanel) Modifier.heightIn(min = Metrics.SettingRowHeight.dp).padding(theme.spacing.oneAndHalf)
                    else Modifier.padding(vertical = if (selected == null) theme.spacing.two else theme.spacing.oneAndHalf)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (readerPanel) {
                Box(Modifier.padding(end = theme.spacing.oneAndHalf)) {
                    if (selected != null) ReaderCheckMark(selected)
                    else Icon(Icons.Outlined.EditNote, null, Modifier.size(Metrics.SettingIconSize.dp),
                        tint = theme.colors.textSecondary)
                }
            } else if (selected != null) Checkbox(checked = selected, onCheckedChange = null,
                modifier = Modifier.padding(horizontal = theme.spacing.oneAndHalf))
            val tint = noteColor(color)
            Column(
                Modifier.weight(1f).drawBehind {
                    val edge = 1.5.dp.toPx()
                    drawLine(tint, Offset(edge, 0f), Offset(edge, size.height), strokeWidth = 2 * edge)
                }.padding(start = theme.spacing.oneAndHalf),
                verticalArrangement = Arrangement.spacedBy(theme.spacing.one),
            ) {
                if (title.isNotEmpty()) Text(title, style = theme.typography.caption, color = theme.colors.textSecondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(quote, style = if (readerPanel) theme.typography.callout else theme.typography.body,
                    color = theme.colors.textPrimary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                if (comment.isNotBlank()) Text(comment, style = theme.typography.callout, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (tags.isNotEmpty()) Text(tags.joinToString(" ") { "#$it" }, style = theme.typography.caption, color = theme.colors.textSecondary)
                val locale = LocalResources.current.configuration.locales[0]
                val stamp = if (android.text.format.DateUtils.isToday(date)) {
                    DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(Date(date))
                } else noteDate(date, locale)
                Text(listOf(stringResource(noteLabel(color)), stringResource(noteLabel(style)), stamp).joinToString(" · "),
                    style = theme.typography.caption, color = theme.colors.textSecondary)
                if (previousEdition) Text(stringResource(R.string.reader_notes_previous_version), style = theme.typography.caption)
            }
        }
        if (selected == null) WarmPagePopup(expanded = menu, onDismiss = { menu = false }) {
            if (edit != null) WarmPageMenuItem(stringResource(R.string.reader_notes_edit), { menu = false; edit() })
            WarmPageMenuItem(stringResource(R.string.reader_notes_go), { menu = false; open() })
            WarmPageMenuItem(stringResource(R.string.reader_notes_copy_quote), { menu = false; copy() })
            if (manage != null) WarmPageMenuItem(stringResource(R.string.reader_notes_select_many), { menu = false; manage() })
        }
    }
    if (!readerPanel) HorizontalDivider(color = theme.colors.divider)
}

@Composable
private fun ConflictRow(entry: ReaderNoteEntry, resolve: (Boolean) -> Unit) {
    val theme = WarmPageThemeValues
    Column(Modifier.padding(vertical = theme.spacing.one), verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
        Text(stringResource(R.string.reader_notes_conflict), style = theme.typography.label)
        listOf(R.string.reader_notes_local to entry.pending?.value, R.string.reader_notes_synced to entry.remote?.value).forEach { (label, note) ->
            Text(stringResource(label), style = theme.typography.caption, color = theme.colors.textSecondary)
            if (note == null) Text(stringResource(R.string.reader_notes_deleted))
            else {
                ReaderQuotedText(note.quote, note.color, note.style, 3)
                Text(listOf(note.body, note.tags.joinToString(" ") { "#$it" }, stringResource(noteLabel(note.style)),
                    stringResource(noteLabel(note.color))).filter { it.isNotBlank() }.joinToString(" · "), style = theme.typography.callout)
            }
        }
        ReaderActionRow {
            val removing = entry.pending?.value == null
            ReaderActionButton(stringResource(if (removing) R.string.reader_notes_delete_anyway else R.string.reader_notes_keep_copy),
                if (removing) Icons.Default.Delete else Icons.Default.ContentCopy, destructive = removing) { resolve(true) }
            ReaderActionButton(stringResource(R.string.reader_notes_keep_remote), Icons.Default.CloudDone) { resolve(false) }
        }
    }
    HorizontalDivider(color = theme.colors.divider)
}

@Composable
internal fun ColumnScope.ReaderAnnotationList(
    tools: ReaderTextTools,
    snapshot: ReaderNotesSnapshot,
    onOpen: (String, ReaderAnnotation) -> Unit,
    onEdit: (String, ReaderAnnotation) -> Unit,
    snackbar: SnackbarHostState,
) {
    val theme = WarmPageThemeValues
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var color by rememberSaveable { mutableStateOf("") }
    var style by rememberSaveable { mutableStateOf("") }
    var chosen by remember { mutableStateOf<Set<String>?>(null) }
    val managing = chosen != null
    var deleting by remember { mutableStateOf(false) }
    val book = snapshot.book
    val filtered = remember(book, query, color, style) {
        book.notes.filter { ReaderMarks.matches(it.value, query, color, style) }
    }
    val selection = if (managing) filtered.filter { it.id in chosen.orEmpty() } else filtered
    val export = rememberNoteExport(snackbar)
    fun exportSelection(markdown: Boolean) {
        export(book.title, ReaderMarks.export(selection, book.title, markdown), markdown)
    }
    BackHandler(managing) { chosen = null }
    if (managing) {
        val all = filtered.isNotEmpty() && filtered.size == selection.size
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            ReaderPanelTool(if (all) R.string.reader_notes_deselect else R.string.reader_notes_select_all,
                if (all) Icons.Outlined.Deselect else Icons.Outlined.SelectAll) {
                chosen = if (all) emptySet() else filtered.map { it.id }.toSet()
            }
            Text(stringResource(R.string.reader_notes_picked).replace("{count}", selection.size.toString()),
                style = theme.typography.label)
            ReaderPanelTool(R.string.reader_notes_done, Icons.Outlined.Check) { chosen = null }
        }
    } else {
        Column(Modifier.fillMaxWidth()) {
            NoteSearch(R.string.reader_notes_filter, query, { query = it }, color, style, { color = it }, { style = it },
                readerPanel = true)
            val waiting = snapshot.canSync && book.needsSync
            if (book.notes.isNotEmpty() || snapshot.failed || waiting) NoteToolbar(
                filtered.size,
                status = if (snapshot.failed) R.string.reader_notes_sync_retry else if (waiting) R.string.reader_notes_sync_wait else null,
                explanation = if (snapshot.failed) R.string.reader_notes_failed else if (waiting) R.string.reader_notes_pending else null,
                retry = if (snapshot.failed) tools::synchronize else null,
                export = ::exportSelection, readerPanel = true,
            ) {
                ReaderPanelTool(R.string.reader_notes_manage, Icons.Outlined.SelectAll,
                    enabled = filtered.isNotEmpty()) { chosen = emptySet() }
            }
        }
    }
    if (deleting) ReaderConfirm(
        stringResource(R.string.reader_notes_confirm_batch).replace("{count}", selection.size.toString()),
        R.string.reader_notes_delete, { deleting = false }, R.string.reader_notes,
    ) {
        deleting = false
        if (tools.remove(selection.map { it.id })) chosen = null
        else scope.launch { snackbar.showFeedback(resources.getString(R.string.reader_notes_failure), OperationFeedbackKind.Failure) }
    }
    val chapterCounts = remember(filtered) { filtered.groupingBy { it.value.chapter }.eachCount() }
    val list = rememberLazyListState()
    LaunchedEffect(list) { snapshotFlow { Triple(query, color, style) }.drop(1).collect { list.scrollToItem(0) } }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list) {
        if (snapshot.storageFailed) item {
            Text(stringResource(R.string.reader_notes_not_saved), style = theme.typography.caption)
        }
        items(book.conflicts) { conflict -> ConflictRow(conflict) { tools.resolve(conflict.id, it) } }
        if (filtered.isEmpty() && book.conflicts.isEmpty()) item {
            ReaderPanelEmpty(Icons.Outlined.EditNote,
                if (book.notes.isEmpty()) R.string.reader_notes_empty else R.string.reader_notes_no_marks)
        }
        itemsIndexed(filtered, key = { _, note -> note.id }) { index, item ->
            val note = item.value
            val first = filtered.getOrNull(index - 1)?.value?.chapter != note.chapter
            val last = filtered.getOrNull(index + 1)?.value?.chapter != note.chapter
            if (first && note.chapter.isNotBlank()) {
                val count = chapterCounts[note.chapter].takeIf { chapterCounts.size > 1 }
                val suffix = count?.let { " · " + java.text.NumberFormat.getIntegerInstance().format(it) }.orEmpty()
                ReaderSettingHeading(note.chapter + suffix, Modifier.padding(top = theme.spacing.half))
            }
            Column(Modifier.fillMaxWidth().readerGroupSurface(first, last)) {
                if (!first) ReaderSettingDivider()
                NoteRow("", note.quote, note.body, note.tags, note.color, note.style, note.updatedAt,
                    note.anchor.edition != tools.edition, (item.id in chosen.orEmpty()).takeIf { managing },
                    open = {
                        if (managing) chosen = if (item.id in chosen.orEmpty()) chosen.orEmpty() - item.id else chosen.orEmpty() + item.id
                        else onOpen(item.id, note)
                    },
                    copy = { scope.launch { context.copyExcerpt(note.quote, snackbar) } },
                    edit = if (managing) null else ({ onEdit(item.id, note) }),
                    manage = if (managing) null else ({ chosen = setOf(item.id) }),
                    readerPanel = true,
                )
            }
        }
    }
    if (managing) {
        HorizontalDivider(color = theme.colors.divider)
        ReaderActionRow(Modifier.padding(vertical = theme.spacing.half)) {
            for (markdown in listOf(true, false)) {
                val label = stringResource(if (markdown) R.string.reader_notes_export_md else R.string.reader_notes_export_txt)
                ReaderActionButton(if (markdown) "Markdown" else "TXT", Icons.Default.Download,
                    Modifier.semantics { contentDescription = label },
                    enabled = selection.isNotEmpty()) { exportSelection(markdown) }
            }
            val deleteLabel = stringResource(R.string.reader_notes_remove_selected)
            ReaderActionButton(stringResource(R.string.reader_notes_delete), Icons.Default.Delete,
                Modifier.semantics { contentDescription = deleteLabel },
                enabled = selection.isNotEmpty() && book.conflicts.none { it.id in chosen.orEmpty() },
                destructive = true) { deleting = true }
        }
    }
}

@Composable
internal fun ReaderLibraryCenter(
    shelf: ReaderNoteShelf,
    onBack: () -> Unit,
    open: (String, String) -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    WarmSettingsScaffold(
        snackbarHost = { WarmPageSnackbarHost(snackbar) },
        role = WarmSettingsScaffoldRole.Detail,
        title = stringResource(R.string.reader_notes_title),
        onBack = onBack,
        navigationContentDescription = stringResource(R.string.navigate_back),
        modifier = Modifier.testTag("reading-notes"),
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding()
                .padding(horizontal = WarmPageThemeValues.components.page.compactGutter),
        ) {
            LibraryNotes(shelf, snackbar, open)
        }
    }
}

@Composable
private fun LibraryNotes(
    shelf: ReaderNoteShelf,
    snackbar: SnackbarHostState,
    open: (String, String) -> Unit,
) {
    val theme = WarmPageThemeValues
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var query by remember { mutableStateOf("") }
    var library by remember(shelf) { mutableStateOf<ReaderNoteLibrary?>(null) }
    var refresh by remember { mutableStateOf(0) }
    LaunchedEffect(shelf, lifecycle, refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { library = shelf.library() }
    }
    var color by rememberSaveable { mutableStateOf("") }
    var style by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf("timeline") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val export = rememberNoteExport(snackbar)
    val loaded = library
    val visible = remember(loaded, query, color, style) { loaded?.filtered(query, color, style) }
    Column(Modifier.fillMaxWidth()) {
        NoteSearch(R.string.reader_notes_library_filter, query, { query = it }, color, style, { color = it }, { style = it })
        if (visible != null) {
            val offline = visible.offline
            val title = stringResource(R.string.reader_notes_title)
            NoteToolbar(visible.notes.size,
                status = if (offline) R.string.reader_notes_device_only else null,
                explanation = if (offline) R.string.reader_notes_local_only else null,
                retry = if (offline) ({ refresh++ }) else null,
                export = { markdown -> export(title, ReaderMarks.exportLibrary(visible.notes, title, markdown), markdown) },
            ) {
                val modes = mapOf("timeline" to R.string.reader_notes_timeline,
                    "books" to R.string.reader_notes_books, "topics" to R.string.reader_notes_topics)
                var grouping by remember { mutableStateOf(false) }
                Box {
                    NoteAction(modes.getValue(mode), { grouping = true }, expand = true)
                    WarmPageSingleChoiceMenu(
                        expanded = grouping,
                        options = modes.map { (key, label) -> WarmPageMenuOption(key, stringResource(label)) },
                        selected = mode,
                        onSelect = { mode = it; grouping = false },
                        onDismiss = { grouping = false },
                    )
                }
            }
        }
    }
    if (visible == null || loaded == null) {
        CircularProgressIndicator()
        return
    }
    val groups = remember(visible, mode) {
        val formatter = DateFormat.getDateInstance(DateFormat.MEDIUM)
        visible.sections(mode) { formatter.format(Date(it)) }
    }
    val list = rememberLazyListState()
    LaunchedEffect(query, color, style, mode) { list.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxWidth(), state = list) {
        if (groups.isEmpty()) item {
            Text(stringResource(if (loaded.notes.isEmpty()) R.string.reader_notes_empty else R.string.reader_notes_no_marks),
                style = theme.typography.callout, color = theme.colors.textSecondary)
        }
        groups.forEach { group ->
            item {
                val heading = when {
                    mode != "topics" -> group.title
                    group.title.isEmpty() -> stringResource(R.string.reader_notes_untagged)
                    else -> "#" + group.title
                }
                GroupHeading(heading, group.notes.size.takeIf { groups.size > 1 })
            }
            items(group.notes, key = { row -> listOf(group.key, row.resourceId, row.id).joinToString { "${it.length}:$it" } }) { row ->
                val title = if (mode == "books") row.chapter else listOf(row.title, row.chapter)
                    .filter { it.isNotEmpty() }.joinToString(" · ")
                NoteRow(title, row.quote, row.body, row.tags, row.color, row.style, row.updatedAt, false, null,
                    open = { open(row.resourceId, row.id) }, copy = { scope.launch { context.copyExcerpt(row.quote, snackbar) } })
            }
        }
    }
}
