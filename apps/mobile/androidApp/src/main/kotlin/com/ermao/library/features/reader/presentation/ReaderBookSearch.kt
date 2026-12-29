package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.features.reader.application.ReaderSearchPhase
import com.ermao.library.features.reader.application.ReaderTextTools
import com.ermao.library.features.reader.application.ReaderPdfTextTools
import com.ermao.library.ui.components.WarmPageSnackbarHost
import com.ermao.library.ui.theme.LocalReaderEInk
import com.ermao.library.ui.theme.WarmPageThemeValues

@Composable
internal fun ReaderFindField(
    query: String,
    hint: Int,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    trailingAction: (@Composable () -> Unit)? = null,
    clearLabel: Int = R.string.reader_notes_clear,
    readerPanel: Boolean = true,
    submit: () -> Unit = {},
) {
    val theme = WarmPageThemeValues
    val focus = LocalFocusManager.current
    val options = KeyboardOptions(imeAction = ImeAction.Search)
    val actions = KeyboardActions(onSearch = { submit(); focus.clearFocus() })
    if (readerPanel) {
        val colors = theme.colors
        val interaction = remember { MutableInteractionSource() }
        val focused by interaction.collectIsFocusedAsState()
        val shape = RoundedCornerShape(theme.radii.control)
        BasicTextField(
            value = query, onValueChange = onChange, modifier = modifier.fillMaxWidth(),
            textStyle = theme.typography.callout.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.actionAccent), interactionSource = interaction,
            singleLine = true, keyboardOptions = options, keyboardActions = actions,
            decorationBox = { field ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    val stroke = when {
                        focused -> Modifier.border(1.dp, colors.actionAccent, shape)
                        LocalReaderEInk.current -> Modifier.border(1.dp, colors.divider, shape)
                        else -> Modifier
                    }
                    Box(Modifier.matchParentSize().padding(vertical = theme.spacing.half)
                        .background(if (LocalReaderEInk.current) colors.surface else colors.textPrimary.copy(alpha = .055f), shape)
                        .then(stroke))
                    Row(Modifier.fillMaxWidth().heightIn(min = READER_ANDROID_TOUCH_TARGET)
                        .padding(start = theme.spacing.oneAndHalf), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Search, null, Modifier.size(Metrics.SettingIconSize.dp), tint = colors.textSecondary)
                        Box(Modifier.weight(1f).padding(horizontal = theme.spacing.one, vertical = theme.spacing.one),
                            contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) Text(stringResource(hint), maxLines = 1,
                                style = theme.typography.callout, overflow = TextOverflow.Ellipsis, color = colors.textSecondary)
                            field()
                        }
                        if (query.isNotEmpty()) ReaderPanelIconButton(stringResource(clearLabel), Icons.Outlined.Close) {
                            onChange("")
                        }
                        trailingAction?.invoke()
                    }
                }
            },
        )
        return
    }
    OutlinedTextField(
        value = query, onValueChange = onChange, modifier = modifier.fillMaxWidth(),
        singleLine = true, shape = RoundedCornerShape(theme.radii.control),
        textStyle = theme.typography.callout,
        placeholder = {
            Text(stringResource(hint), maxLines = 1, overflow = TextOverflow.Ellipsis, style = theme.typography.callout)
        },
        leadingIcon = { Icon(Icons.Default.Search, null, tint = theme.colors.textSecondary) },
        trailingIcon = if (query.isNotEmpty() || trailingAction != null) ({
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (query.isNotEmpty()) IconButton({ onChange("") }) {
                    Icon(Icons.Default.Close, stringResource(R.string.reader_notes_clear), tint = theme.colors.textSecondary)
                }
                trailingAction?.invoke()
            }
        }) else null,
        keyboardOptions = options, keyboardActions = actions,
    )
}

@Composable
internal fun ReaderBookSearch(
    tools: ReaderTextTools,
    snackbar: SnackbarHostState,
    onResult: (Int) -> Unit,
    parent: Int?, close: () -> Unit,
) {
    DisposableEffect(tools) {
        tools.showResults(true)
        onDispose { tools.showResults(false) }
    }
    ReaderActionSheet(stringResource(R.string.reader_notes_search), close, parent) {
        Box(Modifier.fillMaxWidth().heightIn(max = GeneratedDesignTokens.ReaderControls.SettingsPanelHeight.dp)) {
            ReaderSearchResults(tools, onResult)
            WarmPageSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun ReaderSearchResults(tools: ReaderTextTools, onResult: (Int) -> Unit) {
    val page by tools.search.collectAsStateWithLifecycle()
    val notes by tools.notes.collectAsStateWithLifecycle()
    val theme = WarmPageThemeValues
    val colors = theme.colors
    val query = page.query
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = page.selected?.plus(2) ?: 0)
    var visibleQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (visibleQuery != query) {
            list.scrollToItem(0)
            visibleQuery = query
        }
    }
    LaunchedEffect(Unit) { if (query.keyword.isEmpty()) focus.requestFocus() }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
        ReaderFindField(
            query.keyword, R.string.reader_notes_query,
            { tools.search(query.copy(keyword = it), false) },
            Modifier.focusRequester(focus).testTag("reader-search-field"),
        ) { tools.search(query, true) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
            item(key = "scope") {
                val whole = stringResource(R.string.reader_notes_whole)
                val chapter = stringResource(if (tools is ReaderPdfTextTools) R.string.reader_pdf_current_page else R.string.reader_notes_chapter)
                val measurer = rememberTextMeasurer()
                val style = theme.typography.readerAuxiliary.copy(fontWeight = FontWeight.SemiBold)
                val labelWidth = maxOf(measurer.measure(whole, style).size.width, measurer.measure(chapter, style).size.width)
                val scopeWidth = with(LocalDensity.current) { (labelWidth.toDp() + Metrics.SettingIconSize.dp + 16.dp) * 2 }
                FlowRow(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
                    Box(Modifier.width(scopeWidth)) {
                        ReaderChoiceRow(
                            options = listOf(
                                ReaderCompactOption("whole", whole, icon = Icons.AutoMirrored.Outlined.MenuBook),
                                ReaderCompactOption("chapter", chapter, icon = Icons.AutoMirrored.Outlined.Article),
                            ),
                            value = if (query.chapterOnly) "chapter" else "whole",
                            enabled = true, role = Role.RadioButton,
                            onChange = { tools.search(query.copy(chapterOnly = it == "chapter"), true) },
                        )
                    }
                    SearchFilter(R.string.reader_notes_match_case, query.caseSensitive) {
                        tools.search(query.copy(caseSensitive = it), true)
                    }
                    SearchFilter(R.string.reader_notes_exact, query.exact) {
                        tools.search(query.copy(exact = it), true)
                    }
                }
            }
            if (page.phase == ReaderSearchPhase.Idle) {
                if (notes.book.history.isNotEmpty()) {
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.reader_notes_history), Modifier.weight(1f), style = theme.typography.label)
                            ReaderPanelTool(R.string.reader_notes_clear_history, Icons.Outlined.DeleteOutline, onClick = tools::clearHistory)
                        }
                    }
                    itemsIndexed(notes.book.history) { index, word ->
                        Column(Modifier.fillMaxWidth().readerGroupSurface(index == 0, index == notes.book.history.lastIndex)) {
                            if (index > 0) ReaderSettingDivider()
                            Row(Modifier.fillMaxWidth().heightIn(min = Metrics.SettingRowHeight.dp)
                                .clickable(role = Role.Button) { tools.search(query.copy(keyword = word), true) }
                                .padding(horizontal = theme.spacing.oneAndHalf, vertical = theme.spacing.one),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
                                Icon(Icons.Outlined.History, null, Modifier.size(Metrics.SettingIconSize.dp), tint = colors.textSecondary)
                                Text(word, style = theme.typography.callout, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            } else {
                item {
                    val status = when (page.phase) {
                        ReaderSearchPhase.Searching -> R.string.reader_notes_scanning
                        ReaderSearchPhase.Cancelled -> R.string.reader_notes_stopped
                        ReaderSearchPhase.Failed -> page.pdfError?.label() ?: R.string.reader_notes_search_error
                        ReaderSearchPhase.NoText -> R.string.reader_pdf_no_searchable_text
                        ReaderSearchPhase.Limit -> R.string.reader_pdf_search_limit
                        else -> if (page.hits.isEmpty()) R.string.reader_notes_no_hits else R.string.reader_notes_matches
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = READER_ANDROID_TOUCH_TARGET), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(status).replace("{count}", java.text.NumberFormat.getIntegerInstance().format(page.hits.size)), Modifier.weight(1f),
                            style = theme.typography.caption, color = colors.textSecondary)
                        when (page.phase) {
                            ReaderSearchPhase.Searching -> ReaderPanelTool(R.string.reader_notes_stop_search,
                                Icons.Outlined.Stop, onClick = tools::cancelSearch)
                            ReaderSearchPhase.Failed, ReaderSearchPhase.Cancelled -> ReaderPanelTool(
                                R.string.reader_notes_retry_search, Icons.Outlined.Refresh,
                            ) { tools.search(query, true) }
                            else -> Unit
                        }
                    }
                }
                itemsIndexed(page.hits) { index, hit ->
                    val first = page.hits.getOrNull(index - 1)?.chapterId != hit.chapterId
                    val last = page.hits.getOrNull(index + 1)?.chapterId != hit.chapterId
                    if (first && hit.chapter.isNotBlank()) ReaderSettingHeading(hit.chapter, Modifier.padding(top = theme.spacing.one))
                    val active = page.selected == index
                    Column(Modifier.fillMaxWidth().readerGroupSurface(first, last, active)) {
                        if (!first) ReaderSettingDivider()
                        Row(Modifier.fillMaxWidth().testTag("reader-match-$index")
                            .selectable(active, role = Role.Button) { onResult(index) }
                            .heightIn(min = Metrics.SettingRowHeight.dp).padding(theme.spacing.oneAndHalf),
                            horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
                            Icon(Icons.Outlined.Search, null, Modifier.padding(top = 2.dp).size(Metrics.SettingIconSize.dp),
                                tint = if (active) colors.actionAccent else colors.textSecondary)
                            val highlight = if (LocalReaderEInk.current) colors.actionAccent else colors.actionAccent.copy(alpha = 0.2f)
                            val ink = if (LocalReaderEInk.current) colors.onAction else colors.textPrimary
                            Text(buildAnnotatedString {
                                append(hit.before.takeLast(24))
                                withStyle(SpanStyle(color = ink, background = highlight, fontWeight = FontWeight.Bold)) {
                                    append(hit.quote)
                                }
                                append(hit.after.take(36))
                            }, style = theme.typography.callout, color = colors.textPrimary,
                                maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchFilter(label: Int, checked: Boolean, update: (Boolean) -> Unit) {
    val theme = WarmPageThemeValues
    Row(Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = update)
        .heightIn(min = READER_ANDROID_TOUCH_TARGET),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
        ReaderCheckMark(checked)
        Text(stringResource(label), fontSize = Metrics.SettingValueSize.sp, style = theme.typography.callout,
            color = if (checked) theme.colors.actionAccent else theme.colors.textPrimary)
    }
}
