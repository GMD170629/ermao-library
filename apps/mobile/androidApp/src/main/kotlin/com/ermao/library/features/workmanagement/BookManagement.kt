package com.ermao.library.features.workmanagement

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.TextFieldValue
import com.ermao.library.shared.modules.library.ContentResult
import com.ermao.library.shared.modules.library.LibraryTagOptionPage
import com.ermao.library.shared.modules.library.TagInput
import com.ermao.library.R
import com.ermao.library.features.workmanagement.infrastructure.AndroidCoverSelectionReader
import com.ermao.library.features.workmanagement.infrastructure.CoverSelectionResult
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.workmanagement.BookManagementContext
import com.ermao.library.shared.modules.workmanagement.BookManagementSession
import com.ermao.library.shared.modules.workmanagement.ManagementAction
import com.ermao.library.shared.modules.workmanagement.ManagementChange
import com.ermao.library.shared.modules.workmanagement.ManagementField
import com.ermao.library.shared.modules.workmanagement.ManagementMenuContext
import com.ermao.library.shared.modules.workmanagement.ManagementObject
import com.ermao.library.shared.modules.workmanagement.ManagementPresentation
import com.ermao.library.shared.modules.workmanagement.ManagementPhase
import com.ermao.library.shared.modules.workmanagement.ManagementSessionState
import com.ermao.library.shared.modules.workmanagement.ManagementTarget
import com.ermao.library.shared.modules.workmanagement.WorkManagementErrorKind
import com.ermao.library.shared.modules.workmanagement.WorkManagementRepository
import com.ermao.library.shared.modules.workmanagement.managementCandidateValue
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import com.ermao.library.shared.core.feedback.OperationFeedbackKind
import com.ermao.library.ui.components.LocalWarmPageFeedbackState
import com.ermao.library.ui.components.showFeedback
import com.ermao.library.ui.components.WarmPageMenuItem
import com.ermao.library.ui.components.WarmPagePopup
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class BookManagementController internal constructor(val session: BookManagementSession, private val scope: CoroutineScope) {
    internal var anchor: Any? by mutableStateOf(null)
    fun perform(operation: suspend BookManagementSession.() -> Unit) { scope.launch { session.operation() } }
    internal fun open(anchor: Any, target: ManagementTarget, menuContext: ManagementMenuContext) {
        if (session.current.operation != null) return
        this.anchor = anchor
        session.open(target, menuContext)
    }
}

private val LocalController = staticCompositionLocalOf<BookManagementController?> { null }
private val LocalDetailTarget = staticCompositionLocalOf<ManagementTarget?> { null }
private val LocalDetailMenuContext = staticCompositionLocalOf { ManagementMenuContext() }
private val LocalRevision = staticCompositionLocalOf { 0L }

@Composable
fun managementRevision(): Long = LocalRevision.current

@Composable
fun managementChange(): ManagementChange? = LocalController.current?.session?.state?.collectAsState()?.value?.change

@Composable
fun ManagementIdentityScope(target: ManagementTarget?, menuContext: ManagementMenuContext = ManagementMenuContext(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDetailTarget provides target, LocalDetailMenuContext provides menuContext, content = content)
}

@Composable
fun ManageableBookCover(bookId: String, title: String, modifier: Modifier = Modifier, completed: Boolean? = null, content: @Composable () -> Unit) {
    ManagementAnchor(LocalDetailTarget.current ?: ManagementTarget(ManagementObject.Book, bookId, bookId, title), modifier,
        menuContext = if (LocalDetailTarget.current != null) LocalDetailMenuContext.current else ManagementMenuContext(completed = completed)) { content() }
}

/** Only consumes a successful long press; ordinary taps and parent scrolling keep their owners. */
@Composable
fun ManagementAnchor(
    target: ManagementTarget,
    modifier: Modifier = Modifier,
    menuContext: ManagementMenuContext = ManagementMenuContext(),
    menuExtras: (@Composable (close: () -> Unit) -> Unit)? = null,
    content: @Composable (open: () -> Unit) -> Unit,
) {
    val controller = LocalController.current
    val anchor = remember { Any() }
    var pressPosition by remember { mutableStateOf<Offset?>(null) }
    val haptic = LocalHapticFeedback.current
    val label = stringResource(R.string.management_open_actions, target.title)
    val state = controller?.session?.state?.collectAsState()?.value
    val cachedStates = controller?.session?.bookMenuStates?.collectAsState()?.value
    val resolvedContext = menuContext.copy(completed = menuContext.completed ?: cachedStates?.get(target.bookId)?.completed,
        kindleSendAvailable = menuContext.kindleSendAvailable || (target.kind == ManagementObject.Book && cachedStates?.get(target.bookId)?.kindleSendAvailable == true))
    val latestContext by rememberUpdatedState(resolvedContext)
    val hasActions = com.ermao.library.shared.modules.workmanagement.managementMenuItems(target.kind, controller?.session?.canManageActions == true, menuContext.kindleSendAvailable, menuContext.hasRepresentativeResource).isNotEmpty() || menuExtras != null
    val revision = LocalRevision.current
    LaunchedEffect(controller, target.bookId, menuContext.completed, revision) {
        if (target.kind == ManagementObject.Book) controller?.session?.prepareBookMenu(target.bookId)
    }
    val open = { pressPosition = null; controller?.open(anchor, target, resolvedContext); Unit }
    val input = if (controller == null || !hasActions) Modifier else Modifier
        .pointerInput(target, controller) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val longPress = awaitLongPressOrCancellation(down.id)
                if (longPress != null) {
                    longPress.consume()
                    pressPosition = longPress.position
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    controller.open(anchor, target, latestContext)
                    do { val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); event.changes.forEach { it.consume() } } while (event.changes.any { it.pressed })
                }
            }
        }
        .onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyUp && (event.key == Key.Menu || (event.key == Key.F10 && event.isShiftPressed))) { open(); true } else false
        }
        .semantics { customActions = listOf(CustomAccessibilityAction(label) { open(); true }) }
    val density = LocalDensity.current
    val availableWidth = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
    val menuWidth = WarmPageThemeValues.components.menu.maximumWidth
        .coerceAtMost((availableWidth - 32.dp).coerceAtLeast(0.dp))
    val menu: @Composable () -> Unit = {
        if (controller != null && controller.anchor === anchor && state != null) {
            WarmPagePopup(
                expanded = (state.presentation == ManagementPresentation.Menu) && (controller.session.menuItems.isNotEmpty() || menuExtras != null),
                onDismiss = { if (controller.session.current.operation == null || controller.session.current.phase == ManagementPhase.Loading) controller.session.close() },
                modifier = Modifier.width(menuWidth).testTag("management-menu"),
                title = target.title,
            ) {
                if (state.phase == ManagementPhase.Menu) menuExtras?.invoke(controller.session::close)
                if ((state.presentation == ManagementPresentation.Menu && state.phase != ManagementPhase.Menu) && state.error != null) {
                    Text(stringResource(stageError(state)), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(WarmPageThemeValues.spacing.two))
                }
                controller.session.menuItems.forEach { item ->
                    val active = (state.presentation == ManagementPresentation.Menu && state.phase != ManagementPhase.Menu) && item.action == state.pendingAction
                    val retry = active && state.error != null && state.operation == null
                    val label = actionLabel(item.action, state.copy(menuContext = resolvedContext))
                    WarmPageMenuItem(
                        label = if (retry) "$label · ${stringResource(R.string.retry_action)}" else label,
                        modifier = Modifier.testTag("management-action-${item.action.name}"),
                        loading = active && state.error == null,
                        destructive = item.action == ManagementAction.Delete,
                        hasLeadingSlot = menuExtras != null,
                        enabled = item.enabled && (state.phase == ManagementPhase.Menu || retry),
                        onClick = {
                            controller.perform {
                                when {
                                    retry && current.phase == ManagementPhase.LoadFailed -> retryPreparation()
                                    retry -> retryAction()
                                    else -> select(item.action)
                                }
                            }
                        })
                }
            }
        }
    }
    Box(modifier.then(input)) {
        content(open)
        val position = pressPosition
        if (position != null) {
            // A zero-sized layout anchor lets Material own placement/clamping at the press point.
            Box(Modifier.absoluteOffset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }.size(0.dp)) { menu() }
        } else { menu() }
    }
    DisposableEffect(controller, anchor) {
        onDispose { if (controller?.anchor === anchor && controller.session.current.phase == ManagementPhase.Menu) controller.session.close() }
    }
}

@Composable
fun BookManagementHost(
    repository: WorkManagementRepository,
    context: ContentRequestContext,
    canManage: Boolean,
    onUnauthorized: () -> Unit,
    onRefreshAuthorization: suspend () -> Unit,
    onChanged: suspend (ManagementChange) -> Unit,
    onOpenKindleSettings: () -> Unit,
    onOpenKindleQueue: () -> Unit,
    loadTagOptions: suspend (String) -> ContentResult<LibraryTagOptionPage>,
    content: @Composable () -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val session = remember(repository, context, canManage) { BookManagementSession(repository,
        BookManagementContext(context.profile, context.namespace), canManage) { UUID.randomUUID().toString() } }
    val controller = remember(session, scope) { BookManagementController(session, scope) }
    val state by session.state.collectAsState()
    val feedbackHost = remember(session) { SnackbarHostState() }
    DisposableEffect(session) { onDispose(session::dispose) }
    var publishedRevision by remember(session) { mutableLongStateOf(0L) }
    LaunchedEffect(state.revision) {
        state.change?.let { change ->
            val snapshot = state.snapshot
            val paths = listOfNotNull(snapshot?.book?.coverUrl, snapshot?.directory?.coverUrl) + snapshot?.resources.orEmpty().map { it.coverUrl }
            paths.filter(String::isNotBlank).distinct().forEach { path ->
                try { com.ermao.library.platform.persistence.AndroidCoverCache.invalidate(appContext, context, path) }
                catch (_: com.ermao.library.platform.persistence.CoverCacheException) { session.reportRefreshFailure() }
            }
            onChanged(change)
            publishedRevision = state.revision
        }
    }
    LaunchedEffect(state.error) {
        when (state.error?.kind) {
            WorkManagementErrorKind.Unauthorized -> { session.close(); onUnauthorized() }
            WorkManagementErrorKind.Forbidden -> onRefreshAuthorization()
            else -> Unit
        }
    }
    val noticeMessage = state.notice?.let { notice ->
        stringResource(when (notice) {
            "queued" -> R.string.management_queued
            "alreadyQueued" -> R.string.management_already_queued
            "refreshFailed" -> R.string.management_refresh_failed
            "deleted" -> R.string.management_deleted
            "metadataPartial" -> R.string.management_metadata_partial
            else -> R.string.management_saved
        })
    }
    var presentedFeedbackRevision by remember(session) { mutableLongStateOf(-1L) }
    LaunchedEffect(state.feedbackRevision, state.phase, publishedRevision) {
        if (noticeMessage != null && state.phase == ManagementPhase.Closed &&
            state.revision <= publishedRevision && presentedFeedbackRevision != state.feedbackRevision) {
            val revision = state.feedbackRevision
            val kind = state.feedbackKind
            presentedFeedbackRevision = revision
            scope.launch {
                try {
                    feedbackHost.showFeedback(noticeMessage, kind,
                        withDismissAction = kind != OperationFeedbackKind.Success,
                        duration = if (kind == OperationFeedbackKind.Success) SnackbarDuration.Short
                            else SnackbarDuration.Indefinite)
                } finally {
                    session.clearFeedback(revision)
                }
            }
        }
    }
    CompositionLocalProvider(LocalController provides controller, LocalRevision provides publishedRevision,
        LocalWarmPageFeedbackState provides feedbackHost) {
        Box {
            content()
            Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
                ManagementPresentation(controller, state, onOpenKindleSettings, onOpenKindleQueue, loadTagOptions)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManagementPresentation(controller: BookManagementController, state: ManagementSessionState, onSettings: () -> Unit, onQueue: () -> Unit,
    loadTagOptions: suspend (String) -> ContentResult<LibraryTagOptionPage>) {
    val session = controller.session
    val context = LocalContext.current
    val reader = remember(context) { AndroidCoverSelectionReader(context.contentResolver) }
    var selectionFailed by remember(state.target) { mutableStateOf(false) }
    var pickerInteraction by remember { mutableLongStateOf(-1L) }
    var discard by remember { mutableStateOf(false) }
    var tagQuery by remember(session.interactionId) { mutableStateOf(TextFieldValue()) }
    val commitTags: (String) -> Unit = { input ->
        val current = session.current.draft.find { it.field == ManagementField.Tags }
        if (current != null && state.operation == null) {
            session.setField(ManagementField.Tags, TagInput.append(TagInput.stored(current.value), input).joinToString("\n"))
            tagQuery = TextFieldValue()
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val expectedInteraction = pickerInteraction
        if (uri != null && expectedInteraction == session.interactionId && session.current.phase == ManagementPhase.CoverUpload) controller.perform {
            if (expectedInteraction != interactionId || current.phase != ManagementPhase.CoverUpload) return@perform
            when (val result = reader.read(uri)) {
                is CoverSelectionResult.Ready -> uploadResourceCover(result.upload, expectedInteraction)
                else -> if (expectedInteraction == interactionId && current.phase == ManagementPhase.CoverUpload) selectionFailed = true
            }
        }
    }
    val close = { if (state.operation == null || state.phase == ManagementPhase.Loading) { if (session.isDirty || TagInput.parse(tagQuery.text).isNotEmpty()) discard = true else session.close() } }
    if (state.presentation == ManagementPresentation.DeleteConfirmation) {
        val target = state.target ?: return
        val resource = state.snapshot?.resources?.find { it.id == target.id }
        AlertDialog(modifier = Modifier.testTag("management-delete-confirmation"), onDismissRequest = { close() }, title = { Text(actionLabel(ManagementAction.Delete, state)) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(WarmPageThemeValues.spacing.two)) {
                Text(if (target.kind == ManagementObject.Book) stringResource(R.string.management_delete_book_warning, target.title)
                    else if (resource == null) stringResource(R.string.management_delete_resource_pending_warning, target.title)
                    else androidx.compose.ui.res.pluralStringResource(R.plurals.management_delete_resource_warning,
                        resource.assets.size, target.title, resource.assets.size))
                if (state.operation != null) CircularProgressIndicator()
                if (state.error != null) Text(stringResource(R.string.management_operation_failed), color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = { OutlinedButton(modifier = Modifier.testTag("management-delete-submit"), onClick = { controller.perform { confirmDelete() } }, enabled = state.snapshot != null && state.operation == null) {
            Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.management_delete), color = MaterialTheme.colorScheme.error)
        } }, dismissButton = { OutlinedButton(onClick = { close() }, enabled = state.operation == null) {
            Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.cancel_action)) } })
    }
    if (state.presentation == ManagementPresentation.Sheet) {
        ModalBottomSheet(onDismissRequest = { close() }, modifier = Modifier.testTag("management-modal"),
            sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = state.phase == ManagementPhase.Kindle),
            containerColor = if (state.phase == ManagementPhase.Kindle) WarmPageThemeValues.colors.canvas else MaterialTheme.colorScheme.surfaceContainerLow) {
            if (state.phase == ManagementPhase.Kindle) {
                KindleSendSheetContent(controller, state, onClose = { close() }, onSettings = onSettings, onQueue = onQueue,
                    errorText = state.error?.let { stringResource(stageError(state)) })
            } else {
            Column(Modifier.fillMaxWidth()) {
                if (state.phase == ManagementPhase.Editing) {
                    CenterAlignedTopAppBar(
                        title = { Text(actionLabel(ManagementAction.Edit, state)) },
                        navigationIcon = {
                            TextButton(onClick = { close() }, enabled = state.operation == null,
                                colors = ButtonDefaults.textButtonColors(contentColor = WarmPageThemeValues.colors.textSecondary)) {
                                Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.cancel_action))
                            }
                        },
                        actions = {
                            TextButton(onClick = { commitTags(tagQuery.text); controller.perform { save() } }, enabled = state.operation == null,
                                colors = ButtonDefaults.textButtonColors(contentColor = WarmPageThemeValues.colors.textSecondary)) {
                                Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.management_save))
                            }
                        },
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    )
                }
            val editorFlingBoundary = remember {
                object : NestedScrollConnection {
                    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                        Velocity(0f, available.y.coerceAtMost(0f))
                }
            }
            // Keep unused upward inertia from springing the expanded sheet past its anchor.
            // Downward sheet gestures and the form's own fling remain native.
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().testTag("management-form")
                .then(if (state.phase == ManagementPhase.Editing) Modifier.nestedScroll(editorFlingBoundary) else Modifier)
                .verticalScroll(rememberScrollState(), overscrollEffect = if (state.phase == ManagementPhase.Editing) null else rememberOverscrollEffect())
                .padding(WarmPageThemeValues.spacing.two),
                verticalArrangement = Arrangement.spacedBy(WarmPageThemeValues.spacing.two)) {
                Text(state.target?.title.orEmpty(), style = MaterialTheme.typography.titleLarge)
                if (state.operation != null) CircularProgressIndicator()
                if (state.error != null) Text(stringResource(stageError(state)), color = MaterialTheme.colorScheme.error)
                when (state.phase) {
                    ManagementPhase.Result -> {
                        state.metadataOutcome?.let { outcome ->
                            Text(stringResource(R.string.management_applied_fields))
                            outcome.appliedFields.forEach { wire ->
                                ManagementField.entries.find { it.wireName == wire.substringAfter('.') }?.let { Text(fieldLabel(it)) }
                            }
                            Text(stringResource(R.string.management_skipped_fields))
                            outcome.skippedFields.forEach { wire ->
                                ManagementField.entries.find { it.wireName == wire.substringAfter('.') }?.let { Text(fieldLabel(it)) }
                            }
                            Text(stringResource(when (outcome.coverStatus) {
                                "applied" -> R.string.management_result_cover_applied
                                "failed" -> R.string.management_result_cover_failed
                                else -> R.string.management_result_cover_not_selected
                            }))
                        }
                    }
                    ManagementPhase.Editing -> {
                        state.draft.forEach { field ->
                            if (field.field == ManagementField.Tags) ManagementTagEditor(
                                value = field.value, query = tagQuery, onQueryChange = { tagQuery = it },
                                onChange = { session.setField(ManagementField.Tags, it) }, commitInput = commitTags,
                                enabled = state.operation == null, loadOptions = loadTagOptions,
                            ) else OutlinedTextField(field.value, { session.setField(field.field, it) },
                            label = { Text(fieldLabel(field.field)) }, modifier = Modifier.fillMaxWidth(), enabled = state.operation == null,
                            minLines = if (field.field == ManagementField.Description) 3 else 1) }
                    }
                    ManagementPhase.CoverUpload -> {
                        Text(stringResource(R.string.management_cover_upload_hint))
                        OutlinedButton(onClick = { pickerInteraction = session.interactionId; picker.launch(arrayOf("image/jpeg", "image/png", "image/webp")) }, enabled = state.operation == null) {
                            Icon(Icons.Outlined.PhotoCamera, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.management_choose_cover_file)) }
                    }
                    ManagementPhase.Recognizing -> {
                        state.providers.forEach { provider ->
                            Row { Checkbox(state.providerId == provider.id, { session.setProvider(provider.id) }, enabled = provider.enabled && state.operation == null); Text(provider.name) }
                        }
                        if (state.providers.none { it.enabled }) OutlinedButton(onClick = { controller.perform { loadProviders() } }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.management_providers_retry)) }
                        OutlinedTextField(state.query, session::setQuery, label = { Text(stringResource(R.string.management_query)) }, modifier = Modifier.fillMaxWidth(), enabled = state.operation == null)
                        Button(onClick = { controller.perform { search() } }, enabled = state.operation == null && state.query.isNotBlank() && state.providerId.isNotBlank()) { Text(stringResource(R.string.management_search)) }
                        state.candidates.forEach { candidate ->
                            Row { Checkbox(candidate == state.selectedCandidate, { session.selectCandidate(candidate) }, enabled = state.operation == null); Text(candidate.title.orEmpty()) }
                        }
                        if (state.candidates.isEmpty()) Text(stringResource(R.string.management_no_candidates))
                        state.selectedCandidate?.let { candidate ->
                            if (state.target?.kind != ManagementObject.Directory) session.recognitionFields.forEach { field ->
                                Row { Checkbox(field in state.selectedFields, { session.setRecognizedField(field, it) }, enabled = state.operation == null)
                                    Column { Text(fieldLabel(field.field)); Text(stringResource(R.string.management_field_current, session.currentValue(field))); Text(stringResource(R.string.management_field_candidate, managementCandidateValue(candidate, field.field))) } }
                            } else Text(candidate.description.orEmpty())
                            Button(
                                onClick = { controller.perform { applyRecognition() } },
                                enabled = state.operation == null && state.canApplyRecognition,
                            ) {
                                Text(stringResource(if (state.linkOnly) R.string.management_link_only else R.string.management_apply))
                            }
                        }
                    }
                    else -> Unit
                }
                if (selectionFailed) Text(stringResource(R.string.management_cover_read_failed), color = MaterialTheme.colorScheme.error)
                if (state.phase != ManagementPhase.Editing) OutlinedButton(onClick = { close() }, enabled = state.operation == null || state.phase == ManagementPhase.Loading) {
                    Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.cancel_action)) }
            }
        }
    }
    }
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text(stringResource(R.string.management_discard_title)) },
        confirmButton = { OutlinedButton(onClick = { discard = false; session.close() }) {
            Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.management_discard)) } },
        dismissButton = { OutlinedButton(onClick = { discard = false }) {
            Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.cancel_action)) } })

}

@Composable
private fun actionLabel(action: ManagementAction, state: ManagementSessionState): String = stringResource(when (action) {
    ManagementAction.Edit -> R.string.work_control_edit
    ManagementAction.Regenerate -> if (state.target?.kind == ManagementObject.Book) R.string.management_regenerate_book_image else R.string.work_control_regenerate_cover
    ManagementAction.ReadingStatus -> when (state.menuContext.completed) {
        true -> R.string.work_control_mark_unread
        false -> R.string.management_mark_finished
        null -> R.string.management_reading_status
    }
    ManagementAction.Recognize -> R.string.work_control_recognize
    ManagementAction.Rescan -> R.string.management_rescan
    ManagementAction.UploadCover -> R.string.management_upload_cover
    ManagementAction.Kindle -> R.string.work_control_send_kindle
    ManagementAction.Delete -> if (state.target?.kind == ManagementObject.Book) R.string.management_delete else R.string.management_delete_resource
})

@Composable
private fun fieldLabel(field: ManagementField): String = stringResource(when (field) {
    ManagementField.Title -> R.string.management_title
    ManagementField.Author -> R.string.management_author
    ManagementField.Description -> R.string.management_description
    ManagementField.SeriesName -> R.string.management_series
    ManagementField.SeriesIndex -> R.string.management_series_index
    ManagementField.Tags -> R.string.management_tags
    ManagementField.ResourceIndex -> R.string.management_resource_index
    ManagementField.Publisher -> R.string.management_publisher
    ManagementField.PublishedAt -> R.string.management_published_at
    ManagementField.Language -> R.string.management_language
    ManagementField.Isbn -> R.string.management_isbn
    ManagementField.Identifier -> R.string.management_identifier
    ManagementField.Narrator -> R.string.management_narrator
    ManagementField.Abridged -> R.string.management_abridged
    ManagementField.Cover -> R.string.management_cover
})

private fun stageError(state: ManagementSessionState): Int = if (state.error?.code == "KINDLE_ATTACHMENT_TOO_LARGE") R.string.management_kindle_too_large else when (state.saveStage?.name) {
    "Tags" -> R.string.management_tags_failed
    "Refresh" -> R.string.management_refresh_failed
    else -> R.string.management_operation_failed
}

/** Use the management photo importer for reader formats the cover endpoint cannot store directly. */
internal suspend fun readResourceCover(resolver: android.content.ContentResolver, uri: android.net.Uri):
    com.ermao.library.shared.modules.workmanagement.CoverUpload? {
    val result = com.ermao.library.features.workmanagement.infrastructure.AndroidCoverSelectionReader(resolver)
        .readPhoto(uri)
    return (result as? com.ermao.library.features.workmanagement.infrastructure.CoverSelectionResult.Ready)?.upload
}
