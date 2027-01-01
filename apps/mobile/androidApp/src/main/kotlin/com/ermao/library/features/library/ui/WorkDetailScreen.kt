package com.ermao.library.features.library.ui

import android.text.Html
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Source
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.features.content.BookIdentityLayout
import com.ermao.library.features.content.BookIdentityTitle
import com.ermao.library.features.content.bookFrontispiece
import com.ermao.library.features.content.bookPaperColor
import com.ermao.library.features.content.model.BookDetailContent
import com.ermao.library.features.content.model.ChapterReadingState
import com.ermao.library.features.content.model.LibraryScope
import com.ermao.library.features.content.model.ResourceContent
import com.ermao.library.features.content.ui.BookCover
import com.ermao.library.features.content.ui.ContentCover
import com.ermao.library.features.content.ui.CoverRole
import com.ermao.library.features.content.ui.ReadingProgressTrack
import com.ermao.library.features.content.ui.compactCoverGridColumnCount
import com.ermao.library.features.content.ui.compactCoverGridItemWidth
import com.ermao.library.features.downloads.DownloadRecord as AndroidDownloadRecord
import com.ermao.library.features.downloads.DownloadStatus as AndroidDownloadStatus
import com.ermao.library.features.downloads.downloadManagementItem
import com.ermao.library.features.library.application.WorkDetailUiState
import com.ermao.library.features.workmanagement.ManagementAnchor
import com.ermao.library.features.workmanagement.ManagementIdentityScope
import com.ermao.library.features.workmanagement.application.WorkManagementCompletion
import com.ermao.library.features.workmanagement.application.WorkManagementViewModel
import com.ermao.library.platform.persistence.AndroidCoverCache
import com.ermao.library.shared.modules.downloads.DownloadManagementAction
import com.ermao.library.shared.modules.downloads.DownloadManagementOutcome
import com.ermao.library.shared.modules.downloads.DownloadManagementPolicy
import com.ermao.library.shared.modules.downloads.DownloadManagementResult
import com.ermao.library.shared.modules.downloads.DownloadManagementStatus
import com.ermao.library.shared.modules.library.BookContentEntry
import com.ermao.library.shared.modules.library.BookContentSort
import com.ermao.library.shared.modules.library.BookContentsPage
import com.ermao.library.shared.modules.library.BookDetailActionScope
import com.ermao.library.shared.modules.library.BookDetailDownloadState
import com.ermao.library.shared.modules.library.BookDetailDownloadSummary
import com.ermao.library.shared.modules.offline.OfflineBookAvailability
import com.ermao.library.shared.modules.library.BookDetailObjectKind
import com.ermao.library.shared.modules.library.BookDetailPresentation
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.ResourceReadingUnitsPage
import com.ermao.library.shared.modules.library.domain.ReadingUnit
import com.ermao.library.shared.modules.library.readingResourceTitle
import com.ermao.library.shared.modules.library.resolveBookDetailActionScope
import com.ermao.library.shared.modules.library.summarizeBookDetailDownloads
import com.ermao.library.shared.modules.library.summarizeManagedBookDownloads
import com.ermao.library.shared.modules.reader.ReaderDeliveryMode
import com.ermao.library.shared.modules.reader.ReaderFormatSupport
import com.ermao.library.shared.modules.workmanagement.ManagementMenuContext
import com.ermao.library.shared.modules.workmanagement.ManagementObject
import com.ermao.library.shared.modules.workmanagement.ManagementTarget
import com.ermao.library.shared.modules.workmanagement.domain.ManagedReadingStatus
import com.ermao.library.ui.components.WarmPageActionMenu
import com.ermao.library.ui.components.WarmPageActionSheet
import com.ermao.library.ui.components.WarmPageChoice
import com.ermao.library.ui.components.WarmSettingsCheckboxRow
import com.ermao.library.ui.components.WarmSettingsRadioRow
import com.ermao.library.ui.components.WarmPageEmptyState
import com.ermao.library.ui.components.WarmPageErrorState
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.components.WarmPageLoadingState
import com.ermao.library.ui.components.WarmPageMenuAction
import com.ermao.library.ui.components.WarmPageMenuItem
import com.ermao.library.ui.components.WarmPageMenuOption
import com.ermao.library.ui.components.WarmPageNavigationAction
import com.ermao.library.ui.components.WarmPagePrimaryAction
import com.ermao.library.ui.components.WarmPageScaffold
import com.ermao.library.ui.components.WarmPageSecondaryAction
import com.ermao.library.ui.components.WarmPageSegmentedControl
import com.ermao.library.ui.components.WarmPageSingleChoiceMenu
import com.ermao.library.shared.core.feedback.OperationFeedbackKind
import com.ermao.library.ui.components.rememberWarmPageFeedbackState
import com.ermao.library.ui.components.showFeedback
import com.ermao.library.ui.components.WarmPageSnackbarHost
import com.ermao.library.ui.components.WarmPageTopBarRole
import com.ermao.library.ui.components.warmPageActionHorizontalPadding
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkDetailScreen(
    state: WorkDetailUiState,
    repository: ContentRepository,
    context: ContentRequestContext,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onSelectResource: (String) -> Unit,
    onOpenSourceNode: (String?) -> Unit,
    onSelectContentsSort: (BookContentSort) -> Unit,
    onSelectContentsPage: (Int) -> Unit,
    onSelectReadingUnitsPage: (Int) -> Unit,
    onRetrySurface: () -> Unit,
    onOpenShelfPicker: () -> Unit,
    onDismissShelfPicker: () -> Unit,
    onToggleShelf: (String) -> Unit,
    onSaveShelves: () -> Unit,
    onShelfSaveFeedbackShown: () -> Unit,
    onViewShelves: () -> Unit,
    onOpenFacet: (LibraryScope, String) -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit = {},
    downloadRecordsByResource: Map<String, AndroidDownloadRecord> = emptyMap(),
    availability: OfflineBookAvailability? = null,
    downloadFailuresByResource: Map<String, String> = emptyMap(),
    onDownloadResource: (String) -> Unit = {},
    onCancelDownload: (String) -> Unit = {},
    onRemoveDownload: (AndroidDownloadRecord) -> Unit = {},
    onOpenMultiDownload: () -> Unit = {},
    onDismissMultiDownload: () -> Unit = {},
    onRetryMultiDownload: () -> Unit = {},
    onToggleMultiDownloadFolder: (String) -> Unit = {},
    onEnsureMultiDownloadFolderLoaded: (String) -> Unit = {},
    activeDownloadResourceIds: Set<String> = emptySet(),
    onRefreshDownloadFacts: (Set<String>) -> Unit = {},
    onRetryMultiDownloadFolder: (String?) -> Unit = { onRetryMultiDownload() },
    onExecuteDownloadAction: (
        DownloadManagementAction,
        Set<String>,
        Set<String>,
        (List<DownloadManagementResult>) -> Unit,
    ) -> Unit = { action, resourceIds, _, completion ->
        completion(resourceIds.sorted().map { resourceId ->
            DownloadManagementResult(resourceId, action, DownloadManagementOutcome.Skipped)
        })
    },
    onOpenSelectedResource: (ResourceContent) -> Unit = {},
    onListen: (ResourceContent) -> Unit = {},
    onOpenReadingUnit: (ResourceContent, com.ermao.library.shared.modules.library.domain.ReadingUnit) -> Unit = { _, _ -> },
    onOpenDownloadedResource: (AndroidDownloadRecord) -> Unit = {},
    onSelectReadingStatus: (BookDetailActionScope, WorkReadingStatus) -> Unit = { _, _ -> },
    onReadingStatusChanged: (BookDetailActionScope) -> Unit = {},
    managementViewModel: WorkManagementViewModel? = null,
    canManageSystem: Boolean = managementViewModel != null,
    onBookDeleted: () -> Unit = {},
) {
    // Audio is a first-class player destination. The shell owns the shared bootstrap/engine
    // adapter; this detail surface only emits the same resource intent as other media types.
    val openResource: (ResourceContent) -> Unit = onOpenSelectedResource
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val latestRefresh by androidx.compose.runtime.rememberUpdatedState(onRefresh)
    val metadataPending = state.content?.let { it.metadataPending || it.metadataOnlineState in setOf("PENDING", "RUNNING", "RETRY") } == true
    LaunchedEffect(state.content?.book?.id, metadataPending, lifecycleOwner) {
        if (metadataPending) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                while (true) {
                    kotlinx.coroutines.delay(2_000)
                    latestRefresh()
                }
            }
        }
    }

    val selectedResource = state.resolveReadingResource()
    val pageActionScope = state.detailActionScope()
    var pendingReadingStatusScope by remember(state.content?.book?.id) {
        mutableStateOf<BookDetailActionScope?>(null)
    }
    var pendingDownloadedOpen by remember { mutableStateOf<AndroidDownloadRecord?>(null) }
    var coverRefreshToken by remember { mutableIntStateOf(0) }
    val appContext = LocalContext.current.applicationContext
    val snackbarHostState = rememberWarmPageFeedbackState()
    val snackbarScope = rememberCoroutineScope()
    val shelvesUpdatedMessage = stringResource(R.string.work_shelves_updated)
    val managementUpdatedMessage = stringResource(R.string.management_updated)
    val readingStatusUpdatedMessage = stringResource(R.string.work_reading_status_updated)
    val coverUpdatedMessage = stringResource(R.string.management_cover_updated)
    val rescanQueuedMessage = stringResource(R.string.management_rescan_queued)
    val metadataAppliedMessage = stringResource(R.string.management_metadata_applied)
    val viewShelvesLabel = stringResource(R.string.view_shelves_action)
    val shelfPickerSheetStrings = ShelfPickerSheetStrings(
        title = stringResource(R.string.work_shelf_picker_title),
        loadFailed = stringResource(R.string.work_shelf_load_failed),
        saveFailed = stringResource(R.string.work_shelf_save_failed),
        retry = stringResource(R.string.retry_action),
        empty = stringResource(R.string.work_shelf_empty),
        save = stringResource(R.string.work_shelf_save),
    )
    val currentReadingStatus = if (state.isBookRoot) {
        workReadingStatus(
            completed = state.content?.completed == true,
            progressPercent = state.content?.resources
                ?.firstOrNull { it.hasReadingProgress }
                ?.progressPercent,
            hasReadingProgress = state.content?.resources?.any { it.hasReadingProgress } == true,
        )
    } else selectedResource?.let { resource ->
        workReadingStatus(
            completed = resource.completed,
            progressPercent = resource.progressPercent,
            hasReadingProgress = resource.hasReadingProgress,
        )
    } ?: WorkReadingStatus.Unread
    val managementState by managementViewModel?.uiState?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(null) }
    val managementFailureMessage = stringResource(
        R.string.management_failed,
        managementState?.errorCode.orEmpty(),
    )
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onRefresh() }
    LaunchedEffect(state.isMultiDownloadVisible, pendingDownloadedOpen) {
        if (!state.isMultiDownloadVisible) {
            pendingDownloadedOpen?.let { record ->
                pendingDownloadedOpen = null
                onOpenDownloadedResource(record)
            }
        }
    }
    val selectedDownloadFailure = selectedResource?.let { downloadFailuresByResource[it.id] }
    val downloadFailureMessage = if (selectedDownloadFailure == "DOWNLOAD_BOOTSTRAP_INVALID") {
        stringResource(R.string.download_bootstrap_invalid)
    } else {
        stringResource(
            R.string.work_download_failed,
            selectedDownloadFailure.orEmpty(),
        )
    }
    LaunchedEffect(selectedResource?.id, selectedDownloadFailure) {
        if (selectedDownloadFailure != null) {
            snackbarHostState.showFeedback(downloadFailureMessage, OperationFeedbackKind.Failure)
        }
    }
    LaunchedEffect(state.shelfSaveCompleted) {
        if (state.shelfSaveCompleted) {
            snackbarScope.launch {
                val result = snackbarHostState.showFeedback(
                    kind = OperationFeedbackKind.Action,
                    message = shelvesUpdatedMessage,
                    actionLabel = viewShelvesLabel,
                    withDismissAction = true,
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) onViewShelves()
            }
            onShelfSaveFeedbackShown()
        }
    }
    val theme = WarmPageThemeValues
    val detailListState = rememberLazyListState()
    val identityScrolledAway by remember(detailListState) {
        derivedStateOf { detailListState.firstVisibleItemIndex > 0 }
    }
    val hasIdentityHeader = state.isBookRoot || state.presentation == BookDetailPresentation.ResourceDetail
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(theme.colors.canvas)
            .testTag("work-detail"),
    ) {
        WarmPageScaffold(
            role = WarmPageTopBarRole.Detail,
            title = if (hasIdentityHeader && !identityScrolledAway) {
                stringResource(R.string.work_detail_title)
            } else {
                workDetailPageContent(state)?.book?.title ?: stringResource(R.string.work_detail_title)
            },
            modifier = Modifier.fillMaxSize(),
            navigation = WarmPageNavigationAction(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                label = stringResource(R.string.navigate_back),
                onClick = onBack,
            ),
            actionContent = {
                if (!state.isBookRoot && !state.isLoading && state.content != null &&
                    state.presentation == BookDetailPresentation.ContentBrowser && state.contents != null
                ) {
                    val currentNode = state.contents.currentNode
                    DirectoryControlMenu(
                        onDownload = onOpenMultiDownload,
                        target = ManagementTarget(ManagementObject.Directory, state.content.book.id, currentNode.sourceNodeId, currentNode.title),
                        menuContext = ManagementMenuContext(hasRepresentativeResource = currentNode.representativeResourceId != null),
                    )
                }
            },
            snackbarHost = { WarmPageSnackbarHost(snackbarHostState) },
            containerColor = Color.Transparent,
            topBarContainerColor = if (hasIdentityHeader && !identityScrolledAway && !state.isLoading &&
                state.content != null && state.errorCode == null
            ) bookPaperColor() else Color.Transparent,
        ) { padding ->
            when {
                state.isLoading -> WarmPageLoadingState(
                    title = stringResource(R.string.content_loading_title),
                    message = stringResource(R.string.work_detail_loading_message),
                    modifier = Modifier.padding(padding).fillMaxSize(),
                )
                state.content == null -> {
                    val inaccessible = state.errorCode == "CONTENT_NOT_ACCESSIBLE"
                    WarmPageErrorState(
                        title = stringResource(if (inaccessible) R.string.work_unavailable_title else R.string.content_error_title),
                        message = stringResource(if (inaccessible) R.string.work_unavailable_message else R.string.work_detail_error_message),
                        modifier = Modifier.padding(padding).fillMaxSize(),
                        retryLabel = stringResource(R.string.retry_action),
                        onRetry = onRetry,
                    )
                }
                else -> WorkDetailBody(
                    state = state,
                    repository = repository,
                    context = context,
                    onSelectResource = onSelectResource,
                    onOpenSourceNode = onOpenSourceNode,
                    onSelectContentsSort = onSelectContentsSort,
                    onSelectContentsPage = onSelectContentsPage,
                    onSelectReadingUnitsPage = onSelectReadingUnitsPage,
                    onRetrySurface = onRetrySurface,
                    onOpenShelfPicker = onOpenShelfPicker,
                    onOpenMultiDownload = onOpenMultiDownload,
                    readingStatus = currentReadingStatus,
                    readingStatusBusy = managementState?.isBusy == true,
                    onToggleReadingStatus = {
                        val next = nextWorkReadingStatus(currentReadingStatus)
                        val managedStatus = if (next == WorkReadingStatus.Finished) {
                            ManagedReadingStatus.Finished
                        } else {
                            ManagedReadingStatus.Unread
                        }
                        if (pageActionScope != null) {
                            pendingReadingStatusScope = pageActionScope
                            if (managementViewModel != null) {
                                if (pageActionScope.objectKind == BookDetailObjectKind.Book) managementViewModel.setReadingStatus(managedStatus)
                                else managementViewModel.setResourceReadingStatus(pageActionScope.objectId, managedStatus)
                            } else {
                                onSelectReadingStatus(pageActionScope, next)
                            }
                        }
                    },
                    onOpenFacet = onOpenFacet,
                    downloadRecordsByResource = downloadRecordsByResource,
                    availability = availability,
                    activeDownloadResourceIds = activeDownloadResourceIds,
                    onOpenSelectedResource = openResource,
                    onListen = onListen,
                    onOpenReadingUnit = onOpenReadingUnit,
                    coverRefreshToken = coverRefreshToken,
                    listState = detailListState,
                    modifier = Modifier.padding(padding),
                )
            }
        }
    }

    LaunchedEffect(managementState?.feedbackRevision) {
        val feedbackState = managementState ?: return@LaunchedEffect
        val completion = feedbackState.completedMutation ?: return@LaunchedEffect
        if (completion == WorkManagementCompletion.CoverUpdated) {
            val coverPaths = buildSet {
                state.content?.book?.coverUrl?.takeIf(String::isNotBlank)?.let(::add)
                selectedResource?.coverUrl?.takeIf(String::isNotBlank)?.let(::add)
                managementState?.coverMutation?.coverUrl?.takeIf(String::isNotBlank)?.let(::add)
            }
            coverPaths.forEach { path ->
                runCatching { AndroidCoverCache.invalidate(appContext, context, path) }
            }
            coverRefreshToken += 1
        }
        if (completion == WorkManagementCompletion.BookDeleted) onBookDeleted()
        else if (completion == WorkManagementCompletion.ReadingStatusUpdated && pendingReadingStatusScope != null) {
            onReadingStatusChanged(requireNotNull(pendingReadingStatusScope))
            pendingReadingStatusScope = null
        } else onRefresh()
        try {
            snackbarHostState.showFeedback(
                kind = OperationFeedbackKind.Success,
                message = when (completion) {
                    WorkManagementCompletion.ReadingStatusUpdated -> readingStatusUpdatedMessage
                    WorkManagementCompletion.CoverUpdated -> coverUpdatedMessage
                    WorkManagementCompletion.RescanQueued -> rescanQueuedMessage
                    WorkManagementCompletion.MetadataApplied -> metadataAppliedMessage
                    else -> managementUpdatedMessage
                },
            )
        } finally {
            managementViewModel?.consumeFeedback(feedbackState.feedbackRevision)
        }
    }
    LaunchedEffect(managementState?.feedbackRevision) {
        val feedbackState = managementState ?: return@LaunchedEffect
        val errorCode = feedbackState.errorCode ?: return@LaunchedEffect
        pendingReadingStatusScope = null
        try {
            snackbarHostState.showFeedback(managementFailureMessage, OperationFeedbackKind.Failure)
        } finally {
            managementViewModel?.consumeFeedback(feedbackState.feedbackRevision)
        }
    }
    if (state.isShelfPickerVisible) {
        ShelfPickerSheet(
            state = state,
            strings = shelfPickerSheetStrings,
            onDismiss = onDismissShelfPicker,
            onRetry = onOpenShelfPicker,
            onToggleShelf = onToggleShelf,
            onSave = onSaveShelves,
        )
    }
    if (state.isMultiDownloadVisible) {
        MultiDownloadSheet(
            state = state,
            recordsByResource = downloadRecordsByResource,
            activeResourceIds = activeDownloadResourceIds,
            onDismiss = onDismissMultiDownload,
            onRetryTree = onRetryMultiDownload,
            onRetryFolder = onRetryMultiDownloadFolder,
            onToggleFolder = onToggleMultiDownloadFolder,
            onEnsureFolderLoaded = onEnsureMultiDownloadFolderLoaded,
            onRefreshLocalFacts = onRefreshDownloadFacts,
            onExecuteAction = onExecuteDownloadAction,
            onOpenDownloaded = { pendingDownloadedOpen = it },
        )
    }
}

@Composable
private fun WorkDetailBody(
    state: WorkDetailUiState,
    repository: ContentRepository,
    context: ContentRequestContext,
    onSelectResource: (String) -> Unit,
    onOpenSourceNode: (String?) -> Unit,
    onSelectContentsSort: (BookContentSort) -> Unit,
    onSelectContentsPage: (Int) -> Unit,
    onSelectReadingUnitsPage: (Int) -> Unit,
    onRetrySurface: () -> Unit,
    onOpenShelfPicker: () -> Unit,
    onOpenMultiDownload: () -> Unit,
    readingStatus: WorkReadingStatus,
    readingStatusBusy: Boolean,
    onToggleReadingStatus: () -> Unit,
    onOpenFacet: (LibraryScope, String) -> Unit,
    downloadRecordsByResource: Map<String, AndroidDownloadRecord>,
    availability: OfflineBookAvailability?,
    activeDownloadResourceIds: Set<String>,
    onOpenSelectedResource: (ResourceContent) -> Unit,
    onListen: (ResourceContent) -> Unit,
    onOpenReadingUnit: (ResourceContent, com.ermao.library.shared.modules.library.domain.ReadingUnit) -> Unit,
    coverRefreshToken: Int,
    listState: LazyListState,
    modifier: Modifier,
) {
    val theme = WarmPageThemeValues
    val content = requireNotNull(workDetailPageContent(state))
    val selectedResource = state.resolveSelectedResource()
    val metadataRows = selectedResource?.let { resource ->
        workResourceMetadataRows(
            resource,
            LocalConfiguration.current.locales[0],
            resource.pageCount?.let { pluralStringResource(R.plurals.work_metadata_page_count_value, it, it) },
        )
    }.orEmpty()
    val actionScope = state.detailActionScope()
    val readingResource = state.resolveReadingResource()
    val managementTarget = if (state.isBookRoot || state.selectedResourceId != null) ManagementTarget(
        if (state.isBookRoot) ManagementObject.Book else ManagementObject.Resource,
        content.book.id, if (state.isBookRoot) content.book.id else state.selectedResourceId.orEmpty(), content.book.title,
    ) else null
    val managementMenuContext = ManagementMenuContext(completed = state.content?.completed,
        kindleSendAvailable = if (state.isBookRoot) content.resources.any { it.kindleSendAvailable } else selectedResource?.kindleSendAvailable == true)
    val managedBookDownloads = if (state.isBookRoot) {
        summarizeManagedBookDownloads(
            content.resources.map { resource ->
                DownloadManagementPolicy.project(
                    downloadManagementItem(
                        resourceId = resource.id,
                        record = downloadRecordsByResource[resource.id],
                        active = resource.id in activeDownloadResourceIds,
                        available = resource.readable,
                    ),
                )
            },
        )
    } else {
        null
    }
    val hasIdentity = state.isBookRoot || state.presentation == BookDetailPresentation.ResourceDetail
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .testTag("work-detail-list"),
        contentPadding = PaddingValues(
            start = theme.components.page.compactGutter,
            top = if (hasIdentity) theme.spacing.none else theme.components.page.compactGutter,
            end = theme.components.page.compactGutter,
            bottom = theme.components.page.contentBottomInset,
        ),
        verticalArrangement = Arrangement.spacedBy(theme.spacing.two),
    ) {
        if (hasIdentity) item {
            Box(
                Modifier.bookFrontispiece(horizontalBleed = theme.components.page.compactGutter)
                    .padding(top = theme.spacing.one, bottom = theme.spacing.oneAndHalf)
                    .testTag("work-identity"),
            ) {
                ManagementIdentityScope(managementTarget, managementMenuContext) {
                    IdentityHeader(
                        content = content,
                        repository = repository,
                        context = context,
                        onOpenFacet = onOpenFacet,
                        coverRefreshToken = coverRefreshToken,
                        heroCoverWidth = if (state.presentation == BookDetailPresentation.ResourceDetail) {
                            theme.components.workDetail.heroCoverWidth
                        } else {
                            theme.components.workDetail.directoryHeroCoverWidth
                        },
                    )
                }
            }
        }
        readingResource?.progressPercent?.let { progress ->
            item {
                val label = detailProgressLabel(progress)
                Column(verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
                    if (state.isBookRoot) {
                        BookReadingProgressHeading(
                            resourceTitle = readingResourceTitle(readingResource.title, content.book.title, content.book.author),
                            isAudio = readingResource.readerType.equals("audio", ignoreCase = true),
                            progressLabel = label,
                        )
                    } else {
                        ReadingSummary(content, label)
                    }
                    ReadingProgressTrack(progressPercent = progress, stateDescription = label)
                }
            }
        }
        if (actionScope != null) item {
            WorkDetailActionRow(
                managementTarget = managementTarget,
                managementMenuContext = managementMenuContext,
                selectedResource = readingResource,
                showBookActions = actionScope.includesBookActions,
                selectedDownload = readingResource?.let { downloadRecordsByResource[it.id] },
                bookDownloads = managedBookDownloads,
                availability = availability,
                activeDownloadResourceIds = activeDownloadResourceIds,
                onOpenBookDownloads = onOpenMultiDownload,
                onOpenShelfPicker = onOpenShelfPicker,
                readingStatus = readingStatus,
                readingStatusBusy = readingStatusBusy,
                onToggleReadingStatus = onToggleReadingStatus,
                onOpenSelectedResource = onOpenSelectedResource,
                onListen = onListen,
            )
        }
        if (hasIdentity && content.externalEntries.isNotEmpty()) {
            item { WorkExternalEntries(content) }
        }
        if (hasIdentity && content.hasDescription) {
            item { WorkAboutSection(content) }
        }
        if (selectedResource != null && metadataRows.isNotEmpty()) item {
            SelectedResourceMetadata(selectedResource.id, metadataRows)
        }
        if (selectedResource != null && state.contents?.currentNode?.hasChildren == true) item {
            OutlinedButton(onClick = { onOpenSourceNode(state.contents.currentNode.sourceNodeId) }) {
                Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.work_contents_open_children))
            }
        }
        if (state.presentation == BookDetailPresentation.ResourceDetail && selectedResource == null) {
            item {
                WarmPageEmptyState(
                    title = stringResource(R.string.work_no_readable_resources),
                    message = stringResource(R.string.work_no_readable_resources_message),
                )
            }
        } else if (state.presentation == BookDetailPresentation.ContentBrowser) {
            item {
                WorkContentBrowser(
                    page = state.contents,
                    bookId = content.book.id,
                    bookTitle = content.book.title,
                    resources = content.resources,
                    availability = availability,
                    emptyImportMessage = workDetailEmptyImportMessage(content, state.isBookRoot),
                    sort = state.contentsSort,
                    loading = state.isSurfaceLoading,
                    errorCode = state.surfaceErrorCode,
                    repository = repository,
                    context = context,
                    onSelectResource = onSelectResource,
                    onOpenSourceNode = onOpenSourceNode,
                    onSelectSort = onSelectContentsSort,
                    onSelectPage = onSelectContentsPage,
                    onRetry = onRetrySurface,
                )
            }
        } else if (RESOURCE_PREVIEW_IS_VISIBLE) {
            selectedResource?.let { resource ->
                item {
                    WorkResourceDetail(
                        resource = resource,
                        page = state.readingUnits,
                        loading = state.isSurfaceLoading,
                        errorCode = state.surfaceErrorCode,
                        repository = repository,
                        context = context,
                        onOpenUnit = { onOpenReadingUnit(resource, it) },
                        onSelectPage = onSelectReadingUnitsPage,
                        onRetry = onRetrySurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun BookReadingProgressHeading(resourceTitle: String, isAudio: Boolean, progressLabel: String) {
    val theme = WarmPageThemeValues
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(theme.spacing.one),
    ) {
        Text(
            stringResource(if (isAudio) R.string.work_book_listening else R.string.work_book_reading, resourceTitle),
            style = theme.typography.label,
            color = theme.colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).testTag("work-book-reading-resource"),
        )
        Text(progressLabel, style = theme.typography.caption)
    }
}

@Composable
private fun WorkDetailActionRow(
    managementTarget: ManagementTarget?,
    managementMenuContext: ManagementMenuContext,
    selectedResource: ResourceContent?,
    showBookActions: Boolean,
    selectedDownload: AndroidDownloadRecord?,
    bookDownloads: BookDetailDownloadSummary?,
    availability: OfflineBookAvailability?,
    activeDownloadResourceIds: Set<String>,
    onOpenBookDownloads: () -> Unit,
    onOpenShelfPicker: () -> Unit,
    readingStatus: WorkReadingStatus,
    readingStatusBusy: Boolean,
    onToggleReadingStatus: () -> Unit,
    onOpenSelectedResource: (ResourceContent) -> Unit,
    onListen: (ResourceContent) -> Unit,
) {
    val theme = WarmPageThemeValues
    val primaryAction = workDetailPrimaryActionPresentation(
        selectedResource = selectedResource,
        download = selectedDownload,
    )
    val primaryLabel = primaryActionLabel(primaryAction.label)
    val selectedManagement = selectedResource?.let { resource ->
        DownloadManagementPolicy.project(
            downloadManagementItem(
                resourceId = resource.id,
                record = selectedDownload,
                active = resource.id in activeDownloadResourceIds,
                available = resource.readable,
            ),
        )
    }
    val entryState = if (showBookActions) bookDownloads?.state else null
    val entryStatus = selectedManagement?.status
    val downloadIcon = when {
        entryState == BookDetailDownloadState.Downloading ||
            entryStatus == DownloadManagementStatus.Queued ||
            entryStatus == DownloadManagementStatus.Downloading -> Icons.Outlined.PauseCircle
        entryState == BookDetailDownloadState.Downloaded ||
            entryStatus == DownloadManagementStatus.Completed -> Icons.Outlined.CheckCircle
        else -> Icons.Outlined.Download
    }
    val local = com.ermao.library.features.content.ui.LocalOfflineCatalog.current
    val copyStatus = if (showBookActions) managementTarget?.bookId?.let { local.copies.book(it)?.status }
        else selectedResource?.let { local.copies.resource(it.id) }
    val downloadLabel = if (copyStatus == com.ermao.library.shared.modules.offline.OfflineCopyStatus.Outdated ||
        copyStatus == com.ermao.library.shared.modules.offline.OfflineCopyStatus.Invalid
    ) {
        com.ermao.library.features.content.ui.offlineCopyLabel(copyStatus)
    } else if (showBookActions && availability != null && availability.total > 1 && availability.downloaded > 0) {
        stringResource(R.string.offline_count, availability.downloaded, availability.total)
    } else if (showBookActions && bookDownloads?.downloadedResources ?: 0 > 0) {
        stringResource(R.string.work_book_download_count, bookDownloads?.downloadedResources ?: 0)
    } else {
        stringResource(
            when {
                entryState == BookDetailDownloadState.Downloading ||
                    entryStatus == DownloadManagementStatus.Queued ||
                    entryStatus == DownloadManagementStatus.Downloading -> R.string.work_quick_downloading
                entryState == BookDetailDownloadState.Paused ||
                    entryStatus == DownloadManagementStatus.Paused -> R.string.work_quick_download_paused
                entryState == BookDetailDownloadState.Failed ||
                    entryStatus == DownloadManagementStatus.InvalidLocal ||
                    entryStatus == DownloadManagementStatus.FailedRetryable ||
                    entryStatus == DownloadManagementStatus.FailedTerminal -> R.string.work_quick_download_retry
                entryState == BookDetailDownloadState.Downloaded ||
                    entryStatus == DownloadManagementStatus.Completed -> R.string.work_quick_downloaded
                else -> R.string.work_quick_download
            },
        )
    }
    val listenResource = selectedResource?.takeIf {
        it.readerType.equals("reflowable", true) && ReaderFormatSupport.canReadOriginal(it.readerType, it.format)
    }
    Column(verticalArrangement = Arrangement.spacedBy(theme.spacing.two)) {
        val readButton: @Composable (Modifier) -> Unit = { modifier ->
            WarmPagePrimaryAction(
                label = primaryLabel,
                leadingIcon = if (selectedResource?.readerType.equals("audio", true)) {
                    Icons.Outlined.Headphones
                } else {
                    Icons.AutoMirrored.Outlined.MenuBook
                },
                onClick = {
                    if (selectedResource != null && primaryAction.intent == WorkDetailPrimaryActionIntent.OpenSelectedVolume) {
                        onOpenSelectedResource(selectedResource)
                    }
                },
                enabled = primaryAction.enabled,
                modifier = modifier.testTag("work-reader-action"),
            )
        }
        if (listenResource == null) {
            readButton(Modifier.fillMaxWidth())
        } else {
            val listenLabel = stringResource(R.string.reader_tts_title)
            val listenButton: @Composable (Modifier) -> Unit = { modifier ->
                WarmPageSecondaryAction(
                    label = listenLabel,
                    leadingIcon = Icons.Outlined.Headphones,
                    modifier = modifier.testTag("work-listen-action"),
                    enabled = primaryAction.enabled,
                    onClick = { onListen(listenResource) },
                )
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val layout = workDetailActionLayoutForLabels(maxWidth, LocalDensity.current.fontScale, listenLabel, primaryLabel)
                val gap = Arrangement.spacedBy(theme.spacing.oneAndHalf)
                if (layout == WorkDetailActionLayout.Stacked) {
                    Column(verticalArrangement = gap) {
                        readButton(Modifier.fillMaxWidth())
                        listenButton(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(horizontalArrangement = gap) {
                        readButton(Modifier.weight(1f))
                        listenButton(Modifier)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().testTag("work-detail-actions")) {
            WorkDetailQuickAction(
                icon = downloadIcon,
                label = downloadLabel,
                onClick = onOpenBookDownloads,
                enabled = showBookActions || (selectedResource != null &&
                    (selectedResource.readable || selectedDownload != null)),
                modifier = Modifier.weight(1f),
                testTag = "work-download-action",
            )
            WorkDetailQuickAction(
                icon = readingStatus.icon(),
                label = stringResource(
                    when (readingStatus) {
                        WorkReadingStatus.Finished -> R.string.work_quick_reading_read
                        WorkReadingStatus.Reading -> R.string.work_quick_reading_in_progress
                        WorkReadingStatus.Unread -> R.string.work_quick_reading_unread
                    },
                ),
                onClick = onToggleReadingStatus,
                enabled = (showBookActions || selectedResource != null) && !readingStatusBusy,
                modifier = Modifier.weight(1f),
                testTag = "work-reading-status-action",
            )
            if (showBookActions) WorkDetailQuickAction(
                icon = Icons.Outlined.BookmarkBorder,
                label = stringResource(R.string.work_quick_add),
                onClick = onOpenShelfPicker,
                modifier = Modifier.weight(1f),
                testTag = "work-shelf-action",
            )
            if (managementTarget != null) ManagementAnchor(managementTarget, Modifier.weight(1f), menuContext = managementMenuContext) { open ->
            WorkDetailQuickAction(
                icon = Icons.Outlined.MoreVert,
                label = stringResource(R.string.work_quick_more),
                onClick = open,

                modifier = Modifier.fillMaxWidth(),
                testTag = "work-more-action",
            )
            }
        }
        HorizontalDivider(color = theme.colors.divider, thickness = theme.components.dividerThickness)
        val captionResource = workDetailAvailabilityCaption(selectedResource, primaryAction)
        captionResource?.let { resource ->
            Text(
                stringResource(resource),
                style = theme.typography.caption,
                color = theme.colors.textSecondary,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkDetailQuickAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onClickAt: ((Offset) -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
    enabled: Boolean = true,
    testTag: String? = null,
) {
    val theme = WarmPageThemeValues
    var positionInWindow by remember { mutableStateOf(Offset.Zero) }
    var measuredSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    Column(
        modifier = modifier
            .heightIn(min = theme.metrics.androidMinimumTouchTarget)
            .onGloballyPositioned { coordinates ->
                positionInWindow = coordinates.positionInWindow()
                measuredSize = coordinates.size
            }
            .combinedClickable(
                enabled = enabled,
                onClick = {
                    val anchoredClick = onClickAt
                    if (anchoredClick == null) {
                        onClick()
                    } else {
                        anchoredClick(
                            positionInWindow + Offset(
                                measuredSize.width / 2f,
                                measuredSize.height / 2f,
                            ),
                        )
                    }
                },
                onLongClick = onLongClick,
                onLongClickLabel = longClickLabel,
            )
            .then(if (testTag == null) Modifier else Modifier.testTag(testTag)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) theme.colors.textPrimary else theme.colors.textTertiary,
            modifier = Modifier.size(theme.components.controls.iconSize),
        )
        Spacer(Modifier.height(theme.spacing.half))
        Text(
            text = label,
            style = theme.typography.caption,
            color = if (enabled) theme.colors.textSecondary else theme.colors.textTertiary,
        )
    }
}

@Composable
private fun IdentityHeader(
    content: BookDetailContent,
    repository: ContentRepository,
    context: ContentRequestContext,
    onOpenFacet: (LibraryScope, String) -> Unit,
    coverRefreshToken: Int,
    heroCoverWidth: Dp,
) {
    BookIdentityLayout(
        compactCoverWidth = heroCoverWidth,
        cover = { coverModifier ->
            BookCover(
                content.book,
                repository,
                context,
                CoverRole.Hero,
                coverModifier,
                cacheRevision = coverRefreshToken,
            )
        },
    ) {
        WorkIdentityText(content, onOpenFacet)
    }
}

@Composable
private fun WorkIdentityText(
    content: BookDetailContent,
    onOpenFacet: (LibraryScope, String) -> Unit,
) {
    val theme = WarmPageThemeValues
    val presentation = workDetailIdentityPresentation(
        tags = content.tags,
        completed = content.completed,
        progressPercent = content.book.progressPercent,
    )
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(theme.spacing.half),
    ) {
        presentation.elements.forEach { element ->
            when (element) {
                WorkDetailIdentityElement.Title -> BookIdentityTitle(content.book.title)
                WorkDetailIdentityElement.AuthorAndSeries -> {
                    WorkCreatorAndSeriesLine(content, onOpenFacet)
                    val metadataMessage = when (content.metadataState) {
                        "WAITING_IMPORT" -> R.string.book_metadata_waiting_import
                        "QUEUED" -> R.string.book_metadata_queued
                        "RUNNING" -> R.string.book_metadata_running
                        "FAILED" -> R.string.book_metadata_failed
                        "COMPLETED" -> when (content.metadataOnlineState) {
                            "PENDING", "RUNNING", "RETRY" -> R.string.book_metadata_online
                            "FAILED" -> R.string.book_metadata_online_failed
                            else -> null
                        }
                        else -> null
                    }
                    metadataMessage?.let { Text(stringResource(it), style = theme.typography.label) }
                    if (content.failedResourceImportCount > 0 || content.failedFileImportCount > 0) Text(stringResource(R.string.book_metadata_partial_import), style = theme.typography.label)
                }
                WorkDetailIdentityElement.Tags -> WorkIdentityTags(presentation.tags)
                WorkDetailIdentityElement.ReadingStatus -> WorkIdentityStatus(
                    status = requireNotNull(presentation.status),
                )
            }
        }
    }
}

@Composable
private fun WorkCreatorAndSeriesLine(
    content: BookDetailContent,
    onOpenFacet: (LibraryScope, String) -> Unit,
) {
    val author = content.book.author.takeIf(String::isNotBlank)
    val series = content.seriesName?.takeIf(String::isNotBlank)
    if (author == null && series == null) return
    Column(Modifier.fillMaxWidth().testTag("work-creator-series-line")) {
        author?.let { authorName ->
            FacetLink(
                label = authorName,
                enabled = content.authorFacetId != null,
            ) {
                content.authorFacetId?.let { onOpenFacet(LibraryScope.Authors, it) }
            }
        }
        series?.let { seriesName ->
            FacetLink(
                label = seriesName,
                enabled = content.seriesId != null,
            ) {
                content.seriesId?.let { onOpenFacet(LibraryScope.Series, it) }
            }
        }
    }
}

@Composable
private fun WorkIdentityTags(tags: List<String>) {
    val theme = WarmPageThemeValues
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .testTag("work-identity-tags"),
        horizontalArrangement = Arrangement.spacedBy(theme.spacing.one),
    ) {
        tags.forEach { tag ->
            Text(
                text = tag,
                style = theme.typography.caption,
                color = theme.colors.textSecondary,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .background(theme.colors.surface, RoundedCornerShape(theme.spacing.half))
                    .padding(horizontal = theme.spacing.one, vertical = theme.spacing.half),
            )
        }
    }
}

@Composable
private fun WorkIdentityStatus(status: WorkDetailIdentityStatus) {
    val theme = WarmPageThemeValues
    Text(
        text = stringResource(
            when (status) {
                WorkDetailIdentityStatus.Reading -> R.string.work_identity_status_reading
                WorkDetailIdentityStatus.Finished -> R.string.work_identity_status_finished
            },
        ),
        style = theme.typography.caption,
        color = theme.colors.actionAccent,
        modifier = Modifier.testTag("work-identity-status"),
    )
}

@Composable
private fun FacetLink(
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val theme = WarmPageThemeValues
    Row(
        modifier = modifier
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = theme.components.controls.minimumTouchTarget)
            .padding(vertical = theme.spacing.half),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = theme.typography.label,
            color = theme.colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ReadingSummary(content: BookDetailContent, progressLabel: String) {
    val theme = WarmPageThemeValues
    val currentPosition = content.readingUnits
        .firstOrNull { it.readingState == ChapterReadingState.Current }
        ?.title
    val layout = workDetailSummaryLayout(LocalDensity.current.fontScale)
    if (layout == BookDetailSummaryLayout.Stacked) {
        ReadingProgressHeading(progressLabel)
        currentPosition?.let { title ->
            Text(
                stringResource(R.string.work_reading_position, title),
                style = theme.typography.label,
                color = theme.colors.textSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ReadingProgressHeading(progressLabel)
            Spacer(Modifier.weight(1f))
            currentPosition?.let { title ->
                Text(
                    stringResource(R.string.work_reading_position, title),
                    modifier = Modifier.weight(1f),
                    style = theme.typography.label,
                    color = theme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

@Composable
private fun ReadingProgressHeading(progressLabel: String) {
    val theme = WarmPageThemeValues
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.work_reading_progress),
            style = theme.typography.label,
            color = theme.colors.textSecondary,
        )
        Text(
            progressLabel,
            style = theme.typography.caption,
            modifier = Modifier.padding(start = theme.spacing.one),
        )
    }
}

@Composable
private fun detailProgressLabel(progress: Int): String = if (progress == 0) {
    stringResource(R.string.work_progress_less_than_one_percent)
} else {
    stringResource(R.string.reader_progress_percent, progress)
}

@Composable
private fun WorkMediaPicker(
    options: List<WarmPageChoice<String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val theme = WarmPageThemeValues
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        when (workDetailMediaPickerLayout(availableWidth = maxWidth, fontScale = fontScale)) {
            WorkDetailMediaPickerLayout.Segmented -> Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
            ) {
                Text(
                    stringResource(R.string.work_resources_title),
                    style = theme.typography.sectionTitle,
                )
                Spacer(Modifier.weight(1f))
                Box(Modifier.width(workDetailMediaControlWidth(options.size))) {
                    WarmPageSegmentedControl(options = options, selected = selected, onSelect = onSelect)
                }
            }
            WorkDetailMediaPickerLayout.VerticalChoices -> Column {
                Text(stringResource(R.string.work_resources_title), style = theme.typography.sectionTitle)
                WorkMediaVerticalChoices(options = options, selected = selected, onSelect = onSelect)
            }
        }
    }
}

@Composable
private fun WorkMediaVerticalChoices(
    options: List<WarmPageChoice<String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val theme = WarmPageThemeValues
    Column {
        HorizontalDivider(
            thickness = theme.components.dividerThickness,
            color = theme.colors.divider,
        )
        options.forEachIndexed { index, option ->
            WarmSettingsRadioRow(
                label = option.label, selected = selected == option.value,
                onClick = { onSelect(option.value) },
                icon = option.icon, enabled = option.enabled,
                modifier = Modifier.testTag("work-media-${option.value}"),
            )
            if (index != options.lastIndex) {
                HorizontalDivider(
                    thickness = theme.components.dividerThickness,
                    color = theme.colors.divider,
                )
            }
        }
    }
}

@Composable
private fun WorkExternalEntries(content: BookDetailContent) {
    val theme = WarmPageThemeValues
    val uriHandler = LocalUriHandler.current
    var openFailed by remember(content.externalEntries) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
        Text(stringResource(R.string.work_external_entries), style = theme.typography.caption, color = theme.colors.textSecondary)
        content.externalEntries.forEach { entry ->
            val url = entry.url
            val name = if (entry.providerId == "douban") stringResource(R.string.work_douban_books) else entry.providerName
            val label = "$name ${entry.externalId}"
            if (url != null) {
                TextButton(onClick = {
                    openFailed = try {
                        uriHandler.openUri(url)
                        false
                    } catch (_: IllegalArgumentException) {
                        true
                    }
                }) {
                    Text(label, style = theme.typography.label, color = theme.colors.actionAccent)
                }
            } else {
                Text(label, style = theme.typography.label, color = theme.colors.textPrimary)
            }
        }
        if (openFailed) {
            Text(stringResource(R.string.work_external_entry_open_failed), style = theme.typography.caption)
        }
    }
}

@Composable
private fun WorkAboutSection(
    content: BookDetailContent,
) {
    val theme = WarmPageThemeValues
    val description = remember(content.description) { plainWorkDescription(content.description) }
    var expanded by rememberSaveable(content.description) { mutableStateOf(false) }
    var collapsedHasOverflow by remember(content.description) { mutableStateOf(false) }
    Column {
        Text(
            description,
            style = theme.typography.body,
            color = theme.colors.textPrimary,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result ->
                if (!expanded) collapsedHasOverflow = result.hasVisualOverflow
            },
        )
        if (workDetailDescriptionActionVisible(expanded, collapsedHasOverflow)) {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(
                    stringResource(if (expanded) R.string.work_collapse else R.string.work_expand),
                    style = theme.typography.label,
                    color = theme.colors.textSecondary,
                )
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = theme.colors.textSecondary,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
            }
        }
    }
}

internal fun plainWorkDescription(rawValue: String?): String = rawValue
    ?.let { Html.fromHtml(it, Html.FROM_HTML_MODE_COMPACT).toString() }
    ?.replace(Regex("[\\t ]+"), " ")
    ?.replace(Regex("\\n{3,}"), "\n\n")
    ?.trim()
    .orEmpty()

internal enum class WorkContentItemKind { SourceDirectory, ReadableResource }

internal data class WorkContentItemPresentation(
    val entry: BookContentEntry,
    val kind: WorkContentItemKind,
    val resource: ResourceContent?,
    val coverUrl: String,
    val title: String,
    val displayTitle: String,
    val position: Int,
    val indexLabel: String,
)

internal fun workContentItemPresentations(
    page: BookContentsPage,
    resources: List<ResourceContent>,
    bookTitle: String,
): List<WorkContentItemPresentation> {
    val entries = buildList {
        addAll(page.entries.filter { it.isSourceFolder || it.isDirectResource })
        if (page.currentNode.isDirectResource && none { it.sourceNodeId == page.currentNode.sourceNodeId }) {
            add(0, page.currentNode)
        }
    }
    val resourcesById = resources.associateBy(ResourceContent::id)
    val directories = entries.filter(BookContentEntry::isSourceFolder)
    val directResources = entries.filter(BookContentEntry::isDirectResource)

    return directories.mapIndexed { position, entry ->
        val representative = entry.representativeResourceId?.let(resourcesById::get)
        WorkContentItemPresentation(
            entry = entry,
            kind = WorkContentItemKind.SourceDirectory,
            resource = representative,
            coverUrl = entry.coverUrl.orEmpty(),
            title = entry.title,
            displayTitle = entry.title,
            position = position,
            indexLabel = (position + 1).toString().padStart(2, '0'),
        )
    } + directResources.mapIndexed { position, entry ->
        val resource = entry.resourceId?.let(resourcesById::get)
        WorkContentItemPresentation(
            entry = entry,
            kind = WorkContentItemKind.ReadableResource,
            resource = resource,
            coverUrl = resource?.coverUrl.orEmpty(),
            title = resource?.title ?: entry.title,
            displayTitle = DownloadManagementPolicy.displayTitle(bookTitle, resource?.title ?: entry.title),
            position = position,
            indexLabel = resource?.displayIndex(position) ?: (position + 1).toString().padStart(2, '0'),
        )
    }
}

@Composable
private fun WorkContentBrowser(
    bookId: String,
    bookTitle: String,
    page: BookContentsPage?,
    resources: List<ResourceContent>,
    availability: OfflineBookAvailability?,
    emptyImportMessage: Int?,
    sort: BookContentSort,
    loading: Boolean,
    errorCode: String?,
    repository: ContentRepository,
    context: ContentRequestContext,
    onSelectResource: (String) -> Unit,
    onOpenSourceNode: (String?) -> Unit,
    onSelectSort: (BookContentSort) -> Unit,
    onSelectPage: (Int) -> Unit,
    onRetry: () -> Unit,
) {
    val theme = WarmPageThemeValues
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var gridLayout by rememberSaveable(page?.bookId) { mutableStateOf(true) }
    val items = page?.let { workContentItemPresentations(it, resources, bookTitle) }.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(theme.components.controls.minimumTouchTarget),
            horizontalArrangement = Arrangement.spacedBy(theme.spacing.half, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                WorkContentToolbarIconButton(
                    icon = Icons.AutoMirrored.Outlined.Sort,
                    label = stringResource(R.string.work_contents_sort),
                    onClick = { sortMenuExpanded = true },
                    testTag = "work-contents-sort",
                )
                WarmPageSingleChoiceMenu(
                    title = stringResource(R.string.work_contents_sort),
                    expanded = sortMenuExpanded,
                    options = BookContentSort.entries.map { option ->
                        WarmPageMenuOption(option, bookContentSortLabel(option))
                    },
                    selected = sort,
                    onSelect = { option ->
                        sortMenuExpanded = false
                        onSelectSort(option)
                    },
                    onDismiss = { sortMenuExpanded = false },
                )
            }
            WorkContentToolbarIconButton(
                icon = if (gridLayout) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView,
                label = stringResource(
                    if (gridLayout) R.string.work_contents_list else R.string.work_contents_grid,
                ),
                onClick = { gridLayout = !gridLayout },
                testTag = "work-contents-view-toggle",
            )
        }
        when {
            loading && page == null -> WarmPageLoadingState(
                title = stringResource(R.string.content_loading_title),
                message = stringResource(R.string.work_contents_loading),
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
            )
            errorCode != null -> WarmPageErrorState(
                title = stringResource(R.string.work_contents_error_title),
                message = stringResource(R.string.work_contents_error_message, errorCode),
                retryLabel = stringResource(R.string.retry_action),
                onRetry = onRetry,
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
            )
            items.isEmpty() && emptyImportMessage != null -> WorkResourceImportNotice(emptyImportMessage)
            items.isEmpty() -> WarmPageEmptyState(
                title = stringResource(R.string.work_contents_empty_title),
                message = stringResource(R.string.work_contents_empty_message),
            )
            gridLayout -> BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val columns = compactCoverGridColumnCount(
                    compactColumns = theme.components.grid.compactColumns,
                    largeTextColumns = theme.components.grid.largeTextColumns,
                    fontScale = LocalDensity.current.fontScale,
                )
                val horizontalGap = theme.components.grid.horizontalGap
                val itemWidth = compactCoverGridItemWidth(
                    availableWidth = maxWidth,
                    horizontalGap = horizontalGap,
                    columns = columns,
                )
                Column(verticalArrangement = Arrangement.spacedBy(theme.components.grid.verticalGap)) {
                    items.chunked(columns).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(horizontalGap),
                        ) {
                            rowItems.forEach { item ->
                                WorkContentEntryCard(
                    bookId = bookId,
                                    item = item,
                                    repository = repository,
                                    context = context,
                                    grid = true,
                                    available = item.entry.resourceId?.let { availability?.contains(it) } == true,
                                    onBrowseChildren = { onOpenSourceNode(item.entry.sourceNodeId) },
                                    onOpen = {
                                        if (item.kind == WorkContentItemKind.SourceDirectory) {
                                            onOpenSourceNode(item.entry.sourceNodeId)
                                        } else {
                                            (item.resource?.id ?: item.entry.resourceId)?.let(onSelectResource)
                                        }
                                    },
                                    modifier = Modifier.width(itemWidth),
                                )
                            }
                            repeat(columns - rowItems.size) {
                                Spacer(Modifier.width(itemWidth))
                            }
                        }
                    }
                }
            }
            else -> items.forEach { item ->
                WorkContentEntryCard(
                    bookId = bookId,
                    item = item,
                    repository = repository,
                    context = context,
                    grid = false,
                    available = item.entry.resourceId?.let { availability?.contains(it) } == true,
                    onBrowseChildren = { onOpenSourceNode(item.entry.sourceNodeId) },
                    onOpen = {
                        if (item.kind == WorkContentItemKind.SourceDirectory) {
                            onOpenSourceNode(item.entry.sourceNodeId)
                        } else {
                            (item.resource?.id ?: item.entry.resourceId)?.let(onSelectResource)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        page?.takeIf { it.totalPages > 1 }?.let { contents ->
            PaginationRow(contents.page, contents.totalPages, loading, onSelectPage)
        }
    }
}

@Composable
private fun WorkContentToolbarIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    testTag: String,
) {
    val theme = WarmPageThemeValues
    Surface(
        onClick = onClick,
        modifier = Modifier
            .size(theme.components.controls.minimumTouchTarget)
            .testTag(testTag),
        shape = RoundedCornerShape(theme.radii.control),
        color = theme.colors.surface,
        contentColor = theme.colors.textSecondary,
        border = BorderStroke(theme.components.dividerThickness, theme.colors.divider),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = theme.colors.textSecondary,
                modifier = Modifier.size(theme.components.controls.iconSize),
            )
        }
    }
}

@Composable
private fun DownloadedMark() {
    val theme = WarmPageThemeValues
    Icon(
        Icons.Outlined.CheckCircle, stringResource(R.string.offline_downloaded),
        Modifier.size(theme.components.settings.iconSize), tint = theme.colors.actionAccent,
    )
}

@Composable
private fun WorkContentEntryCard(
    bookId: String,
    item: WorkContentItemPresentation,
    repository: ContentRepository,
    context: ContentRequestContext,
    grid: Boolean,
    available: Boolean,
    onBrowseChildren: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier,
) {
    val theme = WarmPageThemeValues
    val target = ManagementTarget(if (item.kind == WorkContentItemKind.SourceDirectory) ManagementObject.Directory else ManagementObject.Resource,
        bookId, if (item.kind == WorkContentItemKind.SourceDirectory) item.entry.sourceNodeId else requireNotNull(item.resource?.id ?: item.entry.resourceId), item.title)
    ManagementAnchor(target, modifier, menuContext = ManagementMenuContext(
        kindleSendAvailable = item.resource?.kindleSendAvailable == true,
        hasRepresentativeResource = item.entry.representativeResourceId != null)) {
    Surface(
        onClick = onOpen,
        modifier = Modifier
            .heightIn(min = theme.components.controls.minimumTouchTarget)
            .testTag(
                if (item.kind == WorkContentItemKind.SourceDirectory) {
                    "work-contents-folder-${item.entry.sourceNodeId}"
                } else {
                    "work-resource-${item.resource?.id ?: item.entry.resourceId ?: item.entry.sourceNodeId}"
                },
            ),
        shape = if (grid) androidx.compose.ui.graphics.RectangleShape else RoundedCornerShape(theme.radii.task),
        color = Color.Transparent,
    ) {
        if (grid) {
            Column(verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
                Box {
                    ContentCover(
                        contentId = if (item.kind == WorkContentItemKind.SourceDirectory) {
                            item.entry.sourceNodeId
                        } else {
                            item.resource?.id ?: item.entry.sourceNodeId
                        },
                        title = item.title,
                        coverUrl = item.coverUrl,
                        repository = repository,
                        context = context,
                        role = CoverRole.Compact,
                        modifier = Modifier.fillMaxWidth(),
                        progressPercent = item.resource?.progressPercent?.takeIf {
                            item.kind == WorkContentItemKind.ReadableResource
                        },
                    )
                }
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        item.displayTitle,
                        modifier = Modifier.weight(1f).semantics { contentDescription = item.title },
                        style = theme.typography.gridTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (available) DownloadedMark()
                    if (item.kind == WorkContentItemKind.SourceDirectory) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = theme.colors.textSecondary,
                            modifier = Modifier.size(theme.spacing.two),
                        )
                    }
                }
                if (item.kind == WorkContentItemKind.ReadableResource && item.entry.hasChildren) {
                    OutlinedButton(onClick = onBrowseChildren) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.work_contents_open_children)) }
                }
            }
        } else {
            Row(
                Modifier.padding(horizontal = theme.spacing.oneAndHalf, vertical = theme.spacing.one),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
            ) {
                ContentCover(
                    contentId = if (item.kind == WorkContentItemKind.SourceDirectory) {
                        item.entry.sourceNodeId
                    } else {
                        item.resource?.id ?: item.entry.sourceNodeId
                    },
                    title = item.title,
                    coverUrl = item.coverUrl,
                    repository = repository,
                    context = context,
                    role = CoverRole.Compact,
                    modifier = Modifier.width(theme.spacing.five),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        item.displayTitle,
                        style = theme.typography.headline,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { contentDescription = item.title },
                    )
                    if (item.kind == WorkContentItemKind.SourceDirectory) {
                        Text(
                            stringResource(R.string.work_contents_source_directory, item.position + 1),
                            style = theme.typography.caption,
                            color = theme.colors.textSecondary,
                        )
                    }
                }
                if (available) DownloadedMark()
                if (item.kind == WorkContentItemKind.ReadableResource) {
                    item.resource?.progressPercent?.let {
                        Text(detailProgressLabel(it), style = theme.typography.caption, color = theme.colors.textSecondary)
                    }
                }
                if (item.kind == WorkContentItemKind.ReadableResource && item.entry.hasChildren) {
                    OutlinedButton(onClick = onBrowseChildren) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.work_contents_open_children)) }
                }
                item.entry.sizeBytes?.let {
                    Text(formatWorkContentSize(it), style = theme.typography.caption, color = theme.colors.textSecondary)
                }
                if (item.kind == WorkContentItemKind.SourceDirectory) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = theme.colors.textSecondary,
                        modifier = Modifier.size(theme.components.controls.iconSize),
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun WorkResourceDetail(
    resource: ResourceContent,
    page: ResourceReadingUnitsPage?,
    loading: Boolean,
    errorCode: String?,
    repository: ContentRepository,
    context: ContentRequestContext,
    onOpenUnit: (com.ermao.library.shared.modules.library.domain.ReadingUnit) -> Unit,
    onSelectPage: (Int) -> Unit,
    onRetry: () -> Unit,
) {
    val theme = WarmPageThemeValues
    val kind = when (resource.readerType.lowercase(Locale.ROOT)) {
        "audio" -> R.string.work_resource_tracks_title
        "comic", "pdf" -> R.string.work_resource_pages_title
        else -> R.string.work_resource_chapters_title
    }
    val displayedUnitCount = if (resource.readerType.equals("reflowable", ignoreCase = true)) {
        page?.chapterCount ?: resource.chapterCount ?: 0
    } else {
        page?.total ?: 0
    }
    Column(verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(kind), style = theme.typography.sectionTitle)
                Text(
                    pluralStringResource(
                        R.plurals.work_resource_units_count,
                        displayedUnitCount,
                        displayedUnitCount,
                    ),
                    style = theme.typography.caption,
                    color = theme.colors.textSecondary,
                )
            }
        }
        if (!resource.importStatus.equals("READY", true)) {
            WorkResourceImportNotice(
                message = if (resource.importStatus.equals("FAILED", true)) R.string.work_resource_import_failed
                else R.string.work_resource_importing,
                importError = resource.importError.orEmpty(),
            )
        }
        when {
            loading && page == null -> WarmPageLoadingState(
                title = stringResource(R.string.content_loading_title),
                message = stringResource(R.string.work_resource_detail_loading),
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
            )
            errorCode != null -> WarmPageErrorState(
                title = stringResource(R.string.work_resource_detail_error_title),
                message = stringResource(R.string.work_resource_detail_error_message, errorCode),
                retryLabel = stringResource(R.string.retry_action),
                onRetry = onRetry,
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
            )
            page?.units.isNullOrEmpty() -> WarmPageEmptyState(
                title = stringResource(R.string.work_resource_detail_empty_title),
                message = stringResource(R.string.work_resource_detail_empty_message),
            )
            resource.readerType.equals("comic", true) || resource.readerType.equals("pdf", true) -> {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val columns = compactCoverGridColumnCount(
                        compactColumns = theme.components.grid.compactColumns,
                        largeTextColumns = theme.components.grid.largeTextColumns,
                        fontScale = LocalDensity.current.fontScale,
                    )
                    val horizontalGap = theme.components.grid.horizontalGap
                    val itemWidth = compactCoverGridItemWidth(
                        availableWidth = maxWidth,
                        horizontalGap = horizontalGap,
                        columns = columns,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(theme.components.grid.verticalGap)) {
                        page.units.chunked(columns).forEach { rowUnits ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(horizontalGap),
                            ) {
                                rowUnits.forEach { unit ->
                                    WorkPagePreview(
                                        unit,
                                        repository,
                                        context,
                                        Modifier.width(itemWidth),
                                        { onOpenUnit(unit) },
                                    )
                                }
                                repeat(columns - rowUnits.size) {
                                    Spacer(Modifier.width(itemWidth))
                                }
                            }
                        }
                    }
                }
            }
            else -> page.units.forEachIndexed { index, unit ->
                WorkReadingUnitRow(
                    unit = unit,
                    displayIndex = (page.page - 1) * page.pageSize + index + 1,
                    currentSortOrder = page.currentChapterSortOrder,
                    progress = page.progress,
                    canOpen = !resource.readerType.equals("reflowable", true) || !unit.href.isNullOrBlank(),
                    onOpen = { onOpenUnit(unit) },
                )
            }
        }
        page?.takeIf { it.totalPages > 1 }?.let {
            PaginationRow(it.page, it.totalPages, loading, onSelectPage)
        }
    }
}

@Composable
private fun WorkPagePreview(
    unit: ReadingUnit,
    repository: ContentRepository,
    context: ContentRequestContext,
    modifier: Modifier,
    onOpen: () -> Unit,
) {
    val theme = WarmPageThemeValues
    Surface(onClick = onOpen, modifier = modifier, color = Color.Transparent) {
        Column(verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
            val previewUrl = unit.previewUrl.orEmpty()
            if (previewUrl.isNotBlank()) {
                ContentCover(
                    contentId = unit.id,
                    title = unit.title.orEmpty(),
                    coverUrl = previewUrl,
                    repository = repository,
                    context = context,
                    role = CoverRole.Compact,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(theme.colors.surface),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Outlined.Image, contentDescription = null, tint = theme.colors.textSecondary) }
            }
            Text(
                unit.title?.takeIf(String::isNotBlank)
                    ?: stringResource(R.string.work_resource_page_number, unit.metadata.pageNumber ?: unit.sortOrder + 1),
                style = theme.typography.gridTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WorkReadingUnitRow(
    unit: ReadingUnit,
    displayIndex: Int,
    currentSortOrder: Int?,
    progress: Double,
    canOpen: Boolean,
    onOpen: () -> Unit,
) {
    val theme = WarmPageThemeValues
    val readingState = when {
        unit.href.isNullOrBlank() -> R.string.work_chapter_unread
        currentSortOrder != null && unit.sortOrder == currentSortOrder -> R.string.work_chapter_current
        progress >= 100.0 || (currentSortOrder != null && unit.sortOrder < currentSortOrder) -> R.string.work_chapter_read
        else -> R.string.work_chapter_unread
    }
    Surface(onClick = onOpen, enabled = canOpen, color = theme.colors.surface, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = theme.spacing.oneAndHalf, vertical = theme.spacing.one),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
        ) {
            Text(displayIndex.toString(), style = theme.typography.caption, color = theme.colors.textSecondary)
            Column(Modifier.weight(1f)) {
                Text(
                    unit.title?.takeIf(String::isNotBlank)
                        ?: stringResource(R.string.work_resource_unit_number, displayIndex),
                    style = theme.typography.body,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (unit.unitType.equals("track", true)) {
                    Text(formatWorkDuration(unit.durationMillis), style = theme.typography.caption, color = theme.colors.textSecondary)
                }
            }
            if (unit.unitType.equals("chapter", true)) {
                Text(stringResource(readingState), style = theme.typography.caption, color = theme.colors.textSecondary)
            }
        }
    }
}

@Composable
private fun PaginationRow(page: Int, totalPages: Int, loading: Boolean, onSelectPage: (Int) -> Unit) {
    val theme = WarmPageThemeValues
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.work_pagination, page, totalPages),
            style = theme.typography.caption,
            color = theme.colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(enabled = !loading && page > 1, onClick = { onSelectPage(page - 1) }) {
            Icon(Icons.Outlined.ChevronLeft, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.reader_previous))
        }
        OutlinedButton(enabled = !loading && page < totalPages, onClick = { onSelectPage(page + 1) }) {
            Icon(Icons.Outlined.ChevronRight, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.reader_next))
        }
    }
}

@Composable
private fun bookContentSortLabel(sort: BookContentSort): String = stringResource(
    when (sort) {
        BookContentSort.NameAscending -> R.string.work_sort_name_asc
        BookContentSort.NameDescending -> R.string.work_sort_name_desc
        BookContentSort.UpdatedDescending -> R.string.work_sort_updated_desc
        BookContentSort.UpdatedAscending -> R.string.work_sort_updated_asc
        BookContentSort.TypeAscending -> R.string.work_sort_type_asc
        BookContentSort.SizeDescending -> R.string.work_sort_size_desc
    },
)

private fun formatWorkContentSize(sizeBytes: Long): String = when {
    sizeBytes >= 1024L * 1024L * 1024L -> "%.1f GB".format(Locale.ROOT, sizeBytes / (1024.0 * 1024.0 * 1024.0))
    sizeBytes >= 1024L * 1024L -> "%.1f MB".format(Locale.ROOT, sizeBytes / (1024.0 * 1024.0))
    sizeBytes >= 1024L -> "%.1f KB".format(Locale.ROOT, sizeBytes / 1024.0)
    else -> "$sizeBytes B"
}

private fun formatWorkDuration(durationMillis: Long?): String {
    val totalSeconds = (durationMillis ?: 0L).coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) "%d:%02d:%02d".format(Locale.ROOT, hours, minutes, seconds)
    else "%d:%02d".format(Locale.ROOT, minutes, seconds)
}



@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SelectedResourceMetadata(resourceId: String, rows: List<WorkMetadataRow>) {
    var fullPath by remember(resourceId) { mutableStateOf<String?>(null) }
    val theme = WarmPageThemeValues
    Column(Modifier.fillMaxWidth().testTag("work-selected-volume-metadata")) {
        Text(stringResource(R.string.work_resource_metadata_title), style = theme.typography.sectionTitle)
        rows.forEach { row ->
            val rowModifier = Modifier
                .fillMaxWidth()
                .heightIn(min = theme.components.controls.minimumTouchTarget)
                .then(
                    if (row.isFilePath) {
                        Modifier.combinedClickable(
                            onClick = {},
                            onLongClick = { fullPath = row.value },
                        )
                    } else {
                        Modifier
                    },
                )
            Row(
                modifier = rowModifier,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(row.label),
                    style = theme.typography.body,
                    color = theme.colors.textSecondary,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = row.value,
                    style = theme.typography.label,
                    maxLines = if (row.isFilePath) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1.4f),
                )
            }
            HorizontalDivider(
                thickness = theme.components.dividerThickness,
                color = theme.colors.divider,
            )
        }
    }
    fullPath?.let { path ->
        AlertDialog(
            onDismissRequest = { fullPath = null },
            title = { Text(stringResource(R.string.work_metadata_file_path_full_title)) },
            text = {
                SelectionContainer {
                    Text(path, style = theme.typography.body)
                }
            },
            confirmButton = {
                OutlinedButton(onClick = { fullPath = null }) {
                    Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.close_action))
                }
            },
        )
    }
}

internal data class WorkMetadataRow(
    val label: Int,
    val value: String,
    val isFilePath: Boolean = false,
)

internal fun workResourceMetadataRows(
    resource: ResourceContent,
    locale: Locale,
    pageCountValue: String?,
): List<WorkMetadataRow> = buildList {
    resource.format.trim().takeIf(String::isNotEmpty)?.let {
        add(WorkMetadataRow(R.string.work_metadata_format, it))
    }
    resource.language?.trim()?.takeIf(String::isNotEmpty)?.let {
        add(WorkMetadataRow(R.string.work_metadata_language, it))
    }
    formatWorkMetadataDate(resource.publishedAt, locale)?.trim()?.takeIf(String::isNotEmpty)?.let {
        add(WorkMetadataRow(R.string.work_metadata_published, it))
    }
    pageCountValue?.trim()?.takeIf(String::isNotEmpty)?.let {
        add(WorkMetadataRow(R.string.work_metadata_page_count, it))
    }
    resource.metadataSource?.trim()?.takeIf(String::isNotEmpty)?.let {
        add(WorkMetadataRow(R.string.work_metadata_source, it))
    }
    resource.assets.firstOrNull()?.path?.trim()?.takeIf(String::isNotEmpty)?.let {
        add(WorkMetadataRow(R.string.work_metadata_file_path, it, isFilePath = true))
    }
}

internal fun formatWorkMetadataDate(rawValue: String?, locale: Locale): String? {
    val value = rawValue?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val date = runCatching { LocalDate.parse(value.take(10)) }.getOrNull() ?: return value
    return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date)
}

internal enum class BookDetailSummaryLayout {
    Inline,
    Stacked,
}

internal enum class WorkDetailIdentityElement {
    Title,
    AuthorAndSeries,
    Tags,
    ReadingStatus,
}

internal enum class WorkDetailIdentityStatus {
    Reading,
    Finished,
}

internal data class WorkDetailIdentityPresentation(
    val tags: List<String>,
    val status: WorkDetailIdentityStatus?,
    val elements: List<WorkDetailIdentityElement>,
)

internal enum class WorkDetailActionLayout {
    Inline,
    Stacked,
}

internal enum class WorkDetailMediaPickerLayout {
    Segmented,
    VerticalChoices,
}

enum class WorkReadingStatus {
    Unread,
    Reading,
    Finished,
}

internal enum class WorkDetailPrimaryActionIntent {
    OpenSelectedVolume,
    Unavailable,
}

internal enum class WorkDetailPrimaryActionLabel {
    StartReading,
    ContinueReading,
    StartListening,
    ContinueListening,
}

internal data class WorkDetailPrimaryActionPresentation(
    val intent: WorkDetailPrimaryActionIntent,
    val label: WorkDetailPrimaryActionLabel,
    val enabled: Boolean,
)

internal enum class WorkDetailVolumeReadingState {
    Unread,
    Reading,
    Finished,
}

internal enum class WorkDetailVolumeDownloadState {
    NotDownloaded,
    Downloading,
    Downloaded,
}

internal enum class WorkDetailDownloadAction {
    NotDownloaded,
    Downloading,
    Paused,
    Failed,
    Downloaded,
}

internal fun workDetailDownloadActionPresentation(
    download: AndroidDownloadRecord?,
): WorkDetailDownloadAction = when {
    download?.isReadable == true -> WorkDetailDownloadAction.Downloaded
    download == null -> WorkDetailDownloadAction.NotDownloaded
    download.status in setOf(
        AndroidDownloadStatus.Queued,
        AndroidDownloadStatus.Downloading,
        AndroidDownloadStatus.Verifying,
    ) -> WorkDetailDownloadAction.Downloading
    download.status == AndroidDownloadStatus.Paused -> WorkDetailDownloadAction.Paused
    else -> WorkDetailDownloadAction.Failed
}

internal data class WorkDetailVolumePresentation(
    val selected: Boolean,
    val readingState: WorkDetailVolumeReadingState,
    val downloadState: WorkDetailVolumeDownloadState,
)

internal fun workDetailIdentityPresentation(
    tags: List<String>,
    completed: Boolean,
    progressPercent: Int?,
): WorkDetailIdentityPresentation {
    val visibleTags = tags
        .filter(String::isNotBlank)
        .distinctBy { tag -> tag.lowercase(Locale.ROOT) }
    val elements = buildList {
        add(WorkDetailIdentityElement.Title)
        add(WorkDetailIdentityElement.AuthorAndSeries)
        if (visibleTags.isNotEmpty()) add(WorkDetailIdentityElement.Tags)
    }
    return WorkDetailIdentityPresentation(
        tags = visibleTags,
        status = null,
        elements = elements,
    )
}

internal fun workDetailDescriptionActionVisible(
    expanded: Boolean,
    collapsedHasOverflow: Boolean,
): Boolean = expanded || collapsedHasOverflow

internal fun workReadingStatus(
    completed: Boolean,
    progressPercent: Int?,
    hasReadingProgress: Boolean = (progressPercent ?: 0) > 0,
): WorkReadingStatus = when {
    completed -> WorkReadingStatus.Finished
    hasReadingProgress -> WorkReadingStatus.Reading
    else -> WorkReadingStatus.Unread
}

internal fun nextWorkReadingStatus(current: WorkReadingStatus): WorkReadingStatus =
    if (current == WorkReadingStatus.Finished) WorkReadingStatus.Unread else WorkReadingStatus.Finished

internal fun workReadingStatusChoices(): List<WorkReadingStatus> = listOf(
    WorkReadingStatus.Unread,
    WorkReadingStatus.Finished,
)

internal fun workDetailPrimaryActionPresentation(
    selectedResource: ResourceContent?,
    download: AndroidDownloadRecord?,
): WorkDetailPrimaryActionPresentation {
    val hasProgress = selectedResource?.hasReadingProgress == true && (selectedResource.progressPercent ?: 0) < 100
    val readingLabel = if (hasProgress) {
        WorkDetailPrimaryActionLabel.ContinueReading
    } else {
        WorkDetailPrimaryActionLabel.StartReading
    }
    val listeningLabel = if (hasProgress) {
        WorkDetailPrimaryActionLabel.ContinueListening
    } else {
        WorkDetailPrimaryActionLabel.StartListening
    }
    if (selectedResource?.readerType.equals("audio", ignoreCase = true)) return WorkDetailPrimaryActionPresentation(
        intent = WorkDetailPrimaryActionIntent.OpenSelectedVolume,
        label = listeningLabel,
        enabled = selectedResource?.readable == true,
    )
    if (selectedResource == null || !selectedResource.readable ||
        ReaderFormatSupport.deliveryMode(selectedResource.readerType, selectedResource.format) ==
            ReaderDeliveryMode.Unsupported
    ) {
        return WorkDetailPrimaryActionPresentation(
            intent = WorkDetailPrimaryActionIntent.Unavailable,
            label = readingLabel,
            enabled = false,
        )
    }
    return WorkDetailPrimaryActionPresentation(
        intent = WorkDetailPrimaryActionIntent.OpenSelectedVolume,
        label = readingLabel,
        enabled = true,
    )
}

internal fun workDetailAvailabilityCaption(
    selectedResource: ResourceContent?,
    primaryAction: WorkDetailPrimaryActionPresentation,
): Int? = when {
    selectedResource == null || !selectedResource.readable -> R.string.work_no_readable_resources
    primaryAction.intent == WorkDetailPrimaryActionIntent.Unavailable -> R.string.work_reader_renderer_pending
    else -> null
}

internal fun workDetailVolumePresentation(
    resource: ResourceContent,
    selected: Boolean,
    download: AndroidDownloadRecord?,
): WorkDetailVolumePresentation {
    val progress = resource.progressPercent?.coerceIn(0, 100) ?: 0
    val readingState = when (workReadingStatus(resource.completed, progress, resource.hasReadingProgress)) {
        WorkReadingStatus.Finished -> WorkDetailVolumeReadingState.Finished
        WorkReadingStatus.Reading -> WorkDetailVolumeReadingState.Reading
        WorkReadingStatus.Unread -> WorkDetailVolumeReadingState.Unread
    }
    val downloadState = when {
        download?.resourceId == resource.id && download.isReadable -> WorkDetailVolumeDownloadState.Downloaded
        download?.resourceId == resource.id && download.status in setOf(
            AndroidDownloadStatus.Queued,
            AndroidDownloadStatus.Downloading,
            AndroidDownloadStatus.Verifying,
        ) -> WorkDetailVolumeDownloadState.Downloading
        else -> WorkDetailVolumeDownloadState.NotDownloaded
    }
    return WorkDetailVolumePresentation(
        selected = selected,
        readingState = readingState,
        downloadState = downloadState,
    )
}

internal fun workDetailSummaryLayout(fontScale: Float): BookDetailSummaryLayout =
    if (fontScale >= WORK_DETAIL_STACKED_LAYOUT_FONT_SCALE) {
        BookDetailSummaryLayout.Stacked
    } else {
        BookDetailSummaryLayout.Inline
    }

internal fun workDetailActionLayout(
    availableWidth: Dp,
    fontScale: Float,
    requiredInlineWidth: Dp,
): WorkDetailActionLayout =
    if (
        fontScale >= WORK_DETAIL_STACKED_LAYOUT_FONT_SCALE ||
        availableWidth < maxOf(WORK_DETAIL_MIN_INLINE_WIDTH, requiredInlineWidth)
    ) {
        WorkDetailActionLayout.Stacked
    } else {
        WorkDetailActionLayout.Inline
    }

@Composable
internal fun workDetailActionLayoutForLabels(
    availableWidth: Dp,
    fontScale: Float,
    secondaryLabel: String,
    primaryLabel: String,
): WorkDetailActionLayout {
    val theme = WarmPageThemeValues
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val secondaryLabelWidth = with(density) {
        textMeasurer.measure(
            text = AnnotatedString(secondaryLabel),
            style = theme.typography.button,
            softWrap = false,
            maxLines = 1,
        ).size.width.toDp()
    }
    val primaryLabelWidth = with(density) {
        textMeasurer.measure(
            text = AnnotatedString(primaryLabel),
            style = theme.typography.button,
            softWrap = false,
            maxLines = 1,
        ).size.width.toDp()
    }
    val requiredInlineWidth = minimumWorkDetailInlineActionWidth(
        secondaryLabelWidth = secondaryLabelWidth,
        primaryLabelWidth = primaryLabelWidth,
        iconSize = theme.components.controls.iconSize,
        iconLabelGap = theme.spacing.one,
        horizontalContentPadding = warmPageActionHorizontalPadding(hasIcon = true, spacing = theme.spacing),
        actionGap = theme.spacing.oneAndHalf,
    )
    return workDetailActionLayout(
        availableWidth = availableWidth,
        fontScale = fontScale,
        requiredInlineWidth = requiredInlineWidth,
    )
}

internal fun minimumWorkDetailInlineActionWidth(
    secondaryLabelWidth: Dp,
    primaryLabelWidth: Dp,
    iconSize: Dp,
    iconLabelGap: Dp,
    horizontalContentPadding: Dp,
    actionGap: Dp,
): Dp =
    (
        maxOf(secondaryLabelWidth, primaryLabelWidth) +
            iconSize +
            iconLabelGap +
            (horizontalContentPadding * 2)
    ) * 2 + actionGap

internal fun workDetailMediaPickerLayout(
    availableWidth: Dp,
    fontScale: Float,
): WorkDetailMediaPickerLayout =
    if (fontScale >= WORK_DETAIL_STACKED_LAYOUT_FONT_SCALE || availableWidth < WORK_DETAIL_MIN_INLINE_WIDTH) {
        WorkDetailMediaPickerLayout.VerticalChoices
    } else {
        WorkDetailMediaPickerLayout.Segmented
    }

internal fun workDetailMediaControlWidth(optionCount: Int): Dp =
    WORK_DETAIL_MEDIA_OPTION_WIDTH * optionCount.coerceIn(1, 3)

private const val WORK_DETAIL_STACKED_LAYOUT_FONT_SCALE = 1.5f
// Keep the existing chapter, page, and track preview implementation available
// while the product surface is temporarily hidden.
private const val RESOURCE_PREVIEW_IS_VISIBLE = false
private val WORK_DETAIL_MIN_INLINE_WIDTH = 328.dp
private val WORK_DETAIL_MEDIA_OPTION_WIDTH = 80.dp
internal val WORK_DETAIL_SELECTED_VOLUME_BORDER_WIDTH = 3.dp

internal fun workDetailVolumeColumnCount(
    availableWidth: Dp,
    horizontalPadding: Dp,
    gap: Dp,
    fontScale: Float,
): Int {
    val minimumColumns = if (fontScale >= 1.3f || availableWidth < 320.dp) 2 else 3
    val minimumItemWidth = if (minimumColumns == 2) 132.dp else 88.dp
    val contentWidth = (availableWidth - horizontalPadding * 2).coerceAtLeast(0.dp)
    val estimatedColumns = ((contentWidth + gap) / (minimumItemWidth + gap)).toInt().coerceAtLeast(1)
    return estimatedColumns.coerceAtLeast(minimumColumns)
}

internal fun workDetailVolumeItemWidth(
    availableWidth: Dp,
    horizontalPadding: Dp,
    gap: Dp,
    columns: Int,
): Dp {
    require(columns > 0)
    return ((availableWidth - horizontalPadding * 2 - gap * (columns - 1)) / columns)
        .coerceAtLeast(0.dp)
}





@Composable
internal fun DirectoryControlMenu(
    onDownload: () -> Unit,
    target: ManagementTarget? = null,
    menuContext: ManagementMenuContext = ManagementMenuContext(),
) {
    if (target != null) {
        ManagementAnchor(target, menuContext = menuContext, menuExtras = { close ->
            WarmPageMenuItem(
                label = stringResource(R.string.work_quick_download),
                leadingIcon = Icons.Outlined.Download,
                hasLeadingSlot = true,
                onClick = { close(); onDownload() }, modifier = Modifier.testTag("work-directory-download"))
        }) { open ->
            WarmPageIconAction(icon = Icons.Outlined.MoreVert, label = stringResource(R.string.work_quick_more),
                onClick = open, modifier = Modifier.testTag("work-directory-more"))
        }
        return
    }
    var expanded by remember { mutableStateOf(false) }
    Box {
        WarmPageIconAction(
            icon = Icons.Outlined.MoreVert,
            label = stringResource(R.string.work_quick_more),
            onClick = { expanded = true },
            modifier = Modifier.testTag("work-directory-more"),
        )
        WarmPageActionMenu(
            title = null,
            expanded = expanded,
            actions = listOf(
                WarmPageMenuAction(
                    value = Unit,
                    label = stringResource(R.string.work_quick_download),
                    leadingIcon = Icons.Outlined.Download,
                    testTag = "work-directory-download",
                ),
            ),
            onSelect = { _: Unit ->
                expanded = false
                onDownload()
            },
            onDismiss = { expanded = false },
        )
    }
}





internal data class WorkActionsSheetStrings(
    val title: String,
    val addToShelf: String,
    val download: String,
    val pauseDownload: String,
    val readingStatus: String,
    val unread: String,
    val reading: String,
    val finished: String,
    val cancel: String,
)

@Composable
internal fun WorkReadingStatusChoices(
    selected: WorkReadingStatus,
    strings: WorkActionsSheetStrings,
    onSelect: (WorkReadingStatus) -> Unit,
) {
    Column(Modifier.fillMaxWidth().selectableGroup().testTag("work-reading-status-choices")) {
        workReadingStatusChoices().forEach { status ->
            WarmSettingsRadioRow(
                label = strings.label(status), selected = status == selected,
                icon = status.icon(), onClick = { onSelect(status) },
                modifier = Modifier.testTag("work-reading-status-${status.name.lowercase(Locale.ROOT)}"),
            )
        }
    }
}

private fun WorkReadingStatus.icon() = when (this) {
    WorkReadingStatus.Finished -> Icons.Outlined.CheckCircle
    WorkReadingStatus.Reading -> Icons.AutoMirrored.Outlined.MenuBook
    WorkReadingStatus.Unread -> Icons.Outlined.RadioButtonUnchecked
}

private fun WorkActionsSheetStrings.label(status: WorkReadingStatus): String = when (status) {
    WorkReadingStatus.Unread -> unread
    WorkReadingStatus.Reading -> reading
    WorkReadingStatus.Finished -> finished
}

private fun WorkDetailUiState.resolveSelectedResource(): ResourceContent? {
    val resources = content?.resources.orEmpty()
    return selectedResourceId?.let { id -> resources.firstOrNull { it.id == id } }
}

internal fun WorkDetailUiState.detailActionScope(): BookDetailActionScope? = content?.let {
    resolveBookDetailActionScope(isBookRoot, it.book.id, selectedResourceId, it.continueResourceId)
}

internal fun WorkDetailUiState.resolveReadingResource(): ResourceContent? {
    val scope = detailActionScope()
    return content?.resources?.firstOrNull { it.id == scope?.readingResourceId }
}

internal fun workBookDownloadSummary(bookId: String, records: Collection<AndroidDownloadRecord>): BookDetailDownloadSummary =
    summarizeBookDetailDownloads(records.filter { it.bookId == bookId }.distinctBy { it.resourceId }.map {
        when (workDetailDownloadActionPresentation(it)) {
            WorkDetailDownloadAction.Downloading -> BookDetailDownloadState.Downloading
            WorkDetailDownloadAction.Downloaded -> BookDetailDownloadState.Downloaded
            WorkDetailDownloadAction.Paused -> BookDetailDownloadState.Paused
            WorkDetailDownloadAction.Failed -> BookDetailDownloadState.Failed
            WorkDetailDownloadAction.NotDownloaded -> BookDetailDownloadState.NotDownloaded
        }
    })

// The import counts describe the whole book, not an individual child directory.
internal fun workDetailEmptyImportMessage(content: BookDetailContent, isBookRoot: Boolean): Int? = when {
    !isBookRoot || content.resources.isNotEmpty() -> null
    content.pendingResourceImportCount > 0 -> R.string.work_resource_importing
    content.failedResourceImportCount > 0 -> R.string.work_resource_import_failed
    else -> null
}

@Composable
private fun WorkResourceImportNotice(message: Int, importError: String = "") {
    val theme = WarmPageThemeValues
    Surface(shape = RoundedCornerShape(theme.radii.task), color = theme.colors.surface) {
        Text(
            stringResource(message, importError).trim(),
            modifier = Modifier.padding(theme.spacing.oneAndHalf),
            style = theme.typography.body,
        )
    }
}

internal fun workDetailPageContent(state: WorkDetailUiState): BookDetailContent? {
    val content = state.content ?: return null
    val identity = com.ermao.library.shared.modules.library.resolveBookDetailIdentitySource(state.isBookRoot, state.selectedResourceId != null)
    if (identity == com.ermao.library.shared.modules.library.BookDetailIdentitySource.Book) {
        return content.copy(book = content.book.copy(progressPercent = null), completed = false)
    }
    val resource = state.resolveSelectedResource()
    val node = state.contents?.currentNode
    val isResource = identity == com.ermao.library.shared.modules.library.BookDetailIdentitySource.Resource
    return content.copy(
        book = content.book.copy(
            title = if (isResource) resource?.title.orEmpty() else node?.title.orEmpty(),
            author = "",
            coverUrl = if (isResource) resource?.coverUrl.orEmpty() else node?.coverUrl.orEmpty(),
            progressPercent = resource?.progressPercent,
        ),
        description = if (isResource) resource?.description else node?.description,
        externalEntries = if (isResource) resource?.externalEntries.orEmpty() else emptyList(),
        completed = resource?.completed == true,
        seriesId = null, seriesName = null, seriesIndex = null, authorFacetId = null,
        tags = emptyList(),
    )
}

@Composable
private fun primaryActionLabel(label: WorkDetailPrimaryActionLabel): String = stringResource(
    when (label) {
        WorkDetailPrimaryActionLabel.StartReading -> R.string.work_primary_start_read_action
        WorkDetailPrimaryActionLabel.ContinueReading -> R.string.work_primary_read_action
        WorkDetailPrimaryActionLabel.StartListening -> R.string.work_primary_start_listen_action
        WorkDetailPrimaryActionLabel.ContinueListening -> R.string.work_primary_listen_action
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShelfPickerSheet(
    state: WorkDetailUiState,
    strings: ShelfPickerSheetStrings,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onToggleShelf: (String) -> Unit,
    onSave: () -> Unit,
) {
    val theme = WarmPageThemeValues
    WarmPageActionSheet(
        title = strings.title,
        titleModifier = Modifier.testTag("work-shelf-picker-title"),
        onDismiss = onDismiss,
        dismissEnabled = !state.isSavingShelves,
        contentInset = theme.components.page.compactGutter,
        modifier = Modifier.testTag("work-shelf-picker-sheet"),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(bottom = theme.spacing.one),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
        ) {
            when {
                state.isLoadingShelves -> WarmPageLoadingState(
                    modifier = Modifier.fillMaxWidth(),
                )
                state.shelfErrorCode != null -> WarmPageErrorState(
                    title = strings.title,
                    message = if (state.shelfSelection == null) strings.loadFailed else strings.saveFailed,
                    retryLabel = strings.retry,
                    onRetry = onRetry,
                )
                state.shelves.isEmpty() -> WarmPageEmptyState(
                    title = strings.title,
                    message = strings.empty,
                )
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
                    ) {
                        itemsIndexed(state.shelves, key = { _, shelf -> shelf.id }) { _, shelf ->
                            WarmSettingsCheckboxRow(
                                label = shelf.name, checked = shelf.id in state.selectedShelfIds,
                                icon = Icons.AutoMirrored.Outlined.MenuBook,
                                onCheckedChange = { onToggleShelf(shelf.id) },
                                enabled = !state.isSavingShelves,
                                modifier = Modifier.testTag("work-shelf-row-${shelf.id}"),
                            )
                        }
                    }
                    WarmPagePrimaryAction(
                        label = strings.save,
                        leadingIcon = Icons.Outlined.Check,
                        onClick = onSave,
                        enabled = state.canSaveShelves,
                        loading = state.isSavingShelves,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private data class ShelfPickerSheetStrings(
    val title: String,
    val loadFailed: String,
    val saveFailed: String,
    val retry: String,
    val empty: String,
    val save: String,
)
