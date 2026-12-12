package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.features.reader.ReadAloud
import com.ermao.library.features.reader.application.ReaderScreenController
import com.ermao.library.shared.modules.tts.TtsPlaybackState
import com.ermao.library.ui.components.WarmPageIconAction
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.NumberFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpeechPanel(
    controller: ReaderScreenController,
    speech: ReadAloud,
    onClose: () -> Unit,
    onChapters: () -> Unit,
) {
    val display by speech.display.collectAsStateWithLifecycle()
    val phase = display.state.playbackState
    val playing = phase == TtsPlaybackState.Playing
    val starting = phase == TtsPlaybackState.Starting
    val ready = playing || phase == TtsPlaybackState.Paused
    val theme = WarmPageThemeValues
    val prefs = display.preferences
    val label = stringResource(when (display.state.failure?.code) {
        "TTS_CONTENT" -> R.string.reader_tts_empty
        "TTS_READ" -> R.string.reader_tts_read_error
        "TTS_POSITION" -> R.string.reader_tts_position_error
        "TTS_VOICE" -> R.string.reader_tts_voice_error
        "TTS_NETWORK" -> R.string.reader_tts_network_error
        "TTS_ENGINE" -> R.string.reader_tts_engine_error
        else -> when (phase) {
            TtsPlaybackState.Starting -> R.string.reader_tts_starting
            TtsPlaybackState.Playing -> R.string.reader_tts_playing
            TtsPlaybackState.Paused -> R.string.reader_tts_paused
            TtsPlaybackState.Completed -> R.string.reader_tts_end
            else -> R.string.reader_tts_hint
        }
    })
    ModalBottomSheet(
        onDismissRequest = onClose,
        containerColor = theme.colors.surface,
        contentColor = theme.colors.textPrimary,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = theme.spacing.two)
                .padding(bottom = theme.spacing.two),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.one),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(display.chapter ?: speech.title, style = theme.typography.headline,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(label, style = theme.typography.caption, color = theme.colors.textSecondary)
                }
                WarmPageIconAction(Icons.AutoMirrored.Filled.List, stringResource(R.string.reader_table_of_contents), onChapters)
                WarmPageIconAction(Icons.Filled.Close, stringResource(R.string.reader_tts_collapse), onClose)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                WarmPageIconAction(Icons.Filled.SkipPrevious, stringResource(R.string.reader_tts_previous),
                    { speech.skip(false) }, enabled = ready)
                FilledIconButton(
                    onClick = { if (playing) speech.pause() else controller.playTts() },
                    enabled = !starting,
                    modifier = Modifier.size(theme.components.controls.minimumTouchTarget).testTag("reader-tts-play-pause"),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = theme.colors.textPrimary, contentColor = theme.colors.surface,
                    ),
                ) {
                    Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        stringResource(if (playing) R.string.reader_tts_pause else R.string.reader_tts_play))
                }
                WarmPageIconAction(Icons.Filled.SkipNext, stringResource(R.string.reader_tts_next),
                    { speech.skip(true) }, enabled = ready)
                WarmPageIconAction(Icons.Filled.Stop, stringResource(R.string.reader_tts_stop),
                    controller::stopTts, Modifier.testTag("reader-tts-stop"), enabled = ready || starting)
            }
            if (ready || (!starting && display.voices.isNotEmpty())) {
                HorizontalDivider(color = theme.colors.divider)
                val formatted = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(prefs.speed)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.reader_tts_speed, formatted),
                        Modifier.weight(1f), style = theme.typography.headline)
                    WarmPageIconAction(Icons.Filled.Remove, stringResource(R.string.reader_tts_slower),
                        { speech.stepSpeed(false) }, Modifier.testTag("reader-tts-slower"),
                        enabled = prefs.speed > display.speeds.start)
                    WarmPageIconAction(Icons.Filled.RestartAlt, stringResource(R.string.reader_tts_normal),
                        { speech.configure(prefs.copy(speed = 1.0)) }, enabled = prefs.speed != 1.0)
                    WarmPageIconAction(Icons.Filled.Add, stringResource(R.string.reader_tts_faster),
                        { speech.stepSpeed(true) }, Modifier.testTag("reader-tts-faster"),
                        enabled = prefs.speed < display.speeds.endInclusive)
                }
                var expanded by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().testTag("reader-tts-voice")) {
                        Icon(Icons.Filled.RecordVoiceOver, null)
                        Spacer(Modifier.width(theme.spacing.one))
                        Text(prefs.voice?.let { "${it.language} · ${it.id}" } ?: stringResource(R.string.reader_tts_default_voice),
                            Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Filled.ArrowDropDown, null)
                    }
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.reader_tts_default_voice)) },
                            onClick = { expanded = false; speech.configure(prefs.copy(voice = null)) })
                        display.voices.forEach { voice ->
                            DropdownMenuItem(text = {
                                val availability = stringResource(if (voice.requiresNetwork) R.string.reader_tts_network else R.string.reader_tts_local)
                                Text("${voice.language} · ${voice.id} · $availability")
                            }, onClick = { expanded = false; speech.configure(prefs.copy(voice = voice)) })
                        }
                    }
                }
            }
        }
    }
}
