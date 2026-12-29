@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.ermao.library.features.reader.infrastructure

import android.app.Application
import android.os.FileObserver
import com.ermao.library.shared.modules.reader.ReaderSpeechPreferences
import org.readium.navigator.media.tts.android.AndroidTtsEngineProvider
import android.app.PendingIntent
import android.content.Intent
import com.ermao.library.features.audio.PlaybackOutput
import com.ermao.library.features.reader.ReadAloud
import com.ermao.library.features.reader.SpeechDisplay
import com.ermao.library.shared.modules.reader.ReaderPositionSyncCoordinator
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.modules.tts.*
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.readium.navigator.media.tts.TtsNavigator
import org.readium.navigator.media.tts.TtsNavigatorFactory
import org.readium.navigator.media.tts.android.AndroidTtsEngine
import org.readium.navigator.media.tts.android.AndroidTtsPreferences
import org.readium.navigator.media.tts.android.AndroidTtsSettings
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.getOrElse

private typealias SpeechEngine = TtsNavigator<AndroidTtsSettings, AndroidTtsPreferences, AndroidTtsEngine.Error, AndroidTtsEngine.Voice>

/** Application lifetime, no Activity or WebView references. A candidate cannot evict the playing book. */
internal class ReaderPlayback(
    val app: Application,
    val output: () -> PlaybackOutput?,
    val yieldAudio: () -> Unit,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val current = MutableStateFlow<ReadiumSpeechBook?>(null)
    var candidate: ReadiumSpeechBook? = null

    fun preferencesChanged(namespace: ReaderSyncNamespace, value: ReaderSpeechPreferences) {
        listOfNotNull(current.value, candidate).forEach {
            if (it.session.namespace == namespace) it.applyPreferences(value)
        }
    }

    fun sessionChanged(namespace: ReaderSyncNamespace?) {
        listOfNotNull(candidate, current.value).forEach {
            if (it.accountBound && it.session.namespace != namespace) it.stop()
        }
    }

    fun close() {
        candidate?.stop()
        current.value?.stop()
        scope.cancel()
    }
}

internal class ReadiumSpeechBook(
    private val runtime: ReaderPlayback,
    val session: TtsSession,
    val accountBound: Boolean,
    override val title: String,
    val file: File,
    val publication: Publication,
    val writer: ReadiumPositionWriter,
    val coordinator: ReaderPositionSyncCoordinator?,
    private val readerIntent: Intent,
    private val safety: ReaderSafetyFailureSink?,
    private val releasePublication: () -> Unit,
) : ReadAloud {
    private val core = TtsSessionController()
    private val mapper = ReadiumLocatorMapper()
    private val mutable = MutableStateFlow(SpeechDisplay())
    override val display = mutable.asStateFlow()
    private var preferences = ReaderSpeechPreferences()
    private val originalLength = file.length()
    private val originalModified = file.lastModified()
    private var readers = 1
    private var released = false
    private var initializing = 0
    private var token: TtsPlaybackToken? = null
    private var engine: SpeechEngine? = null
    private var observation: Job? = null
    private var lastSpoken: Locator? = null
    @Suppress("DEPRECATION") // File constructor requires API 29.
    private val fileObserver = object : FileObserver(file.absolutePath, DELETE_SELF or MOVE_SELF or CLOSE_WRITE) {
        override fun onEvent(event: Int, path: String?) {
            runtime.scope.launch {
                token?.let { fail(it, "TTS_READ") }
            }
        }
    }

    fun retain() { check(!released); readers++ }
    fun detach() {
        readers--
        closeIfUnused()
    }

    private fun closeIfUnused() {
        if (readers == 0 && token == null && initializing == 0 && !released) {
            released = true
            releasePublication()
        }
    }

    private fun publish(change: TtsTransition) {
        mutable.value = mutable.value.copy(state = change.state)
        if (change.effects.any { it is TtsStop }) releaseEngine()
    }

    fun prepare(locator: Locator) {
        if (!released && token == null) publish(core.open(session, mapper.opaqueLocator(locator)))
    }

    fun start(locator: Locator, initial: ReaderSpeechPreferences) {
        if (released) return
        if (token != null) {
            resume()
            return
        }
        runtime.candidate?.stop()
        preferences = initial
        runtime.candidate = this
        mutable.value = mutable.value.copy(hasSpokenPosition = false, chapter = null, progress = 0.0)
        core.open(session, mapper.opaqueLocator(locator))
        val change = core.play()
        val expected = (change.effects.single() as TtsStart).token
        token = expected
        publish(change)
        if (locator.locations["cssSelector"] !is String) {
            fail(expected, "TTS_POSITION")
            return
        }
        fileObserver.startWatching()
        if (!validFile()) return fail(expected, "TTS_READ")
        initializing++
        runtime.scope.launch {
            try {
                val factory = TtsNavigatorFactory(runtime.app, publication)
                    ?: return@launch fail(expected, "TTS_CONTENT")
                val created = factory.createNavigator(
                    listener = object : TtsNavigator.Listener {
                        override fun onStopRequested() { if (token === expected) stop() }
                    },
                    initialLocator = locator,
                ).getOrElse { error ->
                    return@launch fail(expected, if (error is TtsNavigatorFactory.Error.UnsupportedPublication) "TTS_CONTENT" else "TTS_ENGINE")
                }
                if (token !== expected) {
                    created.close()
                    return@launch
                }
                engine = created
                if (!submitPreferences(created)) return@launch fail(expected, "TTS_VOICE")
                val host = runtime.output() ?: return@launch fail(expected, "TTS_ENGINE")
                safety?.throwIfPresent()
                runtime.yieldAudio()
                val pending = PendingIntent.getActivity(runtime.app, session.readerSessionId.hashCode(), readerIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                host.selectSpeech(created.asMedia3Player(), pending) { if (token === expected) stop() }
                runtime.candidate = null
                runtime.current.value = this@ReadiumSpeechBook
                created.play()
                observe(created, expected)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LOGGER.log(Level.WARNING, "reader_tts_setup_failed", error)
                fail(expected, "TTS_ENGINE")
            } finally {
                initializing--
                closeIfUnused()
            }
        }
    }

    private suspend fun recordPosition(locator: Locator, state: TtsState) {
        lastSpoken = locator
        val report = writer.positionReport(locator)
        mutable.value = mutable.value.copy(
            state = state,
            hasSpokenPosition = true,
            chapter = report.presentation.chapter?.title,
            progress = report.presentation.totalProgression,
        )
        withContext(NonCancellable) { writer.spoken(locator) }
    }

    private fun observe(active: SpeechEngine, expected: TtsPlaybackToken) {
        observation = runtime.scope.launch {
            active.playback.combine(active.location.map { it.utteranceLocator }.distinctUntilChanged()) { playback, locator ->
                playback to locator
            }.collect { (playback, locator) ->
                if (token !== expected || engine !== active || playback != active.playback.value) return@collect
                when (val state = playback.state) {
                    is TtsNavigator.State.Failure -> {
                        val code = when (val error = state.error) {
                            is TtsNavigator.Error.ContentError -> "TTS_READ"
                            is TtsNavigator.Error.EngineError<*> -> when (error.cause) {
                                is AndroidTtsEngine.Error.LanguageMissingData,
                                is AndroidTtsEngine.Error.NotInstalledYet -> "TTS_VOICE"
                                is AndroidTtsEngine.Error.Network,
                                is AndroidTtsEngine.Error.NetworkTimeout -> "TTS_NETWORK"
                                else -> "TTS_ENGINE"
                            }
                        }
                        fail(expected, code)
                    }
                    TtsNavigator.State.Ended -> {
                        if (core.snapshot().playbackState == TtsPlaybackState.Playing) publish(core.engineCompleted(expected))
                        else stop()
                    }
                    TtsNavigator.State.Ready -> {
                        publish(core.mediaPlayingChanged(expected, playback.playWhenReady))
                        if (!playback.playWhenReady || locator == lastSpoken) return@collect
                        try {
                            safety?.throwIfPresent()
                            if (!validFile()) return@collect fail(expected, "TTS_READ")
                            recordPosition(locator, core.enginePositionChanged(expected, mapper.opaqueLocator(locator)).state)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            LOGGER.log(Level.WARNING, "reader_tts_position_failed", error)
                            fail(expected, "TTS_READ")
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun validFile() = file.isFile && file.length() == originalLength && file.lastModified() == originalModified

    override fun resume() {
        if (engine != null && token != null && runtime.current.value === this) {
            engine?.play()
        }
    }

    override fun pause() {
        val expected = token ?: return
        val active = engine
        if (active == null || core.snapshot().playbackState == TtsPlaybackState.Starting) {
            stop()
            return
        }
        active.pause()
        publish(core.mediaPlayingChanged(expected, false))
    }

    override fun stop() {
        publish(core.stop())
    }

    override fun steppedSpeed(current: Double, faster: Boolean): Double =
        runtime.stepSpeechSpeed(publication, current, faster)

    override suspend fun availableVoices(): List<TtsVoice> {
        engine?.let { return it.voices.speechOptions() }
        retain()
        try {
            return runtime.probeVoices(publication)
        } finally {
            detach()
        }
    }

    fun applyPreferences(value: ReaderSpeechPreferences) {
        if (value == preferences) return
        preferences = value
        val active = engine ?: return
        if (!submitPreferences(active)) token?.let { fail(it, "TTS_VOICE") }
    }

    private fun submitPreferences(active: SpeechEngine): Boolean {
        active.submitPreferences(preferences.androidSpeech(active.voices) ?: return false)
        return true
    }

    override fun showReader() = runtime.app.startActivity(Intent(readerIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun fail(expected: TtsPlaybackToken, code: String) {
        if (token !== expected) return
        val error = TtsFailure(code)
        publish(if (core.snapshot().playbackState == TtsPlaybackState.Paused) core.pauseFailed(expected, error)
            else core.engineFailed(expected, error))
    }

    private fun releaseEngine() {
        token = null
        fileObserver.stopWatching()
        if (runtime.candidate === this) runtime.candidate = null
        if (runtime.current.value === this) runtime.current.value = null
        observation?.cancel()
        observation = null
        lastSpoken = null
        val active = engine
        engine = null
        try {
            if (active != null) {
                try {
                    runtime.output()?.releaseSpeech(active.asMedia3Player())
                } finally {
                    active.close()
                }
            }
        } finally {
            closeIfUnused()
        }
    }

    private companion object {
        val LOGGER = Logger.getLogger("ReaderSpeech")
    }
}

internal fun ReaderPlayback.stepSpeechSpeed(publication: Publication, current: Double, faster: Boolean): Double {
    val editor = AndroidTtsEngineProvider(app).createPreferencesEditor(publication, AndroidTtsPreferences(speed = current))
    if (faster) editor.speed.increment() else editor.speed.decrement()
    return editor.preferences.speed ?: current
}

internal fun Collection<AndroidTtsEngine.Voice>.speechOptions() = map {
    TtsVoice(it.id.value, it.language.code, it.requiresNetwork)
}.sortedWith(compareBy({ it.language }, { it.id }))

// Readium initialization suspends. Always close the probe even if the settings UI goes away.
internal suspend fun ReaderPlayback.probeVoices(publication: Publication): List<TtsVoice> = withContext(NonCancellable) {
    val probe = AndroidTtsEngineProvider(app).createEngine(publication, AndroidTtsPreferences())
        .getOrElse { error("TTS_ENGINE") }
    try {
        probe.voices.speechOptions()
    } finally {
        probe.close()
    }
}

internal fun ReaderSpeechPreferences.androidSpeech(
    voices: Collection<AndroidTtsEngine.Voice>, fallback: AndroidTtsEngine.Voice? = null,
): AndroidTtsPreferences? {
    val selected = voice?.let { preferred ->
        voices.firstOrNull { it.id.value == preferred.id && it.language.code == preferred.language } ?: return null
    } ?: fallback
    return AndroidTtsPreferences(
        speed = speed,
        language = selected?.language,
        voices = selected?.let { mapOf(it.language to it.id, it.language.removeRegion() to it.id) },
    )
}
