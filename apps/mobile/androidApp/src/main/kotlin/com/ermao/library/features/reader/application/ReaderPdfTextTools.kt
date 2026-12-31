package com.ermao.library.features.reader.application

import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.ReaderMarks
import com.ermao.library.shared.modules.reader.ReaderNotebook
import com.ermao.library.shared.modules.reader.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.ReaderPdfBox
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfTextPage
import com.ermao.library.shared.modules.reader.pdfTextAnchor
import com.ermao.library.shared.modules.reader.pdfTextBoxes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class PdfTextProblem {
    Blank, Missed, Unavailable, Changed, TooLong;

    companion object {
        fun from(error: Exception?) = when (error?.message) {
            "ASSET_VERSION_CHANGED" -> Changed
            "PDF_TEXT_PAGE_TOO_LONG" -> TooLong
            else -> if (error == null) Blank else Unavailable
        }
    }
}

internal sealed interface PdfTextPanel {
    data object Loading : PdfTextPanel
    data class Missing(val page: Int, val reason: PdfTextProblem) : PdfTextPanel
    data class Selection(val value: ReaderAnnotation) : PdfTextPanel
    data class Translate(val text: String) : PdfTextPanel
    data class Scan(val page: Int) : PdfTextPanel
}

internal data class PdfMark(
    val boxes: List<ReaderPdfBox>, val tint: String, val style: String = "highlight", val noteId: String? = null,
)

/** PDF coordinates stay in the full, unrotated page. Device pixels belong to the navigator only. */
internal class ReaderPdfTextTools(
    notebook: ReaderNotebook, canSync: Boolean, edition: String, author: String?,
    private val pageCount: Int,
    private val pageIndex: () -> Int,
    private val pageName: (Int) -> String,
    val load: suspend (Int) -> ReaderPdfTextPage,
    private val jump: (Int, ReaderPdfPoint) -> Boolean,
    private val redraw: () -> Unit,
) : ReaderBookTextTools(notebook, canSync, edition, author) {
    private val mutablePanel = MutableStateFlow<PdfTextPanel?>(null)
    val panel = mutablePanel.asStateFlow()
    private var selection: Job? = null
    private var annotations: Map<Int, List<PdfMark>> = emptyMap()
    private var results: Map<Int, List<PdfMark>> = emptyMap()
    private var focus: Pair<Int, PdfMark>? = null

    fun bind(parent: CoroutineScope) {
        val owner = bindTools(parent)
        owner.launch {
            notes.map { it.book.notes }.distinctUntilChanged().collectLatest { notes ->
                annotations = withContext(Dispatchers.Default) {
                    notes.mapNotNull { note ->
                        ensureActive()
                        val value = note.value
                        val boxes = pdfTextBoxes(value.anchor, edition, pageCount, value.quote)
                        if (boxes.isEmpty()) return@mapNotNull null
                        value.anchor.spine to PdfMark(boxes, ReaderMarks.tint(value.color), value.style, note.id)
                    }.groupBy({ it.first }, { it.second })
                }
                // A re-synced note can lose its valid anchor while it is being previewed.
                focus?.let { (page, preview) ->
                    if (preview.noteId != null && annotations[page].orEmpty().none {
                        it.noteId == preview.noteId && it.boxes == preview.boxes
                    }) focus = null
                }
                redraw()
            }
        }
        owner.launch {
            combine(search, showMatches) { state, visible -> state.takeIf { visible } }
                .collectLatest { page ->
                    results = withContext(Dispatchers.Default) {
                        page?.hits?.mapIndexedNotNull { index, hit ->
                            ensureActive()
                            val anchor = hit.pdfAnchor ?: return@mapIndexedNotNull null
                            val boxes = pdfTextBoxes(anchor, edition, pageCount, hit.quote)
                            if (boxes.isEmpty()) return@mapIndexedNotNull null
                            anchor.spine to PdfMark(boxes, if (page.selected == index) "#ED7820" else "#EBBD39")
                        }?.groupBy({ it.first }, { it.second }).orEmpty()
                    }
                    redraw()
                }
        }
    }

    fun release() {
        releaseTools()
        mutablePanel.value = null
        annotations = emptyMap()
        results = emptyMap()
        focus = null
    }

    fun marks(page: Int): List<PdfMark> = annotations[page].orEmpty() + results[page].orEmpty() +
        listOfNotNull(focus?.takeIf { it.first == page }?.second)

    fun editAt(page: Int, point: ReaderPdfPoint): Boolean {
        val mark = annotations[page]?.lastOrNull { candidate ->
            candidate.boxes.any { point.x in it.left..it.right && point.y in it.top..it.bottom }
        } ?: return false
        val id = mark.noteId ?: return false
        val value = notes.value.book.annotation(id) ?: return false
        if (value.anchor.spine != page || pdfTextBoxes(value.anchor, edition, pageCount, value.quote) != mark.boxes) return false
        request.value = ReaderExcerptRequest(ReaderExcerptAction.Edit, value, id)
        return true
    }

    fun highlight(page: Int, boxes: List<ReaderPdfBox>, noteId: String? = null) {
        focus = if (boxes.isEmpty()) null else page to PdfMark(boxes, "#459D89", noteId = noteId)
        redraw()
    }

    fun dismiss() {
        selection?.cancel()
        mutablePanel.value = null
        highlight(0, emptyList())
    }

    fun unavailable(page: Int, error: Exception?) {
        mutablePanel.value = PdfTextPanel.Missing(page, PdfTextProblem.from(error))
    }

    fun recognize(page: Int = pageIndex()) {
        dismiss()
        mutablePanel.value = PdfTextPanel.Scan(page)
    }

    fun translate(quote: String) {
        mutablePanel.value = PdfTextPanel.Translate(quote)
    }

    fun act(value: ReaderAnnotation, action: ReaderExcerptAction) {
        dismiss()
        request.value = ReaderExcerptRequest(action, value)
    }

    fun select(page: Int, start: ReaderPdfPoint, end: ReaderPdfPoint) {
        dismiss()
        endPreview()
        selection = scope?.launch {
            mutablePanel.value = PdfTextPanel.Loading
            try {
                val text = load(page)
                val passage = withContext(Dispatchers.Default) { text.select(start, end) }
                ensureActive()
                if (passage == null) {
                    mutablePanel.value = PdfTextPanel.Missing(page,
                        if (text.text.isBlank()) PdfTextProblem.Blank else PdfTextProblem.Missed)
                    return@launch
                }
                val anchor = pdfTextAnchor(edition, page, passage)
                val value = checkNotNull(ReaderMarks.draft(
                    edition, page, passage.start, anchor.locatorJson, passage.quote, pageName(page), System.currentTimeMillis(),
                ))
                highlight(page, passage.boxes)
                mutablePanel.value = PdfTextPanel.Selection(value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                unavailable(page, error)
            }
        }
    }

    override fun searchFailure(error: Exception) = PdfTextProblem.from(error)

    override fun matches(query: ReaderSearchQuery) = flow {
        val active = pageIndex()
        val pages = if (query.chapterOnly) active..active else 0 until pageCount
        var readable = false
        var remaining = ReaderNavigationPolicy.PDF_TEXT_MAX_HITS
        for (index in pages) {
            currentCoroutineContext().ensureActive()
            val page = load(index)
            if (page.text.isBlank()) continue
            readable = true
            val name = pageName(index)
            val hits = withContext(Dispatchers.Default) {
                page.search(query.keyword.trim(), query.caseSensitive, query.exact).take(remaining).map { passage ->
                    ensureActive()
                    val anchor = pdfTextAnchor(edition, index, passage)
                    ReaderSearchHit(
                        anchor.locatorJson, name, index.toString(), passage.before, passage.quote, passage.after, anchor,
                    )
                }
            }
            if (hits.isNotEmpty()) {
                emit(hits)
                remaining -= hits.size
                if (remaining == 0) {
                    currentCoroutineContext().ensureActive()
                    search.update { it.copy(phase = ReaderSearchPhase.Limit) }
                    return@flow
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (!readable) search.update { it.copy(phase = ReaderSearchPhase.NoText) }
    }

    override fun showResults(visible: Boolean) {
        if (!visible) cancelSearch()
        super.showResults(visible)
    }

    private fun visit(page: Int, boxes: List<ReaderPdfBox>): Boolean {
        val first = boxes.firstOrNull() ?: return false
        return jump(page, ReaderPdfPoint((first.left + first.right) / 2, (first.top + first.bottom) / 2))
    }

    override fun visit(hit: ReaderSearchHit): Boolean {
        val anchor = hit.pdfAnchor ?: return false
        return visit(anchor.spine, pdfTextBoxes(anchor, edition, pageCount, hit.quote))
    }

    override fun previewNote(value: ReaderAnnotation): Boolean {
        val boxes = pdfTextBoxes(value.anchor, edition, pageCount, value.quote)
        if (!visit(value.anchor.spine, boxes)) return false
        endPreview()
        val id = notes.value.book.notes.firstOrNull { it.value == value }?.id
        highlight(value.anchor.spine, boxes, id)
        return true
    }

    override fun bookmarkQuote(locatorJson: String): String? = null
    override fun prepareBookmark(done: () -> Unit) = done()
}
