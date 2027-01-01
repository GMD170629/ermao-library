package com.ermao.library.features.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalConfiguration
import java.text.NumberFormat
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.features.downloads.DownloadRecord as AndroidDownloadRecord
import com.ermao.library.shared.modules.downloads.DownloadManagementAction
import com.ermao.library.shared.modules.downloads.DownloadManagementResource
import com.ermao.library.shared.modules.downloads.DownloadManagementStatus
import com.ermao.library.ui.components.WarmSettingsCheckMark
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.components.WarmPagePrimaryAction
import com.ermao.library.ui.components.WarmPageSecondaryAction
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.ermao.library.ui.theme.colorOf

enum class DownloadResourceLayout { Panel, SingleFile, FileList }

@Composable
fun DownloadResourceRow(
    resourceId: String,
    resourceTitle: String,
    format: String,
    sizeBytes: Long,
    management: DownloadManagementResource,
    record: AndroidDownloadRecord?,
    depth: Int,
    selectionMode: Boolean,
    selected: Boolean,
    isSubmitting: Boolean,
    onToggleSelection: () -> Unit,
    onSubmitAction: (DownloadManagementAction) -> Unit,
    onRequestRemoval: () -> Unit,
    onOpenDownloaded: (AndroidDownloadRecord) -> Unit,
    modifier: Modifier = Modifier,
    displayTitle: String = resourceTitle,
    layout: DownloadResourceLayout = DownloadResourceLayout.Panel,
) {
    val theme = WarmPageThemeValues
    val inDownloadCenter = layout != DownloadResourceLayout.Panel
    val canOpen = record != null && DownloadManagementAction.Open in management.actions
    val action = management.primaryAction?.takeUnless {
        it == DownloadManagementAction.Open && (!inDownloadCenter || !canOpen)
    }
    val actions: @Composable RowScope.() -> Unit = {
        if (action != null) {
            val icon = downloadManagementActionIcon(action)
            val label = downloadManagementActionLabel(action)
            val tag = Modifier.testTag("download-resource-primary-$resourceId")
            val submit = {
                if (action == DownloadManagementAction.Open && record != null) onOpenDownloaded(record)
                else onSubmitAction(action)
            }
            when (layout) {
                DownloadResourceLayout.SingleFile -> WarmPagePrimaryAction(
                    label = label, leadingIcon = icon, onClick = submit, enabled = !isSubmitting,
                    modifier = tag.weight(1f, fill = false),
                )
                DownloadResourceLayout.FileList -> WarmPageSecondaryAction(
                    label = label, leadingIcon = icon, onClick = submit, enabled = !isSubmitting,
                    modifier = tag.weight(1f, fill = false),
                )
                DownloadResourceLayout.Panel -> WarmPageIconAction(icon, label, submit, tag, enabled = !isSubmitting)
            }
        } else if (inDownloadCenter) {
            Spacer(Modifier.weight(1f))
        }
        if (action == DownloadManagementAction.Resume && DownloadManagementAction.Pause in management.actions) {
            val pause = DownloadManagementAction.Pause
            WarmPageIconAction(downloadManagementActionIcon(pause), downloadManagementActionLabel(pause),
                { onSubmitAction(pause) }, enabled = !isSubmitting)
        }
        if (DownloadManagementAction.Remove in management.actions) {
            WarmPageIconAction(
                icon = Icons.Outlined.Delete,
                label = stringResource(R.string.downloads_remove_action),
                onClick = onRequestRemoval,
                enabled = !isSubmitting,
                modifier = Modifier.testTag("download-resource-remove-$resourceId"),
            )
        }
    }
    val startInset = (if (selectionMode) theme.spacing.one else theme.components.page.compactGutter) +
        (depth * 20).dp
    val verticalInset = if (inDownloadCenter) theme.spacing.two else theme.spacing.one
    val rowAction = if (selectionMode) {
        Modifier.toggleable(
            value = selected, enabled = !isSubmitting && management.selectable,
            role = Role.Checkbox, onValueChange = { onToggleSelection() },
        )
    } else {
        Modifier.clickable(
            enabled = !isSubmitting && canOpen,
            role = Role.Button,
            onClickLabel = if (canOpen) stringResource(R.string.work_download_open_offline) else null,
            onClick = { if (canOpen) onOpenDownloaded(record) },
        )
    }
    val rowModifier = modifier.fillMaxWidth().then(rowAction)
        .padding(start = startInset, end = theme.components.page.compactGutter, top = verticalInset, bottom = verticalInset)
    Row(rowModifier, verticalAlignment = Alignment.CenterVertically) {
        if (selectionMode) {
            Box(Modifier.size(theme.components.controls.minimumTouchTarget)
                .testTag("download-resource-checkbox-$resourceId"), contentAlignment = Alignment.Center) {
                WarmSettingsCheckMark(selected, management.selectable && !isSubmitting)
            }
        }
        Column(
            Modifier.weight(1f).heightIn(min = theme.components.controls.minimumTouchTarget),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.half, Alignment.CenterVertically),
        ) {
            Text(
                displayTitle,
                style = if (inDownloadCenter) theme.typography.headline else theme.typography.body,
                maxLines = if (inDownloadCenter) Int.MAX_VALUE else 1,
                softWrap = inDownloadCenter,
                overflow = TextOverflow.Clip,
                modifier = Modifier.fillMaxWidth().testTag("download-resource-title-$resourceId")
                    .semantics { contentDescription = resourceTitle },
            )
            ResourceStatus(resourceId, format, sizeBytes, management.status, record)
            if (inDownloadCenter && !selectionMode) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = theme.spacing.one),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            }
        }
        if (!inDownloadCenter && !selectionMode) Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
    if (!inDownloadCenter) {
        HorizontalDivider(
            color = theme.colors.divider,
            modifier = Modifier.padding(
                start = if (selectionMode) startInset + theme.components.controls.minimumTouchTarget else startInset,
                end = theme.components.page.compactGutter,
            ),
        )
    }
}

@Composable
private fun ResourceStatus(
    resourceId: String,
    format: String,
    sizeBytes: Long,
    status: DownloadManagementStatus,
    record: AndroidDownloadRecord?,
) {
    val theme = WarmPageThemeValues
    val style = theme.typography.caption
    val progress = if (record != null && record.expectedBytes > 0 &&
        (status == DownloadManagementStatus.Downloading || status == DownloadManagementStatus.Paused)
    ) (record.transferredBytes.toDouble() / record.expectedBytes).coerceIn(0.0, 1.0) else null
    val metadata = listOfNotNull(
        format.takeIf(String::isNotBlank),
        if (sizeBytes > 0) downloadBytes(sizeBytes) else null,
    ).joinToString(" · ")
    val statusLabel = downloadManagementStatusLabel(status, record?.errorCode)
    val locale = LocalConfiguration.current.locales[0]
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
        verticalArrangement = Arrangement.spacedBy(theme.spacing.half),
    ) {
        if (metadata.isNotEmpty()) Text(
            metadata, style = style, color = theme.colors.textSecondary,
            modifier = Modifier.alignByBaseline(),
        )
        Row(
            modifier = Modifier.alignByBaseline(),
            horizontalArrangement = Arrangement.spacedBy(theme.spacing.half),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (status == DownloadManagementStatus.Completed) DownloadCompleteIcon()
            Text(
                if (progress == null) statusLabel else "$statusLabel · ${NumberFormat.getPercentInstance(locale).format(progress)}",
                style = style, color = theme.colors.textSecondary,
                modifier = Modifier.testTag("download-resource-status-$resourceId"),
            )
        }
    }
    if (progress != null) {
        LinearProgressIndicator(
            progress = { progress.toFloat() },
            modifier = Modifier.fillMaxWidth().height(theme.metrics.downloadProgressHeight),
            color = theme.colors.actionAccent,
            trackColor = theme.colors.divider,
        )
    }
    when (status) {
        DownloadManagementStatus.FailedRetryable, DownloadManagementStatus.FailedTerminal,
        DownloadManagementStatus.InvalidLocal -> record?.errorCode?.let {
            Text(downloadFailureMessage(it), style = theme.typography.label, color = MaterialTheme.colorScheme.error)
        }
        else -> Unit
    }
}

@Composable
internal fun DownloadCompleteIcon() {
    Icon(Icons.Outlined.CheckCircle, null, tint = colorOf(GeneratedDesignTokens.App.Success),
        modifier = Modifier.size(GeneratedDesignTokens.ReaderControls.SettingCheckSize.dp))
}

@Composable
internal fun downloadBytes(bytes: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return when {
        bytes >= 1024L * 1024L * 1024L -> String.format(locale, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(locale, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(locale, "%.1f KB", bytes / 1024.0)
        else -> String.format(locale, "%d B", bytes)
    }
}

fun downloadManagementActionIcon(action: DownloadManagementAction): ImageVector = when (action) {
    DownloadManagementAction.Open -> Icons.AutoMirrored.Outlined.OpenInNew
    DownloadManagementAction.Download -> Icons.Outlined.Download
    DownloadManagementAction.Pause -> Icons.Outlined.Pause
    DownloadManagementAction.Resume -> Icons.Outlined.PlayArrow
    DownloadManagementAction.Retry -> Icons.Outlined.Refresh
    DownloadManagementAction.Remove -> Icons.Outlined.Delete
}

@Composable
fun downloadManagementStatusLabel(
    status: DownloadManagementStatus,
    reason: String? = null,
): String = stringResource(
    when (status) {
        DownloadManagementStatus.NotDownloaded -> R.string.multi_download_not_downloaded
        DownloadManagementStatus.Queued -> R.string.multi_download_queued
        DownloadManagementStatus.Downloading -> R.string.multi_download_downloading
        DownloadManagementStatus.Paused -> when (reason) {
            "DOWNLOAD_WAITING_WIFI" -> R.string.download_wait_wifi
            "DOWNLOAD_LIMIT_REACHED" -> R.string.download_limit_reached
            else -> R.string.multi_download_paused
        }
        DownloadManagementStatus.Completed -> R.string.multi_download_downloaded
        DownloadManagementStatus.InvalidLocal -> R.string.multi_download_invalid_local
        DownloadManagementStatus.FailedRetryable -> R.string.multi_download_failed_retryable
        DownloadManagementStatus.FailedTerminal -> R.string.multi_download_failed_terminal
        DownloadManagementStatus.Unavailable -> R.string.multi_download_unavailable
    },
)

@Composable
fun downloadManagementActionLabel(action: DownloadManagementAction): String = stringResource(
    when (action) {
        DownloadManagementAction.Download -> R.string.multi_download_download
        DownloadManagementAction.Pause -> R.string.multi_download_pause
        DownloadManagementAction.Resume -> R.string.multi_download_resume
        DownloadManagementAction.Retry -> R.string.multi_download_retry
        DownloadManagementAction.Remove -> R.string.downloads_remove_action
        DownloadManagementAction.Open -> R.string.work_download_open_offline
    },
)
