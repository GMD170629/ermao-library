@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.ermao.library.features.reader.infrastructure

import android.os.Parcel
import android.os.Parcelable
import androidx.core.graphics.toColorInt
import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.ReaderMarks
import org.json.JSONObject
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.html.HtmlDecorationTemplate
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication

internal const val NOTE_MARKS = "reader-notes"
internal const val SEARCH_MARKS = "reader-search"
internal const val ACTIVE_MATCH = "reader-search-current"
internal const val READER_FOCUS = "reader-focus"

internal data class ReaderLine(val color: String, val kind: String) : Decoration.Style {
    override fun describeContents(): Int = 0
    override fun writeToParcel(out: Parcel, flags: Int) {
        out.writeString(color)
        out.writeString(kind)
    }
    companion object CREATOR : Parcelable.Creator<ReaderLine> {
        override fun createFromParcel(source: Parcel) = ReaderLine(source.readString()!!, source.readString()!!)
        override fun newArray(size: Int) = arrayOfNulls<ReaderLine>(size)
    }
}

internal val readerLineTemplate = HtmlDecorationTemplate(
    layout = HtmlDecorationTemplate.Layout.BOXES,
    element = { decoration ->
        val line = decoration.style as ReaderLine
        """<div class="ermao-${line.kind}" style="--mark:${line.color}"></div>"""
    },
    stylesheet = """
        .ermao-wavy {
            background: radial-gradient(ellipse at 50% 0, transparent 39%, var(--mark) 43% 65%, transparent 69%)
                left bottom / 8px 5px repeat-x !important;
        }
        .ermao-strike { background: linear-gradient(var(--mark), var(--mark)) center / 100% 2px no-repeat !important; }
        .ermao-focus { outline: 2px solid var(--mark) !important; border-radius: 3px !important; }
        .ermao-wavy:is([data-writing-mode^="vertical"],[data-writing-mode^="sideways"]) {
            background: radial-gradient(ellipse at 100% 50%, transparent 39%, var(--mark) 43% 65%, transparent 69%)
                left top / 5px 8px repeat-y !important;
        }
        .ermao-strike:is([data-writing-mode^="vertical"],[data-writing-mode^="sideways"]) {
            background-size: 2px 100% !important;
        }
    """.trimIndent(),
)

internal fun ReaderAnnotation.decorationStyle(): Decoration.Style {
    val tint = ReaderMarks.tint(color)
    return when (style) {
        "wavy", "strike" -> ReaderLine(tint, style)
        "underline" -> Decoration.Style.Underline(tint.toColorInt())
        else -> Decoration.Style.Highlight(tint.toColorInt())
    }
}

internal fun textLocator(raw: String): Locator? = runCatching { Locator.fromJSON(JSONObject(raw)) }.getOrNull()

internal fun Publication.locateNote(note: ReaderAnnotation, edition: String, indexOfHref: (String) -> Int?): Locator? {
    if (note.anchor.edition != edition) return null
    val original = textLocator(note.anchor.locatorJson) ?: return null
    val nativeIndex = indexOfHref(original.href.toString())
    val link = readingOrder.getOrNull(nativeIndex ?: note.anchor.spine) ?: return null
    val base = locatorFromLink(link) ?: return null
    // Generated chapter URLs and local selectors can differ for the same asset on another platform.
    val positions = if (nativeIndex == null) Locator.Locations(progression = original.locations.progression) else original.locations
    return base.copy(locations = positions, text = original.text.copy(highlight = note.quote))
}
