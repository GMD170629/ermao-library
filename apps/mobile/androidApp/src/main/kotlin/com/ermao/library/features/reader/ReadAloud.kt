package com.ermao.library.features.reader

import com.ermao.library.shared.modules.tts.TtsPreferences
import com.ermao.library.shared.modules.tts.TtsState
import com.ermao.library.shared.modules.tts.TtsVoice
import kotlinx.coroutines.flow.StateFlow

internal data class SpeechDisplay(
    val state: TtsState = TtsState(),
    val chapter: String? = null,
    val progress: Double = 0.0,
    val hasSpokenPosition: Boolean = false,
    val voices: List<TtsVoice> = emptyList(),
    val preferences: TtsPreferences = TtsPreferences(),
    val speeds: ClosedFloatingPointRange<Double> = 1.0..1.0,
) {
    val active: Boolean get() = when (state.playbackState) {
        com.ermao.library.shared.modules.tts.TtsPlaybackState.Ready,
        com.ermao.library.shared.modules.tts.TtsPlaybackState.Starting,
        com.ermao.library.shared.modules.tts.TtsPlaybackState.Playing,
        com.ermao.library.shared.modules.tts.TtsPlaybackState.Paused -> true
        else -> false
    }
}

internal interface ReadAloud {
    val title: String
    val display: StateFlow<SpeechDisplay>
    fun resume()
    fun pause()
    fun stop()
    fun stepSpeed(faster: Boolean)
    fun configure(preferences: TtsPreferences)
    fun showReader()
}
