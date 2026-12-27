package com.ermao.library.features.shelves.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.features.shelves.application.ShelfSaveState
import com.ermao.library.shared.modules.shelf.CreateShelfInput
import com.ermao.library.shared.modules.shelf.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.ShelfCatalogScope
import com.ermao.library.shared.modules.shelf.ShelfKind
import com.ermao.library.shared.modules.shelf.catalogEntries
import com.ermao.library.ui.components.LocalWarmPageModalSheetDismiss
import com.ermao.library.ui.components.SettingsLeadingIcon
import com.ermao.library.ui.components.WarmPageActionSheet
import com.ermao.library.ui.components.WarmPageChoice
import com.ermao.library.ui.components.WarmPagePrimaryAction
import com.ermao.library.ui.components.WarmPageSearchField
import com.ermao.library.ui.components.WarmPageSegmentedControl
import com.ermao.library.ui.components.WarmSettingsCheckboxRow
import com.ermao.library.ui.components.WarmSettingsDivider
import com.ermao.library.ui.components.WarmSettingsGroup
import com.ermao.library.ui.components.WarmSettingsNavigationRow
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.NumberFormat

@Composable
internal fun ShelfCreateSheet(
    catalog: List<ShelfCatalogEntry>, saveState: ShelfSaveState,
    onDismiss: () -> Unit, onSubmit: (CreateShelfInput) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var collection by rememberSaveable { mutableStateOf(false) }
    var members by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val memberFocus = remember { FocusRequester() }
    var restoreFocus by remember { mutableStateOf(false) }
    val saving = saveState == ShelfSaveState.Saving
    val theme = WarmPageThemeValues
    val title = stringResource(if (collection) R.string.shelves_new_collection else R.string.shelves_new_shelf)
    val count = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(members.size)
    val selection = stringResource(R.string.shelves_selected, count)
    WarmPageActionSheet(
        title = title, onDismiss = onDismiss, dismissEnabled = !saving,
        closeTag = "shelves-create-close",
    ) {
        val focus = LocalFocusManager.current
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false).testTag("shelves-create-fields"),
                verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
            ) {
                item {
                    WarmPageSegmentedControl(
                        options = listOf(
                            WarmPageChoice(false, stringResource(R.string.tab_shelves), icon = Icons.AutoMirrored.Outlined.LibraryBooks),
                            WarmPageChoice(true, stringResource(R.string.shelves_collections), icon = Icons.Outlined.Folder),
                        ),
                        selected = collection, onSelect = { collection = it }, enabled = !saving,
                        modifier = Modifier.testTag("shelves-create-type"),
                    )
                }
                item {
                    WarmSettingsGroup {
                        ShelfField(
                            name, { name = it }, stringResource(R.string.shelves_name), Icons.Outlined.Title,
                            placeholder = stringResource(R.string.shelves_required),
                            enabled = !saving, modifier = Modifier.testTag("shelves-create-name"),
                        )
                        WarmSettingsDivider(afterIcon = true)
                        ShelfField(
                            description, { description = it }, stringResource(R.string.shelves_description),
                            Icons.AutoMirrored.Outlined.Notes, placeholder = stringResource(R.string.shelves_optional),
                            enabled = !saving, singleLine = false,
                            modifier = Modifier.testTag("shelves-create-description"),
                        )
                    }
                }
                if (collection) item {
                    WarmSettingsGroup {
                        WarmSettingsNavigationRow(
                            title = stringResource(R.string.shelves_choose_members), status = selection,
                            icon = Icons.AutoMirrored.Outlined.LibraryBooks, enabled = !saving,
                            modifier = Modifier.focusRequester(memberFocus).testTag("shelves-create-members"),
                            onClick = {
                                focus.clearFocus()
                                picking = true
                            },
                        )
                    }
                    LaunchedEffect(restoreFocus) {
                        if (restoreFocus) {
                            withFrameNanos { }
                            memberFocus.requestFocus()
                            restoreFocus = false
                        }
                    }
                }
            }
            if (saveState is ShelfSaveState.Failed) {
                Text(
                    stringResource(R.string.shelves_create_failed),
                    style = theme.typography.label, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            WarmPagePrimaryAction(
                label = stringResource(if (collection) R.string.shelves_add_collection else R.string.shelves_add_shelf),
                leadingIcon = Icons.Outlined.Add,
                enabled = name.isNotBlank() && !saving, loading = saving,
                modifier = Modifier.fillMaxWidth().testTag("shelves-create-submit"),
                onClick = {
                    focus.clearFocus()
                    onSubmit(CreateShelfInput(
                        name.trim(), description.trim(),
                        if (collection) ShelfKind.Collection else ShelfKind.Static,
                        if (collection) members else emptyList(),
                    ))
                },
            )
        }
    }
    if (picking) {
        var query by rememberSaveable { mutableStateOf("") }
        val options = remember(catalog, query) { catalogEntries(catalog, ShelfCatalogScope.Shelves, query) }
        val finish = { picking = false; restoreFocus = true }
        WarmPageActionSheet(
            title = stringResource(R.string.shelves_choose_members), parentLabel = title,
            onDismiss = finish, backTag = "shelves-members-back", closeTag = "shelves-members-close",
        ) {
            val dismiss = checkNotNull(LocalWarmPageModalSheetDismiss.current)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
                WarmPageSearchField(
                    value = query, placeholder = stringResource(R.string.shelves_search_members),
                    onValueChange = { query = it }, onClear = { query = "" },
                    clearLabel = stringResource(R.string.clear_action),
                    modifier = Modifier.testTag("shelves-members-search"),
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = theme.spacing.one)) {
                    Text(stringResource(R.string.shelves_available), style = theme.typography.label,
                        color = theme.colors.textSecondary, modifier = Modifier.weight(1f))
                    Text(selection, style = theme.typography.label, color = theme.colors.textSecondary)
                }
                LazyColumn(
                    Modifier.weight(1f, fill = false).clip(RoundedCornerShape(theme.radii.control))
                        .background(theme.colors.textPrimary.copy(alpha = 0.04f)).testTag("shelves-member-list"),
                ) {
                    if (options.isEmpty()) item {
                        Text(stringResource(if (query.isBlank()) R.string.shelves_no_members else R.string.shelves_no_results),
                            style = theme.typography.label,
                            color = theme.colors.textSecondary, modifier = Modifier.fillMaxWidth().padding(theme.spacing.two))
                    }
                    itemsIndexed(options, key = { _, shelf -> shelf.id }) { index, shelf ->
                        if (index > 0) WarmSettingsDivider(afterIcon = true)
                        WarmSettingsCheckboxRow(
                            label = shelf.name, checked = shelf.id in members,
                            icon = if (shelf.kind == ShelfKind.Smart) Icons.Outlined.AutoAwesome else Icons.AutoMirrored.Outlined.LibraryBooks,
                            modifier = Modifier.testTag("shelves-member-${shelf.id}"),
                            onCheckedChange = { checked -> members = if (checked) members + shelf.id else members - shelf.id },
                        )
                    }
                }
                WarmPagePrimaryAction(
                    stringResource(R.string.shelves_done), dismiss, leadingIcon = Icons.Outlined.Check,
                    modifier = Modifier.fillMaxWidth().testTag("shelves-members-done"),
                )
            }
        }
    }
}

@Composable
private fun ShelfField(
    value: String, onChange: (String) -> Unit, label: String, icon: ImageVector,
    placeholder: String, enabled: Boolean, modifier: Modifier, singleLine: Boolean = true,
) {
    val theme = WarmPageThemeValues
    val metrics = theme.components.settings
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 300.dp * LocalDensity.current.fontScale
        BasicTextField(
            value = value, onValueChange = onChange, enabled = enabled, singleLine = singleLine,
            modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
            textStyle = theme.typography.label.copy(
                color = if (enabled) theme.colors.textPrimary else theme.colors.textSecondary,
                textAlign = if (stacked) TextAlign.Start else TextAlign.End,
            ),
            cursorBrush = SolidColor(theme.colors.actionAccent),
            keyboardOptions = KeyboardOptions(imeAction = if (singleLine) ImeAction.Next else ImeAction.Default),
            decorationBox = { inner ->
                val input: @Composable () -> Unit = {
                    if (value.isEmpty()) {
                        Text(placeholder, style = theme.typography.label, color = theme.colors.textSecondary)
                    }
                    inner()
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = metrics.rowMinimumHeight)
                        .padding(horizontal = metrics.horizontalInset, vertical = metrics.verticalInset),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SettingsLeadingIcon(icon, enabled)
                    if (stacked) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
                            Text(label, style = theme.typography.body)
                            Box(Modifier.fillMaxWidth().heightIn(min = theme.spacing.three)) { input() }
                        }
                    } else {
                        Text(label, style = theme.typography.body, modifier = Modifier.weight(0.48f))
                        Box(Modifier.weight(0.52f).padding(start = theme.spacing.one), contentAlignment = Alignment.CenterEnd) {
                            input()
                        }
                    }
                }
            },
        )
    }
}
