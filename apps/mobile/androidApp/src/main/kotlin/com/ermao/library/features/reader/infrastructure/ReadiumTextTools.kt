@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.ermao.library.features.reader.infrastructure

import android.content.Context
import android.graphics.Color
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import com.ermao.library.R
import com.ermao.library.features.reader.application.ReaderExcerptAction
import com.ermao.library.features.reader.application.ReaderExcerptRequest
import com.ermao.library.features.reader.application.ReaderNotesSnapshot
import com.ermao.library.features.reader.application.ReaderSearchPage
import com.ermao.library.features.reader.application.ReaderSearchPhase
import com.ermao.library.features.reader.application.ReaderSearchQuery
import com.ermao.library.features.reader.application.ReaderTextTools
import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.ReaderDocumentPresentation
import com.ermao.library.shared.modules.reader.ReaderMarks
import com.ermao.library.shared.modules.reader.ReaderNotebook
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication

internal class ReadiumTextTools(
    private val context: Context,
    private val publication: Publication,
    private val notebook: ReaderNotebook,
    private val canSync: Boolean,
    override val edition: String,
    override val author: String?,
    private val currentChapter: () -> ReaderTocEntry?,
    private val chapters: suspend () -> Collection<ReaderTocEntry>,
    private val indexOfHref: (String) -> Int?,
    private val jump: (Locator) -> Boolean,
) : ReaderTextTools, ActionMode.Callback, DecorableNavigator.Listener {
    private var navigator: EpubNavigatorFragment? = null
    private var scope: CoroutineScope? = null
    private var initialSync: Job? = null
    private var scan: Job? = null
    private var focusJob: Job? = null
    private val showMatches = MutableStateFlow(false)
    private fun snapshot() = ReaderNotesSnapshot(notebook.state, canSync, notebook.syncFailed, notebook.storageFailed)
    override val notes = MutableStateFlow(snapshot())
    override val search = MutableStateFlow(ReaderSearchPage())
    override val request = MutableStateFlow<ReaderExcerptRequest?>(null)
    var bookmarkLocator: Locator? = null
        private set

    fun bind(parent: CoroutineScope, active: EpubNavigatorFragment) {
        navigator = active
        val owned = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
        scope = owned
        active.addDecorationListener(NOTE_MARKS, this)
        owned.launch {
            notes.map { it.book.notes }.distinctUntilChanged().collectLatest { marks ->
                val items = withContext(Dispatchers.Default) {
                    marks.mapNotNull { note ->
                        val locator = publication.locateNote(note.value, edition, indexOfHref) ?: return@mapNotNull null
                        Decoration(note.id, locator, note.value.decorationStyle())
                    }
                }
                active.applyDecorations(items, NOTE_MARKS)
            }
        }
        owned.launch {
            combine(search, showMatches) { page, visible ->
                if (visible) page.hits else emptyList()
            }.distinctUntilChanged().collectLatest { hits ->
                val items = withContext(Dispatchers.Default) {
                    hits.mapIndexedNotNull { index, hit ->
                        ensureActive()
                        val locator = textLocator(hit.locatorJson) ?: return@mapIndexedNotNull null
                        Decoration("match-$index", locator, Decoration.Style.Highlight(Color.rgb(235, 189, 57)))
                    }
                }
                active.applyDecorations(items, SEARCH_MARKS)
            }
        }
        owned.launch {
            search.map { page -> page.selected?.let(page.hits::getOrNull) }.distinctUntilChanged().collectLatest { hit ->
                val mark = hit?.let { textLocator(it.locatorJson) }?.let {
                    Decoration("active", it, Decoration.Style.Highlight(Color.rgb(237, 120, 32), isActive = true))
                }
                active.applyDecorations(listOfNotNull(mark), ACTIVE_MATCH)
            }
        }
        initialSync = owned.launch { refresh() }
    }

    override suspend fun lookup(id: String): ReaderAnnotation? {
        notes.value.book.notes.firstOrNull { it.id == id }?.let { return it.value }
        initialSync?.join()
        return notes.value.book.notes.firstOrNull { it.id == id }?.value
    }

    fun release() {
        scope?.cancel()
        scope = null
        navigator?.removeDecorationListener(this)
        navigator = null
        request.value = null
    }

    override fun search(query: ReaderSearchQuery, immediate: Boolean) {
        scan?.cancel()
        val searching = query.keyword.isNotBlank()
        search.value = ReaderSearchPage(query, phase = if (searching) ReaderSearchPhase.Searching else ReaderSearchPhase.Idle)
        if (!searching) return
        val href = navigator?.currentLocator?.value?.href?.toString() ?: return
        val current = currentChapter()
        scan = scope?.launch {
            if (!immediate) delay(280)
            try {
                if (immediate) remember(query.keyword)
                val entries = chapters()
                val spine = indexOfHref(href) ?: error("Missing active resource")
                publication.findText(query, spine, current ?: currentChapter(), entries, indexOfHref) { index ->
                    context.getString(R.string.reader_notes_section).replace("{index}", index.toString())
                }.collect { hits ->
                    ensureActive()
                    search.update { it.copy(hits = it.hits + hits) }
                }
                ensureActive()
                search.update { it.copy(phase = ReaderSearchPhase.Complete) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                ensureActive()
                search.update { it.copy(phase = ReaderSearchPhase.Failed) }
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
        val locator = textLocator(hit.locatorJson) ?: return false
        if (!jump(locator)) return false
        remember(search.value.query.keyword)
        showMatches.value = true
        search.update { it.copy(selected = index) }
        return true
    }

    override fun previewNote(value: ReaderAnnotation): Boolean {
        val locator = publication.locateNote(value, edition, indexOfHref) ?: return false
        if (!jump(locator)) return false
        focus(locator)
        return true
    }

    fun focus(locator: Locator) {
        endPreview()
        focusJob?.cancel()
        focusJob = scope?.launch {
            val active = navigator ?: return@launch
            active.applyDecorations(listOf(Decoration("focus", locator, ReaderLine("#459D89", "focus"))), READER_FOCUS)
            delay(2200)
            active.applyDecorations(emptyList(), READER_FOCUS)
        }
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

    override fun onDecorationActivated(event: DecorableNavigator.OnActivatedEvent): Boolean {
        val note = notebook.state.notes.firstOrNull { it.id == event.decoration.id } ?: return false
        request.value = ReaderExcerptRequest(ReaderExcerptAction.Edit, note.value, note.id)
        return true
    }

    private val actions = linkedMapOf(
        R.string.reader_notes_copy to ReaderExcerptAction.Copy,
        R.string.reader_notes_mark to ReaderExcerptAction.Mark,
        R.string.reader_notes_note to ReaderExcerptAction.Write,
        R.string.reader_notes_search_in to ReaderExcerptAction.Search,
        R.string.reader_notes_image to ReaderExcerptAction.Image,
    )

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        actions.keys.forEachIndexed { index, id ->
            menu.add(Menu.NONE, id, index, id).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
        menu.add(Menu.NONE, android.R.id.selectAll, actions.size, android.R.string.selectAll)
        return true
    }

    override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
    override fun onDestroyActionMode(mode: ActionMode) = Unit

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        val active = navigator ?: return false
        if (item.itemId == android.R.id.selectAll) {
            scope?.launch { active.evaluateJavascript("window.getSelection().selectAllChildren(document.body)") }
            return true
        }
        val action = actions[item.itemId] ?: return false
        scope?.launch {
            val draft = selectedExcerpt() ?: return@launch
            mode.finish()
            active.clearSelection()
            request.value = ReaderExcerptRequest(action, draft)
        }
        return true
    }

    internal suspend fun selectedExcerpt(): ReaderAnnotation? {
        val active = navigator ?: return null
        val selected = active.currentSelection()?.locator ?: return null
        val spine = indexOfHref(selected.href.toString()) ?: return null
        val (locator, offset) = active.quoted(selected, true)
        val chapter = currentChapter()?.title ?: locator.title
            ?: context.getString(R.string.reader_notes_section).replace("{index}", (spine + 1).toString())
        return ReaderMarks.draft(
            edition, spine, offset, locator.toJSON().toString(), locator.text.highlight ?: return null,
            chapter, System.currentTimeMillis(),
        )
    }

    override fun bookmarkQuote(locatorJson: String): String? = textLocator(locatorJson)?.text?.highlight

    override fun prepareBookmark(done: () -> Unit) {
        val active = navigator ?: return done()
        scope?.launch {
            val location = active.currentLocator.value
            val (quoted, _) = active.quoted(location, false)
            if (active.currentLocator.value.href != location.href) return@launch
            bookmarkLocator = quoted.takeUnless { it === location }
            try { done() } finally { bookmarkLocator = null }
        }
    }

    private suspend fun EpubNavigatorFragment.quoted(base: Locator, selected: Boolean): Pair<Locator, Int> {
        val json = evaluateJavascript(ReaderDocumentPresentation.textQuoteScript(selected))
        val capture = json?.takeUnless { it == "null" }?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return base to -1
        val text = capture.optString("highlight").takeIf(String::isNotBlank) ?: return base to -1
        val locations = base.locations.copy(
            fragments = emptyList(), otherLocations = mapOf("cssSelector" to capture.getString("selector")),
        )
        return base.copy(
            locations = locations,
            text = Locator.Text(highlight = text, before = capture.optString("before"), after = capture.optString("after")),
        ) to capture.optInt("offset", -1)
    }
}
