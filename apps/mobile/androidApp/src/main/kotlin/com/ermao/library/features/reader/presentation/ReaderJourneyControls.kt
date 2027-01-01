package com.ermao.library.features.reader.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.features.reader.application.ReaderScreenController
import com.ermao.library.features.reader.application.ReaderTextNavigation
import com.ermao.library.shared.modules.reader.ReaderJump
import com.ermao.library.ui.components.WarmPageInsetAction
import com.ermao.library.ui.components.WarmPageToolbarIcon
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.launch

@Composable
internal fun ReaderJourneyControls(
    controller: ReaderScreenController,
    navigation: ReaderTextNavigation,
    controlsVisible: Boolean,
    modifier: Modifier,
    results: () -> Unit = {},
    locate: () -> Unit,
) {
    val visit by navigation.visit.collectAsStateWithLifecycle()
    val note by navigation.footnote.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val theme = WarmPageThemeValues
    val colors = theme.colors
    val shape = RoundedCornerShape(theme.radii.task)
    val tools = controller.textTools
    val matches = tools?.search?.collectAsStateWithLifecycle()?.value
    val selected = matches?.selected
    var failed by remember(visit, note) { mutableStateOf(false) }
    note?.let { entry ->
        var expanded by remember(entry) { mutableStateOf(false) }
        fun follow(href: String) {
            scope.launch { failed = !navigation.followFootnote(href) }
        }
        val scroll = rememberScrollState()
        ReaderActionSheet(stringResource(R.string.reader_toc_note), navigation::closeFootnote,
            closeLabel = R.string.reader_toc_close_note, actions = {
                if (expanded || scroll.canScrollForward || scroll.canScrollBackward) WarmPageToolbarIcon(
                    if (expanded) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                    stringResource(if (expanded) R.string.reader_toc_collapse_note else R.string.reader_toc_expand_note),
                    onClick = { expanded = !expanded },
                )
            }) {
            BoxWithConstraints {
                Column(Modifier.heightIn(max = maxHeight * if (expanded) 0.92f else 0.52f)) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(scroll).testTag("reader-footnote")) {
                        Text(entry.text, style = theme.typography.body)
                        entry.links.forEach { link ->
                            TextButton(onClick = { follow(link.href) }) { Text(link.title) }
                        }
                    }
                    if (failed) Text(stringResource(R.string.reader_toc_failed), style = theme.typography.caption)
                    TextButton(onClick = { follow(entry.href) }, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.reader_toc_original))
                    }
                }
            }
        }
    }
    if (!visit.consulting || note != null) return
    fun restore() {
        scope.launch { if (!navigation.travel(ReaderJump.Restore)) failed = true }
    }
    BackHandler(!visit.recovery && !visit.pending) { restore() }
    val bottom = if (controlsVisible) GeneratedDesignTokens.ReaderControls.HomeContentHeight.dp + theme.spacing.two else theme.spacing.one
    var minimized by remember(visit.recovery) { mutableStateOf(false) }
    if (minimized) {
        WarmPageInsetAction(
            onClick = { minimized = false },
            shape = shape,
            modifier = modifier.navigationBarsPadding().padding(bottom = if (controlsVisible) bottom else 0.dp),
        ) { feedback ->
            Surface(modifier = feedback, shape = shape, color = colors.surfaceRaised, border = BorderStroke(theme.components.dividerThickness, colors.divider)) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.reader_toc_mini), style = theme.typography.caption, color = colors.textPrimary)
                    Icon(Icons.Default.ExpandLess, stringResource(R.string.reader_toc_maximize), tint = colors.textPrimary)
                }
            }
        }
        return
    }
    Surface(
        modifier.navigationBarsPadding().padding(start = 8.dp, end = 8.dp, bottom = bottom).testTag("reader-visit"),
        shape = shape, color = colors.surfaceRaised, contentColor = colors.textPrimary,
        border = BorderStroke(theme.components.dividerThickness, colors.divider),
    ) {
        Column(Modifier.padding(horizontal = theme.spacing.one)) {
            if (visit.recovery) {
                Text(stringResource(R.string.reader_toc_recover), Modifier.padding(top = 12.dp), style = theme.typography.callout)
                visit.context?.let { Text(it, style = theme.typography.caption, color = colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            } else if (failed) Text(stringResource(R.string.reader_toc_failed), style = theme.typography.caption)
            if (selected != null && !visit.recovery) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    IconButton(onClick = { failed = !tools.previewResult(selected - 1) }, enabled = selected > 0 && !visit.pending) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.reader_notes_prev))
                    }
                    TextButton(onClick = results) {
                        Text("${stringResource(R.string.reader_notes_return_results)}   ${selected + 1} / ${matches.hits.size}",
                            style = theme.typography.caption)
                    }
                    IconButton(onClick = { failed = !tools.previewResult(selected + 1) }, enabled = selected < matches.hits.lastIndex && !visit.pending) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.reader_notes_next))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                if (selected == null && !visit.recovery) IconButton(onClick = { controller.goPrevious() }, enabled = !visit.pending) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.reader_toc_prev_page))
                }
                val padding = PaddingValues(horizontal = theme.spacing.half, vertical = theme.spacing.one)
                val label = theme.typography.callout.copy(
                    fontSize = GeneratedDesignTokens.ReaderControls.SettingValueSize.sp,
                    textAlign = TextAlign.Center,
                )
                TextButton(onClick = { if (visit.recovery) locate() else restore() },
                    enabled = !visit.pending, modifier = Modifier.weight(1f), contentPadding = padding) {
                    Text(stringResource(if (visit.recovery) R.string.reader_toc_manual else R.string.reader_toc_restore), style = label)
                }
                TextButton(onClick = { scope.launch { failed = !navigation.continueHere() } },
                    enabled = !visit.pending, modifier = Modifier.weight(1f), contentPadding = padding) {
                    Text(stringResource(R.string.reader_toc_commit), style = label)
                }
                if (selected == null && !visit.recovery) IconButton(onClick = { controller.goNext() }, enabled = !visit.pending) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.reader_toc_next_page))
                }
                if (!visit.recovery) IconButton(onClick = { minimized = true }) {
                    Icon(Icons.Default.ExpandMore, stringResource(R.string.reader_toc_minimize))
                }
            }
        }
    }
}
