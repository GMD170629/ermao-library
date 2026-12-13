package com.ermao.library.features.shelves.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.features.content.CatalogBookCover
import com.ermao.library.features.shelves.application.ShelfCatalogUiState
import com.ermao.library.features.shelves.application.ShelfLoadState
import com.ermao.library.features.shelves.application.ShelfSaveState
import com.ermao.library.shared.modules.library.AuthorDisplay
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.shelf.CreateShelfInput
import com.ermao.library.shared.modules.shelf.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.ShelfCatalogScope
import com.ermao.library.shared.modules.shelf.ShelfErrorKind
import com.ermao.library.shared.modules.shelf.ShelfKind
import com.ermao.library.shared.modules.shelf.catalogPreview
import com.ermao.library.ui.components.LocalWarmPageModalSheetDismiss
import com.ermao.library.ui.components.SettingsTextField
import com.ermao.library.ui.components.WarmPageCatalogHeader
import com.ermao.library.ui.components.WarmPageCatalogTab
import com.ermao.library.ui.components.WarmPageChoice
import com.ermao.library.ui.components.WarmPageModalBottomSheet
import com.ermao.library.ui.components.WarmPageNavigationAction
import com.ermao.library.ui.components.WarmPagePrimaryAction
import com.ermao.library.ui.components.WarmPageScaffold
import com.ermao.library.ui.components.WarmPageSearchField
import com.ermao.library.ui.components.WarmPageSecondaryAction
import com.ermao.library.ui.components.WarmPageSegmentedControl
import com.ermao.library.ui.components.WarmPageTopBarAction
import com.ermao.library.ui.components.WarmPageTopBarRole
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.NumberFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShelfCatalogScreen(
    state: ShelfCatalogUiState,
    isRoot: Boolean,
    repository: ContentRepository,
    context: ContentRequestContext,
    onSearch: (String) -> Unit,
    onScope: (ShelfCatalogScope) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onBack: () -> Unit,
    onOpenShelf: (String) -> Unit,
    onOpenBook: (String) -> Unit,
    onCreate: (CreateShelfInput, (String) -> Unit) -> Unit,
    onClearSaveError: () -> Unit,
) {
    val theme = WarmPageThemeValues
    val ready = state.content as? ShelfLoadState.Ready
    val detail = ready?.detail?.shelf
    val showsShelves = isRoot || detail?.kind == ShelfKind.Collection
    val scopeDescription = stringResource(R.string.shelves_scope)
    var showsCreate by rememberSaveable { mutableStateOf(false) }
    val openCreate = {
        onClearSaveError()
        showsCreate = true
    }
    WarmPageScaffold(
        role = if (isRoot) WarmPageTopBarRole.Root else WarmPageTopBarRole.Detail,
        title = detail?.name ?: stringResource(R.string.tab_shelves),
        navigation = if (isRoot) null else WarmPageNavigationAction(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.shelves_back), onBack),
        actions = listOf(if (isRoot) {
            WarmPageTopBarAction(Icons.Default.Add, stringResource(R.string.shelves_create), enabled = ready != null, onClick = openCreate)
        } else WarmPageTopBarAction(Icons.Default.Refresh, stringResource(R.string.shelves_refresh), onClick = onRefresh)),
        modifier = Modifier.testTag(if (isRoot) "shelves-root" else "shelf-detail"),
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (isRoot) {
                WarmPageCatalogHeader(
                    query = state.query,
                    placeholder = stringResource(R.string.shelves_search),
                    clearLabel = stringResource(R.string.clear_action),
                    onQueryChanged = onSearch,
                    onClearQuery = { onSearch("") },
                    tabs = ShelfCatalogScope.entries.map { WarmPageCatalogTab(it, stringResource(it.label())) },
                    selectedTab = state.scope,
                    onSelectTab = onScope,
                    searchModifier = Modifier.testTag("shelves-search"),
                    tabsModifier = Modifier.semantics { contentDescription = scopeDescription },
                )
            } else if (showsShelves) {
                WarmPageSearchField(
                    value = state.query, placeholder = stringResource(R.string.shelves_search_collection),
                    onValueChange = onSearch, onClear = { onSearch("") }, clearLabel = stringResource(R.string.clear_action),
                    modifier = Modifier.padding(horizontal = theme.components.page.compactGutter).testTag("shelves-search"),
                )
            }
            if (!isRoot && detail != null) {
                Text(shelfCountText(detail), style = theme.typography.callout, color = theme.colors.textSecondary,
                    modifier = Modifier.padding(horizontal = theme.components.page.compactGutter, vertical = theme.spacing.oneAndHalf))
            }
            if (!isRoot) HorizontalDivider(color = theme.colors.divider, modifier = Modifier.padding(horizontal = theme.components.page.compactGutter))
            PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh,
                modifier = Modifier.weight(1f).padding(horizontal = theme.components.page.compactGutter)) {
                LazyColumn(Modifier.fillMaxSize()) {
                    when (val content = state.content) {
                        ShelfLoadState.Loading -> item {
                            Row(Modifier.fillMaxWidth().padding(32.dp), horizontalArrangement = Arrangement.Center) {
                                CircularProgressIndicator(Modifier.size(24.dp))
                            }
                        }
                        is ShelfLoadState.Failed -> item {
                            ShelfMessage(
                                stringResource(if (content.error.kind == ShelfErrorKind.Inaccessible) R.string.shelves_inaccessible else R.string.shelves_error),
                                stringResource(R.string.shelves_error_message), onRefresh,
                            )
                        }
                        is ShelfLoadState.Ready -> if (showsShelves) {
                            val shelves = state.visibleShelves
                            if (shelves.isEmpty()) item {
                                if (isRoot && state.query.isBlank() && state.scope == ShelfCatalogScope.All && content.catalog.isEmpty()) {
                                    FirstShelfPrompt(onCreate = openCreate, modifier = Modifier.fillParentMaxHeight())
                                } else {
                                    ShelfMessage(
                                        stringResource(if (state.query.isBlank()) R.string.shelves_empty else R.string.shelves_no_results),
                                        stringResource(if (state.query.isBlank()) R.string.shelves_empty_message else R.string.shelves_no_results_message),
                                    )
                                }
                            }
                            itemsIndexed(shelves, key = { _, shelf -> shelf.id }) { index, shelf ->
                                ShelfCatalogRow(shelf, content.catalog, repository, context) { onOpenShelf(shelf.id) }
                                if (index < shelves.lastIndex) HorizontalDivider(color = theme.colors.divider)
                            }
                        } else {
                            val page = content.detail
                            val books = page?.shelf?.books.orEmpty()
                            if (books.isEmpty()) item {
                                ShelfMessage(stringResource(R.string.shelves_empty_books), stringResource(R.string.shelves_empty_books_message))
                            }
                            itemsIndexed(books, key = { _, book -> book.id }) { index, book ->
                                Row(
                                    Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpenBook(book.id) }
                                        .padding(vertical = theme.spacing.oneAndHalf),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
                                ) {
                                    CatalogBookCover(book.id, book.title, book.coverUrl, repository, context, Modifier.width(theme.spacing.eight))
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
                                        Text(book.title, style = theme.typography.headline, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                        AuthorDisplay.label(book.author).takeIf(String::isNotEmpty)?.let { Text(it, style = theme.typography.callout, color = theme.colors.textSecondary) }
                                    }
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = theme.colors.textSecondary,
                                        modifier = Modifier.size(theme.components.settings.trailingSlotWidth))
                                }
                                if (index < books.lastIndex) HorizontalDivider(
                                    color = theme.colors.divider,
                                    modifier = Modifier.padding(start = theme.spacing.eight + theme.spacing.oneAndHalf),
                                )
                            }
                            if (page != null && page.page < page.totalPages) item {
                                WarmPageSecondaryAction(
                                    label = stringResource(if (state.paginationError == null) R.string.shelves_load_more else R.string.shelves_load_more_retry),
                                    leadingIcon = if (state.paginationError == null) Icons.Outlined.ExpandMore else Icons.Outlined.Refresh,
                                    onClick = onLoadMore,
                                    enabled = !state.refreshing,
                                    loading = state.loadingMore,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = theme.spacing.oneAndHalf),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (showsCreate && ready != null) ShelfCreateSheet(
        catalog = ready.catalog, saveState = state.saveState,
        onDismiss = { showsCreate = false; onClearSaveError() },
        onSubmit = { input -> onCreate(input) { id -> showsCreate = false; onOpenShelf(id) } },
    )
}

@Composable
private fun FirstShelfPrompt(onCreate: () -> Unit, modifier: Modifier) {
    val theme = WarmPageThemeValues
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = theme.spacing.three),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ShelfIllustration()
        Text(
            text = stringResource(R.string.shelves_first_title),
            style = theme.typography.sectionTitle,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = theme.spacing.two),
        )
        Text(
            text = stringResource(R.string.shelves_first_message),
            style = theme.typography.callout,
            color = theme.colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = theme.spacing.one),
        )
        WarmPagePrimaryAction(
            label = stringResource(R.string.shelves_first_create),
            leadingIcon = Icons.Outlined.Add,
            onClick = onCreate,
            modifier = Modifier.padding(top = theme.spacing.three).testTag("shelves-first-create"),
        )
    }
}

@Composable
private fun ShelfCatalogRow(
    shelf: ShelfCatalogEntry, catalog: List<ShelfCatalogEntry>, repository: ContentRepository,
    context: ContentRequestContext, onClick: () -> Unit,
) {
    val theme = WarmPageThemeValues
    val covers = theme.components.covers
    val gap = theme.spacing.one
    BoxWithConstraints(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = theme.spacing.two),
    ) {
        // Limit artwork to roughly half the row, dropping whole covers on narrow screens.
        val previewCount = if (LocalDensity.current.fontScale > 1.3f) 1 else
            ((maxWidth / 2 + gap) / (covers.groupingCoverWidth + gap)).toInt().coerceAtLeast(1)
        val preview = catalogPreview(shelf, catalog).take(previewCount)
        Row(
            Modifier.fillMaxWidth().heightIn(min = covers.groupingStackHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
                Text(shelf.name, style = theme.typography.headline, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(shelfCountText(shelf), style = theme.typography.callout, color = theme.colors.textSecondary)
                if (shelf.kind == ShelfKind.Smart) Text(
                    shelf.description?.takeIf { it.isNotBlank() }
                        ?: stringResource(if (shelf.rulesSupported) R.string.shelves_smart_hint else R.string.shelves_rules_unsupported),
                    style = theme.typography.caption, color = theme.colors.textSecondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (preview.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.clearAndSetSemantics {}) {
                    preview.forEach { book ->
                        CatalogBookCover(
                            book.id, book.title, book.coverUrl, repository, context,
                            Modifier.width(covers.groupingCoverWidth), managementEnabled = false,
                        )
                    }
                }
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = theme.colors.textSecondary,
                modifier = Modifier.size(theme.components.settings.trailingSlotWidth),
            )
        }
    }
}

@Composable
private fun shelfCountText(shelf: ShelfCatalogEntry): String {
    val locale = LocalConfiguration.current.locales[0]
    val count = NumberFormat.getIntegerInstance(locale).format(shelf.count)
    return stringResource(when (shelf.kind) {
        ShelfKind.Collection -> R.string.shelves_count_collection
        ShelfKind.Smart -> R.string.shelves_count_smart
        ShelfKind.Static -> R.string.shelves_count_books
    }, count)
}

private fun ShelfCatalogScope.label(): Int = when (this) {
    ShelfCatalogScope.All -> R.string.shelves_all
    ShelfCatalogScope.Shelves -> R.string.tab_shelves
    ShelfCatalogScope.Collections -> R.string.shelves_collections
}

@Composable
private fun ShelfMessage(title: String, message: String, retry: (() -> Unit)? = null) {
    val theme = WarmPageThemeValues
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = theme.typography.headline)
        Text(message, style = theme.typography.callout, color = theme.colors.textSecondary)
        if (retry != null) WarmPageSecondaryAction(
            label = stringResource(R.string.retry_action),
            leadingIcon = Icons.Outlined.Refresh,
            onClick = retry,
        )
    }
}

@Composable
private fun ShelfCreateSheet(
    catalog: List<ShelfCatalogEntry>, saveState: ShelfSaveState,
    onDismiss: () -> Unit, onSubmit: (CreateShelfInput) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var collection by rememberSaveable { mutableStateOf(false) }
    var members by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val saving = saveState == ShelfSaveState.Saving
    val theme = WarmPageThemeValues
    WarmPageModalBottomSheet(
        onDismissRequest = onDismiss,
        canDismiss = { !saving },
        skipPartiallyExpanded = true,
    ) {
        val dismiss = checkNotNull(LocalWarmPageModalSheetDismiss.current)
        Column(
            Modifier.fillMaxWidth().imePadding()
                .padding(horizontal = theme.components.page.compactGutter)
                .padding(bottom = theme.spacing.two),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.shelves_create),
                    style = theme.typography.sectionTitle,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                TextButton(
                    onClick = dismiss,
                    enabled = !saving,
                    colors = ButtonDefaults.textButtonColors(contentColor = theme.colors.textSecondary),
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.cancel_action))
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false).testTag("shelves-create-fields"),
                verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
            ) {
                item {
                    WarmPageSegmentedControl(
                        options = listOf(
                            WarmPageChoice(false, stringResource(R.string.tab_shelves)),
                            WarmPageChoice(true, stringResource(R.string.shelves_collections)),
                        ),
                        selected = collection,
                        onSelect = { collection = it },
                        enabled = !saving,
                        showSelectionIcon = true,
                        modifier = Modifier.testTag("shelves-create-type"),
                    )
                }
                item {
                    SettingsTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = stringResource(R.string.shelves_name),
                        enabled = !saving,
                        modifier = Modifier.testTag("shelves-create-name"),
                    )
                }
                item {
                    SettingsTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = stringResource(R.string.shelves_description),
                        enabled = !saving,
                        singleLine = false,
                        modifier = Modifier.testTag("shelves-create-description"),
                    )
                }
                if (collection) {
                    item {
                        Text(
                            stringResource(R.string.shelves_choose_members),
                            style = theme.typography.headline,
                            modifier = Modifier.padding(top = theme.spacing.one).semantics { heading() },
                        )
                    }
                    items(catalog.filter { it.kind != ShelfKind.Collection }, key = { it.id }) { shelf ->
                        val selected = shelf.id in members
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = theme.components.controls.minimumTouchTarget)
                                .toggleable(selected, enabled = !saving, role = Role.Checkbox) { checked ->
                                    members = if (checked) members + shelf.id else members - shelf.id
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
                        ) {
                            Text(shelf.name, modifier = Modifier.weight(1f), style = theme.typography.body)
                            Checkbox(checked = selected, enabled = !saving, onCheckedChange = null)
                        }
                    }
                }
            }
            if (saveState is ShelfSaveState.Failed) {
                Text(
                    stringResource(R.string.shelves_create_failed),
                    style = theme.typography.callout,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            WarmPagePrimaryAction(
                label = stringResource(R.string.shelves_create),
                leadingIcon = Icons.Outlined.Add,
                enabled = name.isNotBlank(),
                loading = saving,
                modifier = Modifier.fillMaxWidth().testTag("shelves-create-submit"),
                onClick = {
                    onSubmit(
                        CreateShelfInput(
                            name.trim(), description.trim(),
                            if (collection) ShelfKind.Collection else ShelfKind.Static,
                            if (collection) members else emptyList(),
                        ),
                    )
                },
            )
        }
    }
}
