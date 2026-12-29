package com.ermao.library.features.reader.infrastructure

import android.graphics.Bitmap
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.shared.modules.reader.ComicGuidedPage
import com.ermao.library.shared.modules.reader.ComicPageRegion
import com.ermao.library.shared.modules.reader.ReaderComicDirection
import com.ermao.library.shared.modules.reader.ReaderComicWidePageMode
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Sample the unfiltered page once per layout. Draw the same treated bitmap used for normal reading. */
@Composable
internal fun GuidedComicImage(
    source: Bitmap,
    filtered: Bitmap,
    color: ColorFilter?,
    page: ComicGuidedPage,
    preferences: ReaderPreferences,
    animate: Boolean,
    onResolved: (List<ComicPageRegion>) -> Unit,
    onTap: (Float, Float) -> Unit,
    onStep: (Boolean) -> Unit,
    onTools: () -> Unit,
    onExit: () -> Unit,
) {
    val comic = preferences.comic
    val rtl = comic.direction == ReaderComicDirection.RightToLeft
    val canSwipe = preferences.interaction.swipePageTurn || comic.flow == ReaderReadingMode.ContinuousScroll
    val image = remember(filtered) { filtered.asImageBitmap() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val ratio = constraints.maxWidth.toDouble() * source.height /
            (constraints.maxHeight.coerceAtLeast(1).toDouble() * source.width)
        LaunchedEffect(source, rtl, comic.widePageMode, ratio) {
            val spread = if (source.width <= source.height) null else when (comic.widePageMode) {
                ReaderComicWidePageMode.Whole -> rtl
                ReaderComicWidePageMode.RightFirst -> true
                ReaderComicWidePageMode.LeftFirst -> false
            }
            val panels = withContext(Dispatchers.Default) {
                sampleComicPage(source) { gray, width, height ->
                    ComicPageRegion.panels(gray, width, height, rtl, spread, ratio)
                }
            }
            onResolved(panels)
        }
        val panel = page.panel ?: ComicPageRegion.Full
        var overview by remember(panel) { mutableStateOf(false) }
        var zoom by remember(panel) { mutableFloatStateOf(1f) }
        var offset by remember(panel) { mutableStateOf(Offset.Zero) }
        val target = if (overview) ComicPageRegion.Full else panel
        val frame by animateRectAsState(
            Rect(target.left.toFloat(), target.top.toFloat(), target.right.toFloat(), target.bottom.toFloat()),
            if (animate) tween(240) else snap(), label = "comic-panel",
        )
        fun boundedPan(candidate: Offset, width: Float, height: Float, zoom: Float): Offset {
            val scale = minOf(width / (source.width * frame.width), height / (source.height * frame.height)) * zoom
            val x = (frame.width * source.width * scale - width).coerceAtLeast(0f) / 2f
            val y = (frame.height * source.height * scale - height).coerceAtLeast(0f) / 2f
            return Offset(candidate.x.coerceIn(-x, x), candidate.y.coerceIn(-y, y))
        }
        val label = stringResource(R.string.reader_comic_page, page.page + 1) + " · " + when {
            page.panel == null -> stringResource(R.string.reader_comic_guide)
            page.panels.size == 1 -> stringResource(R.string.reader_comic_guide_whole)
            else -> stringResource(R.string.reader_comic_guide_position, page.index + 1, page.panels.size)
        }
        Canvas(
            Modifier.fillMaxSize().testTag("comic-guided-page").pointerInput(panel, rtl, canSwipe) {
                val slop = viewConfiguration.touchSlop
                val swipeDistance = 36.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val initialZoom = zoom
                    var twoFingers = false
                    var moved = false
                    var handled = false
                    var timeout = viewConfiguration.longPressTimeoutMillis
                    var started = down.uptimeMillis
                    var delta = Offset.Zero
                    while (true) {
                        val event = if (moved || handled) awaitPointerEvent() else {
                            withTimeoutOrNull(timeout.coerceAtLeast(1L)) { awaitPointerEvent() }
                        }
                        if (event == null) {
                            handled = true
                            if (twoFingers) overview = true else onTools()
                            continue
                        }
                        val fingers = event.changes.count { it.pressed }
                        if (fingers >= 2 && !twoFingers) {
                            twoFingers = true
                            started = event.changes.first().uptimeMillis
                        }
                        timeout = (if (twoFingers) 200L else viewConfiguration.longPressTimeoutMillis) -
                            (event.changes.first().uptimeMillis - started)
                        if (!handled && fingers >= 2) {
                            val factor = event.calculateZoom()
                            val pan = event.calculatePan()
                            val next = (zoom * factor).coerceIn(0.72f, 4f)
                            val focus = event.calculateCentroid(useCurrent = false)
                            if (focus.isSpecified) {
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val proposed = offset + pan + (center + offset - focus) * (next / zoom - 1f)
                                offset = boundedPan(proposed, size.width.toFloat(), size.height.toFloat(), next)
                            }
                            zoom = next
                            if (abs(zoom - initialZoom) > 0.04f || pan.getDistance() > slop) moved = true
                        } else if (!handled && !twoFingers) {
                            delta = event.changes.first().position - down.position
                            if (delta.getDistance() > slop) moved = true
                            if (zoom > 1f && moved) {
                                offset = boundedPan(offset + event.calculatePan(), size.width.toFloat(), size.height.toFloat(), zoom)
                            }
                        }
                        event.changes.forEach { it.consume() }
                        if (fingers == 0) break
                    }
                    overview = false
                    if (twoFingers) {
                        if (!handled && initialZoom == 1f && zoom < 0.78f) onExit()
                        zoom = zoom.coerceAtLeast(1f)
                        if (zoom == 1f) offset = Offset.Zero
                    } else if (!handled && !moved) {
                        onTap(down.position.x / size.width, down.position.y / size.height)
                    } else if (!handled && canSwipe && zoom == 1f && maxOf(abs(delta.x), abs(delta.y)) > swipeDistance) {
                        onStep(if (abs(delta.y) > abs(delta.x)) delta.y < 0 else (delta.x > 0) == rtl)
                    }
                }
            },
            contentDescription = label,
        ) {
            val scale = minOf(size.width / (source.width * frame.width), size.height / (source.height * frame.height)) *
                if (overview) 1f else zoom
            val w = source.width * scale
            val h = source.height * scale
            val pan = if (overview) Offset.Zero else boundedPan(offset, size.width, size.height, zoom)
            val origin = center + pan - Offset(frame.center.x * w, frame.center.y * h)
            clipRect(origin.x + frame.left * w, origin.y + frame.top * h, origin.x + frame.right * w, origin.y + frame.bottom * h) {
                withTransform({ translate(origin.x, origin.y); scale(scale, scale, Offset.Zero) }) {
                    drawImage(image, colorFilter = color)
                }
            }
            if (overview) {
                val a = origin + Offset(panel.left.toFloat() * w, panel.top.toFloat() * h)
                val b = origin + Offset(panel.right.toFloat() * w, panel.bottom.toFloat() * h)
                val shade = Color.Black.copy(alpha = 0.48f)
                drawRect(shade, size = Size(size.width, a.y.coerceAtLeast(0f)))
                drawRect(shade, Offset(0f, b.y), Size(size.width, (size.height - b.y).coerceAtLeast(0f)))
                drawRect(shade, Offset(0f, a.y), Size(a.x.coerceAtLeast(0f), b.y - a.y))
                drawRect(shade, Offset(b.x, a.y), Size((size.width - b.x).coerceAtLeast(0f), b.y - a.y))
                drawRect(Color.White, a, Size(b.x - a.x, b.y - a.y), style = Stroke(2.dp.toPx()))
            }
        }
    }
}
