package com.ermao.library.features.reader.infrastructure

import android.graphics.Bitmap
import androidx.core.graphics.scale
import com.ermao.library.shared.modules.reader.ComicPageRegion

internal fun <T> sampleComicPage(image: Bitmap, detect: (ByteArray, Int, Int) -> T): T {
    val width = minOf(image.width, ComicPageRegion.SAMPLE_EDGE)
    val height = minOf(image.height, ComicPageRegion.SAMPLE_EDGE)
    val sample = image.scale(width, height, filter = true)
    val pixels = IntArray(width * height)
    sample.getPixels(pixels, 0, width, 0, 0, width, height)
    if (sample !== image) sample.recycle()
    val gray = ByteArray(pixels.size) { index ->
        val color = pixels[index]
        val alpha = color ushr 24
        val value = (((color ushr 16) and 255) * 299 + ((color ushr 8) and 255) * 587 + (color and 255) * 114 + 500) / 1000
        (255 - (255 - value) * alpha / 255).toByte()
    }
    return detect(gray, width, height)
}
