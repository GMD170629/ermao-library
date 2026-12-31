package com.ermao.library.features.updates

import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.R
import com.ermao.library.shared.modules.updates.AndroidPart
import com.ermao.library.ui.components.WarmPageConfirmationSheet
import com.ermao.library.ui.components.WarmSettingsDivider
import com.ermao.library.ui.components.WarmSettingsNavigationRow
import com.ermao.library.ui.components.WarmSettingsSection
import com.ermao.library.ui.components.WarmSettingsSheet
import kotlinx.coroutines.CancellationException

@Composable
internal fun AndroidUpdateRow() {
    val app = LocalContext.current.applicationContext as? ErmaoLibraryApplication ?: return
    if (!app.packageUpdates.installer.managed) return
    val chinese = LocalConfiguration.current.locales[0].language == "zh"
    var attempt by remember { mutableIntStateOf(0) }
    var offer by remember { mutableStateOf<Offer?>(null) }
    var show by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(chinese, attempt) {
        checking = true
        failed = false
        offer = null
        try {
            offer = app.packageUpdates.latest(chinese)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            checking = false
        }
    }
    WarmSettingsDivider(afterIcon = true)
    WarmSettingsNavigationRow(
        title = offer?.let { stringResource(R.string.packages_available, it.release.version) }
            ?: stringResource(R.string.packages_check),
        summary = when {
            checking -> stringResource(R.string.packages_checking)
            failed -> stringResource(R.string.packages_failed)
            offer == null -> stringResource(R.string.packages_latest)
            else -> Formatter.formatFileSize(LocalContext.current, requireNotNull(offer).bytes)
        },
        icon = if (offer == null) Icons.Outlined.Refresh else Icons.Outlined.Download,
        enabled = !checking,
        modifier = Modifier.testTag("android-update-check"),
        onClick = { if (offer == null) attempt++ else show = true },
    )
    if (show) offer?.let { InstallationSheet(AndroidPart.Base, it) { show = false } }
}

@Composable
internal fun ReaderComponentsRow() {
    val app = LocalContext.current.applicationContext as? ErmaoLibraryApplication ?: return
    val installer = app.packageUpdates.installer
    if (!installer.managed) return
    var open by remember { mutableStateOf(false) }
    val title = stringResource(R.string.packages_components)
    WarmSettingsDivider(afterIcon = true)
    WarmSettingsNavigationRow(title, { open = true }, icon = Icons.Outlined.Download,
        modifier = Modifier.testTag("android-components"))
    if (!open) return
    var selected by remember { mutableStateOf<AndroidPart?>(null) }
    var installed by remember { mutableStateOf(installer.installed()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { installed = installer.installed() }
    WarmSettingsSheet(title, onBack = { open = false }) {
        WarmSettingsSection(title) {
            listOf(AndroidPart.Ocr, AndroidPart.Translate).forEachIndexed { index, part ->
                if (index != 0) WarmSettingsDivider(afterIcon = true)
                WarmSettingsNavigationRow(
                    title = part.title(), onClick = { selected = part },
                    icon = if (part == AndroidPart.Ocr) Icons.Outlined.DocumentScanner else Icons.Outlined.Translate,
                    status = stringResource(if (part in installed) R.string.packages_installed else R.string.packages_absent),
                    modifier = Modifier.testTag("android-component-${part.key}"),
                )
            }
        }
    }
    selected?.let { part ->
        InstallationSheet(part, remove = part in installed) { selected = null }
    }
}

@Composable
private fun AndroidPart.title() = stringResource(when (this) {
    AndroidPart.Base -> R.string.packages_base
    AndroidPart.Ocr -> R.string.packages_ocr
    AndroidPart.Translate -> R.string.packages_translate
})

@Composable
internal fun ReaderComponentDownload(part: AndroidPart, dismiss: () -> Unit) {
    InstallationSheet(part, dismiss = dismiss)
}

@Composable
private fun InstallationSheet(
    part: AndroidPart,
    update: Offer? = null,
    remove: Boolean = false,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as ErmaoLibraryApplication
    val installer = app.packageUpdates.installer
    var offer by remember { mutableStateOf(update) }
    var permission by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    var error by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    var received by remember { mutableLongStateOf(0L) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permission = context.packageManager.canRequestPackageInstalls()
    }
    LaunchedEffect(reload) {
        if (remove || offer != null) return@LaunchedEffect
        try {
            offer = app.packageUpdates.component(part)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        }
    }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        try {
            if (remove) installer.remove(part) else {
                val approved = requireNotNull(offer)
                app.packageUpdates.install(approved) { received = it }
            }
            dismiss()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
            running = false
        }
    }
    val needsSettings = !permission && (remove || offer != null)
    WarmPageConfirmationSheet(
        title = part.title(),
        confirmLabel = stringResource(when {
            needsSettings -> R.string.packages_settings
            error -> R.string.packages_retry
            remove -> R.string.packages_remove
            else -> R.string.packages_install
        }),
        confirmIcon = when {
            needsSettings -> Icons.Outlined.Settings
            error -> Icons.Outlined.Refresh
            remove -> Icons.Outlined.Delete
            else -> Icons.Outlined.Download
        },
        confirmEnabled = !running && (remove || offer != null || error),
        destructive = remove && !needsSettings,
        onDismiss = dismiss,
        onConfirm = {
            error = false
            when {
                needsSettings -> try {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
                } catch (_: android.content.ActivityNotFoundException) {
                    error = true
                }
                !remove && offer == null -> reload++
                else -> { received = 0L; running = true }
            }
        },
    ) {
        Text(stringResource(when {
            remove -> R.string.packages_remove_hint
            part == AndroidPart.Base -> R.string.packages_update_hint
            part == AndroidPart.Ocr -> R.string.packages_ocr_hint
            else -> R.string.packages_translate_hint
        }))
        val info = offer
        when {
            error -> Text(stringResource(if (remove) R.string.packages_install_failed else R.string.packages_failed))
            running && (info == null || received == info.bytes) -> Text(stringResource(R.string.packages_processing))
            running && info != null -> {
                LinearProgressIndicator(progress = { received.toFloat() / info.bytes }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.packages_progress, Formatter.formatFileSize(context, received),
                    Formatter.formatFileSize(context, info.bytes)))
            }
            !remove && info == null -> Text(stringResource(R.string.packages_checking))
            info != null -> {
                Text(stringResource(R.string.packages_size, Formatter.formatFileSize(context, info.bytes)))
                if (info.notes.isNotBlank()) Text(info.notes)
            }
        }
        if (needsSettings) Text(stringResource(R.string.packages_permission))
    }
}
