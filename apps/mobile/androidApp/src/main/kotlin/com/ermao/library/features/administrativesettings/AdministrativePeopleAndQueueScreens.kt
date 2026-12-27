package com.ermao.library.features.administrativesettings

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LockReset
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ermao.library.ui.components.ContentListCoverPlaceholder
import com.ermao.library.ui.components.ContentListRow
import com.ermao.library.ui.components.WarmPageConfirmationSheet
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.components.WarmSettingsEmptyState
import com.ermao.library.ui.components.WarmSettingsFilterBar
import com.ermao.library.ui.components.WarmSettingsFilterOption
import com.ermao.library.ui.components.WarmSettingsIcons
import com.ermao.library.ui.components.WarmSettingsNavigationRow
import com.ermao.library.ui.components.rememberForwardProgress
import com.ermao.library.ui.theme.WarmPageThemeValues

private enum class QueueFilter { All, Running, Failed }

@Composable
fun KindleQueueScreen(
    state: AdministrativePageState<KindleQueueSnapshot>,
    locale: AdministrativeLocale,
    onCommand: (AdministrativeCommand) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    cover: @Composable (KindleTask) -> Unit = { ContentListCoverPlaceholder() },
) {
    var filter by remember { mutableStateOf(QueueFilter.All) }
    var deleteTask by remember { mutableStateOf<KindleTask?>(null) }
    AdministrativePage(
        title = AdministrativeCopy.KindleQueue,
        locale = locale,
        onBack = onBack,
        modifier = modifier,
        tabs = { QueueFilterRow(filter, { filter = it }, locale) },
    ) {
        PageStateContent(state, locale, onRetry) { snapshot ->
            val tasks = snapshot.tasks.filter {
                when (filter) {
                    QueueFilter.All -> true
                    QueueFilter.Running -> it.status in setOf(QueueStatus.Queued, QueueStatus.Running)
                    QueueFilter.Failed -> it.status == QueueStatus.Failed
                }
            }
            if (tasks.isEmpty()) {
                WarmSettingsEmptyState(
                    title = AdministrativeCopy.Empty.text(locale),
                    message = when (filter) {
                        QueueFilter.All -> null
                        QueueFilter.Running -> AdministrativeCopy.Running.text(locale)
                        QueueFilter.Failed -> AdministrativeCopy.Failed.text(locale)
                    },
                )
            }
            tasks.forEach { task ->
                QueueTaskRow(
                    task,
                    locale,
                    onCancel = { onCommand(AdministrativeCommand.CancelKindleTask(task.id)) },
                    onRetry = { onCommand(AdministrativeCommand.RetryKindleTask(task.id)) },
                    onDelete = { deleteTask = task },
                    cover = { cover(task) },
                    enabled = !state.mutationInFlight,
                )
            }
        }
        deleteTask?.let { task ->
            AdministrativeConfirmDialog(
                AdministrativeCopy.DeleteTaskTitle, AdministrativeCopy.DeleteTaskBody, AdministrativeCopy.Delete,
                locale, onConfirm = { deleteTask = null; onCommand(AdministrativeCommand.DeleteKindleTask(task.id)) },
                onDismiss = { deleteTask = null },
                parent = AdministrativeCopy.KindleQueue.text(locale),
            )
        }
    }

}

@Composable
private fun QueueFilterRow(filter: QueueFilter, onSelect: (QueueFilter) -> Unit, locale: AdministrativeLocale) {
    WarmSettingsFilterBar(
        options = QueueFilter.entries.map { item ->
            WarmSettingsFilterOption(
                value = item,
                label = when (item) {
                    QueueFilter.All -> AdministrativeCopy.All
                    QueueFilter.Running -> AdministrativeCopy.Running
                    QueueFilter.Failed -> AdministrativeCopy.Failed
                }.text(locale),
            )
        },
        selected = filter,
        onSelect = onSelect,
        modifier = Modifier.testTag("administrative-kindle-queue-filters"),
    )
}

@Composable
private fun QueueTaskRow(
    task: KindleTask, locale: AdministrativeLocale,
    onCancel: () -> Unit, onRetry: () -> Unit, onDelete: () -> Unit,
    cover: @Composable () -> Unit, enabled: Boolean,
) {
    val theme = WarmPageThemeValues
    ContentListRow(
        title = task.title, cover = cover,
        modifier = Modifier.padding(horizontal = theme.components.page.compactGutter)
            .testTag("administrative-kindle-task-${task.id}"),
        actions = {
            if (task.status in setOf(QueueStatus.Queued, QueueStatus.Running))
                WarmPageIconAction(Icons.Outlined.Close, AdministrativeCopy.CancelTask.text(locale), onCancel, enabled = enabled)
            if (task.status == QueueStatus.Failed)
                WarmPageIconAction(Icons.Outlined.Refresh, AdministrativeCopy.RetryTask.text(locale), onRetry, enabled = enabled)
            if (task.status in setOf(QueueStatus.Completed, QueueStatus.Failed, QueueStatus.Cancelled))
                WarmPageIconAction(Icons.Outlined.Delete, AdministrativeCopy.Delete.text(locale), onDelete, enabled = enabled)
        },
    ) {
        if (task.status == QueueStatus.Failed && !task.statusCode.isNullOrBlank()) {
            Text(task.statusCode, style = theme.typography.caption, color = MaterialTheme.colorScheme.error,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        } else if (task.status == QueueStatus.Running) task.progress?.let { progress ->
            val animatedProgress = rememberForwardProgress(progress, progressIdentity = task.id)
            LinearProgressIndicator(progress = { animatedProgress }, modifier = Modifier.fillMaxWidth(),
                color = theme.colors.actionAccent, trackColor = theme.colors.divider)
        }
    }
    AdministrativeDivider()
}

internal fun QueueStatus.copy(): AdministrativeCopy = when (this) {
    QueueStatus.Queued -> AdministrativeCopy.Queued
    QueueStatus.Running -> AdministrativeCopy.Running
    QueueStatus.Completed -> AdministrativeCopy.Completed
    QueueStatus.Failed -> AdministrativeCopy.Failed
    QueueStatus.Cancelled -> AdministrativeCopy.Cancelled
    QueueStatus.Unknown -> AdministrativeCopy.Unknown
}

@Composable
fun UsersScreen(
    state: AdministrativePageState<UsersSnapshot>,
    locale: AdministrativeLocale,
    onNavigate: (AdministrativeSettingsRoute) -> Unit,
    onCommand: (AdministrativeCommand) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var search by remember { mutableStateOf("") }
    var enabledFilter by remember { mutableStateOf<Boolean?>(null) }
    // Saving a user invalidates the list. A temporary loading state must not clamp
    // the scroll position of the populated list to the bounds of the placeholder.
    val listScroll = rememberScrollState()
    AdministrativePage(
        AdministrativeCopy.UsersAndPermissions, locale, onBack, modifier,
        scrollState = if (state.snapshot == null) rememberScrollState() else listScroll,
        toolbarActions = {
            WarmPageIconAction(Icons.Outlined.PersonAdd, AdministrativeCopy.AddUser.text(locale),
                onClick = { onNavigate(AdministrativeSettingsRoute.UserEdit()) })
        },
        tabs = {
            WarmSettingsFilterBar(
                options = listOf(
                    WarmSettingsFilterOption(null, AdministrativeCopy.All.text(locale)),
                    WarmSettingsFilterOption(true, AdministrativeCopy.Enabled.text(locale)),
                    WarmSettingsFilterOption(false, AdministrativeCopy.Disabled.text(locale)),
                ),
                selected = enabledFilter,
                onSelect = { enabledFilter = it },
                modifier = Modifier.testTag("administrative-user-filters"),
            )
        },
    ) {
        AdministrativeTextField(search, { search = it }, AdministrativeCopy.Search, locale, textAlign = TextAlign.Start)
        PageStateContent(state, locale, onRetry) { snapshot ->
            val filteredUsers = snapshot.users.filter { user ->
                (search.isBlank() || user.displayName.contains(search, true) || user.account.contains(search, true)) &&
                    (enabledFilter == null || user.enabled == enabledFilter)
            }
            if (filteredUsers.isEmpty()) {
                WarmSettingsEmptyState(
                    title = AdministrativeCopy.Empty.text(locale),
                    message = AdministrativeCopy.Search.text(locale),
                )
            }
            filteredUsers.forEach { user ->
                AdministrativeNavigationRow(
                    title = user.displayName,
                    summary = listOf(
                        user.account,
                        user.role.copy().text(locale),
                        if (user.enabled) AdministrativeCopy.Enabled.text(locale) else AdministrativeCopy.Disabled.text(locale),
                    ).joinToString(" · "),
                    onClick = { onNavigate(AdministrativeSettingsRoute.UserEdit(user.id)) },
                    leading = WarmSettingsIcons.Users,
                    testTag = "administrative-user-${user.id}",
                )
            }
            if (snapshot.pageCount > 1) Text("${snapshot.page} / ${snapshot.pageCount} · ${snapshot.totalCount}", Modifier.padding(16.dp))
        }
    }
}

private fun UserRole.copy(): AdministrativeCopy = when (this) {
    UserRole.Administrator -> AdministrativeCopy.Administrator
    UserRole.Member -> AdministrativeCopy.Member
}

@Composable
fun UserEditScreen(
    state: AdministrativePageState<UserEditorSnapshot>,
    locale: AdministrativeLocale,
    onCommand: (AdministrativeCommand) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    passwordResetRevision: Int = 0,
) {
    val snapshot = state.snapshot
    val initial = remember(snapshot) {
        UserDraft(snapshot?.user?.id, snapshot?.user?.displayName.orEmpty(), snapshot?.user?.account.orEmpty(),
            snapshot?.user?.role ?: UserRole.Member, snapshot?.user?.enabled ?: true, null,
            snapshot?.canManageSystem ?: false, snapshot?.canViewManualImports ?: false,
            snapshot?.selectedSourceIds.orEmpty(), snapshot?.user?.locale ?: AdministrativeLocale.ZhCn)
    }
    var draft by remember(initial) { mutableStateOf(initial) }
    var showReset by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var showDiscard by remember { mutableStateOf(false) }
    val dirty = snapshot != null && draft != initial
    val busy = state.mutationInFlight
    val leave = { if (!busy) { if (dirty) showDiscard = true else onBack() } }
    val editorTitle = if (draft.id == null) AdministrativeCopy.NewUser else AdministrativeCopy.EditUser
    androidx.compose.runtime.LaunchedEffect(passwordResetRevision) { showReset = false }
    AdministrativePage(
        title = editorTitle,
        locale = locale, onBack = leave, modifier = modifier,
        dismissEnabled = !busy,
        canHide = {
            if (dirty) showDiscard = true
            !dirty
        },
        toolbarActions = {
            AdministrativeSaveAction(AdministrativeCopy.SaveUser, locale,
                enabled = snapshot != null && !busy && dirty && draft.sharedDraft().isValidForSave(draft.id == null, snapshot.user?.account),
                working = busy, onClick = { onCommand(AdministrativeCommand.SaveUser(draft)) })
        },
    ) {
        PageStateContent(state, locale, onRetry) { current ->
            AdministrativeSection(AdministrativeCopy.Users, locale)
            AdministrativeTextField(draft.displayName, { if (!busy) draft = draft.copy(displayName = it) }, AdministrativeCopy.UserName, locale, enabled = !busy)
            AdministrativeTextField(draft.account, { if (!busy) draft = draft.copy(account = it) }, AdministrativeCopy.Account, locale, enabled = !busy)
            if (draft.id == null) {
                AdministrativeTextField(draft.initialPassword.orEmpty(), { if (!busy) draft = draft.copy(initialPassword = it.ifEmpty { null }) },
                    AdministrativeCopy.InitialPassword, locale, password = true, supporting = AdministrativeCopy.InitialPasswordHint.text(locale), enabled = !busy)
            }
            EnumChoiceRow(AdministrativeCopy.InterfaceLanguage, AdministrativeLocale.entries, draft.locale,
                { if (!busy) draft = draft.copy(locale = it) }, locale, enabled = !busy) { if (it == AdministrativeLocale.ZhCn) "简体中文" else "English" }
            EnumChoiceRow(AdministrativeCopy.Role, UserRole.entries, draft.role,
                { if (!busy) draft = draft.copy(role = it) }, locale, enabled = !busy) { it.copy().text(locale) }
            if (draft.id != null) {
                EnumChoiceRow(AdministrativeCopy.AccountStatus, listOf(true, false), draft.enabled,
                    { if (!busy) draft = draft.copy(enabled = it) }, locale, enabled = !busy) {
                    (if (it) AdministrativeCopy.UserStatusActive else AdministrativeCopy.UserStatusDisabled).text(locale)
                }
                current.user?.createdAt?.let { created ->
                    val language = if (locale == AdministrativeLocale.ZhCn) java.util.Locale.SIMPLIFIED_CHINESE else java.util.Locale.US
                    val formatted = java.time.OffsetDateTime.parse(created).atZoneSameInstant(java.time.ZoneId.systemDefault())
                        .format(java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM).withLocale(language))
                    Text("${AdministrativeCopy.UserCreatedAt.text(locale)} $formatted", Modifier.padding(16.dp))
                }
            }
            if (draft.role == UserRole.Administrator) {
                Text(AdministrativeCopy.AdminPermissionsHint.text(locale), Modifier.padding(16.dp))
            } else {
                AdministrativeSection(AdministrativeCopy.ManagementPermissions, locale)
                AdministrativeSwitchRow(AdministrativeCopy.ManageSystemPermission.text(locale), draft.canManageSystem,
                    { draft = draft.copy(canManageSystem = it) }, supporting = AdministrativeCopy.ManageSystemPermissionDescription.text(locale),
                    enabled = !busy, icon = WarmSettingsIcons.Administration)
                AdministrativeSection(AdministrativeCopy.LibraryPermissions, locale)
                Text(AdministrativeCopy.EmptyPermissionsHint.text(locale), Modifier.padding(16.dp))
                AdministrativeSwitchRow(AdministrativeCopy.ManualImports.text(locale), draft.canViewManualImports,
                    { draft = draft.copy(canViewManualImports = it) }, supporting = AdministrativeCopy.ManualImportsHint.text(locale),
                    enabled = !busy, icon = Icons.Outlined.FileUpload)
                current.sources.forEach { source ->
                    AdministrativeSwitchRow(source.name, source.id in draft.sourceIds,
                        { checked -> draft = draft.copy(sourceIds = if (checked) draft.sourceIds + source.id else draft.sourceIds - source.id) },
                        supporting = source.path, enabled = !busy, icon = Icons.Outlined.Folder)
                }
            }
            if (current.user != null) {
                WarmSettingsNavigationRow(
                    title = AdministrativeCopy.ResetPassword.text(locale), icon = Icons.Outlined.LockReset,
                    enabled = !busy, onClick = { showReset = true },
                )
                AdministrativeDivider(afterIcon = true)
                WarmSettingsNavigationRow(
                    title = AdministrativeCopy.DeleteUser.text(locale), icon = Icons.Outlined.Delete,
                    enabled = !busy, destructive = true, onClick = { showDelete = true },
                )
            }
        }
        if (showDiscard) WarmPageConfirmationSheet(
            title = AdministrativeCopy.DiscardUserChanges.text(locale),
            parentLabel = editorTitle.text(locale),
            confirmLabel = AdministrativeCopy.DiscardChanges.text(locale),
            cancelLabel = AdministrativeCopy.Cancel.text(locale),
            onDismiss = { showDiscard = false }, onConfirm = { showDiscard = false; onBack() },
        )
        if (showReset) ResetPasswordDialog(draft.id.orEmpty(), locale, busy, state.failure, onCommand) { showReset = false }
        if (showDelete && snapshot?.user != null) UserDeletionDialog(snapshot.user, locale, busy, state.failure, onCommand) { showDelete = false }
    }
}

@Composable
private fun ResetPasswordDialog(
    userId: String, locale: AdministrativeLocale, busy: Boolean, failure: AdministrativeFailure?,
    onCommand: (AdministrativeCommand) -> Unit, onDismiss: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    WarmPageConfirmationSheet(
        title = AdministrativeCopy.ResetPassword.text(locale),
        parentLabel = AdministrativeCopy.EditUser.text(locale),
        confirmLabel = AdministrativeCopy.ResetAndRequireLogin.text(locale),
        cancelLabel = AdministrativeCopy.Cancel.text(locale),
        confirmIcon = Icons.Outlined.LockReset, busy = busy,
        confirmEnabled = com.ermao.library.shared.modules.administrativesettings.isValidAdministrativePassword(password),
        onConfirm = { onCommand(AdministrativeCommand.ResetUserPassword(userId, password)) },
        onDismiss = onDismiss,
    ) {
        Text(AdministrativeCopy.ResetSessionsHint.text(locale))
        AdministrativeTextField(password, { if (!busy) password = it }, AdministrativeCopy.NewPassword, locale,
            password = true, enabled = !busy, inset = false)
        if (failure != null) Text(failureText(failure, locale), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun UserDeletionDialog(
    user: AdministrativeUser, locale: AdministrativeLocale, busy: Boolean, failure: AdministrativeFailure?,
    onCommand: (AdministrativeCommand) -> Unit, onDismiss: () -> Unit,
) {
    var confirmation by remember(user.id) { mutableStateOf("") }
    WarmPageConfirmationSheet(
        title = AdministrativeCopy.DeleteUserTitle.text(locale),
        parentLabel = AdministrativeCopy.EditUser.text(locale),
        confirmLabel = AdministrativeCopy.DeleteUser.text(locale),
        cancelLabel = AdministrativeCopy.Cancel.text(locale),
        confirmIcon = Icons.Outlined.Delete, busy = busy,
        confirmEnabled = com.ermao.library.shared.modules.administrativesettings
            .isValidManagedUserDeletionConfirmation(user.account, confirmation),
        onConfirm = { onCommand(AdministrativeCommand.DeleteUser(user.id, confirmation)) },
        onDismiss = onDismiss,
    ) {
        Text(AdministrativeCopy.PermanentDeleteHint.text(locale))
        Text(user.account)
        AdministrativeTextField(confirmation, { if (!busy) confirmation = it }, AdministrativeCopy.DeleteAccountConfirmation,
            locale, enabled = !busy, inset = false)
        if (failure != null) Text(failureText(failure, locale), color = MaterialTheme.colorScheme.error)
    }
}
