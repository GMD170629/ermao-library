package com.ermao.library.features.content

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.features.content.model.BookCard
import com.ermao.library.features.content.ui.BookGridColumns
import com.ermao.library.features.content.ui.BookGridItem
import com.ermao.library.features.content.ui.BookListItem
import com.ermao.library.features.content.ui.responsiveCoverColumnCount
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.LibraryViewMode
import com.ermao.library.shared.modules.library.application.LibraryScrollAnchor
import com.ermao.library.ui.components.WarmPagePaginationError
import com.ermao.library.ui.components.WarmPagePaginationLoading
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
fun CatalogBookResults(
    works: List<BookCard>,
    viewMode: LibraryViewMode,
    repository: ContentRepository,
    context: ContentRequestContext,
    onOpenWork: (String) -> Unit,
    isLoadingMore: Boolean,
    paginationError: String?,
    scrollAnchor: LibraryScrollAnchor?,
    onLoadNextPage: () -> Unit,
    onScrollAnchorChanged: (String?, Int) -> Unit,
    tagPrefix: String = "library",
    enabled: Boolean = true,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        val initialIndex = works.indexOfFirst { it.id == scrollAnchor?.itemId }.coerceAtLeast(0)
        val offset = if (works.getOrNull(initialIndex)?.id == scrollAnchor?.itemId) scrollAnchor?.offset ?: 0 else 0
        if (viewMode == LibraryViewMode.List || maxWidth < 320.dp || fontScale >= 1.75f) {
            val listState = rememberLazyListState(initialIndex, offset)
            ObserveListState(listState, works, onScrollAnchorChanged, onLoadNextPage, BookCard::id)
            LazyColumn(
                state = listState,
                userScrollEnabled = enabled,
                modifier = Modifier.testTag("$tagPrefix-works-list"),
                contentPadding = PaddingValues(bottom = WarmPageThemeValues.components.page.contentBottomInset),
            ) {
                items(works, key = BookCard::id) { work ->
                    BookListItem(
                        book = work,
                        repository = repository,
                        context = context,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = enabled) { onOpenWork(work.id) }
                            .padding(
                                horizontal = WarmPageThemeValues.components.page.compactGutter,
                                vertical = WarmPageThemeValues.spacing.one,
                            ),
                    )
                }
                if (enabled) paginationFooter(isLoadingMore, paginationError, onLoadNextPage)
            }
        } else {
            val columns = responsiveCoverColumnCount(maxWidth, fontScale)
            val gridState = rememberLazyGridState(initialIndex, offset)
            ObserveGridState(gridState, works, onScrollAnchorChanged, onLoadNextPage)
            LazyVerticalGrid(
                columns = BookGridColumns(columns),
                state = gridState,
                userScrollEnabled = enabled,
                modifier = Modifier.testTag("$tagPrefix-works-grid"),
                contentPadding = PaddingValues(
                    top = WarmPageThemeValues.spacing.two,
                    start = WarmPageThemeValues.components.page.compactGutter,
                    end = WarmPageThemeValues.components.page.compactGutter,
                    bottom = WarmPageThemeValues.components.page.contentBottomInset,
                ),
                horizontalArrangement = Arrangement.spacedBy(WarmPageThemeValues.components.grid.horizontalGap),
                verticalArrangement = Arrangement.spacedBy(WarmPageThemeValues.spacing.two),
            ) {
                items(works, key = BookCard::id) { work ->
                    BookGridItem(
                        work,
                        repository,
                        context,
                        Modifier.clickable(enabled = enabled) { onOpenWork(work.id) },
                    )
                }
                item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                    if (enabled) PaginationFooter(isLoadingMore, paginationError, onLoadNextPage)
                }
            }
        }
    }
}

@Composable
internal fun <T> ObserveListState(
    state: LazyListState,
    items: List<T>,
    onScrollAnchorChanged: (String?, Int) -> Unit,
    onLoadNextPage: () -> Unit,
    id: (T) -> String,
) {
    LaunchedEffect(state, items) {
        snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (index, offset) -> onScrollAnchorChanged(items.getOrNull(index)?.let(id), offset) }
    }
    LaunchedEffect(state, items.size) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { if (items.isNotEmpty() && it >= items.lastIndex - 3) onLoadNextPage() }
    }
}

@Composable
private fun ObserveGridState(
    state: LazyGridState,
    works: List<BookCard>,
    onScrollAnchorChanged: (String?, Int) -> Unit,
    onLoadNextPage: () -> Unit,
) {
    LaunchedEffect(state, works) {
        snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (index, offset) -> onScrollAnchorChanged(works.getOrNull(index)?.id, offset) }
    }
    LaunchedEffect(state, works.size) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { if (works.isNotEmpty() && it >= works.lastIndex - 4) onLoadNextPage() }
    }
}

internal fun androidx.compose.foundation.lazy.LazyListScope.paginationFooter(
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
) = item { PaginationFooter(loading, error, onRetry) }

@Composable
private fun PaginationFooter(loading: Boolean, error: String?, onRetry: () -> Unit) {
    if (!loading && error == null) return
    if (loading) {
        WarmPagePaginationLoading(
            message = stringResource(R.string.library_loading_more),
            modifier = Modifier.testTag("library-pagination"),
        )
    } else {
        WarmPagePaginationError(
            message = stringResource(R.string.library_pagination_error_title),
            retryLabel = stringResource(R.string.retry_action),
            onRetry = onRetry,
            modifier = Modifier.testTag("library-pagination"),
        )
    }
}
