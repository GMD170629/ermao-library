package com.ermao.library.features.reader.presentation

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.ermao.library.features.reader.infrastructure.sampleComicPage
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reader_comic_unlock)) },
        text = {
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
        },
        confirmButton = {
            Button(onClick = ::submit, enabled = value.isNotEmpty(), modifier = Modifier.testTag("comic-unlock")) {
                Text(stringResource(R.string.reader_comic_unlock))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.reader_comic_cancel)) } },
    )
}

@Composable
internal fun RenameComicBookmark(name: String, save: (String) -> Boolean, close: () -> Unit) {
    var text by remember(name) { mutableStateOf(name) }
    var failed by remember { mutableStateOf(false) }
    fun submit() { if (save(text.trim())) close() else failed = true }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.reader_comic_bookmark_rename)) },
        text = {
            Column {
                OutlinedTextField(text, { text = it; failed = false }, Modifier.testTag("comic-bookmark-name"), singleLine = true,
                    label = { Text(stringResource(R.string.reader_comic_bookmark_name)) },
                    isError = failed, keyboardActions = KeyboardActions(onDone = { submit() }))
                if (failed) Text(stringResource(R.string.reader_comic_bookmark_error), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { Button(onClick = ::submit, enabled = text.isNotBlank()) { Text(stringResource(R.string.reader_comic_bookmark_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.reader_comic_cancel)) } })
}

@Composable
internal fun ComicPageTools(
    actions: ComicPageActions, target: ComicPageTarget, title: String, rtl: Boolean,
    downloadable: Int, download: suspend (Int) -> Boolean, setCover: (suspend (ComicOriginal) -> Boolean)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val index = target.index
    val close = actions::closePageTools
    var imageMode by remember { mutableStateOf<String?>(if (target.region != null) "focus" else null) }
    if (imageMode != null) {
        ComicImageDialog(actions, target, requireNotNull(imageMode), rtl, close)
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
    if (cover) {
        AlertDialog(onDismissRequest = { cover = false },
            title = { Text(stringResource(R.string.reader_comic_volume_cover)) },
            text = { Text(stringResource(R.string.reader_comic_cover_confirm, title)) },
            confirmButton = {
                Button(onClick = {
                    cover = false
                    runAction(R.string.reader_comic_cover_failed) {
                        if (setCover?.invoke(actions.original(index)) == true) {
                            message(R.string.reader_comic_cover_done)
                            close()
                        } else message(R.string.reader_comic_cover_failed)
                    }
                }) { Text(stringResource(R.string.reader_comic_volume_cover)) }
            },
            dismissButton = { TextButton(onClick = { cover = false }) { Text(stringResource(R.string.reader_comic_cancel)) } })
        return
    }
    Dialog(onDismissRequest = close) {
        Surface(shape = RoundedCornerShape(20.dp), modifier = Modifier.imePadding().testTag("comic-page-tools")) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.reader_comic_page, index + 1), Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = close) { Text(stringResource(R.string.reader_comic_close)) }
                }
                val focus = remember { FocusRequester() }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(entered, { entered = it; invalid = false },
                        Modifier.weight(1f).focusRequester(focus).testTag("comic-page-number"), singleLine = true,
                        label = { Text(stringResource(R.string.reader_comic_jump_page, actions.pageCount)) }, isError = invalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { jump() }))
                    Button(onClick = ::jump) { Text(stringResource(R.string.reader_comic_jump)) }
                }
                LaunchedEffect(target.jump) { if (target.jump) focus.requestFocus() }
                if (invalid) Text(stringResource(R.string.reader_comic_jump_error, actions.pageCount),
                    color = MaterialTheme.colorScheme.error)
                if (busy) {
                    CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).size(24.dp))
                } else {
                    val original = actions.isOriginal(index)
                    Row {
                        TextButton(onClick = {
                            runAction(R.string.reader_comic_tools_failed) {
                                if (actions.showOriginal(index)) close() else message(R.string.reader_comic_tools_failed)
                            }
                        }, enabled = !original, modifier = Modifier.weight(1f)) {
                            Text(stringResource(if (original) R.string.reader_comic_original_ready else R.string.reader_comic_original))
                        }
                        TextButton({ imageMode = "select" }, Modifier.weight(1f)) { Text(stringResource(R.string.reader_comic_select)) }
                    }
                    Row {
                        TextButton({ imageMode = "panels" }, Modifier.weight(1f)) { Text(stringResource(R.string.reader_comic_panels)) }
                        TextButton({ imageMode = "text" }, Modifier.weight(1f)) { Text(stringResource(R.string.reader_comic_text)) }
                    }
                    Row {
                        if (actions.pageCount > 1) {
                            TextButton({ imageMode = "pair" }, Modifier.weight(1f)) { Text(stringResource(R.string.reader_comic_pair)) }
                        }
                        if (setCover != null) {
                            TextButton({ cover = true }, Modifier.weight(1f)) { Text(stringResource(R.string.reader_comic_volume_cover)) }
                        }
                    }
                    Row {
                        TextButton({
                            runAction {
                                val image = actions.original(index)
                                toSave = image
                                document.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                    addCategory(Intent.CATEGORY_OPENABLE)
                                    type = image.mediaType
                                    putExtra(Intent.EXTRA_TITLE, "${index + 1}.${image.extension}")
                                })
                            }
                        }, Modifier.weight(1f)) { Text(stringResource(R.string.reader_comic_save)) }
                        TextButton({
                            runAction {
                                val uri = actions.original(index).shareUri(context)
                                context.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newUri(context.contentResolver, title, uri))
                                message(R.string.reader_comic_copy_done)
                                close()
                            }
                        }, Modifier.weight(1f)) { Text(stringResource(R.string.reader_comic_copy)) }
                        TextButton({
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
                        }, Modifier.weight(1f)) { Text(stringResource(R.string.reader_comic_share)) }
                    }
                    if (downloadable > 0) {
                        if (choosing) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ count-- }, enabled = count > 1) { Text("−") }
                                Button({
                                    runAction(R.string.reader_comic_download_fail) {
                                        val accepted = download(count)
                                        message(if (accepted) R.string.reader_comic_download_done else R.string.reader_comic_download_fail)
                                        if (accepted) close()
                                    }
                                }, Modifier.weight(1f)) { Text(stringResource(R.string.reader_comic_download_count, count)) }
                                TextButton({ count++ }, enabled = count < downloadable) { Text("+") }
                            }
                        } else TextButton({ choosing = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.reader_comic_download)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComicImageDialog(
    actions: ComicPageActions, target: ComicPageTarget, mode: String, rtl: Boolean, close: () -> Unit,
) {
    val context = LocalContext.current
    var reverse by remember { mutableStateOf(rtl) }
    var region by remember { mutableStateOf<ComicPageRegion?>(null) }
    val guided = mode == "panels"
    var textPage by remember { mutableStateOf<Bitmap?>(null) }
    var pageIndex by remember { mutableIntStateOf(target.index) }
    var panels by remember(pageIndex) { mutableStateOf(emptyList<ComicPageRegion>()) }
    var panel by remember { mutableIntStateOf(0) }
    val selected = if (panel < 0) panels.lastIndex else panel
    fun move(step: Int) {
        val next = selected + step
        if (next in panels.indices) {
            panel = next
        } else if (pageIndex + step in 0 until actions.pageCount && actions.jumpToPage(pageIndex + step)) {
            pageIndex += step
            panel = if (step > 0) 0 else -1
        }
    }
    val first = if (mode == "pair") actions.temporarySpreadStart(target.index) else pageIndex
    val pages = if (mode != "pair") listOf(first) else if (reverse) listOf(first + 1, first) else listOf(first, first + 1)
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                if (guided) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.reader_comic_page, first + 1))
                        if (panels.isNotEmpty()) {
                            Text(if (panels.size == 1) stringResource(R.string.reader_comic_panel_whole)
                                 else stringResource(R.string.reader_comic_panel_count, selected + 1, panels.size),
                                Modifier.testTag("comic-panel-count"))
                        }
                    }
                }
                if (mode == "select") Text(stringResource(R.string.reader_comic_select_note), style = MaterialTheme.typography.bodyMedium)
                if (mode == "text") Text(stringResource(R.string.reader_comic_text_hint), style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    pages.forEach { page ->
                        key(page) {
                            BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                var failed by remember { mutableStateOf(false) }
                                val width = constraints.maxWidth
                                val height = constraints.maxHeight
                                val bitmap by produceState<Bitmap?>(null, page, width, height) {
                                    try {
                                        val decoded = actions.renderOriginal(page, width, height)
                                        if (guided) {
                                            val detected = withContext(Dispatchers.Default) {
                                                sampleComicPage(decoded) { gray, w, h -> ComicPageRegion.panels(gray, w, h, rtl) }
                                            }
                                            panels = detected
                                        }
                                        if (mode == "text") textPage = decoded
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
                                    val area = panels.getOrNull(selected) ?: target.region ?: ComicPageRegion.Full
                                    val x = (image.width * area.left).toInt().coerceAtMost(image.width - 1)
                                    val y = (image.height * area.top).toInt().coerceAtMost(image.height - 1)
                                    val w = (ceil(image.width * area.right).toInt() - x).coerceAtLeast(1)
                                    val h = (ceil(image.height * area.bottom).toInt() - y).coerceAtLeast(1)
                                    val ratio = w.toFloat() / h
                                    val fitWidth = minOf(maxWidth, maxHeight * ratio)
                                    val swipe = if (!guided) Modifier else Modifier.pointerInput(page, selected, rtl) {
                                        var distance = 0f
                                        detectDragGestures(
                                            onDragStart = { distance = 0f },
                                            onDragEnd = {
                                                if (kotlin.math.abs(distance) > 30.dp.toPx()) move(if ((distance > 0) == rtl) 1 else -1)
                                            },
                                        ) { change, delta ->
                                            change.consume()
                                            distance += delta.x
                                        }
                                    }
                                    Box(Modifier.size(fitWidth, fitWidth / ratio).then(swipe)) {
                                        Image(remember(image, x, y, w, h) {
                                            BitmapPainter(image.asImageBitmap(), IntOffset(x, y), IntSize(w, h))
                                        }, stringResource(R.string.reader_comic_page, page + 1), Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Fit)
                                        if (mode == "select" || mode == "text") {
                                            val accent = MaterialTheme.colorScheme.primaryContainer
                                            Canvas(Modifier.fillMaxSize().testTag("comic-region-selection").pointerInput(page) {
                                                var start = Offset.Zero
                                                detectDragGestures(
                                                    onDragStart = { start = it; region = null },
                                                    onDragCancel = { region = null },
                                                ) { change, _ ->
                                                    change.consume()
                                                    region = ComicPageRegion.selection(
                                                        start.x.toDouble() / size.width, start.y.toDouble() / size.height,
                                                        change.position.x.toDouble() / size.width, change.position.y.toDouble() / size.height,
                                                    )
                                                }
                                            }) {
                                                region?.let {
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
                    }
                }
                textPage?.let { page ->
                    Surface(shape = MaterialTheme.shapes.large) { ComicTextTools(page, region) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    @Composable fun stepButton(step: Int) {
                        val enabled = if (step > 0) selected < panels.lastIndex || first + 1 < actions.pageCount
                            else selected > 0 || first > 0
                        Button(onClick = { move(step) }, enabled = enabled) {
                            Text(stringResource(if (step > 0) R.string.reader_comic_panel_next else R.string.reader_comic_panel_previous))
                        }
                    }
                    if (guided) stepButton(if (rtl) 1 else -1)
                    TextButton(close) { Text(stringResource(R.string.reader_comic_full), color = Color.White) }
                    if (guided) stepButton(if (rtl) -1 else 1)
                    if (mode == "pair") {
                        Button({ reverse = !reverse }) { Text(stringResource(R.string.reader_comic_pair_swap)) }
                    } else if (mode == "select") {
                        Button(onClick = {
                            val saved = region?.let { actions.saveRegion(first, it) } == true
                            Toast.makeText(context, if (saved) R.string.reader_comic_select_saved else R.string.reader_comic_bookmark_error, Toast.LENGTH_SHORT).show()
                            if (saved) close()
                        }, enabled = region != null) { Text(stringResource(R.string.reader_comic_select_save)) }
                    }
                }
            }
        }
    }
}
