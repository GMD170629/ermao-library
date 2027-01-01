package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.ui.platform.LocalResources
import com.ermao.library.ui.components.WarmPageActionMenu
import com.ermao.library.ui.components.WarmPageMenuAction
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.features.reader.application.ReaderExcerptAction
import com.ermao.library.features.reader.application.ReaderExcerptRequest
import com.ermao.library.features.reader.application.ReaderTextTools
import com.ermao.library.shared.core.feedback.OperationFeedbackKind
import com.ermao.library.shared.modules.reader.ReaderMarks
import com.ermao.library.ui.components.controlFeedback
import com.ermao.library.ui.components.showFeedback
import com.ermao.library.ui.components.WarmPageToolbarIcon
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.launch

@Composable
internal fun ReaderQuotedText(quote: String, color: String, style: String, maxLines: Int, compact: Boolean = false) {
    val tint = noteColor(color)
    var layout by remember(quote) { mutableStateOf<TextLayoutResult?>(null) }
    val paint = SpanStyle(
        background = if (style == "highlight") tint.copy(alpha = 0.32f) else Color.Unspecified,
        textDecoration = if (style == "strike") TextDecoration.LineThrough else TextDecoration.None,
    )
    Text(
        buildAnnotatedString { withStyle(paint) { append(quote) } },
        modifier = Modifier.drawBehind {
            val result = layout ?: return@drawBehind
            if (style == "underline" || style == "wavy") for (line in 0 until result.lineCount) {
                val left = result.getLineLeft(line)
                val right = result.getLineRight(line)
                val bottom = result.getLineBottom(line) - 2.dp.toPx()
                if (style == "underline") drawLine(tint, Offset(left, bottom), Offset(right, bottom), 1.5.dp.toPx())
                else {
                    val path = Path().apply { moveTo(left, bottom) }
                    var x = left
                    var peak = 2.dp.toPx()
                    while (x < right) {
                        val end = minOf(right, x + 4.dp.toPx())
                        path.quadraticTo((x + end) / 2, bottom + peak, end, bottom)
                        peak = -peak
                        x = end
                    }
                    drawPath(path, tint, style = Stroke(1.5.dp.toPx()))
                }
            }
        },
        style = if (compact) WarmPageThemeValues.typography.caption else WarmPageThemeValues.typography.body, color = WarmPageThemeValues.colors.textPrimary,
        onTextLayout = { layout = it }, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    )
}

private val ReaderExcerptRequest.editorTitle: Int
    get() = if (action == ReaderExcerptAction.Write) R.string.reader_notes_write else R.string.reader_notes_edit

@Composable
internal fun ReaderExcerptHost(
    tools: ReaderTextTools,
    editor: ReaderExcerptRequest?,
    snackbar: SnackbarHostState,
    pagePaper: ReaderPagePaper,
    onEditor: (ReaderExcerptRequest?) -> Unit,
    onSearch: (String) -> Unit,
    onLocate: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var picture by remember(tools) { mutableStateOf<ReaderExcerptRequest?>(null) }
    val request by tools.request.collectAsStateWithLifecycle()
    fun feedback(message: Int) {
        scope.launch { snackbar.showFeedback(resources.getString(message), OperationFeedbackKind.Success) }
    }
    fun perform(excerpt: ReaderExcerptRequest) {
        val value = excerpt.value
        when (excerpt.action) {
            ReaderExcerptAction.Mark, ReaderExcerptAction.Write ->
                onEditor(tools.startAnnotation(value, writing = excerpt.action == ReaderExcerptAction.Write))
            ReaderExcerptAction.Edit -> onEditor(excerpt)
            ReaderExcerptAction.Search -> onSearch(value.quote)
            ReaderExcerptAction.Copy -> scope.launch { context.copyExcerpt(value.quote, snackbar) }
            ReaderExcerptAction.Image -> picture = excerpt
        }
    }
    LaunchedEffect(request) {
        val value = request ?: return@LaunchedEffect
        tools.consumeRequest()
        perform(value)
    }
    if (editor?.action == ReaderExcerptAction.Mark && editor.id != null) {
        ReaderMarkSheet(tools, editor.id, onEditor)
    } else if (editor != null) {
        AnnotationEditor(tools, editor, onEditor, onSearch, onLocate, ::perform, ::feedback)
    }
    picture?.let { request ->
        ReaderQuoteDesigner(tools, request.value, pagePaper) { picture = null }
    }
}

@Composable
private fun ReaderMarkSheet(tools: ReaderTextTools, id: String, onEditor: (ReaderExcerptRequest?) -> Unit) {
    val state by tools.notes.collectAsStateWithLifecycle()
    val value = state.book.annotation(id)
    val editable = value != null && state.book.conflicts.none { it.id == id }
    val theme = WarmPageThemeValues
    ReaderActionSheet(stringResource(R.string.reader_notes_marked), dismiss = { onEditor(null) }) {
        Column(Modifier.fillMaxWidth().testTag("reader-mark-style"), verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                if (editable) {
                    ReaderQuotedText(value.quote, value.color, value.style, 2)
                    ReaderMarkChoices(value.color, value.style, false,
                        { tools.restyle(id, color = it) }, { tools.restyle(id, style = it) })
                    if (state.storageFailed) Text(stringResource(R.string.reader_notes_not_saved), style = theme.typography.callout)
                } else Text(stringResource(R.string.reader_notes_existing), style = theme.typography.callout)
            }
            ReaderActionRow(Modifier.padding(bottom = theme.spacing.one)) {
                ReaderActionButton(stringResource(R.string.reader_notes_write), Icons.Default.Edit, enabled = editable) {
                    tools.notes.value.book.annotation(id)?.let {
                        onEditor(ReaderExcerptRequest(ReaderExcerptAction.Write, it, id))
                    }
                }
                ReaderActionButton(stringResource(R.string.reader_notes_done), Icons.Default.Check) { onEditor(null) }
            }
        }
    }
}

@Composable
internal fun ReaderMarkChoices(
    color: String, style: String, filter: Boolean,
    setColor: (String) -> Unit, setStyle: (String) -> Unit,
    compact: Boolean = false, reset: (@Composable () -> Unit)? = null,
) {
    val theme = WarmPageThemeValues
    Column(Modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            ReaderMarks.colors.forEach { name ->
                val active = name == color
                val label = stringResource(noteLabel(name))
                val interactions = remember(name) { MutableInteractionSource() }
                Box(
                    Modifier.size(READER_ANDROID_TOUCH_TARGET)
                        .selectable(
                            selected = active, role = if (filter) Role.Checkbox else Role.RadioButton,
                            interactionSource = interactions, indication = null,
                        ) {
                            setColor(if (filter && active) "" else name)
                        }
                        .semantics { contentDescription = label }
                        .padding(if (compact) (READER_ANDROID_TOUCH_TARGET -
                            com.ermao.library.design.GeneratedDesignTokens.ReaderControls.ThemeSwatchSize.dp) / 2 else theme.spacing.half)
                        .then(if (active) Modifier.border(2.dp, theme.colors.textPrimary, CircleShape) else Modifier)
                        .padding(if (compact) 0.dp else theme.spacing.half)
                        .controlFeedback(CircleShape, interactions)
                        .background(noteColor(name)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (active) Icon(Icons.Default.Check, null, tint = Color.Black,
                        modifier = Modifier.size(if (compact)
                            com.ermao.library.design.GeneratedDesignTokens.ReaderControls.SettingCheckSize.dp else 18.dp))
                }
            }
            reset?.invoke()
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            ReaderMarks.styles.forEach { value ->
                val active = value == style
                FilterChip(
                    selected = active,
                    onClick = { setStyle(if (filter && active) "" else value) },
                    label = { ReaderQuotedText(stringResource(noteLabel(value)), color.ifEmpty { "yellow" }, value, 1, compact = true) },
                )
            }
        }
    }
}

@Composable
private fun AnnotationEditor(
    tools: ReaderTextTools,
    editor: ReaderExcerptRequest,
    onEditor: (ReaderExcerptRequest?) -> Unit,
    onSearch: (String) -> Unit,
    onLocate: () -> Unit,
    perform: (ReaderExcerptRequest) -> Unit,
    feedback: (Int) -> Unit,
) {
    val original = editor.value
    val state by tools.notes.collectAsStateWithLifecycle()
    val changed = editor.id != null && (state.book.conflicts.any { it.id == editor.id } ||
        state.book.annotation(editor.id) != original)
    var body by rememberSaveable(editor) { mutableStateOf(original.body) }
    var tags by rememberSaveable(editor) { mutableStateOf(original.tags.joinToString(", ")) }
    var color by rememberSaveable(editor) { mutableStateOf(original.color) }
    var style by rememberSaveable(editor) { mutableStateOf(original.style) }
    var menu by remember(editor) { mutableStateOf(false) }
    var delete by remember(editor) { mutableStateOf(false) }
    var discard by remember(editor) { mutableStateOf(false) }
    var expanded by remember(editor) { mutableStateOf(false) }
    var failed by remember(editor) { mutableStateOf(false) }
    val dirty = color != original.color || style != original.style || body != original.body || ReaderMarks.tags(tags) != original.tags
    val focus = remember { FocusRequester() }
    val theme = WarmPageThemeValues
    fun close() { if (dirty) discard = true else onEditor(null) }
    fun save() {
        val id = editor.id?.takeUnless { changed } ?: ReaderMarks.newId()
        if (tools.save(id, original.edited(color, style, body, tags, System.currentTimeMillis()))) {
            onEditor(null)
            feedback(R.string.reader_notes_saved)
        } else failed = true
    }
    val title = editor.editorTitle
    ReaderActionSheet(
        title = stringResource(title),
        dismiss = ::close,
        canHide = { if (dirty) discard = true; !dirty },
        actions = {
            Box {
                WarmPageToolbarIcon(Icons.Default.MoreVert, stringResource(R.string.reader_notes_more),
                    { menu = true }, modifier = Modifier.testTag("reader-note-editor-actions"))
                WarmPageActionMenu(
                    expanded = menu,
                    actions = listOf(
                        WarmPageMenuAction(ReaderExcerptAction.Copy, stringResource(R.string.reader_notes_copy_quote)),
                        WarmPageMenuAction(ReaderExcerptAction.Image, stringResource(R.string.reader_notes_image)),
                    ),
                    onSelect = { menu = false; perform(editor.copy(action = it)) },
                    onDismiss = { menu = false },
                )
            }
        },
    ) {
        Box(Modifier.fillMaxWidth().testTag("reader-note-editor")) {
            BoxWithConstraints {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = maxHeight),
                    verticalArrangement = Arrangement.spacedBy(theme.spacing.one),
                ) {
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(theme.spacing.one),
                    ) {
                        Text(original.chapter, style = theme.typography.caption, color = theme.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Box(Modifier.clickable { expanded = !expanded }) {
                            ReaderQuotedText(original.quote, color, style, if (expanded) Int.MAX_VALUE else 4)
                        }
                        if (original.anchor.edition != tools.edition) {
                            Text(stringResource(R.string.reader_notes_previous_version), style = theme.typography.caption)
                        }
                        ReaderMarkChoices(color, style, false, { color = it }, { style = it })
                        OutlinedTextField(
                            body, { body = it }, Modifier.fillMaxWidth().focusRequester(focus).testTag("reader-note-body"),
                            label = { Text(stringResource(R.string.reader_notes_comment)) },
                            placeholder = { Text(stringResource(R.string.reader_notes_thoughts)) }, minLines = 3,
                        )
                        OutlinedTextField(
                            tags, { tags = it }, Modifier.fillMaxWidth().testTag("reader-note-tags"), singleLine = true,
                            label = { Text(stringResource(R.string.reader_notes_tags)) },
                        )
                        if (changed) Text(stringResource(R.string.reader_notes_existing), style = theme.typography.callout)
                        if (failed || state.storageFailed) Text(stringResource(R.string.reader_notes_not_saved), style = theme.typography.callout)
                    }
                    ReaderActionRow(Modifier.padding(bottom = theme.spacing.one)) {
                        if (editor.id != null && !changed) {
                            val remove = stringResource(R.string.reader_notes_remove)
                            ReaderActionButton(stringResource(R.string.reader_notes_delete), Icons.Default.Delete,
                                Modifier.semantics { contentDescription = remove }, destructive = true) { delete = true }
                            if (!dirty) {
                                val locate = original.anchor.edition != tools.edition
                                ReaderActionButton(stringResource(if (locate) R.string.reader_notes_locate else R.string.reader_notes_go),
                                    if (locate) Icons.Default.Search else Icons.AutoMirrored.Filled.MenuBook) {
                                    if (tools.previewNote(original)) {
                                        onEditor(null)
                                        onLocate()
                                    } else {
                                        onSearch(original.quote)
                                    }
                                }
                            }
                        }
                        ReaderActionButton(stringResource(if (changed) R.string.reader_notes_as_new else R.string.reader_notes_save),
                            Icons.Default.Check, Modifier.testTag("reader-note-save"), onClick = ::save)
                    }
                }
            }
        }
        LaunchedEffect(editor) { if (editor.action == ReaderExcerptAction.Write) focus.requestFocus() }
    }
    if (discard) ReaderConfirm(stringResource(R.string.reader_notes_confirm_discard), R.string.reader_notes_discard, { discard = false }) {
        onEditor(null)
    }
    if (delete && editor.id != null) ReaderConfirm(stringResource(R.string.reader_notes_confirm_delete), R.string.reader_notes_delete, { delete = false }) {
        delete = false
        if (tools.remove(listOf(editor.id))) {
            onEditor(null)
            feedback(R.string.reader_notes_deleted)
        } else failed = true
    }
}
