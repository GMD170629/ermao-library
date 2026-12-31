package com.ermao.library.features.reader.infrastructure

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.ermao.library.features.reader.application.ReaderPreferenceSaveFailure
import com.ermao.library.shared.modules.reader.ComicBookPreferences
import com.ermao.library.shared.modules.reader.ComicDoubleTapAction
import com.ermao.library.shared.modules.reader.ComicGuidedPage
import com.ermao.library.shared.modules.reader.ReaderComicDirection
import com.ermao.library.shared.modules.reader.ReaderSpeechPreferences
import com.ermao.library.shared.modules.reader.ReaderSpeechVoice
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderPreferencesJson
import java.security.MessageDigest
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import kotlinx.serialization.json.Json

internal class AndroidReaderPreferencesStore(
    context: Context,
    serverIdentity: String,
    userId: String,
    private val legacySpeech: SharedPreferences? = null,
) {
    private val preferences = context.applicationContext.getSharedPreferences("reader_preferences", Context.MODE_PRIVATE)
    private val key = "reader-${sha256("$serverIdentity\u0000$userId")}"

    val styleAssets = AndroidReaderStyleAssets(context, key)

    private var pdfKey: String? = null

    fun bindPdf(editionKey: String) {
        pdfKey = "$key-pdf-$editionKey"
    }

    fun pdfFocus(page: Int): ReaderPdfPoint? {
        val id = pdfKey ?: return null
        if (preferences.getInt("$id-page", -1) != page) return null
        val x = preferences.getFloat("$id-x", Float.NaN).toDouble()
        val y = preferences.getFloat("$id-y", Float.NaN).toDouble()
        return if (x in 0.0..1.0 && y in 0.0..1.0) ReaderPdfPoint(x, y) else null
    }

    fun rememberPdfFocus(page: Int, point: ReaderPdfPoint) {
        val id = pdfKey ?: return
        preferences.edit {
            putInt("$id-page", page)
            putFloat("$id-x", point.x.toFloat())
            putFloat("$id-y", point.y.toFloat())
        }
    }

    private var comic: ComicBookPreferences? = null
    private var bookKey = ""
    private var landscape = false

    fun bindComic(bookId: String, resourceId: String, declaredDirection: String?, hasManifest: Boolean, landscape: Boolean) {
        val scope = ComicBookPreferences(resourceId, declaredDirection, hasManifest)
        comic = scope
        bookKey = "$key-comic-${sha256(bookId)}"
        this.landscape = landscape
        val stored = preferences.getString(bookKey, null)
        val updated = scope.rememberDeclaration(stored)
        if (updated != stored) preferences.edit { putString(bookKey, updated) }
    }

    fun unbindComic() {
        comic = null
        bookKey = ""
    }

    fun startAtLine(offset: Double): ReaderPreferences {
        comic?.startAtLine(offset)
        return load()
    }

    var doubleTapAction: ComicDoubleTapAction
        get() = ComicDoubleTapAction.fromStored(
            preferences.getString("$key-comicDoubleTap", null),
            preferences.getBoolean("$key-guideDoubleTap", false),
        )
        set(value) = preferences.edit {
            remove("$key-guideDoubleTap")
            if (value == ComicDoubleTapAction.Off) remove("$key-comicDoubleTap")
            else putString("$key-comicDoubleTap", value.wireValue)
        }

    val followsDeviceDirection: Boolean
        get() = comic?.followsDeviceDirection(preferences.getString(bookKey, null)) == true

    fun saveDefaultComicDirection(direction: ReaderComicDirection): ReaderPreferences {
        check(followsDeviceDirection)
        val defaults = loadDefaults()
        persist(defaults.copy(comic = defaults.comic.copy(direction = direction)))
        return load()
    }

    fun guidedPage(page: Int, last: Boolean): ComicGuidedPage? {
        val scope = comic ?: return null
        if (!preferences.contains("$bookKey-guide")) return null
        if (last) return ComicGuidedPage(page, -1)
        if (preferences.getString("$bookKey-guide", null) != scope.resourceId ||
            preferences.getInt("$bookKey-page", -1) != page
        ) return ComicGuidedPage(page)
        return ComicGuidedPage(
            page, preferences.getInt("$bookKey-panel", 0).coerceAtLeast(0),
            preferences.getFloat("$bookKey-x", Float.NaN).toDouble(),
            preferences.getFloat("$bookKey-y", Float.NaN).toDouble(),
        )
    }

    fun rememberGuide(page: ComicGuidedPage?) {
        val scope = comic ?: return
        if (page != null && page.panel == null) return
        preferences.edit {
            if (page == null) {
                remove("$bookKey-guide")
                remove("$bookKey-page")
                remove("$bookKey-panel")
                remove("$bookKey-x")
                remove("$bookKey-y")
            } else {
                putString("$bookKey-guide", scope.resourceId)
                putInt("$bookKey-page", page.page)
                putInt("$bookKey-panel", page.index)
                putFloat("$bookKey-x", page.focusX.toFloat())
                putFloat("$bookKey-y", page.focusY.toFloat())
            }
        }
    }

    fun singlePages(): List<Int> = comic?.singlePages(preferences.getString(bookKey, null)).orEmpty()

    fun toggleSingle(page: Int): List<Int> {
        val scope = requireNotNull(comic)
        val next = scope.toggleSingle(preferences.getString(bookKey, null), page)
        preferences.edit(commit = true) { putString(bookKey, next) }
        if (preferences.getString(bookKey, null) != next) throw ReaderPreferenceSaveFailure()
        return scope.singlePages(next)
    }

    fun load(): ReaderPreferences {
        val defaults = loadDefaults()
        pdfKey?.let { id ->
            val encoded = preferences.getString(id, null) ?: return defaults
            val pdf = runCatching { Json.decodeFromString(ReaderPdfPreferences.serializer(), encoded) }
                .getOrNull() ?: return defaults
            return defaults.copy(pdf = pdf)
        }
        return comic?.read(defaults, preferences.getString(bookKey, null), landscape) ?: defaults
    }

    private fun loadDefaults(): ReaderPreferences = synchronized(legacySpeech ?: this) {
        val stored = preferences.getString(key, null)
        val decoded = stored?.let {
            runCatching { ReaderPreferencesJson.decode(it) }.getOrElse { return ReaderPreferences() }
        } ?: ReaderPreferences()
        // Legacy preferences were device-wide. Claim them once, only for an authenticated store.
        val legacy = legacySpeech?.all.orEmpty()
        val migrated = decoded.importLegacySpeech(legacy)
        val loaded = migrated ?: decoded
        // Retire only the voices shipped in the earlier reader preview.
        val result = when (loaded.speech.voice?.id) {
            "aishell3:0", "aishell3:1", "aishell3:4", "aishell3:6",
            "ermao:deep", "ermao:warm", "ermao:bright" -> loaded.copy(speech = loaded.speech.copy(voice = null))
            else -> loaded
        }
        if (migrated != null || (stored != null && ReaderPreferencesJson.encode(result) != stored)) persist(result)
        if (migrated != null) legacySpeech?.edit {
            remove("speed")
            remove("voice")
            remove("voiceLanguage")
        }
        result
    }

    fun loadLayers() = preferences.getString("$key:layers-v6", null)

    fun save(value: ReaderPreferences, layers: String? = null) {
        if (pdfKey != null) {
            val previous = loadDefaults()
            val record = Json.encodeToString(ReaderPdfPreferences.serializer(), value.pdf)
            return persist(value.copy(pdf = previous.pdf), pdfRecord = record)
        }
        val scope = comic ?: return persist(value, layers = layers)
        val defaults = loadDefaults()
        val payload = scope.update(defaults, preferences.getString(bookKey, null), landscape, value)
        persist(scope.devicePreferences(defaults, value), payload, layers)
    }

    private fun persist(value: ReaderPreferences, comicRecord: String? = null, layers: String? = null, pdfRecord: String? = null) {
        val encodedPreferences = ReaderPreferencesJson.encode(value)
        try {
            check(preferences.commitReaderData {
                putString(key, encodedPreferences)
                if (comicRecord != null) putString(bookKey, comicRecord)
                if (pdfRecord != null) putString(checkNotNull(pdfKey), pdfRecord)
                if (layers != null) putString("$key:layers-v6", layers)
            })
        } catch (error: RuntimeException) {
            throw ReaderPreferenceSaveFailure(error)
        }
        if (preferences.getString(key, null) != encodedPreferences ||
            (pdfRecord != null && preferences.getString(pdfKey, null) != pdfRecord) ||
            (comicRecord != null && preferences.getString(bookKey, null) != comicRecord)
        ) throw ReaderPreferenceSaveFailure()
    }

    fun defaultPreferences(): ReaderPreferences {
        val scope = comic ?: return ReaderPreferences()
        val reset = scope.resetRecord(preferences.getString(bookKey, null))
        return scope.read(comicDefaults(), reset, landscape)
    }

    private fun comicDefaults(): ReaderPreferences {
        val device = loadDefaults()
        return com.ermao.library.shared.modules.reader.ReaderStyleLibrary.resetForReader(
            device, com.ermao.library.shared.modules.reader.ReaderMorphology.Comic,
        ).copy(comic = device.comic)
    }

    fun reset(): ReaderPreferences {
        val scope = comic
        persist(if (scope == null) ReaderPreferences() else comicDefaults(), scope?.resetRecord(preferences.getString(bookKey, null)))
        if (scope != null) doubleTapAction = ComicDoubleTapAction.Off
        rememberGuide(null)
        return load()
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }
}

// SharedPreferences.edit(commit = true) returns Unit. Both stores need the disk write result.
@android.annotation.SuppressLint("UseKtx")
internal inline fun SharedPreferences.commitReaderData(write: SharedPreferences.Editor.() -> Unit): Boolean =
    edit().apply(write).commit()

/** Null when there is no legacy record to consume. An explicit V6 selection takes precedence. */
internal fun ReaderPreferences.importLegacySpeech(legacy: Map<String, *>): ReaderPreferences? {
    if (legacy.keys.none { it == "speed" || it == "voice" || it == "voiceLanguage" }) return null
    if (speech != ReaderSpeechPreferences()) return this
    val speed = (legacy["speed"] as? Float)?.takeIf { it.isFinite() && it > 0 }
    val id = legacy["voice"] as? String
    val language = legacy["voiceLanguage"] as? String
    return copy(speech = ReaderSpeechPreferences(
        speed = speed?.toString()?.toDouble() ?: 1.0,
        voice = if (!id.isNullOrBlank() && !language.isNullOrBlank()) ReaderSpeechVoice(id, language) else null,
    ))
}
