package com.ermao.library.features.library.application

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.features.content.model.BookCard
import com.ermao.library.features.content.model.BookDetailContent
import com.ermao.library.features.content.model.ResourceContent
import com.ermao.library.features.content.model.ChapterReadingState
import com.ermao.library.features.content.model.LibraryScope
import com.ermao.library.features.content.model.toCard
import com.ermao.library.features.content.model.toFacetKind
import com.ermao.library.features.content.model.toUiContent
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.modules.library.BookContentReadingOrder
import com.ermao.library.shared.modules.library.BookContentTarget
import com.ermao.library.shared.modules.library.loadBookContentPage
import com.ermao.library.shared.modules.library.BookContentSort
import com.ermao.library.shared.modules.library.BookContentsPage
import com.ermao.library.shared.modules.library.BookContentsQuery
import com.ermao.library.shared.modules.library.BookContentEntry
import com.ermao.library.shared.modules.library.BookResourcePageQuery
import com.ermao.library.shared.modules.library.BookDetailPresentation
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.ContentResult
import com.ermao.library.shared.modules.library.FacetQuery
import com.ermao.library.shared.modules.library.FacetSort
import com.ermao.library.shared.modules.library.ResourceReadingUnitsPage
import com.ermao.library.shared.modules.library.ResourceReadingUnitsQuery
import com.ermao.library.shared.modules.library.domain.Resource
import com.ermao.library.shared.modules.reader.ReaderChapterState
import com.ermao.library.shared.modules.reader.ReaderChapterUnit
import com.ermao.library.shared.modules.reader.ReaderProgressPresentationUpdate
import com.ermao.library.shared.modules.reader.ReaderPositionPresentationSnapshot
import com.ermao.library.shared.modules.reader.ReaderPositionPresentationQuery
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.features.reader.infrastructure.AndroidReaderDeviceIdentity
import com.ermao.library.features.reader.infrastructure.AndroidReaderV5PresentationQuery
import com.ermao.library.shared.modules.shelf.BookShelfSelection
import com.ermao.library.shared.modules.shelf.ShelfErrorKind
import com.ermao.library.shared.modules.shelf.ShelfRepository
import com.ermao.library.shared.modules.shelf.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.ShelfSummary
import com.ermao.library.shared.modules.shelf.domain.ShelfResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val MULTI_DOWNLOAD_ROOT_KEY = "__root__"

data class FacetUiState(
    val facetName: String? = null,
    val books: List<BookCard> = emptyList(),
    val total: Int = 0,
    val page: Int = 0,
    val totalPages: Int = 1,
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val errorCode: String? = null,
    val paginationErrorCode: String? = null,
) {
}

class FacetViewModel(
    private val repository: ContentRepository,
    private val context: ContentRequestContext,
    private val kind: LibraryScope,
    private val facetId: String,
    private val onSessionUnauthorized: () -> Unit,
) : ViewModel() {
    private val mutableUiState = MutableStateFlow(FacetUiState())
    val uiState: StateFlow<FacetUiState> = mutableUiState.asStateFlow()

    private var facetGeneration = 0
    init { load(reset = true) }

    fun refreshAfterManagement() {
        val token = ++facetGeneration
        val lastPage = mutableUiState.value.page.coerceAtLeast(1)
        mutableUiState.update { it.copy(isLoadingMore = true) }
        viewModelScope.launch {
            val books = mutableListOf<com.ermao.library.features.content.model.BookCard>()
            for (page in 1..lastPage) {
                val sort = if (kind == LibraryScope.Series) FacetSort.SeriesIndex else FacetSort.RecentlyRead
                val result = repository.loadFacet(context, FacetQuery(kind.toFacetKind(), facetId, sort, page))
                if (token != facetGeneration) return@launch
                when (result) {
                    is ContentResult.Content -> {
                        books += result.value.books.items.map { it.toCard() }
                        if (page == lastPage || page >= result.value.books.totalPages) {
                            mutableUiState.update { it.copy(facetName = result.value.facet.name,
                                books = books.distinctBy { book -> book.id }, total = result.value.books.total,
                                page = result.value.books.page, totalPages = result.value.books.totalPages,
                                isLoading = false, isLoadingMore = false, errorCode = null, paginationErrorCode = null) }
                            break
                        }
                    }
                    is ContentResult.Failure -> {
                        if (result.error.kind == AppErrorKind.Unauthorized) onSessionUnauthorized()
                        mutableUiState.update { it.copy(isLoadingMore = false, paginationErrorCode = result.error.code) }
                        return@launch
                    }
                }
            }
        }
    }

    fun retry() = load(reset = true)
    fun loadNextPage() = load(reset = false)

    private fun load(reset: Boolean) {
        val current = mutableUiState.value
        if (current.isLoadingMore || (!reset && (current.isLoading || current.page >= current.totalPages))) return
        val token = if (reset) ++facetGeneration else facetGeneration
        val nextPage = if (reset) 1 else current.page + 1
        mutableUiState.update {
            if (reset) it.copy(books = emptyList(), isLoading = true, errorCode = null)
            else it.copy(isLoadingMore = true, paginationErrorCode = null)
        }
        viewModelScope.launch {
            try {
                val facetSort = if (kind == LibraryScope.Series) FacetSort.SeriesIndex else FacetSort.RecentlyRead
                val query = FacetQuery(kind.toFacetKind(), facetId, facetSort, nextPage)
                when (val result = repository.loadFacet(context, query)) {
                    is ContentResult.Content -> {
                        if (token != facetGeneration) return@launch
                        val books = result.value.books.items.map { it.toCard() }
                        mutableUiState.update { state ->
                            state.copy(
                                facetName = result.value.facet.name,
                                books = mergeBooks(if (reset) emptyList() else state.books, books),
                                total = result.value.books.total,
                                page = result.value.books.page,
                                totalPages = result.value.books.totalPages,
                                isLoading = false,
                                isLoadingMore = false,
                                errorCode = null,
                                paginationErrorCode = null,
                            )
                        }
                    }
                    is ContentResult.Failure -> mutableUiState.update {
                        if (result.error.kind == AppErrorKind.Unauthorized) onSessionUnauthorized()
                        if (result.error.kind == AppErrorKind.Forbidden || result.error.kind == AppErrorKind.NotFoundOrUnavailable) {
                            it.copy(books = emptyList(), isLoading = false, isLoadingMore = false, errorCode = "CONTENT_NOT_ACCESSIBLE")
                        } else if (reset) it.copy(books = emptyList(), isLoading = false, errorCode = result.error.code)
                        else it.copy(isLoadingMore = false, paginationErrorCode = result.error.code)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.update {
                    if (reset) it.copy(books = emptyList(), isLoading = false, errorCode = "CONTENT_LOAD_FAILED")
                    else it.copy(isLoadingMore = false, paginationErrorCode = "CONTENT_LOAD_FAILED")
                }
            }
        }
    }

    companion object {
        fun factory(
            repository: ContentRepository,
            context: ContentRequestContext,
            kind: LibraryScope,
            facetId: String,
            onSessionUnauthorized: () -> Unit,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { FacetViewModel(repository, context, kind, facetId, onSessionUnauthorized) }
        }
    }
}

data class WorkDetailUiState(
    val isBookRoot: Boolean = true,
    val rootSourceNodeId: String? = null,
    val isLoading: Boolean = true,
    val content: BookDetailContent? = null,
    val selectedResourceId: String? = null,
    val presentation: BookDetailPresentation = BookDetailPresentation.ContentBrowser,
    val contents: BookContentsPage? = null,
    val contentsSort: BookContentSort = BookContentSort.NameAscending,
    val readingUnits: ResourceReadingUnitsPage? = null,
    val isSurfaceLoading: Boolean = false,
    val surfaceErrorCode: String? = null,
    val errorCode: String? = null,
    val shelfSelection: BookShelfSelection? = null,
    val selectedShelfIds: Set<String> = emptySet(),
    val isShelfPickerVisible: Boolean = false,
    val isLoadingShelves: Boolean = false,
    val isSavingShelves: Boolean = false,
    val shelfErrorCode: String? = null,
    val shelfSaveCompleted: Boolean = false,
    val isMultiDownloadVisible: Boolean = false,
    val multiDownloadScope: DownloadPanelScope? = null,
    val multiDownloadResourceId: String? = null,
    val multiDownloadRootNodeId: String? = null,
    val multiDownloadChildrenByNodeId: Map<String, List<BookContentEntry>> = emptyMap(),
    val multiDownloadDescendantResourceIdsByNodeId: Map<String, Set<String>> = emptyMap(),
    val multiDownloadExpandedNodeIds: Set<String> = emptySet(),
    val multiDownloadLoadingNodeIds: Set<String> = emptySet(),
    val multiDownloadNodeErrorCodes: Map<String, String> = emptyMap(),
    val isMultiDownloadResourcesLoading: Boolean = false,
    val multiDownloadResources: List<ResourceContent> = emptyList(),
    val multiDownloadErrorCode: String? = null,
) {
    val shelves: List<ShelfSummary> get() = shelfSelection?.shelves.orEmpty()
    val canSaveShelves: Boolean get() = isShelfPickerVisible && !isLoadingShelves && !isSavingShelves &&
        shelfErrorCode == null && shelfSelection != null && selectedShelfIds != shelfSelection.initialShelfIds
}

/** The download panel is scoped to the page object that opened it. */
enum class DownloadPanelScope { Book, Directory, Resource }

class WorkDetailViewModel(
    private val repository: ContentRepository,
    private val shelfRepository: ShelfRepository,
    private val context: ContentRequestContext,
    private val appContext: Context,
    private val bookId: String,
    private val onSessionUnauthorized: () -> Unit,
    private val target: BookContentTarget = BookContentTarget.Root,
    private val savedState: SavedStateHandle,
    private val durablePresentationQuery: ReaderPositionPresentationQuery =
        AndroidReaderV5PresentationQuery(appContext.applicationContext),
) : ViewModel() {
    private var shelfRequest: Job? = null
    private val shelfContext = ShelfRequestContext(context.profile, context.namespace)
    private var multiDownloadGeneration = 0L
    private var multiDownloadResourcesJob: Job? = null
    private val multiDownloadFolderJobs = mutableMapOf<String, Job>()
    private val mutableUiState = MutableStateFlow(WorkDetailUiState())
    val uiState: StateFlow<WorkDetailUiState> = mutableUiState.asStateFlow()
    private var loadGeneration = 0
    private var surfaceGeneration = 0
    private val latestProgressUpdatesByResourceId = mutableMapOf<String, ReaderProgressPresentationUpdate>()

    init {
        viewModelScope.launch {
            (appContext as ErmaoLibraryApplication).readerProgressPresentationCenter.updates.collect { update ->
                if (update.namespaceKey == context.presentationKey() && update.bookId == bookId) {
                    val previous = latestProgressUpdatesByResourceId[update.resourceId]
                    if (previous != null && previous.capturedAtEpochMillis > update.capturedAtEpochMillis) return@collect
                    latestProgressUpdatesByResourceId[update.resourceId] = update
                    mutableUiState.update { state ->
                        val current = state.content ?: return@update state
                        val content = latestProgressUpdatesByResourceId.values.sortedBy { it.capturedAtEpochMillis }
                            .fold(current) { result, progress -> result.applying(progress, state.selectedResourceId) }
                        if (content === state.content) return@update state
                        state.copy(content = content)
                    }
                }
            }
        }
        load()
    }

    fun retry() = load()

    fun refresh() = load(showBlockingLoading = false)

    fun refreshAfterReadingStatusChange(resourceId: String) {
        latestProgressUpdatesByResourceId.remove(resourceId)
        load(showBlockingLoading = false)
    }

    fun refreshAfterBookReadingStatusChange() {
        latestProgressUpdatesByResourceId.clear()
        load(showBlockingLoading = false)
    }

    fun selectContentsSort(sort: BookContentSort) {
        mutableUiState.update { it.copy(contentsSort = sort) }
        savedState["contentSort"] = sort.name
        savedState["contentPage"] = 1
        load(showBlockingLoading = false)
    }

    fun selectContentsPage(page: Int) {
        savedState["contentPage"] = page
        load(showBlockingLoading = false)
    }

    fun selectReadingUnitsPage(page: Int) {
        savedState["readingUnitsPage"] = page
        val resourceId = mutableUiState.value.selectedResourceId ?: return
        loadReadingUnits(resourceId, page)
    }

    fun retrySurface() {
        val state = mutableUiState.value
        if (state.presentation == BookDetailPresentation.ResourceDetail) {
            state.selectedResourceId?.let { loadReadingUnits(it, state.readingUnits?.page ?: 1) }
        } else {
            load(showBlockingLoading = false)
        }
    }

    fun openShelfPicker() {
        if (mutableUiState.value.isSavingShelves) return
        shelfRequest?.cancel()
        mutableUiState.update {
            it.copy(
                isShelfPickerVisible = true, isLoadingShelves = true, shelfErrorCode = null,
                shelfSelection = null, selectedShelfIds = emptySet(), shelfSaveCompleted = false,
            )
        }
        shelfRequest = viewModelScope.launch {
            val result = shelfRepository.loadShelves(shelfContext, bookId)
            currentCoroutineContext().ensureActive()
            when (result) {
                is ShelfResult.Content -> mutableUiState.update {
                    it.copy(
                        shelfSelection = result.value,
                        selectedShelfIds = result.value.initialShelfIds,
                        isLoadingShelves = false,
                    )
                }
                is ShelfResult.Failure -> shelfRequestFailed(result)
            }
        }
    }

    private fun shelfRequestFailed(result: ShelfResult.Failure) {
        mutableUiState.update {
            it.copy(isLoadingShelves = false, isSavingShelves = false, shelfErrorCode = result.error.code)
        }
        if (result.error.kind == ShelfErrorKind.Unauthorized) onSessionUnauthorized()
    }

    fun dismissShelfPicker() {
        if (mutableUiState.value.isSavingShelves) return
        shelfRequest?.cancel()
        mutableUiState.update {
            it.copy(
                isShelfPickerVisible = false, isLoadingShelves = false, shelfErrorCode = null,
                shelfSelection = null, selectedShelfIds = emptySet(), shelfSaveCompleted = false,
            )
        }
    }

    fun consumeShelfSaveCompleted() = mutableUiState.update { it.copy(shelfSaveCompleted = false) }

    fun openMultiDownload() {
        cancelMultiDownloadLoads()
        val generation = ++multiDownloadGeneration
        val scope = when (target) {
            BookContentTarget.Root -> DownloadPanelScope.Book
            is BookContentTarget.Directory -> DownloadPanelScope.Directory
            is BookContentTarget.ResourceDetail -> DownloadPanelScope.Resource
        }
        val resourceId = (target as? BookContentTarget.ResourceDetail)?.resourceId
        val resources = mutableUiState.value.content?.resources.orEmpty()
            .filter { resourceId == null || it.id == resourceId }
        mutableUiState.update {
            it.copy(
                isMultiDownloadVisible = true,
                multiDownloadScope = scope,
                multiDownloadResourceId = resourceId,
                multiDownloadRootNodeId = null,
                multiDownloadChildrenByNodeId = emptyMap(),
                multiDownloadDescendantResourceIdsByNodeId = emptyMap(),
                multiDownloadExpandedNodeIds = emptySet(),
                multiDownloadLoadingNodeIds = emptySet(),
                multiDownloadNodeErrorCodes = emptyMap(),
                isMultiDownloadResourcesLoading = true,
                multiDownloadResources = resources,
                multiDownloadErrorCode = null,
            )
        }
        if (scope == DownloadPanelScope.Resource) {
            mutableUiState.update { it.copy(isMultiDownloadResourcesLoading = false) }
        } else {
            loadMultiDownloadResources(generation)
            loadMultiDownloadFolder(sourceNodeId = mutableUiState.value.contents?.currentSourceNodeId, expand = true, generation = generation)
        }
    }

    fun dismissMultiDownload() {
        cancelMultiDownloadLoads()
        multiDownloadGeneration += 1
        mutableUiState.update { it.copy(
            isMultiDownloadVisible = false,
            multiDownloadScope = null,
            multiDownloadResourceId = null,
            multiDownloadRootNodeId = null,
            multiDownloadChildrenByNodeId = emptyMap(),
            multiDownloadDescendantResourceIdsByNodeId = emptyMap(),
            multiDownloadExpandedNodeIds = emptySet(),
            multiDownloadLoadingNodeIds = emptySet(),
            multiDownloadNodeErrorCodes = emptyMap(),
            isMultiDownloadResourcesLoading = false,
            multiDownloadResources = emptyList(),
            multiDownloadErrorCode = null,
        ) }
    }

    fun retryMultiDownload() {
        cancelMultiDownloadLoads()
        val generation = ++multiDownloadGeneration
        val scope = mutableUiState.value.multiDownloadScope
        mutableUiState.update {
            it.copy(
                multiDownloadRootNodeId = null,
                multiDownloadChildrenByNodeId = emptyMap(),
                multiDownloadDescendantResourceIdsByNodeId = emptyMap(),
                multiDownloadExpandedNodeIds = emptySet(),
                multiDownloadLoadingNodeIds = emptySet(),
                multiDownloadNodeErrorCodes = emptyMap(),
                isMultiDownloadResourcesLoading = true,
                multiDownloadErrorCode = null,
            )
        }
        if (scope == DownloadPanelScope.Resource) {
            mutableUiState.update { it.copy(isMultiDownloadResourcesLoading = false) }
        } else {
            loadMultiDownloadResources(generation)
            loadMultiDownloadFolder(sourceNodeId = mutableUiState.value.contents?.currentSourceNodeId, expand = true, generation = generation)
        }
    }

    fun retryMultiDownloadFolder(sourceNodeId: String?) {
        // A folder retry replaces only that folder request. Keep the book
        // resources request alive so a slow resource page cannot be stranded
        // in its loading state.
        val generation = multiDownloadGeneration
        val loadingKey = sourceNodeId ?: MULTI_DOWNLOAD_ROOT_KEY
        val currentState = mutableUiState.value
        val childLoadingKeys = if (sourceNodeId == null) {
            currentState.multiDownloadLoadingNodeIds - MULTI_DOWNLOAD_ROOT_KEY
        } else {
            emptySet()
        }
        if (sourceNodeId == null) cancelMultiDownloadChildLoads()
        mutableUiState.update {
            it.copy(
                // Keep unrelated folder requests visible while replacing one
                // request. Retrying the root cancels child jobs so an old
                // subtree cannot repopulate the refreshed root.
                // Keep the previous tree on screen while the root refreshes;
                // if it fails, the known scope remains usable. A successful
                // root response replaces the tree atomically below.
                multiDownloadLoadingNodeIds = (it.multiDownloadLoadingNodeIds - childLoadingKeys) + loadingKey,
                multiDownloadNodeErrorCodes = if (sourceNodeId == null) emptyMap()
                else it.multiDownloadNodeErrorCodes - loadingKey,
                multiDownloadErrorCode = if (sourceNodeId == null) null else it.multiDownloadErrorCode,
            )
        }
        loadMultiDownloadFolder(
            sourceNodeId = sourceNodeId,
            expand = sourceNodeId != null && sourceNodeId in mutableUiState.value.multiDownloadExpandedNodeIds,
            generation = generation,
        )
    }

    fun toggleMultiDownloadFolder(sourceNodeId: String) {
        val state = mutableUiState.value
        if (sourceNodeId in state.multiDownloadExpandedNodeIds) {
            mutableUiState.update {
                it.copy(multiDownloadExpandedNodeIds = it.multiDownloadExpandedNodeIds - sourceNodeId)
            }
            return
        }
        mutableUiState.update {
            it.copy(multiDownloadExpandedNodeIds = it.multiDownloadExpandedNodeIds + sourceNodeId)
        }
        if (state.multiDownloadChildrenByNodeId[sourceNodeId] == null) {
            loadMultiDownloadFolder(sourceNodeId, expand = true, generation = multiDownloadGeneration)
        }
    }

    fun ensureMultiDownloadFolderLoaded(sourceNodeId: String) {
        val state = mutableUiState.value
        if (state.multiDownloadChildrenByNodeId[sourceNodeId] == null &&
            sourceNodeId !in state.multiDownloadLoadingNodeIds
        ) {
            loadMultiDownloadFolder(sourceNodeId, expand = false, generation = multiDownloadGeneration)
        }
    }

    fun toggleShelf(shelfId: String) = mutableUiState.update { state ->
        if (!state.isShelfPickerVisible || state.isSavingShelves || state.shelfErrorCode != null ||
            state.shelves.none { it.id == shelfId }
        ) state
        else state.copy(selectedShelfIds = state.selectedShelfIds.toMutableSet().apply { if (!add(shelfId)) remove(shelfId) })
    }

    fun saveShelves(onShelfEditFinished: () -> Unit) {
        val state = mutableUiState.value
        val selection = state.shelfSelection ?: return
        if (!state.canSaveShelves || selection.bookId != bookId) return
        mutableUiState.update { it.copy(isSavingShelves = true) }
        shelfRequest = viewModelScope.launch {
            val result = shelfRepository.saveMemberships(shelfContext, selection, state.selectedShelfIds)
            currentCoroutineContext().ensureActive()
            // A lost reply or partial legacy save can also leave retained shelf pages stale.
            if (result !is ShelfResult.Failure || result.error.kind != ShelfErrorKind.Unauthorized) {
                onShelfEditFinished()
            }
            when (result) {
                is ShelfResult.Content -> mutableUiState.update {
                    it.copy(
                        isShelfPickerVisible = false, isSavingShelves = false, shelfSaveCompleted = true,
                        shelfSelection = null, selectedShelfIds = emptySet(),
                    )
                }
                is ShelfResult.Failure -> shelfRequestFailed(result)
            }
        }
    }

    private fun load(showBlockingLoading: Boolean = true) {
        if (!showBlockingLoading && mutableUiState.value.isLoading) return
        val generation = ++loadGeneration
        surfaceGeneration += 1
        val sort = BookContentSort.entries.firstOrNull { it.name == savedState.get<String>("contentSort") }
            ?: mutableUiState.value.contentsSort
        val page = savedState.get<Int>("contentPage")?.coerceAtLeast(1) ?: 1
        mutableUiState.update {
            it.copy(isLoading = showBlockingLoading && it.content == null, isSurfaceLoading = true, errorCode = null)
        }
        viewModelScope.launch {
            try {
                val result = loadBookContentPage(repository, context, bookId, target, sort, page)
                currentCoroutineContext().ensureActive()
                when (result) {
                    is ContentResult.Content -> {
                        if (generation != loadGeneration) return@launch
                        val snapshot = result.value
                        val resourceId = (snapshot.target as? BookContentTarget.ResourceDetail)?.resourceId
                        val base = snapshot.book.toUiContent()
                        val pending = loadDurablePresentations()
                        currentCoroutineContext().ensureActive()
                        if (generation != loadGeneration) return@launch
                        snapshot.contents?.let { directory ->
                            BookContentReadingOrder.remember(
                                context.namespace.serverIdentity, context.namespace.userId, context.namespace.authorizationVersion,
                                bookId, directory.currentSourceNodeId, sort.name, directory.page, directory.pageSize,
                                directory.entries.mapNotNull { it.resourceId },
                            )
                        }
                        val content = applyLocalPresentations(base, resourceId, pending)
                        mutableUiState.update { state ->
                            state.copy(
                                isLoading = false,
                                isSurfaceLoading = false,
                                content = content,
                                isBookRoot = target == BookContentTarget.Root,
                                rootSourceNodeId = snapshot.book.sourceNodeId,
                                selectedResourceId = resourceId,
                                presentation = if (resourceId == null) BookDetailPresentation.ContentBrowser else BookDetailPresentation.ResourceDetail,
                                contents = snapshot.contents ?: state.contents,
                                contentsSort = sort,
                                surfaceErrorCode = null,
                            )
                        }
                        if (resourceId != null) loadReadingUnits(
                            resourceId, savedState.get<Int>("readingUnitsPage")?.coerceAtLeast(1) ?: 1,
                        )
                    }
                    is ContentResult.Failure -> mutableUiState.update {
                        if (generation != loadGeneration) return@update it
                        if (result.error.kind == AppErrorKind.Unauthorized) onSessionUnauthorized()
                        val inaccessible = result.error.kind in setOf(
                            AppErrorKind.Forbidden, AppErrorKind.NotFoundOrUnavailable, AppErrorKind.Gone,
                        )
                        it.copy(
                            isLoading = false,
                            isSurfaceLoading = false,
                            content = if (inaccessible) null else it.content,
                            errorCode = if (inaccessible) "CONTENT_NOT_ACCESSIBLE" else result.error.code,
                            surfaceErrorCode = result.error.code,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                if (generation != loadGeneration) return@launch
                mutableUiState.update {
                    it.copy(
                        isLoading = false,
                        isSurfaceLoading = false,
                        errorCode = "CONTENT_LOAD_FAILED",
                        surfaceErrorCode = "CONTENT_LOAD_FAILED",
                    )
                }
            }
        }
    }

    private suspend fun loadDurablePresentations(): Map<String, ReaderPositionPresentationSnapshot> =
        durablePresentationQuery.load(
            namespace = ReaderSyncNamespace(
                context.namespace.serverIdentity,
                context.namespace.userId,
                context.namespace.authorizationVersion,
            ),
            clientId = AndroidReaderDeviceIdentity(appContext).stableDeviceId(),
            bookIds = setOf(bookId),
        ).associateBy(ReaderPositionPresentationSnapshot::resourceId)

    private fun applyLocalPresentations(
        content: BookDetailContent,
        selectedResourceId: String?,
        pendingPresentationsByResourceId: Map<String, ReaderPositionPresentationSnapshot>,
    ): BookDetailContent {
        val inMemory = latestProgressUpdatesByResourceId.values.map { update ->
            ReaderPositionPresentationSnapshot(
                bookId = update.bookId,
                resourceId = update.resourceId,
                capturedAtEpochMillis = update.capturedAtEpochMillis,
                presentation = update.presentation,
            )
        }
        return (pendingPresentationsByResourceId.values + inMemory)
            .groupBy(ReaderPositionPresentationSnapshot::resourceId)
            .values
            .mapNotNull { values -> values.maxByOrNull(ReaderPositionPresentationSnapshot::capturedAtEpochMillis) }
            .sortedBy(ReaderPositionPresentationSnapshot::capturedAtEpochMillis)
            .fold(content) { current, snapshot -> current.applying(snapshot, selectedResourceId) }
    }

    private fun loadMultiDownloadResources(generation: Long) {
        multiDownloadResourcesJob?.cancel()
        val job = viewModelScope.launch {
            val resources = mutableListOf<Resource>()
            try {
                var pageNumber = 1
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (generation != multiDownloadGeneration) return@launch
                    val result = repository.loadBookResources(
                        context,
                        BookResourcePageQuery(
                            bookId = bookId,
                            page = pageNumber,
                            pageSize = 100,
                        ),
                    )
                    currentCoroutineContext().ensureActive()
                    when (result) {
                        is ContentResult.Content -> {
                            resources += result.value.resources
                            if (pageNumber >= result.value.totalPages) break
                            pageNumber += 1
                        }
                        is ContentResult.Failure -> {
                            if (result.error.kind == AppErrorKind.Unauthorized) onSessionUnauthorized()
                            if (generation == multiDownloadGeneration) {
                                mutableUiState.update {
                                    val knownResources = (resources.map { it.toUiContent() } + it.multiDownloadResources)
                                        .distinctBy(ResourceContent::id)
                                    it.copy(
                                        isMultiDownloadResourcesLoading = false,
                                        multiDownloadErrorCode = result.error.code,
                                        multiDownloadResources = knownResources,
                                    )
                                }
                            }
                            return@launch
                        }
                    }
                }
                if (generation != multiDownloadGeneration) return@launch
                mutableUiState.update { state ->
                    state.copy(
                        multiDownloadResources = resources.map { resource -> resource.toUiContent() },
                        isMultiDownloadResourcesLoading = false,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == multiDownloadGeneration) {
                    mutableUiState.update {
                        val knownResources = (resources.map { it.toUiContent() } + it.multiDownloadResources)
                            .distinctBy(ResourceContent::id)
                        it.copy(
                            isMultiDownloadResourcesLoading = false,
                            multiDownloadErrorCode = "MULTI_DOWNLOAD_RESOURCES_FAILED",
                            multiDownloadResources = knownResources,
                        )
                    }
                }
            }
        }
        multiDownloadResourcesJob = job
        job.invokeOnCompletion {
            if (multiDownloadResourcesJob === job) multiDownloadResourcesJob = null
        }
    }

    private fun loadMultiDownloadFolder(sourceNodeId: String?, expand: Boolean, generation: Long) {
        val loadingKey = sourceNodeId ?: MULTI_DOWNLOAD_ROOT_KEY
        multiDownloadFolderJobs[loadingKey]?.cancel()
        mutableUiState.update {
            it.copy(
                multiDownloadLoadingNodeIds = it.multiDownloadLoadingNodeIds + loadingKey,
                multiDownloadNodeErrorCodes = it.multiDownloadNodeErrorCodes - loadingKey,
                multiDownloadErrorCode = if (sourceNodeId == null) null else it.multiDownloadErrorCode,
            )
        }
        val job = viewModelScope.launch {
            try {
                var firstPage: BookContentsPage? = null
                val entries = mutableListOf<BookContentEntry>()
                var pageNumber = 1
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (generation != multiDownloadGeneration) return@launch
                    val result = repository.loadBookContents(
                        context,
                        BookContentsQuery(
                            bookId = bookId,
                            sourceNodeId = sourceNodeId,
                            sort = BookContentSort.NameAscending,
                            page = pageNumber,
                            pageSize = 200,
                        ),
                    )
                    currentCoroutineContext().ensureActive()
                    when (result) {
                        is ContentResult.Content -> {
                            if (firstPage == null) firstPage = result.value
                            entries += result.value.entries
                            if (pageNumber >= result.value.totalPages) break
                            pageNumber += 1
                        }
                        is ContentResult.Failure -> {
                            if (result.error.kind == AppErrorKind.Unauthorized) onSessionUnauthorized()
                            if (generation != multiDownloadGeneration) return@launch
                            mutableUiState.update {
                                it.copy(
                                    multiDownloadLoadingNodeIds = it.multiDownloadLoadingNodeIds - loadingKey,
                                    multiDownloadNodeErrorCodes = it.multiDownloadNodeErrorCodes + (loadingKey to result.error.code),
                                    multiDownloadErrorCode = if (sourceNodeId == null) result.error.code else it.multiDownloadErrorCode,
                                )
                            }
                            return@launch
                        }
                    }
                }
                if (generation != multiDownloadGeneration) return@launch
                val page = requireNotNull(firstPage)
                val nodeId = page.currentNode.sourceNodeId
                mutableUiState.update { state ->
                    val childrenByNodeId = if (sourceNodeId == null) {
                        mapOf(nodeId to entries)
                    } else {
                        state.multiDownloadChildrenByNodeId + (nodeId to entries)
                    }
                    val descendantResourceIdsByNodeId = if (sourceNodeId == null) {
                        mapOf(nodeId to page.currentResourceIds.toSet())
                    } else {
                        state.multiDownloadDescendantResourceIdsByNodeId +
                            (nodeId to page.currentResourceIds.toSet())
                    }
                    val expandedNodeIds = if (sourceNodeId == null) {
                        if (expand) setOf(nodeId) else emptySet()
                    } else if (expand) {
                        state.multiDownloadExpandedNodeIds + nodeId
                    } else {
                        state.multiDownloadExpandedNodeIds
                    }
                    state.copy(
                        multiDownloadRootNodeId = if (sourceNodeId == null) nodeId else state.multiDownloadRootNodeId ?: nodeId,
                        multiDownloadChildrenByNodeId = childrenByNodeId,
                        multiDownloadDescendantResourceIdsByNodeId = descendantResourceIdsByNodeId,
                        multiDownloadExpandedNodeIds = expandedNodeIds,
                        multiDownloadLoadingNodeIds = state.multiDownloadLoadingNodeIds - loadingKey - nodeId,
                        multiDownloadNodeErrorCodes = state.multiDownloadNodeErrorCodes - loadingKey - nodeId,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == multiDownloadGeneration) mutableUiState.update {
                    it.copy(
                        multiDownloadLoadingNodeIds = it.multiDownloadLoadingNodeIds - loadingKey,
                        multiDownloadNodeErrorCodes = it.multiDownloadNodeErrorCodes + (loadingKey to "MULTI_DOWNLOAD_TREE_FAILED"),
                        multiDownloadErrorCode = if (sourceNodeId == null) "MULTI_DOWNLOAD_TREE_FAILED" else it.multiDownloadErrorCode,
                    )
                }
            }
        }
        multiDownloadFolderJobs[loadingKey] = job
        job.invokeOnCompletion {
            if (multiDownloadFolderJobs[loadingKey] === job) multiDownloadFolderJobs.remove(loadingKey)
        }
    }

    /**
     * A panel owns its metadata requests. Cancelling these jobs prevents a
     * dismissed or superseded panel from keeping repository work alive, while
     * download transfer jobs remain owned by DownloadActionsViewModel.
     */
    private fun cancelMultiDownloadLoads() {
        multiDownloadResourcesJob?.cancel()
        multiDownloadResourcesJob = null
        multiDownloadFolderJobs.values.forEach(Job::cancel)
        multiDownloadFolderJobs.clear()
    }

    private fun cancelMultiDownloadChildLoads() {
        val childKeys = multiDownloadFolderJobs.keys.filter { it != MULTI_DOWNLOAD_ROOT_KEY }
        childKeys.forEach { key -> multiDownloadFolderJobs.remove(key)?.cancel() }
    }

    private fun loadReadingUnits(resourceId: String, page: Int) {
        val generation = ++surfaceGeneration
        mutableUiState.update {
            it.copy(
                presentation = BookDetailPresentation.ResourceDetail,
                selectedResourceId = resourceId,
                isSurfaceLoading = true,
                surfaceErrorCode = null,
            )
        }
        viewModelScope.launch {
            try {
                when (val result = repository.loadResourceReadingUnits(
                    context,
                    ResourceReadingUnitsQuery(bookId, resourceId, page, readingUnitPageSize(resourceId)),
                )) {
                    is ContentResult.Content -> mutableUiState.update { state ->
                        if (generation != surfaceGeneration) state else state.copy(
                            readingUnits = result.value,
                            isSurfaceLoading = false,
                            surfaceErrorCode = null,
                        )
                    }
                    is ContentResult.Failure -> mutableUiState.update {
                        if (generation != surfaceGeneration) it else {
                            if (result.error.kind == AppErrorKind.Unauthorized) onSessionUnauthorized()
                            it.copy(isSurfaceLoading = false, surfaceErrorCode = result.error.code)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.update {
                    if (generation != surfaceGeneration) it else {
                        it.copy(isSurfaceLoading = false, surfaceErrorCode = "RESOURCE_DETAIL_LOAD_FAILED")
                    }
                }
            }
        }
    }

    override fun onCleared() {
        cancelMultiDownloadLoads()
        super.onCleared()
    }

    private fun readingUnitPageSize(resourceId: String): Int =
        when (mutableUiState.value.content?.resources?.firstOrNull { it.id == resourceId }?.readerType?.lowercase()) {
            "comic", "pdf" -> 24
            "audio" -> 100
            else -> 50
        }

    companion object {
        fun factory(
            repository: ContentRepository,
            shelfRepository: ShelfRepository,
            context: ContentRequestContext,
            appContext: Context,
            bookId: String,
            onSessionUnauthorized: () -> Unit,
            target: BookContentTarget = BookContentTarget.Root,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { WorkDetailViewModel(repository, shelfRepository, context, appContext.applicationContext, bookId, onSessionUnauthorized, target, createSavedStateHandle()) }
        }
    }
}

private fun ContentRequestContext.presentationKey(): String =
    "${namespace.serverIdentity}|${namespace.userId}|${namespace.authorizationVersion}"

internal fun BookDetailContent.applying(update: ReaderProgressPresentationUpdate, selectedResourceId: String?): BookDetailContent {
    return applying(
        ReaderPositionPresentationSnapshot(
            bookId = update.bookId,
            resourceId = update.resourceId,
            capturedAtEpochMillis = update.capturedAtEpochMillis,
            presentation = update.presentation,
        ),
        selectedResourceId,
    )
}

internal fun BookDetailContent.applying(
    snapshot: ReaderPositionPresentationSnapshot,
    selectedResourceId: String?,
): BookDetailContent {
    if (book.id != snapshot.bookId) return this
    if (selectedResourceId != snapshot.resourceId) return copy(
        continueResourceId = snapshot.resourceId,
        resources = resources.map { resource ->
            if (resource.id == snapshot.resourceId) {
                resource.copy(
                    progressPercent = snapshot.presentation.displayPercent.toInt().coerceIn(0, 100)
                        .takeIf { snapshot.presentation.displayPercent > 0.0 },
                )
            } else resource
        },
    )
    val units = readingUnits.map {
        ReaderChapterUnit(
            href = it.href,
            sortOrder = it.sortOrder,
            readingOrderPosition = it.readingOrderPosition,
            navigationKey = it.navigationKey,
        )
    }
    val states = com.ermao.library.shared.modules.reader.resolveReaderChapterStatesFromPresentation(
        units,
        snapshot.presentation,
    )
    val progress = snapshot.presentation.displayPercent.toInt().coerceIn(0, 100)
    return copy(
        book = book.copy(progressPercent = progress),
        continueResourceId = snapshot.resourceId,
        resources = resources.map { resource -> if (resource.id == snapshot.resourceId) resource.copy(
            progressPercent = progress.takeIf { snapshot.presentation.displayPercent > 0.0 },
        ) else resource },
        readingUnits = readingUnits.mapIndexed { index, unit ->
            unit.copy(
                progressPercent = progress.takeIf { states.getOrNull(index) == ReaderChapterState.Current },
                readingState = when (states.getOrNull(index)) {
                    ReaderChapterState.Current -> ChapterReadingState.Current
                    ReaderChapterState.Read -> ChapterReadingState.Read
                    else -> ChapterReadingState.Unread
                },
            )
        },
    )
}

private fun mergeBooks(existing: List<BookCard>, incoming: List<BookCard>): List<BookCard> =
    (existing + incoming).associateBy(BookCard::id).values.toList()
