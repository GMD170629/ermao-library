package com.ermao.library.features.content

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SortByAlpha
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.LibraryViewMode
import com.ermao.library.shared.modules.library.ReadingStatus
import com.ermao.library.ui.components.LocalWarmPageModalSheetDismiss
import com.ermao.library.ui.components.SettingsLeadingIcon
import com.ermao.library.ui.components.WarmPageActionSheet
import com.ermao.library.ui.components.WarmPageChoice
import com.ermao.library.ui.components.WarmPageInlineFilter
import com.ermao.library.ui.components.WarmPagePrimaryAction
import com.ermao.library.ui.components.WarmPageSegmentedControl
import com.ermao.library.ui.components.WarmSettingsDivider
import com.ermao.library.ui.components.WarmSettingsGroup
import com.ermao.library.ui.components.WarmSettingsNavigationRow
import com.ermao.library.ui.components.WarmSettingsRadioRow
import com.ermao.library.ui.components.WarmSettingsSwitchRow
import androidx.compose.material.icons.outlined.Download
import com.ermao.library.ui.theme.WarmPageTheme
import com.ermao.library.ui.theme.WarmPageThemeValues

private enum class DisplayChild { Sort, Filter }

/** One display entry for the book library and individual shelves. The parent stays mounted. */
@Composable
fun BookDisplayAction(
    sort: LibrarySort?,
    viewMode: LibraryViewMode,
    status: ReadingStatus?,
    onSelectSort: (LibrarySort?) -> Unit,
    onSelectViewMode: (LibraryViewMode) -> Unit,
    onApplyFilter: (ReadingStatus?) -> Unit,
    shelf: Boolean,
    enabled: Boolean = true,
    visible: Boolean = true,
    downloadedOnly: Boolean = false,
    onDownloadedOnly: ((Boolean) -> Unit)? = null,
) {
    val theme = WarmPageThemeValues
    val trigger = remember { FocusRequester() }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var restoreTrigger by remember { mutableStateOf(false) }
    if (visible) {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.focusRequester(trigger).testTag("book-display")
                .heightIn(min = theme.components.controls.minimumTouchTarget),
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = theme.spacing.one),
        ) {
            val tint = if (enabled) theme.colors.actionAccent else theme.colors.textTertiary
            Row(
                Modifier.background(theme.colors.accentSoft, RoundedCornerShape(theme.radii.control))
                    .padding(horizontal = theme.spacing.oneAndHalf, vertical = theme.spacing.one),
                horizontalArrangement = Arrangement.spacedBy(theme.spacing.half),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Tune, null, Modifier.size(theme.components.settings.iconSize), tint)
                Text(stringResource(R.string.book_display), style = theme.typography.label, color = tint)
            }
        }
    }
    LaunchedEffect(restoreTrigger, visible, enabled) {
        if (restoreTrigger && visible && enabled) {
            withFrameNanos { }
            trigger.requestFocus()
            restoreTrigger = false
        }
    }
    if (!expanded) return
    val title = stringResource(R.string.book_display_options)
    var child by rememberSaveable { mutableStateOf<DisplayChild?>(null) }
    val sortFocus = remember { FocusRequester() }
    val filterFocus = remember { FocusRequester() }
    var returnTo by remember { mutableStateOf<DisplayChild?>(null) }
    val closeChild = {
        returnTo = child
        child = null
    }
    WarmPageActionSheet(
        title = title,
        onDismiss = { expanded = false; restoreTrigger = true },
        closeTag = "book-display-close",
    ) {
        DisplayOptions(
            sort, viewMode, status, onSelectViewMode,
            onSort = { child = DisplayChild.Sort },
            onFilter = { child = DisplayChild.Filter },
            sortFocus, filterFocus, downloadedOnly, onDownloadedOnly,
        )
        LaunchedEffect(returnTo) {
            val target = returnTo ?: return@LaunchedEffect
            withFrameNanos { }
            if (target == DisplayChild.Sort) sortFocus.requestFocus() else filterFocus.requestFocus()
            returnTo = null
        }
    }
    when (child) {
        DisplayChild.Sort -> WarmPageActionSheet(
            title = stringResource(R.string.library_sort_heading), onDismiss = closeChild,
            closeTag = "book-sort-close",
        ) {
            val dismiss = checkNotNull(LocalWarmPageModalSheetDismiss.current)
            Column(Modifier.verticalScroll(rememberScrollState())) {
                WarmSettingsGroup(Modifier.selectableGroup()) {
                    val choices = if (shelf) listOf(null) + LibrarySort.entries else LibrarySort.entries
                    choices.forEachIndexed { index, value ->
                        if (index > 0) WarmSettingsDivider(afterIcon = true)
                        WarmSettingsRadioRow(
                            label = stringResource(value.sortLabel()),
                            selected = value == sort,
                            icon = when (value) {
                                null -> Icons.AutoMirrored.Outlined.Sort
                                LibrarySort.RecentlyAdded -> Icons.Outlined.Schedule
                                LibrarySort.RecentlyRead -> Icons.Outlined.History
                                LibrarySort.Title -> Icons.Outlined.SortByAlpha
                                LibrarySort.Author -> Icons.Outlined.Person
                            },
                            modifier = Modifier.testTag("book-sort-${value?.name ?: "default"}"),
                            onClick = { onSelectSort(value); dismiss() },
                        )
                    }
                }
            }
        }
        DisplayChild.Filter -> BookReadingFilterSheet(
            status, onApplyFilter = { onApplyFilter(it); closeChild() }, onDismiss = closeChild,
        )
        null -> Unit
    }
}

@Composable
private fun DisplayOptions(
    sort: LibrarySort?,
    viewMode: LibraryViewMode,
    status: ReadingStatus?,
    onSelectViewMode: (LibraryViewMode) -> Unit,
    onSort: () -> Unit,
    onFilter: () -> Unit,
    sortFocus: FocusRequester,
    filterFocus: FocusRequester,
    downloadedOnly: Boolean,
    onDownloadedOnly: ((Boolean) -> Unit)?,
) {
    val theme = WarmPageThemeValues
    val metrics = theme.components.settings
    Column(Modifier.verticalScroll(rememberScrollState())) {
        WarmSettingsGroup {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = metrics.horizontalInset)) {
                val labels: @Composable () -> Unit = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingsLeadingIcon(Icons.Outlined.GridView, enabled = true)
                        Text(stringResource(R.string.library_view_heading), style = theme.typography.body)
                    }
                }
                val picker: @Composable (Modifier) -> Unit = { modifier ->
                    WarmPageSegmentedControl(
                        options = listOf(
                            WarmPageChoice(LibraryViewMode.Grid, stringResource(R.string.library_view_grid), icon = Icons.Outlined.GridView),
                            WarmPageChoice(LibraryViewMode.List, stringResource(R.string.library_view_list), icon = Icons.AutoMirrored.Outlined.ViewList),
                        ),
                        selected = viewMode, onSelect = onSelectViewMode,
                        modifier = modifier.testTag("book-display-view"),
                    )
                }
                if (maxWidth < 274.dp * LocalDensity.current.fontScale) {
                    Column(Modifier.padding(top = metrics.verticalInset)) {
                        labels()
                        picker(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = metrics.rowMinimumHeight),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(0.39f)) { labels() }
                        picker(Modifier.weight(0.61f))
                    }
                }
            }
            WarmSettingsDivider(afterIcon = true)
            WarmSettingsNavigationRow(
                stringResource(R.string.library_sort_heading), onSort,
                status = stringResource(sort.sortLabel()), icon = Icons.AutoMirrored.Outlined.Sort,
                modifier = Modifier.focusRequester(sortFocus).testTag("book-display-sort"),
            )
            WarmSettingsDivider(afterIcon = true)
            WarmSettingsNavigationRow(
                stringResource(R.string.library_filter_action), onFilter,
                status = stringResource(status.statusLabel()), icon = Icons.Outlined.FilterList,
                modifier = Modifier.focusRequester(filterFocus).testTag("book-display-filter"),
            )
            if (onDownloadedOnly != null) {
                WarmSettingsDivider(afterIcon = true)
                WarmSettingsSwitchRow(
                    label = stringResource(R.string.offline_filter), checked = downloadedOnly,
                    onCheckedChange = onDownloadedOnly, icon = Icons.Outlined.Download,
                    modifier = Modifier.testTag("book-display-downloaded"),
                )
            }
        }
    }
}

@Composable
internal fun BookReadingFilterSheet(
    status: ReadingStatus?, onApplyFilter: (ReadingStatus?) -> Unit, onDismiss: () -> Unit,
) {
    var applyAfterHide by remember { mutableStateOf<(() -> Unit)?>(null) }
    WarmPageActionSheet(
        title = stringResource(R.string.library_filter_reading),
        onDismiss = { (applyAfterHide ?: onDismiss)() }, modifier = Modifier.testTag("library-filter-sheet"),
        closeTag = "book-filter-close",
    ) {
        val dismiss = checkNotNull(LocalWarmPageModalSheetDismiss.current)
        ReadingFilterOptions(status) { selected ->
            applyAfterHide = { onApplyFilter(selected) }
            dismiss()
        }
    }
}

@Composable
internal fun ReadingFilterOptions(status: ReadingStatus?, onApply: (ReadingStatus?) -> Unit) {
    val theme = WarmPageThemeValues
    var draft by rememberSaveable(status) { mutableStateOf(status) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).testTag("library-filter-scroll")) {
            WarmSettingsGroup(Modifier.selectableGroup()) {
                (listOf(null) + ReadingStatus.entries).forEachIndexed { index, value ->
                    if (index > 0) WarmSettingsDivider(afterIcon = true)
                    WarmSettingsRadioRow(
                        label = stringResource(value.statusLabel()), selected = value == draft,
                        onClick = { draft = value },
                        icon = when (value) {
                            null -> Icons.AutoMirrored.Outlined.LibraryBooks
                            ReadingStatus.Unread -> Icons.Outlined.VisibilityOff
                            ReadingStatus.Reading -> Icons.AutoMirrored.Outlined.MenuBook
                            ReadingStatus.Finished -> Icons.Outlined.CheckCircle
                        },
                        modifier = Modifier.testTag("book-filter-${value?.name ?: "all"}"),
                    )
                }
            }
        }
        WarmPagePrimaryAction(
            label = stringResource(R.string.apply_action), onClick = { onApply(draft) },
            leadingIcon = Icons.Outlined.Check,
            modifier = Modifier.fillMaxWidth().testTag("library-filter-apply"),
        )
    }
}

@Composable
fun AppliedReadingFilter(status: ReadingStatus, onClear: () -> Unit) {
    WarmPageInlineFilter(
        label = stringResource(status.statusLabel()), removeLabel = stringResource(R.string.library_remove_filter),
        onRemove = onClear,
        modifier = Modifier.padding(horizontal = WarmPageThemeValues.components.page.compactGutter)
            .testTag("book-filter-clear"),
    )
}

private fun LibrarySort?.sortLabel() = when (this) {
    null -> R.string.book_display_default_order
    LibrarySort.RecentlyAdded -> R.string.library_sort_recent_added
    LibrarySort.RecentlyRead -> R.string.library_sort_recent_reading
    LibrarySort.Title -> R.string.library_sort_title
    LibrarySort.Author -> R.string.library_sort_author
}

private fun ReadingStatus?.statusLabel() = when (this) {
    null -> R.string.book_display_all
    ReadingStatus.Unread -> R.string.reading_unread
    ReadingStatus.Reading -> R.string.reading_reading
    ReadingStatus.Finished -> R.string.reading_finished
}

@Preview(locale = "zh-rCN", widthDp = 360, showBackground = true)
@Preview(locale = "en", widthDp = 320, fontScale = 1.4f, showBackground = true)
@Composable
private fun DisplayOptionsPreview() {
    WarmPageTheme {
        DisplayOptions(
            LibrarySort.RecentlyRead, LibraryViewMode.List, ReadingStatus.Unread,
            {}, {}, {}, remember { FocusRequester() }, remember { FocusRequester() }, false, {},
        )
    }
}
