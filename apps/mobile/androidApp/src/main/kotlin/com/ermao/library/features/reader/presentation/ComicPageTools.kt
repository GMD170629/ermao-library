package com.ermao.library.features.reader.presentation

import com.ermao.library.ui.theme.WarmPageThemeValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.GridView
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.ermao.library.R
import com.ermao.library.features.reader.application.ComicOriginal
import com.ermao.library.features.reader.application.ComicPageActions
import com.ermao.library.features.reader.application.ComicPageTarget
import com.ermao.library.shared.modules.reader.ComicPageRegion
import java.io.File
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val ComicOriginal.extension: String
    get() = MimeTypeMap.getSingleton().getExtensionFromMimeType(mediaType) ?: "img"

internal suspend fun ComicOriginal.shareUri(context: Context): Uri = withContext(Dispatchers.IO) {
    val root = File(context.cacheDir, "comic-pages").apply { mkdirs() }
    val file = File.createTempFile("page-", ".$extension", root)
    file.writeBytes(bytes)
    FileProvider.getUriForFile(context, "${context.packageName}.comic.pages", file)
}

@Composable
internal fun ComicPasswordDialog(invalid: Boolean, onDismiss: () -> Unit, unlock: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    fun submit() { if (value.isNotEmpty()) unlock(value) }
    ReaderActionSheet(stringResource(R.string.reader_comic_unlock), onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(WarmPageThemeValues.spacing.one)) {
            OutlinedTextField(
                value = value, onValueChange = { value = it },
                label = { Text(stringResource(R.string.reader_comic_password)) },
                supportingText = {
                    Text(stringResource(if (invalid) R.string.reader_comic_password_error else R.string.reader_comic_password_hint))
                },
                isError = invalid, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().testTag("comic-password").focusRequester(focus),
            )
            LaunchedEffect(focus) { focus.requestFocus() }
            ReaderActionRow {
                ReaderActionButton(stringResource(R.string.reader_comic_cancel), Icons.Default.Close, onClick = onDismiss)
                ReaderActionButton(stringResource(R.string.reader_comic_unlock), Icons.Default.LockOpen,
                    Modifier.testTag("comic-unlock"), enabled = value.isNotEmpty(), onClick = ::submit)
            }
        }
    }
}

@Composable
internal fun ComicPageTools(
    actions: ComicPageActions, target: ComicPageTarget, title: String,
    downloadable: Int, download: suspend (Int) -> Boolean, setCover: (suspend (ComicOriginal) -> Boolean)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val index = target.index
    val close = actions::closePageTools
    var showText by remember { mutableStateOf(false) }
    if (showText || target.region != null) {
        ReaderPageImageDialog(index, target.region, actions::renderOriginal, close)
        return
    }
    var entered by remember { mutableStateOf((index + 1).toString()) }
    var invalid by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var cover by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var count by remember(downloadable) { mutableIntStateOf(minOf(3, downloadable)) }
    fun jump() {
        val page = entered.trim().toIntOrNull()
        if (page != null && page in 1..actions.pageCount && actions.jumpToPage(page - 1)) close()
        else invalid = true
    }
    fun message(id: Int) = Toast.makeText(context, id, Toast.LENGTH_SHORT).show()
    fun runAction(error: Int = R.string.reader_comic_export_failed, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(error) }
            catch (_: OutOfMemoryError) { message(R.string.reader_error_comic_memory) }
            finally { busy = false }
        }
    }
    var toSave by remember { mutableStateOf<ComicOriginal?>(null) }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val image = toSave
        toSave = null
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null && image != null) {
            runAction {
                withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(image.bytes) } }
                message(R.string.reader_comic_saved)
                close()
            }
        }
    }
    val theme = WarmPageThemeValues
    if (cover) {
        ReaderActionSheet(stringResource(R.string.reader_comic_volume_cover), { cover = false }, R.string.reader_comic_tools) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(theme.spacing.two)) {
                Text(stringResource(R.string.reader_comic_cover_confirm, title), style = theme.typography.callout)
                ReaderActionRow {
                    ReaderActionButton(stringResource(R.string.reader_comic_cancel), Icons.Default.Close) { cover = false }
                    ReaderActionButton(stringResource(R.string.reader_comic_volume_cover), Icons.Default.Image) {
                        cover = false
                        runAction(R.string.reader_comic_cover_failed) {
                            if (setCover?.invoke(actions.original(index)) == true) {
                                message(R.string.reader_comic_cover_done)
                                close()
                            } else message(R.string.reader_comic_cover_failed)
                        }
                    }
                }
            }
        }
        return
    }
    ReaderActionSheet(stringResource(R.string.reader_comic_page, index + 1), close,
        closeLabel = R.string.reader_comic_close) {
        Column(Modifier.fillMaxWidth().testTag("comic-page-tools").verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
            if (target.jump) {
                val focus = remember { FocusRequester() }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
                    OutlinedTextField(entered, { entered = it; invalid = false },
                        Modifier.weight(1f).focusRequester(focus).testTag("comic-page-number"), singleLine = true,
                        label = { Text(stringResource(R.string.reader_comic_jump_page, actions.pageCount)) }, isError = invalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { jump() }))
                    ReaderPanelTool(R.string.reader_comic_jump, Icons.AutoMirrored.Filled.ArrowForward, enabled = !busy, onClick = ::jump)
                }
                LaunchedEffect(Unit) { focus.requestFocus() }
                if (invalid) Text(stringResource(R.string.reader_comic_jump_error, actions.pageCount),
                    color = MaterialTheme.colorScheme.error, style = theme.typography.caption)
                return@Column
            }
            if (busy) {
                CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).size(theme.components.controls.iconSize))
            } else {
                ReaderSettingGroup {
                    val original = actions.isOriginal(index)
                    ReaderSettingAction("comicOriginal",
                        stringResource(if (original) R.string.reader_comic_original_ready else R.string.reader_comic_original),
                        enabled = !original) {
                        runAction(R.string.reader_comic_tools_failed) {
                            if (actions.showOriginal(index)) close() else message(R.string.reader_comic_tools_failed)
                        }
                    }
                    ReaderSettingDivider()
                    ReaderSettingLink("comicText", stringResource(R.string.reader_comic_text), "") { showText = true }
                }
                ReaderSettingGroup {
                    ReaderSettingAction("comicSave", stringResource(R.string.reader_comic_save)) {
                        runAction {
                            val image = actions.original(index)
                            toSave = image
                            document.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = image.mediaType
                                putExtra(Intent.EXTRA_TITLE, "${index + 1}.${image.extension}")
                            })
                        }
                    }
                    ReaderSettingDivider()
                    ReaderSettingAction("comicCopy", stringResource(R.string.reader_comic_copy)) {
                        runAction {
                            val uri = actions.original(index).shareUri(context)
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newUri(context.contentResolver, title, uri))
                            message(R.string.reader_comic_copy_done)
                            close()
                        }
                    }
                    ReaderSettingDivider()
                    ReaderSettingAction("comicShare", stringResource(R.string.reader_comic_share)) {
                        runAction {
                            val image = actions.original(index)
                            val uri = image.shareUri(context)
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = image.mediaType
                                putExtra(Intent.EXTRA_STREAM, uri)
                                clipData = ClipData.newUri(context.contentResolver, title, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(send, null))
                            close()
                        }
                    }
                    if (setCover != null) {
                        ReaderSettingDivider()
                        ReaderSettingLink("Illustrations", stringResource(R.string.reader_comic_volume_cover), "") { cover = true }
                    }
                }
                if (downloadable > 0) ReaderSettingGroup {
                    if (choosing) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            ReaderPanelIconButton(stringResource(R.string.reader_comic_fewer), Icons.Default.Remove,
                                enabled = count > 1) { count-- }
                            ReaderActionRow(Modifier.weight(1f)) {
                                ReaderActionButton(stringResource(R.string.reader_comic_download_count, count), Icons.Default.Download) {
                                    runAction(R.string.reader_comic_download_fail) {
                                        val accepted = download(count)
                                        message(if (accepted) R.string.reader_comic_download_done else R.string.reader_comic_download_fail)
                                        if (accepted) close()
                                    }
                                }
                            }
                            ReaderPanelIconButton(stringResource(R.string.reader_comic_more), Icons.Default.Add,
                                enabled = count < downloadable) { count++ }
                        }
                    } else ReaderSettingLink("comicDownload", stringResource(R.string.reader_comic_download), "") { choosing = true }
                }
            }
        }
    }
}

@Composable
internal fun ReaderPageImageDialog(
    page: Int, initialRegion: ComicPageRegion?, render: suspend (Int, Int, Int) -> Bitmap, close: () -> Unit,
) {
    var region by remember { mutableStateOf<ComicPageRegion?>(null) }
    var textPage by remember { mutableStateOf<Bitmap?>(null) }
    val recognizing = initialRegion == null
    val preview: @Composable (Modifier) -> Unit = { modifier ->
        BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            var failed by remember { mutableStateOf(false) }
            val width = constraints.maxWidth
            // Keep the original resolution when results or the keyboard resize the preview.
            val height = if (recognizing) with(LocalDensity.current) {
                LocalConfiguration.current.screenHeightDp.dp.roundToPx()
            } else constraints.maxHeight
            val bitmap by produceState<Bitmap?>(null, page, width, height) {
                try {
                    val decoded = render(page, width, height)
                    if (recognizing) textPage = decoded
                    value = decoded
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { failed = true }
                catch (_: OutOfMemoryError) { failed = true }
            }
            val image = bitmap
            if (image == null) {
                if (failed) Text(stringResource(R.string.reader_comic_tools_failed)) else CircularProgressIndicator()
            } else {
                val area = initialRegion ?: ComicPageRegion.Full
                val x = (image.width * area.left).toInt().coerceAtMost(image.width - 1)
                val y = (image.height * area.top).toInt().coerceAtMost(image.height - 1)
                val w = (ceil(image.width * area.right).toInt() - x).coerceAtLeast(1)
                val h = (ceil(image.height * area.bottom).toInt() - y).coerceAtLeast(1)
                val ratio = w.toFloat() / h
                val fitWidth = minOf(maxWidth, maxHeight * ratio)
                Box(Modifier.size(fitWidth, fitWidth / ratio)) {
                    Image(remember(image, x, y, w, h) {
                        BitmapPainter(image.asImageBitmap(), IntOffset(x, y), IntSize(w, h))
                    }, stringResource(R.string.reader_comic_page, page + 1), Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit)
                    if (recognizing) {
                        val accent = WarmPageThemeValues.colors.actionAccent
                        // Keep the preview bounds fixed while the finger is down.
                        var draft by remember { mutableStateOf<ComicPageRegion?>(null) }
                        Canvas(Modifier.fillMaxSize().testTag("comic-region-selection").pointerInput(page) {
                            var start = Offset.Zero
                            detectDragGestures(
                                onDragStart = { start = it },
                                onDragEnd = { draft?.let { region = it }; draft = null },
                                onDragCancel = { draft = null },
                            ) { change, _ ->
                                change.consume()
                                draft = ComicPageRegion.selection(
                                    start.x.toDouble() / size.width, start.y.toDouble() / size.height,
                                    change.position.x.toDouble() / size.width, change.position.y.toDouble() / size.height,
                                )
                            }
                        }) {
                            (draft ?: region)?.let {
                                val topLeft = Offset(it.left.toFloat() * size.width, it.top.toFloat() * size.height)
                                val rectSize = Size((it.right - it.left).toFloat() * size.width, (it.bottom - it.top).toFloat() * size.height)
                                drawRect(accent.copy(alpha = 0.25f), topLeft, rectSize)
                                drawRect(Color.Black, topLeft, rectSize, style = Stroke(4.dp.toPx()))
                                drawRect(Color.White, topLeft, rectSize, style = Stroke(2.dp.toPx()))
                            }
                        }
                    }
                }
            }
        }
    }
    if (recognizing) {
        val theme = WarmPageThemeValues
        ReaderActionSheet(stringResource(R.string.reader_comic_text), close, closeLabel = R.string.reader_comic_close) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val toolsHeight = maxHeight * 0.68f
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
                    preview(Modifier.weight(1f).readerGroupSurface().padding(theme.spacing.one))
                    textPage?.let { bitmap ->
                        ReaderTranslationTools(bitmap, region, Modifier.heightIn(max = toolsHeight)) { region = null }
                    }
                }
            }
        }
        return
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                preview(Modifier.weight(1f))
                ReaderActionRow(Modifier.readerGroupSurface().padding(WarmPageThemeValues.spacing.half)) {
                    ReaderActionButton(stringResource(R.string.reader_comic_full), Icons.Default.GridView, onClick = close)
                }
            }
        }
    }
}
