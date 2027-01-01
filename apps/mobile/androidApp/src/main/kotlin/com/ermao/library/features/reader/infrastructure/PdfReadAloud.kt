@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.ermao.library.features.reader.infrastructure

import android.speech.tts.TextToSpeech
import com.ermao.library.features.reader.ReadAloud
import com.ermao.library.features.reader.SpeechDisplay
import com.ermao.library.features.reader.application.PdfTextPanel
import com.ermao.library.features.reader.application.ReaderPdfTextTools
import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.ReaderOpaqueLocator
import com.ermao.library.shared.modules.reader.ReaderPdfBox
import com.ermao.library.shared.modules.reader.ReaderSpeechPreferences
import com.ermao.library.shared.modules.reader.pdfTextBoxes
import com.ermao.library.shared.modules.reader.pdfSpeechSentences
import com.ermao.library.shared.modules.tts.TtsFailure
import com.ermao.library.shared.modules.tts.TtsPlaybackToken
import com.ermao.library.shared.modules.tts.TtsPlaybackState
import com.ermao.library.shared.modules.tts.TtsResume
import com.ermao.library.shared.modules.tts.TtsSession
import com.ermao.library.shared.modules.tts.TtsSessionController
import com.ermao.library.shared.modules.tts.TtsStart
import com.ermao.library.shared.modules.tts.TtsVoice
import java.util.Locale
import java.util.UUID
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.readium.navigator.media.tts.TtsEngine
import org.readium.navigator.media.tts.android.AndroidTtsEngine
import org.readium.navigator.media.tts.android.AndroidTtsEngineProvider
import org.readium.navigator.media.tts.android.AndroidTtsPreferences
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.getOrElse

/** PDF text is page-bound, not a Readium reflowable Content service. Use the same Readium
 * speech engine, voices and playback tokens, scoped to the visible Reader. */
internal class PdfReadAloud(
    private val scope: CoroutineScope,
    private val runtime: ReaderPlayback,
    private val session: TtsSession,
    override val title: String,
    private val publication: Publication,
    private val tools: ReaderPdfTextTools,
    private val pageCount: Int,
    private val currentPage: () -> Int,
    private val locator: (Int) -> ReaderOpaqueLocator,
    private val preferences: () -> ReaderSpeechPreferences,
    private val follow: (Int, ReaderPdfBox?) -> Boolean,
) : ReadAloud {
    private val core = TtsSessionController()
    private val mutable = MutableStateFlow(SpeechDisplay())
    override val display = mutable.asStateFlow()
    private var reading: PdfSpeechRun? = null
    private var passage: Pair<Int, List<ReaderPdfBox>>? = null

    fun yieldToReading() {
        if (core.snapshot().playbackState == TtsPlaybackState.Paused) tools.highlight(0, emptyList())
        else if (mutable.value.active) stop()
    }

    private var job: Job? = null
    private var engine: AndroidTtsEngine? = null
    private var released = false

    override fun resume() {
        if (released) return
        val run = reading ?: return start(null)
        if (core.snapshot().playbackState != TtsPlaybackState.Paused) return
        passage?.let { (page, boxes) ->
            if (!follow(page, boxes.first())) return
            tools.highlight(page, boxes)
        }
        val effect = core.play().effects.single() as TtsResume
        mutable.value = mutable.value.copy(state = core.engineStarted(effect.token).state)
        run.resume(effect.token)
    }

    override fun pause() {
        val run = reading ?: return
        if (core.snapshot().playbackState == TtsPlaybackState.Starting) return stop()
        if (core.snapshot().playbackState != TtsPlaybackState.Playing) return
        val change = core.pause()
        mutable.value = mutable.value.copy(state = change.state)
        run.pause()
        try {
            engine?.stop()
        } catch (error: Exception) {
            Logger.getLogger("ReaderSpeech").log(Level.WARNING, "reader_pdf_speech_pause_failed", error)
            val failed = core.pauseFailed(change.effects.single().token, TtsFailure("TTS_ENGINE"))
            releasePlayback()
            mutable.value = SpeechDisplay(failed.state)
        }
    }

    override fun showReader() = Unit
    override fun steppedSpeed(current: Double, faster: Boolean) = runtime.stepSpeechSpeed(publication, current, faster)
    override suspend fun availableVoices(): List<TtsVoice> =
        (engine?.voices?.speechOptions() ?: runtime.probeVoices(publication)).filterNot { it.requiresNetwork }

    fun start(selection: ReaderAnnotation?) {
        if (released) return
        stop()
        tools.endPreview()
        val start = selection?.anchor?.spine ?: currentPage()
        if (start !in 0 until pageCount) return
        core.open(session, locator(start))
        val play = core.play()
        val run = PdfSpeechRun((play.effects.single() as TtsStart).token)
        reading = run
        mutable.value = SpeechDisplay(play.state)
        job = scope.launch {
            var active: AndroidTtsEngine? = null
            var errorCode = "TTS_ENGINE"
            try {
                suspend fun speak(page: Int, quote: String, boxes: List<ReaderPdfBox>) {
                    val expected = run.awaitActive()
                    errorCode = "TTS_POSITION"
                    check(boxes.isNotEmpty() && follow(page, boxes.first()))
                    errorCode = "TTS_ENGINE"
                    val speaker = active ?: withContext(NonCancellable) {
                        AndroidTtsEngineProvider(runtime.app, voiceSelector = { language, voices ->
                            // Readium consults this when the preferred voice disappears.
                            voices.localPdfVoice(language?.removeRegion()?.code ?: Locale.getDefault().language)
                        }).createEngine(publication, AndroidTtsPreferences())
                            .getOrElse { error("TTS_ENGINE") }.also { active = it }
                    }
                    ensureActive()
                    errorCode = "TTS_VOICE"
                    val voices = speaker.voices.filterNot { it.requiresNetwork }
                    val fallback = checkNotNull(voices.localPdfVoice(Locale.getDefault().language))
                    val settings = checkNotNull(preferences().androidSpeech(voices, fallback))
                    speaker.submitPreferences(settings)
                    errorCode = "TTS_ENGINE"
                    if (engine == null) {
                        runtime.candidate?.stop()
                        runtime.current.value?.stop()
                        runtime.yieldAudio()
                        engine = speaker
                        core.engineStarted(expected)
                    }
                    passage = page to boxes
                    tools.highlight(page, boxes)
                    mutable.value = SpeechDisplay(core.enginePositionChanged(expected, locator(page)).state,
                        progress = (page + 1.0) / pageCount, hasSpokenPosition = true)
                    val failure = run.sentence(quote, TextToSpeech.getMaxSpeechInputLength()) { text, done ->
                        speaker.submitChunk(text, settings, done)
                    }
                    if (failure != null) {
                        errorCode = failure
                        error(failure)
                    }
                }
                val finished = run.read(tools, start, pageCount, selection, ::speak) { page ->
                    if (page != currentPage()) follow(page, null)
                }
                val expected = run.awaitActive()
                mutable.value = SpeechDisplay(
                    if (finished) core.engineCompleted(expected).state
                    else core.engineFailed(expected, TtsFailure("TTS_CONTENT")).state,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val expected = run.awaitActive()
                Logger.getLogger("ReaderSpeech").log(Level.WARNING, "reader_pdf_speech_failed", error)
                val code = if (tools.panel.value is PdfTextPanel.Missing) "TTS_READ" else errorCode
                mutable.value = SpeechDisplay(core.engineFailed(expected, TtsFailure(code)).state)
            } finally {
                if (reading === run) {
                    reading = null
                    engine = null
                    tools.highlight(0, emptyList())
                }
                try {
                    if (!isActive) active?.stop()
                } catch (error: Exception) {
                    Logger.getLogger("ReaderSpeech").log(Level.WARNING, "reader_pdf_speech_stop_failed", error)
                } finally {
                    try {
                        active?.close()
                    } catch (error: Exception) {
                        Logger.getLogger("ReaderSpeech").log(Level.WARNING, "reader_pdf_speech_close_failed", error)
                    }
                }
            }
        }
    }

    override fun stop() {
        val change = core.stop()
        releasePlayback()
        mutable.value = SpeechDisplay(change.state)
    }

    private fun releasePlayback() {
        passage = null
        reading = null
        job?.cancel()
        job = null
        engine = null
        if (mutable.value.active) tools.highlight(0, emptyList())
    }

    fun release() {
        released = true
        stop()
        mutable.value = SpeechDisplay(core.dispose().state)
    }
}

internal fun Collection<AndroidTtsEngine.Voice>.localPdfVoice(language: String): AndroidTtsEngine.Voice? =
    asSequence().filterNot { it.requiresNetwork }.maxByOrNull { it.language.removeRegion().code == language }

internal fun pdfSpeechChunks(quote: String, limit: Int) = sequence {
    require(limit >= 2)
    var offset = 0
    while (offset < quote.length) {
        var end = minOf(quote.length, offset + limit)
        if (quote.getOrNull(end)?.isLowSurrogate() == true) end--
        yield(quote.substring(offset, end))
        offset = end
    }
}

/** Android TTS can stop an utterance but cannot resume it. Keep the page coroutine at its
 * current sentence, including any already submitted chunks, until the next shared play token. */
internal class PdfSpeechRun(first: TtsPlaybackToken) {
    private val token = MutableStateFlow<TtsPlaybackToken?>(first)
    private var pending: CompletableDeferred<String?>? = null

    fun pause() {
        token.value = null
        pending?.complete(null)
    }

    fun resume(next: TtsPlaybackToken) { token.value = next }

    suspend fun awaitActive(): TtsPlaybackToken {
        currentCoroutineContext().ensureActive()
        return token.filterNotNull().first()
    }

    suspend fun read(
        tools: ReaderPdfTextTools,
        start: Int,
        pageCount: Int,
        selection: ReaderAnnotation?,
        speak: suspend (Int, String, List<ReaderPdfBox>) -> Unit,
        empty: (Int) -> Unit,
    ): Boolean {
        if (selection != null) {
            val boxes = pdfTextBoxes(selection.anchor, tools.edition, pageCount, selection.quote)
            if (boxes.isEmpty()) return false
            val sentences = pdfSpeechSentences(selection.quote)
            for (sentence in sentences) {
                awaitActive()
                speak(start, sentence, boxes)
            }
            return sentences.isNotEmpty()
        }

        var margins = emptyList<String>()
        for (page in start until pageCount) {
            awaitActive()
            val text = try {
                tools.load(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                awaitActive()
                tools.unavailable(page, error)
                throw error
            }
            val lines = withContext(Dispatchers.Default) {
                if (text.text.isBlank()) emptyList() else text.speechAfter(margins)
            }
            awaitActive()
            if (lines.isEmpty()) {
                empty(page)
                tools.unavailable(page, null)
                return false
            }
            for (line in lines) speak(page, line.quote, line.boxes)
            margins = text.marginLines()
        }
        return true
    }

    suspend fun sentence(
        quote: String, limit: Int, submit: (String, CompletableDeferred<String?>) -> Unit,
    ): String? {
        while (true) {
            val expected = awaitActive()
            for (chunk in pdfSpeechChunks(quote, limit)) {
                currentCoroutineContext().ensureActive()
                val result = CompletableDeferred<String?>()
                pending = result
                val failure = try {
                    submit(chunk, result)
                    result.await()
                } finally {
                    pending = null
                }
                if (token.value !== expected) break
                if (failure != null) return failure
            }
            if (token.value === expected) return null
        }
    }
}

private fun AndroidTtsEngine.submitChunk(
    text: String, settings: AndroidTtsPreferences, done: CompletableDeferred<String?>,
) {
    val expected = TtsEngine.RequestId(UUID.randomUUID().toString())
    setListener(object : TtsEngine.Listener<AndroidTtsEngine.Error> {
        override fun onStart(requestId: TtsEngine.RequestId) = Unit
        override fun onRange(requestId: TtsEngine.RequestId, range: IntRange) = Unit
        override fun onInterrupted(requestId: TtsEngine.RequestId) = finish(requestId, "TTS_ENGINE")
        override fun onFlushed(requestId: TtsEngine.RequestId) = finish(requestId, "TTS_ENGINE")
        override fun onDone(requestId: TtsEngine.RequestId) = finish(requestId, null)
        override fun onError(requestId: TtsEngine.RequestId, error: AndroidTtsEngine.Error) =
            finish(requestId, when (error) {
                is AndroidTtsEngine.Error.LanguageMissingData, is AndroidTtsEngine.Error.NotInstalledYet -> "TTS_VOICE"
                else -> "TTS_ENGINE"
            })
        private fun finish(id: TtsEngine.RequestId, error: String?) {
            if (id == expected) done.complete(error)
        }
    })
    speak(expected, text, settings.language)
}
