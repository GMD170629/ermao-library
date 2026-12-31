package com.ermao.library.features.reader.presentation

import android.os.Build
import android.view.ViewTreeObserver
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.core.graphics.toColorInt
import com.ermao.library.shared.modules.tts.TtsPlaybackState
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import com.ermao.library.features.reader.application.ComicPageActions
import com.ermao.library.features.reader.application.ComicOriginal
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberStandardBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentContainerView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.features.reader.application.AutoReading
import com.ermao.library.features.reader.application.ReaderAdjacentChapters
import com.ermao.library.features.reader.application.ReaderScreenController
import com.ermao.library.features.reader.application.ReaderPdfTextTools
import com.ermao.library.features.reader.application.pdfForDisplay
import com.ermao.library.features.reader.application.ReaderTocNode
import com.ermao.library.features.reader.application.flattenTableOfContents
import com.ermao.library.features.reader.application.resolveAdjacentChapters
import com.ermao.library.shared.modules.reader.ComicReaderLocation
import com.ermao.library.shared.modules.reader.ComicVolumeNavigation
import com.ermao.library.shared.modules.reader.PdfReaderLocation
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.features.reader.application.ReaderExcerptRequest
import com.ermao.library.features.reader.application.ReaderExcerptAction
import com.ermao.library.features.reader.application.ReaderSearchQuery
import com.ermao.library.shared.modules.reader.ReaderCapabilities
import com.ermao.library.shared.modules.reader.ReaderCommandRejected
import com.ermao.library.shared.modules.reader.ReaderControl
import com.ermao.library.shared.modules.reader.ReaderControlAvailability
import com.ermao.library.shared.modules.reader.ReaderError
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderSafetyErrorCode
import com.ermao.library.shared.modules.reader.ReaderLocation
import com.ermao.library.shared.modules.reader.ReaderMorphology
import com.ermao.library.shared.modules.reader.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.ReaderToolbarAction
import com.ermao.library.shared.modules.reader.ReaderNavigationCompleted
import com.ermao.library.shared.modules.reader.ReaderPanel
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderStyleLibrary
import com.ermao.library.shared.modules.reader.ReaderProgressStyle
import com.ermao.library.features.reader.application.physicalTurn
import com.ermao.library.shared.modules.reader.ComicDoubleTapAction
import com.ermao.library.shared.modules.reader.ComicGuidedPage
import com.ermao.library.shared.modules.reader.ReaderComicDirection
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import com.ermao.library.shared.modules.reader.ReaderPageTurnDirection
import com.ermao.library.shared.modules.reader.ReaderPhysicalHorizontalSide
import com.ermao.library.shared.modules.reader.ReaderSettingDefinition
import com.ermao.library.shared.modules.reader.ReaderSettingState
import com.ermao.library.features.reader.ReadAloud
import com.ermao.library.shared.modules.reader.ReaderSpeechVoice
import com.ermao.library.shared.modules.tts.TtsVoice
import com.ermao.library.shared.modules.reader.ReaderSettingsCatalog
import com.ermao.library.shared.modules.reader.ReaderTheme
import com.ermao.library.shared.modules.reader.ReaderCustomTheme
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.shared.modules.reader.ReflowReaderLocation
import com.ermao.library.shared.core.feedback.OperationFeedbackKind
import com.ermao.library.ui.components.showFeedback
import com.ermao.library.ui.components.WarmPageSnackbarHost
import com.ermao.library.ui.components.WarmSettingsInlineMessage
import com.ermao.library.ui.theme.LocalReaderEInk
import com.ermao.library.ui.theme.ReaderWarmPageTheme
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.ermao.library.ui.theme.readerColors
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderScreen(
    title: String,
    controller: ReaderScreenController?,
    opening: Boolean,
    openError: ReaderError?,
    controlsVisible: Boolean,
    onControlsVisibleChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    onRetryOpen: (() -> Unit)? = null,
    onReadFromStart: (() -> Unit)? = null,
    onNavigatorContainerReady: () -> Unit,
    loadComicPreview: ComicPreviewLoader = { null },
    comicVolumes: ComicVolumeNavigation? = null,
    onComicVolume: (com.ermao.library.shared.modules.reader.ComicVolume) -> Unit = {},
    onComicDownloads: suspend (Int) -> Boolean = { false },
    onComicCover: (suspend (ComicOriginal) -> Boolean)? = null,
    onPanelVisibilityChange: (Boolean) -> Unit = {},
    volumes: ReaderVolumes? = null,
    searchRequested: Boolean = false,
    searchHandled: () -> Unit = {},
    initialNoteId: String? = null,
    onNoteHandled: () -> Unit = {},
    onChangeLayout: (() -> Unit)? = null,
    layoutNotice: Int? = null,
) {
    val coroutineScope = rememberCoroutineScope()
    val navigationMutex = remember(controller) { Mutex() }
    val preferences by controller?.preferences?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(ReaderPreferences()) }
    val currentLocation by controller?.currentLocation?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf<ReaderLocation?>(null) }
    val currentNavigationEntryId by controller?.currentNavigationEntryId?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf<String?>(null) }
    val presentationProgress by controller?.presentationProgress?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf<Double?>(null) }
    val contentError by controller?.contentError?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf<ReaderError?>(null) }
    val comfort = controller?.comfort
    val comfortState = comfort?.state?.collectAsStateWithLifecycle()?.value
    val inputs = controller?.inputs
    LaunchedEffect(inputs, preferences) {
        if (comfort == null && inputs?.devices != null) {
            kotlinx.coroutines.delay(350)
            inputs.devices.upload(preferences)
        }
    }
    var detail by remember(controller) { mutableStateOf<ReaderDetail?>(null) }
    val textNavigation = controller?.textNavigation
    val tools = controller?.textTools
    var editor by remember(tools) { mutableStateOf<ReaderExcerptRequest?>(null) }
    val consulting = textNavigation?.visit?.collectAsStateWithLifecycle()?.value?.consulting == true
    val restoreWarning = contentError?.code == ReaderErrorCode.LocationRestoreFailed
    val displayedError = openError ?: contentError.takeUnless { restoreWarning }
    val resumeNotice by controller?.resumeNotice?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf<com.ermao.library.features.reader.application.ReaderResumeNotice?>(null) }
    val resumeActionFailed by controller?.resumeActionFailed?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(false) }
    val bookmarks by controller?.bookmarks?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(emptyList()) }
    val bookmarkSyncPending by controller?.bookmarkSyncPending?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(false) }

    val capabilities = controller?.capabilities ?: ReaderCapabilities.epub(
        supportsVolumeKeys = true,
        supportsCustomFonts = false,
    )
    var panel by remember(controller) { mutableStateOf<ReaderPanel?>(null) }
    var panelTrigger by remember { mutableStateOf<ReaderPanel?>(null) }
    val panelFocus = remember { ReaderPanel.entries.associateWith { FocusRequester() } }
    val morphology = controller?.morphology ?: ReaderMorphology.Reflowable
    var contentsState by remember(controller) {
        val initialEntries = controller?.tableOfContents.orEmpty()
        mutableStateOf<ReaderContentsLoadState>(
            if (controller?.morphology == ReaderMorphology.Reflowable) {
                ReaderContentsLoadState.NotRequested
            } else {
                ReaderContentsLoadState.Ready(flattenTableOfContents(initialEntries))
            },
        )
    }
    var adjacentChapters by remember(controller) { mutableStateOf(ReaderAdjacentChapters()) }
    val chapterStatus = preferences.epub.comfort.showChapter
    LaunchedEffect(controller, currentNavigationEntryId, controlsVisible, chapterStatus) {
        val activeController = controller
        adjacentChapters = if ((controlsVisible || chapterStatus) && activeController?.morphology == ReaderMorphology.Reflowable) {
            try {
                val entries = activeController.loadTableOfContents()
                if (contentsState is ReaderContentsLoadState.NotRequested) {
                    val rows = withContext(Dispatchers.Default) { flattenTableOfContents(entries) }
                    if (contentsState is ReaderContentsLoadState.NotRequested) contentsState = ReaderContentsLoadState.Ready(rows)
                }
                resolveAdjacentChapters(entries, currentNavigationEntryId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ReaderAdjacentChapters()
            }
        } else {
            ReaderAdjacentChapters()
        }
    }
    val nativeUnavailable = controller?.unavailableControls(preferences).orEmpty()
    val wideViewport = readerViewportIsWide()
    var preferencesFailure by remember(controller) { mutableStateOf<ReaderCommandRejected?>(null) }
    val applyUpdate: suspend (ReaderPreferences) -> Boolean = { updated ->
        val active = controller
        if (active == null) false else {
            val next = if (updated == ReaderPreferences()) updated else
                com.ermao.library.shared.modules.reader.mergeReaderPreferenceChanges(preferences, updated, active.preferences.value)
            val rejection = active.applyPreferences(next) as? ReaderCommandRejected
            preferencesFailure = rejection
            rejection == null
        }
    }
    val settingState: (ReaderSettingDefinition) -> ReaderSettingState = { setting ->
        ReaderSettingsCatalog.resolveReaderSetting(
                setting,
                morphology,
                capabilities,
                preferences,
                controller != null,
                nativeUnavailable,
                wideViewport,
            )
    }
    val negativeLetterSpacingEnabled = ReaderSettingsCatalog.resolveReaderControl(
        ReaderControl.NegativeLetterSpacing,
        morphology,
        capabilities,
        preferences,
        controller != null,
        nativeUnavailable,
    ) == ReaderControlAvailability.Available
    val inputMode = LocalInputModeManager.current
    val focusManager = LocalFocusManager.current
    val comic = controller as? ComicPageActions
    val guide = comic?.guide?.collectAsStateWithLifecycle()?.value
    val pageAuto = controller?.pdfAutomatic ?: comic?.automatic
    val playback = pageAuto?.state?.collectAsStateWithLifecycle()?.value ?: comfortState?.auto ?: AutoReading.Off
    val pdfReader = morphology == ReaderMorphology.Pdf
    val scrolling = if (pdfReader) preferences.pdf.flow == com.ermao.library.shared.modules.reader.ReaderPdfFlow.Continuous
        else preferences.comic.flow == ReaderReadingMode.ContinuousScroll
    val autoSeconds = if (pdfReader) preferences.pdf.turnSeconds else preferences.comic.turnSeconds
    val autoSpeed = if (pdfReader) preferences.pdf.scrollSpeed else preferences.comic.scrollSpeed
    val pdfPanel = (tools as? ReaderPdfTextTools)?.panel?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(controller, playback, controlsVisible, panel, detail, editor, pdfPanel) {
        if (!pdfReader || playback != AutoReading.Running) return@LaunchedEffect
        if (controlsVisible || panel != null || detail != null || editor != null || pdfPanel != null) pageAuto?.pause()
    }
    val comicTarget = comic?.pageTarget?.collectAsStateWithLifecycle()?.value
    val pdfBookmarkPages = remember(controller, bookmarks) {
        if (controller?.morphology == ReaderMorphology.Pdf) {
            bookmarks.mapNotNull { mark -> controller.pdfBookmarkPage(mark)?.let { mark.id to it } }.toMap()
        } else emptyMap()
    }
    val markedPages = remember(bookmarks) { bookmarks.mapNotNull { it.comicPage?.pageIndex }.toSet() }
    LaunchedEffect(panel, comicTarget, detail, editor != null, pdfPanel) {
        onPanelVisibilityChange(panel != null || comicTarget != null || editor != null || detail != null || pdfPanel != null)
        if (editor != null || detail != null) return@LaunchedEffect
        // Restore keyboard navigation without highlighting the last touch target.
        if (controlsVisible && inputMode.inputMode == InputMode.Keyboard) {
            panelTrigger?.let { panelFocus[it]?.requestFocus() }
        } else {
            focusManager.clearFocus()
        }
    }
    LaunchedEffect(guide != null) {
        if (guide != null) onControlsVisibleChange(false)
    }
    BackHandler(guide != null && panel == null && comicTarget == null && detail == null) {
        comic?.setGuided(false)
        onControlsVisibleChange(false)
    }
    BackHandler(panel != null) {
        if (detail != null) detail = null else panel = null
    }
    var pendingNavigationId by remember(controller) { mutableStateOf<String?>(null) }
    var navigationFailed by remember(controller) { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val restoreFailedMessage = stringResource(R.string.reader_error_location)
    LaunchedEffect(controller, restoreWarning) {
        if (restoreWarning && textNavigation == null) snackbarHostState.showFeedback(
            restoreFailedMessage, OperationFeedbackKind.Failure, duration = SnackbarDuration.Short,
        )
    }
    val speechState = controller?.speech?.display?.collectAsStateWithLifecycle()?.value?.state
    val speechFailure = speechState?.failure?.code
    val speechError = speechFailure?.let {
        stringResource(when (it) {
            "TTS_CONTENT" -> R.string.reader_tts_empty
            "TTS_READ" -> R.string.reader_tts_read_error
            "TTS_POSITION" -> R.string.reader_tts_position_error
            "TTS_VOICE" -> R.string.reader_tts_voice_error
            "TTS_NETWORK" -> R.string.reader_tts_network_error
            else -> R.string.reader_tts_engine_error
        })
    }
    LaunchedEffect(speechError) {
        if (speechError != null) snackbarHostState.showFeedback(
            speechError, OperationFeedbackKind.Failure, duration = SnackbarDuration.Short,
        )
    }
    val bookmarkAddedMessage = stringResource(R.string.reader_bookmark_added)
    val bookmarkRemovedMessage = stringResource(R.string.reader_bookmark_removed)
    val bookmarkFailure = stringResource(R.string.reader_bookmark_failed)
    val undoLabel = stringResource(R.string.undo_action)
    val seekFailedMessage = stringResource(R.string.reader_progress_seek_failed)
    val navigationFailedMessage = stringResource(R.string.reader_navigation_failed)
    val returnLabel = stringResource(R.string.reader_toc_restore)
    LaunchedEffect(textNavigation, consulting, returnLabel, navigationFailedMessage) {
        if (textNavigation == null || consulting) return@LaunchedEffect
        textNavigation.quickReturns.collectLatest { restore ->
            val result = snackbarHostState.showFeedback(
                message = returnLabel,
                kind = OperationFeedbackKind.Action,
                actionLabel = returnLabel,
                actionIcon = Icons.AutoMirrored.Filled.Undo,
            )
            if (result == SnackbarResult.ActionPerformed && !restore()) {
                snackbarHostState.showFeedback(navigationFailedMessage, OperationFeedbackKind.Failure)
            }
        }
    }
    val requestContents: () -> Unit = {
        val activeController = controller
        if (
            activeController != null &&
            contentsState !is ReaderContentsLoadState.Loading &&
            contentsState !is ReaderContentsLoadState.Ready
        ) {
            contentsState = ReaderContentsLoadState.Loading
            coroutineScope.launch {
                try {
                    val entries = activeController.loadTableOfContents()
                    val flattened = withContext(Dispatchers.Default) { flattenTableOfContents(entries) }
                    contentsState = ReaderContentsLoadState.Ready(flattened)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    contentsState = ReaderContentsLoadState.Failed
                }
            }
        }
    }
    fun showBookmarkUndo(message: String, undo: () -> Unit) {
        coroutineScope.launch {
            val result = snackbarHostState.showFeedback(
                message = message,
                kind = OperationFeedbackKind.Action,
                actionLabel = undoLabel,
                actionIcon = Icons.AutoMirrored.Filled.Undo,
            )
            if (result == SnackbarResult.ActionPerformed) undo()
        }
    }
    val toggleBookmark: () -> Unit = {
        controller?.let { activeController ->
            val change = activeController.toggleCurrentBookmark()
            if (change == null) {
                coroutineScope.launch { snackbarHostState.showFeedback(bookmarkFailure, OperationFeedbackKind.Failure) }
            } else showBookmarkUndo(if (change.added) bookmarkAddedMessage else bookmarkRemovedMessage) {
                activeController.undoBookmarkChange(change)
            }
        }
    }

    val toggleCurrentBookmark: () -> Unit = {
        if (tools == null) toggleBookmark() else tools.prepareBookmark(toggleBookmark)
    }
    fun openSearch(keyword: String? = null) {
        if (tools == null) return
        if (keyword != null) tools.search(ReaderSearchQuery(keyword), true)
        if (panel == null && controlsVisible) panelTrigger = ReaderPanel.Search
        detail = ReaderDetail.Search
    }
    fun showPassage() {
        detail = null
        focusManager.clearFocus()
        panel = null
        onControlsVisibleChange(false)
    }
    fun reportFailure(message: String) {
        coroutineScope.launch { snackbarHostState.showFeedback(message, OperationFeedbackKind.Failure) }
    }
    val speaking = speechState?.playbackState in listOf(TtsPlaybackState.Playing, TtsPlaybackState.Starting, TtsPlaybackState.Ready)
    fun openAuto() {
        pageAuto?.pause()
        detail = ReaderDetail.Auto
    }
    if (controller != null && inputs != null) {
        ReaderWindowLight(inputs.brightness.collectAsStateWithLifecycle().value)
        LaunchedEffect(speaking, controlsVisible, editor, panel, consulting, detail) {
            if (speaking || detail != null || controlsVisible || editor != null || panel != null || consulting) comfort?.pause()
        }
        val dispatch by rememberUpdatedState<(String) -> Unit> { value ->
            if (value != "auto") { comfort?.pause(); pageAuto?.pause() }
            when (value) {
                "menu" -> onControlsVisibleChange(!controlsVisible)
                "next" -> controller.goNext()
                "previous" -> controller.goPrevious()
                "bookmark" -> toggleCurrentBookmark()
                "search" -> if (tools != null) openSearch() else onControlsVisibleChange(true)
                "auto" -> when {
                    speaking -> openAuto()
                    playback == AutoReading.Running -> pageAuto?.pause() ?: comfort?.pause()
                    else -> { showPassage(); pageAuto?.start() ?: comfort?.start() }
                }
                "contents", "appearance", "settings", "notes" -> {
                    onControlsVisibleChange(true)
                    panel = when (value) {
                        "contents" -> { requestContents(); ReaderPanel.Contents }
                        "appearance" -> ReaderPanel.Appearance
                        "settings" -> ReaderPanel.Settings
                        else -> ReaderPanel.Bookmarks
                    }
                }
            }
        }
        LaunchedEffect(inputs) { inputs.actions.collect { dispatch(it) } }
    }
    val missingNote = stringResource(R.string.reader_notes_unknown_note)
    val missingText = stringResource(R.string.reader_notes_no_location)
    fun visitAnnotation(id: String, value: com.ermao.library.shared.modules.reader.ReaderAnnotation) {
        if (tools?.previewNote(value) == true) showPassage()
        else {
            editor = ReaderExcerptRequest(ReaderExcerptAction.Edit, value, id)
            if (value.anchor.edition == tools?.edition) reportFailure(missingText)
        }
    }
    LaunchedEffect(searchRequested) {
        if (searchRequested) { openSearch(); searchHandled() }
    }
    LaunchedEffect(initialNoteId, tools, opening) {
        if (opening || tools == null || initialNoteId == null) return@LaunchedEffect
        val value = tools.lookup(initialNoteId)
        if (value == null) reportFailure(missingNote) else visitAnnotation(initialNoteId, value)
        onNoteHandled()
    }
    KeepScreenAwake(preferences.interaction.keepScreenAwake)
    val reflowableText = morphology == ReaderMorphology.Reflowable && capabilities.supportsWritingMode
    val presentation = preferences
    val systemDark = isSystemInDarkTheme()
    val effectiveTheme = if (reflowableText) ReaderStyleLibrary.theme(presentation, systemDark)
        else preferences.appearance.resolvedTheme(systemDark)
    if (morphology == ReaderMorphology.Pdf) {
        androidx.compose.runtime.SideEffect { controller?.updatePdfSystemTheme(systemDark) }
    }
    val custom = ReaderStyleLibrary.active(presentation.epub.personal, effectiveTheme)
        .takeIf { reflowableText && !preferences.appearance.eInk }
    ReaderWarmPageTheme(effectiveTheme, preferences.appearance.eInk, custom) {
        if (comic != null && comicTarget != null) {
            androidx.compose.runtime.key(comic, comicTarget) {
                ComicPageTools(comic, comicTarget, title,
                    comicVolumes?.downloadable?.size ?: 0, onComicDownloads, onComicCover)
            }
        }
        val colors = WarmPageThemeValues.colors
        val canvas = if (guide == null) colors.canvas else Color.Black
        ReaderSystemBarAppearance(canvas)
        val pagePaper = androidx.compose.runtime.key(comfortState?.assetRevision) {
            rememberReaderPagePaper(
                presentation, custom, controller?.styleAssets, reflowableText && !preferences.appearance.eInk,
            )
        }
        Box(Modifier.fillMaxSize().background(canvas)) {
            ReaderPaperBackdrop(pagePaper, Modifier.matchParentSize())
        }
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
            val requestedPageWidth = when (morphology) {
                ReaderMorphology.Reflowable -> presentation.epub.pageWidth
                ReaderMorphology.Comic -> preferences.comic.pageWidth
                ReaderMorphology.Pdf -> preferences.pdf.pageWidth
            }.dp
            val width = if (guide == null && maxWidth > 640.dp) minOf(maxWidth, requestedPageWidth) else maxWidth
            val design = presentation.epub.design
            val insets = design.takeIf { it.customMargins && reflowableText }
            val gutter = ((insets?.marginLeft ?: 0) + (insets?.marginRight ?: 0)).dp
            val navigatorWidth = if (reflowableText) minOf(width, ReaderStyleLibrary.lineMeasure(
                width.value.toDouble(), presentation.epub.fontSize, design.optimalLineLength,
                presentation.epub.spreadMode.wireValue == "double" && presentation.epub.flow.wireValue == "paginated",
                design.columnGap,
            ).dp + gutter) else width
            val autoActive = playback != AutoReading.Off && !speaking
            // Resizing the PDF viewport rebuilds the strip and drops the pages already on screen.
            val overlayPdfBar = autoActive && pdfReader && scrolling
            val pdfVoice = controller?.speech?.takeIf {
                pdfReader && (speaking || speechState?.playbackState == TtsPlaybackState.Paused)
            }
            AndroidView(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxHeight()
                    .width(navigatorWidth)
                    .absolutePadding(
                        left = (insets?.marginLeft ?: 0).dp, top = (insets?.marginTop ?: 0).dp,
                        right = (insets?.marginRight ?: 0).dp, bottom = (insets?.marginBottom ?: 0).dp,
                    )
                    .then(if ((autoActive && !overlayPdfBar) || pdfVoice != null) {
                        Modifier.navigationBarsPadding().padding(bottom = 56.dp)
                    } else Modifier)
                    .padding(bottom = if (!autoActive && morphology == ReaderMorphology.Reflowable) {
                        androidx.compose.ui.res.dimensionResource(R.dimen.reader_text_footer_padding)
                    } else 0.dp)
                    .pointerInput(comfort) {
                        if (comfort != null) awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                            comfort.beginContentPress()
                        }
                    }
                    .testTag(READER_NAVIGATOR_TEST_TAG),
                factory = { context ->
                    FragmentContainerView(context).apply {
                        id = READER_NAVIGATOR_CONTAINER_ID
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        // FragmentManager can only attach after AndroidView has inserted this
                        // container into the Activity hierarchy. The factory callback runs too
                        // early and races fast local MOBI opens.
                        post(onNavigatorContainerReady)
                    }
                },
            )

            // Keep the FragmentContainerView mounted for retry, but remove all PDF controls and previews.
            if (morphology == ReaderMorphology.Pdf && displayedError != null) {
                ReaderOpenError(displayedError, onClose, onRetryOpen, onReadFromStart)
                return@BoxWithConstraints
            }
            if (controller != null) {
                Box(Modifier.size(1.dp).alpha(0f).testTag(READER_READY_TEST_TAG))
            }

            if (guide == null && !controlsVisible && controller != null && !consulting) {
                val auto = autoActive && editor == null
                if (pageAuto != null && playback == AutoReading.Running) {
                    // Only the page intercepts the first press. The bar above it remains interactive.
                    Box(Modifier.fillMaxSize().pointerInput(pageAuto) {
                        awaitEachGesture {
                            awaitFirstDown().consume()
                            pageAuto.pause()
                        }
                    })
                }
                ReaderPassiveStatus(
                    playback = if (pdfVoice != null && speechState != null) { {
                        ReaderPdfSpeechBar(pdfVoice, speechState.playbackState)
                    } } else if (auto) { {
                        if (pageAuto != null) {
                            val owner = pageAuto
                            ReaderAutoBar(playback, scrolling, autoSeconds, { owner.clock.remainingMs(autoSeconds) },
                                { if (playback == AutoReading.Running) owner.pause() else owner.start() },
                                ::openAuto, owner::stop)
                        } else if (comfort != null && comfortState != null) {
                            ReaderAutoBar(playback, comfortState.scrolling, comfortState.seconds, comfort::remainingMs,
                                { if (playback == AutoReading.Running) comfort.pause() else comfort.start() },
                                ::openAuto, comfort::stop)
                        }
                    } } else null,
                    title = title.takeIf { preferences.epub.comfort.showTitle },
                    chapter = if (chapterStatus) (contentsState as? ReaderContentsLoadState.Ready)?.entries
                        ?.firstOrNull { it.entry.id == currentNavigationEntryId }?.entry?.title
                        ?: positionLabel(currentLocation) else null,
                    currentLocation = currentLocation,
                    presentationProgress = presentationProgress,
                    preferences = preferences,
                    lastPageIndex = controller.pdfPageCount?.minus(1) ?: controller.tableOfContents.lastIndex,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .then(if (auto && overlayPdfBar) Modifier.background(colors.surface) else Modifier),
                )
            }

            comfortState?.image?.let { ReaderIllustration(it) { comfort.image(null) } }
            if (inputs != null && guide == null) {
                if (!controlsVisible && preferences.epub.comfort.zones.isNotEmpty() && "menu" !in preferences.epub.comfort.zones) {
                    IconButton({ onControlsVisibleChange(true) }, Modifier.align(Alignment.TopEnd)
                        .windowInsetsPadding(WindowInsets.statusBars).testTag("reader-comfort-menu")) {
                        Icon(Icons.Default.Menu, stringResource(R.string.reader_comfort_menu))
                    }
                }
            }
            val parentTitle = when (panel) {
                ReaderPanel.Settings -> R.string.reader_settings_title
                ReaderPanel.Appearance -> R.string.reader_appearance
                ReaderPanel.Contents -> R.string.reader_contents_title
                ReaderPanel.Bookmarks -> R.string.reader_notes
                else -> null
            }
            if (detail == ReaderDetail.Auto && (pageAuto != null || comfortState != null)) {
                val active = playback != AutoReading.Off
                ReaderAutoSheet(
                    preferences, comic != null, pdfReader, active, speaking,
                    initialScrolling = if (pageAuto != null) scrolling else if (active) comfortState?.scrolling == true else preferences.scrolls(),
                    initialSeconds = if (comfortState != null && !active) preferences.epub.comfort.turnSeconds else comfortState?.seconds ?: autoSeconds,
                    initialSpeed = if (comfortState != null && !active) preferences.epub.comfort.scrollSpeed else comfortState?.speed?.roundToInt() ?: autoSpeed,
                    apply = applyUpdate,
                    start = { nextScrolling, seconds, speed ->
                        showPassage()
                        if (pageAuto != null) {
                            if (nextScrolling != scrolling) pageAuto.clock.reset()
                            pageAuto.start()
                        } else comfort?.start(nextScrolling, seconds, speed.toFloat())
                    },
                    parent = parentTitle,
                ) { detail = null }
            } else if (detail == ReaderDetail.Input && inputs != null) {
                ReaderBindingsSheet(preferences, comfortState?.failedSave == true || preferencesFailure != null, morphology = morphology,
                    onChange = { updated -> coroutineScope.launch { applyUpdate(updated) } },
                    dismiss = { detail = null })
            }
            ReaderControlsVisibility(controlsVisible, preferences) {
                ReaderControlOverlay(
                    guide = guide,
                    comicVolumes = comicVolumes,
                    loadComicPreview = loadComicPreview,
                    title = title,
                    controller = controller,
                    location = currentLocation,
                    presentationProgress = presentationProgress,
                    preferences = preferences,
                    adjacentChapters = adjacentChapters,
                    panel = panel,
                    onDismissPanel = { panel = null },
                    panelContent = { positioningReady ->
                        when (panel) {
                            ReaderPanel.Contents -> ReaderContentsPanel(
                                markedPages = markedPages,
                                loadComicPreview = loadComicPreview,
                                state = contentsState,
                                navigation = controller?.textNavigation,
                                tools = tools,
                                volumes = volumes,
                                comicVolumes = comicVolumes,
                                onComicVolume = onComicVolume,
                                presentationProgress = presentationProgress,
                                morphology = morphology,
                                currentLocation = currentLocation,
                                currentEntryId = currentNavigationEntryId,
                                pdfController = controller,
                                positioningReady = positioningReady,
                                pendingEntryId = pendingNavigationId,
                                navigationFailed = navigationFailed,
                                onRetry = requestContents,
                                onSelect = { entry ->
                                    controller?.let { activeController ->
                                        coroutineScope.launch {
                                            navigationMutex.withLock {
                                                pendingNavigationId = entry.id
                                                navigationFailed = false
                                                val result = activeController.navigateTo(entry)
                                                if (result is ReaderNavigationCompleted) {
                                                    panel = null
                                                    if (activeController.textNavigation?.visit?.value?.consulting == true) onControlsVisibleChange(false)
                                                } else {
                                                    navigationFailed = true
                                                }
                                                pendingNavigationId = null
                                            }
                                        }
                                    }
                                },
                                onDismiss = { panel = null },
                            )
                            ReaderPanel.Search -> Unit
                            ReaderPanel.Bookmarks -> ReaderNotesPanel(
                                tools = tools,
                                onOpen = ::visitAnnotation,
                                onEdit = { id, value -> editor = ReaderExcerptRequest(ReaderExcerptAction.Edit, value, id) },
                                onRename = { id, name -> controller?.renameBookmark(id, name) == true },
                                capabilities = capabilities,
                                morphology = morphology,
                                bookmarks = bookmarks,
                                currentLocation = currentLocation,
                                pdfBookmarkPages = pdfBookmarkPages,
                                bookmarkActive = if (currentLocation is PdfReaderLocation)
                                    (currentLocation as PdfReaderLocation).pageIndex in pdfBookmarkPages.values
                                else currentBookmark(bookmarks, currentLocation),
                                syncPending = bookmarkSyncPending,
                                navigationFailed = navigationFailed,
                                onToggleBookmark = toggleCurrentBookmark,
                                onJump = { bookmarkId ->
                                    navigationFailed = controller?.goToBookmark(bookmarkId) != true
                                    if (!navigationFailed) { if (tools != null) showPassage() else panel = null }
                                },
                                onRemove = { bookmarkId ->
                                    controller?.let { activeController ->
                                        val removed = activeController.removeBookmark(bookmarkId)
                                        if (!removed) {
                                            coroutineScope.launch { snackbarHostState.showFeedback(bookmarkFailure, OperationFeedbackKind.Failure) }
                                        } else showBookmarkUndo(bookmarkRemovedMessage) {
                                            activeController.undoBookmarkRemoval(bookmarkId)
                                        }
                                    }
                                },
                                snackbarHostState = snackbarHostState,
                                onDismiss = { panel = null },
                            )
                            ReaderPanel.Appearance,
                            ReaderPanel.Settings -> ReaderPreferencePanel(
                                controller = controller,
                                speech = controller?.speech,
                                onStartPdfSpeech = {
                                    panel = null
                                    onControlsVisibleChange(false)
                                    controller?.playTts()
                                },
                                onChangeLayout = onChangeLayout,
                                layoutNotice = layoutNotice,
                                panel = panel ?: ReaderPanel.Settings,
                                preferences = preferences,
                                morphology = controller?.morphology ?: ReaderMorphology.Reflowable,
                                settingState = settingState,
                                negativeLetterSpacingEnabled = negativeLetterSpacingEnabled,
                                failure = preferencesFailure,
                                detail = detail, open = { detail = it },
                                onUpdate = { updated -> coroutineScope.launch { applyUpdate(updated) } },
                                applyDevice = applyUpdate,
                                onReset = {
                                    coroutineScope.launch {
                                        preferencesFailure = controller?.resetPreferences() as? ReaderCommandRejected
                                    }
                                },
                                onDismiss = { panel = null },
                            )
                            null -> Unit
                        }
                    },
                    onAuto = ::openAuto,
                    speechPhase = speechState?.playbackState?.takeUnless { consulting },
                    onToggleSpeech = {
                        panel = null
                        controller?.let { reader ->
                            when (reader.speech?.display?.value?.state?.playbackState) {
                                TtsPlaybackState.Playing, TtsPlaybackState.Ready, TtsPlaybackState.Starting -> reader.stopTts()
                                else -> reader.playTts()
                            }
                        }
                    },
                    onClose = {
                        if (guide != null) {
                            comic.setGuided(false)
                            onControlsVisibleChange(false)
                        } else coroutineScope.launch { navigationMutex.withLock { onClose() } }
                    },
                    panelFocus = panelFocus,
                    onPanel = select@{
                        if (it == ReaderPanel.Search) {
                            openSearch()
                            return@select
                        }
                        detail = null
                        val nextPanel = if (panel == it) null else it
                        if (nextPanel != null) panelTrigger = nextPanel
                        if (nextPanel == ReaderPanel.Contents) {
                            navigationFailed = false
                            requestContents()
                        }
                        panel = nextPanel
                    },
                    onSeek = { target ->
                        val moved = controller?.goToTotalProgression(target) == true
                        if (!moved) {
                            coroutineScope.launch {
                                snackbarHostState.showFeedback(seekFailedMessage, OperationFeedbackKind.Failure, duration = SnackbarDuration.Short)
                            }
                        }
                        moved
                    },
                    onNavigateChapter = { entry ->
                        controller?.let { activeController ->
                            coroutineScope.launch {
                                navigationMutex.withLock {
                                    if (activeController.navigateTo(entry) !is ReaderNavigationCompleted) {
                                        snackbarHostState.showFeedback(
                                            navigationFailedMessage, OperationFeedbackKind.Failure,
                                            duration = SnackbarDuration.Short,
                                        )
                                    }
                                }
                            }
                        }
                    },
                    onHide = { onControlsVisibleChange(false) },
                )
            }

            if (volumes != null && textNavigation != null) {
                ReaderVolumeFailure(volumes)
            }
            if (panel == null && textNavigation != null) {
                ReaderJourneyControls(controller, textNavigation, controlsVisible, Modifier.align(Alignment.BottomCenter),
                    results = { openSearch() }) {
                    onControlsVisibleChange(true)
                    requestContents()
                    panel = ReaderPanel.Contents
                }
            }
            if (tools is ReaderPdfTextTools) ReaderPdfTextPanel(tools, controller)
            if (tools != null) ReaderExcerptHost(
                tools, editor, snackbarHostState, pagePaper, parentTitle, onEditor = { editor = it },
                onSearch = { openSearch(it) }, onLocate = { showPassage() },
            )
            if (detail == ReaderDetail.Search && tools != null) {
                ReaderBookSearch(tools, snackbarHostState,
                    onResult = {
                        if (tools.previewResult(it)) { editor = null; showPassage() } else reportFailure(missingText)
                    },
                    parent = if (editor != null) R.string.reader_notes_edit else parentTitle,
                    close = { detail = null })
            }
            resumeNotice?.takeUnless { consulting }?.let { notice ->
                ReaderResumeNoticeCard(
                    notice = notice,
                    actionFailed = resumeActionFailed,
                    onReturn = { controller?.returnToResumeNotice() },
                    onDismiss = { controller?.dismissResumeNotice() },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }

            when {
                displayedError != null -> ReaderOpenError(
                    displayedError,
                    onClose,
                    onRetryOpen,
                    onReadFromStart,
                )
                opening -> ReaderOpeningIndicator()
            }

            if (panel == null && detail == null) {
                WarmPageSnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(
                            start = 16.dp,
                            end = 16.dp,
                            bottom = if (controlsVisible) 112.dp else 16.dp,
                        ),
                )
            }
        }

    }
}

@Composable
private fun ReaderResumeNoticeCard(
    notice: com.ermao.library.features.reader.application.ReaderResumeNotice,
    actionFailed: Boolean,
    onReturn: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WarmPageThemeValues.colors
    val readAt = remember(notice.capturedAtEpochMillis) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(notice.capturedAtEpochMillis))
    }
    val position = notice.pageNumber?.let { stringResource(R.string.reader_page_number, it) }
        ?: notice.chapterLabel?.takeIf(String::isNotBlank)
        ?: stringResource(R.string.reader_progress_percent, notice.percent.roundToInt())
    Surface(
        modifier = modifier
            .navigationBarsPadding()
            .padding(16.dp)
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = colors.surface,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 4.dp,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    stringResource(R.string.reader_resume_prompt, readAt, position),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textPrimary,
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Close, stringResource(R.string.reader_resume_dismiss))
                }
            }
            if (actionFailed) {
                Text(
                    stringResource(R.string.reader_resume_return_failed),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedButton(onClick = onReturn) {
                Icon(Icons.Outlined.Restore, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.reader_resume_return))
            }
        }
    }
}

@Composable
private fun ComicDirectionMenu(comic: ComicPageActions, direction: ReaderComicDirection) {
    var expanded by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val label = stringResource(R.string.reader_comic_guide_direction)
    Box {
        ReaderPanelIconButton(
            label, settingIcon("comicDirection"), Modifier.testTag("reader-comic-guide-direction"),
            tint = WarmPageThemeValues.colors.textPrimary,
        ) { expanded = true }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            Text(label, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = WarmPageThemeValues.typography.caption)
            ReaderComicDirection.entries.forEach { value ->
                DropdownMenuItem(
                    text = { Text(stringResource(if (value == ReaderComicDirection.LeftToRight)
                        R.string.reader_comic_guide_ltr else R.string.reader_comic_guide_rtl)) },
                    trailingIcon = { if (direction == value) Icon(Icons.Filled.Check, null) },
                    modifier = Modifier.semantics { selected = direction == value },
                    onClick = {
                        expanded = false
                        if (direction != value && !comic.setDefaultDirection(value)) {
                            android.widget.Toast.makeText(context, R.string.reader_preferences_save_failed, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ReaderControlOverlay(
    guide: ComicGuidedPage?,
    comicVolumes: ComicVolumeNavigation?,
    loadComicPreview: ComicPreviewLoader,
    title: String,
    controller: ReaderScreenController?,
    location: ReaderLocation?,
    presentationProgress: Double?,
    preferences: ReaderPreferences,
    adjacentChapters: ReaderAdjacentChapters,
    panel: ReaderPanel?,
    onDismissPanel: () -> Unit,
    panelContent: @Composable (Boolean) -> Unit,
    speechPhase: TtsPlaybackState?,
    onAuto: () -> Unit,
    onToggleSpeech: () -> Unit,
    panelFocus: Map<ReaderPanel, FocusRequester>,
    onClose: () -> Unit,
    onPanel: (ReaderPanel) -> Unit,
    onSeek: (Double) -> Boolean,
    onNavigateChapter: (ReaderTocEntry) -> Unit,
    onHide: () -> Unit,
) {
    val colors = WarmPageThemeValues.colors
    val centerTapInteraction = remember { MutableInteractionSource() }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .align(Alignment.Center)
                .then(
                    if (panel == null) {
                        Modifier.fillMaxWidth(0.34f).fillMaxHeight()
                    } else {
                        Modifier.fillMaxSize()
                    },
                )
                .clickable(
                    interactionSource = centerTapInteraction,
                    indication = null,
                    onClick = if (panel == null) onHide else onDismissPanel,
                ),
        )

        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .fillMaxWidth(),
            color = colors.surfaceRaised,
            contentColor = colors.textPrimary,
            shape = RoundedCornerShape(WarmPageThemeValues.radii.task),
            border = if (LocalReaderEInk.current) BorderStroke(WarmPageThemeValues.components.dividerThickness, colors.divider) else null,
            shadowElevation = if (LocalReaderEInk.current) 0.dp else WarmPageThemeValues.spacing.half / 2,
        ) {
            Row(
                Modifier.heightIn(min = 52.dp).padding(horizontal = WarmPageThemeValues.spacing.half),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(
                        if (guide != null) R.string.reader_comic_guide_exit else R.string.reader_close,
                    ))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = WarmPageThemeValues.typography.callout.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                    )
                    if (guide != null) {
                        val stop = when {
                            guide.panel == null -> stringResource(R.string.reader_comic_guide)
                            guide.panels.size == 1 -> stringResource(R.string.reader_comic_guide_whole)
                            else -> stringResource(R.string.reader_comic_guide_position, guide.index + 1, guide.panels.size)
                        }
                        Text(
                            stringResource(R.string.reader_comic_page, guide.page + 1) + " · " + stop,
                            modifier = Modifier.testTag("reader-comic-guide-position"),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = WarmPageThemeValues.typography.caption, color = colors.textSecondary,
                        )
                    }
                }
                val morphology = controller?.morphology ?: ReaderMorphology.Reflowable
                for (action in ReaderNavigationPolicy.toolbarActions(morphology, guide != null)) {
                    when (action) {
                        ReaderToolbarAction.Search -> if (controller?.textTools != null) {
                            IconButton(
                                onClick = { onPanel(ReaderPanel.Search) },
                                modifier = Modifier.focusRequester(panelFocus.getValue(ReaderPanel.Search)).testTag("reader-search"),
                            ) {
                                Icon(Icons.Filled.Search, stringResource(R.string.reader_notes_search))
                            }
                        }
                        ReaderToolbarAction.Guide -> if (controller is ComicPageActions) {
                            ReaderPanelIconButton(
                                stringResource(if (guide == null) R.string.reader_comic_guide else R.string.reader_comic_guide_exit),
                                Icons.Filled.CenterFocusStrong,
                                Modifier.testTag("reader-comic-guide").semantics { selected = guide != null },
                                tint = if (guide != null) colors.actionAccent else colors.textPrimary,
                            ) {
                                controller.setGuided(guide == null)
                                onHide()
                            }
                        }
                        ReaderToolbarAction.Direction -> if (controller is ComicPageActions && controller.canSetDefaultDirection) {
                            ComicDirectionMenu(controller, preferences.comic.direction)
                        }
                        ReaderToolbarAction.AutoRead -> if (controller?.comfort != null || controller?.pdfAutomatic != null || controller is ComicPageActions) {
                            IconButton(onAuto, Modifier.testTag("reader-auto-open")) {
                                Icon(Icons.Default.Timer, stringResource(R.string.reader_comfort_auto))
                            }
                        }
                        ReaderToolbarAction.Pairing -> if (location is ComicReaderLocation && controller != null &&
                            preferences.comic.flow == ReaderReadingMode.Paged &&
                            preferences.comic.spreadMode == com.ermao.library.shared.modules.reader.ReaderComicSpreadMode.Double
                        ) {
                            val singles = controller.comicSingles?.collectAsStateWithLifecycle()?.value.orEmpty()
                            val marked = location.pageIndex in singles
                            var failed by remember(location.pageIndex) { mutableStateOf(false) }
                            ReaderPanelIconButton(
                                stringResource(if (marked) R.string.reader_comic_pair_undo else R.string.reader_comic_pair_single, location.pageIndex + 1),
                                settingIcon(if (marked) "comicSpread" else "Pages"),
                                Modifier.testTag("reader-comic-pairing").semantics { selected = marked },
                                tint = if (marked) colors.actionAccent else colors.textPrimary,
                            ) { failed = !controller.toggleComicSingle(location.pageIndex) }
                            if (failed) {
                                val context = androidx.compose.ui.platform.LocalContext.current
                                LaunchedEffect(Unit) {
                                    android.widget.Toast.makeText(context, R.string.reader_preferences_save_failed, android.widget.Toast.LENGTH_SHORT).show()
                                    failed = false
                                }
                            }
                        }
                        ReaderToolbarAction.Speech -> if (speechPhase != null) {
                            val preparing = speechPhase == TtsPlaybackState.Ready || speechPhase == TtsPlaybackState.Starting
                            val playing = speechPhase == TtsPlaybackState.Playing
                            val paused = speechPhase == TtsPlaybackState.Paused
                            IconButton(
                                onClick = onToggleSpeech,
                                enabled = preparing || playing || location != null,
                                modifier = Modifier.testTag(when {
                                    preparing -> "reader-tts-cancel"
                                    playing -> "reader-tts-stop"
                                    else -> "reader-tts-open"
                                }),
                            ) {
                                when {
                                    preparing -> Icon(Icons.Filled.Close, stringResource(R.string.reader_speech_cancel))
                                    playing -> Icon(Icons.Filled.Stop, stringResource(R.string.reader_speech_stop))
                                    paused -> Icon(Icons.Filled.PlayArrow, stringResource(R.string.reader_speech_resume))
                                    else -> Icon(Icons.Filled.Headphones, stringResource(R.string.reader_speech_start))
                                }
                            }
                        }
                        ReaderToolbarAction.Recognize -> {
                            val pdf = controller?.textTools as? ReaderPdfTextTools
                            if (pdf != null) {
                                IconButton({ controller.stopTts(); controller.pdfAutomatic?.pause(); pdf.recognize() },
                                    Modifier.testTag("reader-pdf-scan")) {
                                    Icon(Icons.Outlined.DocumentScanner, stringResource(R.string.reader_comic_text))
                                }
                            }
                        }
                        ReaderToolbarAction.Tools -> if (controller is ComicPageActions) {
                            IconButton({ controller.openPageTools() }) {
                                Icon(Icons.Filled.MoreVert, stringResource(R.string.reader_comic_tools))
                            }
                        }
                    }
                }
            }
        }

        ReaderBottomConsole(
            comicVolumes,
            loadComicPreview,
            controller,
            location,
            presentationProgress,
            preferences,
            adjacentChapters,
            panel = panel,
            panelContent = panelContent,
            onPanel,
            onSeek,
            onNavigateChapter,
            panelFocus,
            Modifier.fillMaxSize(),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ReaderBottomConsole(
    comicVolumes: ComicVolumeNavigation?,
    loadComicPreview: ComicPreviewLoader,
    controller: ReaderScreenController?,
    currentLocation: ReaderLocation?,
    presentationProgress: Double?,
    preferences: ReaderPreferences,
    adjacentChapters: ReaderAdjacentChapters,
    panel: ReaderPanel?,
    panelContent: @Composable (Boolean) -> Unit,
    onPanel: (ReaderPanel) -> Unit,
    onSeek: (Double) -> Boolean,
    onNavigateChapter: (ReaderTocEntry) -> Unit,
    panelFocus: Map<ReaderPanel, FocusRequester>,
    modifier: Modifier = Modifier,
) {
    val colors = WarmPageThemeValues.colors
    val tipTheme = if (controller?.morphology == ReaderMorphology.Reflowable && !preferences.appearance.eInk)
        ReaderStyleLibrary.active(preferences.epub.personal, ReaderStyleLibrary.theme(preferences, isSystemInDarkTheme()))
    else null
    val totalProgression = readerTotalProgression(
        currentLocation,
        controller?.pdfPageCount?.minus(1) ?: controller?.tableOfContents.orEmpty().lastIndex,
        presentationProgress,
    )
    var sliderProgress by remember { mutableFloatStateOf(totalProgression?.toFloat() ?: 0f) }
    var dragging by remember { mutableStateOf(false) }
    var pendingSeekOrigin by remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(totalProgression, dragging, pendingSeekOrigin) {
        if (dragging) return@LaunchedEffect
        val origin = pendingSeekOrigin
        if (origin == null || totalProgression == null || abs(totalProgression - origin) > 0.0001) {
            sliderProgress = totalProgression?.toFloat() ?: 0f
            pendingSeekOrigin = null
        }
    }
    LaunchedEffect(pendingSeekOrigin) {
        if (pendingSeekOrigin == null) return@LaunchedEffect
        delay(PROGRESS_SEEK_FEEDBACK_TIMEOUT_MILLIS)
        sliderProgress = totalProgression?.toFloat() ?: 0f
        pendingSeekOrigin = null
    }
    val progressDescription = stringResource(R.string.reader_progress_slider)
    val comicStart = controller?.atComicStart?.collectAsStateWithLifecycle()?.value ?: false
    val comicEnd = controller?.atComicEnd?.collectAsStateWithLifecycle()?.value ?: (currentLocation is ComicReaderLocation && totalProgression == 1.0)
    val seekEnabled = controller != null && currentLocation != null && totalProgression != null &&
        controller.pdfPageCount != 1 &&
        (currentLocation !is ComicReaderLocation || controller.tableOfContents.size > 1 ||
            (preferences.comic.flow == ReaderReadingMode.ContinuousScroll && !(comicStart && comicEnd)))
    val rtl = controller?.physicalTurn(ReaderPhysicalHorizontalSide.Left, preferences) == ReaderPageTurnDirection.Next
    val reflowable = controller?.morphology == ReaderMorphology.Reflowable
    val leftChapter = if (rtl) adjacentChapters.next else adjacentChapters.previous
    val rightChapter = if (rtl) adjacentChapters.previous else adjacentChapters.next
    val goLeft: () -> Unit = {
        if (reflowable) leftChapter?.let(onNavigateChapter)
        else if (rtl) controller.goNext() else controller?.goPrevious()
    }
    val goRight: () -> Unit = {
        if (reflowable) rightChapter?.let(onNavigateChapter)
        else if (rtl) controller.goPrevious() else controller?.goNext()
    }
    val previousDescription = if (reflowable) R.string.reader_previous_chapter else R.string.reader_previous
    val nextDescription = if (reflowable) R.string.reader_next_chapter else R.string.reader_next
    val leftDescription = if (rtl) nextDescription else previousDescription
    val rightDescription = if (rtl) previousDescription else nextDescription
    val canAdvance = !comicEnd || comicVolumes?.next != null
    val canReturn = !comicStart || comicVolumes?.previous != null
    val leftEnabled = controller != null && when {
        reflowable -> leftChapter != null
        rtl -> canAdvance
        else -> canReturn
    }
    val rightEnabled = controller != null && when {
        reflowable -> rightChapter != null
        rtl -> canReturn
        else -> canAdvance
    }

    val navigationTabs: @Composable () -> Unit = {
        Row(
            Modifier
                .fillMaxWidth()
                .height(READER_NAVIGATION_HEIGHT)
                .padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            ReaderNavAction(
                Icons.AutoMirrored.Outlined.FormatListBulleted,
                R.string.reader_table_of_contents,
                READER_CONTENTS_TEST_TAG,
                focusRequester = panelFocus.getValue(ReaderPanel.Contents),
                selected = panel == ReaderPanel.Contents,
            ) { onPanel(ReaderPanel.Contents) }
            ReaderNavAction(
                if (controller?.textTools != null || controller?.morphology == ReaderMorphology.Reflowable) Icons.Outlined.EditNote else Icons.Outlined.Bookmark,
                if (controller?.textTools != null || controller?.morphology == ReaderMorphology.Reflowable) R.string.reader_notes else R.string.reader_bookmarks,
                "reader-notes",
                focusRequester = panelFocus.getValue(ReaderPanel.Bookmarks),
                selected = panel == ReaderPanel.Bookmarks,
            ) { onPanel(ReaderPanel.Bookmarks) }
            ReaderNavAction(
                Icons.Outlined.Palette,
                R.string.reader_appearance,
                "reader-appearance",
                focusRequester = panelFocus.getValue(ReaderPanel.Appearance),
                enabled = controller?.capabilities?.supportsTheme == true,
                selected = panel == ReaderPanel.Appearance,
            ) { onPanel(ReaderPanel.Appearance) }
            ReaderNavAction(
                Icons.Outlined.Settings,
                R.string.reader_settings,
                READER_SETTINGS_TEST_TAG,
                focusRequester = panelFocus.getValue(ReaderPanel.Settings),
                selected = panel == ReaderPanel.Settings,
                contentDescriptionResource = R.string.reader_settings_accessibility,
            ) { onPanel(ReaderPanel.Settings) }
        }
    }

    val hasPanel by rememberUpdatedState(panel != null)
    val sheetState = rememberStandardBottomSheetState(
        confirmValueChange = { target -> target != SheetValue.Expanded || hasPanel },
    )
    val scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheetState)
    val sheetScope = rememberCoroutineScope()
    val textPanel = controller?.textTools != null && panel == ReaderPanel.Bookmarks
    LaunchedEffect(panel == null, textPanel) {
        if (panel == null) sheetState.partialExpand()
        else if (textPanel) sheetState.expand()
    }
    val navigation = WindowInsets.navigationBarsIgnoringVisibility
    val bottomInset = with(LocalDensity.current) { navigation.getBottom(this).toDp() }
    BoxWithConstraints(
        modifier.windowInsetsPadding(navigation.only(WindowInsetsSides.Horizontal))
            .then(if (textPanel) Modifier.imePadding() else Modifier),
    ) {
        val compactHeight = READER_HOME_CONTENT_HEIGHT + 1.dp + READER_ANDROID_TOUCH_TARGET + bottomInset
        // Give the workspace half the space below the handle, keeping the same anchor across tabs.
        val peekHeight = if (panel == null) compactHeight else (maxHeight + READER_ANDROID_TOUCH_TARGET + bottomInset) / 2
        BottomSheetScaffold(
            modifier = Modifier.fillMaxSize(),
            scaffoldState = scaffoldState,
            sheetPeekHeight = peekHeight,
            sheetSwipeEnabled = panel != null,
            sheetContainerColor = colors.surface,
            sheetContentColor = colors.textPrimary,
            containerColor = Color.Transparent,
            sheetDragHandle = {
                BottomSheetDefaults.DragHandle(Modifier.height(READER_ANDROID_TOUCH_TARGET).testTag("reader-sheet-handle"))
            },
            sheetContent = { Spacer(Modifier.fillMaxSize()) },
        ) { }

        // Keep the footer outside both the moving workspace and its scrolling lists.
        val showFooter = !textPanel || WindowInsets.ime.getBottom(LocalDensity.current) == 0
        val footer = if (showFooter) READER_NAVIGATION_HEIGHT + 1.dp + bottomInset else 0.dp
        Layout(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .testTag(READER_SHEET_TEST_TAG).padding(bottom = footer),
            content = {
                if (panel != null) {
                    Surface(
                        modifier = Modifier.fillMaxSize().testTag(READER_PANEL_WORKSPACE_TEST_TAG)
                            .pointerInput(sheetState) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    if (sheetState.currentValue == SheetValue.Expanded) return@awaitEachGesture
                                    var expanding = false
                                    do {
                                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!expanding) {
                                            val delta = change.position - down.position
                                            if (delta.getDistance() < viewConfiguration.touchSlop) continue
                                            if (delta.y >= -kotlin.math.abs(delta.x)) break
                                            expanding = true
                                            sheetScope.launch { sheetState.expand() }
                                        }
                                        change.consume()
                                    } while (change.pressed)
                                }
                            },
                        color = colors.surface, contentColor = colors.textPrimary,
                    ) {
                        panelContent(sheetState.currentValue == sheetState.targetValue)
                    }
                } else {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(READER_HOME_PROGRESS_HEIGHT)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = goLeft, enabled = leftEnabled) {
                            Icon(Icons.Default.ChevronLeft, stringResource(leftDescription))
                        }
                        ReaderSlider(
                            value = sliderProgress,
                            showPercentage = dragging,
                            tipTheme = tipTheme,
                            onDragCancelled = {
                                dragging = false
                                sliderProgress = totalProgression?.toFloat() ?: 0f
                            },
                            onValueChange = { dragging = true; sliderProgress = it },
                            onValueChangeFinished = {
                                dragging = false
                                val origin = totalProgression
                                if (origin != null && onSeek(sliderProgress.toDouble())) {
                                    pendingSeekOrigin = origin
                                } else {
                                    sliderProgress = origin?.toFloat() ?: 0f
                                    pendingSeekOrigin = null
                                }
                            },
                            enabled = seekEnabled,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { contentDescription = progressDescription }
                                .testTag(READER_PROGRESS_TEST_TAG),
                        )
                        IconButton(onClick = goRight, enabled = rightEnabled) {
                            Icon(Icons.Default.ChevronRight, stringResource(rightDescription))
                        }
                    }
                }
            },
        ) { measurables, constraints ->
            val top = if (sheetState.hasPartiallyExpandedState) sheetState.requireOffset().roundToInt()
                else constraints.maxHeight + footer.roundToPx() - peekHeight.roundToPx()
            val height = if (panel == null) READER_HOME_PROGRESS_HEIGHT.roundToPx()
                else constraints.maxHeight - top - READER_ANDROID_TOUCH_TARGET.roundToPx()
            val visible = height.coerceIn(0, constraints.maxHeight)
            val content = measurables.single().measure(constraints.copy(minHeight = visible, maxHeight = visible))
            layout(constraints.maxWidth, visible) { content.placeRelative(0, 0) }
        }
        if (showFooter) Surface(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().testTag("reader-footer"),
            color = colors.surface, contentColor = colors.textPrimary,
        ) {
            Column(Modifier.padding(bottom = bottomInset)) {
                HorizontalDivider(color = colors.divider)
                navigationTabs()
            }
        }
        if (dragging && controller != null && (currentLocation is PdfReaderLocation || currentLocation is ComicReaderLocation)) {
            val pdf = currentLocation is PdfReaderLocation
            val count = controller.pdfPageCount ?: controller.tableOfContents.size
            val page = if (pdf) com.ermao.library.shared.modules.reader.pdfPageAtProgress(sliderProgress.toDouble(), count)
                else (sliderProgress * (count - 1)).roundToInt()
            if (page in 0 until count) androidx.compose.runtime.key(
                if (pdf) preferences.pdfForDisplay(isSystemInDarkTheme()) else null,
            ) {
                ReaderPreviewCard(
                    page, if (pdf) controller::pdfPreview else loadComicPreview,
                    Modifier.align(Alignment.BottomCenter).padding(bottom = compactHeight + 8.dp)
                        .width(148.dp).height(minOf(maxHeight * 0.36f, 222.dp)), pdf,
                )
            }
        } else if (controller?.morphology == ReaderMorphology.Pdf && panel == null) {
            PdfReturnAction(controller, Modifier.align(Alignment.BottomCenter).padding(bottom = compactHeight + 8.dp))
        }
    }
}

@Composable
private fun ReaderPassiveStatus(
    playback: (@Composable () -> Unit)?,
    title: String?, chapter: String?,
    currentLocation: ReaderLocation?,
    presentationProgress: Double?,
    preferences: ReaderPreferences,
    lastPageIndex: Int,
    modifier: Modifier = Modifier,
) {
    val totalProgression = readerTotalProgression(currentLocation, lastPageIndex, presentationProgress)?.toFloat()
    val progress = progressLabel(preferences, currentLocation, totalProgression)
    val clock = rememberClock(preferences.display.showClock)
    if (progress.isEmpty() && clock == null && title == null && chapter == null && playback == null) return
    Row(
        modifier
            .navigationBarsPadding()
            .fillMaxWidth()
            .padding(horizontal = if (playback == null) 20.dp else 12.dp, vertical = if (playback == null) 10.dp else 0.dp)
            .testTag(READER_PASSIVE_STATUS_TEST_TAG),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (playback != null) {
            playback()
            return@Row
        }
        listOfNotNull(title, chapter).forEach { label ->
            Text(label, modifier = Modifier.weight(1f).padding(end = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall, color = WarmPageThemeValues.colors.textSecondary)
        }
        Text(
            progress,
            modifier = if (title == null && chapter == null) Modifier.weight(1f) else Modifier.padding(end = 6.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall,
            color = WarmPageThemeValues.colors.textSecondary,
        )
        if (clock != null) {
            Text(
                clock,
                style = MaterialTheme.typography.labelSmall,
                color = WarmPageThemeValues.colors.textSecondary,
            )
        }
    }
}

@Composable
internal fun ReaderSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    colorTrack: androidx.compose.ui.graphics.Brush? = null,
    showPercentage: Boolean = false,
    tipTheme: ReaderCustomTheme? = null,
    onDragCancelled: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    val thumbSize = if (compact) 14.dp else 18.dp
    val colors = WarmPageThemeValues.colors
    val layoutDirection = LocalLayoutDirection.current
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val cancelDrag by rememberUpdatedState(onDragCancelled)
    val rangeLength = valueRange.endInclusive - valueRange.start
    val activeFraction = if (rangeLength > 0f) {
        ((value - valueRange.start) / rangeLength).coerceIn(0f, 1f)
    } else {
        0f
    }
    val updateFromFraction: (Float) -> Unit = { fraction ->
        currentOnValueChange(sliderValueAtFraction(fraction, valueRange, steps))
    }

    BoxWithConstraints(
        modifier = modifier
            .height(READER_ANDROID_TOUCH_TARGET)
            .semantics {
                if (!enabled) disabled()
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, steps)
                setProgress { requestedValue ->
                    if (!enabled) {
                        false
                    } else {
                        val updated = sliderValueAtFraction(
                            fraction = if (rangeLength > 0f) {
                                (requestedValue - valueRange.start) / rangeLength
                            } else {
                                0f
                            },
                            valueRange = valueRange,
                            steps = steps,
                        )
                        if (updated == value) {
                            false
                        } else {
                            currentOnValueChange(updated)
                            currentOnValueChangeFinished?.invoke()
                            true
                        }
                    }
                }
            }
            .pointerInput(enabled, valueRange, steps, layoutDirection, thumbSize) {
                if (!enabled) return@pointerInput
                val thumbRadius = thumbSize.toPx() / 2f
                val travelWidth = (size.width - (thumbRadius * 2f)).coerceAtLeast(1f)
                fun fractionAt(pointerX: Float): Float {
                    val physicalFraction = ((pointerX - thumbRadius) / travelWidth).coerceIn(0f, 1f)
                    return if (layoutDirection == LayoutDirection.Rtl) 1f - physicalFraction else physicalFraction
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    updateFromFraction(fractionAt(down.position.x))
                    down.consume()
                    val completed = drag(down.id) { change ->
                        updateFromFraction(fractionAt(change.position.x))
                        change.consume()
                    }
                    if (completed) currentOnValueChangeFinished?.invoke() else cancelDrag?.invoke()
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackWidth = (maxWidth - thumbSize).coerceAtLeast(0.dp)
        if (showPercentage) {
            val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
            val percent = remember(locale) {
                java.text.NumberFormat.getPercentInstance(locale)
            }
            val shape = RoundedCornerShape(WarmPageThemeValues.radii.control)
            val background = tipTheme?.let { Color(it.background.toColorInt()) } ?: colors.canvas
            val foreground = tipTheme?.let { Color(it.color.toColorInt()) } ?: colors.textPrimary
            Box(Modifier.align(Alignment.CenterStart)
                .offset(x = trackWidth * activeFraction, y = (-34).dp)
                .width(thumbSize).wrapContentWidth(unbounded = true)) {
                Text(
                    percent.format(activeFraction.toDouble()),
                    Modifier.testTag("reader-progress-tip")
                        .background(background, shape)
                        .border(1.dp, colors.divider, shape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    style = WarmPageThemeValues.typography.callout, color = foreground,
                )
            }
        }
        Box(
            Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = thumbSize / 2)
                .height(if (compact) 4.dp else 6.dp)
                .then(
                    if (colorTrack != null) Modifier.background(colorTrack, CircleShape)
                    else Modifier.background(readerSliderInactiveTrack(colors), CircleShape),
                ),
        ) {
            if (colorTrack == null) Box(
                Modifier
                    .fillMaxWidth(activeFraction)
                    .fillMaxHeight()
                    .background(if (enabled) colors.actionAccent else colors.divider, CircleShape),
            )
        }
        Surface(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = trackWidth * activeFraction)
                .size(thumbSize),
            shape = CircleShape,
            color = if (enabled) colors.actionAccent else colors.divider,
            border = BorderStroke(2.dp, colors.surface),
            shadowElevation = if (enabled && !LocalReaderEInk.current) 2.dp else 0.dp,
        ) {}
    }
}

private fun sliderValueAtFraction(
    fraction: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
): Float {
    val clampedFraction = fraction.coerceIn(0f, 1f)
    val snappedFraction = if (steps > 0) {
        val intervals = steps + 1
        (clampedFraction * intervals).roundToInt().toFloat() / intervals
    } else {
        clampedFraction
    }
    return valueRange.start + (valueRange.endInclusive - valueRange.start) * snappedFraction
}

@Composable
private fun RowScope.ReaderNavAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: Int,
    tag: String,
    focusRequester: FocusRequester,
    enabled: Boolean = true,
    selected: Boolean = false,
    contentDescriptionResource: Int? = null,
    onClick: () -> Unit,
) {
    val theme = WarmPageThemeValues
    val colors = theme.colors
    val eInk = LocalReaderEInk.current
    val resolvedContentDescription = contentDescriptionResource?.let { stringResource(it) }
    TextButton(
        onClick,
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .heightIn(min = READER_ANDROID_TOUCH_TARGET)
            .testTag(tag)
            .focusRequester(focusRequester)
            .semantics { this.selected = selected },
        enabled = enabled,
        shape = RoundedCornerShape(theme.radii.control),
        contentPadding = PaddingValues(horizontal = theme.spacing.half),
        colors = ButtonDefaults.textButtonColors(
            contentColor = if (selected) colors.actionAccent else colors.textPrimary,
            disabledContentColor = colors.textTertiary,
        ),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(theme.spacing.half),
        ) {
            Box(
                modifier = Modifier
                    .background(
                        when {
                            !selected -> Color.Transparent
                            eInk -> colors.actionAccent
                            else -> colors.accentSoft
                        },
                        CircleShape,
                    )
                    .padding(horizontal = theme.spacing.two, vertical = theme.spacing.half),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon, contentDescription = null,
                    modifier = Modifier.size(theme.components.settings.iconSize),
                    tint = if (selected && eInk) colors.onAction else androidx.compose.material3.LocalContentColor.current,
                )
            }
            Text(
                stringResource(label),
                style = theme.typography.readerAuxiliary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = if (resolvedContentDescription == null) Modifier else Modifier.semantics {
                    contentDescription = resolvedContentDescription
                },
            )
        }
    }
}

@Composable
private fun readerSliderInactiveTrack(colors: com.ermao.library.ui.theme.WarmPageColors): Color =
    when {
        LocalReaderEInk.current -> colors.textTertiary
        colors.canvas.luminance() >= SYSTEM_BAR_LIGHT_SURFACE_LUMINANCE -> colors.divider
        else -> colors.textSecondary.copy(alpha = 0.42f)
    }

@Composable
private fun positionLabel(location: ReaderLocation?): String? = when (location) {
        is ReflowReaderLocation -> location.position?.let { stringResource(R.string.reader_position, it) }
        is ComicReaderLocation -> stringResource(R.string.reader_comic_page, location.pageIndex + 1)
        is PdfReaderLocation -> stringResource(R.string.reader_pdf_page, location.pageIndex + 1)
        else -> null
    }

@Composable
private fun progressLabel(preferences: ReaderPreferences, location: ReaderLocation?, progress: Float?): String {
    val percent = progress?.let { stringResource(R.string.reader_progress_percent, (it * 100).toInt()) }
    val position = positionLabel(location)
    return when (preferences.display.progressStyle) {
        ReaderProgressStyle.Hidden -> ""
        ReaderProgressStyle.Percent -> percent ?: position.orEmpty()
        ReaderProgressStyle.Position -> position ?: percent.orEmpty()
        ReaderProgressStyle.Remaining -> progress?.let {
            stringResource(
                R.string.reader_progress_remaining_percent,
                ((1f - it) * 100).roundToInt().coerceIn(0, 100),
            )
        } ?: position.orEmpty()
        ReaderProgressStyle.Auto -> percent ?: position.orEmpty()
    }
}

internal fun readerTotalProgression(
    location: ReaderLocation?,
    lastPageIndex: Int,
    presentationProgress: Double? = null,
): Double? = presentationProgress ?: when (location) {
    is ReflowReaderLocation -> location.totalProgression
    is ComicReaderLocation -> pageProgression(location.pageIndex, lastPageIndex)
    is PdfReaderLocation -> pageProgression(location.pageIndex, lastPageIndex)
    else -> null
}?.coerceIn(0.0, 1.0)

private fun pageProgression(pageIndex: Int, lastPageIndex: Int): Double =
    if (lastPageIndex <= 0) 1.0 else pageIndex.toDouble() / lastPageIndex

@Composable
private fun rememberClock(enabled: Boolean): String? {
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(enabled) {
        while (enabled) {
            now = Date()
            delay(30_000)
        }
    }
    return if (enabled) DateFormat.getTimeInstance(DateFormat.SHORT).format(now) else null
}

@Composable
private fun ReaderPreferencePanel(
    detail: ReaderDetail?, open: (ReaderDetail?) -> Unit,
    controller: ReaderScreenController?,
    speech: ReadAloud?,
    onStartPdfSpeech: () -> Unit,
    onChangeLayout: (() -> Unit)?,
    layoutNotice: Int?,
    panel: ReaderPanel,
    preferences: ReaderPreferences,
    morphology: ReaderMorphology,
    settingState: (ReaderSettingDefinition) -> ReaderSettingState,
    negativeLetterSpacingEnabled: Boolean,
    failure: ReaderCommandRejected?,
    applyDevice: suspend (ReaderPreferences) -> Boolean,
    onUpdate: (ReaderPreferences) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val comfort = controller?.comfort
    val title = if (panel == ReaderPanel.Appearance) R.string.reader_appearance else R.string.reader_settings_title
    var selectedSheet by remember(panel) { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val feedbackScope = rememberCoroutineScope()
    val feedback = remember { SnackbarHostState() }
    val applied = stringResource(R.string.reader_device_applied)
    val inputs = controller?.inputs
    val devices = inputs?.devices
    val guided = (controller as? ComicPageActions)?.guide?.collectAsStateWithLifecycle()?.value != null
    if (detail == ReaderDetail.Devices && devices != null) {
        DeviceSettingsPanel(devices, comfort?.state?.collectAsStateWithLifecycle()?.value, preferences, { open(null) }) { next ->
            val saved = applyDevice(next)
            if (saved) feedbackScope.launch { feedback.showFeedback(applied, OperationFeedbackKind.Success) }
            saved
        }
    }
    ReaderPanelWorkspace(
        title = title,
        snackbarHostState = feedback,
        onDismiss = onDismiss,
    ) {
        val chinese = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language == "zh"
        val theme = WarmPageThemeValues

        val sections = ReaderSettingsCatalog.androidSections.filter {
            if (it.id == "speech" && speech == null) return@filter false
            it.panel == if (panel == ReaderPanel.Appearance) "appearance" else "settings"
        }
        val text = morphology == ReaderMorphology.Reflowable && controller?.capabilities?.supportsWritingMode == true
        val darkTheme = ReaderStyleLibrary.theme(preferences, isSystemInDarkTheme()).wireValue in setOf("night", "black")
        val populatedSections = sections.mapNotNull { section ->
            val settings = ReaderSettingsCatalog.androidSettings.filter {
                it.section == section.id && morphology in it.formats && when (it.id) {
                    "marginTop", "marginLeft", "marginRight", "marginBottom" -> text && preferences.epub.design.customMargins
                    "columnGap" -> text && preferences.epub.spreadMode.wireValue != "single" &&
                        preferences.epub.flow.wireValue == "paginated" && preferences.epub.writingMode.wireValue == "horizontal"
                    "imageFilter" -> text && darkTheme && !preferences.appearance.eInk
                    "pdfPreserveColors", "pdfCropLeft", "pdfCropRight", "pdfCropTop", "pdfCropBottom" ->
                        settingState(it).availability == ReaderControlAvailability.Available
                    "comicTurnSeconds", "comicScrollSpeed", "pdfTurnSeconds", "pdfScrollSpeed" -> false // Edited together in the auto-read sheet.
                    in comfortRows -> inputs != null && (it.id != "autoRead" || !guided)
                    "comicDoubleTap" -> controller is ComicPageActions
                    "localFonts" -> false
                    "customThemes" -> text && controller.styleAssets != null && !preferences.appearance.eInk &&
                        settingState(it).availability == ReaderControlAvailability.Available
                    else -> text || "textLayout" !in it.availabilityRules
                }
            }
            if (settings.isEmpty()) null else section to settings
        }
        val styleAssets = if (text) controller.styleAssets else null
        val advanced = stringResource(R.string.reader_advanced_settings)
        val titles = sections.associate { it.id to if (chinese) it.chinese else it.english } + ("advanced" to advanced)
        val visible = populatedSections.flatMap { it.second }
        val emitted = mutableSetOf<String>()
        val groups = visible.filter { it.sheet.isEmpty() || emitted.add(it.sheet) }.groupBy {
            when (it.section) {
                "interface", "turning", "top", "themeDetails", "reset" -> it.section
                else -> "details"
            }
        }
        val showFailure: @Composable () -> Unit = {
            if (failure != null) WarmSettingsInlineMessage(
                message = readerPreferenceFailureMessage(failure),
                modifier = Modifier.background(MaterialTheme.colorScheme.errorContainer),
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
        val layoutControls: @Composable () -> Unit = {
            if (panel == ReaderPanel.Settings && onChangeLayout != null) {
                val checking = layoutNotice == R.string.reader_comic_checking_images
                ReaderSettingGroup {
                    ReaderSettingAction(if (morphology == ReaderMorphology.Comic) "Chapters" else "Illustrations",
                        stringResource(when {
                            checking -> R.string.reader_comic_checking_images
                            morphology == ReaderMorphology.Comic -> R.string.reader_comic_switch_ebook
                            else -> R.string.reader_comic_switch_comic
                        }), Modifier.testTag("reader-image-book-layout"), enabled = !checking, onClick = onChangeLayout)
                }
                if (layoutNotice != null && !checking) {
                    Text(stringResource(layoutNotice), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (morphology == ReaderMorphology.Comic && panel == ReaderPanel.Settings) {
                Text(stringResource(R.string.reader_comic_layout_note), Modifier.padding(horizontal = theme.spacing.one),
                    style = theme.typography.caption, color = theme.colors.textSecondary)
            }
        }
        val render: @Composable (ReaderSettingDefinition) -> Unit = { setting ->
            val label = if (chinese) setting.chinese else setting.english
            val state = settingState(setting)
            val parent = titles[setting.sheet]
            when {
                setting.id == "comicDoubleTap" && controller is ComicPageActions -> {
                    val action by controller.doubleTapAction.collectAsStateWithLifecycle()
                    ReaderCompactOptions(
                        id = setting.id, label = label, value = action.wireValue,
                        options = setting.options.map {
                            ReaderCompactOption(it.value, if (chinese) it.chinese else it.english, tag = "reader-comic-double-tap-${it.value}")
                        },
                        enabled = true, description = null,
                        onChange = { value -> controller.setDoubleTapAction(ComicDoubleTapAction.entries.first { it.wireValue == value }) },
                        modifier = Modifier.testTag("reader-setting-control-${setting.id}"),
                    )
                }
                inputs != null && (setting.id in comfortRows ||
                    (setting.id == "tapZones" && preferences.epub.comfort.zones.isNotEmpty())) -> {
                    var bindings by remember { mutableStateOf(false) }
                    ComfortSetting(setting.id, label, inputs, morphology, preferences, onUpdate) { target ->
                        if (target == ReaderDetail.Input && parent != null) bindings = true else open(target)
                    }
                    if (bindings) {
                        val status = comfort?.state?.collectAsStateWithLifecycle()?.value
                        ReaderBindingsSheet(preferences, status?.failedSave == true || failure != null, onUpdate, parent, morphology) {
                            bindings = false
                        }
                    }
                }
                setting.id in setOf("fontFamily", "theme", "customThemes") && styleAssets != null &&
                    state.availability == ReaderControlAvailability.Available -> {
                    val revision = comfort?.state?.collectAsStateWithLifecycle()?.value?.assetRevision ?: 0
                    ReaderStyleEditor(setting, chinese, preferences, styleAssets, revision, onUpdate)
                }
                setting.kind == "voice" && speech != null -> {
                    var choosingVoice by remember(speech) { mutableStateOf(false) }
                    ReaderVoiceSetting(label, preferences.speech.voice) { choosingVoice = true }
                    if (choosingVoice) ReaderActionSheet(label, { choosingVoice = false }, parentLabel = parent) {
                        ReaderVoiceOptions(speech, preferences.speech.voice) { voice ->
                            choosingVoice = false
                            if (voice != preferences.speech.voice) {
                                onUpdate(preferences.copy(speech = preferences.speech.copy(voice = voice)))
                            }
                        }
                    }
                }
                setting.kind == "stepper" -> ReaderNumberSetting(
                    setting, label, preferences.speech.speed, true,
                    onChange = { onUpdate(setting.change(preferences, it)) },
                    speech = requireNotNull(speech),
                )
                else -> ReaderCatalogSetting(
                    setting, preferences, state, negativeLetterSpacingEnabled, chinese, onUpdate,
                    onReset, morphology,
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(scroll).testTag(READER_PREFERENCES_SCROLL_TEST_TAG)
                .padding(bottom = theme.spacing.two),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
        ) {
            if (text && panel == ReaderPanel.Settings) {
                val offline by androidx.compose.runtime.produceState<Boolean?>(null, controller) { value = controller.offlineReady() }
                if (offline == false) Text(stringResource(R.string.reader_style_notready),
                    style = theme.typography.caption, color = theme.colors.textSecondary)
            }
            showFailure()
            layoutControls()
            groups.forEach { (group, settings) ->
                ReaderSettingGroup(Modifier.testTag("reader-setting-section-card-$group")) {
                    if (group == "reset" && devices != null) {
                        ComfortLink(stringResource(R.string.reader_comfort_sync), tag = "devices") { open(ReaderDetail.Devices) }
                        ReaderSettingDivider()
                    }
                    settings.forEachIndexed { index, setting ->
                        androidx.compose.runtime.key(setting.id) {
                            if (index > 0) ReaderSettingDivider()
                            if (setting.sheet.isEmpty()) {
                                render(setting)
                            } else {
                                val sheet = setting.sheet
                                val tag = if (sheet == "advanced") "reader-advanced-settings" else "reader-setting-sheet-$sheet"
                                val summary = when (sheet) {
                                    "advanced" -> ""
                                    "speech" -> readerSpeechRate(preferences.speech.speed)
                                    "optimization" -> stringResource(
                                        if (setting.value(preferences) == "true") R.string.reader_setting_on else R.string.reader_setting_off,
                                    )
                                    "textAppearance" -> visible.firstOrNull { it.id == "lineHeight" }?.let {
                                        val label = if (chinese) it.chinese else it.english
                                        "$label · ${it.currentChoice(preferences, chinese)}"
                                    }.orEmpty()
                                    "comicAppearance", "pdfAppearance" -> visible.firstOrNull {
                                        it.sheet == sheet && it.id.endsWith("Zoom")
                                    }?.let { java.text.NumberFormat.getPercentInstance().format(it.value(preferences).toDouble()) }.orEmpty()
                                    else -> setting.currentChoice(preferences, chinese)
                                }
                                ReaderSettingLink(sheet, titles.getValue(sheet), summary, Modifier.testTag(tag)) {
                                    selectedSheet = sheet
                                }
                            }
                        }
                    }
                    if (group == "themeDetails" && visible.any { it.id == "brightness" }) {
                        ReaderSettingDivider()
                        ReaderEdgeLightSetting(preferences, onUpdate)
                    }
                }
            }
        }
        selectedSheet?.takeIf { it in emitted }?.let { sheet ->
            ReaderActionSheet(titles.getValue(sheet), { selectedSheet = null }, title) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                        .testTag("reader-preference-detail-$sheet"),
                    verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
                ) {
                    showFailure()
                    if (sheet == "pdfAppearance") {
                        ReaderPanelTool(R.string.reader_pdf_fit_page, Icons.Outlined.FitScreen,
                            Modifier.fillMaxWidth().testTag("reader-pdf-fit-page")) {
                            onUpdate(preferences.copy(pdf = preferences.pdf.copy(
                                fit = com.ermao.library.shared.modules.reader.ReaderPdfFit.Page, zoom = 1.0,
                            )))
                        }
                    }
                    if (sheet == "speech" && morphology == ReaderMorphology.Pdf && speech != null) {
                        val phase = speech.display.collectAsStateWithLifecycle().value.state.playbackState
                        if (phase !in listOf(TtsPlaybackState.Playing, TtsPlaybackState.Starting, TtsPlaybackState.Ready, TtsPlaybackState.Paused)) {
                            ReaderPanelTool(R.string.reader_speech_start, Icons.Filled.Headphones,
                                Modifier.fillMaxWidth().testTag("reader-pdf-speech-start"), onClick = onStartPdfSpeech)
                        }
                    }
                    populatedSections.forEach { (section, definitions) ->
                        val settings = definitions.filter { it.sheet == sheet }
                        if (settings.isNotEmpty()) Column {
                            if (sheet == "advanced") ReaderSettingHeading(
                                titles.getValue(section.id), Modifier.testTag("reader-setting-section-heading-${section.id}"),
                            )
                            ReaderSettingGroup(Modifier.testTag("reader-setting-section-card-${section.id}")) {
                                settings.forEachIndexed { index, setting ->
                                    androidx.compose.runtime.key(setting.id) {
                                        if (index > 0) ReaderSettingDivider()
                                        render(setting)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun ReaderSettingDefinition.currentChoice(preferences: ReaderPreferences, chinese: Boolean): String {
    val value = value(preferences)
    return options.firstOrNull { it.value == value }?.let { if (chinese) it.chinese else it.english }
        ?: value.toDoubleOrNull()?.let { java.text.NumberFormat.getNumberInstance().format(it) } ?: value
}

@Composable
private fun readerSpeechRate(speed: Double): String = stringResource(R.string.reader_tts_rate,
    java.text.NumberFormat.getNumberInstance().apply { minimumFractionDigits = 1 }.format(speed))

@Composable
private fun readerPreferenceFailureMessage(failure: ReaderCommandRejected?): String = stringResource(when (failure?.reasonCode) {
    "READER_PREFERENCES_SAVE_FAILED" -> R.string.reader_preferences_save_failed
    "READER_PREFERENCES_ENGINE_FAILED" -> R.string.reader_preferences_engine_failed
    else -> R.string.reader_preferences_apply_failed
})

@Composable
private fun readerViewportIsWide(): Boolean {
    val containerWidth = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) {
        containerWidth.toDp() > READER_WIDE_VIEWPORT_MIN_WIDTH
    }
}

private val READER_ACTIONABLE_AVAILABILITY_REASONS = setOf(
    "scrollingMode",
    "requiresDoubleSpread",
    "optimizationDisabled",
    "publisherStylesActive",
    "verticalWritingMode",
)

@Composable
private fun ReaderCatalogSetting(
    setting: ReaderSettingDefinition,
    preferences: ReaderPreferences,
    state: ReaderSettingState,
    negativeLetterSpacingEnabled: Boolean,
    chinese: Boolean,
    onUpdate: (ReaderPreferences) -> Unit,
    onReset: (() -> Unit)?,
    morphology: ReaderMorphology,
) {
    val theme = WarmPageThemeValues
    val label = if (chinese) setting.chinese else setting.english
    val value = setting.value(preferences)
    val available = state.availability == ReaderControlAvailability.Available
    val unavailableMessage = state.reasonId
        ?.takeIf { it in READER_ACTIONABLE_AVAILABILITY_REASONS }
        ?.let(com.ermao.library.shared.modules.reader.ReaderSettingsCatalog.availabilityReasons::get)
        ?.let { if (chinese) it.chinese else it.english }
    fun change(value: String) {
        var updated = setting.change(preferences, value)
        if (setting.id == "theme") {
            val selected = ReaderStyleLibrary.selectTheme(updated, value)
            updated = if (morphology == ReaderMorphology.Pdf) updated.copy(appearance = selected.appearance) else selected
        }
        if (setting.id == "fontFamily") updated = ReaderStyleLibrary.selectFont(updated, "", false)
        if (setting.id == "pageMargin") updated = updated.copy(
            epub = updated.epub.copy(design = updated.epub.design.copy(customMargins = false)),
        )
        onUpdate(updated)
    }
    Column(
        Modifier.fillMaxWidth().testTag("reader-setting-${setting.id}"),
        verticalArrangement = Arrangement.spacedBy(theme.spacing.half),
    ) {
        when (setting.kind) {
            "action" -> ReaderSettingAction(
                setting.id, label, Modifier.testTag("reader-setting-control-${setting.id}"), enabled = available,
            ) { if (setting.id == "reset" && onReset != null) onReset() else change("") }
            "toggle" -> {
                val checked = value == "true" || value == "system"
                ReaderCompactToggle(
                    id = setting.id,
                    label = label,
                    checked = checked,
                    modifier = Modifier.testTag("reader-setting-control-${setting.id}"),
                    enabled = available,
                    description = unavailableMessage.takeIf { !available },
                    onCheckedChange = {
                        change(if (setting.id == "themeMode") {
                            if (it) "system" else "manual"
                        } else it.toString())
                    },
                )
            }
            "number" -> ReaderNumberSetting(
                setting,
                label,
                value.toDouble(),
                available,
                ::change,
                unavailableMessage,
            )
            else -> {
                if (setting.id == "theme") {
                    ReaderThemeChoices(
                        setting,
                        if (morphology == ReaderMorphology.Pdf) {
                            preferences.appearance.resolvedTheme(isSystemInDarkTheme()).wireValue
                        } else ReaderStyleLibrary.theme(preferences, isSystemInDarkTheme()).let {
                            if (ReaderStyleLibrary.active(preferences.epub.personal, it) != null) "" else it.wireValue
                        },
                        chinese,
                        available,
                        ::change,
                        unavailableMessage.takeIf { !available },
                    )
                } else if (setting.sheet.isEmpty()) {
                    var choosing by remember { mutableStateOf(false) }
                    ReaderSettingLink(setting.id, label, setting.currentChoice(preferences, chinese),
                        Modifier.testTag("reader-setting-control-${setting.id}"), available, unavailableMessage) {
                        choosing = true
                    }
                    if (choosing) ReaderActionSheet(
                        label, { choosing = false },
                        if (setting.section == "interface") R.string.reader_settings_title else R.string.reader_appearance,
                    ) {
                        ReaderSettingGroup(Modifier.verticalScroll(rememberScrollState())) {
                            setting.options.forEachIndexed { index, option ->
                                if (index > 0) ReaderSettingDivider()
                                ReaderSettingOption(setting.id, if (chinese) option.chinese else option.english,
                                    option.value == value, Modifier.testTag("reader-option-${setting.id}-${option.value}")) {
                                    if (option.value != value) change(option.value)
                                    choosing = false
                                }
                            }
                        }
                    }
                } else {
                    ReaderCompactOptions(
                        id = setting.id,
                        label = label,
                        value = value,
                        options = setting.options.map { option ->
                            ReaderCompactOption(
                                value = option.value,
                                label = if (chinese) option.chinese else option.english,
                                enabled = setting.id != "letterSpacing" ||
                                    option.value.toDoubleOrNull()?.let { it >= 0 } == true ||
                                    negativeLetterSpacingEnabled,
                            )
                        },
                        enabled = available,
                        description = unavailableMessage.takeIf { !available },
                        onChange = ::change,
                        modifier = Modifier.testTag("reader-setting-control-${setting.id}"),
                    )
                    if (setting.options.none {
                            it.value == value ||
                                it.value.toDoubleOrNull()?.let { number -> number == value.toDoubleOrNull() } == true
                        }) {
                        Text(
                            setting.currentChoice(preferences, chinese),
                            modifier = Modifier.padding(horizontal = theme.spacing.oneAndHalf).padding(bottom = theme.spacing.one),
                            style = theme.typography.caption,
                            color = theme.colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun readerSettingBackground(enabled: Boolean = true): Color {
    val colors = WarmPageThemeValues.colors
    return if (LocalReaderEInk.current) colors.surface
    else colors.textPrimary.copy(alpha = if (enabled) 0.055f else 0.025f)
}

internal data class ReaderCompactOption(
    val value: String,
    val label: String,
    val enabled: Boolean = true,
    val icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    val tag: String? = null,
)

@Composable
private fun ReaderCompactOptions(
    id: String,
    label: String,
    value: String,
    options: List<ReaderCompactOption>,
    enabled: Boolean,
    description: String?,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = WarmPageThemeValues
    val gap = theme.spacing.half
    val style = theme.typography.readerAuxiliary.copy(fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val widest = options.maxOf { measurer.measure(it.label, style, softWrap = false).size.width }
    val optionWidth = with(LocalDensity.current) { maxOf(READER_ANDROID_TOUCH_TARGET, widest.toDp() + gap / 2) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
        val controlWidth = (optionWidth + gap) * options.size + gap
        ReaderSettingLine(id, label, enabled, controlWidth) { width ->
            val capacity = ((width - gap) / (optionWidth + gap)).toInt().coerceAtLeast(1)
            val perRow = if (id == "pdfPaper" && options.size == 4 && capacity == 3) 2 else capacity
            val limit = if (perRow >= options.size) maxOf(136.dp, controlWidth) else width
            Column(Modifier.widthIn(max = limit)) {
                options.chunked(perRow).forEach { row ->
                    ReaderChoiceRow(row, value, enabled, Role.RadioButton, onChange)
                }
            }
        }
        description?.let {
            Text(it, Modifier.padding(horizontal = theme.spacing.oneAndHalf).padding(bottom = theme.spacing.one),
                style = theme.typography.caption, color = theme.colors.textSecondary)
        }
    }
}

@Composable
internal fun ReaderChoiceRow(
    options: List<ReaderCompactOption>,
    value: String,
    enabled: Boolean,
    role: Role,
    onChange: (String) -> Unit,
    compact: Boolean = role == Role.RadioButton,
) {
    val theme = WarmPageThemeValues
    val shape = RoundedCornerShape(theme.radii.control)
    val eInk = LocalReaderEInk.current
    // A light overlay on a dark surface can match the selected segment's raised color.
    val track = if (theme.colors.canvas.luminance() < SYSTEM_BAR_LIGHT_SURFACE_LUMINANCE) {
        theme.colors.canvas
    } else {
        readerSettingBackground(enabled)
    }
    val inset = if (compact) (READER_ANDROID_TOUCH_TARGET - Metrics.SettingSegmentHeight.dp) / 2 else 0.dp
    val padding = if (compact) 3.dp else theme.spacing.half
    val segmentShape = RoundedCornerShape(theme.spacing.one)
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.matchParentSize().padding(vertical = inset).background(track, shape)
            .then(if (eInk) Modifier.border(1.dp, theme.colors.divider, shape) else Modifier))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = padding, vertical = if (compact) 0.dp else padding),
            horizontalArrangement = Arrangement.spacedBy(padding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { option ->
                val active = option.value == value
                val available = enabled && option.enabled
                val interactions = remember(option.value) { MutableInteractionSource() }
                Box(
                    Modifier.weight(1f)
                        .then(if (option.tag == null) Modifier else Modifier.testTag(option.tag))
                        // Keep the whole target interactive, but draw feedback only inside the visible segment.
                        .selectable(
                            selected = active, enabled = available, role = role,
                            interactionSource = interactions, indication = null,
                            onClick = { onChange(option.value) },
                        )
                        .heightIn(min = READER_ANDROID_TOUCH_TARGET)
                        .padding(vertical = if (compact) inset + padding else 0.dp)
                        .clip(segmentShape)
                        .background(
                            when {
                                !active -> Color.Transparent
                                eInk -> theme.colors.actionAccent
                                else -> theme.colors.surfaceRaised
                            },
                        )
                        .indication(interactions, LocalIndication.current),
                    contentAlignment = Alignment.Center,
                ) {
                    val tint = when {
                        active && eInk -> theme.colors.onAction
                        !available -> theme.colors.textSecondary
                        active -> theme.colors.actionAccent
                        else -> theme.colors.textPrimary
                    }
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(theme.spacing.half, Alignment.CenterHorizontally)) {
                        option.icon?.let { Icon(it, null, Modifier.size(Metrics.SettingIconSize.dp), tint = tint) }
                        Text(
                            option.label,
                            modifier = if (option.icon == null) Modifier.fillMaxWidth() else Modifier,
                            style = if (active) theme.typography.readerAuxiliary.copy(fontWeight = FontWeight.SemiBold)
                                else theme.typography.readerAuxiliary,
                            color = tint, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReaderThemeChoices(
    setting: com.ermao.library.shared.modules.reader.ReaderSettingDefinition,
    value: String,
    chinese: Boolean,
    available: Boolean,
    onChange: (String) -> Unit,
    description: String? = null,
    custom: List<ReaderCustomTheme> = emptyList(),
    onEdit: ((ReaderCustomTheme) -> Unit)? = null,
    onDelete: (String) -> Unit = {},
    onAdd: (() -> Unit)? = null,
) {
    val theme = WarmPageThemeValues
    val choices = setting.options.map { option ->
        val base = ReaderTheme.entries.first { it.wireValue == option.value }
        val colors = readerColors(base)
        ReaderCustomTheme(
            option.value, if (chinese) option.chinese else option.english, base,
            colors.canvas.hex(), colors.textPrimary.hex(), colors.actionAccent.hex(), "none", "",
        )
    } + custom
    val list = rememberLazyListState()
    var menu by remember { mutableStateOf<String?>(null) }
    val copy = stringResource(R.string.reader_style_copy)
    LaunchedEffect(value, choices.size) {
        val index = choices.indexOfFirst { it.id == value }
        if (index >= 0 && list.layoutInfo.visibleItemsInfo.none {
                it.index == index && it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset
            }) list.scrollToItem(index)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
        ReaderSettingLine(setting.id, if (chinese) setting.chinese else setting.english, available,
            READER_THEME_SWATCH_TOUCH_TARGET * 4) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                LazyRow(
                    state = list, modifier = Modifier.weight(1f).testTag("reader-theme-strip"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    items(choices.size, key = { choices[it].id }) { index ->
                        val item = choices[index]
                        val selected = item.id == value
                        val userTheme = index >= setting.options.size
                        Box(contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.size(READER_THEME_SWATCH_TOUCH_TARGET)
                                    .combinedClickable(
                                        enabled = available, role = Role.RadioButton,
                                        onClick = { onChange(item.id) },
                                        onLongClick = if (onEdit == null) null else ({ menu = item.id }),
                                    )
                                    .semantics { contentDescription = item.name; this.selected = selected },
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    Modifier.size(READER_THEME_SWATCH_SIZE), shape = CircleShape,
                                    color = Color(item.background.toColorInt()),
                                    border = if (selected) BorderStroke(1.5.dp, theme.colors.actionAccent)
                                        else BorderStroke(1.dp, theme.colors.divider),
                                ) {
                                    if (userTheme && !selected) Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            item.name.trim().let { it.substring(0, it.offsetByCodePoints(0, 1)) },
                                            style = theme.typography.caption, color = Color(item.color.toColorInt()),
                                            maxLines = 1,
                                        )
                                    }
                                }
                                if (selected) Icon(
                                    Icons.Default.Check, null, Modifier.size(Metrics.SettingCheckSize.dp),
                                    tint = Color(item.color.toColorInt()),
                                )
                            }
                            if (onEdit != null && menu == item.id) DropdownMenu(expanded = true, onDismissRequest = { menu = null }) {
                                Text(item.name, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = theme.typography.caption)
                                if (userTheme) DropdownMenuItem(text = { Text(stringResource(R.string.reader_style_edit)) },
                                    onClick = { menu = null; onEdit(item) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.reader_style_duplicate)) }, onClick = {
                                    menu = null
                                    onEdit(item.copy(id = java.util.UUID.randomUUID().toString(), name = item.name + " " + copy))
                                })
                                if (userTheme) DropdownMenuItem(text = { Text(stringResource(R.string.reader_style_delete)) },
                                    onClick = { menu = null; onDelete(item.id) })
                            }
                        }
                    }
                }
                if (onAdd != null) IconButton(onClick = onAdd, modifier = Modifier.size(READER_THEME_SWATCH_TOUCH_TARGET)) {
                    Icon(Icons.Default.Add, stringResource(R.string.reader_style_newtheme),
                        modifier = Modifier.size(Metrics.SettingIconSize.dp), tint = theme.colors.textSecondary)
                }
            }
        }
        description?.let {
            Text(
                it,
                style = WarmPageThemeValues.typography.caption,
                color = WarmPageThemeValues.colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun ReaderSpeechVoice.displayName(locale: java.util.Locale, showLanguage: Boolean = true): String {
    val tag = java.util.Locale.forLanguageTag(language)
    val name = tag.getDisplayName(locale)
    return when {
        name.isBlank() || name == id -> id
        id.equals(tag.language, true) || id.equals(tag.toLanguageTag(), true) -> name
        showLanguage -> "$id · $name"
        else -> id
    }
}

@Composable
private fun ReaderVoiceSetting(label: String, voice: ReaderSpeechVoice?, onChoose: () -> Unit) {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    ReaderSettingLink("speechVoice", label, voice?.displayName(locale) ?: stringResource(R.string.reader_tts_default_voice),
        Modifier.testTag("reader-tts-voice"), onClick = onChoose)
}

@Composable
private fun ReaderVoiceOptions(speech: ReadAloud, selected: ReaderSpeechVoice?, onChoose: (ReaderSpeechVoice?) -> Unit) {
    val theme = WarmPageThemeValues
    var attempt by remember { mutableIntStateOf(0) }
    var voices by remember(speech) { mutableStateOf<List<TtsVoice>?>(null) }
    LaunchedEffect(speech, attempt) {
        voices = null
        voices = try {
            speech.availableVoices()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            java.util.logging.Logger.getLogger("ReaderSpeech").log(java.util.logging.Level.WARNING, "reader_voice_query_failed", error)
            emptyList()
        }
    }
    val available = voices.orEmpty()
    val multilingual = remember(available) { available.map { it.language }.distinct().size > 1 }
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val shape = RoundedCornerShape(theme.radii.task)
    LazyColumn(Modifier.fillMaxWidth().clip(shape).background(theme.colors.surfaceRaised)) {
        itemsIndexed(listOf(null) + available) { index, voice ->
            val value = voice?.let { ReaderSpeechVoice(it.id, it.language) }
            val name = if (voice == null) stringResource(R.string.reader_tts_default_voice) else {
                val label = requireNotNull(value).displayName(locale, multilingual)
                if (voice.requiresNetwork) "$label · " + stringResource(R.string.reader_tts_network) else label
            }
            if (index > 0) ReaderSettingDivider()
            ReaderSettingOption("speechVoice", name, selected == value,
                Modifier.testTag("reader-tts-voice-$index")) { onChoose(value) }
        }
        if (voices == null) item { CircularProgressIndicator(Modifier.padding(theme.spacing.two)) }
        else if (available.isEmpty()) item {
            Text(stringResource(R.string.reader_tts_engine_error), color = theme.colors.textSecondary)
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.reader_tts_retry)) }
        }
    }
}

@Composable
private fun ReaderNumberSetting(
    setting: com.ermao.library.shared.modules.reader.ReaderSettingDefinition,
    label: String,
    number: Double,
    available: Boolean,
    onChange: (String) -> Unit,
    description: String? = null,
    speech: ReadAloud? = null,
) {
    val theme = WarmPageThemeValues
    val pageWidth = setting.id.endsWith("PageWidth")
    val fontSize = setting.id == "fontSize"
    val presentedNumber = if (pageWidth && !available) setting.minimum else number
    var sliderValue by remember(presentedNumber) { mutableFloatStateOf(presentedNumber.toFloat()) }
    val slider: @Composable (Modifier) -> Unit = { modifier ->
        ReaderSlider(
            value = sliderValue,
            onValueChange = { sliderValue = it },
            onValueChangeFinished = { onChange(numberSettingValue(setting, sliderValue.toDouble())) },
            valueRange = setting.minimum.toFloat()..setting.maximum.toFloat(),
            steps = ((setting.maximum - setting.minimum) / setting.step).roundToInt().minus(1).coerceAtLeast(0),
            enabled = available,
            compact = true,
            modifier = modifier.semantics { contentDescription = label },
        )
    }
    var adjusting by remember { mutableStateOf(false) }
    if (pageWidth) {
        ReaderSettingLine(setting.id, label, available, READER_ANDROID_TOUCH_TARGET * 3) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
            ) {
                slider(Modifier.weight(1f))
                Text(
                    "${sliderValue.roundToInt()}px",
                    style = theme.typography.label,
                    color = theme.colors.textSecondary,
                )
            }
        }
    } else {
        val lower = remember(speech, number, setting) { speech?.steppedSpeed(number, false) }
        val higher = remember(speech, number, setting) { speech?.steppedSpeed(number, true) }
        ReaderSettingLine(setting.id, label, available, READER_ANDROID_TOUCH_TARGET * 2 + theme.spacing.eight) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                IconButton(
                    onClick = { onChange(lower?.toString() ?: numberSettingValue(setting, number - setting.step)) },
                    enabled = available && number > (lower ?: setting.minimum),
                    modifier = if (speech != null) Modifier.testTag("reader-tts-slower")
                        else Modifier.semantics { contentDescription = "${label} −" },
                ) {
                    Icon(Icons.Default.Remove, if (speech != null) stringResource(R.string.reader_tts_slower) else null,
                        Modifier.size(Metrics.SettingIconSize.dp))
                }
                Text(
                    when {
                        speech != null -> readerSpeechRate(number)
                        number == 0.0 && setting.id in setOf("optimalLineLength", "columnGap", "headingScale") ->
                            stringResource(R.string.reader_style_auto)
                        setting.id.endsWith("Zoom") -> java.text.NumberFormat.getPercentInstance().format(number)
                        fontSize -> "${java.text.NumberFormat.getNumberInstance().format(sliderValue)}px"
                        else -> java.text.NumberFormat.getNumberInstance().format(number)
                    },
                    Modifier.sizeIn(minWidth = theme.spacing.eight).then(
                        if (fontSize) Modifier.clickable(enabled = available, role = Role.Button) { adjusting = true }
                            .heightIn(min = READER_ANDROID_TOUCH_TARGET).wrapContentHeight(Alignment.CenterVertically)
                        else Modifier,
                    ),
                    style = theme.typography.label, fontSize = Metrics.SettingValueSize.sp,
                    color = if (available) theme.colors.textPrimary else theme.colors.textSecondary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                IconButton(
                    onClick = { onChange(higher?.toString() ?: numberSettingValue(setting,
                        if (number != 0.0) number + setting.step else when (setting.id) {
                            "optimalLineLength" -> 32.0
                            "columnGap" -> 24.0
                            "headingScale" -> 1.2
                            else -> setting.step
                        },
                    )) },
                    enabled = available && number < (higher ?: setting.maximum),
                    modifier = if (speech != null) Modifier.testTag("reader-tts-faster")
                        else Modifier.semantics { contentDescription = "${label} +" },
                ) {
                    Icon(Icons.Default.Add, if (speech != null) stringResource(R.string.reader_tts_faster) else null,
                        Modifier.size(Metrics.SettingIconSize.dp))
                }
            }
        }
        if (fontSize && adjusting) ReaderActionSheet(label, { adjusting = false }, R.string.reader_appearance) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
                slider(Modifier.weight(1f))
                Text("${java.text.NumberFormat.getNumberInstance().format(sliderValue)}px", style = theme.typography.label)
            }
        }
    }
    description?.let {
        Text(it, Modifier.padding(horizontal = theme.spacing.oneAndHalf).padding(bottom = theme.spacing.one),
            style = theme.typography.caption, color = theme.colors.textSecondary)
    }
}

private fun numberSettingValue(setting: com.ermao.library.shared.modules.reader.ReaderSettingDefinition, number: Double): String {
    val bounded = number.coerceIn(setting.minimum, setting.maximum)
    return if (setting.step >= 1) bounded.roundToInt().toString() else (kotlin.math.round(bounded * 100) / 100).toString()
}

@Composable
private fun ReaderNotesPanel(
    tools: com.ermao.library.features.reader.application.ReaderTextTools?,
    onOpen: (String, com.ermao.library.shared.modules.reader.ReaderAnnotation) -> Unit,
    onEdit: (String, com.ermao.library.shared.modules.reader.ReaderAnnotation) -> Unit,
    onRename: (String, String) -> Boolean,
    capabilities: ReaderCapabilities,
    morphology: ReaderMorphology,
    bookmarks: List<ReaderBookmark>,
    currentLocation: ReaderLocation?,
    pdfBookmarkPages: Map<String, Int>,
    bookmarkActive: Boolean,
    syncPending: Boolean,
    navigationFailed: Boolean,
    onToggleBookmark: () -> Unit,
    onJump: (String) -> Unit,
    onRemove: (String) -> Unit,
    snackbarHostState: SnackbarHostState,
    onDismiss: () -> Unit,
) {
    var selectedTab by remember { mutableStateOf("bookmarks") }
    val noteState = tools?.notes?.collectAsStateWithLifecycle()?.value
    ReaderPanelWorkspace(
        title = if (tools != null || morphology == ReaderMorphology.Reflowable) R.string.reader_notes else R.string.reader_bookmarks,
        onDismiss = onDismiss,
        snackbarHostState = snackbarHostState,
    ) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(WarmPageThemeValues.spacing.half),
        ) {
            if (navigationFailed) Text(stringResource(R.string.reader_navigation_failed), color = MaterialTheme.colorScheme.error)
            if (tools != null || morphology == ReaderMorphology.Reflowable) {
                ReaderNotesTabs(
                    selected = selectedTab,
                    onSelect = { selectedTab = it },
                )
            }
            val tabs = rememberSaveableStateHolder()
            tabs.SaveableStateProvider(selectedTab) {
                if (selectedTab == "bookmarks") {
                    val bookmarkLabel = if (bookmarkActive) R.string.reader_remove_current_location
                        else R.string.reader_add_current_location
                    if (syncPending) Text(stringResource(R.string.reader_bookmarks_pending),
                        color = WarmPageThemeValues.colors.textSecondary, style = WarmPageThemeValues.typography.caption)
                    if (bookmarks.isEmpty()) {
                        ReaderSettingGroup {
                            ReaderSettingAction("bookmark", stringResource(bookmarkLabel),
                                enabled = capabilities.supportsBookmarks, onClick = onToggleBookmark)
                        }
                        ReaderPanelEmpty(Icons.Outlined.Bookmark, R.string.reader_bookmarks_empty,
                            R.string.reader_bookmarks_empty_hint)
                    } else {
                        ReaderBookmarkList(tools, bookmarks, onJump, onRename, onRemove,
                            pdfPages = pdfBookmarkPages,
                            pdfPage = (currentLocation as? PdfReaderLocation)?.pageIndex,
                            comicPage = (currentLocation as? ComicReaderLocation)?.pageIndex) {
                            ReaderPanelTool(bookmarkLabel, if (bookmarkActive) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                enabled = capabilities.supportsBookmarks, onClick = onToggleBookmark)
                        }
                    }
                } else if (tools != null && noteState != null) {
                    Column(Modifier.fillMaxWidth().weight(1f)) {
                        ReaderAnnotationList(tools, noteState, onOpen, onEdit, snackbarHostState)
                    }
                } else {
                    ReaderPanelEmpty(Icons.AutoMirrored.Outlined.Notes, R.string.reader_annotations_empty)
                }
            }
        }
    }
}

@Composable
private fun ReaderNotesTabs(
    selected: String,
    onSelect: (String) -> Unit,
) {
    ReaderChoiceRow(
        options = listOf(
            ReaderCompactOption("bookmarks", stringResource(R.string.reader_bookmarks), icon = Icons.Outlined.Bookmark),
            ReaderCompactOption("annotations", stringResource(R.string.reader_annotations), icon = Icons.Outlined.EditNote),
        ),
        value = selected,
        enabled = true,
        role = Role.Tab, compact = true,
        onChange = onSelect,
    )
}

@Composable
private fun ReaderContentsPanel(
    comicVolumes: ComicVolumeNavigation?,
    onComicVolume: (com.ermao.library.shared.modules.reader.ComicVolume) -> Unit,
    tools: com.ermao.library.features.reader.application.ReaderTextTools?,
    markedPages: Set<Int>,
    loadComicPreview: ComicPreviewLoader,
    state: ReaderContentsLoadState,
    navigation: com.ermao.library.features.reader.application.ReaderTextNavigation?,
    volumes: ReaderVolumes?,
    presentationProgress: Double?,
    morphology: ReaderMorphology,
    currentLocation: ReaderLocation?,
    currentEntryId: String?,
    pdfController: ReaderScreenController?,
    positioningReady: Boolean,
    pendingEntryId: String?,
    navigationFailed: Boolean,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onSelect: (ReaderTocEntry) -> Unit,
) {
    val readyState = state as? ReaderContentsLoadState.Ready
    val currentEntry = if (morphology == ReaderMorphology.Reflowable)
        readyState?.entries?.firstOrNull { it.entry.id == currentEntryId } else null
    val physicalCount = pdfController?.pdfPageCount ?: readyState?.entries?.size ?: 0
    val hasOutline = remember(readyState, physicalCount, morphology) {
        val entries = readyState?.entries.orEmpty()
        // The numeric fallback already has a page picker. Sparse or duplicate numeric targets still form an outline.
        morphology == ReaderMorphology.Pdf && (entries.size != physicalCount || entries.withIndex().any { (index, node) ->
            node.entry.index != index || node.entry.title != (index + 1).toString()
        })
    }
    val subtitle = when {
        morphology == ReaderMorphology.Reflowable && currentEntry != null -> {
            val location = currentLocation as? ReflowReaderLocation
            val percent = location?.totalProgression ?: location?.progression ?: 0.0
            val formatter = java.text.NumberFormat.getNumberInstance().apply {
                minimumFractionDigits = 1
                maximumFractionDigits = 1
            }
            "${currentEntry.entry.title} · ${formatter.format(percent * 100)}%"
        }
        morphology == ReaderMorphology.Comic && currentLocation is ComicReaderLocation ->
            stringResource(
                R.string.reader_comic_toc_detail,
                currentLocation.pageIndex + 1,
                readyState?.entries?.size ?: 0,
            )
        morphology == ReaderMorphology.Pdf && currentLocation is PdfReaderLocation ->
            pluralStringResource(
                R.plurals.reader_pdf_page_count_detail,
                physicalCount,
                currentLocation.pageIndex + 1,
                physicalCount,
            )
        else -> null
    }
    ReaderPanelWorkspace(
        title = R.string.reader_contents_title,
        subtitle = subtitle,
        onDismiss = onDismiss,
    ) {
        Column(Modifier.fillMaxSize()) {
        when (state) {
            ReaderContentsLoadState.NotRequested,
            ReaderContentsLoadState.Loading -> Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag(READER_CONTENTS_LOADING_TEST_TAG),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    Text(
                        stringResource(R.string.reader_contents_loading),
                        color = WarmPageThemeValues.colors.textSecondary,
                    )
                }
            }
            ReaderContentsLoadState.Failed -> Column(
                Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    stringResource(R.string.reader_contents_load_failed),
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(12.dp))
                ReaderPanelTool(R.string.retry_action, Icons.Outlined.Refresh, onClick = onRetry)
            }
            is ReaderContentsLoadState.Ready -> if (morphology == ReaderMorphology.Reflowable) {
                ReaderTextContents(state.entries, navigation, currentEntryId, positioningReady && currentLocation != null,
                    pendingEntryId, navigationFailed, onSelect, volumes,
                    readerTotalProgression(currentLocation, state.entries.lastIndex, presentationProgress)?.times(100.0),
                    tools?.notes?.collectAsStateWithLifecycle()?.value?.book)
            } else if (morphology == ReaderMorphology.Comic && state.entries.isNotEmpty()) {
                if (navigationFailed) Text(stringResource(R.string.reader_navigation_failed), color = MaterialTheme.colorScheme.error)
                if (comicVolumes != null && comicVolumes.index >= 0 && comicVolumes.ordered.size > 1) {
                    var choosing by remember { mutableStateOf(false) }
                    val label = stringResource(R.string.reader_toc_volumes)
                    ReaderSettingLink("comicVolumes", label, comicVolumes.ordered[comicVolumes.index].title) {
                        choosing = true
                    }
                    if (choosing) ReaderActionSheet(label, { choosing = false }, R.string.reader_contents_title) {
                        LazyColumn(state = rememberLazyListState(initialFirstVisibleItemIndex = comicVolumes.index)) {
                            itemsIndexed(comicVolumes.ordered, key = { _, volume -> volume.resourceId }) { index, volume ->
                                ReaderSettingOption("comicVolumes", volume.title, index == comicVolumes.index,
                                    Modifier.testTag("reader-comic-volume-$index"), enabled = !comicVolumes.offline || volume.downloaded) {
                                    choosing = false
                                    if (index != comicVolumes.index) onComicVolume(volume)
                                }
                            }
                        }
                    }
                }
                ComicPageGrid(
                    entries = state.entries, current = (currentLocation as? ComicReaderLocation)?.pageIndex ?: 0,
                    enabled = pendingEntryId == null, loader = loadComicPreview, onSelect = onSelect,
                    markedPages = markedPages,
                )
            } else if (morphology == ReaderMorphology.Pdf && pdfController != null && physicalCount > 0) {
                if (navigationFailed) Text(stringResource(R.string.reader_navigation_failed), color = MaterialTheme.colorScheme.error)
                ReaderPdfFinder(
                    controller = pdfController,
                    count = physicalCount,
                    current = (currentLocation as? PdfReaderLocation)?.pageIndex ?: 0,
                    outline = if (hasOutline) state.entries else emptyList(),
                    enabled = pendingEntryId == null, onSelect = onSelect, onDismiss = onDismiss,
                )
            } else ReaderPanelEmpty(settingIcon("Pages"), R.string.reader_contents_empty)
        }
    }
    }
}

private sealed interface ReaderContentsLoadState {
    data object NotRequested : ReaderContentsLoadState
    data object Loading : ReaderContentsLoadState
    data object Failed : ReaderContentsLoadState
    data class Ready(val entries: List<ReaderTocNode>) : ReaderContentsLoadState
}

private fun readerContentsEntrySelected(current: ReaderLocation?, entry: ReaderLocation): Boolean = when {
    current is ComicReaderLocation && entry is ComicReaderLocation ->
        current.resourceHref == entry.resourceHref && current.pageIndex == entry.pageIndex
    current is PdfReaderLocation && entry is PdfReaderLocation -> current.pageIndex == entry.pageIndex
    else -> false
}

@Composable
internal fun ReaderPanelWorkspace(
    title: Int,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    snackbarHostState: SnackbarHostState? = null,
    content: @Composable () -> Unit,
) {
    val theme = WarmPageThemeValues
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(
                    start = readerConsoleContentInset(),
                    top = theme.spacing.half,
                    end = readerConsoleContentInset(),
                ),
        ) {
            ReaderSheetHeader(title, subtitle, onDismiss)
            Spacer(Modifier.height(theme.spacing.half))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                content()
            }
        }
        snackbarHostState?.let { hostState ->
            WarmPageSnackbarHost(
                hostState = hostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = theme.spacing.two, vertical = theme.spacing.one),
            )
        }
    }
}

@Composable
private fun ReaderSheetHeader(
    title: Int,
    subtitle: String?,
    onDismiss: () -> Unit,
) {
    val theme = WarmPageThemeValues
    Row(Modifier.fillMaxWidth().heightIn(min = READER_ANDROID_TOUCH_TARGET),
        verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.size(READER_ANDROID_TOUCH_TARGET))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(title), Modifier.semantics { heading() },
                style = theme.typography.sectionTitle, fontSize = Metrics.SettingTitleSize.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = theme.colors.textPrimary)
            subtitle?.let {
                Text(it, style = theme.typography.readerAuxiliary, color = theme.colors.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        ReaderPanelIconButton(stringResource(R.string.reader_done), Icons.Default.Close, onClick = onDismiss)
    }
}

private fun currentBookmark(bookmarks: List<ReaderBookmark>, location: ReaderLocation?): Boolean =
    bookmarks.any { it.isCurrent(location) }

private fun ReaderBookmark.isCurrent(location: ReaderLocation?): Boolean {
    val presentation = position.presentation
    return when (location) {
        is ReflowReaderLocation ->
            presentation.isTextBookmarkAt(location.resourceKey, location.totalProgression ?: location.progression ?: 0.0)
        is ComicReaderLocation -> comicPage?.pageIndex == location.pageIndex
        else -> false
    }
}

@Composable
private fun ReaderSystemBarAppearance(surface: Color) {
    val activity = LocalActivity.current
    val view = LocalView.current
    DisposableEffect(activity, view) {
        val window = activity?.window ?: return@DisposableEffect onDispose {}
        val controller = WindowCompat.getInsetsController(window, view)
        val statusBars = WindowInsetsCompat.Type.statusBars()
        val wasVisible = ViewCompat.getRootWindowInsets(view)?.isVisible(statusBars) ?: true
        val previousBehavior = controller.systemBarsBehavior
        val hideStatusBar = {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(statusBars)
        }
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) hideStatusBar()
        }
        val observer = view.viewTreeObserver
        observer.addOnWindowFocusChangeListener(listener)
        hideStatusBar()
        onDispose {
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
            controller.systemBarsBehavior = previousBehavior
            if (wasVisible) controller.show(statusBars) else controller.hide(statusBars)
        }
    }
    DisposableEffect(activity, view, surface) {
        val window = activity?.window ?: return@DisposableEffect onDispose {}
        val controller = WindowCompat.getInsetsController(window, view)
        val previousLightStatusBars = controller.isAppearanceLightStatusBars
        val previousLightNavigationBars = controller.isAppearanceLightNavigationBars
        val previousNavigationBarContrast = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced
        } else {
            null
        }
        val useDarkForeground = surface.luminance() >= SYSTEM_BAR_LIGHT_SURFACE_LUMINANCE
        controller.isAppearanceLightStatusBars = useDarkForeground
        controller.isAppearanceLightNavigationBars = useDarkForeground
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        onDispose {
            controller.isAppearanceLightStatusBars = previousLightStatusBars
            controller.isAppearanceLightNavigationBars = previousLightNavigationBars
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && previousNavigationBarContrast != null) {
                window.isNavigationBarContrastEnforced = previousNavigationBarContrast
            }
        }
    }
}

@Composable
private fun KeepScreenAwake(enabled: Boolean) {
    val activity = LocalActivity.current
    DisposableEffect(activity, enabled) {
        if (enabled) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

@Composable private fun BoxScope.ReaderOpeningIndicator() {
    Surface(Modifier.align(Alignment.Center).padding(32.dp), shape = MaterialTheme.shapes.large) {
        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            CircularProgressIndicator(Modifier.size(28.dp)); Text(stringResource(R.string.reader_loading))
        }
    }
}

@Composable private fun BoxScope.ReaderOpenError(
    error: ReaderError,
    onClose: () -> Unit,
    onRetryOpen: (() -> Unit)?,
    onReadFromStart: (() -> Unit)?,
) {
    val expiredComic = error.code == ReaderErrorCode.PublicationChanged &&
        error.safeContext["code"] == ReaderSafetyErrorCode.COMIC_RESOURCE_CHANGED.name
    val message = when (error.code) {
        ReaderErrorCode.UnsupportedFormat -> R.string.reader_error_unsupported
        ReaderErrorCode.CorruptFile -> R.string.reader_error_corrupt
        ReaderErrorCode.DrmProtected -> R.string.reader_error_drm
        ReaderErrorCode.ParseFailed -> R.string.reader_error_parse
        ReaderErrorCode.ReadFailed -> R.string.reader_error_read
        ReaderErrorCode.SecurityRejected -> R.string.reader_error_security
        ReaderErrorCode.ResourceMissing -> R.string.reader_error_missing
        ReaderErrorCode.PublicationUnavailable -> R.string.reader_error_publication_unavailable
        ReaderErrorCode.PublicationChanged -> if (expiredComic) R.string.reader_comic_changed else R.string.reader_error_publication_changed
        ReaderErrorCode.Unauthorized -> R.string.reader_error_unauthorized
        ReaderErrorCode.Forbidden -> R.string.reader_error_forbidden
        ReaderErrorCode.InvalidResponse -> R.string.reader_error_invalid_response
        ReaderErrorCode.ServerUnavailable -> R.string.reader_error_server_unavailable
        ReaderErrorCode.RequestTimeout -> R.string.reader_error_timeout
        ReaderErrorCode.TlsFailure -> R.string.reader_error_tls
        ReaderErrorCode.RateLimited -> R.string.reader_error_rate_limited
        ReaderErrorCode.TxtNulCharacter -> R.string.reader_error_txt_nul
        ReaderErrorCode.TxtEncodingUnsupported -> R.string.reader_error_txt_encoding
        ReaderErrorCode.TxtEmpty -> R.string.reader_error_txt_empty
        ReaderErrorCode.OutOfMemoryRisk -> R.string.reader_error_memory
        ReaderErrorCode.PublicationTooLarge -> R.string.reader_error_publication_too_large
        ReaderErrorCode.LocationRestoreFailed -> R.string.reader_error_location
        ReaderErrorCode.NetworkUnavailable -> R.string.reader_error_network
        ReaderErrorCode.ReaderEngineError -> R.string.reader_error_generic
        ReaderErrorCode.RangeUnsupported -> R.string.reader_error_pdf_range_unsupported
        ReaderErrorCode.RangeInvalid -> R.string.reader_error_pdf_range_invalid
        ReaderErrorCode.PdfEngineLimit -> R.string.reader_error_pdf_engine_limit
        ReaderErrorCode.PdfPageLimit -> R.string.reader_error_pdf_page_limit
        ReaderErrorCode.ResourceChanged -> R.string.reader_error_pdf_resource_changed
        ReaderErrorCode.CacheIo -> R.string.reader_error_pdf_cache
        ReaderErrorCode.Invalid -> R.string.reader_error_pdf_invalid
        ReaderErrorCode.PageLoadFailed -> R.string.reader_error_pdf_page_load
        ReaderErrorCode.RenderFailed -> R.string.reader_error_pdf_render
        ReaderErrorCode.ComicArchiveOpenFailed -> R.string.reader_error_comic_open
        ReaderErrorCode.ComicArchiveEncrypted -> R.string.reader_error_comic_encrypted
        ReaderErrorCode.ComicArchivePartMissing -> R.string.reader_error_comic_part_missing
        ReaderErrorCode.ComicArchiveFormatUnsupported -> R.string.reader_error_comic_format
        ReaderErrorCode.ComicArchiveCorrupt -> R.string.reader_error_comic_corrupt
        ReaderErrorCode.ComicPageDecodeFailed -> R.string.reader_error_comic_page_decode
        ReaderErrorCode.ComicOutOfMemoryRisk -> R.string.reader_error_comic_memory
    }
    Surface(Modifier.align(Alignment.Center).padding(24.dp), shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.reader_error_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp)); Text(stringResource(message))
            val stageLabel = when (error.safeContext["stage"]) {
                "manifest" -> R.string.reader_error_stage_manifest
                "positions" -> R.string.reader_error_stage_positions
                "chapter" -> R.string.reader_error_stage_chapter
                "resource" -> R.string.reader_error_stage_resource
                else -> null
            }
            stageLabel?.let { label ->
                Text(stringResource(R.string.reader_error_stage, stringResource(label)), style = MaterialTheme.typography.bodySmall)
            }
            error.safeContext["code"]?.let { code ->
                Text(stringResource(R.string.reader_error_code, code), style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(20.dp))
            val button = if (onReadFromStart == null) Modifier else Modifier.fillMaxWidth()
            onRetryOpen?.let { retry ->
                Button(retry, button) { Text(stringResource(if (expiredComic) R.string.reader_comic_reload else R.string.reader_retry_open)) }
            }
            onReadFromStart?.let { start ->
                Button(start, button) { Text(stringResource(R.string.reader_pdf_start_over)) }
            }
            Button(onClose, button) { Text(stringResource(R.string.reader_close)) }
        }
    }
}

internal const val READER_NAVIGATOR_CONTAINER_ID = 0x3A110001
internal const val READER_NAVIGATOR_TEST_TAG = "reader-navigator"
internal const val READER_READY_TEST_TAG = "reader-ready"
internal const val READER_PREVIOUS_TEST_TAG = "reader-previous"
internal const val READER_NEXT_TEST_TAG = "reader-next"
internal const val READER_CONTENTS_TEST_TAG = "reader-contents"
internal const val READER_CONTENTS_LIST_TEST_TAG = "reader-contents-list"
internal const val READER_CONTENTS_LOADING_TEST_TAG = "reader-contents-loading"
internal const val READER_SETTINGS_TEST_TAG = "reader-settings"
internal const val READER_PROGRESS_TEST_TAG = "reader-progress"
internal const val READER_PASSIVE_STATUS_TEST_TAG = "reader-passive-status"
internal const val READER_LINE_HEIGHT_TEST_TAG = "reader-line-height"
internal const val READER_PREFERENCES_SCROLL_TEST_TAG = "reader-preferences-scroll"
internal const val READER_SHEET_TEST_TAG = "reader-sheet"
internal const val READER_PANEL_WORKSPACE_TEST_TAG = "reader-panel-workspace"
private const val PROGRESS_SEEK_FEEDBACK_TIMEOUT_MILLIS = 4_000L
private const val SYSTEM_BAR_LIGHT_SURFACE_LUMINANCE = 0.5f
private val READER_WIDE_VIEWPORT_MIN_WIDTH = 640.dp

private val READER_HOME_CONTENT_HEIGHT = GeneratedDesignTokens.ReaderControls.HomeContentHeight.dp
private val READER_HOME_PROGRESS_HEIGHT =
    (GeneratedDesignTokens.ReaderControls.HomeContentHeight - GeneratedDesignTokens.ReaderControls.NavigationHeight).dp
private val READER_NAVIGATION_HEIGHT = GeneratedDesignTokens.ReaderControls.NavigationHeight.dp
private val READER_COMPACT_CONTROL_HEIGHT = GeneratedDesignTokens.ReaderControls.CompactControlHeight.dp
internal val READER_ANDROID_TOUCH_TARGET = GeneratedDesignTokens.Accessibility.MinimumTouchTarget.Android.dp
private val READER_THEME_SWATCH_TOUCH_TARGET = READER_ANDROID_TOUCH_TARGET
private val READER_THEME_SWATCH_SIZE = GeneratedDesignTokens.ReaderControls.ThemeSwatchSize.dp

private fun readerConsoleContentInset(): androidx.compose.ui.unit.Dp =
    GeneratedDesignTokens.ReaderControls.ContentInset.dp
