package com.ermao.library.shared.modules.reader.domain

import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

@Serializable
data class ReaderTextAnchor(
    val edition: String,
    val spine: Int,
    val offset: Int?,
    val locator: JsonObject,
) {
    init {
        require(edition.isNotBlank() && spine >= 0 && (offset == null || offset >= 0))
        require((locator["href"] as? JsonPrimitive)?.content?.isNotEmpty() == true)
    }
    val locatorJson: String get() = locator.toString()
    val progression: Double get() = ((locator["locations"] as? JsonObject)?.get("progression") as? JsonPrimitive)?.doubleOrNull ?: 0.0
}

@Serializable
data class ReaderAnnotation(
    val anchor: ReaderTextAnchor,
    val quote: String,
    val chapter: String,
    val color: String,
    val style: String,
    val body: String,
    val tags: List<String>,
    val createdAt: Long,
    val updatedAt: Long,
) {
    init {
        require(quote.isNotEmpty() && color in ReaderMarks.colors && style in ReaderMarks.styles)
    }

    fun edited(color: String, style: String, body: String, tags: String, now: Long): ReaderAnnotation =
        copy(color = color, style = style, body = body, tags = ReaderMarks.tags(tags), updatedAt = now)
}

data class ReaderNote(val id: String, val value: ReaderAnnotation)

@Serializable
data class ReaderLibraryNote(
    val id: String,
    val bookId: String,
    val resourceId: String,
    val title: String,
    val quote: String,
    val chapter: String,
    val color: String,
    val style: String,
    val body: String,
    val tags: List<String>,
    val createdAt: Long,
    val updatedAt: Long,
) {
    init { require(id.isNotBlank() && resourceId.isNotBlank() && color in ReaderMarks.colors && style in ReaderMarks.styles) }
}

@Serializable
data class ReaderNoteChange(
    val id: String,
    val mutationId: String,
    val revision: Long,
    val value: ReaderAnnotation?,
) {
    init { require(id.isNotBlank() && mutationId.isNotBlank() && revision >= 0) }
}

@Serializable
data class ReaderNoteEntry(
    val id: String,
    val remote: ReaderNoteChange? = null,
    val pending: ReaderNoteChange? = null,
    val sent: String? = null,
    val conflict: Boolean = false,
) {
    internal fun reconcile(incoming: ReaderNoteChange): ReaderNoteEntry {
        if (remote != null && remote.revision >= incoming.revision) return this
        val accepted = ReaderNoteEntry(id, remote = incoming)
        if (pending == null || incoming.mutationId == pending.mutationId ||
            (pending.value == null && incoming.value == null)
        ) return accepted
        if (sent == incoming.mutationId) {
            return accepted.copy(pending = pending.copy(revision = incoming.revision))
        }
        if (!conflict && remote?.value != null && pending.value != null && incoming.value != null) {
            val merged = mergeAnnotation(remote.value, pending.value, incoming.value)
            if (merged != null) return accepted.copy(pending = pending.copy(value = merged, revision = incoming.revision))
        }
        return accepted.copy(pending = pending, conflict = true)
    }
}

private fun mergeAnnotation(base: ReaderAnnotation, local: ReaderAnnotation, other: ReaderAnnotation): ReaderAnnotation? {
    fun <T : Any> merge(original: T, mine: T, theirs: T): T? = when {
        mine == theirs || mine == original -> theirs
        theirs == original -> mine
        else -> null
    }
    return other.copy(
        anchor = merge(base.anchor, local.anchor, other.anchor) ?: return null,
        quote = merge(base.quote, local.quote, other.quote) ?: return null,
        chapter = merge(base.chapter, local.chapter, other.chapter) ?: return null,
        color = merge(base.color, local.color, other.color) ?: return null,
        style = merge(base.style, local.style, other.style) ?: return null,
        body = merge(base.body, local.body, other.body) ?: return null,
        tags = merge(base.tags, local.tags, other.tags) ?: return null,
        updatedAt = maxOf(other.updatedAt, local.updatedAt),
    )
}

@Serializable
data class ReaderNotebookState(
    val resourceId: String,
    val bookId: String,
    val title: String,
    val cursor: Long = 0,
    val entries: List<ReaderNoteEntry> = emptyList(),
    val history: List<String> = emptyList(),
) {
    val notes: List<ReaderNote> get() = entries.mapNotNull { row ->
        (row.pending ?: row.remote)?.value?.let { ReaderNote(row.id, it) }
    }.sortedWith(compareBy({ it.value.anchor.spine }, { it.value.anchor.progression }, { it.value.createdAt }))

    val needsSync: Boolean get() = entries.any { it.pending != null && !it.conflict }
    val conflicts: List<ReaderNoteEntry> get() = entries.filter { it.conflict }

    fun annotation(id: String): ReaderAnnotation? =
        entries.firstOrNull { it.id == id }?.let { (it.pending ?: it.remote)?.value }

    fun libraryEntries(): List<ReaderLibraryNote> = notes.map { note ->
        with(note.value) {
            ReaderLibraryNote(note.id, bookId, resourceId, title, quote, chapter, color, style, body, tags, createdAt, updatedAt)
        }
    }

    internal fun change(id: String, value: ReaderAnnotation?): ReaderNotebookState {
        val current = entries.firstOrNull { it.id == id } ?: ReaderNoteEntry(id)
        if (current.conflict || (current.remote != null && current.remote.value == null)) return this
        val keep = entries.filterNot { it.id == id }
        if (value == null && current.remote == null && current.sent == null) return copy(entries = keep)
        val mutation = ReaderNoteChange(id, ReaderMarks.newId(), current.remote?.revision ?: 0, value)
        return copy(entries = keep + current.copy(pending = mutation))
    }

    internal fun accept(rows: List<ReaderNoteChange>, pulled: Boolean): ReaderNotebookState {
        if (rows.isEmpty()) return this
        val byId = entries.associateByTo(linkedMapOf()) { it.id }
        for (row in rows) byId[row.id] = (byId[row.id] ?: ReaderNoteEntry(row.id)).reconcile(row)
        // A PUT can skip other devices' intervening writes. Only a delta read advances the cursor.
        return copy(entries = byId.values.toList(), cursor = if (pulled) maxOf(cursor, rows.maxOf { it.revision }) else cursor)
    }

    internal fun resolve(id: String, keep: Boolean): ReaderNotebookState {
        val row = conflicts.firstOrNull { it.id == id } ?: return this
        val accepted = copy(entries = entries.map { if (it.id == id) ReaderNoteEntry(id, row.remote) else it })
        if (!keep) return accepted
        val mine = row.pending?.value
        return accepted.change(if (mine == null) id else ReaderMarks.newId(), mine)
    }
}

object ReaderMarks {
    private val tints = linkedMapOf(
        "yellow" to "#E4A724", "green" to "#32AA78", "blue" to "#428FE4", "pink" to "#E56C93", "purple" to "#9969DC",
    )
    val colors = tints.keys.toList()
    val styles = listOf("highlight", "underline", "wavy", "strike")
    fun tint(color: String) = tints.getValue(color)
    fun newId(): String = Uuid.random().toString()
    fun edition(assetId: String, size: Long, modifiedMillis: Long): String = "$assetId:$size:$modifiedMillis"
    fun tags(text: String): List<String> = text.split(',', '，', '、', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun draft(
        edition: String, spine: Int, offset: Int, locatorJson: String, quote: String, chapter: String, now: Long,
    ): ReaderAnnotation? = runCatching {
        val anchor = ReaderTextAnchor(
            edition, spine, offset.takeIf { it >= 0 }, Json.parseToJsonElement(locatorJson) as JsonObject,
        )
        ReaderAnnotation(anchor, quote, chapter, "yellow", "highlight", "", emptyList(), now, now)
    }.getOrNull()

    fun matches(note: ReaderAnnotation, query: String, color: String, style: String): Boolean =
        (color.isEmpty() || color == note.color) && (style.isEmpty() || style == note.style) &&
            (listOf(note.quote, note.body, note.chapter) + note.tags).any { it.contains(query.trim(), ignoreCase = true) }

    fun export(notes: List<ReaderNote>, title: String, markdown: Boolean): String =
        formatNotes(notes.asSequence().map { with(it.value) { ExportEntry(chapter, quote, body, tags) } }, title, markdown)

    fun exportLibrary(notes: List<ReaderLibraryNote>, title: String, markdown: Boolean): String =
        formatNotes(notes.asSequence().map {
            ExportEntry(listOf(it.title, it.chapter).filter(String::isNotBlank).joinToString(" · "), it.quote, it.body, it.tags)
        }, title, markdown)

    private class ExportEntry(val chapter: String, val quote: String, val body: String, val tags: List<String>)

    private fun formatNotes(notes: Sequence<ExportEntry>, title: String, markdown: Boolean): String {
        val lines = mutableListOf((if (markdown) "# " else "") + title)
        var chapter = ""
        notes.forEach { note ->
            if (chapter != note.chapter) {
                chapter = note.chapter
                if (chapter.isNotEmpty()) lines += (if (markdown) "## " else "") + chapter
            }
            lines += if (markdown) note.quote.lines().joinToString("\n") { "> $it" } else note.quote
            if (note.body.isNotEmpty()) lines += note.body
            if (note.tags.isNotEmpty()) lines += note.tags.joinToString(" ") { "#$it" }
        }
        return lines.joinToString("\n\n", postfix = "\n")
    }
}
