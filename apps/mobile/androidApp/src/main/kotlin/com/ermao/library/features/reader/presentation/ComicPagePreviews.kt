package com.ermao.library.features.reader.presentation

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material3.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.outlined.Folder
import com.ermao.library.shared.modules.reader.ComicArchiveOrder
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.ermao.library.R
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.features.reader.application.ReaderTocNode
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.CancellationException

internal typealias ComicPreviewLoader = suspend (Int) -> Bitmap?

@Composable
internal fun ComicPageGrid(
    entries: List<ReaderTocNode>,
    current: Int,
    enabled: Boolean,
    loader: ComicPreviewLoader,
    onSelect: (ReaderTocEntry) -> Unit,
    markedPages: Set<Int> = emptySet(),
) {
    val colors = WarmPageThemeValues.colors
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val numbers = remember(locale) { java.text.NumberFormat.getIntegerInstance(locale) }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = current.coerceIn(entries.indices))
    var held by remember { mutableStateOf<Int?>(null) }
    val open by rememberUpdatedState(onSelect)
    Column(Modifier.fillMaxSize().testTag(READER_CONTENTS_LIST_TEST_TAG)) {
        val sections = remember(entries) { ComicArchiveOrder.sections(entries.map { it.entry.title }) }
        if (sections.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sections, key = { it.firstPage }) { section ->
                    ReaderPanelTool(section.name, Icons.Outlined.Folder,
                        modifier = Modifier.testTag("comic-child-archive-${section.firstPage}"), enabled = enabled,
                    ) { open(entries[section.firstPage].entry) }
                }
            }
        }
        Text(stringResource(R.string.reader_comic_peek_hint), color = colors.textSecondary,
            style = WarmPageThemeValues.typography.label, modifier = Modifier.padding(bottom = 8.dp))
        LazyVerticalGrid(
            columns = GridCells.Adaptive(92.dp),
            modifier = Modifier.fillMaxSize().testTag("reader-comic-pages"),
            state = grid,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(entries, key = { _, node -> node.entry.id }) { index, node ->
                val active = current == index
                val title = stringResource(R.string.reader_comic_page, index + 1)
                Column(
                    modifier = Modifier
                        .testTag("reader-comic-preview-$index")
                        .clip(RoundedCornerShape(WarmPageThemeValues.radii.control))
                        .background(if (active) colors.actionAccent else colors.surfaceRaised)
                        .semantics(mergeDescendants = true) {
                            selected = active
                            role = Role.Button
                            contentDescription = title
                            if (!enabled) disabled()
                            onClick { if (enabled) open(node.entry); enabled }
                        }
                        .onKeyEvent {
                            if (enabled && it.type == KeyEventType.KeyUp && it.key in listOf(Key.Enter, Key.DirectionCenter)) {
                                open(node.entry)
                                true
                            } else false
                        }
                        .focusable(enabled)
                        .pointerInput(index, enabled) {
                            if (!enabled) return@pointerInput
                            detectTapGestures(
                                onPress = {
                                    try { tryAwaitRelease() } finally {
                                        if (held == index) held = null
                                    }
                                },
                                onLongPress = { held = index },
                                onTap = { open(node.entry) },
                            )
                        }
                        .padding(5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box {
                        ReaderPreviewImage(index, loader, Modifier.fillMaxWidth().aspectRatio(0.75f))
                        if (index in markedPages) {
                            Icon(Icons.Default.Bookmark, stringResource(R.string.reader_comic_bookmark_marked),
                                Modifier.align(Alignment.TopEnd).background(colors.surfaceRaised, RoundedCornerShape(4.dp)).size(20.dp),
                                tint = colors.actionAccent)
                        }
                    }
                    Text(numbers.format(index + 1), color = if (active) colors.onAction else colors.textPrimary)
                }
            }
        }
    }
    held?.let { index ->
        Popup(alignment = Alignment.Center, properties = PopupProperties(focusable = false, dismissOnClickOutside = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)), contentAlignment = Alignment.Center) {
                ReaderPreviewCard(index, loader, Modifier.fillMaxWidth(0.87f).fillMaxHeight(0.74f))
            }
        }
    }
}

@Composable
internal fun ReaderPreviewCard(index: Int, loader: ComicPreviewLoader, modifier: Modifier, pdf: Boolean = false) {
    val colors = WarmPageThemeValues.colors
    Column(
        modifier.testTag(if (pdf) "reader-pdf-preview-card" else "reader-comic-preview-card").clip(RoundedCornerShape(WarmPageThemeValues.radii.control))
            .background(colors.surfaceRaised).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ReaderPreviewImage(index, loader, Modifier.weight(1f).fillMaxWidth(), recycleOnDispose = pdf)
        Text(stringResource(R.string.reader_comic_preview, index + 1), color = colors.textPrimary)
    }
}

@Composable
internal fun ReaderPreviewImage(index: Int, loader: ComicPreviewLoader, modifier: Modifier, recycleOnDispose: Boolean = false) {
    key(index) {
        var loaded by remember { mutableStateOf(false) }
        val image by produceState<Bitmap?>(null, index) {
            value = try {
                loader(index)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            loaded = true
            if (recycleOnDispose) awaitDispose { value?.recycle() }
        }
        Box(modifier, contentAlignment = Alignment.Center) {
            val bitmap = image
            when {
                bitmap != null -> Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                !loaded -> CircularProgressIndicator(Modifier.size(20.dp))
                else -> Text(stringResource(R.string.reader_comic_no_preview), style = WarmPageThemeValues.typography.label)
            }
        }
    }
}
