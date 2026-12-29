package com.ermao.library.features.reader.infrastructure

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.content.Context
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.graphics.toColorInt
import com.ermao.library.features.reader.application.ReaderPdfTextTools
import kotlin.math.hypot
import android.graphics.Matrix
import android.graphics.Rect
import android.view.Gravity
import android.widget.FrameLayout
import androidx.appcompat.widget.AppCompatButton
import com.ermao.library.R
import java.util.logging.Level
import java.util.logging.Logger
import com.ermao.library.shared.modules.reader.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.ReaderPdfBox
import com.ermao.library.shared.modules.reader.ReaderPdfCropMargins
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import com.ermao.library.shared.modules.reader.detectPdfCropBox
import com.ermao.library.shared.modules.reader.pdfCropBox
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun FrameLayout.pdfRetryButton(
    index: Int, error: Throwable, gravity: Int = Gravity.TOP or Gravity.CENTER_HORIZONTAL, retry: () -> Unit,
): AppCompatButton {
    Logger.getLogger("MobileReader").log(Level.WARNING, "reader_pdf_page_failed", error)
    val button = AppCompatButton(context).apply {
        text = resources.getString(R.string.reader_pdf_retry_page, index + 1)
        setCompoundDrawablesRelativeWithIntrinsicBounds(android.R.drawable.ic_popup_sync, 0, 0, 0)
        setOnClickListener {
            this@pdfRetryButton.removeView(this)
            retry()
        }
    }
    addView(button, FrameLayout.LayoutParams(-2, -2, gravity))
    return button
}

internal suspend fun ShukuPdfiumDocument.sampleCrop(index: Int, width: Double, height: Double): ReaderPdfBox? =
    withContext(Dispatchers.Default) {
        val factor = ReaderNavigationPolicy.PDF_CROP_SAMPLE_LONG_EDGE / maxOf(width, height)
        val w = (width * factor).roundToInt().coerceAtLeast(1)
        val h = (height * factor).roundToInt().coerceAtLeast(1)
        val sample = renderPage(index, w, h)
        try {
            val row = IntArray(w)
            val pixels = ByteArray(w * h)
            for (y in 0 until h) {
                ensureActive()
                sample.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    val color = row[x]
                    pixels[y * w + x] = minOf(color ushr 16 and 255, color ushr 8 and 255, color and 255).toByte()
                }
            }
            detectPdfCropBox(pixels, w, h)
        } finally {
            sample.recycle()
        }
    }

internal fun PdfPageLayout.display(view: PdfPageImage, image: Bitmap) {
    view.pageLayout = this
    val origin = screenAt(ReaderPdfPoint(0.0, 0.0))
    val right = screenAt(ReaderPdfPoint(1.0, 0.0))
    val bottom = screenAt(ReaderPdfPoint(0.0, 1.0))
    val matrix = Matrix().apply {
        setPolyToPoly(
            floatArrayOf(0f, 0f, image.width.toFloat(), 0f, 0f, image.height.toFloat()), 0,
            floatArrayOf(origin.x.toFloat(), origin.y.toFloat(), right.x.toFloat(), right.y.toFloat(),
                bottom.x.toFloat(), bottom.y.toFloat()), 0, 3,
        )
    }
    view.clipBounds = Rect(
        clipLeft.roundToInt().coerceIn(0, viewWidth), clipTop.roundToInt().coerceIn(0, viewHeight),
        clipRight.roundToInt().coerceIn(0, viewWidth), clipBottom.roundToInt().coerceIn(0, viewHeight),
    )
    view.imageMatrix = matrix
}

internal suspend fun ShukuPdfiumDocument.thumbnail(index: Int, preferences: ReaderPdfPreferences): Bitmap {
    val size = pageSize(index)
    val width = size.widthPoints.toDouble()
    val height = size.heightPoints.toDouble()
    val scale = ReaderNavigationPolicy.PDF_THUMBNAIL_LONG_EDGE / maxOf(width, height)
    val detected = if (preferences.cropMargins == ReaderPdfCropMargins.Auto) sampleCrop(index, width, height) else null
    val box = pdfCropBox(preferences.copy(rotation = 0), detected)
    val w = (width * scale).roundToInt().coerceAtLeast(1)
    val h = (height * scale).roundToInt().coerceAtLeast(1)
    val image = renderPage(index, w, h, preferences)
    val x = (box.left * w).toInt().coerceIn(0, w - 1)
    val y = (box.top * h).toInt().coerceIn(0, h - 1)
    val result = Bitmap.createBitmap(
        image, x, y, (box.right * w).roundToInt().coerceIn(x + 1, w) - x,
        (box.bottom * h).roundToInt().coerceIn(y + 1, h) - y,
        Matrix().apply { setRotate(preferences.rotation.toFloat()) }, true,
    )
    if (result !== image) image.recycle()
    return result
}

/** Draw marks after the PDF raster. A rotation or a sharper bitmap never mutates an anchor. */
internal class PdfPageImage(context: Context, private val tools: ReaderPdfTextTools) : AppCompatImageView(context) {
    var page = -1
    var pageLayout: PdfPageLayout? = null
    var drag: Pair<ReaderPdfPoint, ReaderPdfPoint>? = null
        set(value) { field = value; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val layout = pageLayout ?: return
        if (drawable == null) return
        val marks = tools.marks(page)
        if (marks.isEmpty() && drag == null) return
        val origin = layout.screenAt(ReaderPdfPoint(0.0, 0.0))
        fun distance(point: ReaderPdfPoint): Float = layout.screenAt(point).let {
            hypot(it.x - origin.x, it.y - origin.y).toFloat()
        }
        val w = distance(ReaderPdfPoint(1.0, 0.0))
        val h = distance(ReaderPdfPoint(0.0, 1.0))
        val unit = resources.displayMetrics.density
        val save = canvas.save()
        canvas.translate(origin.x.toFloat(), origin.y.toFloat())
        canvas.rotate(layout.preferences.rotation.toFloat())
        for (mark in marks) {
            paint.color = mark.tint.toColorInt()
            paint.style = Paint.Style.FILL
            paint.strokeWidth = 1.5f * unit
            for (box in mark.boxes) {
                val x = box.left.toFloat() * w
                val y = box.top.toFloat() * h
                val right = box.right.toFloat() * w
                val bottom = box.bottom.toFloat() * h
                when (mark.style) {
                    "underline" -> canvas.drawLine(x, bottom, right, bottom, paint)
                    "strike" -> canvas.drawLine(x, (bottom + y) / 2, right, (bottom + y) / 2, paint)
                    "wavy" -> {
                        paint.style = Paint.Style.STROKE
                        line.reset()
                        line.moveTo(x, bottom)
                        var start = x
                        var rise = 2f * unit
                        while (start < right) {
                            val next = minOf(right, start + 4f * unit)
                            if (next <= start) break
                            line.quadTo((start + next) / 2, bottom + rise, next, bottom)
                            start = next
                            rise = -rise
                        }
                        canvas.drawPath(line, paint)
                    }
                    else -> {
                        paint.alpha = if (mark.noteId != null) 85 else 115
                        canvas.drawRect(x, y, right, bottom, paint)
                    }
                }
            }
        }
        drag?.let { (a, b) ->
            paint.style = Paint.Style.FILL
            paint.color = 0x60459D89
            canvas.drawRect(minOf(a.x, b.x).toFloat() * w, minOf(a.y, b.y).toFloat() * h,
                maxOf(a.x, b.x).toFloat() * w, maxOf(a.y, b.y).toFloat() * h, paint)
        }
        canvas.restoreToCount(save)
    }
}
