package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.features.reader.application.AutoReading
import com.ermao.library.features.reader.application.ReaderComfortState
import com.ermao.library.features.reader.application.ReaderReadingComfort
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
internal fun ReaderAutoSheet(
    owner: ReaderReadingComfort, preferences: ReaderPreferences, speaking: Boolean,
    apply: suspend (ReaderPreferences) -> Boolean, start: () -> Unit, parent: Int?, dismiss: () -> Unit,
) {
    val current by owner.state.collectAsStateWithLifecycle()
    val active = current.auto != AutoReading.Off
    var scrolling by remember(owner) { mutableStateOf(if (active) current.scrolling else preferences.scrolls()) }
    var seconds by remember(owner) { mutableStateOf(current.seconds) }
    var speed by remember(owner) { mutableStateOf(current.speed.roundToInt()) }
    var applying by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val amount = if (scrolling) speed else seconds
    val colors = WarmPageThemeValues.colors
    val shape = RoundedCornerShape(12.dp)
    val label = stringResource(if (scrolling) R.string.reader_comfort_speed else R.string.reader_comfort_interval)
    LaunchedEffect(applying, speaking) {
        if (!applying) return@LaunchedEffect
        if (speaking) { applying = false; return@LaunchedEffect }
        val flow = if (scrolling) ReaderReadingMode.ContinuousScroll else ReaderReadingMode.Paged
        if (preferences.epub.flow != flow && !apply(preferences.copy(epub = preferences.epub.copy(flow = flow)))) {
            failed = true
            applying = false
            return@LaunchedEffect
        }
        start()
        owner.start(scrolling, seconds, speed.toFloat())
    }
    ReaderActionSheet(stringResource(R.string.reader_comfort_auto), dismiss, parent,
        R.string.reader_auto_close, "reader-auto-close") {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .testTag("reader-detail-Auto"), horizontalAlignment = Alignment.CenterHorizontally) {
            ReaderChoiceRow(
                options = listOf(
                    ReaderCompactOption("page", stringResource(R.string.reader_auto_page),
                        icon = Icons.AutoMirrored.Filled.MenuBook, tag = "reader-auto-page"),
                    ReaderCompactOption("scroll", stringResource(R.string.reader_auto_scroll),
                        icon = Icons.Default.VerticalAlignBottom, tag = "reader-auto-scroll"),
                ),
                value = if (scrolling) "scroll" else "page",
                enabled = true, role = Role.RadioButton, onChange = { scrolling = it == "scroll" },
            )
            ReaderSettingGroup {
                ReaderSettingLine(if (scrolling) "autoSpeed" else "autoInterval", label, true, 178.dp) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                        ReaderPanelIconButton(stringResource(R.string.reader_auto_less), Icons.Default.Remove,
                            Modifier.testTag("reader-auto-less"), enabled = amount > 1) {
                            if (scrolling) speed-- else seconds--
                        }
                        val value = java.text.NumberFormat.getIntegerInstance().format(amount)
                        val unit = stringResource(if (scrolling) R.string.reader_auto_pixels else R.string.reader_auto_unit)
                        Text("$value $unit", Modifier.weight(1f, fill = false),
                            style = WarmPageThemeValues.typography.label, fontSize = Metrics.SettingValueSize.sp,
                            color = colors.textPrimary, textAlign = TextAlign.Center)
                        ReaderPanelIconButton(stringResource(R.string.reader_auto_more), Icons.Default.Add,
                            Modifier.testTag("reader-auto-more"), enabled = amount < (if (scrolling) 150 else 120)) {
                            if (scrolling) speed++ else seconds++
                        }
                    }
                }
                ReaderSettingDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
                    if (scrolling) {
                        ReaderSlider(speed.toFloat(), { speed = it.roundToInt() }, null, true,
                            Modifier.fillMaxWidth().semantics { contentDescription = label }.testTag("reader-comfort-rate"),
                            valueRange = 1f..150f, compact = true)
                    } else {
                        ReaderChoiceRow(
                            options = listOf(5, 10, 15, 20, 30).map { value ->
                                ReaderCompactOption(value.toString(), stringResource(R.string.reader_auto_preset, value),
                                    tag = "reader-auto-$value")
                            },
                            value = seconds.toString(), enabled = true,
                            role = Role.RadioButton, onChange = { seconds = it.toInt() },
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Button({ applying = true }, Modifier.fillMaxWidth().heightIn(min = READER_ANDROID_TOUCH_TARGET).testTag("reader-comfort-start"),
                enabled = !speaking && !applying, shape = shape) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(Metrics.SettingIconSize.dp))
                Spacer(Modifier.size(4.dp))
                Text(stringResource(when {
                    active -> R.string.reader_auto_continue
                    scrolling -> R.string.reader_auto_flow
                    else -> R.string.reader_auto_start
                }))
            }
            Text(stringResource(when {
                failed -> R.string.reader_preferences_save_failed
                speaking -> R.string.reader_comfort_speech_hint
                active -> R.string.reader_auto_paused
                else -> R.string.reader_auto_hint
            }), Modifier.padding(vertical = 12.dp), style = WarmPageThemeValues.typography.caption,
                color = if (failed) MaterialTheme.colorScheme.error else colors.textSecondary, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun ReaderAutoBar(owner: ReaderReadingComfort, state: ReaderComfortState, adjust: () -> Unit) {
    val running = state.auto == AutoReading.Running
    var remaining by remember(owner, running, state.seconds) { mutableStateOf(owner.remainingMs()) }
    LaunchedEffect(owner, running, state.scrolling, state.seconds) {
        while (running && !state.scrolling) {
            remaining = owner.remainingMs()
            delay(100)
        }
    }
    Column(Modifier.fillMaxWidth().testTag("reader-auto-bar")) {
        if (!state.scrolling) LinearProgressIndicator(progress = { 1f - remaining / (state.seconds * 1000f) },
            modifier = Modifier.fillMaxWidth().height(2.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AutoBarAction("toggle", if (running) Icons.Default.Pause else Icons.Default.PlayArrow,
                if (running) R.string.reader_auto_pause else R.string.reader_auto_resume,
                if (running) R.string.reader_comfort_pause else R.string.reader_comfort_resume) {
                if (running) owner.pause() else owner.start()
            }
            AutoBarAction("adjust", Icons.Default.Tune, R.string.reader_auto_adjust, onClick = adjust)
            AutoBarAction("stop", Icons.Default.Stop, R.string.reader_auto_end, R.string.reader_comfort_stop, owner::stop)
        }
    }
}

@Composable
private fun RowScope.AutoBarAction(
    tag: String, icon: ImageVector, label: Int, description: Int = label, onClick: () -> Unit,
) {
    val action = stringResource(description)
    TextButton(onClick, Modifier.weight(1f).heightIn(min = 48.dp).testTag("reader-auto-$tag")
        .semantics { contentDescription = action }) {
        Icon(icon, null, Modifier.size(18.dp))
        Text(stringResource(label), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge)
    }
}
