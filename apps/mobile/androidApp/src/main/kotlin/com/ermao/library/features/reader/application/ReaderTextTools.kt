package com.ermao.library.features.reader.application

import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.ReaderNotebookState
import kotlinx.coroutines.flow.StateFlow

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
)

internal enum class ReaderSearchPhase { Idle, Searching, Complete, Cancelled, Failed }

internal data class ReaderSearchPage(
    val query: ReaderSearchQuery = ReaderSearchQuery(),
    val hits: List<ReaderSearchHit> = emptyList(),
    val selected: Int? = null,
    val phase: ReaderSearchPhase = ReaderSearchPhase.Idle,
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
    fun save(id: String, value: ReaderAnnotation): Boolean
    fun remove(ids: List<String>): Boolean
    fun resolve(id: String, keep: Boolean)
    fun synchronize()
    fun bookmarkQuote(locatorJson: String): String?
    fun prepareBookmark(done: () -> Unit)
}
