package com.ermao.library.shared.modules.reader.domain

/**
 * Tint a white-composited PDF raster. The same transform is applied to scans,
 * vector text and previews after (never before) detecting the original margins.
 */
internal class PdfInkTable(ink: Int, paper: Int) {
    private val rgb = IntArray(256) { tone ->
        fun channel(shift: Int): Int {
            val a = ink ushr shift and 255
            val b = paper ushr shift and 255
            return (a * (255 - tone) + b * tone + 127) / 255
        }
        (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    fun color(argb: Int, preserveColors: Boolean): Int {
        val red = argb ushr 16 and 255
        val green = argb ushr 8 and 255
        val blue = argb and 255
        val chroma = if (preserveColors) maxOf(red, green, blue) - minOf(red, green, blue) else 0
        if (chroma >= ReaderNavigationPolicy.PDF_FULL_CHROMA) return argb
        val tone = (77 * red + 150 * green + 29 * blue + 128) ushr 8
        val mapped = rgb[tone]
        val alpha = argb and -0x1000000
        if (chroma <= ReaderNavigationPolicy.PDF_NEUTRAL_CHROMA) return alpha or mapped
        // Feather antialiased edges instead of switching colors at a hard threshold.
        val weight = chroma - ReaderNavigationPolicy.PDF_NEUTRAL_CHROMA
        val range = ReaderNavigationPolicy.PDF_FULL_CHROMA - ReaderNavigationPolicy.PDF_NEUTRAL_CHROMA
        fun blend(channel: Int, shift: Int): Int =
            (channel * weight + (mapped ushr shift and 255) * (range - weight) + range / 2) / range
        return alpha or (blend(red, 16) shl 16) or (blend(green, 8) shl 8) or blend(blue, 0)
    }
}

private val warmInk = PdfInkTable(ReaderNavigationPolicy.PDF_WARM_INK, ReaderNavigationPolicy.PDF_WARM_PAPER)
private val darkInk = PdfInkTable(ReaderNavigationPolicy.PDF_DARK_INK, ReaderNavigationPolicy.PDF_DARK_PAPER)

/** Resolve only at paint time, keeping the stored choice independent of theme and system appearance. */
fun effectivePdfPaper(paper: ReaderPdfPaper, theme: ReaderTheme): ReaderPdfPaper = when {
    paper != ReaderPdfPaper.Auto -> paper
    theme == ReaderTheme.Night || theme == ReaderTheme.Black -> ReaderPdfPaper.Dark
    else -> ReaderPdfPaper.Original
}

internal fun ReaderPdfPaper.inkTable(): PdfInkTable? = when (this) {
    ReaderPdfPaper.Auto, ReaderPdfPaper.Original -> null
    ReaderPdfPaper.Warm -> warmInk
    ReaderPdfPaper.Dark -> darkInk
}

fun applyPdfPaperArgb(pixels: IntArray, paper: ReaderPdfPaper, preserveColors: Boolean) {
    val table = paper.inkTable() ?: return
    for (index in pixels.indices) pixels[index] = table.color(pixels[index], preserveColors)
}
