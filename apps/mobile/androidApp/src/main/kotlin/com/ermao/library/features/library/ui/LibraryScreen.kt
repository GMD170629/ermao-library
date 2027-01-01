package com.ermao.library.features.library.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.People
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.ermao.library.R
import com.ermao.library.features.content.AppliedReadingFilter
import com.ermao.library.features.content.BookDisplayAction
import com.ermao.library.features.content.CatalogBookResults
import com.ermao.library.features.content.ObserveListState
import com.ermao.library.features.content.model.BookCard
import com.ermao.library.features.content.model.GroupingCard
import com.ermao.library.features.content.model.LibraryScope
import com.ermao.library.features.content.paginationFooter
import com.ermao.library.features.content.ui.BookCover
import com.ermao.library.features.content.ui.CoverRole
import com.ermao.library.features.library.application.LibraryUiState
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.LibraryViewMode
import com.ermao.library.shared.modules.library.ReadingStatus
import com.ermao.library.shared.modules.library.application.LibraryScrollAnchor
import com.ermao.library.ui.components.WarmPageCatalogHeader
import com.ermao.library.ui.components.WarmPageCatalogTab
import com.ermao.library.ui.components.WarmPageEmptyState
import com.ermao.library.ui.components.WarmPageErrorState
import com.ermao.library.ui.components.WarmPageLoadingState
import com.ermao.library.ui.components.WarmPageMenuOption
import com.ermao.library.ui.components.WarmPagePermissionGate
import com.ermao.library.ui.components.WarmPageScaffold
import com.ermao.library.ui.components.WarmPageSingleChoiceMenu
import com.ermao.library.ui.components.WarmPageToolbarIcon
import com.ermao.library.ui.components.WarmPageTopBarRole
import com.ermao.library.ui.theme.WarmPageThemeValues

@Composable
fun LibraryScreen(
    state: LibraryUiState,
    repository: ContentRepository,
    context: ContentRequestContext,
    onSelectLibrary: (String?) -> Unit,
    onSelectScope: (LibraryScope) -> Unit,
    onQueryChanged: (String) -> Unit,
    onClearQuery: () -> Unit,
    onSelectSort: (LibrarySort) -> Unit,
    onSelectViewMode: (LibraryViewMode) -> Unit,
    onApplyFilter: (ReadingStatus?) -> Unit,
    onOpenWork: (String) -> Unit,
    onOpenFacet: (LibraryScope, String) -> Unit,
    onRetry: () -> Unit,
    onLoadNextPage: () -> Unit,
    onScrollAnchorChanged: (String?, Int) -> Unit,
    modifier: Modifier = Modifier,
    onDownloadedOnly: ((Boolean) -> Unit)? = null,
) {
    val interactionsEnabled = state.current.errorCode != "PERMISSION_REVALIDATING"
    WarmPageScaffold(
        role = WarmPageTopBarRole.Root,
        title = stringResource(R.string.tab_library),
        titleMark = {
            LibraryScopeMenu(state.selectedScope, interactionsEnabled, onSelectScope)
        },
        titleSummary = if (!state.current.isLoading && state.current.errorCode == null) {
            pluralStringResource(state.selectedScope.resultCountResource, state.current.total, state.current.total)
        } else {
            null
        },
        modifier = modifier.testTag("tab-library"),
        actionContent = {
            if (state.selectedScope == LibraryScope.Books) {
                BookDisplayAction(
                    sort = state.current.sort, viewMode = state.current.viewMode,
                    status = state.current.filters.readingStatus,
                    onSelectSort = { sort -> sort?.let(onSelectSort) },
                    onSelectViewMode = onSelectViewMode, onApplyFilter = onApplyFilter,
                    shelf = false, enabled = interactionsEnabled,
                    downloadedOnly = state.current.filters.downloadedOnly, onDownloadedOnly = onDownloadedOnly,
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            WarmPageCatalogHeader(
                query = state.current.query,
                onQueryChanged = onQueryChanged,
                onClearQuery = onClearQuery,
                clearLabel = stringResource(R.string.clear_action),
                placeholder = stringResource(state.selectedScope.searchPlaceholderResource),
                enabled = interactionsEnabled,
                searchModifier = Modifier.testTag("library-search"),
                tabsModifier = Modifier.testTag("library-source-picker"),
                tabs = if (state.selectedScope == LibraryScope.Books) {
                    listOf(WarmPageCatalogTab<String?>(null, stringResource(R.string.library_scope_works))) +
                        state.libraryOptions.map { WarmPageCatalogTab<String?>(it.id, it.name) }
                } else emptyList(),
                selectedTab = state.selectedLibraryId,
                onSelectTab = onSelectLibrary,
            )
            if (state.selectedScope == LibraryScope.Books) {
                if (state.current.filters.downloadedOnly && onDownloadedOnly != null) {
                    com.ermao.library.ui.components.WarmPageInlineFilter(
                        label = stringResource(R.string.offline_filter),
                        removeLabel = stringResource(R.string.library_remove_filter),
                        onRemove = { onDownloadedOnly(false) },
                        modifier = Modifier.padding(horizontal = WarmPageThemeValues.components.page.compactGutter),
                    )
                }
                state.current.filters.readingStatus?.let { status ->
                    AppliedReadingFilter(status) { onApplyFilter(null) }
                }
            }
            Box(Modifier.fillMaxSize()) {
                key(state.selectedScope, state.selectedLibraryId, state.current.sort, state.current.filters) {
                    LibraryResults(
                        state = state,
                        repository = repository,
                        context = context,
                        onOpenWork = onOpenWork,
                        onOpenFacet = onOpenFacet,
                        onClearQuery = onClearQuery,
                        onRetry = onRetry,
                        onLoadNextPage = onLoadNextPage,
                        onScrollAnchorChanged = onScrollAnchorChanged,
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryScopeMenu(selected: LibraryScope, enabled: Boolean, onSelect: (LibraryScope) -> Unit) {
    var expanded by remember(enabled) { mutableStateOf(false) }
    val options = listOf(
        WarmPageMenuOption(LibraryScope.Books, stringResource(R.string.library_scope_books), Icons.Outlined.Book),
        WarmPageMenuOption(LibraryScope.Series, stringResource(R.string.library_scope_series), Icons.Outlined.CollectionsBookmark),
        WarmPageMenuOption(LibraryScope.Authors, stringResource(R.string.library_scope_authors), Icons.Outlined.People),
    )
    val current = options.first { it.value == selected }
    Box {
        WarmPageToolbarIcon(
            icon = requireNotNull(current.leadingIcon),
            label = stringResource(R.string.library_browse, current.label),
            onClick = { expanded = true },
            modifier = Modifier.testTag("library-browse"),
            enabled = enabled,
        )
        WarmPageSingleChoiceMenu(
            expanded = expanded, options = options, selected = selected,
            onSelect = { expanded = false; onSelect(it) },
            onDismiss = { expanded = false },
        )
    }
}

@Composable
internal fun LibraryResults(
    state: LibraryUiState,
    repository: ContentRepository,
    context: ContentRequestContext,
    onOpenWork: (String) -> Unit,
    onOpenFacet: (LibraryScope, String) -> Unit,
    onClearQuery: () -> Unit,
    onRetry: () -> Unit,
    onLoadNextPage: () -> Unit,
    onScrollAnchorChanged: (String?, Int) -> Unit,
    viewMode: LibraryViewMode = state.current.viewMode,
    enabled: Boolean = true,
) {
    val current = state.current
    when {
        current.isLoading -> WarmPageLoadingState(
            title = stringResource(R.string.content_loading_title),
            message = stringResource(R.string.library_loading_message),
        )
        current.errorCode != null && current.works.isEmpty() && current.groups.isEmpty() -> when (current.errorCode) {
            "PERMISSION_REVALIDATING" -> WarmPagePermissionGate(
                title = stringResource(R.string.library_permission_revalidating_title),
                message = stringResource(R.string.library_permission_revalidating_message),
            )
            "CONTENT_NOT_ACCESSIBLE" -> WarmPageErrorState(
                title = stringResource(R.string.work_unavailable_title),
                message = stringResource(R.string.work_unavailable_message),
            )
            else -> WarmPageErrorState(
                title = stringResource(R.string.content_error_title),
                message = stringResource(R.string.content_error_message),
                retryLabel = stringResource(R.string.retry_action),
                onRetry = onRetry.takeIf { enabled },
            )
        }
        current.works.isEmpty() && current.groups.isEmpty() -> WarmPageEmptyState(
            title = stringResource(
                when (state.selectedScope) {
                    LibraryScope.Books -> R.string.library_empty_works_title
                    LibraryScope.Series -> R.string.library_empty_series_title
                    LibraryScope.Authors -> R.string.library_empty_authors_title
                },
            ),
            message = stringResource(R.string.library_empty_message),
            actionLabel = stringResource(R.string.clear_search_action).takeIf { current.query.isNotBlank() },
            onAction = onClearQuery.takeIf { enabled && current.query.isNotBlank() },
        )
        state.selectedScope == LibraryScope.Books -> CatalogBookResults(
            current.works,
            viewMode,
            repository,
            context,
            onOpenWork,
            current.isLoadingMore,
            current.paginationErrorCode,
            current.scrollAnchor,
            onLoadNextPage,
            onScrollAnchorChanged,
            enabled = enabled,
        )
        else -> GroupingResults(
            current.groups,
            state.selectedScope,
            repository,
            context,
            onOpenFacet,
            current.isLoadingMore,
            current.paginationErrorCode,
            current.scrollAnchor,
            onLoadNextPage,
            onScrollAnchorChanged,
        )
    }
}

@Composable
private fun GroupingResults(
    groups: List<GroupingCard>,
    scope: LibraryScope,
    repository: ContentRepository,
    context: ContentRequestContext,
    onOpenFacet: (LibraryScope, String) -> Unit,
    isLoadingMore: Boolean,
    paginationError: String?,
    scrollAnchor: LibraryScrollAnchor?,
    onLoadNextPage: () -> Unit,
    onScrollAnchorChanged: (String?, Int) -> Unit,
) {
    val initialIndex = groups.indexOfFirst { it.id == scrollAnchor?.itemId }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialIndex, scrollAnchor?.offset ?: 0)
    ObserveListState(listState, groups, onScrollAnchorChanged, onLoadNextPage) { it.id }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(
            horizontal = WarmPageThemeValues.components.page.compactGutter,
            vertical = WarmPageThemeValues.spacing.one,
        ),
    ) {
        items(groups, key = GroupingCard::id) { group ->
            GroupingRow(group, scope, repository, context, Modifier.clickable { onOpenFacet(scope, group.id) })
            HorizontalDivider(
                thickness = WarmPageThemeValues.components.dividerThickness,
                color = WarmPageThemeValues.colors.divider,
            )
        }
        paginationFooter(isLoadingMore, paginationError, onLoadNextPage)
    }
}

@Composable
private fun GroupingRow(
    group: GroupingCard,
    scope: LibraryScope,
    repository: ContentRepository,
    context: ContentRequestContext,
    modifier: Modifier = Modifier,
) {
    val theme = WarmPageThemeValues
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = theme.components.controls.minimumTouchTarget)
            .padding(vertical = theme.spacing.oneAndHalf),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(theme.spacing.two),
    ) {
        GroupingCoverStack(group.representativeBooks, repository, context)
        Column(Modifier.weight(1f)) {
            Text(group.name, style = theme.typography.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val representativeAuthor = group.representativeBooks.firstOrNull()?.author?.trim().orEmpty()
            val summary = if (scope == LibraryScope.Series && representativeAuthor.isNotEmpty()) {
                pluralStringResource(
                    R.plurals.library_group_summary,
                    group.bookCount,
                    representativeAuthor,
                    group.bookCount,
                )
            } else {
                pluralStringResource(R.plurals.library_group_work_count, group.bookCount, group.bookCount)
            }
            Text(summary, style = theme.typography.label, color = theme.colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = theme.colors.textTertiary,
            modifier = Modifier.size(theme.components.settings.trailingSlotWidth))
    }
}

@Composable
private fun GroupingCoverStack(
    works: List<BookCard>,
    repository: ContentRepository,
    context: ContentRequestContext,
) {
    val theme = WarmPageThemeValues
    Row(horizontalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
        works.take(if (LocalDensity.current.fontScale > 1.3f) 1 else 3).forEach { work ->
            BookCover(
                work,
                repository,
                context,
                CoverRole.Compact,
                Modifier.width(theme.components.covers.groupingCoverWidth),
                managementEnabled = false,
            )
        }
    }
}

private val LibraryScope.searchPlaceholderResource: Int
    get() = when (this) {
        LibraryScope.Books -> R.string.library_search_works_placeholder
        LibraryScope.Series -> R.string.library_search_series_placeholder
        LibraryScope.Authors -> R.string.library_search_authors_placeholder
    }

private val LibraryScope.resultCountResource: Int
    get() = when (this) {
        LibraryScope.Books -> R.plurals.library_result_count_works
        LibraryScope.Series -> R.plurals.library_result_count_series
        LibraryScope.Authors -> R.plurals.library_result_count_authors
    }
