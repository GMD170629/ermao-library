package com.ermao.library.features.reader

import com.ermao.library.features.reader.infrastructure.importLegacySpeech
import com.ermao.library.features.reader.presentation.displayName
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderSpeechPreferences
import com.ermao.library.shared.modules.reader.ReaderSpeechVoice
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderSpeechPreferencesTest {
    @Test
    fun importsValidLegacyFieldsIndependentlyAndKeepsExplicitV6Settings() {
        val base = ReaderPreferences()
        val legacy = mapOf("speed" to 1.3f, "voice" to "zh", "voiceLanguage" to "zh-CN")
        val expected = base.copy(speech = ReaderSpeechPreferences(1.3, ReaderSpeechVoice("zh", "zh-CN")))
        assertEquals(expected, base.importLegacySpeech(legacy))
        assertEquals(expected, expected.importLegacySpeech(mapOf("speed" to 1.7f)))
        assertEquals(expected.copy(speech = expected.speech.copy(voice = null)), base.importLegacySpeech(legacy - "voiceLanguage"))
        assertEquals(expected.copy(speech = expected.speech.copy(speed = 1.0)), base.importLegacySpeech(legacy + ("speed" to Float.NaN)))
        assertNull(base.importLegacySpeech(emptyMap<String, Any>()))
    }

    @Test
    fun distinguishesSharedEngineIdsAndPreservesNamedVoices() {
        val first = ReaderSpeechVoice("zh", "zh-CN")
        val second = ReaderSpeechVoice("zh", "zh-TW")
        for (locale in listOf(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
            assertNotEquals(first.displayName(locale), second.displayName(locale))
            assertEquals("voice-01", first.copy(id = "voice-01").displayName(locale, showLanguage = false))
        }
    }
}
