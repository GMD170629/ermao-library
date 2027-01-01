package com.ermao.library.shared.modules.reader.domain

/** Device-local, independent of the nine single-tap bindings and pinch zoom. */
enum class ComicDoubleTapAction(val wireValue: String) {
    Off("off"), Zoom("zoom"), Guide("guide");

    companion object {
        fun fromStored(value: String?, legacyGuide: Boolean): ComicDoubleTapAction {
            if (value == null && legacyGuide) return Guide
            return entries.firstOrNull { it.wireValue == value } ?: Off
        }
    }
}
