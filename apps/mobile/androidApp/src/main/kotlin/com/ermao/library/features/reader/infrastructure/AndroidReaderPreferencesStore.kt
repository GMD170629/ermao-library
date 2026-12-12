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

    fun load(): ReaderPreferences = synchronized(legacySpeech ?: this) {
        val stored = preferences.getString(key, null)
        val decoded = stored?.let {
            runCatching { ReaderPreferencesJson.decode(it) }.getOrElse { return ReaderPreferences() }
        } ?: ReaderPreferences()
        // Legacy preferences were device-wide. Claim them once, only for an authenticated store.
        val legacy = legacySpeech?.all.orEmpty()
        val migrated = decoded.importLegacySpeech(legacy)
        val result = migrated ?: decoded
        if (migrated != null || (stored != null && ReaderPreferencesJson.encode(result) != stored)) save(result)
        if (migrated != null) legacySpeech?.edit {
            remove("speed")
            remove("voice")
            remove("voiceLanguage")
        }
        result
    }

    fun save(value: ReaderPreferences) {
        val encodedPreferences = ReaderPreferencesJson.encode(value)
        try {
            preferences.edit(commit = true) { putString(key, encodedPreferences) }
        } catch (error: RuntimeException) {
            throw ReaderPreferenceSaveFailure(error)
        }
        if (preferences.getString(key, null) != encodedPreferences) throw ReaderPreferenceSaveFailure()
    }

    fun reset(): ReaderPreferences = ReaderPreferences().also(::save)

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }
}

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
