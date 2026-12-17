package com.ermao.library.features.auth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.bootstrap.LoginFormState
import com.ermao.library.shared.modules.servers.domain.ServerProfileSnapshot
import com.ermao.library.ui.components.BrandImage
import com.ermao.library.ui.components.WarmPageActionMenu
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.components.WarmPageMenuAction
import com.ermao.library.ui.components.WarmPagePrimaryAction
import com.ermao.library.ui.theme.WarmPageThemeValues

enum class LoginEntryAlert { ServerUnavailable, IncompatibleServer, UnsafeSsl }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(
    profiles: List<ServerProfileSnapshot>,
    currentProfileId: String?,
    savedLoginAccounts: Map<String, String>,
    form: LoginFormState,
    isAuthenticating: Boolean,
    alert: LoginEntryAlert?,
    unexpectedFailure: Boolean,
    onServerAddressChanged: (String) -> Unit,
    onAccountChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onLogin: () -> Unit,
    onSelectServer: (String) -> Unit,
    onDeleteCurrentServer: () -> Unit,
    onDismissAlert: () -> Unit,
    onRetry: () -> Unit,
    onAcceptUnsafeSsl: () -> Unit,
    modifier: Modifier = Modifier,
    canClose: Boolean = false,
    onClose: () -> Unit = {},
    accountDisabled: Boolean = false,
    mobileAccess: MobileAccessActions,
    accessState: MobileAccessState,
) {
    val theme = WarmPageThemeValues
    val spacing = theme.spacing
    val focus = LocalFocusManager.current
    val current = profiles.firstOrNull { it.id == currentProfileId }
    val gateway = accessState.gateway ?: current?.fnosBaseUrl
    val enabled = !isAuthenticating
    var showServerSheet by remember { mutableStateOf(false) }
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var fnosEntry by rememberSaveable { mutableStateOf<String?>(null) }
    var scan by rememberSaveable { mutableStateOf(false) }
    var invitation by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val submitInvitation = withLocalNetworkPermission {
        invitation?.let { (value, only) -> mobileAccess.scanInvitation(value, only) }
        invitation = null
    }
    if (scan) {
        InvitationScanner(onClose = { scan = false }) { value, only ->
            scan = false
            fnosEntry = null
            invitation = value to only
            submitInvitation()
        }
        return
    }
    val passwordLogin = withLocalNetworkPermission(onLogin)
    val submit = {
        focus.clearFocus()
        val fnos = fnosEntry
        when {
            fnos != null -> mobileAccess.loginWithFnos(fnos.trim())
            form.destination == null -> onLogin()
            else -> passwordLogin()
        }
    }
    LaunchedEffect(accessState.gateway) {
        if (accessState.gateway != null) fnosEntry = null
    }
    BackHandler(enabled = fnosEntry != null && !accessState.checking) {
        focus.clearFocus()
        fnosEntry = null
    }

    BoxWithConstraints(
        modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(theme.colors.accentSoft, theme.colors.canvas, theme.colors.canvas, theme.colors.canvas)),
        ).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val height = maxHeight
        val compact = height < spacing.eight * 9
        Column(
            Modifier.widthIn(max = spacing.eight * 8).fillMaxWidth()
                .verticalScroll(rememberScrollState()).heightIn(min = height)
                .padding(horizontal = spacing.three),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LoginToolbar(
                canClose = canClose, onClose = onClose,
                current = current, gateway = gateway, enabled = enabled && !accessState.checking,
                onChangeGateway = { fnosEntry = "" },
                onForgetGateway = { if (gateway != null) mobileAccess.forgetFnos(gateway) },
                onDelete = { showDeleteConfirmation = true },
            )
            Spacer(Modifier.height(if (compact) spacing.one else (height * 0.05f).coerceAtMost(spacing.six)))
            BrandImage(Modifier.size(if (compact) spacing.six else spacing.eight + spacing.two))
            Spacer(Modifier.height(spacing.oneAndHalf))
            Text(
                stringResource(R.string.app_name), color = theme.colors.textPrimary, style = theme.typography.title,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(if (compact) spacing.three else spacing.five))
            if (accessState.checking) {
                LoginProgress(accessState.code, mobileAccess::cancelMobileLogin)
            } else {
                LoginFields(
                    form = form, fnosEntry = fnosEntry, enabled = enabled,
                    onAddress = { if (fnosEntry == null) onServerAddressChanged(it) else fnosEntry = it },
                    onAccount = onAccountChanged, onPassword = onPasswordChanged,
                    onHistory = if (profiles.isEmpty()) null else {
                        { focus.clearFocus(); showServerSheet = true }
                    },
                    onSubmit = submit,
                )
                val error = when {
                    accessState.message != null -> mobileMessage(accessState.message)
                    accountDisabled -> R.string.login_account_disabled_message
                    unexpectedFailure -> R.string.unexpected_failure
                    else -> null
                }
                if (error != null) {
                    Text(
                        stringResource(error),
                        modifier = Modifier.fillMaxWidth().padding(top = spacing.oneAndHalf).semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                        color = if (accessState.message == "FNOS_BINDING_REQUIRED") theme.colors.textSecondary
                            else MaterialTheme.colorScheme.error,
                        style = theme.typography.callout,
                    )
                }
                Spacer(Modifier.height(spacing.three))
                WarmPagePrimaryAction(
                    label = stringResource(if (enabled) R.string.login_action else R.string.login_in_progress),
                    onClick = submit, enabled = enabled && (fnosEntry?.isNotBlank() ?: true), loading = !enabled,
                    trailingIcon = Icons.AutoMirrored.Outlined.ArrowForward,
                    modifier = Modifier.fillMaxWidth().heightIn(min = spacing.six + spacing.one).testTag("login-submit"),
                )
                Spacer(Modifier.height(spacing.four))
                Spacer(Modifier.weight(1f))
                LoginShortcuts(
                    isFnosEntry = fnosEntry != null,
                    enabled = enabled,
                    onScan = {
                        focus.clearFocus()
                        mobileAccess.dismissMobileMessage()
                        scan = true
                    },
                    onAlternate = {
                        focus.clearFocus()
                        when {
                            fnosEntry != null -> {
                                fnosEntry = null
                                mobileAccess.dismissMobileMessage()
                            }
                            gateway != null -> mobileAccess.loginWithFnos(gateway)
                            else -> {
                                mobileAccess.dismissMobileMessage()
                                fnosEntry = ""
                            }
                        }
                    },
                )
                Spacer(Modifier.height(if (compact) spacing.two else spacing.six))
            }
        }
    }

    if (showServerSheet) {
        ModalBottomSheet(onDismissRequest = { showServerSheet = false }) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.login_switch_sheet_title),
                    modifier = Modifier.padding(horizontal = theme.spacing.three).semantics { heading() },
                    color = theme.colors.textPrimary,
                    style = theme.typography.title,
                )
                Spacer(Modifier.height(theme.spacing.two))
                profiles.forEach { profile ->
                    val account = savedLoginAccounts[profile.id] ?: profile.baseUrl
                    val label = stringResource(R.string.login_server_option_description, profile.displayName, account)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 64.dp)
                            .clickable {
                                showServerSheet = false
                                fnosEntry = null
                                onSelectServer(profile.id)
                            }
                            .semantics { contentDescription = label }
                            .padding(horizontal = theme.spacing.three, vertical = theme.spacing.one),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.displayName, color = theme.colors.textPrimary, style = theme.typography.headline)
                            Text(account, color = theme.colors.textSecondary, style = theme.typography.callout)
                        }
                    }
                    HorizontalDivider(color = theme.colors.divider)
                }
                Spacer(Modifier.height(theme.spacing.three))
            }
        }
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            title = { Text(stringResource(R.string.login_delete_confirm_title)) },
            text = { Text(stringResource(R.string.login_delete_confirm_message)) },
            confirmButton = {
                OutlinedButton(onClick = {
                    showDeleteConfirmation = false
                    onDeleteCurrentServer()
                }) {
                    Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.login_delete_confirm_action), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { OutlinedButton(onClick = { showDeleteConfirmation = false }) {
                Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.cancel)) } },
        )
    }

    alert?.let { currentAlert ->
        AlertDialog(
            onDismissRequest = onDismissAlert,
            title = {
                Text(stringResource(when (currentAlert) {
                    LoginEntryAlert.ServerUnavailable -> R.string.server_connection_failed_title
                    LoginEntryAlert.IncompatibleServer -> R.string.server_incompatible_title
                    LoginEntryAlert.UnsafeSsl -> R.string.tls_risk_title
                }))
            },
            text = {
                Text(stringResource(when (currentAlert) {
                    LoginEntryAlert.ServerUnavailable -> R.string.server_connection_failed_message
                    LoginEntryAlert.IncompatibleServer -> R.string.server_incompatible_message
                    LoginEntryAlert.UnsafeSsl -> R.string.tls_risk_message
                }))
            },
            confirmButton = {
                when (currentAlert) {
                    LoginEntryAlert.ServerUnavailable -> OutlinedButton(onClick = onRetry) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.server_retry_action)) }
                    LoginEntryAlert.IncompatibleServer -> OutlinedButton(onClick = onDismissAlert) {
                        Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.cancel)) }
                    LoginEntryAlert.UnsafeSsl -> OutlinedButton(onClick = onAcceptUnsafeSsl) {
                        Icon(Icons.Outlined.Warning, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.tls_accept_risk_action), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            dismissButton = if (currentAlert != LoginEntryAlert.IncompatibleServer) {
                { OutlinedButton(onClick = onDismissAlert) {
                    Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.cancel)) } }
            } else null,
        )
    }
}

private enum class ServerAction { ChangeGateway, ForgetGateway, Delete }

@Composable
private fun LoginToolbar(
    canClose: Boolean,
    onClose: () -> Unit,
    current: ServerProfileSnapshot?,
    gateway: String?,
    enabled: Boolean,
    onChangeGateway: () -> Unit,
    onForgetGateway: () -> Unit,
    onDelete: () -> Unit,
) {
    val theme = WarmPageThemeValues
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(top = theme.spacing.one).heightIn(min = theme.spacing.six),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canClose) {
            WarmPageIconAction(
                Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.navigate_back),
                onClose, modifier = Modifier.testTag("login-entry-close"),
            )
        }
        Spacer(Modifier.weight(1f))
        if (current != null || gateway != null) {
            Box {
                WarmPageIconAction(
                    Icons.Outlined.Settings, stringResource(R.string.mobile_manage_servers),
                    onClick = { menuOpen = true }, enabled = enabled, modifier = Modifier.testTag("login-servers"),
                )
                WarmPageActionMenu(
                    expanded = menuOpen,
                    title = current?.displayName,
                    actions = listOfNotNull(
                        if (gateway != null) WarmPageMenuAction(
                            ServerAction.ChangeGateway, stringResource(R.string.mobile_fnos_other),
                            Icons.Outlined.SwapHoriz, testTag = "login-other-fnos",
                        ) else null,
                        if (gateway != null) WarmPageMenuAction(
                            ServerAction.ForgetGateway, stringResource(R.string.mobile_fnos_forget),
                            Icons.AutoMirrored.Outlined.Logout,
                        ) else null,
                        if (current != null) WarmPageMenuAction(
                            ServerAction.Delete, stringResource(R.string.mobile_delete_server),
                            Icons.Outlined.Delete, destructive = true, testTag = "login-delete-server",
                        ) else null,
                    ),
                    onSelect = { action ->
                        menuOpen = false
                        when (action) {
                            ServerAction.ChangeGateway -> onChangeGateway()
                            ServerAction.ForgetGateway -> onForgetGateway()
                            ServerAction.Delete -> onDelete()
                        }
                    },
                    onDismiss = { menuOpen = false },
                )
            }
        }
    }
}

@Composable
private fun LoginFields(
    form: LoginFormState,
    fnosEntry: String?,
    enabled: Boolean,
    onAddress: (String) -> Unit,
    onAccount: (String) -> Unit,
    onPassword: (String) -> Unit,
    onHistory: (() -> Unit)?,
    onSubmit: () -> Unit,
) {
    val theme = WarmPageThemeValues
    val spacing = theme.spacing
    val serverFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val isFnos = fnosEntry != null
    LaunchedEffect(isFnos) {
        if (isFnos) {
            serverFocus.requestFocus()
            keyboard?.show()
        }
    }
    val colors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = theme.colors.surfaceRaised,
        unfocusedContainerColor = theme.colors.surfaceRaised,
        disabledContainerColor = theme.colors.surface,
        errorContainerColor = theme.colors.surfaceRaised,
        unfocusedBorderColor = theme.colors.divider,
        focusedBorderColor = theme.colors.actionAccent,
        focusedLeadingIconColor = theme.colors.actionAccent,
        unfocusedLeadingIconColor = theme.colors.textTertiary,
    )
    val shape = RoundedCornerShape(theme.radii.panel)
    val addressHint = stringResource(if (isFnos) R.string.mobile_fnos_id else R.string.mobile_address)
    OutlinedTextField(
        value = fnosEntry ?: form.serverAddress,
        onValueChange = onAddress,
        modifier = Modifier.fillMaxWidth().focusRequester(serverFocus)
            .testTag(if (isFnos) "login-fnos-id" else "login-server-address")
            .semantics { contentDescription = addressHint },
        enabled = enabled, isError = !isFnos && form.serverAddressError,
        placeholder = { Text(addressHint, style = theme.typography.callout) },
        leadingIcon = { Icon(if (isFnos) Icons.Outlined.Cloud else Icons.Outlined.Dns, null) },
        trailingIcon = onHistory?.let { show ->
            {
                WarmPageIconAction(
                    Icons.Outlined.History, stringResource(R.string.login_switch_server),
                    show, enabled = enabled, modifier = Modifier.testTag("login-switch-server"),
                )
            }
        },
        supportingText = if (!isFnos && form.serverAddressError) {
            { Text(stringResource(R.string.mobile_invalid_address)) }
        } else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = if (isFnos) ImeAction.Go else ImeAction.Next),
        keyboardActions = KeyboardActions(onGo = { if (!isFnos || !fnosEntry.isNullOrBlank()) onSubmit() }),
        singleLine = true, colors = colors, shape = shape,
    )
    if (isFnos) {
        Text(
            stringResource(R.string.mobile_fnos_hint), style = theme.typography.caption,
            color = theme.colors.textSecondary,
            modifier = Modifier.fillMaxWidth().padding(start = spacing.one, top = spacing.one),
        )
        return
    }

    var passwordVisible by remember(form.serverAddress) { mutableStateOf(false) }
    val accountLabel = stringResource(R.string.login_account_label)
    val passwordLabel = stringResource(R.string.login_password_label)
    Spacer(Modifier.height(spacing.three))
    OutlinedTextField(
        value = form.account, onValueChange = onAccount,
        modifier = Modifier.fillMaxWidth().testTag("login-username").semantics {
            contentType = ContentType.Username
            contentDescription = accountLabel
        },
        enabled = enabled, isError = form.accountRequired,
        placeholder = { Text(accountLabel) },
        leadingIcon = { Icon(Icons.Outlined.Person, null) },
        supportingText = if (form.accountRequired) {
            { Text(stringResource(R.string.login_required_account)) }
        } else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
        singleLine = true, colors = colors, shape = shape,
    )
    Spacer(Modifier.height(spacing.oneAndHalf))
    OutlinedTextField(
        value = form.password, onValueChange = onPassword,
        modifier = Modifier.fillMaxWidth().testTag("login-password").semantics {
            contentType = ContentType.Password
            contentDescription = passwordLabel
        },
        enabled = enabled, isError = form.passwordRequired || form.invalidCredentials,
        placeholder = { Text(passwordLabel) },
        leadingIcon = { Icon(Icons.Outlined.Lock, null) },
        supportingText = when {
            form.passwordRequired -> ({ Text(stringResource(R.string.login_required_password)) })
            form.invalidCredentials -> ({ Text(stringResource(R.string.login_invalid_credentials)) })
            else -> null
        },
        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            WarmPageIconAction(
                if (passwordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                stringResource(if (passwordVisible) R.string.login_hide_password else R.string.login_show_password),
                onClick = { passwordVisible = !passwordVisible }, enabled = enabled,
            )
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        singleLine = true, colors = colors, shape = shape,
    )
}
