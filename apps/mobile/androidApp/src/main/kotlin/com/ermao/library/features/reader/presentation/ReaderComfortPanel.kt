package com.ermao.library.features.reader.presentation

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.sp
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.R
import com.ermao.library.features.reader.application.ReaderInputSession
import com.ermao.library.features.reader.application.ReaderComfortState
import com.ermao.library.shared.modules.reader.ReaderMorphology
import com.ermao.library.shared.modules.reader.ReaderComfort
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.ui.theme.WarmPageThemeValues

internal enum class ReaderDetail { Devices, Input, Auto, Search }

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
internal fun ReaderWindowLight(value: Float?) {
    val window = LocalView.current.context.activity()?.window ?: return
    val original = remember(window) { window.attributes.screenBrightness }
    DisposableEffect(window) {
        onDispose { window.attributes = window.attributes.apply { screenBrightness = original } }
    }
    LaunchedEffect(value, window) {
        window.attributes = window.attributes.apply { screenBrightness = value ?: original }
    }
}

@Composable
internal fun ComfortLink(label: String, summary: String = "", tag: String, enabled: Boolean = true, click: () -> Unit) {
    ReaderSettingLink(if (tag == "auto") "autoRead" else tag, label, summary,
        Modifier.testTag("reader-comfort-$tag"), enabled, onClick = click)
}

@Composable
internal fun ReaderEdgeLightSetting(prefs: ReaderPreferences, change: (ReaderPreferences) -> Unit) {
    val values = prefs.epub.comfort
    ReaderCompactToggle("edgeLight", stringResource(R.string.reader_comfort_edge), values.edgeLight,
        { change(prefs.copy(epub = prefs.epub.copy(comfort = values.copy(edgeLight = it)))) },
        description = stringResource(R.string.reader_comfort_light_hint))
}

internal val comfortRows = setOf("statusItems", "brightness", "autoRead", "inputBindings")

@Composable
internal fun ComfortSetting(
    id: String, label: String, owner: ReaderInputSession, morphology: ReaderMorphology, prefs: ReaderPreferences,
    change: (ReaderPreferences) -> Unit, open: (ReaderDetail) -> Unit,
) {
    val brightness by owner.brightness.collectAsStateWithLifecycle()
    val values = prefs.epub.comfort
    fun save(updated: ReaderComfort) = change(prefs.copy(epub = prefs.epub.copy(comfort = updated)))
    when (id) {
        "brightness" -> {
            val context = LocalContext.current
            val light = brightness ?: screenLight(context)
            ReaderSettingLine(id, label, true, 144.dp) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ReaderSlider(light, owner::light, null, true,
                        Modifier.weight(1f).semantics { contentDescription = label }.testTag("reader-comfort-brightness"),
                        compact = true)
                    val system = stringResource(R.string.reader_comfort_system)
                    TextButton({ owner.light(null) }, enabled = brightness != null,
                        modifier = Modifier.heightIn(min = READER_ANDROID_TOUCH_TARGET)
                            .semantics { contentDescription = system }) {
                        Text(stringResource(R.string.reader_brightness_auto), fontSize = Metrics.SettingValueSize.sp)
                    }
                }
            }
        }
        "statusItems" -> {
            var showing by remember { mutableStateOf(false) }
            val fields = listOfNotNull(
                if (values.showTitle) stringResource(R.string.reader_status_title) else null,
                if (values.showChapter) stringResource(R.string.reader_status_chapter) else null,
            )
            val summary = if (fields.isEmpty()) stringResource(R.string.reader_status_hidden) else fields.joinToString(" · ")
            ComfortLink(label, summary, tag = id) { showing = true }
            if (showing) ReaderActionSheet(label, { showing = false }, R.string.reader_settings_title) {
                ReaderSettingGroup {
                    ReaderCompactToggle("showTitle", stringResource(R.string.reader_comfort_title), values.showTitle,
                        { save(values.copy(showTitle = it)) })
                    ReaderSettingDivider()
                    ReaderCompactToggle("showChapter", stringResource(R.string.reader_comfort_chapter), values.showChapter,
                        { save(values.copy(showChapter = it)) })
                }
            }
        }
        "inputBindings", "tapZones" -> ComfortLink(label, if (id == "tapZones") stringResource(R.string.reader_comfort_custom) else "", id) {
            open(ReaderDetail.Input)
        }
        "autoRead" -> ComfortLink(label, stringResource(if (prefs.scrolls(morphology)) R.string.reader_comfort_continuous
            else R.string.reader_comfort_timed), "auto") { open(ReaderDetail.Auto) }
    }
}

internal fun ReaderPreferences.scrolls(morphology: ReaderMorphology = ReaderMorphology.Reflowable) = when (morphology) {
    ReaderMorphology.Reflowable -> epub.flow.wireValue == "scrolled" || epub.writingMode.wireValue == "vertical"
    ReaderMorphology.Comic -> comic.flow.wireValue == "scrolled"
    ReaderMorphology.Pdf -> pdf.flow.wireValue == "continuous"
}

@Composable
internal fun Modifier.comfortHighlight(interaction: MutableInteractionSource, selected: Boolean = false): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val colors = WarmPageThemeValues.colors
    return clip(RoundedCornerShape(12.dp)).background(when {
        pressed -> colors.actionAccent.copy(alpha = 0.24f)
        selected -> colors.accentSoft
        else -> Color.Transparent
    })
}

@Composable
internal fun DeviceSettingsPanel(
    service: com.ermao.library.shared.modules.reader.ReaderDeviceSync, state: ReaderComfortState?, preferences: ReaderPreferences, dismiss: () -> Unit,
    change: suspend (ReaderPreferences) -> Boolean,
) {
    val current by androidx.compose.runtime.rememberUpdatedState(preferences)
    androidx.compose.runtime.key(service) {
        ReaderDeviceSheet(
            sources = { service.sources() },
            apply = { id, selected ->
                val next = service.load(id, preferences, selected)
                next != null && current == preferences && change(next)
            },
            commonOnly = state == null,
            waiting = state?.waiting == true, saveFailed = state?.failedSave == true, dismiss = dismiss,
        )
    }
}
