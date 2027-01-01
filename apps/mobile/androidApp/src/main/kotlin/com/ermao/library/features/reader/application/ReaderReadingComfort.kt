package com.ermao.library.features.reader.application

import com.ermao.library.shared.modules.reader.ComicTurnClock
import com.ermao.library.shared.modules.reader.ReaderPreferenceFields
import com.ermao.library.shared.modules.reader.ReaderPreferenceLayers
import com.ermao.library.shared.modules.reader.ReaderPreferenceSync
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderAutoRead
import com.ermao.library.shared.modules.reader.ReaderMorphology
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class AutoReading { Off, Running, Paused }

internal class ReaderInputSession(val devices: com.ermao.library.shared.modules.reader.ReaderDeviceSync? = null) {
    private val level = MutableStateFlow<Float?>(null)
    val brightness = level.asStateFlow()
    fun light(value: Float?) { level.value = value?.coerceIn(0.01f, 1f) }

    private val requests = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val actions = requests.asSharedFlow()

    fun action(action: String) {
        if (action == "none" || ReaderPreferenceFields.actions.none { it.value == action }) return
        requests.tryEmit(action)
    }
}

internal class ReaderPageAutoPlayback(private val layout: (Boolean?) -> Unit) {
    var scrolling: Boolean? = null
        private set
    private val playback = MutableStateFlow(AutoReading.Off)
    val state = playback.asStateFlow()
    val clock = ComicTurnClock()

    fun start(scroll: Boolean? = scrolling) {
        if (scroll != scrolling) {
            clock.reset()
            scrolling = scroll
            layout(scroll)
        }
        playback.value = AutoReading.Running
    }
    fun pause() {
        if (playback.value != AutoReading.Running) return
        clock.pause()
        playback.value = AutoReading.Paused
    }
    fun stop() {
        clock.reset()
        playback.value = AutoReading.Off
        if (scrolling != null) {
            scrolling = null
            layout(null)
        }
    }
}

internal data class ReaderComfortState(
    val scope: String,
    val independent: List<String>,
    val enabled: Boolean,
    val files: Boolean,
    val busy: Boolean = false,
    val waiting: Boolean = false,
    val failedSave: Boolean = false,
    val auto: AutoReading = AutoReading.Off,
    val speed: Float = 32f,
    val seconds: Int = 15,
    val scrolling: Boolean = false,
    val image: String? = null,
    val assetRevision: Int = 0,
)

/** Session owner. The navigator alone performs page movement and reflow. */
internal class ReaderReadingComfort(
    private val layers: ReaderPreferenceLayers,
    private val transfer: ReaderPreferenceSync?,
    val devices: com.ermao.library.shared.modules.reader.ReaderDeviceSync? = null,
    private val persist: (ReaderPreferences, String) -> Unit,
    private val present: (ReaderPreferences, Boolean) -> Unit,
    private val layout: (Boolean?) -> Unit,
    private val scroll: suspend (String, Double) -> String,
    private val move: suspend (Boolean) -> Boolean,
) {
    private val mutable = MutableStateFlow(ReaderComfortState(
        layers.scope, layers.independent, layers.enabled, layers.files,
        seconds = layers.effective.epub.comfort.turnSeconds, speed = layers.effective.epub.comfort.scrollSpeed.toFloat(),
    ))
    val state = mutable.asStateFlow()
    val inputs = ReaderInputSession(devices)
    val canSync get() = transfer != null
    private var scope: CoroutineScope? = null
    private var job: Job? = null
    private var motion: Job? = null
    private val continuous get() = ReaderAutoRead.scrolls(layers.effective, ReaderMorphology.Reflowable)

    fun bind(owner: CoroutineScope) {
        scope = owner
        publishDevice()
        synchronize()
    }

    private var upload: Job? = null
    fun publishDevice() {
        val service = devices ?: return
        upload?.cancel()
        upload = scope?.launch {
            delay(350)
            val success = service.upload(layers.defaults)
            if (isActive) mutable.value = state.value.copy(waiting = !success)
        }
    }

    private fun save() {
        val encoded = layers.encode()
        try {
            persist(layers.defaults, encoded)
        } catch (error: ReaderPreferenceSaveFailure) {
            layers.discardFailedWrite()
            throw error
        }
        layers.saved(encoded)
        publishDevice()
        mutable.value = state.value.copy(
            scope = layers.scope, independent = layers.independent, enabled = layers.enabled,
            files = layers.files, failedSave = false, assetRevision = transfer?.assetRevision ?: 0,
        )
    }

    fun edit(value: ReaderPreferences) {
        layers.edit(value)
        save()
        if (layers.dirty) synchronize(debounce = true)
    }

    fun resize(screen: String) {
        if (layers.screen == screen) return
        layers.screen = screen
        mutable.value = state.value.copy(independent = layers.independent)
        present(layers.effective, false)
    }

    fun select(value: String) {
        layers.select(value)
        mutable.value = state.value.copy(scope = layers.scope)
    }

    fun change(edit: ReaderPreferenceLayers.() -> Unit) {
        try {
            edit.invoke(layers)
            save()
            present(layers.effective, false)
            if (layers.dirty) synchronize(debounce = true)
        } catch (_: ReaderPreferenceSaveFailure) {
            mutable.value = state.value.copy(failedSave = true)
        }
    }

    fun setSync(enabled: Boolean, files: Boolean) {
        transfer?.cancel()
        job?.cancel()
        job = null
        mutable.value = state.value.copy(waiting = false, busy = false)
        change { setSync(enabled, files) }
        synchronize()
    }

    fun synchronize(debounce: Boolean = false) {
        val service = transfer ?: return
        if (!layers.enabled || job?.isActive == true) return
        job = scope?.launch {
            if (debounce) delay(300)
            mutable.value = state.value.copy(busy = true, waiting = false)
            try {
                do {
                    val success = service.synchronize()
                    if (!isActive) return@launch
                    mutable.value = state.value.copy(waiting = !success)
                    if (!success) break
                    save()
                    present(layers.effective, false)
                    if (layers.files) {
                        val previous = service.assetRevision
                        val complete = service.synchronizeFiles()
                        if (!isActive) return@launch
                        save()
                        if (previous != service.assetRevision) present(layers.effective, true)
                        mutable.value = state.value.copy(waiting = !complete)
                        if (!complete) break
                    }
                } while (layers.dirty && isActive)
            } catch (_: ReaderPreferenceSaveFailure) {
                mutable.value = state.value.copy(failedSave = true)
            } finally {
                if (isActive) mutable.value = state.value.copy(busy = false)
            }
        }
    }

    fun image(data: String?) {
        pause()
        mutable.value = state.value.copy(image = data)
    }
    fun speed(value: Float) { mutable.value = state.value.copy(speed = value) }

    private var turnStarted: TimeSource.Monotonic.ValueTimeMark? = null
    private var elapsedMs = 0L
    fun remainingMs(): Long = (state.value.seconds * 1000L - elapsedMs -
        (turnStarted?.elapsedNow()?.inWholeMilliseconds ?: 0L)).coerceAtLeast(0L)

    fun start(scrolling: Boolean = if (state.value.auto == AutoReading.Paused) state.value.scrolling else continuous,
              interval: Int = if (state.value.auto == AutoReading.Paused) state.value.seconds else layers.effective.epub.comfort.turnSeconds,
              rate: Float = if (state.value.auto == AutoReading.Paused) state.value.speed else layers.effective.epub.comfort.scrollSpeed.toFloat()) {
        val owner = scope ?: return
        if (state.value.auto == AutoReading.Running) return
        val previous = motion
        if (state.value.auto == AutoReading.Off || interval != state.value.seconds || scrolling != state.value.scrolling) {
            elapsedMs = 0L
        }
        layout(scrolling)
        mutable.value = state.value.copy(auto = AutoReading.Running, scrolling = scrolling, seconds = interval, speed = rate)
        motion = owner.launch {
            previous?.join()
            var start = true
            try {
                while (isActive) {
                    if (!scrolling) {
                        val remaining = remainingMs()
                        turnStarted = TimeSource.Monotonic.markNow()
                        delay(remaining)
                        turnStarted = null
                        elapsedMs = 0L
                        if (!move(false)) break
                        continue
                    }
                    when (scroll(if (start) "start" else "status", state.value.speed.toDouble())) {
                        "boundary" -> {
                            scroll("stop", 0.0)
                            if (!move(true)) break
                            start = true
                        }
                        "paused" -> { pause(); return@launch }
                        "running" -> start = false
                        else -> start = true
                    }
                    delay(180)
                }
                if (isActive) finish()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isActive) pause()
            }
        }
    }

    // Readium can report drag start before the completed tap. Keep this press
    // distinct from the next one, which is free to open the menu or navigate.
    private var pausedOnPress = false
    fun beginContentPress() {
        pausedOnPress = state.value.auto == AutoReading.Running
        if (pausedOnPress) pause()
    }

    fun consumePauseTap(): Boolean {
        val handled = pausedOnPress || state.value.auto == AutoReading.Running
        pausedOnPress = false
        if (handled) pause()
        return handled
    }

    fun pause() {
        if (state.value.auto != AutoReading.Running) return
        elapsedMs += turnStarted?.elapsedNow()?.inWholeMilliseconds ?: 0L
        turnStarted = null
        mutable.value = state.value.copy(auto = AutoReading.Paused)
        motion?.cancel()
        motion = scope?.launch { scroll("stop", 0.0) }
    }

    fun stop() {
        if (state.value.auto == AutoReading.Off) return
        pause()
        finish()
    }

    private fun finish() {
        mutable.value = state.value.copy(auto = AutoReading.Off)
        layout(null)
    }

    fun close() {
        stop()
        transfer?.cancel()
        job?.cancel()
        upload?.cancel()
        scope = null
    }
}
