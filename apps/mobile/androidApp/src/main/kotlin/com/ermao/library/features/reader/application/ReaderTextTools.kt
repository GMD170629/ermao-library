package com.ermao.library.features.reader.application

import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.ReaderMarks
import com.ermao.library.shared.modules.reader.ReaderNotebookState
import com.ermao.library.shared.modules.reader.ReaderTextAnchor
import com.ermao.library.shared.modules.reader.ReaderNotebook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class ReaderSearchQuery(
    val keyword: String = "",
    val chapterOnly: Boolean = false,
    val caseSensitive: Boolean = false,
    val exact: Boolean = false,
)

internal data class ReaderSearchHit(
    val locatorJson: String,
    val chapter: String,
    val chapterId: String,
    val before: String,
    val quote: String,
    val after: String,
    val pdfAnchor: ReaderTextAnchor? = null,
)

internal enum class ReaderSearchPhase { Idle, Searching, Complete, Cancelled, Failed, NoText, Limit }

internal data class ReaderSearchPage(
    val query: ReaderSearchQuery = ReaderSearchQuery(),
    val hits: List<ReaderSearchHit> = emptyList(),
    val selected: Int? = null,
    val phase: ReaderSearchPhase = ReaderSearchPhase.Idle,
    val pdfError: PdfTextProblem? = null,
)

internal enum class ReaderExcerptAction { Copy, Mark, Write, Edit, Search, Image }

internal data class ReaderExcerptRequest(
    val action: ReaderExcerptAction,
    val value: ReaderAnnotation,
    val id: String? = null,
)

internal data class ReaderNotesSnapshot(
    val book: ReaderNotebookState,
    val canSync: Boolean,
    val failed: Boolean = false,
    val storageFailed: Boolean = false,
)

internal interface ReaderTextTools {
    val edition: String
    val author: String?
    val notes: StateFlow<ReaderNotesSnapshot>
    val search: StateFlow<ReaderSearchPage>
    val request: StateFlow<ReaderExcerptRequest?>
    fun consumeRequest()
    suspend fun lookup(id: String): ReaderAnnotation?
    fun search(query: ReaderSearchQuery, immediate: Boolean)
    fun cancelSearch()
    fun showResults(visible: Boolean)
    fun previewResult(index: Int): Boolean
    fun previewNote(value: ReaderAnnotation): Boolean
    fun clearHistory()
    fun startAnnotation(selection: ReaderAnnotation, writing: Boolean): ReaderExcerptRequest
    fun restyle(id: String, color: String? = null, style: String? = null)
    fun save(id: String, value: ReaderAnnotation): Boolean
    fun remove(ids: List<String>): Boolean
    fun resolve(id: String, keep: Boolean)
    fun synchronize()
    fun bookmarkQuote(locatorJson: String): String?
    fun prepareBookmark(done: () -> Unit)
}

/** A single notebook, search lifecycle and history for either native text surface. */
internal abstract class ReaderBookTextTools(
    private val notebook: ReaderNotebook,
    private val canSync: Boolean,
    override val edition: String,
    override val author: String?,
) : ReaderTextTools {
    protected var scope: CoroutineScope? = null
    private var initialSync: Job? = null
    private var scan: Job? = null
    protected val showMatches = MutableStateFlow(false)
    private fun snapshot() = ReaderNotesSnapshot(notebook.state, canSync, notebook.syncFailed, notebook.storageFailed)
    override val notes = MutableStateFlow(snapshot())
    override val search = MutableStateFlow(ReaderSearchPage())
    override val request = MutableStateFlow<ReaderExcerptRequest?>(null)

    protected abstract fun matches(query: ReaderSearchQuery): Flow<List<ReaderSearchHit>>
    protected open fun searchFailure(error: Exception): PdfTextProblem? = null
    protected abstract fun visit(hit: ReaderSearchHit): Boolean

    protected fun bindTools(parent: CoroutineScope): CoroutineScope {
        val owned = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
        scope = owned
        initialSync = owned.launch { refresh() }
        return owned
    }

    protected fun releaseTools() {
        scope?.cancel()
        scope = null
        request.value = null
    }

    override suspend fun lookup(id: String): ReaderAnnotation? {
        notes.value.book.annotation(id)?.let { return it }
        initialSync?.join()
        return notes.value.book.annotation(id)
    }

    override fun search(query: ReaderSearchQuery, immediate: Boolean) {
        scan?.cancel()
        val searching = query.keyword.isNotBlank()
        search.value = ReaderSearchPage(query, phase = if (searching) ReaderSearchPhase.Searching else ReaderSearchPhase.Idle)
        if (!searching) return
        val results = matches(query)
        scan = scope?.launch {
            if (!immediate) delay(280)
            try {
                if (immediate) remember(query.keyword)
                results.collect { hits ->
                    ensureActive()
                    search.update { it.copy(hits = it.hits + hits) }
                }
                ensureActive()
                search.update { if (it.phase == ReaderSearchPhase.Searching) it.copy(phase = ReaderSearchPhase.Complete) else it }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ensureActive()
                val problem = searchFailure(error)
                search.update { it.copy(phase = ReaderSearchPhase.Failed, pdfError = problem) }
            }
        }
    }

    override fun cancelSearch() {
        scan?.cancel()
        if (search.value.phase == ReaderSearchPhase.Searching) search.update { it.copy(phase = ReaderSearchPhase.Cancelled) }
    }

    override fun showResults(visible: Boolean) {
        showMatches.value = visible || search.value.selected != null
    }

    fun endPreview() {
        search.update { it.copy(selected = null) }
        showMatches.value = false
    }

    override fun previewResult(index: Int): Boolean {
        val hit = search.value.hits.getOrNull(index) ?: return false
        if (!visit(hit)) return false
        remember(search.value.query.keyword)
        showMatches.value = true
        search.update { it.copy(selected = index) }
        return true
    }

    private fun remember(keyword: String) {
        if (notebook.state.history.firstOrNull() != keyword.trim()) {
            notebook.remember(keyword)
            notes.value = snapshot()
        }
    }

    override fun clearHistory() {
        notebook.clearHistory()
        notes.value = snapshot()
    }

    override fun startAnnotation(selection: ReaderAnnotation, writing: Boolean): ReaderExcerptRequest {
        val value = notebook.styledDraft(selection)
        if (!writing) {
            val id = ReaderMarks.newId()
            if (save(id, value)) return ReaderExcerptRequest(ReaderExcerptAction.Mark, value, id)
        }
        return ReaderExcerptRequest(ReaderExcerptAction.Write, value)
    }

    override fun restyle(id: String, color: String?, style: String?) {
        changed(notebook.restyle(id, color, style, System.currentTimeMillis()))
    }

    override fun save(id: String, value: ReaderAnnotation) = changed(notebook.save(id, value))
    override fun remove(ids: List<String>) = changed(notebook.remove(ids))
    override fun resolve(id: String, keep: Boolean) {
        changed(notebook.resolve(id, keep))
    }

    private fun changed(saved: Boolean): Boolean {
        notes.value = snapshot()
        if (saved && canSync && notebook.state.needsSync) scope?.launch { refresh(pull = false) }
        return saved
    }

    override fun synchronize() {
        if (!canSync) return
        scope?.launch { refresh() }
    }

    private suspend fun refresh(pull: Boolean = true) {
        notebook.synchronize(pull = pull)
        notes.value = snapshot()
    }

    override fun consumeRequest() { request.value = null }
}
