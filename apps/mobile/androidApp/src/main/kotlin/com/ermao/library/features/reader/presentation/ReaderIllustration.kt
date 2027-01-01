package com.ermao.library.features.reader.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ermao.library.R
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.outlined.ZoomOutMap
import com.ermao.library.ui.components.WarmPageToolbarIcon

@Composable
internal fun ReaderIllustration(data: String, close: () -> Unit) {
    val theme = WarmPageThemeValues
    var result by remember { mutableIntStateOf(0) }
    val bitmap by produceState<Bitmap?>(null, data) {
        value = withContext(Dispatchers.Default) {
            val bytes = Base64.decode(data, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
        if (value == null) result = R.string.reader_comfort_image_error
    }
    var view by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(1f) }
    var translation by remember { mutableStateOf(Offset.Zero) }
    fun zoom(ratio: Float, pan: Offset = Offset.Zero, point: Offset? = null) {
        val image = bitmap ?: return
        val next = (scale * ratio).coerceAtLeast(1f)
        val center = Offset(view.width / 2f, view.height / 2f)
        val relative = (point ?: center) - center
        val resultOffset = relative + (translation - relative) * (next / scale) + pan
        val fit = minOf(center.x / image.width, center.y / image.height)
        val limit = Offset(
            (image.width * fit * next - center.x).coerceAtLeast(0f),
            (image.height * fit * next - center.y).coerceAtLeast(0f),
        )
        translation = Offset(resultOffset.x.coerceIn(-limit.x, limit.x), resultOffset.y.coerceIn(-limit.y, limit.y))
        scale = next
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().testTag("reader-illustration"),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                WarmPageToolbarIcon(Icons.Default.Remove, stringResource(R.string.reader_comfort_zoom_out),
                    onClick = { zoom(0.8f) }, overImage = true)
                WarmPageToolbarIcon(Icons.Outlined.ZoomOutMap, stringResource(R.string.reader_comfort_reset_zoom),
                    onClick = { zoom(1 / scale) }, overImage = true,
                    modifier = Modifier.semantics { stateDescription = NumberFormat.getPercentInstance().format(scale) })
                WarmPageToolbarIcon(Icons.Default.Add, stringResource(R.string.reader_comfort_zoom_in),
                    onClick = { zoom(1.25f) }, overImage = true)
                Box(Modifier.weight(1f))
                WarmPageToolbarIcon(Icons.Default.Close, stringResource(R.string.reader_comfort_close), close,
                    modifier = Modifier.testTag("reader-illustration-close"), overImage = true)
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { view = it; translation = Offset.Zero }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoom(if (scale > 1f) 1 / scale else 2f, point = it) }) }
                .pointerInput(Unit) { detectTransformGestures { center, pan, ratio, _ -> zoom(ratio, pan, center) } }) {
                bitmap?.let { image -> Image(image.asImageBitmap(), stringResource(R.string.reader_comfort_image),
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = translation.x
                        translationY = translation.y
                    }) }
            }
            if (result != 0) Text(stringResource(result), style = theme.typography.caption, color = Color.White)
            Box(Modifier.fillMaxWidth().background(theme.colors.surfaceRaised).padding(theme.spacing.two)) {
                ReaderImageActions(bitmap, "illustration") { result = it }
            }
        }
    }
}
