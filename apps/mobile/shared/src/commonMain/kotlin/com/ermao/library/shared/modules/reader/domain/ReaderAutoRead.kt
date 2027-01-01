package com.ermao.library.shared.modules.reader.domain

/** Only timing goes to storage. Navigation uses a projection of the current manual settings. */
object ReaderAutoRead {
    fun timing(preferences: ReaderPreferences, format: ReaderMorphology, seconds: Int, speed: Int) = when (format) {
        ReaderMorphology.Reflowable -> preferences.copy(epub = preferences.epub.copy(
            comfort = preferences.epub.comfort.copy(turnSeconds = seconds, scrollSpeed = speed),
        ))
        ReaderMorphology.Comic -> preferences.copy(comic = preferences.comic.copy(turnSeconds = seconds, scrollSpeed = speed))
        ReaderMorphology.Pdf -> preferences.copy(pdf = preferences.pdf.copy(turnSeconds = seconds, scrollSpeed = speed))
    }

    fun scrolls(preferences: ReaderPreferences, format: ReaderMorphology): Boolean = when (format) {
        ReaderMorphology.Reflowable -> preferences.epub.flow == ReaderReadingMode.ContinuousScroll ||
            preferences.epub.writingMode == ReaderWritingMode.Vertical
        ReaderMorphology.Comic -> preferences.comic.flow == ReaderReadingMode.ContinuousScroll
        ReaderMorphology.Pdf -> preferences.pdf.flow == ReaderPdfFlow.Continuous
    }

    fun render(preferences: ReaderPreferences, format: ReaderMorphology, scrolling: Boolean): ReaderPreferences {
        val mode = if (scrolling) ReaderReadingMode.ContinuousScroll else ReaderReadingMode.Paged
        return when (format) {
            ReaderMorphology.Reflowable -> {
                val flow = if (preferences.epub.writingMode == ReaderWritingMode.Vertical) ReaderReadingMode.ContinuousScroll else mode
                if (preferences.epub.flow == flow) preferences else preferences.copy(epub = preferences.epub.copy(flow = flow))
            }
            ReaderMorphology.Comic -> if (preferences.comic.flow == mode) preferences
                else preferences.copy(comic = preferences.comic.copy(flow = mode))
            ReaderMorphology.Pdf -> if (scrolls(preferences, format) == scrolling) preferences else preferences.copy(
                pdf = preferences.pdf.copy(flow = if (scrolling) ReaderPdfFlow.Continuous else ReaderPdfFlow.Paged),
            )
        }
    }
}
