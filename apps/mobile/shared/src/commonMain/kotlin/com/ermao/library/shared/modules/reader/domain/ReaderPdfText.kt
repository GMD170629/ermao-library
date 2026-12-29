package com.ermao.library.shared.modules.reader.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** PDFium text order. A generated line break or space has no ink box. */
data class ReaderPdfGlyph(val text: String, val box: ReaderPdfBox?)

/** UTF-16 offsets are hints within this page. Only the ink boxes are portable between engines. */
class ReaderPdfPassage internal constructor(
    val quote: String,
    val start: Int,
    val end: Int,
    val boxes: List<ReaderPdfBox>,
    val before: String,
    val after: String,
)

fun pdfTextAnchor(edition: String, pageIndex: Int, passage: ReaderPdfPassage): ReaderTextAnchor {
    require(pageIndex in 0 until Int.MAX_VALUE && passage.boxes.isNotEmpty())
    return ReaderTextAnchor(edition, pageIndex, passage.start, buildJsonObject {
        put("href", "publication.pdf")
        put("type", "application/pdf")
        putJsonObject("locations") {
            put("position", pageIndex + 1)
            put("progression", passage.boxes.first().top)
            put("pdfRects", JsonArray(passage.boxes.map {
                JsonArray(listOf(it.left, it.top, it.right, it.bottom).map(::JsonPrimitive))
            }))
        }
        putJsonObject("text") { put("highlight", passage.quote) }
    })
}

/** A missing, old or malformed target stays in the notebook but cannot annotate a different page. */
fun pdfTextBoxes(anchor: ReaderTextAnchor, edition: String, pageCount: Int, expectedQuote: String): List<ReaderPdfBox> {
    if (edition.isBlank() || anchor.edition != edition || anchor.spine !in 0 until pageCount) return emptyList()
    val locator = anchor.locator
    if (locator["href"] != JsonPrimitive("publication.pdf") || locator["type"] != JsonPrimitive("application/pdf")) return emptyList()
    val quote = ((locator["text"] as? JsonObject)?.get("highlight") as? JsonPrimitive)
        ?.takeIf { it.isString }?.content ?: return emptyList()
    if (quote != expectedQuote || quote.length > ReaderNavigationPolicy.PDF_TEXT_MAX_QUOTE_UNITS ||
        quote.isBlank() || !quote.wellFormed()
    ) return emptyList()
    val locations = locator["locations"] as? JsonObject ?: return emptyList()
    val position = (locations["position"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    if (position != anchor.spine + 1) return emptyList()
    val rects = locations["pdfRects"] as? JsonArray ?: return emptyList()
    if (rects.size !in 1..ReaderNavigationPolicy.PDF_TEXT_MAX_RECTS) return emptyList()
    val boxes = rects.map { rect ->
        if (rect !is JsonArray || rect.size != 4) return emptyList()
        val (left, top, right, bottom) = rect.map { unit ->
            (unit as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
                ?.takeIf { it in 0.0..1.0 } ?: return emptyList()
        }
        if (left >= right || top >= bottom) return emptyList()
        ReaderPdfBox(left, top, right, bottom)
    }
    val top = (locations["progression"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
    return if (top == boxes.first().top) boxes else emptyList()
}

private fun String.wellFormed(): Boolean = indices.all {
    when {
        this[it].isHighSurrogate() -> getOrNull(it + 1)?.isLowSurrogate() == true
        this[it].isLowSurrogate() -> getOrNull(it - 1)?.isHighSurrogate() == true
        else -> true
    }
}

private fun Char.isMark() = when (category) {
    CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK -> true
    else -> false
}

private fun Char.wordPart(): Boolean = isMark() || isDigit() ||
    (isLetter() && this !in '\u3040'..'\u30ff' && this !in '\u3400'..'\u9fff' && this !in '\uf900'..'\ufaff')

private fun ReaderPdfBox.adjacent(other: ReaderPdfBox): Boolean {
    // Do not join two columns across the gutter even when their baselines match.
    val overlap = minOf(bottom, other.bottom) - maxOf(top, other.top)
    val gap = maxOf(left, other.left) - minOf(right, other.right)
    return overlap >= minOf(height, other.height) * .25 && gap <= maxOf(height, other.height) * 1.5
}

private fun ReaderPdfBox.union(other: ReaderPdfBox) = ReaderPdfBox(
    minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom),
)

class ReaderPdfTextPage(val pageIndex: Int, glyphs: List<ReaderPdfGlyph>) {
    private val glyphs = glyphs.filter { it.text.isNotEmpty() }
    private val offsets = IntArray(this.glyphs.size + 1)
    val text: String = buildString {
        this@ReaderPdfTextPage.glyphs.forEachIndexed { index, glyph ->
            require(glyph.text.length <= ReaderNavigationPolicy.PDF_TEXT_MAX_PAGE_UNITS - length)
            append(glyph.text)
            offsets[index + 1] = length
        }
    }

    init { require(pageIndex >= 0 && text.wellFormed()) }

    private fun hit(point: ReaderPdfPoint): Int? {
        if (point.x !in 0.0..1.0 || point.y !in 0.0..1.0) return null
        var nearest: Int? = null
        var distance = Double.POSITIVE_INFINITY
        for ((i, glyph) in glyphs.withIndex()) {
            val box = glyph.box ?: continue
            if (glyph.text.isBlank()) continue
            val dx = maxOf(0.0, box.left - point.x, point.x - box.right)
            val dy = maxOf(0.0, box.top - point.y, point.y - box.bottom)
            val score = dx * dx + dy * dy
            if (score < distance && score <= minOf(.03, box.height).let { it * it }) {
                nearest = i
                distance = score
                if (score == 0.0) break
            }
        }
        return nearest
    }

    fun select(start: ReaderPdfPoint, end: ReaderPdfPoint): ReaderPdfPassage? {
        val a = hit(start) ?: return null
        val b = hit(end) ?: return null
        var left = offsets[minOf(a, b)]
        var right = offsets[maxOf(a, b) + 1]
        if (text[left].isLowSurrogate()) left--
        if (text.getOrNull(right)?.isLowSurrogate() == true) right++
        if (a == b && text[left].wordPart()) {
            while (left > 0 && text[left - 1].wordPart()) left--
            while (right < text.length && text[right].wordPart()) right++
        }
        while (right < text.length && text[right].isMark()) right++
        return range(left, right)
    }

    fun range(start: Int, end: Int): ReaderPdfPassage? {
        if (start < 0 || start >= end || end > text.length ||
            text[start].isLowSurrogate() || text[end - 1].isHighSurrogate()
        ) return null
        var left = start
        var right = end
        while (left < right && text[left].isWhitespace()) left++
        while (right > left && text[right - 1].isWhitespace()) right--
        if (right - left !in 1..ReaderNavigationPolicy.PDF_TEXT_MAX_QUOTE_UNITS) return null
        val boxes = mutableListOf<ReaderPdfBox>()
        var previous: ReaderPdfBox? = null
        var index = offsets.asList().binarySearch(left).let { if (it >= 0) it else -it - 2 }
        while (offsets[index] < right) {
            val glyph = glyphs[index++]
            if ('\n' in glyph.text || '\r' in glyph.text) previous = null
            val box = glyph.box ?: continue
            if (glyph.text.isBlank()) continue
            // Tight punctuation often occupies only the bottom of the em square.
            // Use the line's accumulated height to measure the gap after a comma.
            if (previous?.adjacent(box) == true) {
                boxes[boxes.lastIndex] = previous.union(box)
            } else {
                if (boxes.size >= ReaderNavigationPolicy.PDF_TEXT_MAX_RECTS) return null
                boxes.add(box)
            }
            previous = boxes.last()
        }
        if (boxes.isEmpty()) return null
        fun boundary(i: Int): Int = if (text.getOrNull(i)?.isLowSurrogate() == true) i - 1 else i
        return ReaderPdfPassage(
            text.substring(left, right), left, right, boxes,
            text.substring(boundary(maxOf(0, left - 40)), left),
            text.substring(right, boundary(minOf(text.length, right + 40))),
        )
    }

    fun search(keyword: String, caseSensitive: Boolean, exact: Boolean): List<ReaderPdfPassage> {
        fun fold(value: String): String {
            val normalized = if (exact) value.normalizeUnicodeNfc() else value.normalizeUnicodeNfd().filterNot { it.isMark() }
            val spaced = normalized.replace("\r\n", "\n").replace('\n', ' ').replace('\r', ' ')
            return if (caseSensitive) spaced else spaced.lowercase()
        }
        val query = fold(keyword.trim())
        if (query.isBlank() || query.length > ReaderNavigationPolicy.PDF_TEXT_MAX_QUOTE_UNITS) return emptyList()
        val folded = fold(text)
        if (!folded.contains(query)) return emptyList()
        // Map only when folding changes lengths. Keep original glyphs, accents and UTF-16 offsets for quoting.
        val mapping = if (folded.length == text.length) null else IntArray(folded.length + 1) { text.length }.also { map ->
            var source = 0
            var target = 0
            while (source < text.length && target < folded.length) {
                val begin = source
                source += if (text[source].isHighSurrogate()) 2 else 1
                if (text[begin] == '\r' && text.getOrNull(source) == '\n') source++
                while (source < text.length && text[source].isMark()) source++
                repeat(fold(text.substring(begin, source)).length) { if (target < folded.length) map[target++] = begin }
            }
        }
        val hits = mutableListOf<ReaderPdfPassage>()
        var at = folded.indexOf(query)
        while (at >= 0 && hits.size < ReaderNavigationPolicy.PDF_TEXT_MAX_HITS) {
            val end = at + query.length
            range(mapping?.get(at) ?: at, mapping?.get(end) ?: end)?.let(hits::add)
            at = folded.indexOf(query, end)
        }
        return hits
    }

    private val lines: List<ReaderPdfPassage> by lazy {
        buildList {
            var first = 0
            var last: ReaderPdfBox? = null
            fun finish(end: Int) {
                range(first, end)?.let(::add)
                first = end
                last = null
            }
            for ((index, glyph) in glyphs.withIndex()) {
                val box = glyph.box
                if ('\n' in glyph.text || '\r' in glyph.text) {
                    finish(offsets[index + 1])
                } else if (box != null && glyph.text.isNotBlank()) {
                    if (last?.adjacent(box) == false ||
                        offsets[index + 1] - first > ReaderNavigationPolicy.PDF_TEXT_MAX_QUOTE_UNITS
                    ) finish(offsets[index])
                    last = last?.union(box) ?: box
                }
            }
            finish(text.length)
        }
    }

    fun marginLines(): List<String> = lines.filter { it.inMargin() }.map { it.marginKey() }

    fun speech(): List<ReaderPdfPassage> = speechAfter(emptyList())

    fun speechAfter(previousMargins: List<String>): List<ReaderPdfPassage> {
        val repeated = previousMargins.toSet()
        val readable = lines.filterNot { line ->
            line.inMargin() && (pageNumber.matches(line.quote) || line.marginKey() in repeated)
        }
        // Leave authored order intact for titles, single columns and full-width paragraphs.
        // A persistent gutter between runs on both sides indicates interleaved columns.
        val ordered = buildList<ReaderPdfPassage> {
            val pending = mutableListOf<ReaderPdfPassage>()
            fun flush() {
                val (left, right) = pending.partition { it.boxes.first().right <= .49 }
                if (left.size >= 2 && right.size >= 2 &&
                    left.maxOf { it.boxes.first().bottom } > right.minOf { it.boxes.first().top } &&
                    right.maxOf { it.boxes.first().bottom } > left.minOf { it.boxes.first().top }
                ) {
                    addAll(left)
                    addAll(right)
                } else addAll(pending)
                pending.clear()
            }
            for (line in readable) {
                val ink = line.boxes.first()
                if (ink.right <= .49 || ink.left >= .51) pending += line
                else {
                    if (pending.isNotEmpty()) flush()
                    add(line)
                }
            }
            if (pending.isNotEmpty()) flush()
        }
        return ordered.flatMap { line ->
            sentenceRanges(line.quote).mapNotNull { range(line.start + it.first, line.start + it.last + 1) }
        }
    }
}

/** Short utterances let both native engines resume at a sentence, even for a selection. */
fun pdfSpeechSentences(text: String): List<String> = sentenceRanges(text).map { text.substring(it).trim() }

private fun sentenceRanges(text: String): List<IntRange> = buildList {
    var start = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i++]
        if (ch !in "。！？!?\r\n" && !(ch == '.' && text.getOrNull(i)?.isWhitespace() != false)) continue
        while (i < text.length && text[i] in "。！？!?….”’）】」』\"") i++
        if (text.substring(start, i).isNotBlank()) add(start until i)
        start = i
    }
    if (start < text.length && text.substring(start).isNotBlank()) add(start until text.length)
}

private val pageNumber = Regex("""(?i)[–—-]?\s*(?:第\s*|page\s*)?\d+(?:\s*(?:/|of)\s*\d+)?\s*页?\s*[–—-]?""")
private fun ReaderPdfPassage.inMargin() = boxes.first().let { it.bottom <= .09 || it.top >= .91 }
private fun ReaderPdfPassage.marginKey() = (if (boxes.first().top < .5) "t" else "b") +
    quote.filterNot { it.isWhitespace() || it.isDigit() }
