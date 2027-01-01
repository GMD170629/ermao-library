package com.ermao.library.features.shelves

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.ermao.library.R
import com.ermao.library.features.content.rememberBookDisplayStore
import com.ermao.library.features.library.LibraryBookPicker
import com.ermao.library.features.shelves.application.ShelfCatalogUiState
import com.ermao.library.features.shelves.application.ShelfCatalogViewModel
import com.ermao.library.features.shelves.application.ShelfSaveState
import com.ermao.library.features.shelves.ui.ShelfCatalogScreen
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.shelf.ShelfCatalogRepository
import com.ermao.library.shared.modules.shelf.ShelfRepository
import com.ermao.library.shared.modules.shelf.ShelfRequestContext
import com.ermao.library.ui.components.WarmPageActionSheet
import java.util.UUID

@Composable
fun ShelfCatalogRoute(
    repository: ShelfCatalogRepository, contentRepository: ContentRepository, context: ContentRequestContext,
    shelfId: String? = null, onUnauthorized: () -> Unit, onBack: () -> Unit,
    onOpenShelf: (String) -> Unit, onOpenBook: (String) -> Unit, onRefreshCatalog: () -> Unit,
    memberships: ShelfRepository, onBookAdded: () -> Unit, membershipRevision: Long = 0L,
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
    var pickingBook by rememberSaveable(visitId) { mutableStateOf(false) }
    ShelfCatalogScreen(current, shelfId == null, contentRepository, context, model::search, model::selectScope,
        { onRefreshCatalog(); model.refresh() }, model::loadMore, onBack, onOpenShelf, onOpenBook, model::create, model::clearSaveError,
        model::selectSort, model::selectViewMode, model::applyFilter, model::updateScrollAnchor,
        onAddBook = { model.clearSaveError(); pickingBook = true },
    )
    if (pickingBook) {
        val saving = current.saveState == ShelfSaveState.Saving
        WarmPageActionSheet(
            title = stringResource(R.string.shelves_add_book), expanded = true,
            dismissEnabled = !saving, onDismiss = { pickingBook = false },
        ) {
            Column {
                if (current.saveState is ShelfSaveState.Failed) {
                    Text(stringResource(R.string.work_shelf_save_failed), color = MaterialTheme.colorScheme.error)
                }
                Box {
                    LibraryBookPicker(contentRepository, context, onUnauthorized, enabled = !saving) { bookId ->
                        model.addBook(memberships, bookId) {
                            pickingBook = false
                            onBookAdded()
                        }
                    }
                    if (saving) CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
            }
        }
    }
}
