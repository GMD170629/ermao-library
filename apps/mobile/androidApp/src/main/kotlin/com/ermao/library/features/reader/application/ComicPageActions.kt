package com.ermao.library.features.reader.application

import com.ermao.library.shared.modules.reader.ComicGuidedPage
import com.ermao.library.shared.modules.reader.ComicPageRegion
import com.ermao.library.shared.modules.reader.ReaderComicDirection
import com.ermao.library.shared.modules.reader.ComicTurnClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class ComicAutoPlayback {
    private val playback = MutableStateFlow(AutoReading.Off)
    val state = playback.asStateFlow()
    val clock = ComicTurnClock()

    fun start() { playback.value = AutoReading.Running }
    fun pause() {
        if (playback.value != AutoReading.Running) return
        clock.pause()
        playback.value = AutoReading.Paused
    }
    fun stop() {
        clock.reset()
        playback.value = AutoReading.Off
    }
}

internal data class ComicPageTarget(val index: Int, val region: ComicPageRegion? = null, val jump: Boolean = false)
internal class ComicOriginal(val bytes: ByteArray, val mediaType: String)

/** The reader owns the page and zoom. A transient tool never updates the global quality setting. */
internal interface ComicPageActions {
    val pageCount: Int
    val pageTarget: StateFlow<ComicPageTarget?>
    val automatic: ComicAutoPlayback
    val guide: StateFlow<ComicGuidedPage?>
    val doubleTapGuide: StateFlow<Boolean>
    val canSetDefaultDirection: Boolean
    fun setGuided(enabled: Boolean)
    fun setGuideDoubleTap(enabled: Boolean)
    fun setDefaultDirection(direction: ReaderComicDirection): Boolean
    fun turnVolume(forward: Boolean): Boolean = false
    fun openPageTools(index: Int? = null, jump: Boolean = false)
    fun closePageTools()
    fun jumpToPage(index: Int): Boolean
    fun isOriginal(index: Int): Boolean
    suspend fun original(index: Int): ComicOriginal
    suspend fun renderOriginal(index: Int, width: Int, height: Int): android.graphics.Bitmap
    suspend fun showOriginal(index: Int): Boolean
    fun renameBookmark(id: String, label: String): Boolean
}
