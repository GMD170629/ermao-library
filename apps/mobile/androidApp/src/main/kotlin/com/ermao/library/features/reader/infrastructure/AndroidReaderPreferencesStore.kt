package com.ermao.library.features.reader.infrastructure

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.ermao.library.features.reader.application.ReaderPreferenceSaveFailure
import com.ermao.library.shared.modules.reader.ReaderSpeechPreferences
import com.ermao.library.shared.modules.reader.ReaderSpeechVoice
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderPreferencesJson
import java.security.MessageDigest

internal class AndroidReaderPreferencesStore(
    context: Context,
    serverIdentity: String,
    userId: String,
    private val legacySpeech: SharedPreferences? = null,
) {
    private val preferences = context.applicationContext.getSharedPreferences("reader_preferences", Context.MODE_PRIVATE)
    private val key = "reader-${sha256("$serverIdentity\u0000$userId")}"

    val styleAssets = AndroidReaderStyleAssets(context, key)

    fun load(): ReaderPreferences = synchronized(legacySpeech ?: this) {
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
        if (migrated != null || (stored != null && ReaderPreferencesJson.encode(result) != stored)) save(result)
        if (migrated != null) legacySpeech?.edit {
            remove("speed")
            remove("voice")
            remove("voiceLanguage")
        }
        result
    }

    fun loadLayers() = preferences.getString("$key:layers-v6", null)

    fun save(value: ReaderPreferences, layers: String? = null) {
        val encodedPreferences = ReaderPreferencesJson.encode(value)
        try {
            check(preferences.commitReaderData {
                putString(key, encodedPreferences)
                if (layers != null) putString("$key:layers-v6", layers)
            })
        } catch (error: RuntimeException) {
            throw ReaderPreferenceSaveFailure(error)
        }
        if (preferences.getString(key, null) != encodedPreferences) throw ReaderPreferenceSaveFailure()
    }

    fun reset(): ReaderPreferences = ReaderPreferences().also { save(it) }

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
