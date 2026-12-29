package com.ermao.library.features.reader.application

import com.ermao.library.shared.modules.reader.ReaderComicDirection
import com.ermao.library.shared.modules.reader.ReaderReadingProgression
import com.ermao.library.shared.modules.reader.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.ReaderPageTurnDirection
import com.ermao.library.shared.modules.reader.ReaderPhysicalHorizontalSide
import com.ermao.library.shared.modules.reader.ReaderError
import com.ermao.library.shared.modules.reader.ReaderCapabilities
import com.ermao.library.shared.modules.reader.ReaderLocation
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import com.ermao.library.shared.modules.reader.effectivePdfPaper
import com.ermao.library.shared.modules.reader.ReaderNavigationResult
import com.ermao.library.shared.modules.reader.ReaderNavigationTarget
import com.ermao.library.shared.modules.reader.ReaderCommandResult
import com.ermao.library.shared.modules.reader.ReaderCommandCompleted
import com.ermao.library.shared.modules.reader.ReaderCommandRejected
import com.ermao.library.shared.modules.reader.ReaderNavigationCompleted
import com.ermao.library.shared.modules.reader.ReaderNavigationRejected
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetComic
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetInvalid
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetPdf
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetReflowable
import com.ermao.library.shared.modules.reader.ComicReaderLocation
import com.ermao.library.shared.modules.reader.ReaderMorphology
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.shared.modules.reader.ReaderBookmark
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal inline fun applyReaderPreferenceChange(change: () -> Unit): ReaderCommandResult = try {
    change()
    ReaderCommandCompleted
} catch (error: RuntimeException) {
    ReaderCommandRejected(
        if (error is ReaderPreferenceSaveFailure) "READER_PREFERENCES_SAVE_FAILED" else "READER_PREFERENCES_ENGINE_FAILED",
        error,
    )
}

internal data class ReaderResumeNotice(
    val capturedAtEpochMillis: Long,
    val percent: Double,
    val chapterLabel: String?,
    val pageNumber: Int? = null,
)

/** Readium and its previews consume a resolved copy. Keep the user's choice in ReaderPreferences. */
internal fun ReaderPreferences.pdfForDisplay(systemDark: Boolean): ReaderPdfPreferences =
    pdf.copy(paper = effectivePdfPaper(pdf.paper, appearance.resolvedTheme(systemDark)))

internal data class PdfReturnPosition(
    val pageIndex: Int,
    val focus: com.ermao.library.shared.modules.reader.ReaderPdfPoint?,
    val fit: com.ermao.library.shared.modules.reader.ReaderPdfFit,
    val zoom: Double,
)

internal data class ReaderBookmarkChange(
    val bookmarkId: String,
    val added: Boolean,
)

internal data class ReaderAdjacentChapters(
    val previous: ReaderTocEntry? = null,
    val next: ReaderTocEntry? = null,
)

internal data class ReaderTocNode(
    val entry: ReaderTocEntry,
    val depth: Int,
)

internal class ReaderPreferenceSaveFailure(cause: Throwable? = null) : RuntimeException("Reader preference persistence failed", cause)

internal interface ReaderStyleAssets {
    suspend fun read(id: String): ByteArray?
    suspend fun typeface(id: String): android.graphics.Typeface?
    suspend fun save(bytes: ByteArray): String
    suspend fun remove(id: String)
}

internal fun ReaderScreenController.physicalTurn(
    side: ReaderPhysicalHorizontalSide,
    settings: ReaderPreferences = preferences.value,
): ReaderPageTurnDirection {
    val progression = when {
        morphology == ReaderMorphology.Comic && capabilities.comic.supportsDirection ->
            when (settings.comic.direction) {
                ReaderComicDirection.LeftToRight -> ReaderReadingProgression.LeftToRight
                ReaderComicDirection.RightToLeft -> ReaderReadingProgression.RightToLeft
            }
        morphology == ReaderMorphology.Reflowable && capabilities.supportsReadingProgression ->
            settings.epub.readingProgression
        else -> ReaderReadingProgression.LeftToRight
    }
    return ReaderNavigationPolicy.physicalHorizontalPageTurn(side, progression)
}

internal interface ReaderScreenController {
    val comfort: ReaderReadingComfort? get() = null
    val inputs: ReaderInputSession? get() = comfort?.inputs
    val textNavigation: ReaderTextNavigation? get() = null
    val textTools: ReaderTextTools? get() = null
    fun renameBookmark(id: String, label: String): Boolean = false
    val styleAssets: ReaderStyleAssets? get() = null
    suspend fun offlineReady(): Boolean = false
    val speech: com.ermao.library.features.reader.ReadAloud? get() = null
    val browsingWhileListening: StateFlow<Boolean>? get() = null
    fun playTts() = Unit
    fun speakPdfSelection(value: com.ermao.library.shared.modules.reader.ReaderAnnotation) = Unit
    val pdfAutomatic: ReaderPageAutoPlayback? get() = null
    suspend fun pdfOcrSource(index: Int, width: Int, height: Int): android.graphics.Bitmap = error("PDF required")
    fun stopTts() = Unit
    val requestedNavigationTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? get() = null
    val morphology: ReaderMorphology
    val capabilities: ReaderCapabilities
    val currentLocation: StateFlow<ReaderLocation?>
    /** Native locator-derived TOC selection, independent of persisted progress. */
    val currentNavigationEntryId: StateFlow<String?>? get() = null
    /** Renderer-owned display progress when it cannot be inferred from the exact locator. */
    val presentationProgress: StateFlow<Double?>? get() = null
    val comicSingles: StateFlow<List<Int>>? get() = null
    val atComicStart: StateFlow<Boolean>? get() = null
    val atComicEnd: StateFlow<Boolean>? get() = null
    fun toggleComicSingle(pageIndex: Int): Boolean = false
    val preferences: StateFlow<ReaderPreferences>
    val contentError: StateFlow<ReaderError?>? get() = null
    val resumeNotice: StateFlow<ReaderResumeNotice?>
    val resumeActionFailed: StateFlow<Boolean>
    val bookmarks: StateFlow<List<ReaderBookmark>>
    val bookmarkSyncPending: StateFlow<Boolean>
    val tableOfContents: List<ReaderTocEntry>
    /** Physical PDF pages are independent of the optional, sparse outline. */
    val pdfPageCount: Int? get() = null
    val pdfReturnPosition: StateFlow<PdfReturnPosition?>? get() = null
    fun returnFromPdfJump(): Boolean = false
    fun updatePdfSystemTheme(systemDark: Boolean) = Unit
    suspend fun pdfPreview(index: Int): android.graphics.Bitmap? = null
    fun pdfBookmarkPage(bookmark: ReaderBookmark): Int? = null

    suspend fun loadTableOfContents(): List<ReaderTocEntry> = tableOfContents

    fun unavailableControls(preferences: ReaderPreferences): Set<com.ermao.library.shared.modules.reader.ReaderControl> = emptySet()

    fun goPrevious(): Boolean

    fun goNext(): Boolean

    fun goTo(location: ReaderLocation): Boolean

    suspend fun navigateTo(entry: ReaderTocEntry): ReaderNavigationResult {
        val target = entry.target
        if (target is ReaderNavigationTargetInvalid) {
            return ReaderNavigationRejected(target.reasonCode)
        }
        if (currentLocation.value?.matches(target) == true) {
            return ReaderNavigationCompleted(moved = false)
        }
        if (!goTo(entry.location)) {
            return ReaderNavigationRejected("READER_NAVIGATION_REJECTED")
        }
        val verified = withTimeoutOrNull(NAVIGATION_VERIFICATION_TIMEOUT_MILLIS) {
            currentLocation.filterNotNull().first { location -> location.matches(target) }
        }
        return if (verified != null) ReaderNavigationCompleted(moved = true)
        else ReaderNavigationRejected("READER_NAVIGATION_VERIFICATION_FAILED")
    }

    fun goToTotalProgression(totalProgression: Double): Boolean

    fun dismissResumeNotice()

    fun returnToResumeNotice(): Boolean

    fun updatePreferences(updated: ReaderPreferences)

    suspend fun resetPreferences(): ReaderCommandResult =
        applyPreferences(com.ermao.library.shared.modules.reader.ReaderStyleLibrary.resetForReader(preferences.value, morphology))

    suspend fun applyPreferences(updated: ReaderPreferences): ReaderCommandResult {
        if (!canApplyPreferences(updated)) return ReaderCommandRejected("READER_CONTROL_UNAVAILABLE")
        return applyReaderPreferenceChange { updatePreferences(updated) }
    }

    fun canApplyPreferences(updated: ReaderPreferences): Boolean {
        if (updated == com.ermao.library.shared.modules.reader.ReaderStyleLibrary.resetForReader(preferences.value, morphology)) return true
        return com.ermao.library.shared.modules.reader.changedReaderControls(preferences.value, updated).all { control ->
            com.ermao.library.shared.modules.reader.ReaderSettingsCatalog.resolveReaderControl(
                control, morphology, capabilities, preferences.value, true, unavailableControls(preferences.value),
            ) == com.ermao.library.shared.modules.reader.ReaderControlAvailability.Available
        }
    }

    fun toggleCurrentBookmark(): ReaderBookmarkChange?

    fun undoBookmarkChange(change: ReaderBookmarkChange): Boolean = false

    fun removeBookmark(id: String): Boolean

    fun undoBookmarkRemoval(id: String): Boolean = false

    fun goToBookmark(id: String): Boolean

    suspend fun flush()

    suspend fun close()
}

internal const val NAVIGATION_VERIFICATION_TIMEOUT_MILLIS = 3_000L

internal fun resolveAdjacentChapters(
    entries: List<ReaderTocEntry>,
    currentEntryId: String?,
): ReaderAdjacentChapters {
    if (currentEntryId == null) return ReaderAdjacentChapters()
    val ordered = flattenTableOfContents(entries).filter { it.entry.target !is ReaderNavigationTargetInvalid }
    val currentIndex = ordered.indexOfFirst { it.entry.id == currentEntryId }
        .takeIf { it >= 0 }
        ?: return ReaderAdjacentChapters()
    return ReaderAdjacentChapters(
        previous = ordered.getOrNull(currentIndex - 1)?.entry,
        next = ordered.getOrNull(currentIndex + 1)?.entry,
    )
}

internal fun flattenTableOfContents(entries: List<ReaderTocEntry>, depth: Int = 0): List<ReaderTocNode> = buildList {
    entries.forEach { entry ->
        add(ReaderTocNode(entry, depth))
        addAll(flattenTableOfContents(entry.children, depth + 1))
    }
}

private fun ReaderLocation.matches(target: ReaderNavigationTarget): Boolean {
    return when (target) {
    is ReaderNavigationTargetReflowable -> {
        val reflow = this as? com.ermao.library.shared.modules.reader.ReflowReaderLocation ?: return false
        val current = reflow.resourceKey ?: return false
        com.ermao.library.shared.modules.reader.matchesReaderNavigationHref(
            current,
            target.href,
            fragments = emptySet(),
            cssSelector = null,
        )
    }
    is ReaderNavigationTargetPdf ->
        (this as? com.ermao.library.shared.modules.reader.PdfReaderLocation)?.pageIndex == target.pageIndex
    is ReaderNavigationTargetComic -> (this as? ComicReaderLocation)?.let { location ->
        location.pageIndex == target.pageIndex && location.resourceHref == target.resourceHref
    } == true
    is com.ermao.library.shared.modules.reader.ReaderNavigationTargetVolumeEdge,
    is ReaderNavigationTargetInvalid -> false
    is com.ermao.library.shared.modules.reader.ReaderNavigationTargetChapter -> false
    }
}
