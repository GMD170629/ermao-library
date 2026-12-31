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
import com.ermao.library.features.reader.application.ReaderSearchQuery
import com.ermao.library.features.reader.application.ReaderSearchHit
import com.ermao.library.features.reader.application.ReaderBookTextTools
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.ReaderDocumentPresentation
import com.ermao.library.shared.modules.reader.ReaderMarks
import com.ermao.library.shared.modules.reader.ReaderNotebook
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    notebook: ReaderNotebook,
    canSync: Boolean,
    edition: String,
    author: String?,
    private val currentChapter: () -> ReaderTocEntry?,
    private val chapters: suspend () -> Collection<ReaderTocEntry>,
    private val indexOfHref: (String) -> Int?,
    private val jump: (Locator) -> Boolean,
) : ReaderBookTextTools(notebook, canSync, edition, author), ActionMode.Callback, DecorableNavigator.Listener {
    private var navigator: EpubNavigatorFragment? = null
    private var focusJob: Job? = null
    var bookmarkLocator: Locator? = null
        private set

    fun bind(parent: CoroutineScope, active: EpubNavigatorFragment) {
        navigator = active
        val owned = bindTools(parent)
        active.addDecorationListener(NOTE_MARKS, this)
        owned.launch {
            // Readium records the target before computing the diff on a worker.
            // Cancelling a running apply would skip the commands for that diff.
            notes.map { it.book.notes }.distinctUntilChanged().collect { marks ->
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
    }

    fun release() {
        releaseTools()
        navigator?.removeDecorationListener(this)
        navigator = null
    }

    override fun matches(query: ReaderSearchQuery): Flow<List<ReaderSearchHit>> {
        val href = navigator?.currentLocator?.value?.href?.toString()
        val current = currentChapter()
        return flow {
            val entries = chapters()
            val spine = href?.let(indexOfHref) ?: error("Missing active resource")
            emitAll(publication.findText(query, spine, current ?: currentChapter(), entries, indexOfHref) { index ->
                context.getString(R.string.reader_notes_section).replace("{index}", index.toString())
            })
        }
    }

    override fun visit(hit: ReaderSearchHit): Boolean = textLocator(hit.locatorJson)?.let(jump) == true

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

    override fun onDecorationActivated(event: DecorableNavigator.OnActivatedEvent): Boolean {
        val id = event.decoration.id
        val value = notes.value.book.annotation(id) ?: return false
        request.value = ReaderExcerptRequest(ReaderExcerptAction.Edit, value, id)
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
