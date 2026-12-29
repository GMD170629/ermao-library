package com.ermao.library.shared.modules.reader.infrastructure

import com.ermao.library.shared.modules.reader.domain.ReaderComicDirection
import com.ermao.library.shared.modules.reader.domain.ReaderComicImageFit
import com.ermao.library.shared.modules.reader.domain.ReaderComicPreferences
import com.ermao.library.shared.modules.reader.domain.ReaderComicSpreadMode
import com.ermao.library.shared.modules.reader.domain.ReaderPreferences
import com.ermao.library.shared.modules.reader.domain.ReaderReadingMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class ComicLayout(val spreadMode: ReaderComicSpreadMode, val imageFit: ReaderComicImageFit)

@Serializable
private data class ComicBookRecord(
    val schemaVersion: Int,
    val comic: ReaderComicPreferences? = null,
    val manualDirection: ReaderComicDirection? = null,
    val portrait: ComicLayout? = null,
    val landscape: ComicLayout? = null,
    val declarations: Map<String, ReaderComicDirection> = emptyMap(),
    val singlePages: Map<String, List<Int>> = emptyMap(),
)

/** A book shares comic choices across volumes. Only pairing corrections and metadata belong to a volume. */
class ComicBookPreferences(
    val resourceId: String,
    private val declaredDirection: String?,
    private val hasManifest: Boolean,
) {
    // A reading line is a session default on a new device. Never persist it as a
    // user choice or override a previously configured book.
    private var resumeInImage = false

    fun startAtLine(offset: Double) {
        resumeInImage = offset > 0.0 && offset <= 1.0
    }

    private fun decode(payload: String?): ComicBookRecord =
        payload?.let { runCatching { Json.decodeFromString<ComicBookRecord>(it) }.getOrNull() }
            ?.takeIf { it.schemaVersion == ReaderPreferences.SCHEMA_VERSION }
            ?: ComicBookRecord(ReaderPreferences.SCHEMA_VERSION)

    private fun declaration(record: ComicBookRecord): ReaderComicDirection? =
        if (!hasManifest) record.declarations[resourceId]
        else ReaderComicDirection.entries.firstOrNull { it.wireValue == declaredDirection }

    private fun directionOverride(record: ComicBookRecord): ReaderComicDirection? =
        record.manualDirection ?: declaration(record)

    fun followsDeviceDirection(payload: String?): Boolean = directionOverride(decode(payload)) == null

    fun rememberDeclaration(payload: String?): String? {
        val record = decode(payload)
        val direction = declaration(record)
        if (record.declarations[resourceId] == direction) return payload
        val declarations = if (direction == null) record.declarations - resourceId
            else record.declarations + (resourceId to direction)
        return Json.encodeToString(record.copy(declarations = declarations))
    }

    fun resetRecord(payload: String?): String = Json.encodeToString(
        ComicBookRecord(ReaderPreferences.SCHEMA_VERSION, declarations = decode(payload).declarations),
    )

    fun read(defaults: ReaderPreferences, payload: String?, landscape: Boolean): ReaderPreferences {
        val record = decode(payload)
        val layout = if (landscape) record.landscape else record.portrait
        val comic = defaults.comic
        val initial = if (resumeInImage) comic.copy(flow = ReaderReadingMode.ContinuousScroll) else comic
        return defaults.copy(comic = (record.comic ?: initial).copy(
            direction = directionOverride(record) ?: comic.direction,
            spreadMode = layout?.spreadMode ?: comic.spreadMode,
            imageFit = layout?.imageFit ?: comic.imageFit,
        ))
    }

    fun devicePreferences(defaults: ReaderPreferences, updated: ReaderPreferences): ReaderPreferences =
        updated.copy(comic = defaults.comic)

    fun update(defaults: ReaderPreferences, payload: String?, landscape: Boolean, updated: ReaderPreferences): String? {
        val previous = read(defaults, payload, landscape).comic
        val comic = updated.comic
        if (previous == comic) return payload
        val record = decode(payload)
        val layout = ComicLayout(comic.spreadMode, comic.imageFit)
        return Json.encodeToString(record.copy(
            comic = comic,
            manualDirection = if (comic.direction != previous.direction) comic.direction else record.manualDirection,
            portrait = if (!landscape) layout else record.portrait,
            landscape = if (landscape) layout else record.landscape,
        ))
    }

    fun singlePages(payload: String?): List<Int> =
        decode(payload).singlePages[resourceId].orEmpty().filter { it >= 0 }.distinct().sorted()

    fun toggleSingle(payload: String?, pageIndex: Int): String {
        val record = decode(payload)
        val singles = singlePages(payload)
        val next = if (pageIndex in singles) singles - pageIndex else (singles + pageIndex).sorted()
        return Json.encodeToString(record.copy(singlePages = if (next.isEmpty()) record.singlePages - resourceId
            else record.singlePages + (resourceId to next)))
    }
}
