package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.features.reader.application.ReaderScreenController
import com.ermao.library.features.reader.application.pdfForDisplay
import com.ermao.library.features.reader.application.ReaderTocNode
import com.ermao.library.shared.modules.reader.PdfReaderLocation
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.ermao.library.ui.components.WarmPageToolbarIcon

@Composable
internal fun PdfReturnAction(controller: ReaderScreenController, modifier: Modifier, onReturn: () -> Unit = {}) {
    val origin = controller.pdfReturnPosition?.collectAsStateWithLifecycle()?.value ?: return
    val theme = WarmPageThemeValues
    var failed by remember(origin) { mutableStateOf(false) }
    Column(modifier.background(theme.colors.surfaceRaised, RoundedCornerShape(theme.radii.control))) {
        ReaderPanelTool(stringResource(R.string.reader_pdf_return, origin.pageIndex + 1), Icons.AutoMirrored.Outlined.Undo,
            Modifier.testTag("reader-pdf-return")) {
            if (controller.returnFromPdfJump()) onReturn() else failed = true
        }
        if (failed) Text(stringResource(R.string.reader_navigation_failed), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun ReaderPdfFinder(
    controller: ReaderScreenController,
    count: Int,
    current: Int,
    outline: List<ReaderTocNode>,
    enabled: Boolean,
    onSelect: (ReaderTocEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val theme = WarmPageThemeValues
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { java.text.NumberFormat.getIntegerInstance(locale) }
    var input by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf("thumbnails") }
    val number = input.toIntOrNull()?.takeIf { it in 1..count }
    fun go(index: Int) = onSelect(ReaderTocEntry(
        format.format(index + 1), PdfReaderLocation(index, 0.0), id = "pdf-page-$index", index = index,
    ))
    Column(Modifier.fillMaxSize().testTag(READER_CONTENTS_LIST_TEST_TAG), verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
            OutlinedTextField(
                input, { input = it.take(10) }, Modifier.weight(1f).testTag("reader-pdf-page-number"),
                label = { Text(stringResource(R.string.reader_pdf_number)) },
                suffix = { Text("/ " + format.format(count)) },
                enabled = enabled, singleLine = true, isError = input.isNotBlank() && number == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (enabled && number != null) go(number - 1) }),
            )
            WarmPageToolbarIcon(Icons.AutoMirrored.Outlined.ArrowForward, stringResource(R.string.reader_pdf_jump),
                onClick = { number?.let { go(it - 1) } },
                modifier = Modifier.testTag("reader-pdf-jump"), enabled = enabled && number != null)
        }
        PdfReturnAction(controller, Modifier.align(Alignment.CenterHorizontally), onDismiss)
        if (outline.isNotEmpty()) ReaderChoiceRow(
            listOf(
                ReaderCompactOption("thumbnails", stringResource(R.string.reader_pdf_thumbnails), icon = Icons.Outlined.GridView),
                ReaderCompactOption("chapters", stringResource(R.string.reader_pdf_chapters), icon = Icons.AutoMirrored.Outlined.FormatListBulleted),
            ), tab, enabled, Role.Tab, { tab = it },
        )
        if (outline.isNotEmpty() && tab == "chapters") {
            LazyColumn(Modifier.weight(1f).testTag("reader-pdf-chapters")) {
                itemsIndexed(outline, key = { _, row -> row.entry.id }) { index, row ->
                    val page = (row.entry.location as? PdfReaderLocation)?.pageIndex ?: return@itemsIndexed
                    val selected = page == current
                    val tint = if (selected) theme.colors.actionAccent else theme.colors.textPrimary
                    Row(
                        Modifier.fillMaxWidth().readerGroupSurface(index == 0, index == outline.lastIndex, selected)
                            .selectable(selected, enabled = enabled, role = Role.Button) { onSelect(row.entry) }
                            .heightIn(min = READER_ANDROID_TOUCH_TARGET).padding(theme.spacing.oneAndHalf),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(theme.spacing.one),
                    ) {
                        Text(row.entry.title, Modifier.weight(1f), style = theme.typography.callout, color = tint)
                        Text(stringResource(R.string.reader_pdf_page, page + 1), style = theme.typography.caption, color = tint)
                    }
                }
            }
        } else {
            val preferences by controller.preferences.collectAsStateWithLifecycle()
            val display = preferences.pdfForDisplay(isSystemInDarkTheme())
            val grid = rememberLazyGridState(initialFirstVisibleItemIndex = current.coerceIn(0, count - 1))
            LazyVerticalGrid(GridCells.Adaptive(92.dp), Modifier.weight(1f).testTag("reader-pdf-pages"), state = grid,
                horizontalArrangement = Arrangement.spacedBy(theme.spacing.one), verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
                items(count) { page ->
                    val selected = current == page
                    Column(
                        Modifier.testTag("reader-pdf-preview-$page")
                            .clip(RoundedCornerShape(theme.radii.control))
                            .background(if (selected) theme.colors.actionAccent else theme.colors.surfaceRaised)
                            .selectable(selected, enabled = enabled, role = Role.Button) { go(page) }
                            .padding(theme.spacing.half),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        key(display) {
                            ReaderPreviewImage(page, controller::pdfPreview, Modifier.fillMaxWidth().aspectRatio(.75f), recycleOnDispose = true)
                        }
                        Text(format.format(page + 1), color = if (selected) theme.colors.onAction else theme.colors.textPrimary)
                    }
                }
            }
        }
    }
}
