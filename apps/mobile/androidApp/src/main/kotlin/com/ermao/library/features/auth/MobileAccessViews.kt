package com.ermao.library.features.auth

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import com.ermao.library.R
import com.ermao.library.ui.theme.WarmPageThemeValues

@Composable
internal fun withLocalNetworkPermission(continueAction: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(context, R.string.mobile_network_denied, Toast.LENGTH_LONG).show()
        continueAction()
    }
    return {
        val permission = "android.permission.ACCESS_LOCAL_NETWORK"
        if (Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
        ) ask.launch(permission) else continueAction()
    }
}

@Composable
internal fun LoginShortcuts(
    enabled: Boolean,
    onScan: () -> Unit,
) {
    val theme = WarmPageThemeValues
    TextButton(
        onClick = onScan, enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = theme.spacing.six).testTag("login-scan"),
    ) {
        Icon(Icons.Outlined.QrCodeScanner, null)
        Spacer(Modifier.size(theme.spacing.one))
        Text(stringResource(R.string.mobile_scan), style = theme.typography.button, color = theme.colors.textPrimary)
    }
}

@Composable
internal fun LoginProgress(awaitingApproval: Boolean, cancel: () -> Unit) {
    val theme = WarmPageThemeValues
    BackHandler(onBack = cancel)
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = theme.spacing.three),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(theme.spacing.three),
    ) {
        if (awaitingApproval) {
            CircularProgressIndicator()
            Text(
                stringResource(R.string.mobile_pair_wait),
                style = theme.typography.headline, color = theme.colors.textPrimary,
                modifier = Modifier.testTag("login-pair-wait").semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else {
            val label = stringResource(R.string.mobile_pair_device)
            CircularProgressIndicator(Modifier.semantics { contentDescription = label })
        }
        TextButton(onClick = cancel) {
            Icon(Icons.Outlined.Close, null)
            Spacer(Modifier.size(theme.spacing.one))
            Text(stringResource(R.string.cancel))
        }
    }
}

@Composable
fun MobileAccessDialogs(state: MobileAccessState, actions: MobileAccessActions, showNotice: Boolean) {
    val context = LocalContext.current
    val web = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val result = it.data?.takeIf { _ -> it.resultCode == Activity.RESULT_OK }
        actions.finishFnosWebLogin(
            result?.getStringExtra(FnosLoginActivity.ADDRESS),
            result?.getStringExtra(FnosLoginActivity.COOKIES),
        )
    }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(state.webAddress) {
        if (state.webAddress != null && state.webAddress != opened) {
            web.launch(Intent(context, FnosLoginActivity::class.java).putExtra(FnosLoginActivity.ADDRESS, state.webAddress))
        }
        opened = state.webAddress
    }
    when {
        state.offer != null -> AlertDialog(
            onDismissRequest = { actions.answerBinding(false) },
            title = { Text(stringResource(R.string.mobile_fnos_bind)) },
            text = { Text(stringResource(R.string.mobile_fnos_confirm, state.offer.username, state.offer.account)) },
            confirmButton = { Button(onClick = { actions.answerBinding(true) }) { Text(stringResource(R.string.mobile_fnos_bind)) } },
            dismissButton = { TextButton(onClick = { actions.answerBinding(false) }) { Text(stringResource(R.string.cancel)) } },
        )
        showNotice && state.message != null -> {
            val retry = state.gateway != null && state.message == "FNOS_LOGIN_REQUIRED"
            AlertDialog(
                onDismissRequest = actions::dismissMobileMessage,
                text = { Text(stringResource(mobileMessage(state.message))) },
                confirmButton = {
                    if (retry) Button(onClick = { actions.loginWithFnos(state.gateway.orEmpty()) }) {
                        Text(stringResource(R.string.mobile_fnos_verify))
                    } else TextButton(onClick = actions::dismissMobileMessage) { Text(stringResource(R.string.mobile_alert_ok)) }
                },
                dismissButton = {
                    if (retry) TextButton(onClick = actions::dismissMobileMessage) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }
}

internal fun mobileMessage(code: String) = when (code) {
    "FNOS_LOGIN_REQUIRED" -> R.string.mobile_fnos_renew
    "FNOS_BINDING_REQUIRED" -> R.string.mobile_fnos_unbound
    "FNOS_ALREADY_BOUND" -> R.string.mobile_fnos_conflict
    "FNOS_IDENTITY_REQUIRED", "FNOS_IDENTITY_UNAVAILABLE" -> R.string.mobile_fnos_unavailable
    "FNOS_GATEWAY_NOT_FOUND", "FNOS_UPSTREAM_UNAVAILABLE", "FNOS_CONNECTION_FAILED" -> R.string.mobile_fnos_missing
    "FNOS_NETWORK_UNAVAILABLE" -> R.string.mobile_fnos_network
    "FNOS_TLS_FAILURE" -> R.string.mobile_fnos_tls
    "FNOS_HTTPS" -> R.string.mobile_fnos_https
    "FNOS_USER_CHANGED", "LOGIN_USER_CHANGED" -> R.string.mobile_identity_changed
    "PAIR_EXPIRED", "PAIR_CLOSED" -> R.string.mobile_pair_expired
    "PAIR_CANCELLED" -> R.string.mobile_pair_cancelled
    "PAIR_INVALID" -> R.string.mobile_pair_invalid
    "PAIR_REJECTED" -> R.string.mobile_pair_rejected
    "PAIR_WRONG_SERVER" -> R.string.mobile_pair_wrong_server
    "ACCOUNT_DISABLED" -> R.string.login_account_disabled_message
    "INVALID_SERVER_ADDRESS" -> R.string.mobile_invalid_address
    "SERVER_NOT_INITIALIZED" -> R.string.mobile_uninitialized
    "CONNECTION_FAILED" -> R.string.mobile_connection_failed
    "UNSUPPORTED_PROTOCOL_VERSION", "UNSUPPORTED_READER_SCHEMA", "UNSUPPORTED_LIBRARY_SCHEMA" -> R.string.mobile_version_error
    "CLIENT_UPDATE_REQUIRED" -> R.string.mobile_client_update_required
    "FEATURE_UNAVAILABLE" -> R.string.mobile_feature_unavailable
    "ACCESS_DENIED" -> R.string.mobile_access_denied
    "RATE_LIMITED" -> R.string.mobile_rate_limited
    "SESSION_CHECK_FAILED" -> R.string.mobile_session_check_failed
    "STORAGE_FAILURE" -> R.string.mobile_storage_failure
    "SERVER_ALREADY_SAVED" -> R.string.mobile_server_already_saved
    "FNOS_INVALID_PROOF" -> R.string.mobile_fnos_invalid_proof
    "TLS_FAILURE" -> R.string.mobile_tls_failure
    "LOGIN_FAILED" -> R.string.mobile_login_failed
    "FNOS_LOGIN_FAILED" -> R.string.mobile_fnos_login_failed
    "LOGIN_SERVER_CHANGED" -> R.string.mobile_login_server_changed
    "PAIR_FAILED" -> R.string.mobile_pair_failed
    "PAIR_SESSION_FAILED" -> R.string.mobile_pair_session_failed
    else -> R.string.mobile_try_again
}
