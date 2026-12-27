package com.ermao.library.shared.modules.reader.domain

object ReaderComfortPolicy {
    fun zone(x: Double, y: Double): Int =
        (y * 3).toInt().coerceIn(0, 2) * 3 + (x * 3).toInt().coerceIn(0, 2)

    fun preset(reversed: Boolean, disabled: Boolean, rtl: Boolean): List<String> {
        val progression = if (rtl) ReaderReadingProgression.RightToLeft else ReaderReadingProgression.LeftToRight
        return List(9) { index ->
            if (disabled || index % 3 == 1) "menu" else {
                val left = (index % 3 == 0) != reversed
                val side = if (left) ReaderPhysicalHorizontalSide.Left else ReaderPhysicalHorizontalSide.Right
                when (ReaderNavigationPolicy.physicalHorizontalPageTurn(side, progression)) {
                    ReaderPageTurnDirection.Previous -> "previous"
                    ReaderPageTurnDirection.Next -> "next"
                }
            }
        }
    }

    fun key(name: String, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean): String {
        if (name.isEmpty()) return ""
        return listOfNotNull(
            "Ctrl".takeIf { ctrl }, "Alt".takeIf { alt }, "Shift".takeIf { shift }, "Meta".takeIf { meta },
            when { name == " " -> "Space"; name.length == 1 -> name.lowercase(); else -> name },
        ).joinToString("+")
    }

    fun screen(width: Double): String = when {
        width < 640 -> "phone"
        width < 1024 -> "tablet"
        else -> "desktop"
    }
}
