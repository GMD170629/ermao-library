package com.ermao.library.shared.modules.reader

import com.ermao.library.shared.modules.reader.domain.inkTable
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import platform.Foundation.NSMutableData

/** iOS PDFium uses opaque BGRA, an ARGB integer in the device's little-endian byte order. */
@OptIn(ExperimentalForeignApi::class)
fun applyPdfPaperBgra(pixels: NSMutableData, preferences: ReaderPdfPreferences): Boolean {
    val bytes = pixels.length
    if (bytes == 0uL || bytes % 4uL != 0uL || bytes / 4uL > Int.MAX_VALUE.toULong()) return false
    val table = preferences.paper.inkTable() ?: return true
    val buffer = pixels.mutableBytes?.reinterpret<IntVar>() ?: return false
    for (index in 0 until (bytes / 4uL).toInt()) {
        buffer[index] = table.color(buffer[index], preferences.preserveColors)
    }
    return true
}
