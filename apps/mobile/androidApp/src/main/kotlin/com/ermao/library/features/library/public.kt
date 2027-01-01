package com.ermao.library.features.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ermao.library.R
import com.ermao.library.features.content.rememberBookDisplayStore
import com.ermao.library.features.library.application.LibraryViewModel
import com.ermao.library.features.library.ui.LibraryResults
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.LibraryViewMode
import com.ermao.library.ui.components.WarmPageSearchField
import com.ermao.library.ui.theme.WarmPageThemeValues

@Composable
fun LibraryBookPicker(
    repository: ContentRepository, context: ContentRequestContext,
    onUnauthorized: () -> Unit, enabled: Boolean, onSelect: (String) -> Unit,
) {
    val model: LibraryViewModel = viewModel(
        key = "book-picker-${context.namespace}",
        factory = LibraryViewModel.factory(repository, context, rememberBookDisplayStore(context.namespace), onUnauthorized),
    )
    val state by model.uiState.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        WarmPageSearchField(
            value = state.current.query, placeholder = stringResource(R.string.library_search_works_placeholder),
            onValueChange = model::updateQuery, onClear = model::clearQuery,
            clearLabel = stringResource(R.string.clear_action),
            enabled = enabled,
            modifier = Modifier.padding(horizontal = WarmPageThemeValues.components.page.compactGutter),
        )
        LibraryResults(
            state = state, repository = repository, context = context,
            viewMode = LibraryViewMode.List, enabled = enabled,
            onOpenWork = onSelect, onOpenFacet = { _, _ -> }, onClearQuery = model::clearQuery,
            onRetry = model::retry, onLoadNextPage = model::loadNextPage,
            onScrollAnchorChanged = model::updateScrollAnchor,
        )
    }
}
