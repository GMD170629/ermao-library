package com.ermao.library.features.reader.presentation

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.core.graphics.withSave
import com.ermao.library.R
import com.ermao.library.shared.core.feedback.OperationFeedbackKind
import com.ermao.library.shared.modules.reader.ReaderQuoteCards
import com.ermao.library.ui.components.showFeedback
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun rememberNoteExport(snackbar: SnackbarHostState): (String, String, Boolean) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<String?>(null) }
    fun complete(uri: Uri?) {
        val text = pending
        pending = null
        if (uri == null) return
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(checkNotNull(text)) }
                }
                snackbar.showFeedback(resources.getString(R.string.reader_notes_exported), OperationFeedbackKind.Success)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snackbar.showFeedback(resources.getString(R.string.reader_notes_not_saved), OperationFeedbackKind.Failure)
            }
        }
    }
    val md = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown"), ::complete)
    val txt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain"), ::complete)
    return { title, text, markdown ->
        pending = text
        val base = title.replace('/', '-')
        if (markdown) md.launch("$base.md") else txt.launch("$base.txt")
    }
}

internal suspend fun Context.copyExcerpt(quote: String, snackbar: SnackbarHostState) {
    try {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(
            ClipData.newPlainText(getString(R.string.reader_notes_copy), quote),
        )
        if (android.os.Build.VERSION.SDK_INT < 33) {
            snackbar.showFeedback(getString(R.string.reader_notes_copy_done), OperationFeedbackKind.Success)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        snackbar.showFeedback(getString(R.string.reader_notes_failure), OperationFeedbackKind.Failure)
    }
}

@Composable
internal fun rememberReaderImageSave(denied: () -> Unit, save: () -> Unit): () -> Unit {
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) save() else denied()
    }
    return {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) save()
        else permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }
}

internal suspend fun Context.saveReaderImage(filename: String, mediaType: String, write: (OutputStream) -> Unit): Uri =
    withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, mediaType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Ermao")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = checkNotNull(contentResolver.insert(collection, values))
        try {
            ensureActive()
            checkNotNull(contentResolver.openOutputStream(uri)).use(write)
            ensureActive()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                check(contentResolver.update(uri, ready, null, null) == 1)
            }
            uri
        } catch (failure: Throwable) {
            try { contentResolver.delete(uri, null, null) }
            catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

internal suspend fun Context.sendReaderImage(bitmap: Bitmap, saveAs: String?) {
    fun write(output: OutputStream) = check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
    if (saveAs != null) {
        saveReaderImage(saveAs, "image/png", ::write)
        return
    }
    val uri = withContext(Dispatchers.IO) {
        val folder = File(cacheDir, "reader-quotes").apply { mkdirs() }
        val file = File.createTempFile("quote-", ".png", folder)
        file.outputStream().use(::write)
        FileProvider.getUriForFile(this@sendReaderImage, "$packageName.reader.quotes", file)
    }
    val label = getString(R.string.reader_notes_share_quote)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(contentResolver, label, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(intent, label))
}

internal data class QuoteDesign(
    val paper: Int? = null,
    val size: Int = 1,
    val centered: Boolean = false,
    val source: Boolean = true,
)

internal fun renderQuoteCard(
    page: ReaderPagePaper, art: Bitmap?, quote: String, title: String, author: String, design: QuoteDesign,
): Bitmap {
    val width = ReaderQuoteCards.width
    val inset = ReaderQuoteCards.inset
    val paper = design.paper?.let { ReaderQuoteCards.papers[it] }
    val ink = paper?.let { it.ink.toColorInt() } ?: page.ink.toArgb()
    val accent = paper?.let { it.accent.toColorInt() } ?: page.accent.toArgb()
    val background = paper?.let { it.paper.toColorInt() } ?: page.background.toArgb()
    fun block(text: String, size: Int, color: Int, face: Typeface, leading: Float): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = face
            textSize = size.toFloat()
            this.color = color
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width - inset * 2)
            .setAlignment(if (design.centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, leading).setIncludePad(false).build()
    }
    val body = block(quote, ReaderQuoteCards.sizes[design.size], ink, Typeface.SERIF, 1.4f)
    val book = if (design.source) block(title, 38, ink, Typeface.SERIF, 1.3f) else null
    val credit = if (design.source && author.isNotBlank()) block(author, 30, accent, Typeface.SANS_SERIF, 1.3f) else null
    val group = 118 + body.height + (book?.let { 112 + it.height } ?: 0) + (credit?.let { 12 + it.height } ?: 0)
    val footer = if (art == null) 0 else ReaderQuoteCards.artHeight
    val height = maxOf(ReaderQuoteCards.minHeight, group + 176 + footer)
    val bitmap = createBitmap(width, height)
    val canvas = Canvas(bitmap)
    val top = height - footer
    canvas.drawColor(background)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (art != null) {
        canvas.drawBitmap(art, 0f, top.toFloat(), null)
        paint.shader = LinearGradient(0f, top.toFloat(), 0f, top + 56f, background, background and 0x00ffffff, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, top.toFloat(), width.toFloat(), top + 56f, paint)
        paint.shader = null
    } else if (page.image != null) {
        val photo = page.image.asAndroidBitmap()
        val scale = maxOf(width.toFloat() / photo.width, height.toFloat() / photo.height)
        val left = (width - photo.width * scale) / 2
        val y = (height - photo.height * scale) / 2
        val tint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (255 * .24f).toInt() }
        canvas.drawBitmap(photo, null, RectF(left, y, width - left, height - y), tint)
    } else {
        CanvasDrawScope().draw(
            Density(width / 360f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(canvas),
            Size(width.toFloat(), height.toFloat()),
        ) { drawPaperTexture(page.texture, page.background.luminance() < .45f) }
    }
    paint.color = accent
    canvas.translate(inset.toFloat(), (top - group) / 2f)
    val center = if (design.centered) width / 2f - inset else 0f
    val curl = Path().apply {
        moveTo(38f, 0f)
        quadTo(3f, 13f, 0f, 45f)
        cubicTo(-2f, 76f, 38f, 79f, 38f, 53f)
        quadTo(37f, 38f, 20f, 37f)
        quadTo(21f, 20f, 42f, 8f)
        close()
    }
    canvas.withSave {
        if (design.centered) translate(center - 44f, 0f)
        drawPath(curl, paint)
        translate(46f, 0f)
        drawPath(curl, paint)
    }
    canvas.translate(0f, 118f)
    body.draw(canvas)
    if (book != null) {
        canvas.translate(0f, body.height + 50f)
        val edge = if (design.centered) center - 36f else 0f
        canvas.drawRect(edge, 0f, edge + 72f, 4f, paint)
        canvas.translate(0f, 62f)
        book.draw(canvas)
        canvas.translate(0f, book.height + 12f)
        credit?.draw(canvas)
    }
    return bitmap
}
