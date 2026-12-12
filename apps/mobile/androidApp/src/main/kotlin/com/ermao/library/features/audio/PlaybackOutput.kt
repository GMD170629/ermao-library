package com.ermao.library.features.audio

import android.app.PendingIntent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/** Bound by the existing MediaSessionService on the main looper. */
internal interface PlaybackOutput {
    val speaking: Boolean
    fun selectSpeech(player: Player, activity: PendingIntent, onRelease: () -> Unit)
    fun releaseSpeech(player: Player)
    fun prepareAudio(items: List<MediaItem>, index: Int, position: Long, play: Boolean, failed: () -> Unit)
    fun cancelAudioPreparation()
}
