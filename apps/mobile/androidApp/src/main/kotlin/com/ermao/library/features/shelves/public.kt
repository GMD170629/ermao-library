package com.ermao.library.features.shelves

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.ermao.library.features.content.rememberBookDisplayStore
import com.ermao.library.features.shelves.application.ShelfCatalogUiState
import com.ermao.library.features.shelves.application.ShelfCatalogViewModel
import com.ermao.library.features.shelves.ui.ShelfCatalogScreen
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.shelf.ShelfCatalogRepository
import com.ermao.library.shared.modules.shelf.ShelfRequestContext
import java.util.UUID

@Composable
fun ShelfCatalogRoute(
    repository: ShelfCatalogRepository, contentRepository: ContentRepository, context: ContentRequestContext,
    shelfId: String? = null, onUnauthorized: () -> Unit, onBack: () -> Unit,
    onOpenShelf: (String) -> Unit, onOpenBook: (String) -> Unit, onRefreshCatalog: () -> Unit,
    membershipRevision: Long = 0L,
) {
    val visitId = rememberSaveable(context.namespace, shelfId) { UUID.randomUUID().toString() }
    val displayStore = shelfId?.let { rememberBookDisplayStore(context.namespace, it) }
    val model: ShelfCatalogViewModel = viewModel(
        key = "shelves-${context.namespace}-$shelfId",
        factory = viewModelFactory { initializer {
            ShelfCatalogViewModel(repository, ShelfRequestContext(context.profile, context.namespace), shelfId, displayStore, onUnauthorized)
        } },
    )
    val managementRevision = com.ermao.library.features.workmanagement.managementRevision()
    LaunchedEffect(model, visitId, managementRevision, membershipRevision) {
        model.enter(visitId, managementRevision, membershipRevision)
    }
    val state by model.state.collectAsStateWithLifecycle()
    // Do not initialize a new LazyListState from the prior visit's anchor before enter runs.
    val current = if (state.visitId == visitId) state else ShelfCatalogUiState()
    ShelfCatalogScreen(current, shelfId == null, contentRepository, context, model::search, model::selectScope,
        { onRefreshCatalog(); model.refresh() }, model::loadMore, onBack, onOpenShelf, onOpenBook, model::create, model::clearSaveError,
        model::selectSort, model::selectViewMode, model::applyFilter, model::updateScrollAnchor,
    )
}
