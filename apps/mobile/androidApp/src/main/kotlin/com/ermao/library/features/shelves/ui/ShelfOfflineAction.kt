package com.ermao.library.features.shelves.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.R
import com.ermao.library.features.content.ui.LocalOfflineCatalog
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.offline.OfflineShelfSummary
import com.ermao.library.ui.components.WarmPageActionSheet
import com.ermao.library.ui.components.WarmSettingsDivider
import com.ermao.library.ui.components.WarmSettingsGroup
import com.ermao.library.ui.components.WarmSettingsSwitchRow
import com.ermao.library.ui.components.WarmSettingsValueRow
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ShelfOfflineAction(id: String, context: ContentRequestContext) {
    val state = LocalOfflineCatalog.current
    val ns = context.namespace
    if (state.namespace != ns) return
    val library = (LocalContext.current.applicationContext as ErmaoLibraryApplication).offlineLibrary
    val theme = WarmPageThemeValues
    val scope = rememberCoroutineScope()
    var summary by remember(ns, id) { mutableStateOf<OfflineShelfSummary?>(null) }
    var visible by remember(ns, id) { mutableStateOf(false) }
    var saving by remember(ns, id) { mutableStateOf(false) }
    var notice by remember(ns, id) { mutableStateOf<Int?>(null) }
    LaunchedEffect(ns, id, state.revision, state.copies, state.shelfOptionsRevision) {
        try {
            summary = library.shelfSummary(ns, id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notice = R.string.offline_shelf_switch_error
        }
    }
    val info = summary ?: return
    val title = stringResource(R.string.offline_shelf_title)
    TextButton(
        onClick = { visible = true; notice = null },
        modifier = Modifier.padding(horizontal = theme.spacing.one).testTag("shelf-offline"),
    ) {
        Icon(if (info.enabled) Icons.Outlined.Sync else Icons.Outlined.Download, null, Modifier.size(theme.spacing.two))
        Text(
            if (info.enabled || info.downloaded > 0) "$title · ${info.downloaded}/${info.total}" else title,
            modifier = Modifier.padding(start = theme.spacing.half), style = theme.typography.label,
            color = theme.colors.actionAccent,
        )
    }
    fun submit(keep: Boolean?) {
        if (saving) return
        saving = true
        notice = null
        scope.launch {
            try {
                if (keep == null) {
                    library.downloadShelfOnce(ns, id)
                    notice = R.string.offline_shelf_saved
                } else library.keepShelf(ns, id, keep)
                summary = library.shelfSummary(ns, id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = R.string.offline_shelf_switch_error
            } finally {
                saving = false
            }
        }
    }
    if (visible) WarmPageActionSheet(title = title, onDismiss = { visible = false }) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
        ) {
            Text(stringResource(R.string.offline_shelf_progress, info.downloaded, info.total), style = theme.typography.headline)
            WarmSettingsGroup {
                WarmSettingsSwitchRow(
                    label = stringResource(R.string.offline_shelf_keep), checked = info.enabled,
                    supporting = stringResource(R.string.offline_shelf_rules),
                    onCheckedChange = { submit(it) }, enabled = !saving, icon = Icons.Outlined.Sync,
                    modifier = Modifier.testTag("shelf-keep"),
                )
                WarmSettingsDivider()
                WarmSettingsValueRow(
                    label = stringResource(R.string.offline_shelf_once), value = "",
                    icon = Icons.Outlined.Download, supporting = stringResource(R.string.offline_shelf_once_hint),
                    onClick = { submit(null) }, enabled = !saving && info.canRequest,
                    modifier = Modifier.testTag("shelf-once"),
                )
            }
            if (info.excluded > 0) Text(stringResource(R.string.offline_shelf_removed, info.excluded), style = theme.typography.label)
            if (info.paused + info.failed > 0) Text(
                stringResource(R.string.offline_shelf_problems, info.paused, info.failed), style = theme.typography.label,
            )
            val message = when {
                notice == R.string.offline_shelf_switch_error -> notice
                state.offline && info.awaitingDownload -> R.string.offline_shelf_wait
                else -> notice
            }
            message?.let { Text(stringResource(it), style = theme.typography.label, color = theme.colors.textSecondary) }
        }
    }
}
