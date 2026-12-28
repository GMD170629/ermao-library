package com.ermao.library.shared.modules.reader.domain

/** Logical turns. Reverse applies after reading direction and the selected touch arrangement. */
object ComicTapZones {
    fun action(
        x: Double, y: Double, layout: String, zones: String, rtl: Boolean, vertical: Boolean,
    ): String {
        if (zones == "disabled" || x !in 0.0..1.0 || y !in 0.0..1.0) return "controls"
        val column = when { x < 0.33 -> -1; x > 0.67 -> 1; else -> 0 }
        val row = when { y < 0.33 -> -1; y > 0.67 -> 1; else -> 0 }
        val horizontal = if (rtl) -column else column
        val turn = when (layout) {
            "left", "right" -> {
                val thumb = if (layout == "left") -1 else 1
                when {
                    row > 0 || column == thumb -> 1
                    row < 0 || column == -thumb -> -1
                    else -> 0
                }
            }
            "grid" -> if (row == 0) horizontal else row
            else -> if (vertical) row else horizontal
        }
        if (turn == 0) return "controls"
        return if ((turn > 0) != (zones == "reversed")) "next" else "previous"
    }
}
