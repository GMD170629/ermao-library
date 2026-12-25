package com.ermao.library.showcase

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.ermao.library.BuildConfig
import com.ermao.library.R
import com.ermao.library.ui.components.*
import com.ermao.library.ui.theme.WarmPageThemeValues

@Composable
internal fun Controls(save: () -> Unit) {
    val theme = WarmPageThemeValues
    var query by rememberSaveable { mutableStateOf("") }
    val sample = stringResource(R.string.showcase_shelf_name)
    var title by rememberSaveable { mutableStateOf(sample) }
    var menu by remember { mutableStateOf(false) }
    var progress by rememberSaveable { mutableFloatStateOf(0.34f) }
    var checked by rememberSaveable { mutableStateOf(true) }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    val options = listOf(R.string.library_sort_recent_added, R.string.library_sort_title, R.string.library_sort_author)
        .mapIndexed { index, label -> WarmPageMenuOption(index, stringResource(label)) }
    Column(Modifier.padding(horizontal = theme.components.page.compactGutter),
        verticalArrangement = Arrangement.spacedBy(theme.spacing.two)) {
        WarmPageSectionHeader(stringResource(R.string.showcase_controls))
        WarmPageSearchField(query, stringResource(R.string.library_search_works_placeholder), { query = it },
            { query = "" }, stringResource(R.string.clear_search_action))
        SettingsTextField(title, { title = it }, stringResource(R.string.showcase_shelf), Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked, { checked = it })
            Text(stringResource(R.string.showcase_progress), Modifier.weight(1f), style = theme.typography.body)
            Box {
                WarmPageIconAction(Icons.Outlined.SwapVert, stringResource(R.string.library_sort_heading), { menu = true })
                WarmPageSingleChoiceMenu(menu, options, sort, { sort = it; menu = false }, { menu = false })
            }
        }
        Slider(progress, { progress = it }, enabled = checked)
        Row(horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
            WarmPageSecondaryAction(stringResource(R.string.cancel), {
                title = sample; query = ""; checked = true; progress = 0.34f; sort = 0
            }, Modifier.weight(1f))
            WarmPagePrimaryAction(stringResource(R.string.me_save), save, Modifier.weight(1f),
                enabled = title.isNotBlank(), leadingIcon = Icons.Outlined.Check)
        }
    }
}

@Composable
internal fun Feedback() {
    val theme = WarmPageThemeValues
    var tab by rememberSaveable { mutableIntStateOf(1) }
    Column(Modifier.padding(horizontal = theme.components.page.compactGutter),
        verticalArrangement = Arrangement.spacedBy(theme.spacing.two)) {
        WarmPageSectionHeader(stringResource(R.string.showcase_feedback))
        SettingsTabRow(tab, listOf(R.string.showcase_loading, R.string.showcase_empty,
            R.string.showcase_error, R.string.showcase_permission, R.string.showcase_paging)
            .map { stringResource(it) }, { tab = it })
        when (tab) {
            0 -> WarmPageLoadingState(title = stringResource(R.string.library_loading_more))
            1 -> WarmPageEmptyState(stringResource(R.string.showcase_title_empty),
                stringResource(R.string.showcase_body_empty))
            2 -> WarmPageErrorState(stringResource(R.string.showcase_failed), stringResource(R.string.showcase_retry_note),
                retryLabel = stringResource(R.string.retry_action), onRetry = { tab = 0 })
            3 -> WarmPagePermissionGate(stringResource(R.string.showcase_no_access), stringResource(R.string.showcase_no_access_note))
            4 -> WarmPagePaginationError(stringResource(R.string.showcase_failed), stringResource(R.string.retry_action), { tab = 0 })
        }
    }
}

@Composable
internal fun Settings(modifier: Modifier, read: () -> Unit, reset: () -> Unit) {
    val theme = WarmPageThemeValues
    var enabled by rememberSaveable { mutableStateOf(true) }
    var relaxed by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(theme.spacing.two)) {
        WarmSettingsIdentityHeader(stringResource(R.string.showcase_sample), subtitle = stringResource(R.string.showcase_shelf_name),
            avatar = { BrandImage(Modifier.size(theme.components.settings.identityAvatarSize)) })
        WarmSettingsSection(stringResource(R.string.showcase_settings)) {
            WarmSettingsNavigationRow(stringResource(R.string.showcase_chapter), read, icon = Icons.Outlined.BookmarkBorder)
            WarmSettingsDivider(afterIcon = true)
            WarmSettingsValueRow(stringResource(R.string.showcase_version), BuildConfig.VERSION_NAME, icon = Icons.Outlined.Info)
            WarmSettingsSwitchRow(stringResource(R.string.showcase_offline), enabled, { enabled = it })
        }
        WarmSettingsSection(stringResource(R.string.showcase_spacing)) {
            WarmSettingsRadioRow(stringResource(R.string.showcase_normal), !relaxed, { relaxed = false })
            WarmSettingsRadioRow(stringResource(R.string.showcase_loose), relaxed, { relaxed = true })
        }
        WarmSettingsDangerAction(stringResource(R.string.showcase_reset), { confirm = true })
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.showcase_reset_title)) },
        confirmButton = {
            TextButton({ reset(); enabled = true; relaxed = false; confirm = false }) {
                Text(stringResource(R.string.showcase_reset))
            }
        },
        dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
