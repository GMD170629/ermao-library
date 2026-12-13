package com.ermao.library.release.live

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.features.audio.AudioPlaybackPhase
import com.ermao.library.features.audio.AudioPlaybackRuntime
import com.ermao.library.features.audio.AudioPlaybackSnapshot
import com.ermao.library.features.reader.infrastructure.AndroidReaderDeviceIdentity
import com.ermao.library.features.reader.infrastructure.AndroidReaderV5Database
import com.ermao.library.shared.createAndroidAudioMediaTransport
import com.ermao.library.shared.createAndroidMobileRuntime
import com.ermao.library.shared.createAndroidReaderBootstrapGateway
import com.ermao.library.shared.createAndroidReaderPositionSyncPort
import com.ermao.library.shared.modules.auth.RuntimeOperationResult
import com.ermao.library.shared.modules.auth.application.InMemoryVerifiedSessionRepository
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.reader.ReaderFormat
import com.ermao.library.shared.modules.reader.ReaderLocalProgressIdentity
import com.ermao.library.shared.modules.reader.ReaderPositionDurableState
import com.ermao.library.shared.modules.reader.ReaderPositionLocalState
import com.ermao.library.shared.modules.reader.ReaderPositionServerPort
import com.ermao.library.shared.modules.reader.ReaderPositionSyncCoordinator
import com.ermao.library.shared.modules.reader.ReaderPositionUpload
import com.ermao.library.shared.modules.reader.ReaderProgressMutationV5
import com.ermao.library.shared.modules.reader.ReaderProgressSnapshotV5
import com.ermao.library.shared.modules.reader.ReaderProgressSyncTarget
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.modules.reader.application.ReaderPositionQueryResult
import com.ermao.library.shared.modules.reader.application.ReaderPositionPushResult
import com.ermao.library.shared.modules.servers.application.InMemoryServerProfileRepository
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Separate opt-in gate. Every input and online assertion is mandatory. */
@RunWith(AndroidJUnit4::class)
class AndroidAudioOnlineConfirmationInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun realHttpPlaysForThirtyMinutesAndRestoresAfterReopen() = withOnlineAudioFixture {
        assertTrue("RG03_SOAK_FRESH_PROGRESS", database.get(SystemClock.elapsedRealtime() + 15_000) == null)
        prepareActivity()
        val player = openPlayer(autoplay = true)
        awaitPlayer(player) { it.phase == AudioPlaybackPhase.Playing && it.durationMillis > 0 }
        assertFixturePlayer(player, fixture)
        val initial = player.snapshot.value
        assertTrue("RG03_SOAK_ENGINE_REMAINING_DURATION",
            initial.durationMillis - initial.positionMillis >= 1_805_000)
        val started = SystemClock.elapsedRealtime()
        var previousSampleAt = started
        var lastAdvanceAt = started
        var lastPosition = initial.positionMillis
        var notPlayingSince: Long? = null
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val snapshot = player.snapshot.value
            // The production snapshot reads the Media3 clock every 500 ms. Use the
            // previous observation as a conservative bound, never extrapolate position.
            val advanceGap = now - lastAdvanceAt
            record("SOAK_SAMPLE elapsed=${now - started} gap=$advanceGap " +
                "phase=${snapshot.phase} duration=${snapshot.durationMillis} rate=${snapshot.playbackRate}",
                snapshot.positionMillis)
            assertTrue("RG03_SOAK_OBSERVER_GAP", now - previousSampleAt <= 2_000)
            assertTrue("RG03_SOAK_NO_ADVANCE_OVER_TWO_SECONDS", advanceGap <= 2_000)
            assertTrue("RG03_SOAK_ENGINE_ERROR", snapshot.phase != AudioPlaybackPhase.Error)
            assertEquals("RG03_SOAK_REAL_TIME_RATE", 1.0f, snapshot.playbackRate, 0.001f)
            assertTrue("RG03_SOAK_POSITION_REGRESSION", snapshot.positionMillis >= lastPosition)
            if (snapshot.phase == AudioPlaybackPhase.Playing) {
                notPlayingSince = null
            } else {
                val stoppedAt = notPlayingSince ?: previousSampleAt
                notPlayingSince = stoppedAt
                assertTrue("RG03_SOAK_INTERRUPTION_OVER_TWO_SECONDS", now - stoppedAt <= 2_000)
            }
            if (snapshot.positionMillis > lastPosition) {
                lastAdvanceAt = previousSampleAt
                lastPosition = snapshot.positionMillis
            }
            previousSampleAt = now
            // Keep the final sample; both observation time and actual media advance
            // must reach 30 minutes. A frozen/slow clock cannot extend this indefinitely.
            assertTrue("RG03_SOAK_BOUNDED_WINDOW", now - started <= initial.durationMillis)
            if (now - started >= 1_800_000 && snapshot.positionMillis - initial.positionMillis >= 1_800_000) break
            Thread.sleep(100)
        }
        val latest = requireNotNull(database.get(SystemClock.elapsedRealtime() + 5_000))
        assertTrue("RG03_SOAK_CONFIRMED_POSITION_LAG",
            abs(player.snapshot.value.positionMillis - locatorMillis(latest)) <= 5_000)
        val pause = confirmPause(player, latest)
        closePlayerAndObserve()
        val restored = awaitRestoredPlayer(openPlayer(autoplay = false), fixture)
        assertTrue("RG03_SOAK_REOPEN_TOLERANCE",
            abs(restored.positionMillis - pause.engine.positionMillis) <= 2_000 &&
                abs(restored.positionMillis - locatorMillis(pause.confirmed)) <= 2_000)
        val confirmed = database.awaitConfirmed(SystemClock.elapsedRealtime() + 5_000) { local, sync ->
            abs(locatorMillis(local) - pause.engine.positionMillis) <= 2_000 &&
                sync.confirmedRevision >= pause.confirmed.revision
        }
        assertAppSessionUnchanged()
        record("SOAK_REOPEN_PASS", restored.positionMillis, confirmed.revision)
    }

    @Test
    fun realHttpConfirmsPlaybackAtFiveAndTenSecondsAndRestoresAfterReopen() = withOnlineAudioFixture {
        assertTrue("RG04_NEW_SERVER_PROGRESS_REQUIRED", database.get(SystemClock.elapsedRealtime() + 15_000) == null)
        record("ISOLATION_PASS")
        prepareActivity()
        val player = openPlayer(autoplay = true)
        val pause = confirmPlaybackAndPause(player)
        val pausedSnapshot = pause.engine
        val pausedPosition = pausedSnapshot.positionMillis
        val paused = pause.confirmed
        closePlayerAndObserve()
        val reopened = openPlayer(autoplay = false)
        val restoredSnapshot = awaitRestoredPlayer(reopened, fixture)
        val restored = restoredSnapshot.positionMillis
        val restoreObservation = "restored=$restored phase=${restoredSnapshot.phase} " +
            "duration=${restoredSnapshot.durationMillis} paused=$pausedPosition " +
            "pausedPhase=${pausedSnapshot.phase} pausedDuration=${pausedSnapshot.durationMillis} " +
            "confirmed=${locatorMillis(paused)} confirmedRevision=${paused.revision} " +
            "confirmedDuration=${paused.position.presentation.playback?.durationMillis}"
        record("REOPEN_OBSERVATION $restoreObservation", restored, paused.revision)
        assertTrue("RG04_REOPEN_RESTORE_TOLERANCE $restoreObservation", abs(restored - pausedPosition) <= 2_000)
        assertTrue("RG04_REOPEN_CONFIRMED_LOCATOR_TOLERANCE $restoreObservation",
            abs(restored - locatorMillis(paused)) <= 2_000)
        val reopenedConfirmation = database.awaitConfirmed(SystemClock.elapsedRealtime() + 5_000) { local, sync ->
            abs(locatorMillis(local) - pausedPosition) <= 2_000 && sync.confirmedRevision >= paused.revision
        }
        record("REOPEN_PASS", restored, reopenedConfirmation.revision)
        assertAppSessionUnchanged()
        record("PASS", restored, reopenedConfirmation.revision)
    }

    @Test
    fun realHttpLateAckKeepsNewerAudioPositionDurableAcrossCoordinatorRestart() =
        withOnlineAudioFixture {
            assertTrue(
                "RG04_POS06_NEW_SERVER_PROGRESS_REQUIRED",
                database.get(SystemClock.elapsedRealtime() + 15_000) == null,
            )
            record("POS06_ISOLATION_PASS")
            prepareActivity()
            val player = openPlayer(autoplay = true)
            awaitPlayer(player) { it.phase == AudioPlaybackPhase.Playing && it.durationMillis > 0 }
            assertFixturePlayer(player, fixture)
            val started = SystemClock.elapsedRealtime()
            val capturedM = confirmPlaybackCheckpoint(player, null, started, 5_000)
            waitUntil(started + 10_000)
            val capturedN = confirmPause(player, capturedM).confirmed
            assertTrue("RG04_POS06_CAPTURE_ORDER", capturedN.capturedAtEpochMillis > capturedM.capturedAtEpochMillis)
            assertTrue("RG04_POS06_DISTINCT_REAL_LOCATORS", locatorMillis(capturedN) > locatorMillis(capturedM))
            record(
                "POS06_REAL_REPORTS_CAPTURED mPosition=${locatorMillis(capturedM)} " +
                    "mRevision=${capturedM.revision} nCapturedAt=${capturedN.capturedAtEpochMillis}",
                locatorMillis(capturedN),
                capturedN.revision,
            )
            closePlayerAndObserve()

            verifyLateAckRecovery(localPosition(capturedM), localPosition(capturedN))
            assertAppSessionUnchanged()
        }

    @Test
    fun restoresWebMp3ProgressAndConfirmsPlaybackForWebHandoff() = withOnlineAudioFixture {
        assertEquals("RG04_WEB_HANDOFF_MP3_REQUIRED", "audio/mpeg", fixture.mimeType)
        val web = database.get(SystemClock.elapsedRealtime() + 15_000)
            ?: throw AssertionError("RG04_WEB_PROGRESS_REQUIRED")
        database.assertFixtureSnapshot(web)
        assertTrue("RG04_WEB_PROGRESS_CLIENT_REQUIRED", web.clientId != identity.clientId)
        assertTrue("RG04_WEB_PROGRESS_POSITION_REQUIRED", locatorMillis(web) > 0)
        record("ISOLATION_PASS")
        record("WEB_PROGRESS_OBSERVED clientId=${web.clientId} capturedAt=${web.capturedAtEpochMillis}",
            locatorMillis(web), web.revision)
        prepareActivity()
        val player = openPlayer(autoplay = false)
        val restored = awaitRestoredPlayer(player, fixture)
        val restoreObservation = "restored=${restored.positionMillis} phase=${restored.phase} " +
            "duration=${restored.durationMillis} webPosition=${locatorMillis(web)} " +
            "webRevision=${web.revision} webClientId=${web.clientId}"
        record("WEB_RESTORE_OBSERVATION $restoreObservation", restored.positionMillis, web.revision)
        assertTrue("RG04_WEB_RESTORE_TOLERANCE $restoreObservation",
            abs(restored.positionMillis - locatorMillis(web)) <= 2_000)
        record("WEB_RESTORE_PASS", restored.positionMillis, web.revision)
        instrumentation.runOnMainSync { player.play() }
        val pause = confirmPlaybackAndPause(player, initialConfirmation = web)
        record("ANDROID_HANDOFF_CONFIRMED clientId=${pause.confirmed.clientId} " +
            "capturedAt=${pause.confirmed.capturedAtEpochMillis}",
            locatorMillis(pause.confirmed), pause.confirmed.revision)
        closePlayerAndObserve()
        assertAppSessionUnchanged()
        // This JUnit result covers the Android leg; the primary verifies the final Web reopen.
        record("ANDROID_HANDOFF_PASS", locatorMillis(pause.confirmed), pause.confirmed.revision)
    }

    @Test
    fun realHttpConfirmsBackgroundPlaybackAtFiveAndTenSecondsAndPause() = withOnlineAudioFixture {
        assertTrue("RG04_NEW_SERVER_PROGRESS_REQUIRED", database.get(SystemClock.elapsedRealtime() + 15_000) == null)
        record("ISOLATION_PASS")
        val activity = prepareActivity()
        val player = openPlayer(autoplay = true)
        awaitPlayer(player) { it.phase == AudioPlaybackPhase.Playing && it.durationMillis > 0 }
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        // Main-thread-only lifecycle observations of the Activity hosting our Compose content.
        val stages = mutableListOf<Stage>()
        val callback = ActivityLifecycleCallback { changed, stage ->
            if (changed === activity) stages += stage
        }
        try {
            instrumentation.runOnMainSync {
                monitor.addLifecycleCallback(callback)
                assertEquals("RG04_BACKGROUND_INITIAL_STAGE", Stage.RESUMED, monitor.getLifecycleStageOf(activity))
                assertTrue("RG04_BACKGROUND_OWN_TASK_REQUIRED", activity.isTaskRoot &&
                    Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
                        monitor.getActivitiesInStage(stage).none { it !== activity && it.taskId == activity.taskId }
                    })
                // Same task-backgrounding operation as the local PCM gate, restricted to our root.
                assertTrue("RG04_BACKGROUND_MOVE_FAILED", activity.moveTaskToBack(false))
            }
            compose.waitUntil(5_000) {
                var stopped = false
                instrumentation.runOnMainSync {
                    stopped = monitor.getLifecycleStageOf(activity) == Stage.STOPPED &&
                        monitor.getActivitiesInStage(Stage.RESUMED).none { it.packageName == activity.packageName }
                }
                stopped
            }
            instrumentation.runOnMainSync {
                record("BACKGROUND_OBSERVED stage=${monitor.getLifecycleStageOf(activity)} stages=$stages")
            }
            val pause = confirmPlaybackAndPause(player)
            instrumentation.runOnMainSync {
                val stage = monitor.getLifecycleStageOf(activity)
                val ownResumed = monitor.getActivitiesInStage(Stage.RESUMED)
                    .any { it.packageName == activity.packageName }
                record("BACKGROUND_PAUSE_OBSERVED stage=$stage ownResumed=$ownResumed stages=$stages",
                    pause.engine.positionMillis, pause.confirmed.revision)
                assertEquals("RG04_BACKGROUND_FINAL_STAGE", Stage.STOPPED, stage)
                assertFalse("RG04_BACKGROUND_OWN_ACTIVITY_RESUMED", ownResumed)
                assertTrue("RG04_BACKGROUND_STOP_CALLBACK_REQUIRED", Stage.STOPPED in stages)
                assertFalse("RG04_BACKGROUND_RETURNED_TO_FOREGROUND",
                    Stage.RESUMED in stages.dropWhile { it != Stage.STOPPED })
            }
            closePlayerAndObserve()
            assertAppSessionUnchanged()
            record("BACKGROUND_PASS", locatorMillis(pause.confirmed), pause.confirmed.revision)
        } finally {
            instrumentation.runOnMainSync { monitor.removeLifecycleCallback(callback) }
            // The Compose rule owns Activity disposal; do not bring any app task to the foreground.
        }
    }

    @Test
    fun realHttpConfirmsTransientAudioFocusPauseAndAutomaticResume() = withOnlineAudioFixture {
        assertTrue("RG04_NEW_SERVER_PROGRESS_REQUIRED", database.get(SystemClock.elapsedRealtime() + 15_000) == null)
        record("ISOLATION_PASS")
        val activity = prepareActivity()
        val audioManager = requireNotNull(activity.getSystemService(AudioManager::class.java))
        val player = openPlayer(autoplay = true)
        awaitPlayer(player) { it.phase == AudioPlaybackPhase.Playing && it.durationMillis > 0 }
        assertFixturePlayer(player, fixture)
        val before = confirmPlaybackCheckpoint(player, null, SystemClock.elapsedRealtime(), 5_000)
        record("FOCUS_BEFORE_CONFIRMED", locatorMillis(before), before.revision)
        // A distinct SDK requester triggers transient loss, not a phone-call simulation.
        // Media3 1.8.1 suppresses playback on loss and resumes on gain; READY + !isPlaying
        // reaches the runtime's Paused phase and its existing Pause progress capture.
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setOnAudioFocusChangeListener(
                { change -> record("FOCUS_REQUESTER_EVENT change=$change") }, Handler(Looper.getMainLooper()),
            )
            .build()
        var abandonedAt = 0L
        var abandonResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        val interrupted = try {
            val requestedAt = System.currentTimeMillis()
            val deadline = SystemClock.elapsedRealtime() + 5_000
            instrumentation.runOnMainSync {
                assertEquals("RG04_FOCUS_FOREGROUND_REQUIRED", Stage.RESUMED,
                    ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity))
                assertEquals("RG04_FOCUS_PLAYING_REQUIRED", AudioPlaybackPhase.Playing, player.snapshot.value.phase)
                val result = audioManager.requestAudioFocus(request)
                record("FOCUS_REQUEST_RESULT sdkResult=$result")
                assertEquals("RG04_TRANSIENT_FOCUS_NOT_GRANTED", AudioManager.AUDIOFOCUS_REQUEST_GRANTED, result)
            }
            awaitPlayer(player, timeoutMillis = deadline - SystemClock.elapsedRealtime()) {
                it.phase == AudioPlaybackPhase.Paused
            }
            val paused = player.snapshot.value
            val observedAt = SystemClock.elapsedRealtime()
            val confirmed = database.awaitConfirmed(deadline) { local, sync ->
                local.capturedAtEpochMillis >= requestedAt &&
                    abs(locatorMillis(local) - paused.positionMillis) <= 100 && sync.confirmedRevision > before.revision
            }
            waitUntil(observedAt + 500)
            assertTrue("RG04_FOCUS_PAUSE_DEADLINE", SystemClock.elapsedRealtime() <= deadline)
            assertEquals("RG04_FOCUS_HELD_PAUSED", AudioPlaybackPhase.Paused, player.snapshot.value.phase)
            assertTrue("RG04_FOCUS_PAUSED_POSITION_STABLE",
                abs(player.snapshot.value.positionMillis - paused.positionMillis) <= 100)
            record("FOCUS_PAUSE_CONFIRMED phase=${player.snapshot.value.phase}",
                locatorMillis(confirmed), confirmed.revision)
            ConfirmedPause(paused, confirmed)
        } finally {
            // Release the exact request even when grant, observation or HTTP confirmation fails.
            instrumentation.runOnMainSync {
                abandonedAt = SystemClock.elapsedRealtime()
                abandonResult = audioManager.abandonAudioFocusRequest(request)
                record("FOCUS_ABANDON_RESULT sdkResult=$abandonResult")
            }
        }
        assertEquals("RG04_TRANSIENT_FOCUS_ABANDON_FAILED", AudioManager.AUDIOFOCUS_REQUEST_GRANTED, abandonResult)
        // No play()/pause() command between requesting focus and observing automatic recovery.
        awaitPlayer(player, timeoutMillis = abandonedAt + 5_000 - SystemClock.elapsedRealtime()) {
            it.phase == AudioPlaybackPhase.Playing && it.positionMillis > interrupted.engine.positionMillis
        }
        val resumed = confirmPlaybackCheckpoint(player, interrupted.confirmed, abandonedAt, 5_000)
        record("FOCUS_RESUME_CONFIRMED phase=${player.snapshot.value.phase}", locatorMillis(resumed), resumed.revision)
        val pause = confirmPause(player, resumed)
        closePlayerAndObserve()
        assertAppSessionUnchanged()
        record("TRANSIENT_FOCUS_PASS", locatorMillis(pause.confirmed), pause.confirmed.revision)
    }

    /** All gates use the same real login, isolated storage and production playback owners. */
    private fun withOnlineAudioFixture(test: OnlineAudioFixture.() -> Unit) {
        val context = instrumentation.targetContext
        val privateFixture = PrivateAudioFixture.consume(
            context, InstrumentationRegistry.getArguments().getString("releaseFixture"),
        )
        val fixture = privateFixture.value
        val isolated = ReleaseAudioContext(context, privateFixture.directory)
        val app = context.applicationContext as ErmaoLibraryApplication
        assertFalse("RG04_EXISTING_APP_AUDIO_SESSION", app.audioPlaybackRuntime.snapshot.value.hasSession)
        // Check before this fixture acquires playback. A global music flag cannot distinguish
        // this fixture's own service during close/reopen from unrelated pre-existing playback.
        assertFalse("RG04_EXISTING_SYSTEM_MUSIC_ACTIVE",
            requireNotNull(isolated.getSystemService(AudioManager::class.java)).isMusicActive)
        assertTrue("RG04_FRESH_COOKIE_PREFS_REQUIRED",
            isolated.getSharedPreferences("ermao_session_cookies", 0).all.isEmpty())
        assertTrue("RG04_FRESH_DEVICE_PREFS_REQUIRED",
            isolated.getSharedPreferences("reader-device-identity", 0).all.isEmpty())
        val profiles = InMemoryServerProfileRepository()
        val sessions = InMemoryVerifiedSessionRepository()
        val auth = createAndroidMobileRuntime(isolated, profiles, sessions)
        var online: OnlineAudioFixture? = null
        try {
            val login = runBlocking {
                withTimeout(45_000) { auth.loginToServer(fixture.baseUrl, fixture.account, fixture.password) }
            }
            assertTrue("RG04_LOGIN_FAILED", login is RuntimeOperationResult.Success)
            val session = auth.currentSession as? AppSession.Authenticated
                ?: throw AssertionError("RG04_AUTHENTICATED_SESSION_REQUIRED")
            assertTrue("RG04_SINGLE_TEMPORARY_PROFILE", runBlocking { profiles.profiles().size == 1 })
            val namespace = ReaderSyncNamespace(
                session.profile.serverIdentity, session.identity.userId, session.authorization.authorizationVersion,
            )
            val identity = ReaderLocalProgressIdentity(
                namespace, AndroidReaderDeviceIdentity(isolated).stableDeviceId(), fixture.bookId, fixture.resourceId,
            )
            val target = ReaderProgressSyncTarget(namespace, fixture.bookId, fixture.resourceId, ReaderFormat.Audio)
            val port = createAndroidReaderPositionSyncPort(isolated, session.profile)
            val database = PositionObservations(isolated, identity, target, port, fixture)
            val empty = database.read()
            assertTrue("RG04_FRESH_DATABASE_REQUIRED", empty?.local == null && empty?.sync == ReaderPositionDurableState())
            online = OnlineAudioFixture(
                fixture,
                privateFixture.directory,
                isolated,
                app,
                session,
                identity,
                target,
                port,
                database,
            )
            online.test()
        } finally {
            try {
                instrumentation.runOnMainSync { online?.runtime?.close() }
            } finally {
                auth.close()
            }
        }
    }

    private inner class OnlineAudioFixture(
        val fixture: ReleaseAudioFixture,
        directory: File,
        private val isolated: ReleaseAudioContext,
        private val app: ErmaoLibraryApplication,
        private val session: AppSession.Authenticated,
        val identity: ReaderLocalProgressIdentity,
        private val target: ReaderProgressSyncTarget,
        private val port: ReaderPositionServerPort,
        val database: PositionObservations,
    ) {
        private val evidence = File(directory, "online-evidence.log")
        private val bootstrap = createAndroidReaderBootstrapGateway(isolated)
        private val media = createAndroidAudioMediaTransport(isolated, session.profile)
        var runtime: AudioPlaybackRuntime? = null
            private set

        fun record(result: String, position: Long = 0, revision: Long = 0) {
            // IDs are fixed fixture facts; no profile, locator, URL, title, JSON or credentials.
            val line = "result=$result resourceId=${fixture.resourceId} assetId=${fixture.assetId} " +
                "position=$position revision=$revision"
            evidence.appendText("$line\n")
            Log.i("RG04ReleaseLive", line)
        }

        fun openPlayer(autoplay: Boolean): AudioPlaybackRuntime {
            lateinit var player: AudioPlaybackRuntime
            instrumentation.runOnMainSync {
                assertFalse("RG04_EXISTING_APP_AUDIO_SESSION", app.audioPlaybackRuntime.snapshot.value.hasSession)
                player = AudioPlaybackRuntime(isolated, app.audioTransportRegistry)
                runtime = player
                // No supplied chapter/position: every launch uses the production restore owner.
                player.launchRemote(
                    profile = session.profile, namespace = identity.namespace, resourceId = fixture.resourceId,
                    autoplay = autoplay, bootstrapGateway = bootstrap, mediaTransport = media,
                )
            }
            return player
        }

        fun confirmPlaybackAndPause(
            player: AudioPlaybackRuntime,
            initialConfirmation: ReaderProgressSnapshotV5? = null,
        ): ConfirmedPause {
            awaitPlayer(player) { it.phase == AudioPlaybackPhase.Playing && it.durationMillis > 0 }
            assertFixturePlayer(player, fixture)
            val started = SystemClock.elapsedRealtime()
            var previous = initialConfirmation
            for (checkpoint in listOf(5_000L, 10_000L)) {
                previous = confirmPlaybackCheckpoint(player, previous, started, checkpoint)
            }
            return confirmPause(player, requireNotNull(previous))
        }

        fun confirmPlaybackCheckpoint(
            player: AudioPlaybackRuntime,
            previous: ReaderProgressSnapshotV5?,
            started: Long,
            checkpoint: Long,
        ): ReaderProgressSnapshotV5 {
            // Observe the last second of each absolute window; HTTP and DB reads share its deadline.
            waitUntil(started + checkpoint - 1_000)
            val confirmed = try {
                database.awaitConfirmed(started + checkpoint) { local, sync ->
                    locatorMillis(local) > (previous?.let { locatorMillis(it) } ?: 0) &&
                        // ADR0028: capture clocks are comparable only within one client.
                        (previous != null && previous.clientId != local.clientId ||
                            local.capturedAtEpochMillis > (previous?.capturedAtEpochMillis ?: 0)) &&
                        sync.confirmedRevision > (previous?.revision ?: 0)
                }
            } catch (failure: Throwable) {
                // Capture before finally/close creates a different Stop position; rethrow unchanged.
                val snapshot = player.snapshot.value
                record("CHECKPOINT_${checkpoint}_FAIL_OBSERVATION phase=${snapshot.phase} " +
                    "duration=${snapshot.durationMillis} ${database.confirmationObservation}",
                    snapshot.positionMillis)
                throw failure
            }
            waitUntil(started + checkpoint)
            assertEquals("RG04_CONTINUOUS_PLAYBACK", AudioPlaybackPhase.Playing, player.snapshot.value.phase)
            assertTrue("RG04_CONFIRMED_POSITION_LAG",
                abs(player.snapshot.value.positionMillis - locatorMillis(confirmed)) <= 5_000)
            record("CHECKPOINT_${checkpoint}_PASS", locatorMillis(confirmed), confirmed.revision)
            return confirmed
        }

        fun confirmPause(player: AudioPlaybackRuntime, previous: ReaderProgressSnapshotV5): ConfirmedPause {
            val pauseRequestedAt = System.currentTimeMillis()
            instrumentation.runOnMainSync { player.pause() }
            awaitPlayer(player) { it.phase == AudioPlaybackPhase.Paused }
            val pausedSnapshot = player.snapshot.value
            val pausedPosition = pausedSnapshot.positionMillis
            val paused = database.awaitConfirmed(SystemClock.elapsedRealtime() + 5_000) { local, sync ->
                local.capturedAtEpochMillis >= pauseRequestedAt &&
                    abs(locatorMillis(local) - pausedPosition) <= 100 &&
                    sync.confirmedRevision > previous.revision
            }
            record("PAUSE_CONFIRMED", locatorMillis(paused), paused.revision)
            return ConfirmedPause(pausedSnapshot, paused)
        }

        fun verifyLateAckRecovery(
            capturedM: ReaderPositionLocalState,
            capturedN: ReaderPositionLocalState,
        ) = runBlocking {
            // Keep the closed player's possible Stop write out of this case's database.
            val observations = PositionObservations(isolated, identity, target, port, fixture, POS06_DATABASE_NAME)
            val empty = observations.read()
            assertTrue("RG04_POS06_FRESH_DATABASE", empty?.local == null && empty?.sync == ReaderPositionDurableState())
            val committed = CompletableDeferred<Pair<ReaderPositionUpload, ReaderPositionPushResult>>()
            val releaseAck = CompletableDeferred<Unit>()
            val nextUpload = CompletableDeferred<ReaderPositionUpload>()
            val gatedPort = object : ReaderPositionServerPort by port {
                var calls = 0
                override suspend fun push(upload: ReaderPositionUpload): ReaderPositionPushResult {
                    calls += 1
                    if (calls == 1) {
                        val result = port.push(upload)
                        check(committed.complete(upload to result))
                        // Actual HTTP completed; hold only its delivery to the sync owner.
                        releaseAck.await()
                        return result
                    }
                    check(calls == 2 && nextUpload.complete(upload))
                    // The old ACK was processed. N must remain unsent until the owner is rebuilt.
                    kotlinx.coroutines.awaitCancellation()
                }
            }
            val firstJob = SupervisorJob()
            val firstDatabase = AndroidReaderV5Database(isolated, identity, POS06_DATABASE_NAME)
            val first = ReaderPositionSyncCoordinator(
                firstDatabase, gatedPort, CoroutineScope(firstJob + Dispatchers.Default),
            )
            lateinit var savedN: DurableObservation
            lateinit var committedM: ReaderProgressSnapshotV5
            lateinit var pendingN: ReaderProgressMutationV5
            try {
                val deadline = SystemClock.elapsedRealtime() + 5_000
                first.saveLocalAndSubmit(target, capturedM)
                val remaining = deadline - SystemClock.elapsedRealtime()
                assertTrue("RG04_POS06_M_DEADLINE", remaining > 0)
                val (upload, result) = withTimeout(remaining) { committed.await() }
                val accepted = result as? ReaderPositionPushResult.Accepted
                    ?: throw AssertionError("RG04_POS06_REAL_HTTP_NOT_ACCEPTED")
                assertTrue("RG04_POS06_M_FULL_UPLOAD", upload.target == target &&
                    upload.mutation == capturedM.toMutation(upload.mutation.mutationId))
                committedM = requireNotNull(observations.get(deadline))
                assertTrue("RG04_POS06_M_FULL_ACK_AND_GET", accepted.response.currentSnapshot == committedM &&
                    accepted.response.acceptedMutationId == upload.mutation.mutationId &&
                    committedM.mutationId == upload.mutation.mutationId &&
                    committedM.revision == accepted.response.acceptedRevision &&
                    sameLocalPosition(capturedM, localPosition(committedM)))
                assertFalse("RG04_POS06_ACK_RELEASED_EARLY", releaseAck.isCompleted)
                record("POS06_M_HTTP_ACK_HELD mutation=${committedM.mutationId}",
                    locatorMillis(committedM), committedM.revision)

                // Create N only after M's server commit and independent GET, while its ACK is held.
                first.saveLocalAndSubmit(target, capturedN)
                savedN = requireNotNull(observations.read())
                pendingN = requireNotNull(savedN.sync.pending)
                assertTrue("RG04_POS06_N_FULL_LOCAL", sameLocalPosition(capturedN, requireNotNull(savedN.local)))
                assertTrue("RG04_POS06_N_FULL_PENDING", pendingN == capturedN.toMutation(pendingN.mutationId) &&
                    pendingN.mutationId != upload.mutation.mutationId &&
                    savedN.sync.confirmedRevision == 0L && savedN.sync.terminalFailureCode == null)
                assertTrue("RG04_POS06_RELEASE_ACK", releaseAck.complete(Unit))
                val afterAckDeadline = SystemClock.elapsedRealtime() + 5_000
                val next = withTimeout(5_000) { nextUpload.await() }
                assertTrue("RG04_POS06_NEXT_UPLOAD_IS_EXACT_N", next.target == target && next.mutation == pendingN)
                // Reaching the next push proves ACK processing, not a sleep-based assumption.
                assertTrue("RG04_POS06_OLD_ACK_PRESERVES_COMPLETE_STATE", observations.read() == savedN)
                assertTrue("RG04_POS06_N_NOT_SENT", observations.get(afterAckDeadline) == committedM)
                record("POS06_OLD_ACK_LEFT_N_PENDING mutation=${pendingN.mutationId} confirmedRevision=0",
                    locatorMillis(capturedN), committedM.revision)
            } finally {
                firstJob.cancelAndJoin()
                firstDatabase.close()
            }

            val retryJob = SupervisorJob()
            val retryDatabase = AndroidReaderV5Database(isolated, identity, POS06_DATABASE_NAME)
            val retry = ReaderPositionSyncCoordinator(
                retryDatabase, port, CoroutineScope(retryJob + Dispatchers.Default),
            )
            try {
                assertTrue("RG04_POS06_REOPEN_PRESERVES_COMPLETE_STATE", observations.read() == savedN)
                val deadline = SystemClock.elapsedRealtime() + 5_000
                retry.retryPending(target)
                val remote = observations.awaitConfirmed(deadline) { local, sync ->
                    sameLocalPosition(capturedN, local) && sync.confirmedRevision > committedM.revision
                }
                assertTrue("RG04_POS06_FINAL_EXACT_N", sameLocalPosition(capturedN, localPosition(remote)) &&
                    remote.mutationId == pendingN.mutationId && remote.revision == committedM.revision + 1)
                val finalState = requireNotNull(observations.read())
                assertTrue("RG04_POS06_FINAL_DURABLE_N", sameLocalPosition(capturedN, requireNotNull(finalState.local)) &&
                    finalState.sync.pending == null && finalState.sync.terminalFailureCode == null &&
                    finalState.sync.confirmedRevision == remote.revision)
                val remaining = deadline - SystemClock.elapsedRealtime()
                assertTrue("RG04_POS06_RETRY_DEADLINE", remaining > 0)
                withTimeout(remaining) { retry.awaitIdle() }
                record("POS06_PASS mutation=${remote.mutationId}", locatorMillis(remote), remote.revision)
            } finally {
                retryJob.cancelAndJoin()
                retryDatabase.close()
            }
        }

        fun closePlayerAndObserve() {
            instrumentation.runOnMainSync { requireNotNull(runtime).close() }
            runtime = null
            // close() can capture Stop before cancelling sync. Do not erase or manually ACK that outbox.
            val closeObservationDeadline = SystemClock.elapsedRealtime() + 5_000
            var closedObservation: DurableObservation? = null
            while (closedObservation == null && SystemClock.elapsedRealtime() < closeObservationDeadline) {
                closedObservation = database.read()
                if (closedObservation == null) Thread.sleep(25)
            }
            assertTrue("RG04_CLOSE_STABLE_OBSERVATION_DEADLINE",
                closedObservation != null && SystemClock.elapsedRealtime() <= closeObservationDeadline)
            val closed = requireNotNull(closedObservation)
            assertTrue("RG04_CLOSE_TERMINAL_FAILURE", closed.sync.terminalFailureCode == null)
            record(if (closed.sync.pending == null) "CLOSED_CONFIRMED" else "CLOSED_PENDING",
                closed.local?.let(::locatorMillis) ?: 0, closed.sync.confirmedRevision)
        }

        fun assertAppSessionUnchanged() {
            assertFalse("RG04_APP_AUDIO_SESSION_CHANGED", app.audioPlaybackRuntime.snapshot.value.hasSession)
        }
    }

    private fun awaitRestoredPlayer(player: AudioPlaybackRuntime, fixture: ReleaseAudioFixture): AudioPlaybackSnapshot {
        awaitPlayer(player) {
            it.phase in setOf(AudioPlaybackPhase.Ready, AudioPlaybackPhase.Paused) && it.durationMillis > 0
        }
        assertFixturePlayer(player, fixture)
        return player.snapshot.value
    }

    private fun prepareActivity(): Activity {
        lateinit var activity: Activity
        compose.setContent {
            val host = requireNotNull(LocalActivity.current)
            SideEffect { activity = host }
            Text("RG04")
        }
        instrumentation.runOnMainSync {
            assertEquals("RG04_COMPOSE_ACTIVITY_RESUMED", Stage.RESUMED,
                ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity))
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        return activity
    }

    private fun awaitPlayer(
        player: AudioPlaybackRuntime,
        timeoutMillis: Long = 30_000,
        predicate: (AudioPlaybackSnapshot) -> Boolean,
    ) {
        assertTrue("RG04_PLAYER_OBSERVATION_DEADLINE", timeoutMillis > 0)
        compose.waitUntil(timeoutMillis) {
            val snapshot = player.snapshot.value
            assertTrue("RG04_MEDIA3_ERROR:${snapshot.error?.code}", snapshot.phase != AudioPlaybackPhase.Error)
            predicate(snapshot)
        }
    }

    private fun assertFixturePlayer(player: AudioPlaybackRuntime, fixture: ReleaseAudioFixture) {
        val snapshot = player.snapshot.value
        val tracks = player.currentTracks()
        assertTrue("RG04_SINGLE_ONLINE_ASSET", tracks.size == 1)
        assertTrue("RG04_BOOTSTRAP_IDENTITY",
            snapshot.bookId == fixture.bookId && snapshot.resourceId == fixture.resourceId &&
                snapshot.assetId == fixture.assetId && tracks.single().assetId == fixture.assetId &&
                tracks.single().apiPath == fixture.sourceApiPath && tracks.single().mimeType == fixture.mimeType)
        assertTrue("RG04_REAL_DECODER_DURATION",
            abs(snapshot.durationMillis - fixture.expectedDurationMillis) <= 2_000)
    }
}

private data class ConfirmedPause(val engine: AudioPlaybackSnapshot, val confirmed: ReaderProgressSnapshotV5)

private data class DurableObservation(val local: ReaderPositionLocalState?, val sync: ReaderPositionDurableState)

/** Each read uses a separate production SQLite connection, never the runtime's cached state. */
private class PositionObservations(
    private val context: ReleaseAudioContext,
    private val identity: ReaderLocalProgressIdentity,
    private val target: ReaderProgressSyncTarget,
    private val port: ReaderPositionServerPort,
    private val fixture: ReleaseAudioFixture,
    private val databaseName: String = AndroidReaderV5Database.DATABASE_NAME,
) {
    var confirmationObservation = "read=not-started get=not-requested"
        private set

    fun read(): DurableObservation? = runBlocking {
        val database = AndroidReaderV5Database(context, identity, databaseName)
        try {
            val before = database.loadPositionSyncState()
            val local = database.loadPosition(identity.resourceId)
            val after = database.loadPositionSyncState()
            if (before == after) DurableObservation(local, after) else null
        } finally {
            database.close()
        }
    }

    fun get(deadline: Long): ReaderProgressSnapshotV5? = runBlocking {
        val remaining = deadline - SystemClock.elapsedRealtime()
        assertTrue("RG04_HTTP_CONFIRMATION_DEADLINE", remaining > 0)
        when (val response = withTimeout(remaining) { port.load(target, etag = null) }) {
            is ReaderPositionQueryResult.Current -> response.snapshot
            is ReaderPositionQueryResult.Failure -> throw AssertionError("RG04_PROGRESS_GET_FAILED")
            is ReaderPositionQueryResult.Unchanged -> throw AssertionError("RG04_UNEXPECTED_NOT_MODIFIED")
        }
    }

    fun awaitConfirmed(
        deadline: Long,
        eligible: (ReaderPositionLocalState, ReaderPositionDurableState) -> Boolean,
    ): ReaderProgressSnapshotV5 {
        var lastGet = "get=not-requested"
        confirmationObservation = "read=not-started $lastGet"
        while (SystemClock.elapsedRealtime() < deadline) {
            val observed = read()
            val local = observed?.local
            val pending = observed?.sync?.pending
            // Retain scalar facts from these existing reads only; no diagnostic reads or GETs.
            val localSummary = "readAt=${SystemClock.elapsedRealtime()} readStable=${observed != null} " +
                "localPosition=${local?.position?.presentation?.playback?.positionMillis} " +
                "localDuration=${local?.position?.presentation?.playback?.durationMillis} " +
                "localCapturedAt=${local?.capturedAtEpochMillis} localClientId=${local?.clientId} " +
                "confirmedRevision=${observed?.sync?.confirmedRevision} " +
                "pending=${observed?.let { it.sync.pending != null }} " +
                "pendingPosition=${pending?.position?.presentation?.playback?.positionMillis} " +
                "pendingCapturedAt=${pending?.capturedAtEpochMillis} pendingMutationId=${pending?.mutationId} " +
                "terminal=${observed?.sync?.terminalFailureCode}"
            confirmationObservation = "$localSummary $lastGet"
            assertTrue("RG04_PROGRESS_TERMINAL_FAILURE", observed?.sync?.terminalFailureCode == null)
            if (local != null && observed.sync.pending == null && observed.sync.confirmedRevision > 0 &&
                eligible(local, observed.sync)) {
                confirmationObservation = "$localSummary get=in-flight"
                val remote = get(deadline)
                lastGet = "get=${if (remote == null) "current-null" else "current"} " +
                    "getAt=${SystemClock.elapsedRealtime()} getRevision=${remote?.revision} " +
                    "getPosition=${remote?.position?.presentation?.playback?.positionMillis} " +
                    "getDuration=${remote?.position?.presentation?.playback?.durationMillis} " +
                    "getCapturedAt=${remote?.capturedAtEpochMillis} getClientId=${remote?.clientId}"
                confirmationObservation = "$localSummary $lastGet"
                val after = read()
                confirmationObservation += " getReadStable=${after == observed}"
                if (after == observed && remote != null && remote.revision == observed.sync.confirmedRevision &&
                    remote.clientId == local.clientId && remote.capturedAtEpochMillis == local.capturedAtEpochMillis &&
                    remote.position.presentation == local.position.presentation &&
                    // The server sorts opaque-object keys; the engine retains insertion order.
                    // Compare the complete JSON value without changing any Locator member.
                    Json.parseToJsonElement(remote.position.locator.canonicalJson) ==
                        Json.parseToJsonElement(local.position.locator.canonicalJson) &&
                    SystemClock.elapsedRealtime() <= deadline) {
                    assertFixtureSnapshot(remote)
                    return remote
                }
            }
            Thread.sleep(25)
        }
        throw AssertionError("RG04_CONFIRMED_DATABASE_AND_GET_DEADLINE $confirmationObservation")
    }

    fun assertFixtureSnapshot(remote: ReaderProgressSnapshotV5) {
        assertTrue("RG04_SERVER_RESOURCE_ID", remote.resourceId == fixture.resourceId)
        val locator = Json.parseToJsonElement(remote.position.locator.canonicalJson).jsonObject
        assertTrue("RG04_CANONICAL_AUDIO_LOCATOR",
            locator.getValue("href").jsonPrimitive.content == fixture.sourceApiPath &&
                locator.getValue("type").jsonPrimitive.content == fixture.mimeType)
        assertTrue("RG04_LOCATOR_PRESENTATION_AGREE",
            abs(locatorMillis(remote) - requireNotNull(remote.position.presentation.playback).positionMillis) <= 1)
    }
}

// Test observations only; production AudioProgressSession selects and restores the Locator.
private fun locatorMillis(local: ReaderPositionLocalState): Long = locatorMillis(local.position.locator.canonicalJson)
private fun locatorMillis(remote: ReaderProgressSnapshotV5): Long = locatorMillis(remote.position.locator.canonicalJson)
private fun locatorMillis(canonicalJson: String): Long =
    (Json.parseToJsonElement(canonicalJson).jsonObject.getValue("locations").jsonObject
        .getValue("time").jsonPrimitive.double * 1_000).toLong()

private fun localPosition(snapshot: ReaderProgressSnapshotV5) = ReaderPositionLocalState(
    resourceId = snapshot.resourceId,
    clientId = snapshot.clientId,
    capturedAtEpochMillis = snapshot.capturedAtEpochMillis,
    position = snapshot.position,
)

private fun sameLocalPosition(expected: ReaderPositionLocalState, actual: ReaderPositionLocalState): Boolean =
    expected.resourceId == actual.resourceId && expected.clientId == actual.clientId &&
        expected.capturedAtEpochMillis == actual.capturedAtEpochMillis &&
        expected.position.presentation == actual.position.presentation &&
        Json.parseToJsonElement(expected.position.locator.canonicalJson) ==
        Json.parseToJsonElement(actual.position.locator.canonicalJson)

private fun waitUntil(deadline: Long) {
    val remaining = deadline - SystemClock.elapsedRealtime()
    if (remaining > 0) Thread.sleep(remaining)
}

private const val POS06_DATABASE_NAME = "reader-position-v5-pos06.db"
