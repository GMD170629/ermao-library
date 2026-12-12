package com.ermao.library.features.reader

import android.content.res.Configuration
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ermao.library.features.reader.infrastructure.AndroidReaderPreferencesStore
import com.ermao.library.features.reader.infrastructure.ReadiumPreferencesMapper
import com.ermao.library.shared.modules.reader.ReaderEpubPreferences
import com.ermao.library.shared.modules.reader.ReaderComicSpreadMode
import com.ermao.library.shared.modules.reader.ReaderPdfFit
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderSpeechPreferences
import com.ermao.library.shared.modules.reader.ReaderSpeechVoice
import com.ermao.library.shared.modules.reader.ReaderSpreadMode
import com.ermao.library.shared.modules.reader.ReaderTheme
import com.ermao.library.shared.modules.reader.ReaderThemeMode
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import com.ermao.library.shared.modules.reader.ReaderReadingProgression
import com.ermao.library.shared.modules.reader.ReaderWritingMode
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.navigator.preferences.ReadingProgression

@OptIn(ExperimentalReadiumApi::class)
@RunWith(AndroidJUnit4::class)
class ReaderPreferencesInstrumentedTest {
    @Test
    fun legacySpeechIsClaimedOnceAndResetWithTheAccountPreferences() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val server = UUID.randomUUID().toString()
        val legacy = context.getSharedPreferences(server, 0)
        val first = AndroidReaderPreferencesStore(context, server, "first", legacy)
        val original = ReaderPreferences(epub = ReaderEpubPreferences(fontSize = 21))
        first.save(original)
        legacy.edit {
            putFloat("speed", 1.3f)
            putString("voice", "test")
            putString("voiceLanguage", "zh-CN")
        }
        val migrated = original.copy(speech = ReaderSpeechPreferences(1.3, ReaderSpeechVoice("test", "zh-CN")))
        assertEquals(migrated, first.load())
        assertEquals(true, legacy.all.isEmpty())
        assertEquals(migrated, AndroidReaderPreferencesStore(context, server, "first").load())
        assertEquals(ReaderPreferences(), AndroidReaderPreferencesStore(context, server, "second", legacy).load())
        assertEquals(ReaderPreferences(), AndroidReaderPreferencesStore(context, "$server-other", "first", legacy).load())
        first.reset()
        assertEquals(ReaderPreferences(), first.load())
    }

    @Test
    fun systemThemeUsesDeviceAppearanceWithoutOverwritingTheRememberedTheme() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val stored = ReaderPreferences(
            appearance = ReaderPreferences().appearance.copy(
                theme = ReaderTheme.Green,
                themeMode = ReaderThemeMode.System,
            ),
        )
        val dayConfiguration = Configuration(context.resources.configuration).apply {
            uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or Configuration.UI_MODE_NIGHT_NO
        }
        val nightConfiguration = Configuration(context.resources.configuration).apply {
            uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or Configuration.UI_MODE_NIGHT_YES
        }

        assertEquals(
            ReaderTheme.Day,
            ReadiumPreferencesMapper(context.createConfigurationContext(dayConfiguration).resources)
                .effectiveTheme(stored),
        )
        assertEquals(
            ReaderTheme.Night,
            ReadiumPreferencesMapper(context.createConfigurationContext(nightConfiguration).resources)
                .effectiveTheme(stored),
        )
        assertEquals(ReaderTheme.Green, stored.appearance.theme)
    }

    @Test
    fun preferencesSurviveStoreRecreationAndRemainAccountScoped() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString()
        val stored = ReaderPreferences(
            appearance = ReaderPreferences().appearance.copy(theme = ReaderTheme.Green),
            epub = ReaderEpubPreferences(
                flow = ReaderReadingMode.ContinuousScroll,
                fontSize = 22,
                lineHeight = 2.2,
                spreadMode = ReaderSpreadMode.Double,
            ),
            comic = ReaderPreferences().comic.copy(spreadMode = ReaderComicSpreadMode.Double),
            pdf = ReaderPreferences().pdf.copy(fit = ReaderPdfFit.Width),
        )
        AndroidReaderPreferencesStore(context, "server-$suffix", "user-a").save(stored)

        // The shared comic engine supports double spreads. Persistence must preserve
        // the requested preference; effective layout is decided by the engine.
        val restored = AndroidReaderPreferencesStore(context, "server-$suffix", "user-a").load()
        assertEquals(stored, restored)
        val mapper = ReadiumPreferencesMapper(context.resources)
        assertEquals(true, mapper.toReadium(restored, supportsTextLayout = true).scroll)
        val paged = restored.copy(epub = restored.epub.copy(flow = ReaderReadingMode.Paged))
        AndroidReaderPreferencesStore(context, "server-$suffix", "user-a").save(paged)
        val reopened = AndroidReaderPreferencesStore(context, "server-$suffix", "user-a").load()
        assertEquals(paged, reopened)
        assertEquals(false, mapper.toReadium(reopened, supportsTextLayout = true).scroll)
        assertEquals(
            ReaderPreferences(),
            AndroidReaderPreferencesStore(context, "server-$suffix", "user-b").load(),
        )
        assertEquals(
            ReaderPreferences(),
            AndroidReaderPreferencesStore(context, "other-server-$suffix", "user-a").load(),
        )
    }

    @Test
    fun readingProgressionAndWritingModeIndependentlyControlReadium() {
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val mapper = ReadiumPreferencesMapper(resources)
        val stored = ReaderPreferences(epub = ReaderEpubPreferences(
            readingProgression = ReaderReadingProgression.RightToLeft,
            writingMode = ReaderWritingMode.Horizontal,
            flow = ReaderReadingMode.Paged,
            spreadMode = ReaderSpreadMode.Double,
        ))
        val horizontal = mapper.toReadium(stored, supportsTextLayout = true)
        assertEquals(ReadingProgression.RTL, horizontal.readingProgression)
        assertEquals(false, horizontal.verticalText)
        assertEquals(false, horizontal.scroll)

        val verticalPreferences = stored.copy(epub = stored.epub.copy(
            readingProgression = ReaderReadingProgression.LeftToRight,
            writingMode = ReaderWritingMode.Vertical,
        ))
        val vertical = mapper.toReadium(verticalPreferences, supportsTextLayout = true)
        assertEquals(ReadingProgression.LTR, vertical.readingProgression)
        assertEquals(true, vertical.verticalText)
        assertEquals(true, vertical.scroll)

        val fixed = mapper.toReadium(verticalPreferences, supportsTextLayout = false)
        assertEquals(null, fixed.readingProgression)
        assertEquals(null, fixed.verticalText)
        assertEquals(false, fixed.scroll)
    }
}
