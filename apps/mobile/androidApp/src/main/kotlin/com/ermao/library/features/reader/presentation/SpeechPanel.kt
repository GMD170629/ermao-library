package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.layout.*
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.*
import com.ermao.library.features.reader.SpeechDisplay
import com.ermao.library.features.reader.application.ReaderAdjacentChapters
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.shared.modules.tts.TtsVoice
import java.util.Locale
import com.ermao.library.R
import com.ermao.library.features.reader.ReadAloud
import com.ermao.library.features.reader.application.ReaderScreenController
import com.ermao.library.shared.modules.tts.TtsPlaybackState
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.NumberFormat

@Composable
internal fun SpeechPanel(
    controller: ReaderScreenController,
    speech: ReadAloud,
    display: SpeechDisplay,
    chapters: ReaderAdjacentChapters,
    browsing: Boolean,
    more: Boolean,
    onMore: (Boolean) -> Unit,
    onListen: (ReaderTocEntry?) -> Unit,
) {
    val theme = WarmPageThemeValues
    val phase = display.state.playbackState
    val playing = phase == TtsPlaybackState.Playing
    val starting = phase == TtsPlaybackState.Starting
    val chapter = display.chapter ?: speech.title
    val failure = display.state.failure
    val label = when {
        more -> stringResource(R.string.reader_tts_settings)
        failure != null -> stringResource(when (failure.code) {
            "TTS_CONTENT" -> R.string.reader_tts_empty
            "TTS_READ" -> R.string.reader_tts_read_error
            "TTS_POSITION" -> R.string.reader_tts_position_error
            "TTS_VOICE" -> R.string.reader_tts_voice_error
            "TTS_NETWORK" -> R.string.reader_tts_network_error
            else -> R.string.reader_tts_engine_error
        })
        starting -> stringResource(R.string.reader_tts_starting)
        browsing && playing -> stringResource(R.string.reader_tts_listening, chapter)
        else -> chapter
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = theme.spacing.two)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = theme.typography.headline, modifier = Modifier.weight(1f),
                maxLines = if (failure == null) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = { onMore(!more) }, modifier = Modifier.testTag("reader-tts-more")) {
                Text(stringResource(if (more) R.string.reader_tts_collapse else R.string.reader_tts_more))
                if (!more) Icon(Icons.Filled.MoreHoriz, null)
            }
        }
        if (more) {
            BackHandler { onMore(false) }
            SpeechSettings(display, speech, controller::stopTts)
        } else if (failure != null) {
            TextButton(onClick = controller::playTts) { Text(stringResource(R.string.reader_tts_retry)) }
        } else if (!starting) {
            if (browsing) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(controller::followTts, Modifier.weight(1f).testTag("reader-tts-follow")) {
                        Text(stringResource(R.string.reader_tts_follow))
                    }
                    TextButton({ onListen(null) }, Modifier.weight(1f).testTag("reader-tts-here")) {
                        Text(stringResource(R.string.reader_tts_here))
                    }
                }
            }
            val hasChapters = chapters.previous != null || chapters.next != null
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                if (hasChapters) TextButton(
                    onClick = { chapters.previous?.let(onListen) }, enabled = chapters.previous != null,
                    modifier = Modifier.weight(1f).testTag("reader-tts-previous"),
                ) { Text(stringResource(R.string.reader_previous_chapter)) }
                Button(
                    onClick = { if (playing) speech.pause() else speech.resume() },
                    modifier = Modifier.heightIn(min = theme.components.controls.minimumTouchTarget)
                        .testTag("reader-tts-play-pause"),
                    colors = ButtonDefaults.buttonColors(containerColor = theme.colors.textPrimary,
                        contentColor = theme.colors.surface),
                    contentPadding = PaddingValues(horizontal = theme.spacing.two),
                ) {
                    Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null)
                    Spacer(Modifier.width(theme.spacing.one))
                    Text(stringResource(if (playing) R.string.reader_tts_pause else R.string.reader_tts_play))
                }
                if (hasChapters) TextButton(
                    onClick = { chapters.next?.let(onListen) }, enabled = chapters.next != null,
                    modifier = Modifier.weight(1f).testTag("reader-tts-next"),
                ) { Text(stringResource(R.string.reader_next_chapter)) }
            }
        }
    }
}

@Composable
private fun SpeechSettings(display: SpeechDisplay, speech: ReadAloud, stop: () -> Unit) {
    val theme = WarmPageThemeValues
    val prefs = display.preferences
    val locale = LocalConfiguration.current.locales[0]
    val formatted = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 2
    }.format(prefs.speed)
    val reset = stringResource(R.string.reader_tts_normal)
    val default = stringResource(R.string.reader_tts_default_voice)
    val network = stringResource(R.string.reader_tts_network)
    val showLanguage = remember(display.voices) { display.voices.distinctBy { it.language }.size > 1 }
    fun name(voice: TtsVoice?): String {
        if (voice == null) return default
        val tag = Locale.forLanguageTag(voice.language)
        val language = tag.getDisplayName(locale)
        val name = when {
            language.isEmpty() -> voice.id
            voice.id.equals(tag.language, true) || voice.id.equals(tag.toLanguageTag(), true) -> language
            showLanguage -> "${voice.id} · $language"
            else -> voice.id
        }
        return if (voice.requiresNetwork) "$name · $network" else name
    }
    if (display.voices.isNotEmpty() || display.hasSpokenPosition) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.reader_tts_speed), Modifier.weight(1f))
            WarmPageIconAction(Icons.Filled.Remove, stringResource(R.string.reader_tts_slower),
                { speech.stepSpeed(false) }, Modifier.testTag("reader-tts-slower"), enabled = prefs.speed > display.speeds.start)
            TextButton(onClick = { speech.configure(prefs.copy(speed = 1.0)) },
                modifier = Modifier.semantics { onClick(label = reset, action = null) }) {
                Text(stringResource(R.string.reader_tts_rate, formatted))
            }
            WarmPageIconAction(Icons.Filled.Add, stringResource(R.string.reader_tts_faster),
                { speech.stepSpeed(true) }, Modifier.testTag("reader-tts-faster"), enabled = prefs.speed < display.speeds.endInclusive)
        }
        var expanded by remember { mutableStateOf(false) }
        Box {
            TextButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().testTag("reader-tts-voice"),
                contentPadding = PaddingValues(horizontal = theme.spacing.one)) {
                Text(stringResource(R.string.reader_tts_voice))
                Spacer(Modifier.width(theme.spacing.two))
                Text(name(prefs.voice), Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Filled.ArrowDropDown, null)
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                (listOf(null) + display.voices).forEach { voice ->
                    val checked = prefs.voice == voice
                    DropdownMenuItem(
                        text = { Text(name(voice)) },
                        trailingIcon = { if (checked) Icon(Icons.Filled.Check, null) },
                        modifier = Modifier.semantics { selected = checked },
                        onClick = {
                            expanded = false
                            if (!checked) speech.configure(prefs.copy(voice = voice))
                        },
                    )
                }
            }
        }
    }
    HorizontalDivider(color = theme.colors.divider)
    TextButton(onClick = stop, modifier = Modifier.fillMaxWidth().testTag("reader-tts-stop")) {
        Text(stringResource(R.string.reader_tts_stop))
    }
}
