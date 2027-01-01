package com.ermao.library.features.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import com.ermao.library.R
import com.ermao.library.shared.modules.offline.OfflineLibrary
import com.ermao.library.shared.modules.offline.OfflinePositionConflict
import com.ermao.library.ui.components.WarmPageActionSheet
import com.ermao.library.ui.components.WarmSettingsDivider
import com.ermao.library.ui.components.WarmSettingsGroup
import com.ermao.library.ui.components.WarmSettingsNavigationRow
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun OfflineReadingNotice(library: OfflineLibrary, conflict: OfflinePositionConflict?) {
    val theme = WarmPageThemeValues
    val scope = rememberCoroutineScope()
    var visible by remember(conflict) { mutableStateOf(false) }
    var saving by remember(conflict) { mutableStateOf(false) }
    var failed by remember(conflict) { mutableStateOf(false) }
    Text(
        text = stringResource(if (conflict != null) R.string.offline_position_diff else R.string.offline_position_delayed),
        color = theme.colors.actionAccent, style = theme.typography.label, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().testTag("offline-positions")
            .clickable(role = Role.Button) {
                if (conflict == null) library.refresh() else visible = true
            }.padding(horizontal = theme.spacing.two, vertical = theme.spacing.oneAndHalf),
    )
    if (conflict == null || !visible) return
    fun choose(local: Boolean) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                library.resolvePosition(conflict, local)
                visible = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                saving = false
            }
        }
    }
    WarmPageActionSheet(title = stringResource(R.string.offline_position_choose), onDismiss = { visible = false }) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
        ) {
            Text(conflict.title, style = theme.typography.headline, color = theme.colors.textPrimary)
            WarmSettingsGroup {
                WarmSettingsNavigationRow(
                    title = stringResource(R.string.offline_position_local), summary = conflict.local,
                    onClick = { choose(true) }, enabled = !saving, modifier = Modifier.testTag("offline-use-local"),
                )
                WarmSettingsDivider()
                WarmSettingsNavigationRow(
                    title = stringResource(R.string.offline_position_remote),
                    summary = conflict.other ?: stringResource(R.string.offline_position_start),
                    onClick = { choose(false) }, enabled = !saving, modifier = Modifier.testTag("offline-use-remote"),
                )
            }
            Text(
                stringResource(if (failed) R.string.offline_choice_failed else R.string.offline_position_explain),
                style = theme.typography.label, color = theme.colors.textSecondary,
            )
        }
    }
}
