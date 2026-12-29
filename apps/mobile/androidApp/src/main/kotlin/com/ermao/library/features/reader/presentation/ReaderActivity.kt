@file:Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")

package com.ermao.library.features.reader.presentation

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.net.ConnectivityManager
import android.net.Network
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.Fragment
import androidx.fragment.app.commitNow
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.ermao.library.features.reader.application.ReaderScreenController
import com.ermao.library.features.reader.application.physicalTurn
import com.ermao.library.features.reader.infrastructure.AndroidReaderDeviceIdentity
import com.ermao.library.features.reader.infrastructure.AndroidReaderV5Database
import com.ermao.library.features.reader.infrastructure.AndroidReaderV5LocalStore
import com.ermao.library.features.reader.infrastructure.AndroidReaderPreferencesStore
import com.ermao.library.features.reader.infrastructure.AndroidReaderBookmarkStore
import com.ermao.library.features.reader.infrastructure.AndroidReaderPublicationStore
import com.ermao.library.features.reader.infrastructure.AndroidReaderCapabilities
import com.ermao.library.features.reader.infrastructure.AndroidReaderNavigatorSession
import com.ermao.library.features.reader.infrastructure.AndroidReaderNavigationCache
import com.ermao.library.features.reader.infrastructure.AndroidImageBook
import com.ermao.library.features.reader.infrastructure.AndroidReadiumRuntime
import com.ermao.library.features.reader.infrastructure.ReaderOpenFailure
import com.ermao.library.features.reader.infrastructure.ReadiumEpubSession
import com.ermao.library.features.reader.infrastructure.ReadiumComicSession
import com.ermao.library.features.reader.infrastructure.ReadiumPdfSession
import com.ermao.library.features.reader.infrastructure.AndroidPdfiumFeatureFlags
import com.ermao.library.shared.modules.reader.PdfRangeMemory
import com.ermao.library.features.reader.infrastructure.AndroidRemotePdfiumSessionConfiguration
import com.ermao.library.features.reader.infrastructure.ReadiumLocatorMapper
import com.ermao.library.features.reader.infrastructure.ReadiumPreferencesMapper
import com.ermao.library.features.reader.application.ReaderStartupPositionSource
import com.ermao.library.features.reader.application.selectReaderStartupPositionSource
import com.ermao.library.shared.modules.reader.LocalReaderSource
import com.ermao.library.shared.modules.reader.ReaderSource
import com.ermao.library.shared.modules.reader.RemoteByteRangeReaderSource
import com.ermao.library.shared.modules.reader.RemoteComicReaderSource
import com.ermao.library.shared.modules.reader.ComicPageServerPort
import com.ermao.library.shared.modules.reader.ReaderError
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderFormat
import com.ermao.library.shared.modules.reader.ReaderSourceFormat
import com.ermao.library.shared.modules.reader.BootstrapReaderPublication
import com.ermao.library.shared.modules.reader.LocalFirstReaderPositionStore
import com.ermao.library.shared.modules.reader.ReaderBootstrapRequest
import com.ermao.library.shared.modules.reader.ReaderBootstrapContent
import com.ermao.library.shared.modules.reader.ComicVolumeNavigation
import com.ermao.library.shared.modules.reader.ComicVolumeOpening
import com.ermao.library.shared.modules.reader.ComicReaderLocation
import com.ermao.library.shared.modules.reader.ComicVolume
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetVolumeEdge
import com.ermao.library.features.reader.application.AutoReading
import com.ermao.library.shared.modules.reader.ReaderBootstrapFailure
import com.ermao.library.shared.modules.reader.ReaderComicPage
import com.ermao.library.shared.modules.reader.ReaderPdfPage
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncPort
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncTarget
import com.ermao.library.shared.modules.reader.ReaderLocalProgressIdentity
import com.ermao.library.shared.modules.reader.ReaderPositionSyncCoordinator
import com.ermao.library.shared.modules.reader.ReaderPositionSyncingStore
import com.ermao.library.shared.modules.reader.ReaderPositionQueryPort
import com.ermao.library.shared.modules.reader.application.ReaderPositionQueryResult as PositionQueryResult
import com.ermao.library.shared.modules.reader.ReaderProgressSyncTarget
import com.ermao.library.shared.modules.reader.ReaderProgressSnapshotV5
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.modules.reader.ReaderTapZones
import com.ermao.library.shared.modules.reader.ReaderMorphology
import com.ermao.library.shared.modules.reader.ReaderPhysicalHorizontalSide
import com.ermao.library.shared.modules.reader.ReaderPageTurnDirection
import com.ermao.library.shared.modules.reader.ReaderPublicationBootstrapContent
import com.ermao.library.shared.modules.reader.ReaderPublicationBootstrapFailure
import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.shared.createAndroidReaderPositionSyncPort
import com.ermao.library.shared.createAndroidReaderBookmarkSyncPort
import com.ermao.library.shared.createAndroidReaderBootstrapGateway
import com.ermao.library.shared.createAndroidPdfRangeServerPort
import com.ermao.library.shared.createAndroidPdfTextPort
import com.ermao.library.shared.modules.reader.ReaderPdfTextPort
import com.ermao.library.shared.createAndroidComicPageServerPort
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.downloads.toDownloadNamespace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import com.ermao.library.features.reader.application.ComicPageActions
import com.ermao.library.features.reader.application.ComicOriginal
import com.ermao.library.shared.modules.workmanagement.BookManagementContext
import com.ermao.library.shared.modules.workmanagement.CoverUpload
import com.ermao.library.shared.modules.workmanagement.domain.WorkManagementResult
import com.ermao.library.shared.modules.reader.ComicTapZones
import com.ermao.library.shared.modules.reader.ReaderComicDirection
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.logging.Level
import java.util.logging.Logger
import java.io.File

enum class ReaderLaunchMode { Read, Listen }

class ReaderActivity : AppCompatActivity() {
    private var listenRequested = false
    private var volumes by mutableStateOf<ReaderVolumes?>(null)
    private var previousVolume: android.os.ResultReceiver? = null
    private var switchingVolume = false
    private var controller by mutableStateOf<ReaderScreenController?>(null)
    private var comicBookTitle = ""
    private var comicResource: Pair<String, String>? = null
    private var comicVolumes by mutableStateOf<ComicVolumeNavigation?>(null)
    private var coverTask: Job? = null
    private var nextCover: ComicVolumeOpening? = null
    // An in-process handoff keeps compressed bytes out of the Intent parcel and survives a normal activity change.
    private class PreparedCover(val value: ComicVolumeOpening) : android.os.Binder()
    private var opening by mutableStateOf(true)
    private var openError by mutableStateOf<ReaderError?>(null)
    private var comicPassword: String? = null
    private var layoutFactory: (suspend (AndroidReaderNavigatorSession) -> AndroidReaderNavigatorSession?)? = null
    private var layoutNotice by mutableStateOf<Int?>(null)
    private var readerTitle by mutableStateOf("")
    private var controlsVisible by mutableStateOf(false)
    private var searchRequested by mutableStateOf(false)
    private var readerPanelVisible = false
    private var readerSelectionMode: android.view.ActionMode? = null

    private var session: AndroidReaderNavigatorSession? = null
    private val navigatorAttachment =
        ReaderNavigatorAttachmentState<AndroidReaderNavigatorSession, Fragment>()
    private var closing = false
    private var openJob: Job? = null
    private var launchNamespace: com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace? = null
    private var accountObservation: com.ermao.library.shared.modules.auth.Observation? = null
    private val navigationCache by lazy { AndroidReaderNavigationCache(applicationContext) }
    private var syncingProgressStore: ReaderPositionSyncingStore? = null
    private var progressCoordinator: ReaderPositionSyncCoordinator? = null
    private var progressQueryPort: ReaderPositionQueryPort? = null
    private var progressSyncTarget: ReaderProgressSyncTarget? = null
    private var progressClientId: String? = null
    private var progressEtag: String? = null
    private val progressRecoveryMutex = Mutex()
    private var networkAvailable by mutableStateOf(false)
    private var networkCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networkAvailable = true
            lifecycleScope.launch {
                session?.comfort?.publishDevice()
                session?.textTools?.synchronize()
                recoverPendingProgressAndCheckRemote()
            }
        }

        override fun onLost(network: Network) {
            networkAvailable = getSystemService(ConnectivityManager::class.java).activeNetwork != null
        }
    }

    internal val controllerForTesting: ReaderScreenController?
        get() = controller
    internal val controlsVisibleForTesting: Boolean
        get() = controlsVisible

    override fun onCreate(savedInstanceState: Bundle?) {
        // Sessions restore their exact locator; SDK navigator fragments must not be restored.
        super.onCreate(null)
        previousVolume = androidx.core.content.IntentCompat.getParcelableExtra(
            intent, EXTRA_PREVIOUS_VOLUME, android.os.ResultReceiver::class.java,
        )
        if (previousVolume != null && intent.getBooleanExtra(EXTRA_CONTINUOUS_VOLUME, false)) {
            // Keep the old activity's last frame until the destination has
            // content. A required download still owns its normal cancel UI.
            val view = window.decorView
            view.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (previousVolume != null && downloadTransition == null && !closing) return false
                    view.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            })
        }
        listenRequested = savedInstanceState == null &&
            intent.getStringExtra(EXTRA_MODE) == ReaderLaunchMode.Listen.name
        // Reader return intents (including MediaSession) never carry an autoplay request.
        intent.removeExtra(EXTRA_MODE)
        enableEdgeToEdge()
        val runtime = (application as ErmaoLibraryApplication).mobileRuntime
        accountObservation = runtime.observeSession {
            runOnUiThread { if (launchNamespace != null && !isLaunchCurrent()) closeReader() }
        }
        networkAvailable = getSystemService(ConnectivityManager::class.java).activeNetwork != null

        val source = runCatching { intent.readerSourceOrNull() }.getOrNull()
        val managedRequest = runCatching { intent.managedDownloadRequestOrNull() }.getOrNull()
        val serverRequest = runCatching { intent.serverReaderRequestOrNull() }.getOrNull()
        fun openLocalReader() {
            openJob = lifecycleScope.launch {
                try {
                    if (source != null) {
                        readerTitle = source.displayTitle
                        val localSession = createSession(
                            source,
                            createLocalOnlyProgressStore(source),
                            preferencesStore = if (source.sourceFormat?.isComic == true ||
                                source.sourceFormat?.supportsImageBook == true || source.sourceFormat == ReaderSourceFormat.Pdf
                            ) AndroidReaderPreferencesStore(
                                applicationContext, LOCAL_READER_SERVER, LOCAL_READER_USER,
                            ) else null,
                            startupPositionSource = ReaderStartupPositionSource.LocalOnly,
                            comicPages = intent.comicPagesOrEmpty(),
                            pdfPages = intent.pdfPagesOrEmpty(),
                            pageCount = intent.getIntExtra(EXTRA_PAGE_COUNT, -1).takeIf { it > 0 },
                            bookmarkStore = AndroidReaderBookmarkStore(
                                applicationContext,
                                ReaderSyncNamespace(LOCAL_READER_SERVER, LOCAL_READER_USER, 0),
                                source.resourceId,
                            ),
                        )
                        session = localSession
                        prepareSession(localSession)
                    } else {
                        openManagedDownload(checkNotNull(managedRequest))
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: ReaderOpenFailure) {
                    LOGGER.log(Level.WARNING, "reader_local_launch_failed", failure)
                    showOpenError(failure.readerError)
                } catch (failure: Exception) {
                    LOGGER.log(Level.WARNING, "reader_local_launch_failed", failure)
                    showOpenError(ReaderErrorCode.ReaderEngineError)
                }
            }
        }
        if (source != null || managedRequest != null) {
            openLocalReader()
        } else if (serverRequest != null) {
            openJob = lifecycleScope.launch {
                try {
                    openServerReader(serverRequest)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: ReaderOpenFailure) {
                    showOpenError(failure.readerError.code)
                } catch (failure: Exception) {
                    LOGGER.log(Level.WARNING, "reader_online_launch_failed", failure)
                    showOpenError(ReaderErrorCode.ReaderEngineError)
                }
            }
        } else {
            opening = false
            openError = ReaderError(ReaderErrorCode.ResourceMissing)
            readerTitle = getString(com.ermao.library.R.string.app_name)
        }

        onBackPressedDispatcher.addCallback(this) {
            val selection = readerSelectionMode
            if (selection != null) selection.finish() else closeReader()
        }
        setContent {
            val transition = downloadTransition
            val downloads = launchDownloads
            if (openError?.code == ReaderErrorCode.ComicArchiveEncrypted) {
                ComicPasswordDialog(
                    invalid = comicPassword != null,
                    onDismiss = ::closeReader,
                    unlock = { password ->
                        comicPassword = password
                        if (serverRequest != null) {
                            retryServerReader(serverRequest)
                        } else {
                            opening = true
                            openError = null
                            session?.release()
                            session = null
                            openLocalReader()
                        }
                    },
                )
            } else if (transition != null && downloads != null) {
                val records by downloads.recordsByResource.collectAsState()
                val failures by downloads.failureByResource.collectAsState()
                ReaderDownloadTransition(
                    descriptor = transition.descriptor,
                    record = records[transition.descriptor.identity.resourceId],
                    failureCode = failures[transition.descriptor.identity.resourceId],
                    preparing = preparingDownloadedFile,
                    application = application as ErmaoLibraryApplication,
                    context = downloads.requestContext,
                    onCancel = ::closeReader,
                    onRetry = { retryRequiredDownload(transition.descriptor) },
                )
            } else {
            ReaderScreen(
                title = readerTitle,
                volumes = volumes,
                searchRequested = searchRequested,
                searchHandled = { searchRequested = false },
                initialNoteId = intent.getStringExtra(EXTRA_NOTE_ID),
                onNoteHandled = { intent.removeExtra(EXTRA_NOTE_ID) },
                controller = controller,
                comicVolumes = comicVolumes,
                onComicVolume = { selectComicVolume(it) },
                onChangeLayout = if (controller != null && layoutFactory != null) ::switchImageBookLayout else null,
                layoutNotice = layoutNotice,
                onComicDownloads = ::downloadComicVolumes,
                onComicCover = comicResource?.let { ::setComicCover },
                loadComicPreview = { index -> session?.comicPreview(index) },
                opening = opening,
                openError = openError,
                controlsVisible = controlsVisible,
                onControlsVisibleChange = { controlsVisible = it },
                onPanelVisibilityChange = { readerPanelVisible = it },
                onClose = ::closeReader,
                onReadFromStart = if (openError?.code == ReaderErrorCode.LocationRestoreFailed && session is ReadiumPdfSession) {
                    {
                        intent.removeExtra("reader.initialTarget")
                        intent.putExtra(EXTRA_PDF_START, true)
                        recreate()
                    }
                } else null,
                onRetryOpen = when {
                    managedRequest != null -> { { recreate() } }
                    serverRequest != null -> { { retryServerReader(serverRequest) } }
                    source?.sourceFormat == ReaderSourceFormat.Pdf -> { { recreate() } }
                    else -> null
                },
                onNavigatorContainerReady = {
                    navigatorAttachment.markContainerReady()
                    attachNavigatorIfReady()
                },
            )
            }
        }
    }

    override fun onResumeFragments() {
        super.onResumeFragments()
        attachNavigatorIfReady()
        lifecycleScope.launch { recoverPendingProgressAndCheckRemote() }
    }

    override fun onStart() {
        super.onStart()
        val connectivity = getSystemService(ConnectivityManager::class.java)
        runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }
            .onSuccess { networkCallbackRegistered = true }
    }

    override fun onActionModeStarted(mode: android.view.ActionMode) {
        super.onActionModeStarted(mode)
        controller?.comfort?.pause()
        readerSelectionMode = mode
    }

    override fun onActionModeFinished(mode: android.view.ActionMode) {
        super.onActionModeFinished(mode)
        if (readerSelectionMode == mode) readerSelectionMode = null
    }

    override fun onPause() {
        (controller as? ComicPageActions)?.automatic?.pause()
        controller?.pdfAutomatic?.pause()
        if (controller?.morphology == ReaderMorphology.Pdf) controller?.stopTts()
        super.onPause()
    }

    private val edgeLight by lazy { EdgeLightGesture(this) }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val reader = controller
        val inputs = reader?.inputs
        if (inputs != null && edgeLight.handle(
                event, window.decorView.height, inputs, { reader.pauseForInput() },
                !readerPanelVisible && !controlsVisible && readerSelectionMode == null && reader.preferences.value.epub.comfort.edgeLight,
                { screenLight(this) }, { super.dispatchTouchEvent(it) },
            )) return true
        (reader as? ReadiumEpubSession)?.observeVolumeSwipe(
            event, volumes != null && !readerPanelVisible && !controlsVisible && readerSelectionMode == null,
            resources.displayMetrics.density,
        )
        return super.dispatchTouchEvent(event)
    }

    private fun ReaderScreenController.pauseForInput() {
        comfort?.pause()
        pdfAutomatic?.pause()
        (this as? ComicPageActions)?.automatic?.pause()
    }

    private fun shortcut(name: String): Boolean {
        val reader = controller ?: return false
        val inputs = reader.inputs ?: return false
        val action = reader.preferences.value.epub.comfort.keys[name] ?: return false
        if (action != "auto") reader.pauseForInput()
        inputs.action(action)
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!readerPanelVisible && readerSelectionMode == null && controller?.inputs != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_SCROLL -> {
                    val value = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                    if (value != 0f && shortcut(if (value > 0) "wheelUp" else "wheelDown")) return true
                    controller?.pauseForInput()
                }
                MotionEvent.ACTION_BUTTON_PRESS -> when (event.actionButton) {
                    MotionEvent.BUTTON_BACK -> if (shortcut("mouseBack")) return true
                    MotionEvent.BUTTON_FORWARD -> if (shortcut("mouseForward")) return true
                }
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (readerPanelVisible || readerSelectionMode != null || currentFocus?.onCheckIsTextEditor() == true) {
            return super.dispatchKeyEvent(event)
        }
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) {
            return super.dispatchKeyEvent(event)
        }
        val reader = controller ?: return super.dispatchKeyEvent(event)
        if (shortcut(readerShortcut(event))) return true
        reader.comfort?.pause()
        val interaction = reader.preferences.value.interaction
        val comic = reader as? ComicPageActions
        comic?.automatic?.pause()
        reader.pdfAutomatic?.pause()
        val handled = when (event.keyCode) {
            KeyEvent.KEYCODE_F -> if ((event.isCtrlPressed || event.isMetaPressed) && reader.textTools != null) {
                searchRequested = true
                true
            } else false
            KeyEvent.KEYCODE_G -> if (comic != null && !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed) {
                comic.openPageTools(jump = true)
                true
            } else false
            KeyEvent.KEYCODE_DPAD_UP -> comic != null && interaction.keyboardPageTurn && reader.goPrevious()
            KeyEvent.KEYCODE_DPAD_DOWN -> comic != null && interaction.keyboardPageTurn && reader.goNext()
            KeyEvent.KEYCODE_ESCAPE -> {
                if (comic?.guide?.value != null) {
                    comic.setGuided(false)
                    controlsVisible = false
                } else if (!controlsVisible) controlsVisible = true
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> interaction.keyboardPageTurn &&
                routePhysicalHorizontalTurn(reader, ReaderPhysicalHorizontalSide.Left)
            KeyEvent.KEYCODE_DPAD_RIGHT -> interaction.keyboardPageTurn &&
                routePhysicalHorizontalTurn(reader, ReaderPhysicalHorizontalSide.Right)
            KeyEvent.KEYCODE_PAGE_UP -> interaction.keyboardPageTurn && reader.goPrevious()
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE -> interaction.keyboardPageTurn && reader.goNext()
            KeyEvent.KEYCODE_VOLUME_UP -> interaction.volumeKeyPageTurn && reader.goPrevious()
            KeyEvent.KEYCODE_VOLUME_DOWN -> interaction.volumeKeyPageTurn && reader.goNext()
            else -> false
        }
        if (handled && reader.morphology == ReaderMorphology.Pdf) reader.stopTts()
        return if (handled) true else super.dispatchKeyEvent(event)
    }

    private fun routeFixedTap(x: Float, y: Float) {
        if (readerPanelVisible || readerSelectionMode != null) return
        val reader = controller ?: return
        if ((reader as? ComicPageActions)?.guide?.value == null) {
            val zone = com.ermao.library.shared.modules.reader.ReaderComfortPolicy.zone(x.toDouble(), y.toDouble())
            val action = reader.preferences.value.epub.comfort.zones.getOrNull(zone)
            if (action != null) {
                reader.inputs?.action(action)
                return
            }
        }
        if (reader is ComicPageActions) routeComicTap(x, y) else routeReaderTap(x)
    }

    private fun routeComicTap(x: Float, y: Float) {
        if (readerPanelVisible || readerSelectionMode != null) return
        val reader = controller ?: return
        val prefs = reader.preferences.value
        when (ComicTapZones.action(
            x.toDouble(), y.toDouble(), prefs.comic.tapLayout.wireValue, prefs.interaction.tapZones.wireValue,
            prefs.comic.direction == ReaderComicDirection.RightToLeft,
            (reader as? ComicPageActions)?.guide?.value == null &&
                prefs.comic.verticalPaging && prefs.comic.flow == ReaderReadingMode.Paged,
        )) {
            "next" -> reader.goNext()
            "previous" -> reader.goPrevious()
            else -> controlsVisible = true
        }
    }

    private fun routeReaderTap(horizontalFraction: Float) {
        if (readerPanelVisible || readerSelectionMode != null) return
        val reader = controller ?: return
        reader.comfort?.pause()
        when (reader.preferences.value.interaction.tapZones) {
            ReaderTapZones.Disabled -> controlsVisible = true
            ReaderTapZones.Standard -> when {
                horizontalFraction < 0.33f -> routePhysicalHorizontalTurn(reader, ReaderPhysicalHorizontalSide.Left)
                horizontalFraction > 0.67f -> routePhysicalHorizontalTurn(reader, ReaderPhysicalHorizontalSide.Right)
                else -> controlsVisible = true
            }
            ReaderTapZones.Reversed -> when {
                horizontalFraction < 0.33f -> routePhysicalHorizontalTurn(reader, ReaderPhysicalHorizontalSide.Left, reversed = true)
                horizontalFraction > 0.67f -> routePhysicalHorizontalTurn(reader, ReaderPhysicalHorizontalSide.Right, reversed = true)
                else -> controlsVisible = true
            }
        }
    }

    private fun routePhysicalHorizontalTurn(
        reader: ReaderScreenController,
        side: ReaderPhysicalHorizontalSide,
        reversed: Boolean = false,
    ): Boolean {
        val effectiveSide = if (!reversed) side else when (side) {
            ReaderPhysicalHorizontalSide.Left -> ReaderPhysicalHorizontalSide.Right
            ReaderPhysicalHorizontalSide.Right -> ReaderPhysicalHorizontalSide.Left
        }
        return when (reader.physicalTurn(effectiveSide)) {
            ReaderPageTurnDirection.Previous -> reader.goPrevious()
            ReaderPageTurnDirection.Next -> reader.goNext()
        }
    }

    override fun onStop() {
        controller?.comfort?.pause()
        if (!switchingVolume) nextCover = null
        if (networkCallbackRegistered) {
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
        if (!closing && previousVolume == null && !isChangingConfigurations) session?.let { readerSession ->
            lifecycleScope.launch {
                runCatching { readerSession.flush() }
                runCatching { retryPendingUploadWithinLifecycleBudget() }
            }
        }
        super.onStop()
    }

    private suspend fun checkRemoteProgress() {
        val query = progressQueryPort ?: return
        val target = progressSyncTarget ?: return
        val coordinator = progressCoordinator ?: return
        val clientId = progressClientId ?: return
        when (val result = query.load(target, progressEtag)) {
            is PositionQueryResult.Current -> {
                progressEtag = result.etag ?: progressEtag
                val snapshot = result.snapshot ?: return
                coordinator.observeRemotePosition(snapshot, clientId)
            }
            is PositionQueryResult.Unchanged -> progressEtag = result.etag ?: progressEtag
            is PositionQueryResult.Failure -> Unit
        }
    }

    private suspend fun recoverPendingProgressAndCheckRemote() {
        session?.refreshBookmarks()
        progressRecoveryMutex.withLock {
            runCatching { syncingProgressStore?.retryPendingUpload() }
            runCatching { syncingProgressStore?.awaitPendingUpload() }
            runCatching { checkRemoteProgress() }
        }
    }

    override fun onDestroy() {
        comicPassword = null
        accountObservation?.cancel()
        if (isChangingConfigurations) downloadObservation?.cancel() else cancelLaunchDownload()
        openJob?.cancel()
        val playback = (application as ErmaoLibraryApplication).readerPlayback
        val coordinator = progressCoordinator
        if (coordinator != null && playback.current.value?.coordinator !== coordinator &&
            playback.candidate?.coordinator !== coordinator) {
            playback.scope.launch { coordinator.cancelWorker() }
        }
        session?.release()
        session = null
        super.onDestroy()
    }

    private var launchDownloads: com.ermao.library.features.downloads.AccountDownloads? = null
    private var launchCoordinator: com.ermao.library.shared.modules.reader.ReaderLaunchCoordinator? = null
    private var launchRequest: ServerReaderRequest? = null
    private var downloadTransition by mutableStateOf<com.ermao.library.shared.modules.reader.ReaderLaunchDownload?>(null)
    private var preparingDownloadedFile by mutableStateOf(false)
    private var ownsLaunchDownload = false
    private var downloadObservation: kotlinx.coroutines.Job? = null
    private var managedArtifactRebuildAttempted = false

    private fun isLaunchCurrent(): Boolean {
        if (closing) return false
        val expected = launchNamespace ?: return true
        val current = (application as ErmaoLibraryApplication).mobileRuntime.currentSession as? AppSession.Authenticated
        return current?.identity?.namespace == expected
    }

    private fun cancelLaunchDownload() {
        downloadObservation?.cancel()
        if (ownsLaunchDownload) launchRequest?.resourceId?.let { launchDownloads?.cancelReaderDownload(it) }
        ownsLaunchDownload = false
    }

    private fun startRequiredDownload(
        decision: com.ermao.library.shared.modules.reader.ReaderLaunchDownload,
        request: ServerReaderRequest,
    ) {
        if (closing || downloadTransition != null) return
        val downloads = launchDownloads ?: return
        val coordinator = launchCoordinator ?: return
        val descriptor = decision.descriptor
        navigatorAttachment.markContainerUnavailable()
        downloadTransition = decision
        ownsLaunchDownload = downloads.requestReaderDownload(request.resourceId, descriptor)
        downloadObservation = lifecycleScope.launch {
            val completed = downloads.recordsByResource
                .map { coordinator.complete(descriptor) }
                .first { it is com.ermao.library.shared.modules.reader.ReaderLaunchLocal }
                as com.ermao.library.shared.modules.reader.ReaderLaunchLocal
            val active = (application as ErmaoLibraryApplication).mobileRuntime.currentSession as? AppSession.Authenticated
            if (closing || active?.identity?.namespace?.let {
                    it.serverIdentity == downloads.requestContext.namespace.serverIdentity &&
                        it.userId == downloads.requestContext.namespace.userId &&
                        it.authorizationVersion == downloads.requestContext.namespace.authorizationVersion
                } != true) return@launch
            ownsLaunchDownload = false
            preparingDownloadedFile = true
            try {
                openLaunchArtifact(completed.artifact, request)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: ReaderOpenFailure) {
                showOpenError(failure.readerError.code)
            } catch (failure: Exception) {
                LOGGER.log(Level.WARNING, "reader_downloaded_open_failed", failure)
                showOpenError(ReaderErrorCode.ReaderEngineError)
            } finally {
                if (downloadTransition == decision) downloadTransition = null
                preparingDownloadedFile = false
            }
        }
    }

    private fun retryRequiredDownload(descriptor: com.ermao.library.shared.modules.downloads.DownloadDescriptor) {
        val downloads = launchDownloads ?: return
        ownsLaunchDownload = downloads.requestReaderDownload(descriptor.identity.resourceId, descriptor)
    }

    private suspend fun openLaunchArtifact(
        artifact: com.ermao.library.shared.modules.downloads.CompletedDownloadArtifact,
        request: ServerReaderRequest,
    ) {
        val descriptor = artifact.descriptor
        openManagedDownload(ManagedDownloadReaderRequest(
            request.profileId, descriptor.identity.bookId, request.resourceId, descriptor.identity.assetId,
            descriptor.resourceTitle, artifact.localReference, descriptor.format, request.initialTarget,
        ))
    }

    private suspend fun openServerReader(
        request: ServerReaderRequest,
    ) {
        val runtime = (application as ErmaoLibraryApplication).mobileRuntime
        if (runtime.currentSession !is AppSession.Authenticated) runtime.start()
        val authenticated = runtime.currentSession as? AppSession.Authenticated
        if (authenticated == null || authenticated.profile.id != request.profileId) {
            showOpenError(ReaderErrorCode.ResourceMissing)
            return
        }
        launchRequest = request
        launchNamespace = authenticated.identity.namespace
        val downloads = (application as ErmaoLibraryApplication).accountDownloads(authenticated)
        launchDownloads = downloads
        val coordinator = downloads.readerLaunchCoordinator()
        launchCoordinator = coordinator
        val streamDescriptor = when (val launch = coordinator.prepare(downloads.requestContext, request.resourceId)) {
            is com.ermao.library.shared.modules.reader.ReaderLaunchLocal -> {
                openLaunchArtifact(launch.artifact, request)
                return
            }
            is com.ermao.library.shared.modules.reader.ReaderLaunchUnavailable -> {
                showOpenError(launch.code, launch.safetyFailure)
                return
            }
            is com.ermao.library.shared.modules.reader.ReaderLaunchStream -> launch.descriptor
            is com.ermao.library.shared.modules.reader.ReaderLaunchDownload -> {
                startRequiredDownload(launch, request)
                return
            }
        }
        val privateNamespace = authenticated.identity.namespace
        val namespace = ReaderSyncNamespace(
            privateNamespace.serverIdentity,
            privateNamespace.userId,
            privateNamespace.authorizationVersion,
        )
        val preferencesStore = AndroidReaderPreferencesStore(
            applicationContext,
            namespace.serverIdentity,
            namespace.userId,
            getSharedPreferences("reader-speech", MODE_PRIVATE),
        )
        val prepared = (intent.getBundleExtra(EXTRA_VOLUME_COVER)?.getBinder("cover") as? PreparedCover)?.value
        intent.removeExtra(EXTRA_VOLUME_COVER)
        val serverGateway = createAndroidReaderBootstrapGateway(applicationContext)
        val bootstrapper = BootstrapReaderPublication(bootstrapGateway = prepared?.bootstrapGateway(serverGateway) ?: serverGateway)
        when (val result = bootstrapper.execute(
            ReaderBootstrapRequest(
                authenticated.profile, namespace, request.resourceId,
                comicPassword?.let { com.ermao.library.shared.modules.reader.ComicArchivePassword(it) },
            ),
        )) {
            is ReaderPublicationBootstrapFailure -> {
                LOGGER.log(
                    Level.SEVERE,
                    "reader_error platform=android format=unknown entry=work_detail stage=bootstrap " +
                        "code=${result.failureCode}",
                )
                showOpenError(result.readerErrorCode)
            }
            is ReaderPublicationBootstrapContent -> {
                result.source.assetId?.let { assetId ->
                    AndroidReaderPublicationStore(applicationContext, namespace)
                        .removeAutomaticReplica(request.resourceId, assetId)
                }
                navigationCache.save(
                    namespace,
                    request.resourceId,
                    result.bootstrap,
                )
                val source = result.source
                if (source !is LocalReaderSource &&
                    source !is RemoteByteRangeReaderSource &&
                    source !is RemoteComicReaderSource
                ) {
                    showOpenError(ReaderErrorCode.UnsupportedFormat)
                    return
                }
                if (result.bootstrap.resource.sourceFormat.isComic) {
                    comicBookTitle = result.bootstrap.book.title
                    comicResource = result.bootstrap.book.bookId to request.resourceId
                    val downloadNamespace = downloads.requestContext.namespace
                    comicVolumes = ComicVolumeNavigation(
                        downloadNamespace, result.bootstrap.resource.bookId, request.resourceId,
                        result.bootstrap.availableResources,
                        (application as ErmaoLibraryApplication).sharedDownloadCatalog.listArtifacts(downloadNamespace),
                    ).withCatalog(namespace)
                }
                var sessionProgressStore: ReaderPositionSyncingStore = NonBlockingReaderPositionStore
                var startupRemoteSnapshot = result.bootstrap.remoteSnapshot
                var startupPositionSource = selectReaderStartupPositionSource(
                    hasExplicitTarget = request.initialTarget != null,
                    hasLocalPending = false,
                    hasServerSnapshot = result.bootstrap.remoteSnapshot != null,
                    localOnlySource = false,
                )
                var sessionCoordinator: ReaderPositionSyncCoordinator? = null
                try {
                    val clientId = AndroidReaderDeviceIdentity(applicationContext).stableDeviceId()
                    val database = (application as ErmaoLibraryApplication).readerPositions.forIdentity(
                        ReaderLocalProgressIdentity(
                            namespace = namespace,
                            clientId = clientId,
                            bookId = result.bootstrap.target.bookId,
                            resourceId = source.resourceId,
                        ),
                    )
                    val progressServer = createAndroidReaderPositionSyncPort(
                        applicationContext,
                        authenticated.profile,
                    )
                    val coordinator = positionCoordinator(namespace, source.resourceId, database, progressServer)
                    val syncingStore = LocalFirstReaderPositionStore(
                        database,
                        result.bootstrap.target,
                        coordinator,
                    )
                    val durableState = database.loadPositionSyncState()
                    progressCoordinator = coordinator
                    sessionCoordinator = coordinator
                    coordinator.beginSession(result.bootstrap.remoteSnapshot)
                    progressQueryPort = progressServer
                    progressSyncTarget = result.bootstrap.target
                    progressClientId = clientId
                    progressEtag = result.bootstrap.remoteSnapshot?.revision?.let(::readerProgressEtag)
                        ?: readerProgressEtag(0)
                    if (durableState.pending != null) {
                        // A pending v5 mutation is the local restore owner. Keep
                        // its exact body and let the single coordinator retry it.
                        if (request.initialTarget == null) {
                            startupPositionSource = ReaderStartupPositionSource.LocalPending
                            startupRemoteSnapshot = null
                        }
                        coordinator.retryPending(result.bootstrap.target)
                    }
                    syncingProgressStore = syncingStore
                    sessionProgressStore = syncingStore
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    LOGGER.log(Level.WARNING, "reader_progress_startup_ignored", failure)
                    clearProgressRuntime()
                }
                readerTitle = source.displayTitle
                session = createSession(
                    source,
                    sessionProgressStore,
                    startupRemoteSnapshot,
                    sessionCoordinator,
                    preferencesStore,
                    AndroidReaderBookmarkStore(
                        applicationContext,
                        namespace,
                        source.resourceId,
                    ),
                    createAndroidReaderBookmarkSyncPort(applicationContext, authenticated.profile),
                    ReaderBookmarkSyncTarget(
                        namespace.serverIdentity,
                        source.resourceId,
                    ),
                    namespaceKey = namespace.presentationKey(),
                    initialTarget = request.initialTarget,
                    startupPositionSource = startupPositionSource,
                    comicPages = result.bootstrap.comicPages,
                    comicAccess = result.bootstrap.comicAccess,
                    pdfPages = result.bootstrap.pdfPages,
                    pdfText = if (source.sourceFormat == ReaderSourceFormat.Pdf)
                        createAndroidPdfTextPort(applicationContext, authenticated.profile) else null,
                    descriptor = streamDescriptor,
                    pageCount = result.bootstrap.pageCount,
                    namespace = namespace,
                    comicPageServer = (source as? RemoteComicReaderSource)?.let {
                        val server = createAndroidComicPageServerPort(applicationContext, authenticated.profile)
                        prepared?.pageServer(server) ?: server
                    },
                    remotePdfium = (source as? RemoteByteRangeReaderSource)?.let {
                        val rangeCache = PdfRangeMemory()
                        rangeCache.activateNamespace(it.namespace)
                        AndroidRemotePdfiumSessionConfiguration(
                            cache = rangeCache,
                            server = createAndroidPdfRangeServerPort(applicationContext, authenticated.profile),
                            materializeOriginal = {
                                materializePdfOriginal(downloads, coordinator, streamDescriptor)
                            },
                        )
                    },
                )
                prepareSession(checkNotNull(session))
            }
        }
    }

    private suspend fun materializePdfOriginal(
        downloads: com.ermao.library.features.downloads.AccountDownloads,
        coordinator: com.ermao.library.shared.modules.reader.ReaderLaunchCoordinator,
        descriptor: com.ermao.library.shared.modules.downloads.DownloadDescriptor,
    ): File {
        val resourceId = descriptor.identity.resourceId
        try {
            val existing = coordinator.complete(descriptor)
            val local = if (existing is com.ermao.library.shared.modules.reader.ReaderLaunchLocal) {
                LOGGER.info(
                    "event=pdf_materialization_reused platform=android resource=$resourceId " +
                        "bytes=${descriptor.totalBytes} result=success",
                )
                existing
            } else {
                LOGGER.info(
                    "event=pdf_materialization_started platform=android resource=$resourceId " +
                        "bytes=${descriptor.totalBytes}",
                )
                withContext(Dispatchers.Main.immediate) {
                    downloads.requestDownload(resourceId, descriptor)
                }
                combine(downloads.recordsByResource, downloads.failureByResource) { _, failures ->
                    failures[resourceId]?.let { failureCode ->
                        LOGGER.warning(
                            "event=pdf_materialization_failed platform=android resource=$resourceId " +
                                "bytes=${descriptor.totalBytes} result=$failureCode",
                        )
                        throw ReaderOpenFailure(
                            ReaderError(
                                com.ermao.library.shared.modules.reader.readerErrorCodeForFailure(
                                    failureCode,
                                    false,
                                ),
                            ),
                        )
                    }
                    coordinator.complete(descriptor)
                }.first { it is com.ermao.library.shared.modules.reader.ReaderLaunchLocal }
                    as com.ermao.library.shared.modules.reader.ReaderLaunchLocal
            }
            if (!withContext(Dispatchers.Main.immediate) { isLaunchCurrent() }) {
                throw kotlinx.coroutines.CancellationException("Reader namespace changed")
            }
            val file = (application as ErmaoLibraryApplication).downloadFiles
                .resolveLocalReference(local.artifact.localReference)
            if (file == null || !file.isFile || file.length() != descriptor.totalBytes) {
                LOGGER.warning(
                    "event=pdf_materialization_failed platform=android resource=$resourceId " +
                        "bytes=${descriptor.totalBytes} result=DOWNLOAD_LOCAL_FILE_INVALID",
                )
                throw ReaderOpenFailure(ReaderError(ReaderErrorCode.ResourceMissing))
            }
            LOGGER.info(
                "event=pdf_materialization_completed platform=android resource=$resourceId " +
                    "bytes=${descriptor.totalBytes} result=success",
            )
            return file
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            LOGGER.info(
                "event=pdf_materialization_cancelled platform=android resource=$resourceId " +
                    "bytes=${descriptor.totalBytes} result=cancelled",
            )
            throw cancelled
        } catch (error: Exception) {
            LOGGER.warning(
                "event=pdf_materialization_failed platform=android resource=$resourceId " +
                    "bytes=${descriptor.totalBytes} result=terminal_failure",
            )
            throw error
        }
    }

    private suspend fun openManagedDownload(request: ManagedDownloadReaderRequest) {
        val application = application as ErmaoLibraryApplication
        val runtime = application.mobileRuntime
        if (runtime.currentSession !is AppSession.Authenticated) {
            runtime.start()
        }
        val activeSession = when (val current = runtime.currentSession) {
            is AppSession.Authenticated -> ActiveReaderSession(current.profile, current.identity, current)
            else -> null
        }
        if (activeSession == null || activeSession.profile.id != request.profileId) {
            showOpenError(ReaderErrorCode.ResourceMissing)
            return
        }
        val privateIdentity = activeSession.identity.namespace
        launchNamespace = privateIdentity
        val artifacts = application.sharedDownloadCatalog.listArtifacts(
            com.ermao.library.shared.modules.downloads.DownloadNamespace(privateIdentity.serverIdentity,
                privateIdentity.userId, privateIdentity.authorizationVersion),
        )
        val artifact = artifacts.firstOrNull { it.identity.resourceId == request.resourceId && it.identity.assetId == request.assetId &&
            it.localReference == request.localReference }
        if (artifact == null) {
            if (!rebuildMissingManagedArtifact(request)) showOpenError(ReaderErrorCode.ResourceMissing)
            return
        }
        com.ermao.library.shared.modules.reader.ReaderAdmission.localFailure(request.sourceFormat, artifact.verifiedBytes)?.let {
            showOpenError(
                it,
                com.ermao.library.shared.modules.reader.ReaderAdmission.localSafetyFailure(
                    request.sourceFormat,
                    artifact.verifiedBytes,
                ),
            )
            return
        }
        val readerNamespace = activeSession.identity.namespace
        val preferencesStore = AndroidReaderPreferencesStore(
            applicationContext,
            readerNamespace.serverIdentity,
            readerNamespace.userId,
            getSharedPreferences("reader-speech", MODE_PRIVATE),
        )
        val localFile = application.downloadFiles.resolveLocalReference(request.localReference)
        val exactSourceFormat = ReaderSourceFormat.fromWireValue(request.sourceFormat)
        if (exactSourceFormat == null) {
            showOpenError(ReaderErrorCode.UnsupportedFormat)
            return
        }
        val isOriginalPageSet = exactSourceFormat == ReaderSourceFormat.ImageDir
        if (localFile == null || (isOriginalPageSet && !localFile.isDirectory) || (!isOriginalPageSet && !localFile.isFile)) {
            if (!rebuildMissingManagedArtifact(request)) showOpenError(ReaderErrorCode.ResourceMissing)
            return
        }
        val source = LocalReaderSource(
            resourceId = request.resourceId, displayTitle = request.displayTitle,
            format = exactSourceFormat.readerFormat, bookId = request.bookId,
            assetId = request.assetId, sourceFormat = exactSourceFormat,
        )
        val cachedNavigation = navigationCache.load(
            ReaderSyncNamespace(
                readerNamespace.serverIdentity,
                readerNamespace.userId,
                readerNamespace.authorizationVersion,
            ),
            request.resourceId,
        )
        if (source.format in setOf(ReaderFormat.Epub, ReaderFormat.Mobi, ReaderFormat.Text) && request.bookId.isNotBlank()) {
            val namespace = ReaderSyncNamespace(readerNamespace.serverIdentity, readerNamespace.userId, readerNamespace.authorizationVersion)
            volumes = ReaderVolumes(
                request.resourceId,
                launchDownloads ?: application.accountDownloads(checkNotNull(activeSession.authenticated)),
                com.ermao.library.shared.modules.reader.ReaderVolumeDirectory(
                    application.contentRepository,
                    com.ermao.library.shared.modules.library.ContentRequestContext(activeSession.profile, readerNamespace),
                    request.bookId,
                ),
                read = { navigationCache.volumeSnapshot(namespace, it) },
                save = { key, snapshot -> navigationCache.saveVolumeSnapshot(namespace, key, snapshot) },
                open = { id, target -> openVolume(request.profileId, id, target) },
            )
        }
        val comicPages: List<ReaderComicPage> = cachedNavigation?.comicPages.orEmpty()
        val pdfPages: List<ReaderPdfPage> = cachedNavigation?.pdfPages.orEmpty()
        val pageCount: Int? = cachedNavigation?.pageCount
        // Verified Downloads are a local entry. Progress synchronization runs after opening.
        val progressSetup = createBestEffortManagedProgressStore(activeSession, request, source, exactSourceFormat)
        if (exactSourceFormat.isComic) {
            comicBookTitle = artifact.descriptor.bookTitle
            comicResource = request.bookId to request.resourceId
            comicVolumes = ComicVolumeNavigation(
                artifact.identity.namespace, request.bookId, request.resourceId, progressSetup.availableComics, artifacts,
            ).withCatalog(ReaderSyncNamespace(readerNamespace.serverIdentity, readerNamespace.userId, readerNamespace.authorizationVersion))
        }
        readerTitle = source.displayTitle
        session = createSession(
            source,
            progressSetup.store,
            progressSetup.remoteSnapshot,
            progressCoordinator,
            preferencesStore,
            AndroidReaderBookmarkStore(
                applicationContext,
                ReaderSyncNamespace(
                    readerNamespace.serverIdentity,
                    readerNamespace.userId,
                    readerNamespace.authorizationVersion,
                ),
                source.resourceId,
            ),
            createAndroidReaderBookmarkSyncPort(applicationContext, activeSession.profile),
            ReaderBookmarkSyncTarget(
                readerNamespace.serverIdentity,
                source.resourceId,
            ),
            namespaceKey = readerNamespace.presentationKey(),
            initialTarget = request.initialTarget,
            startupPositionSource = progressSetup.startupPositionSource,
            comicPages = comicPages,
            comicAccess = progressSetup.comicAccess,
            pdfPages = pdfPages,
            pdfText = if (exactSourceFormat == ReaderSourceFormat.Pdf)
                createAndroidPdfTextPort(applicationContext, activeSession.profile) else null,
            pageCount = pageCount,
            localPageSetDirectory = localFile.takeIf { isOriginalPageSet },
            descriptor = artifact.descriptor,
            completedPublication = com.ermao.library.features.reader.infrastructure.AndroidCompletedPublication(source, localFile),
            namespace = ReaderSyncNamespace(
                readerNamespace.serverIdentity,
                readerNamespace.userId,
                readerNamespace.authorizationVersion,
            ),
        )
        prepareSession(checkNotNull(session))
    }

    private var textTurn: Job? = null
    private fun turnTextVolume(forward: Boolean): Boolean {
        val directory = volumes ?: return false
        val current = controller ?: return false
        if (!isLaunchCurrent()) return false
        if (switchingVolume || textTurn?.isActive == true) return true
        val automatic = current.comfort?.state?.value?.auto == AutoReading.Running
        textTurn = lifecycleScope.launch {
            directory.load()
            if (controller !== current || !isLaunchCurrent()) return@launch
            if (current is ReadiumEpubSession && !current.atVolumeEdge(forward)) return@launch
            if (automatic && current.comfort?.state?.value?.auto != AutoReading.Running) return@launch
            val volume = if (forward) directory.next else directory.previous
            if (volume == null) current.comfort?.stop()
            else directory.select(volume.id, ReaderNavigationTargetVolumeEdge(atEnd = !forward))
        }
        return true
    }

    private fun turnComicVolume(forward: Boolean): Boolean {
        val volume = comicVolumes?.adjacent(forward) ?: return false
        return selectComicVolume(volume, ReaderNavigationTargetVolumeEdge(atEnd = !forward))
    }

    private fun selectComicVolume(volume: ComicVolume, edge: ReaderNavigationTargetVolumeEdge? = null): Boolean {
        val profile = intent.getStringExtra(EXTRA_SERVER_PROFILE_ID) ?: return false
        val directory = comicVolumes ?: return false
        if (directory.ordered.none { it.resourceId == volume.resourceId } ||
            directory.ordered.getOrNull(directory.index)?.resourceId == volume.resourceId) return false
        val local = volume.artifact
        if (directory.offline && local == null) return false
        val next = if (local != null) createManagedDownloadIntent(
            this, profile, local.identity.bookId, volume.resourceId, local.identity.assetId, volume.title,
            local.localReference, local.descriptor.format, initialTarget = edge,
        ) else createServerIntent(this, profile, volume.resourceId, edge)
        if (edge?.atEnd == false && local == null) {
            nextCover?.takeIf { it.request.resourceId == volume.resourceId }?.let { opening ->
                next.putExtra(EXTRA_VOLUME_COVER, Bundle().apply { putBinder("cover", PreparedCover(opening)) })
            }
        }
        return launchVolume(next, edge != null)
    }

    private fun openVolume(profileId: String, resourceId: String, target: com.ermao.library.shared.modules.reader.ReaderNavigationTarget?) {
        launchVolume(createServerIntent(this, profileId, resourceId, target), target is ReaderNavigationTargetVolumeEdge)
    }

    // The old navigator remains usable when the candidate cannot load.
    private fun launchVolume(next: Intent, continuous: Boolean): Boolean {
        if (switchingVolume || previousVolume != null || !isLaunchCurrent()) return false
        switchingVolume = true
        val comic = controller as? ComicPageActions
        val text = controller?.comfort?.state?.value
        if (continuous) {
            next.putExtra(EXTRA_CONTINUOUS_VOLUME, true)
            if (comic?.automatic?.state?.value == AutoReading.Running || text?.auto == AutoReading.Running) {
                next.putExtra(EXTRA_CONTINUE_AUTO, true)
                if (text != null) {
                    next.putExtra(EXTRA_AUTO_SCROLL, text.scrolling)
                    next.putExtra(EXTRA_AUTO_SECONDS, text.seconds)
                    next.putExtra(EXTRA_AUTO_SPEED, text.speed)
                }
            }
        }
        comic?.automatic?.stop()
        controller?.comfort?.stop()
        val owner = java.lang.ref.WeakReference(this)
        val receiver = object : android.os.ResultReceiver(android.os.Handler(mainLooper)) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                val reader = owner.get()?.takeIf { !it.isDestroyed && !it.isFinishing } ?: return
                reader.switchingVolume = false
                if (resultCode == RESULT_OK) reader.closeReader()
                else reader.volumes?.stayed(!continuous && resultCode == RESULT_FIRST_USER)
            }
        }
        lifecycleScope.launch {
            try {
                session?.flush()
                if (!isLaunchCurrent()) return@launch
                next.putExtra(EXTRA_PREVIOUS_VOLUME, receiver)
                if (continuous) startActivity(next, android.app.ActivityOptions.makeCustomAnimation(
                    this@ReaderActivity, 0, 0,
                ).toBundle()) else startActivity(next)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                switchingVolume = false
                LOGGER.log(Level.WARNING, "reader_volume_open_failed", failure)
                volumes?.stayed(!continuous)
            }
        }
        return true
    }

    private fun finishVolumeChange(result: Int) {
        previousVolume?.send(result, null)
        previousVolume = null
        intent.removeExtra(EXTRA_PREVIOUS_VOLUME)
        intent.removeExtra(EXTRA_CONTINUOUS_VOLUME)
        window.decorView.invalidate()
    }

    private suspend fun rebuildMissingManagedArtifact(request: ManagedDownloadReaderRequest): Boolean {
        if (managedArtifactRebuildAttempted) return false
        managedArtifactRebuildAttempted = true
        downloadTransition = null
        openServerReader(ServerReaderRequest(request.profileId, request.resourceId, request.initialTarget))
        return true
    }


    private fun retryServerReader(request: ServerReaderRequest) {
        if (openJob?.isActive == true) return
        openError = null
        opening = true
        controller = null
        navigatorAttachment.resetSession()
        session?.release()
        session = null
        openJob = lifecycleScope.launch {
            try {
                openServerReader(request)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: ReaderOpenFailure) {
                showOpenError(failure.readerError.code)
            } catch (failure: Exception) {
                LOGGER.log(Level.WARNING, "reader_server_retry_failed", failure)
                showOpenError(ReaderErrorCode.ReaderEngineError)
            }
        }
    }

    private data class ManagedProgressStoreSetup(
        val store: ReaderPositionSyncingStore,
        val startupPositionSource: ReaderStartupPositionSource,
        val remoteSnapshot: ReaderProgressSnapshotV5?,
        val availableComics: List<com.ermao.library.shared.modules.reader.ReaderBootstrapResource>? = null,
        val comicAccess: com.ermao.library.shared.modules.reader.ReaderComicAccess? = null,
    )

    private suspend fun createOfflineManagedProgressStore(
        activeSession: ActiveReaderSession,
        request: ManagedDownloadReaderRequest,
        source: LocalReaderSource,
        sourceFormat: ReaderSourceFormat,
    ): ManagedProgressStoreSetup {
        val privateNamespace = activeSession.identity.namespace
        val namespace = ReaderSyncNamespace(
            privateNamespace.serverIdentity,
            privateNamespace.userId,
            privateNamespace.authorizationVersion,
        )
        val clientId = AndroidReaderDeviceIdentity(applicationContext).stableDeviceId()
        val target = ReaderProgressSyncTarget(
            namespace = namespace,
            bookId = request.bookId,
            resourceId = source.resourceId,
            sourceFormat = sourceFormat.readerFormat,
        )
        val database = (application as ErmaoLibraryApplication).readerPositions.forIdentity(
            ReaderLocalProgressIdentity(namespace, clientId, request.bookId, source.resourceId),
        )
        val progressServer = createAndroidReaderPositionSyncPort(applicationContext, activeSession.profile)
        val coordinator = positionCoordinator(namespace, source.resourceId, database, progressServer)
        val syncingStore = LocalFirstReaderPositionStore(database, target, coordinator)
        val durableState = database.loadPositionSyncState()
        progressEtag = readerProgressEtag(durableState.confirmedRevision)

        var serverUnavailable = false
        var availableComics: List<com.ermao.library.shared.modules.reader.ReaderBootstrapResource>? = null
        var comicAccess: com.ermao.library.shared.modules.reader.ReaderComicAccess? = null
        val remoteSnapshot = try {
            // Comic bootstrap carries both the current snapshot and the authorized volume list.
            if (sourceFormat.isComic) {
                when (val result = createAndroidReaderBootstrapGateway(applicationContext).load(
                    ReaderBootstrapRequest(activeSession.profile, namespace, request.resourceId),
                )) {
                    is ReaderBootstrapContent -> {
                        availableComics = result.value.availableResources
                        comicAccess = result.value.comicAccess
                        result.value.remoteSnapshot?.also { progressEtag = readerProgressEtag(it.revision) }
                    }
                    is ReaderBootstrapFailure -> {
                        serverUnavailable = result.recoverable
                        if (!result.recoverable) availableComics = emptyList()
                        null
                    }
                }
            } else {
                // A managed local artifact does not have a bootstrap snapshot. Ask
                // for the body unconditionally so an unchanged response cannot
                // accidentally look like the empty/start state.
                when (val result = progressServer.load(target, null)) {
                    is PositionQueryResult.Current -> {
                        progressEtag = result.etag ?: progressEtag
                        result.snapshot
                    }
                    is PositionQueryResult.Unchanged -> {
                        progressEtag = result.etag ?: progressEtag
                        null
                    }
                    is PositionQueryResult.Failure -> {
                        serverUnavailable = result.recoverable
                        null
                    }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            serverUnavailable = true
            null
        }
        coordinator.beginSession(snapshot = remoteSnapshot)
        progressCoordinator = coordinator
        progressQueryPort = progressServer
        progressSyncTarget = target
        progressClientId = clientId
        syncingProgressStore = syncingStore

        val startupPositionSource = selectReaderStartupPositionSource(
            hasExplicitTarget = request.initialTarget != null,
            hasLocalPending = durableState.pending != null,
            hasServerSnapshot = remoteSnapshot != null,
            localOnlySource = false,
            serverUnavailable = serverUnavailable,
        )
        if (durableState.pending != null) coordinator.retryPending(target)
        return ManagedProgressStoreSetup(
            store = syncingStore,
            availableComics = availableComics,
            comicAccess = comicAccess,
            startupPositionSource = startupPositionSource,
            remoteSnapshot = remoteSnapshot.takeIf {
                startupPositionSource != ReaderStartupPositionSource.LocalPending
            },
        )
    }

    private suspend fun createBestEffortManagedProgressStore(
        activeSession: ActiveReaderSession,
        request: ManagedDownloadReaderRequest,
        source: LocalReaderSource,
        sourceFormat: ReaderSourceFormat,
    ): ManagedProgressStoreSetup = try {
        createOfflineManagedProgressStore(activeSession, request, source, sourceFormat)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        LOGGER.log(Level.WARNING, "reader_progress_store_unavailable", failure)
        clearProgressRuntime()
        ManagedProgressStoreSetup(
            store = NonBlockingReaderPositionStore,
            startupPositionSource = selectReaderStartupPositionSource(
                hasExplicitTarget = request.initialTarget != null,
                hasLocalPending = false,
                hasServerSnapshot = false,
                localOnlySource = false,
            ),
            remoteSnapshot = null,
        )
    }

    private fun positionCoordinator(
        namespace: ReaderSyncNamespace,
        resourceId: String,
        database: AndroidReaderV5Database,
        server: com.ermao.library.shared.modules.reader.ReaderPositionServerPort,
    ): ReaderPositionSyncCoordinator {
        val playback = (application as ErmaoLibraryApplication).readerPlayback
        return playback.current.value?.takeIf {
            it.session.namespace == namespace && it.session.resourceId == resourceId
        }?.coordinator ?: ReaderPositionSyncCoordinator(database, server, playback.scope)
    }

    private fun clearProgressRuntime() {
        syncingProgressStore = null
        progressCoordinator = null
        progressQueryPort = null
        progressSyncTarget = null
        progressClientId = null
        progressEtag = null
    }

    private suspend fun prepareSession(readerSession: AndroidReaderNavigatorSession): Boolean {
        try {
            val preparedNavigator = readerSession.prepare(classLoader)
            if (!isLaunchCurrent() || !navigatorAttachment.publish(session, readerSession, preparedNavigator)) {
                readerSession.release()
                return false
            }
            attachNavigatorIfReady()
            return true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            navigatorAttachment.discard(readerSession)
            readerSession.release()
            throw cancelled
        } catch (failure: ReaderOpenFailure) {
            navigatorAttachment.discard(readerSession)
            readerSession.release()
            showOpenError(failure.readerError)
            LOGGER.log(
                Level.SEVERE,
                "reader_error platform=android format=unknown entry=reader stage=open " +
                    "code=${failure.readerError.code.wireValue}",
            )
            return false
        } catch (failure: Exception) {
            navigatorAttachment.discard(readerSession)
            readerSession.release()
            LOGGER.log(Level.WARNING, "reader_engine_prepare_failed", failure)
            showOpenError(ReaderErrorCode.ReaderEngineError)
            return false
        }
    }

    private fun showOpenError(
        code: ReaderErrorCode,
        safetyFailure: com.ermao.library.shared.modules.reader.ReaderSafetyFailure? = null,
    ) = showOpenError(
        ReaderError(
            code = code,
            safeContext = safetyFailure?.let { failure ->
                mapOf("ruleId" to failure.ruleId, "errorCode" to failure.errorCode)
            }.orEmpty(),
        ),
    )

    private fun showOpenError(error: ReaderError) {
        if (previousVolume != null) {
            session?.release()
            session = null
            finishVolumeChange(RESULT_FIRST_USER)
            closeReader()
            return
        }
        opening = false
        openError = error
        LOGGER.log(
            Level.SEVERE,
            "reader_error platform=android format=unknown entry=reader " +
                "stage=${error.safeContext["stage"] ?: "open"} " +
                "code=${error.safeContext["code"] ?: error.code.wireValue}",
        )
    }

    private suspend fun retryPendingUploadWithinLifecycleBudget() {
        withTimeoutOrNull(SYNC_FLUSH_TIMEOUT_MILLIS) {
            syncingProgressStore?.retryPendingUpload()
            syncingProgressStore?.awaitPendingUpload()
        }
    }

    private fun switchImageBookLayout() {
        val current = session ?: return
        val create = layoutFactory ?: return
        if (openJob?.isActive == true || closing) return
        openJob = lifecycleScope.launch {
            layoutNotice = com.ermao.library.R.string.reader_comic_checking_images
            try {
                val next = create(current)
                if (next == null) {
                    layoutNotice = com.ermao.library.R.string.reader_comic_not_image_book
                    return@launch
                }
                if (!isLaunchCurrent() || closing || current !== session) {
                    next.release()
                    return@launch
                }
                current.flush()
                if (current is ReadiumEpubSession) {
                    if (current.speech?.display?.value?.active == true) current.stopTts()
                    current.detachNavigator()
                } else current.release()
                controller = null
                opening = true
                controlsVisible = false
                navigatorAttachment.resetSession()
                session = next
                layoutNotice = null
                prepareSession(next)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LOGGER.log(Level.WARNING, "reader_image_book_open_failed", error)
                layoutNotice = com.ermao.library.R.string.reader_comic_image_book_failed
            }
        }
    }

    private suspend fun createSession(
        source: ReaderSource,
        progressStore: ReaderPositionSyncingStore,
        remoteSnapshot: ReaderProgressSnapshotV5? = null,
        progressCoordinator: ReaderPositionSyncCoordinator? = null,
        preferencesStore: AndroidReaderPreferencesStore? = null,
        bookmarkStore: AndroidReaderBookmarkStore? = null,
        bookmarkSyncPort: ReaderBookmarkSyncPort? = null,
        bookmarkSyncTarget: ReaderBookmarkSyncTarget? = null,
        namespaceKey: String? = null,
        initialTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = null,
        startupPositionSource: ReaderStartupPositionSource = ReaderStartupPositionSource.Start,
        comicPages: List<ReaderComicPage> = emptyList(),
        comicAccess: com.ermao.library.shared.modules.reader.ReaderComicAccess? = null,
        pdfPages: List<ReaderPdfPage> = emptyList(),
        pageCount: Int? = null,
        comicPageServer: ComicPageServerPort? = null,
        remotePdfium: AndroidRemotePdfiumSessionConfiguration? = null,
        pdfText: ReaderPdfTextPort? = null,
        localPageSetDirectory: File? = null,
        completedPublication: com.ermao.library.features.reader.infrastructure.AndroidCompletedPublication? = null,
        namespace: ReaderSyncNamespace? = null,
        descriptor: com.ermao.library.shared.modules.downloads.DownloadDescriptor? = null,
    ): AndroidReaderNavigatorSession {
        val sourceFormat = requireNotNull(source.sourceFormat) { "Reader source format is missing" }
        val playbackNamespace = namespace ?: ReaderSyncNamespace(LOCAL_READER_SERVER, LOCAL_READER_USER, 0)
        val playback = (application as ErmaoLibraryApplication).readerPlayback
        fun persist(updated: com.ermao.library.shared.modules.reader.ReaderPreferences, layers: String? = null) {
            preferencesStore?.save(updated, layers)
            playback.preferencesChanged(playbackNamespace, updated.speech)
        }
        if (source is LocalReaderSource && !sourceFormat.isComic) {
            try {
                AndroidReaderCapabilities.registry.requireOpenable(sourceFormat)
            } catch (error: IllegalArgumentException) {
                throw ReaderOpenFailure(ReaderError(ReaderErrorCode.UnsupportedFormat), cause = error)
            }
        }
        layoutFactory = null
        layoutNotice = null
        suspend fun comic(imageBook: AndroidImageBook? = null): ReadiumComicSession {
            var declaredDirection = comicAccess?.readingDirection
            val publicationStore = AndroidReaderPublicationStore(applicationContext, namespace, completedPublication)
            val readium = AndroidReadiumRuntime(applicationContext)
            val sessionPages = imageBook?.pages ?: if (source is LocalReaderSource) {
                if (source.sourceFormat == ReaderSourceFormat.ImageDir) {
                    com.ermao.library.features.reader.infrastructure.ImageDirectoryReadiumPublicationFactory()
                        .indexPages(
                            requireNotNull(localPageSetDirectory) { "IMAGE_DIR bundle is missing" },
                            source.resourceId,
                        )
                } else {
                    val index = withContext(Dispatchers.IO) {
                        com.ermao.library.features.reader.infrastructure.CbzReadiumPublicationFactory()
                            .index(
                                publicationStore.resolve(source), comicPages,
                                readDirection = declaredDirection == null, password = comicPassword,
                            )
                    }
                    declaredDirection = declaredDirection ?: index.readingDirection
                    index.pages
                }
            } else {
                comicPages
            }
            if (sessionPages.isEmpty()) {
                throw ReaderOpenFailure(ReaderError(ReaderErrorCode.CorruptFile))
            }
            preferencesStore?.bindComic(
                source.bookId ?: source.resourceId, source.resourceId, declaredDirection,
                comicAccess != null || declaredDirection != null,
                resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE,
            )
            return ReadiumComicSession(
                bookTitle = comicBookTitle.ifBlank { source.displayTitle },
                source = source,
                canonicalPages = sessionPages,
                imageBook = imageBook,
                archivePassword = if (source is LocalReaderSource) comicPassword else null,
                bookPreferences = preferencesStore,
                onUnhandledTap = ::routeFixedTap,
                onBoundary = ::turnComicVolume,
                publicationStore = publicationStore,
                localPageSetDirectory = localPageSetDirectory,
                progressStore = progressStore,
                deviceIdentity = AndroidReaderDeviceIdentity(applicationContext),
                readium = readium,
                comicPageServer = comicPageServer,
                remoteSnapshot = remoteSnapshot,
                initialTarget = imageBook?.let { book ->
                    val page = book.pages[book.initialPage]
                    com.ermao.library.shared.modules.reader.ReaderNavigationTargetComic(page.pageIndex, page.resourceHref)
                } ?: initialTarget,
                startupPositionSource = startupPositionSource,
                progressCoordinator = progressCoordinator,
                initialPreferences = runCatching { preferencesStore?.load() }.getOrNull()
                    ?: com.ermao.library.shared.modules.reader.ReaderPreferences(),
                persistPreferences = { updated, reset ->
                    if (reset && preferencesStore != null) {
                        preferencesStore.reset()
                        playback.preferencesChanged(playbackNamespace, updated.speech)
                    } else {
                        persist(updated)
                    }
                },
                bookmarkStore = requireNotNull(bookmarkStore) {
                    "Reader bookmark store is missing for comic session"
                },
                bookmarkSyncPort = bookmarkSyncPort,
                bookmarkSyncTarget = bookmarkSyncTarget,
                presentationNamespaceKey = namespaceKey,
                publishProgressUpdate = (application as ErmaoLibraryApplication)
                    .readerProgressPresentationCenter::publish,
            )
        }
        if (sourceFormat.isComic) return comic()
        if (sourceFormat == ReaderSourceFormat.Pdf) {
            val startOver = intent.getBooleanExtra(EXTRA_PDF_START, false)
            intent.removeExtra(EXTRA_PDF_START)
            return ReadiumPdfSession(
                source = source,
                systemDark = ReadiumPreferencesMapper(resources).systemDark,
                textPort = pdfText,
                playback = playback,
                playbackNamespace = playbackNamespace,
                author = descriptor?.bookAuthor,
                bookTitle = descriptor?.bookTitle ?: source.displayTitle,
                pdfStore = preferencesStore,
                descriptor = descriptor,
                expectedPageCount = pageCount,
                onUnhandledTap = ::routeFixedTap,
                canonicalPages = pdfPages,
                publicationStore = AndroidReaderPublicationStore(applicationContext, namespace, completedPublication),
                progressStore = progressStore,
                deviceIdentity = AndroidReaderDeviceIdentity(applicationContext),
                remotePdfium = remotePdfium,
                remoteSnapshot = remoteSnapshot,
                initialTarget = if (startOver) com.ermao.library.shared.modules.reader.ReaderNavigationTargetPdf(0) else initialTarget,
                startupPositionSource = startupPositionSource,
                progressCoordinator = progressCoordinator,
                persistPreferences = { persist(it) },
                bookmarkStore = requireNotNull(bookmarkStore) {
                    "Reader bookmark store is missing for PDF session"
                },
                bookmarkSyncPort = bookmarkSyncPort,
                bookmarkSyncTarget = bookmarkSyncTarget,
                presentationNamespaceKey = namespaceKey,
                publishProgressUpdate = (application as ErmaoLibraryApplication)
                    .readerProgressPresentationCenter::publish,
            )
        }
        val localSource = source as? LocalReaderSource
            ?: throw ReaderOpenFailure(ReaderError(ReaderErrorCode.UnsupportedFormat))
        fun ebook(layoutPosition: org.readium.r2.shared.publication.Locator? = null) = ReadiumEpubSession(
            descriptor = descriptor,
            playbackNamespace = playbackNamespace,
            returnIntent = Intent(intent).apply {
                removeExtra("reader.initialTarget")
                removeExtra(EXTRA_NOTE_ID)
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            source = localSource,
            publicationStore = AndroidReaderPublicationStore(applicationContext, namespace, completedPublication),
            progressStore = progressStore,
            deviceIdentity = AndroidReaderDeviceIdentity(applicationContext),
            readium = AndroidReadiumRuntime(applicationContext),
            locatorMapper = ReadiumLocatorMapper(),
            preferencesMapper = ReadiumPreferencesMapper(resources),
            styleAssets = preferencesStore?.styleAssets,
            remoteSnapshot = remoteSnapshot,
            layoutPosition = layoutPosition,
            initialTarget = if (layoutPosition == null) initialTarget else null,
            startupPositionSource = startupPositionSource,
            progressCoordinator = progressCoordinator,
            initialPreferences = runCatching { preferencesStore?.load() }.getOrNull()
                ?: com.ermao.library.shared.modules.reader.ReaderPreferences(),
            persistPreferences = ::persist,
            bookmarkStore = bookmarkStore,
            bookmarkSyncPort = bookmarkSyncPort,
            bookmarkSyncTarget = bookmarkSyncTarget,
            externalLinkHandler = ::openExternalLink,
            onUnhandledTap = ::routeReaderTap,
            onBoundary = ::turnTextVolume,
            presentationNamespaceKey = namespaceKey,
            publishProgressUpdate = (application as ErmaoLibraryApplication)
                .readerProgressPresentationCenter::publish,
        )
        if (sourceFormat.supportsImageBook) {
            layoutFactory = { current ->
                when (current) {
                    is ReadiumEpubSession -> current.imageBook()?.let { comic(it) }
                    is ReadiumComicSession -> {
                        preferencesStore?.unbindComic()
                        ebook(current.imageLocator())
                    }
                    else -> null
                }
            }
        }
        return ebook()
    }

    private fun createLocalOnlyProgressStore(source: ReaderSource): ReaderPositionSyncingStore {
        val namespace = ReaderSyncNamespace(LOCAL_READER_SERVER, LOCAL_READER_USER, 0)
        val clientId = AndroidReaderDeviceIdentity(applicationContext).stableDeviceId()
        return AndroidReaderV5LocalStore(
            (application as ErmaoLibraryApplication).readerPositions.forIdentity(
                ReaderLocalProgressIdentity(
                    namespace = namespace,
                    clientId = clientId,
                    bookId = source.bookId ?: "local-${source.resourceId}",
                    resourceId = source.resourceId,
                ),
            ),
        )
    }

    private fun ReaderSyncNamespace.presentationKey(): String =
        "$serverIdentity|$userId|$authorizationVersion"

    private fun com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace.presentationKey(): String =
        "$serverIdentity|$userId|$authorizationVersion"

    private fun openExternalLink(rawUrl: String) {
        if (!com.ermao.library.shared.modules.reader.readerAllowsAuthoredUserNavigation(rawUrl)) return
        val uri = rawUrl.toUri()
        val externalIntent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            startActivity(externalIntent)
        } catch (_: ActivityNotFoundException) {
            LOGGER.log(Level.WARNING, "reader_external_link_unhandled scheme={0}", uri.scheme)
        }
    }

    private fun attachNavigatorIfReady() {
        if (!isLaunchCurrent()) return
        val prepared = navigatorAttachment.claim(session, supportFragmentManager.isStateSaved) ?: return
        supportFragmentManager.commitNow {
            replace(READER_NAVIGATOR_CONTAINER_ID, prepared.navigator, NAVIGATOR_FRAGMENT_TAG)
        }
        val incomingComic = (prepared.session as? ReadiumComicSession)?.takeIf { previousVolume != null }
        if (incomingComic == null) prepared.session.bind(lifecycleScope)
        navigatorAttachment.markBound(prepared)
        controller = prepared.session
        if (previousVolume != null) lifecycleScope.launch {
            val ready = incomingComic?.awaitVisiblePages() ?: (prepared.session.textNavigation?.awaitFirstPage() != false)
            if (!isLaunchCurrent() || controller !== prepared.session) return@launch
            if (!ready) {
                showOpenError(ReaderErrorCode.ReaderEngineError)
                return@launch
            }
            incomingComic?.bind(lifecycleScope)
            finishVolumeChange(RESULT_OK)
            if (intent.getBooleanExtra(EXTRA_CONTINUE_AUTO, false)) {
                intent.removeExtra(EXTRA_CONTINUE_AUTO)
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                    incomingComic?.automatic?.start()
                    prepared.session.comfort?.let { comfort ->
                        comfort.start(intent.getBooleanExtra(EXTRA_AUTO_SCROLL, false),
                            intent.getIntExtra(EXTRA_AUTO_SECONDS, comfort.state.value.seconds),
                            intent.getFloatExtra(EXTRA_AUTO_SPEED, comfort.state.value.speed))
                    }
                }
            }
        }
        coverTask?.cancel()
        comicVolumes?.let { all ->
            if (prepared.session is ReadiumComicSession && !all.offline) prepareCoverOnApproach(prepared.session)
            lifecycleScope.launch {
                prepared.session.preferences.map { it.comic.skipRead to it.comic.skipDuplicates }
                    .distinctUntilChanged().collectLatest { (skipRead, skipDuplicates) ->
                        val filtered = all.filtered(skipRead, skipDuplicates).withNextProgress()
                        if (controller === prepared.session) comicVolumes = filtered
                    }
            }
        }
        if (listenRequested) {
            listenRequested = false
            controlsVisible = true
            prepared.session.playTts()
        }
        opening = false
        downloadTransition = null
        lifecycleScope.launch { recoverPendingProgressAndCheckRemote() }
    }

    private fun prepareCoverOnApproach(reader: ReadiumComicSession) {
        val book = comicResource?.first ?: return
        val account = (application as ErmaoLibraryApplication).mobileRuntime.currentSession as? AppSession.Authenticated ?: return
        val ns = account.identity.namespace
        val scope = ReaderSyncNamespace(ns.serverIdentity, ns.userId, ns.authorizationVersion)
        coverTask = lifecycleScope.launch {
            // Restoring the saved page is not a user turn. Reuse a single request across the last two pages.
            combine(reader.currentLocation.drop(1), reader.preferences, androidx.compose.runtime.snapshotFlow { comicVolumes }) {
                    location, settings, directory ->
                val page = (location as? ComicReaderLocation)?.pageIndex ?: return@combine null
                directory?.coverCandidate(page, reader.pageCount)?.let { it.resourceId to settings.comic.imageVariant }
            }.distinctUntilChanged().collectLatest { target ->
                nextCover = null
                if (target == null || !isLaunchCurrent() || controller !== reader || switchingVolume) return@collectLatest
                val opening = ComicVolumeOpening(ReaderBootstrapRequest(account.profile, scope, target.first), book, target.second)
                nextCover = opening
                try {
                    opening.prepare(createAndroidReaderBootstrapGateway(applicationContext),
                        createAndroidComicPageServerPort(applicationContext, account.profile))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    LOGGER.log(Level.FINE, "reader_volume_cover_unavailable", error)
                }
            }
        }
    }

    private fun ComicVolumeNavigation.withCatalog(namespace: ReaderSyncNamespace): ComicVolumeNavigation {
        if (offline) return withOfflineOrder(navigationCache.volumeSnapshot(namespace, snapshotKey))
        navigationCache.saveVolumeSnapshot(namespace, snapshotKey, snapshot())
        return this
    }

    private suspend fun ComicVolumeNavigation.withNextProgress(): ComicVolumeNavigation {
        val clientId = AndroidReaderDeviceIdentity(applicationContext).stableDeviceId()
        while (true) {
            val identity = pendingProgressIdentity(clientId) ?: return this
            val database = AndroidReaderV5Database(applicationContext, identity)
            try {
                readAdjacentProgress(database)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LOGGER.log(Level.WARNING, "reader_adjacent_volume_progress_unavailable", error)
                return this
            } finally {
                database.close()
            }
        }
    }

    private suspend fun downloadComicVolumes(count: Int): Boolean {
        val app = application as ErmaoLibraryApplication
        val current = app.mobileRuntime.currentSession as? AppSession.Authenticated ?: return false
        val requested = comicVolumes?.downloadable?.take(count).orEmpty()
        if (!isLaunchCurrent() || requested.isEmpty()) return false
        val downloads = app.accountDownloads(current)
        var queued = true
        for (volume in requested) {
            if (!isLaunchCurrent()) return false
            if (!downloads.enqueueVolume(volume.resourceId)) queued = false
        }
        return queued
    }

    private suspend fun setComicCover(image: ComicOriginal): Boolean {
        val app = application as ErmaoLibraryApplication
        val current = app.mobileRuntime.currentSession as? AppSession.Authenticated ?: return false
        val (bookId, resourceId) = comicResource ?: return false
        if (!isLaunchCurrent()) return false
        val upload = if (image.mediaType in CoverUpload.SUPPORTED_COVER_MIME_TYPES &&
            image.bytes.size <= CoverUpload.MAXIMUM_COVER_BYTES
        ) CoverUpload("cover.${image.extension}", image.mediaType, image.bytes)
        else com.ermao.library.features.workmanagement.readResourceCover(contentResolver, image.shareUri(this)) ?: return false
        if (!isLaunchCurrent()) return false
        return app.workManagementRepository.uploadCover(
            BookManagementContext(current.profile, current.identity.namespace), bookId, resourceId, upload,
        ) is WorkManagementResult.Content
    }

    private fun closeReader() {
        if (closing) return
        closing = true
        if (previousVolume != null) finishVolumeChange(RESULT_CANCELED)
        cancelLaunchDownload()
        lifecycleScope.launch {
            openJob?.cancel()
            try {
                runCatching { session?.close() }
                runCatching { retryPendingUploadWithinLifecycleBudget() }
            } finally {
                finish()
            }
        }
    }

    companion object {
        private val LOGGER = Logger.getLogger("MobileReader")
        private const val NAVIGATOR_FRAGMENT_TAG = "reader-epub-navigator"
        private const val EXTRA_MODE = "reader.launch-mode"
        private const val EXTRA_VOLUME_COVER = "reader.volume-cover"
        private const val EXTRA_PREVIOUS_VOLUME = "reader.previous-volume"
        private const val EXTRA_CONTINUOUS_VOLUME = "reader.continuous-volume"
        private const val EXTRA_CONTINUE_AUTO = "reader.continue-auto"
        private const val EXTRA_AUTO_SCROLL = "reader.auto-scroll"
        private const val EXTRA_AUTO_SECONDS = "reader.auto-seconds"
        private const val EXTRA_AUTO_SPEED = "reader.auto-speed"
        private const val EXTRA_RESOURCE_ID = "reader.resource-id"
        private const val EXTRA_TITLE = "reader.title"
        private const val EXTRA_SOURCE_FORMAT = "reader.source-format"
        private const val EXTRA_BOOK_ID = "reader.book-id"
        private const val EXTRA_ASSET_ID = "reader.asset-id"
        private const val EXTRA_NOTE_ID = "reader.note-id"
        private const val EXTRA_SERVER_PROFILE_ID = "reader.server-profile-id"
        private const val EXTRA_SERVER_RESOURCE_ID = "reader.server-resource-id"
        private const val EXTRA_MANAGED_LOCAL_REFERENCE = "reader.managed-local-reference"
        private const val EXTRA_COMIC_PAGE_HREFS = "reader.comic-page-hrefs"
        private const val EXTRA_COMIC_PAGE_MEDIA_TYPES = "reader.comic-page-media-types"
        private const val EXTRA_PDF_START = "reader.pdf-start"
        private const val EXTRA_PDF_PAGE_INDICES = "reader.pdf-page-indices"
        private const val EXTRA_PDF_PAGE_TITLES = "reader.pdf-page-titles"
        private const val EXTRA_PAGE_COUNT = "reader.page-count"
        private const val LOCAL_READER_SERVER = "local-reader"
        private const val LOCAL_READER_USER = "local-user"
        private const val SYNC_FLUSH_TIMEOUT_MILLIS = 2_500L

        internal fun localReaderPreferences(context: Context) =
            AndroidReaderPreferencesStore(context, LOCAL_READER_SERVER, LOCAL_READER_USER)

        fun createIntent(
            context: Context,
            source: LocalReaderSource,
            comicPages: List<ReaderComicPage> = emptyList(),
            pdfPages: List<ReaderPdfPage> = emptyList(),
            pageCount: Int? = null,
            mode: ReaderLaunchMode = ReaderLaunchMode.Read,
        ): Intent {
            require(source.format in setOf(ReaderFormat.Epub, ReaderFormat.Mobi, ReaderFormat.Text, ReaderFormat.Comic, ReaderFormat.Pdf)) {
                "Reader accepts only supported local sources"
            }
            require(source.format == ReaderFormat.Comic || comicPages.isEmpty())
            return Intent(context, ReaderActivity::class.java)
                .putExtra(EXTRA_MODE, mode.name)
                .putExtra(EXTRA_RESOURCE_ID, source.resourceId)
                .putExtra(EXTRA_TITLE, source.displayTitle)
                .putExtra(EXTRA_SOURCE_FORMAT, source.sourceFormat?.wireValue ?: source.format.wireValue)
                .putExtra(EXTRA_BOOK_ID, source.bookId)
                .putExtra(EXTRA_ASSET_ID, source.assetId)
                .putStringArrayListExtra(
                    EXTRA_COMIC_PAGE_HREFS,
                    ArrayList(comicPages.map(ReaderComicPage::resourceHref)),
                )
                .putStringArrayListExtra(
                    EXTRA_COMIC_PAGE_MEDIA_TYPES,
                    ArrayList(comicPages.map(ReaderComicPage::mediaType)),
                )
                .putExtra(EXTRA_PDF_PAGE_INDICES, pdfPages.map(ReaderPdfPage::pageIndex).toIntArray())
                .putStringArrayListExtra(
                    EXTRA_PDF_PAGE_TITLES,
                    ArrayList(pdfPages.map(ReaderPdfPage::title)),
                )
                .putExtra(EXTRA_PAGE_COUNT, pageCount ?: -1)
        }

        fun createServerIntent(context: Context, profileId: String, resourceId: String, initialTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = null,
            mode: ReaderLaunchMode = ReaderLaunchMode.Read,
            noteId: String? = null,
        ): Intent {
            require(profileId.isNotBlank() && resourceId.isNotBlank())
            return Intent(context, ReaderActivity::class.java)
                .putExtra(EXTRA_SERVER_PROFILE_ID, profileId)
                .putExtra(EXTRA_MODE, mode.name)
                .putExtra(EXTRA_SERVER_RESOURCE_ID, resourceId)
                .putExtra(EXTRA_NOTE_ID, noteId)
                .putExtra("reader.initialTarget", initialTarget?.let { com.ermao.library.shared.modules.reader.encodeReaderLaunchTarget(it) })
                .addFlags(if (context is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        fun createManagedDownloadIntent(
            context: Context,
            profileId: String,
            bookId: String,
            resourceId: String,
            assetId: String = resourceId,
            displayTitle: String,
            localReference: String,
            sourceFormat: String,
            mode: ReaderLaunchMode = ReaderLaunchMode.Read,
            initialTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = null,
        ): Intent {
            require(
                profileId.isNotBlank() && bookId.isNotBlank() && resourceId.isNotBlank() && assetId.isNotBlank() &&
                    displayTitle.isNotBlank() && localReference.isNotBlank() &&
                    sourceFormat.isSupportedManagedSourceFormat(),
            )
            return Intent(context, ReaderActivity::class.java)
                .putExtra(EXTRA_SERVER_PROFILE_ID, profileId)
                .putExtra(EXTRA_BOOK_ID, bookId)
                .putExtra(EXTRA_MODE, mode.name)
                .putExtra(EXTRA_SERVER_RESOURCE_ID, resourceId)
                .putExtra(EXTRA_ASSET_ID, assetId)
                .putExtra(EXTRA_TITLE, displayTitle)
                .putExtra(EXTRA_MANAGED_LOCAL_REFERENCE, localReference)
                .putExtra("reader.initialTarget", initialTarget?.let { com.ermao.library.shared.modules.reader.encodeReaderLaunchTarget(it) })
                .putExtra(EXTRA_SOURCE_FORMAT, sourceFormat.trim().lowercase())
                .addFlags(if (context is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        private fun Intent.readerSourceOrNull(): LocalReaderSource? {
            val resourceId = getStringExtra(EXTRA_RESOURCE_ID) ?: return null
            val sourceFormatValue = getStringExtra(EXTRA_SOURCE_FORMAT)
            val sourceFormat = if (sourceFormatValue == null) {
                ReaderSourceFormat.Epub
            } else {
                ReaderSourceFormat.fromWireValue(sourceFormatValue) ?: return null
            }
            val format = sourceFormat.readerFormat
            return LocalReaderSource(
                resourceId = resourceId,
                displayTitle = checkNotNull(getStringExtra(EXTRA_TITLE)),
                format = format,
                bookId = getStringExtra(EXTRA_BOOK_ID),
                assetId = getStringExtra(EXTRA_ASSET_ID),
                sourceFormat = sourceFormat,
            )
        }

        private fun Intent.comicPagesOrEmpty(): List<ReaderComicPage> {
            val hrefs = getStringArrayListExtra(EXTRA_COMIC_PAGE_HREFS).orEmpty()
            val mediaTypes = getStringArrayListExtra(EXTRA_COMIC_PAGE_MEDIA_TYPES).orEmpty()
            check(hrefs.size == mediaTypes.size) { "Comic launch page index is inconsistent" }
            return hrefs.indices.map { index ->
                ReaderComicPage(index, hrefs[index], mediaTypes[index])
            }
        }

        private fun Intent.pdfPagesOrEmpty(): List<ReaderPdfPage> {
            val targets = getIntArrayExtra(EXTRA_PDF_PAGE_INDICES) ?: return emptyList()
            val titles = getStringArrayListExtra(EXTRA_PDF_PAGE_TITLES) ?: return emptyList()
            if (targets.size != titles.size) return emptyList()
            return titles.mapIndexedNotNull { index, title ->
                if (targets[index] < 0 || title.isBlank()) null else ReaderPdfPage(targets[index], title)
            }
        }

        private fun Intent.serverReaderRequestOrNull(): ServerReaderRequest? {
            val profileId = getStringExtra(EXTRA_SERVER_PROFILE_ID) ?: return null
            val resourceId = getStringExtra(EXTRA_SERVER_RESOURCE_ID) ?: return null
            return ServerReaderRequest(profileId, resourceId, com.ermao.library.shared.modules.reader.decodeReaderLaunchTarget(getStringExtra("reader.initialTarget")))
        }


        private fun Intent.managedDownloadRequestOrNull(): ManagedDownloadReaderRequest? {
            val localReference = getStringExtra(EXTRA_MANAGED_LOCAL_REFERENCE) ?: return null
            return ManagedDownloadReaderRequest(
                profileId = checkNotNull(getStringExtra(EXTRA_SERVER_PROFILE_ID)),
                bookId = checkNotNull(getStringExtra(EXTRA_BOOK_ID)),
                resourceId = checkNotNull(getStringExtra(EXTRA_SERVER_RESOURCE_ID)),
                assetId = checkNotNull(getStringExtra(EXTRA_ASSET_ID)),
                displayTitle = checkNotNull(getStringExtra(EXTRA_TITLE)),
                localReference = localReference,
                initialTarget = com.ermao.library.shared.modules.reader.decodeReaderLaunchTarget(getStringExtra("reader.initialTarget")),
                sourceFormat = checkNotNull(getStringExtra(EXTRA_SOURCE_FORMAT))
                    .also { check(it.isSupportedManagedSourceFormat()) },
            )
        }
    }

    private data class ServerReaderRequest(val profileId: String, val resourceId: String, val initialTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = null)
    private data class ManagedDownloadReaderRequest(
        val profileId: String,
        val bookId: String,
        val resourceId: String,
        val assetId: String,
        val displayTitle: String,
        val localReference: String,
        val sourceFormat: String,
        val initialTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = null,
    )
    private data class ActiveReaderSession(
        val profile: com.ermao.library.shared.modules.servers.domain.ServerProfile,
        val identity: com.ermao.library.shared.modules.auth.domain.SessionIdentity,
        val authenticated: AppSession.Authenticated?,
    )
}


private fun String.isSupportedManagedSourceFormat(): Boolean =
    trim().uppercase() in setOf(
        "EPUB", "MOBI", "AZW", "AZW3", "PRC", "TXT", "FB2",
        "CBZ", "ZIP", "CBR", "RAR", "CB7", "7Z", "IMAGE_DIR", "PDF",
    )

private fun readerProgressEtag(revision: Long): String = "\"reader-v5-progress-$revision\""

private object NonBlockingReaderPositionStore : ReaderPositionSyncingStore {
    override suspend fun load(resourceId: String): com.ermao.library.shared.modules.reader.ReaderPositionLocalState? = null
    override suspend fun save(position: com.ermao.library.shared.modules.reader.ReaderPositionLocalState) = Unit
    override suspend fun delete(resourceId: String) = Unit
    override suspend fun awaitPendingUpload() = Unit
    override suspend fun retryPendingUpload() = Unit
    override suspend fun syncState() = com.ermao.library.shared.modules.reader.ReaderPositionDurableState()
}
