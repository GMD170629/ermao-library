package com.ermao.library.features.me.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.ermao.library.R
import com.ermao.library.features.me.model.AboutViewState
import com.ermao.library.features.me.model.MeAccountViewState
import com.ermao.library.features.me.model.MeRootViewState
import com.ermao.library.features.me.model.MeOperation
import com.ermao.library.features.me.model.ProfileEditorState
import com.ermao.library.features.me.model.SecurityEditorState
import com.ermao.library.features.me.platform.AndroidAvatarSanitizer
import com.ermao.library.features.me.platform.AvatarSanitizationFailure
import com.ermao.library.features.me.platform.AvatarSanitizationResult
import com.ermao.library.features.me.platform.decodeBoundedAvatarPreview
import com.ermao.library.shared.modules.personalsettings.PersonalSettingsLocale
import com.ermao.library.shared.modules.settingscenter.SettingsGroupId
import com.ermao.library.shared.modules.settingscenter.SettingsItemId
import com.ermao.library.shared.modules.settingscenter.visibleSettingsGroups
import com.ermao.library.ui.components.BrandImage
import com.ermao.library.ui.components.SettingsSaveAction
import com.ermao.library.ui.components.SettingsTabRow
import com.ermao.library.ui.components.SettingsTextField
import com.ermao.library.ui.components.WarmPageConfirmationSheet
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.components.WarmSettingsDivider
import com.ermao.library.ui.components.WarmSettingsGroup
import com.ermao.library.features.updates.AndroidUpdateRow
import com.ermao.library.features.updates.ReaderComponentsRow
import com.ermao.library.ui.components.WarmSettingsIcons
import com.ermao.library.ui.components.WarmSettingsIdentityHeader
import com.ermao.library.ui.components.WarmSettingsInlineMessage
import com.ermao.library.ui.components.WarmSettingsNavigationRow
import com.ermao.library.ui.components.WarmSettingsRadioRow
import com.ermao.library.ui.components.WarmSettingsScaffold
import com.ermao.library.ui.components.WarmSettingsScaffoldRole
import com.ermao.library.ui.components.WarmSettingsSection
import com.ermao.library.ui.components.WarmSettingsSheet
import com.ermao.library.ui.components.WarmSettingsValueRow
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.ermao.library.features.content.ui.LocalOfflineCatalog
import com.ermao.library.shared.modules.offline.ServerReachability
import kotlinx.coroutines.launch

@Composable
fun MeRootScreen(
    state: MeRootViewState,
    onOpenProfile: () -> Unit,
    onOpenSecurity: () -> Unit,
    onOpenLanguage: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenDownloads: () -> Unit,
    onRetry: () -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    isLoggingOut: Boolean = false,
    offline: Boolean = false,
    downloadStatus: String? = null,
    appVersion: String? = null,
    kindleConfigured: Boolean = false,
    failedKindleTaskCount: Int = 0,
    isAdmin: Boolean = false,
    canManageSystem: Boolean = false,
    onOpenEmailAndKindle: () -> Unit = {},
    onOpenKindleQueue: () -> Unit = {},
    onOpenUsers: () -> Unit = {},
    onOpenOpds: () -> Unit = {},
    onOpenSmtp: () -> Unit = {},
    onOpenLogs: () -> Unit = {},
    onSync: () -> Unit = {},
) {
    val theme = WarmPageThemeValues
    var confirmLogout by rememberSaveable { mutableStateOf(false) }
    val groups = remember(isAdmin, canManageSystem) { visibleSettingsGroups(isAdmin, canManageSystem) }
    WarmSettingsScaffold(
        role = WarmSettingsScaffoldRole.Root,
        title = stringResource(R.string.me_title),
        modifier = modifier.testTag("me-root"),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .testTag("settings-page-scroll"),
        ) {
            WarmSettingsIdentityHeader(
                title = state.account?.displayName.orEmpty(),
                avatar = { Avatar(state.avatarBytes) },
                modifier = Modifier.testTag("settings-identity"),
                actions = {
                    TextButton(
                        onClick = { confirmLogout = true },
                        enabled = !isLoggingOut,
                        colors = ButtonDefaults.textButtonColors(contentColor = theme.colors.textSecondary),
                        modifier = Modifier.heightIn(min = theme.components.controls.minimumTouchTarget)
                            .testTag("settings-danger-logout"),
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null, modifier = Modifier.size(theme.components.settings.iconSize))
                        Spacer(Modifier.size(theme.spacing.one))
                        Text(stringResource(R.string.logout_action), style = theme.typography.callout)
                    }
                },
            )
            state.failure?.takeUnless { offline && it.operation == MeOperation.Load }?.let {
                InlineFailure(
                    if (it.code == "LOGOUT_FAILED") null else onRetry,
                    if (it.operation == MeOperation.Load) R.string.offline_profile_refresh else R.string.me_operation_failed,
                )
            }
            groups.forEach { group ->
                WarmSettingsSection(
                    title = meSettingsGroupTitle(group.id),
                    modifier = if (group.id == SettingsGroupId.PRODUCT) {
                        Modifier.padding(bottom = theme.components.page.contentBottomInset)
                    } else {
                        Modifier
                    },
                ) {
                    group.itemIds.forEachIndexed { index, item ->
                        MeSettingsRow(
                            item = item,
                            state = state,
                            downloadStatus = downloadStatus,
                            appVersion = appVersion,
                            kindleConfigured = kindleConfigured,
                            failedKindleTaskCount = failedKindleTaskCount,
                            onOpenProfile = onOpenProfile,
                            onOpenSecurity = onOpenSecurity,
                            onOpenDownloads = onOpenDownloads,
                            onSync = onSync,
                            onOpenEmailAndKindle = onOpenEmailAndKindle,
                            onOpenKindleQueue = onOpenKindleQueue,
                            onOpenUsers = onOpenUsers,
                            onOpenOpds = onOpenOpds,
                            onOpenSmtp = onOpenSmtp,
                            onOpenLogs = onOpenLogs,
                            onOpenLanguage = onOpenLanguage,
                            onOpenAbout = onOpenAbout,
                        )
                        if (index < group.itemIds.lastIndex) WarmSettingsDivider(afterIcon = true)
                    }
                    if (group.id == SettingsGroupId.DEVICE) ReaderComponentsRow()
                }
            }
        }
    }
    if (confirmLogout) WarmPageConfirmationSheet(
        title = stringResource(R.string.logout_confirm_title),
        confirmLabel = stringResource(R.string.logout_confirm_action),
        confirmIcon = Icons.AutoMirrored.Outlined.Logout,
        confirmEnabled = !isLoggingOut,
        onConfirm = { confirmLogout = false; onLogout() },
        onDismiss = { confirmLogout = false },
    ) { Text(stringResource(R.string.logout_confirm_message)) }
}

@Composable
private fun meSettingsGroupTitle(group: SettingsGroupId): String? = when (group) {
    SettingsGroupId.USER_SETTINGS -> stringResource(R.string.me_section_user)
    SettingsGroupId.SYSTEM_SETTINGS -> stringResource(R.string.me_section_system)
    SettingsGroupId.SYSTEM_MAINTENANCE -> stringResource(R.string.me_section_maintenance)
    SettingsGroupId.DEVICE -> stringResource(R.string.me_section_device)
    SettingsGroupId.PRODUCT -> null
}

@Composable
private fun MeSettingsRow(
    item: SettingsItemId,
    state: MeRootViewState,
    downloadStatus: String?,
    appVersion: String?,
    kindleConfigured: Boolean,
    failedKindleTaskCount: Int,
    onOpenProfile: () -> Unit,
    onOpenSecurity: () -> Unit,
    onOpenDownloads: () -> Unit,
    onSync: () -> Unit,
    onOpenEmailAndKindle: () -> Unit,
    onOpenKindleQueue: () -> Unit,
    onOpenUsers: () -> Unit,
    onOpenOpds: () -> Unit,
    onOpenSmtp: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenLanguage: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val title: String
    val status: String?
    val icon: androidx.compose.ui.graphics.vector.ImageVector
    val tag: String
    val onClick: () -> Unit
    when (item) {
        SettingsItemId.PROFILE -> {
            title = stringResource(R.string.me_profile_title)
            status = null
            icon = WarmSettingsIcons.Account
            tag = "settings-row-profile"
            onClick = onOpenProfile
        }
        SettingsItemId.SECURITY -> {
            title = stringResource(R.string.me_security_title)
            status = null
            icon = WarmSettingsIcons.Security
            tag = "settings-row-security"
            onClick = onOpenSecurity
        }
        SettingsItemId.DOWNLOADS -> {
            title = stringResource(R.string.me_downloads_title)
            status = downloadStatus
            icon = WarmSettingsIcons.Downloads
            tag = "settings-row-downloads"
            onClick = onOpenDownloads
        }
        SettingsItemId.EMAIL_KINDLE -> {
            title = stringResource(R.string.me_email_kindle_title)
            status = stringResource(R.string.me_status_configured).takeIf { kindleConfigured }
            icon = WarmSettingsIcons.EmailAndKindle
            tag = "settings-row-email-kindle"
            onClick = onOpenEmailAndKindle
        }
        SettingsItemId.KINDLE_QUEUE -> {
            title = stringResource(R.string.me_kindle_queue_title)
            status = failedKindleTaskCount.takeIf { it > 0 }?.toString()
            icon = WarmSettingsIcons.KindleQueue
            tag = "settings-row-kindle-queue"
            onClick = onOpenKindleQueue
        }
        SettingsItemId.USERS -> {
            title = stringResource(R.string.me_users_title)
            status = null
            icon = WarmSettingsIcons.Users
            tag = "settings-row-users"
            onClick = onOpenUsers
        }
        SettingsItemId.OPDS -> {
            title = stringResource(R.string.me_opds_title)
            status = null
            icon = WarmSettingsIcons.Opds
            tag = "settings-row-opds"
            onClick = onOpenOpds
        }
        SettingsItemId.SMTP -> {
            title = stringResource(R.string.me_smtp_title)
            status = null
            icon = WarmSettingsIcons.Smtp
            tag = "settings-row-smtp"
            onClick = onOpenSmtp
        }
        SettingsItemId.LOGS -> {
            title = stringResource(R.string.me_system_logs_title)
            status = null
            icon = WarmSettingsIcons.Logs
            tag = "settings-row-logs"
            onClick = onOpenLogs
        }
        SettingsItemId.LANGUAGE -> {
            title = stringResource(R.string.me_language_title)
            status = stringResource(
                if (state.locale == PersonalSettingsLocale.ZhCn) R.string.me_language_zh_cn else R.string.me_language_en_us,
            )
            icon = WarmSettingsIcons.Language
            tag = "settings-row-language"
            onClick = onOpenLanguage
        }
        SettingsItemId.SYNC -> {
            val sync = LocalOfflineCatalog.current
            val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
            val last = if (sync.lastCatalogSync > 0) {
                val formatted = remember(sync.lastCatalogSync, locale) {
                    java.text.DateFormat.getDateTimeInstance(
                        java.text.DateFormat.SHORT, java.text.DateFormat.SHORT, locale,
                    ).format(java.util.Date(sync.lastCatalogSync))
                }
                stringResource(R.string.offline_sync_date, formatted)
            } else stringResource(R.string.offline_sync_never)
            val connection = stringResource(when (sync.server) {
                ServerReachability.Online -> R.string.offline_sync_online
                ServerReachability.Offline, ServerReachability.SessionChanged -> R.string.offline_sync_offline
                ServerReachability.SyncFailed -> R.string.offline_sync_failed
                ServerReachability.Legacy -> R.string.offline_sync_old
                ServerReachability.Checking -> R.string.offline_sync_check
            })
            val pending = when {
                sync.positionConflict != null -> stringResource(R.string.offline_sync_conflict)
                sync.hasPendingChanges -> stringResource(R.string.offline_sync_pending)
                else -> null
            }
            WarmSettingsValueRow(
                label = stringResource(R.string.offline_sync_title),
                supporting = listOfNotNull(connection, last.takeUnless { sync.server == ServerReachability.Legacy }, pending)
                    .joinToString(" · "),
                value = stringResource(if (sync.syncing) R.string.offline_sync_updating else R.string.offline_sync_now),
                icon = Icons.Outlined.Refresh, onClick = onSync, modifier = Modifier.testTag("settings-row-sync"),
            )
            return
        }
        SettingsItemId.CURRENT_SERVER -> {
            WarmSettingsValueRow(
                label = state.serverName,
                supporting = state.serverBaseUrl,
                value = stringResource(R.string.me_current_server),
                icon = WarmSettingsIcons.Server,
                modifier = Modifier.testTag("settings-row-value-server"),
            )
            return
        }
        SettingsItemId.ABOUT -> {
            title = stringResource(R.string.me_about_title)
            status = appVersion?.takeIf(String::isNotBlank)?.let { "v$it" }
            icon = WarmSettingsIcons.About
            tag = "settings-row-about"
            onClick = onOpenAbout
        }
    }
    WarmSettingsNavigationRow(
        title = title,
        status = status,
        icon = icon,
        modifier = Modifier.testTag(tag),
        onClick = onClick,
    )
}

@Composable
fun ProfileScreen(
    state: ProfileEditorState,
    account: MeAccountViewState,
    avatarBytes: ByteArray?,
    onBack: () -> Unit,
    onDisplayNameChanged: (String) -> Unit,
    onAvatarReady: (com.ermao.library.features.me.model.SanitizedAvatar) -> Unit,
    onSaveName: () -> Unit,
    onUploadAvatar: () -> Unit,
    onDeleteAvatar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val theme = WarmPageThemeValues
    val sanitizer = remember(context) { AndroidAvatarSanitizer(context.contentResolver) }
    val scope = rememberCoroutineScope()
    var avatarError by remember { mutableStateOf<AvatarSanitizationFailure?>(null) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            when (val result = sanitizer.sanitize(uri)) {
                is AvatarSanitizationResult.Success -> {
                    avatarError = null
                    onAvatarReady(result.avatar)
                }
                is AvatarSanitizationResult.Failure -> avatarError = result.reason
            }
        }
    }
    WarmSettingsSheet(
        title = stringResource(R.string.me_profile_title),
        onBack = onBack,
        modifier = modifier.testTag("me-profile"),
        actions = {
            SettingsSaveAction(
                contentDescription = stringResource(R.string.me_save_display_name),
                label = stringResource(R.string.me_save),
                enabled = !state.isSaving && state.displayName.isNotBlank() &&
                    state.displayName.trim() != state.savedDisplayName.trim(),
                working = state.isSaving,
                onClick = onSaveName,
                modifier = Modifier.fillMaxWidth().testTag("settings-save"),
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(theme.components.page.compactGutter),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.two),
        ) {
            WarmSettingsIdentityHeader(
                title = account.displayName,
                subtitle = account.account,
                modifier = Modifier.testTag("settings-identity"),
                avatar = { Avatar(avatarBytes) },
                horizontalInset = theme.spacing.none,
                actions = {
                    WarmPageIconAction(
                        icon = Icons.Outlined.PhotoCamera,
                        label = stringResource(R.string.me_avatar_choose),
                        onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        enabled = !state.isSaving,
                        modifier = Modifier.heightIn(min = theme.components.controls.minimumTouchTarget),
                    )
                    if (account.avatarUrl != null) {
                        WarmPageIconAction(
                            icon = Icons.Outlined.Delete,
                            label = stringResource(R.string.me_avatar_delete),
                            onClick = { confirmDelete = true },
                            enabled = !state.isSaving,
                            modifier = Modifier.heightIn(min = theme.components.controls.minimumTouchTarget),
                        )
                    }
                },
            )
            if (state.pendingAvatar != null) {
                WarmSettingsInlineMessage(stringResource(R.string.me_avatar_ready))
                Button(
                    onClick = onUploadAvatar,
                    enabled = !state.isSaving,
                    modifier = Modifier.fillMaxWidth().heightIn(min = theme.components.controls.minimumTouchTarget),
                ) { Text(stringResource(R.string.me_avatar_upload)) }
            }
            avatarError?.let {
                WarmSettingsInlineMessage(
                    message = avatarFailureText(it),
                    color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                )
            }
            HorizontalDivider(color = theme.colors.divider)
            SettingsTextField(
                value = state.displayName,
                onValueChange = onDisplayNameChanged,
                label = stringResource(R.string.me_display_name_label),
                enabled = !state.isSaving,
                modifier = Modifier.testTag("settings-field-display-name"),
            )
            state.failure?.let { InlineFailure() }
        }
    }
    if (confirmDelete) {
        ConfirmationDialog(
            title = R.string.me_avatar_delete_confirm_title,
            message = R.string.me_avatar_delete_confirm_message,
            action = R.string.me_avatar_delete,
            onConfirm = { confirmDelete = false; onDeleteAvatar() },
            onDismiss = { confirmDelete = false },
        )
    }
}

private enum class SecurityTab { Account, Password }

@Composable
fun SecurityScreen(
    state: SecurityEditorState,
    onBack: () -> Unit,
    onAccountChanged: (String) -> Unit,
    onAccountCurrentPasswordChanged: (String) -> Unit,
    onCurrentPasswordChanged: (String) -> Unit,
    onNewPasswordChanged: (String) -> Unit,
    onPasswordConfirmationChanged: (String) -> Unit,
    onSaveAccount: () -> Unit,
    onSavePassword: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = WarmPageThemeValues
    var confirmAccount by rememberSaveable { mutableStateOf(false) }
    var confirmPassword by rememberSaveable { mutableStateOf(false) }
    var selectedTabName by rememberSaveable { mutableStateOf(SecurityTab.Account.name) }
    val selectedTab = SecurityTab.entries.firstOrNull { it.name == selectedTabName } ?: SecurityTab.Account
    val isAccountTab = selectedTab == SecurityTab.Account
    val canSaveAccount = !state.isSaving && state.account.isNotBlank() && state.accountCurrentPassword.isNotBlank() &&
        state.account.trim() != state.savedAccount.trim()
    val canSavePassword = !state.isSaving && state.currentPassword.isNotBlank() && state.newPassword.isNotBlank() &&
        state.confirmPassword.isNotBlank() && state.newPassword == state.confirmPassword
    val tabLabels = listOf(stringResource(R.string.me_account_section), stringResource(R.string.me_password_section))
    WarmSettingsSheet(
        title = stringResource(R.string.me_security_title),
        onBack = onBack,
        expanded = true,
        modifier = modifier.testTag("me-security"),
        actions = {
            SettingsSaveAction(
                contentDescription = stringResource(if (isAccountTab) R.string.me_account_change else R.string.me_password_change),
                label = stringResource(R.string.me_save),
                enabled = if (isAccountTab) canSaveAccount else canSavePassword,
                working = state.isSaving,
                onClick = { if (isAccountTab) confirmAccount = true else confirmPassword = true },
                modifier = Modifier.fillMaxWidth().testTag("settings-save"),
            )
        },
        tabs = {
            SettingsTabRow(
                selectedIndex = if (isAccountTab) 0 else 1,
                tabs = tabLabels,
                enabled = !state.isSaving,
                onSelect = { selectedTabName = SecurityTab.entries[it].name },
                modifier = Modifier.testTag("settings-tabs"),
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(theme.components.page.compactGutter),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.two),
        ) {
            if (isAccountTab) {
                SettingsTextField(
                    value = state.account,
                    onValueChange = onAccountChanged,
                    label = stringResource(R.string.me_account_label),
                    enabled = !state.isSaving,
                    modifier = Modifier.testTag("settings-field-account"),
                )
                PasswordField(state.accountCurrentPassword, onAccountCurrentPasswordChanged, R.string.me_current_password_label, "settings-field-account-current-password", !state.isSaving)
            } else {
                PasswordField(state.currentPassword, onCurrentPasswordChanged, R.string.me_current_password_label, "settings-field-current-password", !state.isSaving)
                PasswordField(state.newPassword, onNewPasswordChanged, R.string.me_new_password_label, "settings-field-new-password", !state.isSaving)
                PasswordField(state.confirmPassword, onPasswordConfirmationChanged, R.string.me_confirm_password_label, "settings-field-confirm-password", !state.isSaving)
            }
            state.failure?.let { InlineFailure() }

        }
    }
    if (confirmAccount) ConfirmationDialog(
        R.string.me_account_confirm_title,
        R.string.me_account_confirm_message,
        R.string.me_account_change,
        { confirmAccount = false; onSaveAccount() },
        { confirmAccount = false },
    )
    if (confirmPassword) ConfirmationDialog(
        R.string.me_password_confirm_title,
        R.string.me_password_confirm_message,
        R.string.me_password_change,
        { confirmPassword = false; onSavePassword() },
        { confirmPassword = false },
    )

}

@Composable
fun LanguageScreen(
    selected: PersonalSettingsLocale,
    onBack: () -> Unit,
    onSelect: (PersonalSettingsLocale) -> Unit,
    modifier: Modifier = Modifier,
) {
    WarmSettingsSheet(
        title = stringResource(R.string.me_language_title),
        onBack = onBack,
        modifier = modifier.testTag("me-language"),
    ) {
        WarmSettingsGroup(Modifier.padding(horizontal = WarmPageThemeValues.components.settings.horizontalInset)
            .testTag("settings-language-options").selectableGroup()) {
            PersonalSettingsLocale.entries.forEachIndexed { index, language ->
                if (index > 0) WarmSettingsDivider(afterIcon = true)
                WarmSettingsRadioRow(
                    label = stringResource(if (language == PersonalSettingsLocale.ZhCn) R.string.me_language_zh_cn else R.string.me_language_en_us),
                    selected = language == selected,
                    onClick = { onSelect(language) },
                    icon = WarmSettingsIcons.Language,
                )
            }
        }
    }
}

@Composable
fun AboutScreen(
    state: AboutViewState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { onRetry() }
    WarmSettingsSheet(
        title = stringResource(R.string.me_about_title),
        onBack = onBack,
        modifier = modifier.testTag("me-about"),
    ) {
        Column(Modifier.fillMaxWidth()) {
            val theme = WarmPageThemeValues
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = theme.spacing.three),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
            ) {
                BrandImage(Modifier.size(theme.spacing.eight))
                Text(stringResource(R.string.app_name), style = theme.typography.sectionTitle)
            }
            WarmSettingsSection(stringResource(R.string.me_about_versions)) {
                WarmSettingsValueRow(
                    label = stringResource(R.string.me_app_version),
                    icon = WarmSettingsIcons.About,
                    value = state.appVersion,
                    modifier = Modifier.testTag("settings-row-value-app-version"),
                )
                WarmSettingsDivider(afterIcon = true)
                WarmSettingsValueRow(
                    label = stringResource(R.string.me_server_version),
                    icon = WarmSettingsIcons.Server,
                    value = when {
                        state.isLoading -> stringResource(R.string.me_loading)
                        state.failure != null -> stringResource(R.string.me_server_version_failed)
                        else -> state.serverVersion ?: stringResource(R.string.me_not_available)
                    },
                    trailingIcon = if (state.failure != null) Icons.Outlined.Refresh else null,
                    trailingLabel = stringResource(R.string.me_retry_server_version),
                    onClick = if (state.failure != null) onRetry else null,
                    modifier = Modifier.testTag("settings-row-value-server-version"),
                )
                AndroidUpdateRow()
            }
        }
    }
}

@Composable
private fun Avatar(bytes: ByteArray?) {
    val image = remember(bytes) { bytes?.let { decodeBoundedAvatarPreview(it) }?.asImageBitmap() }
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = stringResource(R.string.me_avatar_content_description),
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(WarmPageThemeValues.components.settings.identityAvatarSize).clip(CircleShape),
        )
    }
}

@Composable
private fun PasswordField(
    value: String,
    onValueChanged: (String) -> Unit,
    label: Int,
    tag: String,
    enabled: Boolean,
) {
    SettingsTextField(
        value = value,
        onValueChange = onValueChanged,
        label = stringResource(label),
        password = true,
        enabled = enabled,
        showPasswordContentDescription = stringResource(R.string.login_show_password),
        hidePasswordContentDescription = stringResource(R.string.login_hide_password),
        modifier = Modifier.testTag(tag),
    )
}

@Composable
private fun InlineFailure(onRetry: (() -> Unit)? = null, text: Int = R.string.me_operation_failed) {
    Row(
        Modifier.fillMaxWidth().padding(WarmPageThemeValues.spacing.two).testTag("settings-error"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(stringResource(text), modifier = Modifier.weight(1f), color = androidx.compose.material3.MaterialTheme.colorScheme.error)
        onRetry?.let { OutlinedButton(onClick = it) {
            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.retry_action)) } }
    }
}

@Composable
private fun ConfirmationDialog(
    title: Int,
    message: Int,
    action: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    WarmPageConfirmationSheet(
        title = stringResource(title),
        confirmLabel = stringResource(action),
        destructive = action == R.string.me_avatar_delete,
        confirmIcon = if (action == R.string.me_avatar_delete) Icons.Outlined.Delete else Icons.Outlined.Check,
        onConfirm = onConfirm, onDismiss = onDismiss,
    ) { Text(stringResource(message)) }
}

@Composable
private fun avatarFailureText(failure: AvatarSanitizationFailure): String = stringResource(
    when (failure) {
        AvatarSanitizationFailure.UnsupportedType -> R.string.me_avatar_unsupported
        AvatarSanitizationFailure.Unreadable -> R.string.me_avatar_unreadable
        AvatarSanitizationFailure.TooLarge -> R.string.me_avatar_too_large
    },
)
