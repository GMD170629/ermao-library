package com.ermao.library.features.reader.application

import com.ermao.library.shared.modules.reader.ComicDoubleTapAction
import com.ermao.library.shared.modules.reader.ComicGuidedPage
import com.ermao.library.shared.modules.reader.ComicPageRegion
import com.ermao.library.shared.modules.reader.ReaderComicDirection
import kotlinx.coroutines.flow.StateFlow

internal data class ComicPageTarget(val index: Int, val region: ComicPageRegion? = null, val jump: Boolean = false)
internal class ComicOriginal(val bytes: ByteArray, val mediaType: String)

/** The reader owns the page and zoom. A transient tool never updates the global quality setting. */
internal interface ComicPageActions {
    val pageCount: Int
    val pageTarget: StateFlow<ComicPageTarget?>
    val automatic: ReaderPageAutoPlayback
    val guide: StateFlow<ComicGuidedPage?>
    val doubleTapAction: StateFlow<ComicDoubleTapAction>
    val canSetDefaultDirection: Boolean
    fun setGuided(enabled: Boolean)
    fun setDoubleTapAction(action: ComicDoubleTapAction)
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
