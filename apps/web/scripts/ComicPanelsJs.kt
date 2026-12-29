@file:OptIn(ExperimentalJsExport::class)

import com.ermao.library.shared.modules.reader.domain.ComicPageRegion

private fun ComicPageRegion.write(out: DoubleArray, i: Int) {
    out[i] = left
    out[i + 1] = top
    out[i + 2] = right
    out[i + 3] = bottom
}

@JsExport
fun detectMargins(gray: ByteArray, width: Int, height: Int): DoubleArray =
    DoubleArray(4).also { ComicPageRegion.detect(gray, width, height).write(it, 0) }

@JsExport
fun detectPanels(
    gray: ByteArray, width: Int, height: Int, rtl: Boolean, spreadRtl: Boolean?, viewportToPage: Double,
): DoubleArray {
    val panels = ComicPageRegion.panels(gray, width, height, rtl, spreadRtl, viewportToPage)
    return DoubleArray(4 * panels.size).also { out ->
        panels.forEachIndexed { i, region -> region.write(out, i * 4) }
    }
}

@JsExport
fun panelAt(rects: DoubleArray, x: Double, y: Double): Int = ComicPageRegion.panelAt(
    List(rects.size / 4) { i ->
        val j = 4 * i
        ComicPageRegion(rects[j], rects[j + 1], rects[j + 2], rects[j + 3])
    }, x, y,
)
