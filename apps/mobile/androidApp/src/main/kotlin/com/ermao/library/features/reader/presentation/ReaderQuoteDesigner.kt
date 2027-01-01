package com.ermao.library.features.reader.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.features.reader.application.ReaderTextTools
import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.ReaderQuoteCards
import com.ermao.library.ui.components.controlFeedback
import com.ermao.library.ui.components.selectableSegment
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ReaderQuoteDesigner(
    tools: ReaderTextTools, note: ReaderAnnotation, page: ReaderPagePaper, close: () -> Unit,
) {
    val resources = LocalResources.current
    val notes by tools.notes.collectAsStateWithLifecycle()
    val theme = WarmPageThemeValues
    val title = stringResource(R.string.reader_notes_quote_source).replace("{title}", notes.book.title)
    val author = tools.author.orEmpty().trim()
    var design by remember(note) { mutableStateOf(QuoteDesign()) }
    val filename = if (design.source) notes.book.title.replace('/', '-') else stringResource(R.string.reader_notes_image)
    var retry by remember { mutableIntStateOf(0) }
    var result by remember { mutableIntStateOf(0) }
    val artwork by produceState<List<Bitmap>?>(null, retry, resources) {
        try {
            value = withContext(Dispatchers.IO) {
                val sheet = checkNotNull(BitmapFactory.decodeResource(resources, R.drawable.reader_quote_art))
                ReaderQuoteCards.papers.indices.map {
                    Bitmap.createBitmap(sheet, 0, it * ReaderQuoteCards.artHeight, ReaderQuoteCards.width, ReaderQuoteCards.artHeight)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { value = emptyList() }
    }
    val art = design.paper?.let { artwork?.getOrNull(it) }
    val image = key(page, title, author, art, design, retry) {
        produceState<Bitmap?>(null) {
            if (design.paper != null && art == null) return@produceState
            try {
                value = withContext(Dispatchers.Default) { renderQuoteCard(page, art, note.quote, title, author, design) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { result = R.string.reader_notes_render_error }
        }.value
    }
    ReaderActionSheet(stringResource(R.string.reader_notes_image), close, closeTag = "reader-quote-close") {
        Column(Modifier.fillMaxWidth().heightIn(max = 800.dp).testTag("reader-quote-designer")) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val controlsHeight = maxHeight * 0.62f
                val wide = maxWidth > maxHeight && maxWidth >= 460.dp
                @Composable fun preview(modifier: Modifier) {
                    BoxWithConstraints(
                        modifier.background(theme.colors.textPrimary.copy(alpha = 0.046f), RoundedCornerShape(12.dp))
                            .padding(theme.spacing.one),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (result == R.string.reader_notes_render_error || (design.paper != null && artwork?.isEmpty() == true)) {
                            TextButton({ result = 0; retry++ }) { Text(stringResource(R.string.reader_notes_retry)) }
                        } else if (image == null) {
                            CircularProgressIndicator()
                        } else {
                            val width = minOf(maxWidth, (maxHeight * 0.8f).coerceAtLeast(180.dp))
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                Image(image.asImageBitmap(), stringResource(R.string.reader_notes_preview) + " · " + note.quote,
                                    Modifier.width(width).aspectRatio(image.width.toFloat() / image.height).testTag("reader-quote-preview"),
                                    contentScale = ContentScale.FillWidth)
                            }
                        }
                    }
                }
                @Composable fun options(modifier: Modifier) {
                    Column(modifier) {
                        QuoteControls(page, artwork.orEmpty(), design) { design = it; result = 0 }
                        if (result != 0) Text(stringResource(result), style = theme.typography.caption)
                        ReaderImageActions(image, filename) { result = it }
                    }
                }
                if (wide) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
                        preview(Modifier.weight(0.85f).fillMaxSize())
                        options(Modifier.weight(1.15f).verticalScroll(rememberScrollState()))
                    }
                } else {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
                        preview(Modifier.weight(1f).fillMaxWidth())
                        options(Modifier.fillMaxWidth().heightIn(max = controlsHeight).verticalScroll(rememberScrollState()))
                    }
                }
            }
        }
    }
}

@Composable
private fun QuoteControls(page: ReaderPagePaper, art: List<Bitmap>, design: QuoteDesign, update: (QuoteDesign) -> Unit) {
    val theme = WarmPageThemeValues
    val shape = RoundedCornerShape(theme.radii.coverCompact)
    val names = listOf(
        R.string.reader_notes_current, R.string.reader_notes_mist, R.string.reader_notes_dusk,
        R.string.reader_notes_night, R.string.reader_notes_bough,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
        names.forEachIndexed { position, name ->
            val index = (position - 1).takeIf { it >= 0 }
            val selected = index == design.paper
            val interactions = remember(name) { MutableInteractionSource() }
            Column(
                Modifier.weight(1f).selectable(
                    selected = selected, role = Role.RadioButton,
                    interactionSource = interactions, indication = null,
                    onClick = { update(design.copy(paper = index)) },
                )
                    .padding(vertical = theme.spacing.half),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(2.14f)
                    .then(if (selected) Modifier.border(2.dp, theme.colors.textPrimary, shape) else Modifier)
                    .padding(3.dp).controlFeedback(shape, interactions).background(page.background)) {
                    if (index == null) {
                        ReaderPaperBackdrop(page, Modifier.fillMaxSize().background(page.background))
                        Text("Aa", Modifier.align(Alignment.Center), color = page.ink, fontSize = 12.sp, maxLines = 1)
                    } else art.getOrNull(index)?.let {
                        Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                    if (selected) Icon(Icons.Default.Check, null, Modifier.align(Alignment.BottomEnd).size(18.dp)
                        .background(theme.colors.surfaceRaised, shape), tint = theme.colors.textPrimary)
                }
                Text(stringResource(name), style = theme.typography.caption)
            }
        }
    }
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val labels = listOf(R.string.reader_notes_small, R.string.reader_notes_medium, R.string.reader_notes_large)
        Row {
            labels.forEachIndexed { index, label ->
                val active = design.size == index
                val description = stringResource(R.string.reader_notes_size) + " · " + stringResource(label)
                Box(Modifier.size(READER_ANDROID_TOUCH_TARGET)
                    .selectableSegment(
                        value = index, selected = active, enabled = true, role = Role.RadioButton,
                        insets = PaddingValues(theme.spacing.none), shape = shape,
                        color = theme.colors.actionAccent.copy(alpha = if (active) 0.14f else 0f),
                        onSelect = { update(design.copy(size = it)) },
                    )
                    .semantics { contentDescription = description },
                    contentAlignment = Alignment.Center) {
                    Text("A", fontSize = (13 + index * 3).sp, maxLines = 1)
                }
            }
        }
        IconToggleButton(design.centered, { update(design.copy(centered = it)) }) {
            Icon(if (design.centered) Icons.Default.FormatAlignCenter else Icons.AutoMirrored.Filled.FormatAlignLeft,
                stringResource(R.string.reader_notes_center))
        }
        Row(Modifier.heightIn(min = READER_ANDROID_TOUCH_TARGET)
            .toggleable(design.source, role = Role.Checkbox) { update(design.copy(source = it)) },
            verticalAlignment = Alignment.CenterVertically) {
            Checkbox(design.source, null)
            Text(stringResource(R.string.reader_notes_source), style = theme.typography.caption)
        }
    }
}

@Composable
internal fun ReaderImageActions(image: Bitmap?, filename: String, report: (Int) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun send(saveToGallery: Boolean) {
        if (image == null || busy) return
        busy = true
        report(0)
        scope.launch {
            try {
                context.sendReaderImage(image, saveAs = if (saveToGallery) "$filename.png" else null)
                if (saveToGallery) report(R.string.reader_image_saved)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                report(if (saveToGallery) R.string.reader_notes_save_error else R.string.reader_notes_share_error)
            } finally { busy = false }
        }
    }
    val save = rememberReaderImageSave(denied = { report(R.string.reader_image_permission) }) { send(saveToGallery = true) }
    ReaderActionRow {
        ReaderActionButton(stringResource(R.string.reader_notes_save_image), Icons.Default.Download, enabled = image != null && !busy) {
            save()
        }
        ReaderActionButton(stringResource(R.string.reader_notes_share_quote), Icons.Default.Share, enabled = image != null && !busy) {
            send(saveToGallery = false)
        }
    }
}
