package com.ermao.library.features.reader.infrastructure

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import com.ermao.library.shared.modules.reader.ComicImageTreatment
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun ComicImageTreatment.colorFilter(): ColorFilter? {
    if (identity) return null
    val bias = (offset * 255.0).toFloat()
    return ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
        red.toFloat(), 0f, 0f, 0f, bias,
        0f, green.toFloat(), 0f, 0f, bias,
        0f, 0f, blue.toFloat(), 0f, bias,
        0f, 0f, 0f, 1f, 0f,
    )))
}

/** Stream three rows per pass instead of allocating an entire ARGB buffer for each filter. */
internal suspend fun Bitmap.filterComicLines(treatment: ComicImageTreatment): Bitmap {
    val w = width
    val h = height
    fun convolution(lines: Boolean, source: (Int, IntArray) -> Unit): (Int, IntArray) -> Unit {
        val kernel = ComicImageTreatment.kernel(lines)
        val divisor = ComicImageTreatment.divisor(lines)
        val rows = Array(3) { IntArray(w) }
        var loaded = -1
        return { y, out ->
            while (loaded < minOf(y + 1, h - 1)) {
                loaded++
                source(loaded, rows[loaded % 3])
            }
            val middle = rows[y % 3]
            for (x in 0 until w) {
                var red = 0
                var green = 0
                var blue = 0
                var key = 0
                for (dy in -1..1) {
                    val row = rows[(y + dy).coerceIn(0, h - 1) % 3]
                    for (dx in -1..1) {
                        val weight = kernel[key++]
                        if (weight == 0) continue
                        val color = row[(x + dx).coerceIn(0, w - 1)]
                        red += ((color ushr 16) and 255) * weight
                        green += ((color ushr 8) and 255) * weight
                        blue += (color and 255) * weight
                    }
                }
                out[x] = (middle[x] and -0x1000000) or
                    (((red + divisor / 2) / divisor).coerceIn(0, 255) shl 16) or
                    (((green + divisor / 2) / divisor).coerceIn(0, 255) shl 8) or
                    ((blue + divisor / 2) / divisor).coerceIn(0, 255)
            }
        }
    }
    var read: (Int, IntArray) -> Unit = { row, out -> getPixels(out, 0, w, 0, row, w, 1) }
    if (treatment.descreen) read = convolution(false, read)
    if (treatment.sharpen) read = convolution(true, read)
    val output = createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val row = IntArray(w)
    val context = currentCoroutineContext()
    for (y in 0 until h) {
        context.ensureActive()
        read(y, row)
        output.setPixels(row, 0, w, 0, y, w, 1)
    }
    return output
}
