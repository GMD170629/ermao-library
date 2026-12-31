package com.ermao.library.features.updates

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.R
import com.ermao.library.ui.components.WarmPagePrimaryAction
import com.ermao.library.ui.components.WarmPageSecondaryAction
import com.ermao.library.ui.components.WarmSettingsDivider
import com.ermao.library.ui.components.WarmSettingsGroup
import com.ermao.library.ui.components.WarmSettingsNavigationRow
import com.ermao.library.ui.components.WarmSettingsSection
import com.ermao.library.ui.components.WarmSettingsSheet
import com.ermao.library.ui.components.WarmSettingsSwitchRow
import com.ermao.library.ui.theme.WarmPageThemeValues

@Composable
private fun backgroundUpdates(): BackgroundUpdates? {
    val app = LocalContext.current.applicationContext as? ErmaoLibraryApplication ?: return null
    return if (app.packageUpdates.installer.managed) app.backgroundUpdates else null
}

@Composable
internal fun homeUpdate(account: Any): UpdateState? {
    val updates = backgroundUpdates() ?: return null
    val chinese = LocalConfiguration.current.locales[0].language == "zh"
    LaunchedEffect(account, chinese) { updates.onHome(chinese) }
    val state by updates.state.collectAsStateWithLifecycle()
    return state.takeIf { it.offer != null && !it.hidden }
}

@Composable
internal fun HomeUpdateBanner(state: UpdateState, modifier: Modifier = Modifier) {
    val updates = backgroundUpdates() ?: return
    WarmSettingsGroup(modifier.testTag("update-banner")) {
        UpdateContent(updates, state, home = true)
    }
}

@Composable
private fun UpdateState.summary(): String {
    val context = LocalContext.current
    return when (phase) {
        UpdatePhase.Idle -> stringResource(R.string.packages_check)
        UpdatePhase.Checking -> stringResource(R.string.packages_checking)
        UpdatePhase.Current -> stringResource(R.string.packages_latest)
        UpdatePhase.CheckFailed -> stringResource(R.string.update_check_failed)
        UpdatePhase.Available -> stringResource(R.string.update_available_short, offer?.release?.version.orEmpty())
        UpdatePhase.Waiting -> stringResource(R.string.update_waiting)
        UpdatePhase.Downloading -> when {
            total == 0L -> stringResource(R.string.update_downloading)
            received == total -> stringResource(R.string.update_preparing)
            else -> stringResource(R.string.packages_progress, Formatter.formatFileSize(context, received),
                Formatter.formatFileSize(context, total))
        }
        UpdatePhase.Retrying -> stringResource(R.string.update_retrying)
        UpdatePhase.Failed -> stringResource(R.string.update_failed)
        UpdatePhase.Ready -> stringResource(R.string.update_ready_short, offer?.release?.version.orEmpty())
        UpdatePhase.Installing -> stringResource(R.string.packages_processing)
        UpdatePhase.InstallFailed -> stringResource(R.string.packages_install_failed)
    }
}

@Composable
internal fun AndroidUpdateRow() {
    val updates = backgroundUpdates() ?: return
    val state by updates.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    WarmSettingsDivider(afterIcon = true)
    WarmSettingsNavigationRow(
        title = stringResource(R.string.packages_base), summary = state.summary(), icon = Icons.Outlined.Refresh,
        modifier = Modifier.testTag("android-update-check"), onClick = { open = true },
    )
    if (open) UpdateSettingsSheet { open = false }
}

@Composable
internal fun UpdateSettingsSheet(fromNotification: Boolean = false, dismiss: () -> Unit) {
    val updates = backgroundUpdates() ?: return
    val state by updates.state.collectAsStateWithLifecycle()
    val chinese = LocalConfiguration.current.locales[0].language == "zh"
    val context = LocalContext.current
    val prefs = state.preferences
    fun canNotify() = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    var notifications by remember { mutableStateOf(canNotify()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { notifications = canNotify() }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifications = canNotify()
    }
    WarmSettingsSheet(stringResource(R.string.packages_base), onBack = dismiss,
        parentLabel = if (fromNotification) null else stringResource(R.string.me_about_title)) {
        WarmSettingsSection(null) {
            val checkable = state.offer == null || state.phase in listOf(
                UpdatePhase.Available, UpdatePhase.Waiting, UpdatePhase.Ready, UpdatePhase.Failed, UpdatePhase.InstallFailed,
            )
            if (state.offer != null) {
                UpdateContent(updates, state, home = false)
                if (checkable) WarmSettingsDivider()
            }
            if (checkable) {
                WarmSettingsNavigationRow(
                    title = stringResource(R.string.packages_check), onClick = { updates.checkLatest(chinese, manual = true) },
                    summary = when (state.recheck) {
                        UpdatePhase.Current -> stringResource(R.string.update_no_newer)
                        UpdatePhase.CheckFailed -> stringResource(R.string.update_check_failed)
                        UpdatePhase.Checking -> stringResource(R.string.packages_checking)
                        else -> if (state.phase == UpdatePhase.Idle || state.offer != null) null else state.summary()
                    },
                    enabled = state.phase != UpdatePhase.Checking && state.recheck != UpdatePhase.Checking,
                    icon = Icons.Outlined.Refresh,
                    modifier = Modifier.testTag("update-check-now"),
                )
            }
        }
        WarmSettingsSection(stringResource(R.string.update_options)) {
            WarmSettingsSwitchRow(stringResource(R.string.update_auto_check), prefs.autoCheck,
                { updates.updateSettings(prefs.copy(autoCheck = it), chinese) }, Modifier.testTag("update-auto-check"))
            WarmSettingsDivider()
            WarmSettingsSwitchRow(stringResource(R.string.update_auto_download), prefs.autoDownload,
                { updates.updateSettings(prefs.copy(autoDownload = it), chinese) }, Modifier.testTag("update-auto-download"))
            WarmSettingsDivider()
            WarmSettingsSwitchRow(stringResource(R.string.update_wifi), prefs.wifiOnly,
                { updates.updateSettings(prefs.copy(wifiOnly = it), chinese) }, Modifier.testTag("update-wifi"),
                enabled = prefs.autoDownload)
            WarmSettingsDivider()
            WarmSettingsSwitchRow(stringResource(R.string.update_notify), prefs.notifyReady && notifications, { enabled ->
                updates.updateSettings(prefs.copy(notifyReady = enabled), chinese)
                if (enabled && !notifications) {
                    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                        request.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }
                }
            }, Modifier.testTag("update-notify"), supporting = if (notifications) null else stringResource(R.string.update_notify_hint))
        }
    }
}

@Composable
private fun UpdateContent(updates: BackgroundUpdates, state: UpdateState, home: Boolean) {
    val offer = state.offer ?: return
    val theme = WarmPageThemeValues
    val context = LocalContext.current
    val phase = state.phase
    val ready = phase == UpdatePhase.Ready || phase == UpdatePhase.InstallFailed || phase == UpdatePhase.Installing
    val inProgress = phase == UpdatePhase.Downloading || phase == UpdatePhase.Retrying
    var permission by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    var expanded by remember(offer.release.version) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permission = context.packageManager.canRequestPackageInstalls()
    }
    val status = when (phase) {
        UpdatePhase.Ready -> stringResource(if (permission) R.string.update_install_hint else R.string.update_install_permission)
        UpdatePhase.Available -> if (offer.parts.size > 1) stringResource(R.string.packages_update_hint) else null
        else -> state.summary()
    }
    Column(Modifier.fillMaxWidth().padding(theme.components.settings.horizontalInset),
        verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
        Text(stringResource(if (ready) R.string.update_ready else R.string.packages_available, offer.release.version),
            style = theme.typography.sectionTitle, color = theme.colors.textPrimary)
        if (status != null) Text(status, style = theme.typography.label, color = theme.colors.textSecondary)
        if (inProgress && state.total > 0) {
            LinearProgressIndicator(progress = { state.received.toFloat() / state.total }, modifier = Modifier.fillMaxWidth(),
                color = theme.colors.actionAccent, trackColor = theme.colors.accentSoft)
        }
        if (offer.notes.isNotBlank() && (!home || !inProgress)) {
            TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(theme.spacing.none),
                modifier = Modifier.testTag("update-notes")) {
                Text(stringResource(if (expanded) R.string.update_notes_hide else R.string.update_notes),
                    color = theme.colors.actionAccent)
            }
            if (expanded) Text(offer.notes, style = theme.typography.label, color = theme.colors.textSecondary)
        }
        if (!inProgress && phase != UpdatePhase.Installing) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.spacing.two)) {
                if (home) WarmPageSecondaryAction(
                    stringResource(if (ready) R.string.update_later else R.string.update_remind), updates::later,
                    Modifier.weight(1f).testTag("update-later"),
                )
                WarmPagePrimaryAction(stringResource(when {
                    ready && !permission -> R.string.packages_settings
                    ready -> R.string.update_now
                    phase == UpdatePhase.Failed -> R.string.packages_retry
                    phase == UpdatePhase.Waiting -> R.string.update_download_now
                    else -> R.string.update_download
                }), onClick = {
                    when {
                        ready && !permission -> try {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                "package:${context.packageName}".toUri()))
                        } catch (_: android.content.ActivityNotFoundException) {
                            Toast.makeText(context, R.string.packages_permission, Toast.LENGTH_LONG).show()
                        }
                        ready -> updates.install()
                        else -> updates.download()
                    }
                }, modifier = Modifier.weight(1f).testTag("update-action"))
            }
        }
    }
}
