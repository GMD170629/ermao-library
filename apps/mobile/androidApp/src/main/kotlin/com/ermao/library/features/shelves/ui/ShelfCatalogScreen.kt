package com.ermao.library.features.shelves.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.features.content.AppliedReadingFilter
import com.ermao.library.features.content.BookDisplayAction
import com.ermao.library.features.content.CatalogBookCover
import com.ermao.library.features.content.CatalogBookResults
import com.ermao.library.features.content.model.BookCard
import com.ermao.library.features.shelves.application.ShelfCatalogUiState
import com.ermao.library.features.shelves.application.ShelfLoadState
import com.ermao.library.shared.modules.library.AuthorDisplay
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.LibraryViewMode
import com.ermao.library.shared.modules.library.ReadingStatus
import com.ermao.library.shared.modules.shelf.CreateShelfInput
import com.ermao.library.shared.modules.shelf.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.ShelfCatalogScope
import com.ermao.library.shared.modules.shelf.ShelfErrorKind
import com.ermao.library.shared.modules.shelf.ShelfKind
import com.ermao.library.shared.modules.shelf.catalogPreview
import com.ermao.library.ui.components.WarmPageCatalogHeader
import com.ermao.library.ui.components.WarmPageCatalogTab
import com.ermao.library.ui.components.WarmPageNavigationAction
import com.ermao.library.ui.components.WarmPagePrimaryAction
import com.ermao.library.ui.components.WarmPageScaffold
import com.ermao.library.ui.components.WarmPageSearchField
import com.ermao.library.ui.components.WarmPageSecondaryAction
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
    onSelectSort: (LibrarySort?) -> Unit,
    onSelectViewMode: (LibraryViewMode) -> Unit,
    onApplyFilter: (ReadingStatus?) -> Unit,
    onScrollAnchorChanged: (String?, Int) -> Unit,
    onAddBook: () -> Unit,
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
        actions = when {
            isRoot -> listOf(WarmPageTopBarAction(
                Icons.Default.Add, stringResource(R.string.shelves_create), enabled = ready != null, onClick = openCreate,
            ))
            detail?.kind == ShelfKind.Static -> listOf(WarmPageTopBarAction(
                Icons.Default.Add, stringResource(R.string.shelves_add_book), onClick = onAddBook,
            ))
            else -> emptyList()
        },
        actionContent = {
            if (!isRoot) {
                BookDisplayAction(
                    sort = state.display.sort, viewMode = state.display.viewMode, status = state.status,
                    onSelectSort = onSelectSort, onSelectViewMode = onSelectViewMode, onApplyFilter = onApplyFilter,
                    shelf = true, visible = detail != null && !showsShelves,
                )
            }
        },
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
            if (!isRoot && (detail != null || state.status != null)) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (detail != null) {
                        Text(
                            shelfCountText(detail), style = theme.typography.label, color = theme.colors.textSecondary,
                            modifier = Modifier.padding(
                                horizontal = theme.components.page.compactGutter, vertical = theme.spacing.oneAndHalf,
                            ),
                        )
                        ShelfOfflineAction(detail.id, context)
                    }
                    if (!showsShelves) state.status?.let { status ->
                        AppliedReadingFilter(status) { onApplyFilter(null) }
                    }
                }
            }
            if (!isRoot) HorizontalDivider(color = theme.colors.divider, modifier = Modifier.padding(horizontal = theme.components.page.compactGutter))
            PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh,
                modifier = Modifier.weight(1f)) {
                if (!showsShelves && detail != null && detail.books.isNotEmpty()) {
                    val books = remember(detail.books) {
                        detail.books.map { book ->
                            BookCard(book.id, book.title, AuthorDisplay.label(book.author), book.coverUrl,
                                book.progress.toInt().takeIf { it > 0 })
                        }
                    }
                    CatalogBookResults(
                        works = books, viewMode = state.display.viewMode,
                        repository = repository, context = context,
                        onOpenWork = onOpenBook, isLoadingMore = state.loadingMore,
                        paginationError = state.paginationError?.code,
                        scrollAnchor = state.scrollAnchor, onLoadNextPage = onLoadMore,
                        onScrollAnchorChanged = onScrollAnchorChanged, tagPrefix = "shelf",
                    )
                } else LazyColumn(Modifier.fillMaxSize().padding(horizontal = theme.components.page.compactGutter)) {
                    when (val content = state.content) {
                        ShelfLoadState.Loading -> item {
                            Row(Modifier.fillMaxWidth().padding(theme.spacing.four), horizontalArrangement = Arrangement.Center) {
                                CircularProgressIndicator(Modifier.size(theme.components.controls.loadingIndicatorSize))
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
                        } else item {
                            if (state.status == null) {
                                ShelfMessage(stringResource(R.string.shelves_empty_books), stringResource(R.string.shelves_empty_books_message))
                            } else {
                                ShelfMessage(stringResource(R.string.book_display_none), stringResource(R.string.book_display_none_hint))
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
            style = theme.typography.label,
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
                Text(shelfCountText(shelf), style = theme.typography.label, color = theme.colors.textSecondary)
                if (shelf.kind == ShelfKind.Smart) Text(
                    shelf.description?.takeIf { it.isNotBlank() }
                        ?: stringResource(if (shelf.rulesSupported) R.string.shelves_smart_hint else R.string.shelves_rules_unsupported),
                    style = theme.typography.label, color = theme.colors.textSecondary,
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
        Text(message, style = theme.typography.label, color = theme.colors.textSecondary)
        if (retry != null) WarmPageSecondaryAction(
            label = stringResource(R.string.retry_action),
            leadingIcon = Icons.Outlined.Refresh,
            onClick = retry,
        )
    }
}
