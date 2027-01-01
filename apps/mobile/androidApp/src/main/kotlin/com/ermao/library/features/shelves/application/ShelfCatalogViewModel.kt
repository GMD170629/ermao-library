package com.ermao.library.features.shelves.application

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ermao.library.features.content.BookDisplayStore
import com.ermao.library.shared.modules.library.BookDisplayPreference
import com.ermao.library.shared.modules.library.BookDisplayPreferences
import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.LibraryViewMode
import com.ermao.library.shared.modules.library.ReadingStatus
import com.ermao.library.shared.modules.library.application.LibraryScrollAnchor
import com.ermao.library.shared.modules.shelf.CreateShelfInput
import com.ermao.library.shared.modules.shelf.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.ShelfCatalogPage
import com.ermao.library.shared.modules.shelf.ShelfCatalogRepository
import com.ermao.library.shared.modules.shelf.ShelfCatalogScope
import com.ermao.library.shared.modules.shelf.ShelfError
import com.ermao.library.shared.modules.shelf.ShelfErrorKind
import com.ermao.library.shared.modules.shelf.ShelfKind
import com.ermao.library.shared.modules.shelf.ShelfRepository
import com.ermao.library.shared.modules.shelf.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.catalogEntries
import com.ermao.library.shared.modules.shelf.domain.ShelfResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ShelfLoadState {
    data object Loading : ShelfLoadState
    data class Failed(val error: ShelfError) : ShelfLoadState
    data class Ready(val catalog: List<ShelfCatalogEntry>, val detail: ShelfCatalogPage?) : ShelfLoadState
}

sealed interface ShelfSaveState {
    data object Idle : ShelfSaveState
    data object Saving : ShelfSaveState
    data class Failed(val error: ShelfError) : ShelfSaveState
}

data class ShelfCatalogUiState(
    val visitId: String? = null,
    val content: ShelfLoadState = ShelfLoadState.Loading,
    val display: BookDisplayPreference = BookDisplayPreferences.decode(null, shelf = true),
    val status: ReadingStatus? = null,
    val scrollAnchor: LibraryScrollAnchor? = null,
    val scope: ShelfCatalogScope = ShelfCatalogScope.All,
    val queries: Map<ShelfCatalogScope, String> = emptyMap(),
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val paginationError: ShelfError? = null,
    val saveState: ShelfSaveState = ShelfSaveState.Idle,
) {
    val query: String get() = queries[scope].orEmpty()
    val visibleShelves: List<ShelfCatalogEntry> get() {
        val ready = content as? ShelfLoadState.Ready ?: return emptyList()
        return catalogEntries(ready.catalog, scope, query, ready.detail?.shelf?.id)
    }
}

class ShelfCatalogViewModel(
    private val repository: ShelfCatalogRepository,
    private val context: ShelfRequestContext,
    private val shelfId: String?,
    private val displayStore: BookDisplayStore?,
    private val onUnauthorized: () -> Unit,
) : ViewModel() {
    private fun initialState() = ShelfCatalogUiState(
        display = displayStore?.read() ?: BookDisplayPreferences.decode(null, shelf = true),
    )

    private val mutableState = MutableStateFlow(initialState())
    val state = mutableState.asStateFlow()
    private var loadJob: Job? = null
    private var generation = 0
    private var observedRevision: Long? = null
    private var observedMembershipRevision: Long? = null

    init { refresh() }

    fun selectScope(scope: ShelfCatalogScope) = mutableState.update { it.copy(scope = scope) }
    fun search(query: String) = mutableState.update { it.copy(queries = it.queries + (it.scope to query)) }

    // A NavDisplay entry survives a trip to a book, while the activity-scoped model can outlive the entry.
    fun enter(visit: String, revision: Long, membershipRevision: Long = 0L) {
        val previousVisit = state.value.visitId
        val newVisit = previousVisit != null && previousVisit != visit
        val changed = (observedRevision != null && observedRevision != revision) ||
            (observedMembershipRevision != null && observedMembershipRevision != membershipRevision)
        observedRevision = revision
        observedMembershipRevision = membershipRevision
        if (previousVisit != visit) {
            mutableState.value = (if (newVisit) initialState() else state.value).copy(visitId = visit)
        }
        if (newVisit || changed) refresh()
    }

    fun selectSort(sort: LibrarySort?) {
        val display = state.value.display
        if (display.sort == sort || displayStore == null) return
        val next = display.copy(sort = sort)
        mutableState.update { it.copy(display = next) }
        displayStore.save(next)
        load(resetResults = true)
    }

    fun selectViewMode(viewMode: LibraryViewMode) {
        val display = state.value.display
        if (display.viewMode == viewMode || displayStore == null) return
        val next = display.copy(viewMode = viewMode)
        mutableState.update { it.copy(display = next) }
        displayStore.save(next)
    }

    fun applyFilter(status: ReadingStatus?) {
        if (shelfId == null || state.value.status == status) return
        mutableState.update { it.copy(status = status) }
        load(resetResults = true)
    }

    fun updateScrollAnchor(itemId: String?, offset: Int) {
        mutableState.update { it.copy(scrollAnchor = itemId?.let { id -> LibraryScrollAnchor(id, offset) }) }
    }

    fun refresh() = load(resetResults = false)

    private fun load(resetResults: Boolean) {
        loadJob?.cancel()
        val requestGeneration = ++generation
        val snapshot = state.value
        val previous = snapshot.content as? ShelfLoadState.Ready
        mutableState.update {
            it.copy(
                content = if (resetResults) ShelfLoadState.Loading else previous ?: ShelfLoadState.Loading,
                scrollAnchor = if (resetResults) null else it.scrollAnchor,
                refreshing = previous != null && !resetResults,
                loadingMore = false,
                paginationError = null,
            )
        }
        loadJob = viewModelScope.launch {
            suspend fun page(id: String, page: Int) =
                repository.loadPage(context, id, page, snapshot.display.sort, snapshot.status)
            var detail = if (shelfId == null) null else when (val result = page(shelfId, 1)) {
                is ShelfResult.Content -> result.value
                is ShelfResult.Failure -> { fail(result.error, requestGeneration); return@launch }
            }
            // A collection detail carries only one page of members. Search uses the full authorized catalog.
            val catalog = if (detail == null || detail.shelf.kind == ShelfKind.Collection) {
                when (val result = repository.loadCatalog(context)) {
                    is ShelfResult.Content -> result.value
                    is ShelfResult.Failure -> { fail(result.error, requestGeneration); return@launch }
                }
            } else emptyList()
            val lastPage = if (resetResults) 1 else previous?.detail?.page ?: 1
            for (page in 2..lastPage) {
                val current = detail ?: break
                if (page > current.totalPages) break
                when (val result = page(current.shelf.id, page)) {
                    is ShelfResult.Content -> detail = result.value.copy(shelf = result.value.shelf.copy(
                        books = (current.shelf.books + result.value.shelf.books).distinctBy { it.id }))
                    is ShelfResult.Failure -> { fail(result.error, requestGeneration); return@launch }
                }
            }
            if (generation == requestGeneration) mutableState.update {
                it.copy(content = ShelfLoadState.Ready(catalog, detail), refreshing = false)
            }
        }
    }

    fun loadMore() {
        val current = mutableState.value
        val ready = current.content as? ShelfLoadState.Ready ?: return
        val detail = ready.detail ?: return
        if (detail.shelf.kind == ShelfKind.Collection || current.refreshing || current.loadingMore || detail.page >= detail.totalPages) return
        val requestGeneration = generation
        mutableState.update { it.copy(loadingMore = true, paginationError = null) }
        loadJob = viewModelScope.launch {
            val result = repository.loadPage(context, detail.shelf.id, detail.page + 1, current.display.sort, current.status)
            if (requestGeneration != generation) return@launch
            when (result) {
                is ShelfResult.Content -> mutableState.update {
                    val next = result.value
                    it.copy(content = ready.copy(detail = next.copy(shelf = next.shelf.copy(
                        books = (detail.shelf.books + next.shelf.books).distinctBy { book -> book.id },
                    ))), loadingMore = false)
                }
                is ShelfResult.Failure -> {
                    if (result.error.kind in setOf(ShelfErrorKind.Unauthorized, ShelfErrorKind.Inaccessible)) {
                        fail(result.error, requestGeneration)
                    } else mutableState.update { it.copy(loadingMore = false, paginationError = result.error) }
                }
            }
        }
    }

    fun create(input: CreateShelfInput, onCreated: (String) -> Unit) {
        save({ repository.createShelf(context, input) }) { id ->
            refresh()
            onCreated(id)
        }
    }

    fun addBook(memberships: ShelfRepository, bookId: String, onAdded: () -> Unit) {
        val id = shelfId ?: return
        if ((state.value.content as? ShelfLoadState.Ready)?.detail?.shelf?.kind != ShelfKind.Static) return
        save({ memberships.addBook(context, id, bookId) }) { onAdded() }
    }

    private fun <T> save(operation: suspend () -> ShelfResult<T>, onSaved: (T) -> Unit) {
        if (mutableState.value.saveState == ShelfSaveState.Saving) return
        mutableState.update { it.copy(saveState = ShelfSaveState.Saving) }
        viewModelScope.launch {
            when (val result = operation()) {
                is ShelfResult.Content -> {
                    mutableState.update { it.copy(saveState = ShelfSaveState.Idle) }
                    onSaved(result.value)
                }
                is ShelfResult.Failure -> {
                    mutableState.update { it.copy(saveState = ShelfSaveState.Failed(result.error)) }
                    if (result.error.kind == ShelfErrorKind.Unauthorized) onUnauthorized()
                }
            }
        }
    }

    fun clearSaveError() = mutableState.update { if (it.saveState == ShelfSaveState.Saving) it else it.copy(saveState = ShelfSaveState.Idle) }

    private fun fail(error: ShelfError, requestGeneration: Int) {
        if (generation != requestGeneration) return
        mutableState.update { it.copy(content = ShelfLoadState.Failed(error), refreshing = false, loadingMore = false) }
        if (error.kind == ShelfErrorKind.Unauthorized) onUnauthorized()
    }
}
