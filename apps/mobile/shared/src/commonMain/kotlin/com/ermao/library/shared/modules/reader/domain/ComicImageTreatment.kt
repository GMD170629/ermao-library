package com.ermao.library.shared.modules.reader.domain

/** Linear sRGB channel transform followed by display clipping. Offset is in unit colour space. */
class ComicImageTreatment(preferences: ReaderComicPreferences) {
    val red = preferences.brightness / 100.0 * (preferences.contrast / 100.0)
    val green = red * if (preferences.whiteBalance) 1.03 else 1.0
    val blue = red * if (preferences.whiteBalance) 1.16 else 1.0
    val offset = (1.0 - preferences.contrast / 100.0) * 0.5
    val descreen = preferences.descreen
    val sharpen = preferences.sharpen
    val identity = red == 1.0 && blue == 1.0 && offset == 0.0 && !descreen && !sharpen

    companion object {
        private val smooth = intArrayOf(1, 2, 1, 2, 4, 2, 1, 2, 1)
        private val lines = intArrayOf(0, -1, 0, -1, 8, -1, 0, -1, 0)
        fun kernel(sharpen: Boolean): IntArray = (if (sharpen) lines else smooth).copyOf()
        fun divisor(sharpen: Boolean): Int = if (sharpen) 4 else 16
    }
}
