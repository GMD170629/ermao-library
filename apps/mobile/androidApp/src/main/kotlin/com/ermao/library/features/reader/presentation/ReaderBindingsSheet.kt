package com.ermao.library.features.reader.presentation

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mouse
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.shared.modules.reader.ReaderComicTapLayout
import com.ermao.library.shared.modules.reader.ReaderComfortPolicy
import com.ermao.library.shared.modules.reader.ReaderBindingProfile
import com.ermao.library.shared.modules.reader.ReaderBindings
import com.ermao.library.shared.modules.reader.ReaderMorphology
import com.ermao.library.shared.modules.reader.ReaderPreferenceFields
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderSettingOption as CatalogOption
import com.ermao.library.ui.theme.LocalReaderEInk
import com.ermao.library.ui.theme.WarmPageThemeValues

private enum class BindingTab(val label: Int) {
    Zones(R.string.reader_comfort_zones), Keyboard(R.string.reader_comfort_keyboard), Mouse(R.string.reader_comfort_mouse)
}

private fun zoneIcon(action: String, rtl: Boolean) = when (action) {
    "previous", "next" -> if ((action == "next") != rtl) Icons.AutoMirrored.Outlined.ArrowForward else Icons.AutoMirrored.Outlined.ArrowBack
    "menu" -> Icons.Outlined.Menu
    "contents" -> Icons.AutoMirrored.Outlined.List
    "search" -> Icons.Outlined.Search
    "bookmark" -> Icons.Outlined.BookmarkBorder
    "notes" -> Icons.AutoMirrored.Outlined.Notes
    "appearance" -> Icons.Outlined.Palette
    "settings" -> Icons.Outlined.Settings
    "auto" -> Icons.Outlined.Timer
    else -> Icons.Outlined.Remove
}

@Composable
private fun BindingChoice(
    modifier: Modifier, selected: Boolean, onClick: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit,
) {
    val colors = WarmPageThemeValues.colors
    val eInk = LocalReaderEInk.current
    Surface(selected = selected, onClick = onClick, enabled = enabled, modifier = modifier,
        color = if (selected && !eInk) colors.accentSoft else colors.surfaceRaised,
        contentColor = if (selected) colors.actionAccent else colors.textPrimary,
        border = when {
            selected -> BorderStroke(if (eInk) 2.dp else 1.dp, colors.actionAccent)
            eInk -> BorderStroke(1.dp, colors.divider)
            else -> null
        },
        shape = RoundedCornerShape(12.dp)) {
        Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
internal fun ReaderBindingsSheet(
    preferences: ReaderPreferences, failed: Boolean, onChange: (ReaderPreferences) -> Unit,
    bindings: ReaderBindings,
    dismiss: () -> Unit,
) {
    val colors = WarmPageThemeValues.colors
    val actions = ReaderPreferenceFields.actions
    val keyLabels = actions + ReaderPreferenceFields.keyNavigation
    val mouse = ReaderPreferenceFields.mouse
    val locale = LocalConfiguration.current.locales[0]
    fun label(option: CatalogOption) = if (locale.language == "zh") option.chinese else option.english
    val morphology = bindings.format
    val comic = morphology == ReaderMorphology.Comic
    var area by remember { mutableStateOf("local") }
    val common = area == "common"
    val book = area == "book"
    val current = bindings.profile(common)
    val rtl = bindings.rtl
    val zones = if (book) bindings.guidedGrid() else bindings.grid(common)
    val keys = bindings.keys(common)
    val defaults = bindings.defaultKeys(preferences.interaction.keyboardPageTurn)
    fun applyProfile(next: ReaderBindingProfile) {
        if (next != current) onChange(ReaderComfortPolicy.update(preferences, morphology, common, next))
    }
    var tab by remember { mutableStateOf(BindingTab.Zones) }
    var zone by remember { mutableStateOf(4) }
    var mouseKey by remember { mutableStateOf(mouse.first().value) }
    var shortcut by remember { mutableStateOf("") }
    var recording by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    val tap = tab == BindingTab.Zones
    val keyboard = tab == BindingTab.Keyboard
    val key = if (keyboard) shortcut else mouseKey
    val selected = if (tap) zones[zone] else keys[key]
    fun save(action: String) {
        applyProfile(if (tap) current.withZone(zone, action) else current.withKey(key, action))
        if (keyboard && action.isEmpty()) shortcut = ""
    }

    ReaderActionSheet(stringResource(R.string.reader_comfort_bindings), dismiss,
        R.string.reader_bindings_close, "reader-bindings-close") {
        BackHandler(recording) { recording = false }
        // A touch-activated button may not take hardware keyboard focus. Capture on
        // the sheet so the first key is also handled when no button is focused.
        LaunchedEffect(recording) { if (recording) requester.requestFocus() }
        Column(Modifier.fillMaxWidth().height(GeneratedDesignTokens.ReaderControls.SettingsPanelHeight.dp).testTag("reader-detail-Input")
            .focusRequester(requester)
            .onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                if (!recording || event.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                if (event.keyCode == KeyEvent.KEYCODE_ESCAPE || event.keyCode == KeyEvent.KEYCODE_BACK) recording = false
                else readerShortcut(event).takeIf(String::isNotEmpty)?.let { name ->
                    shortcut = name
                    recording = false
                }
                true
            }
            .focusable(enabled = recording)) {
            ReaderChoiceRow(
                options = BindingTab.entries.map { item ->
                    ReaderCompactOption(item.name, stringResource(item.label), icon = when (item) {
                        BindingTab.Zones -> Icons.Outlined.GridOn
                        BindingTab.Keyboard -> Icons.Outlined.Keyboard
                        BindingTab.Mouse -> Icons.Outlined.Mouse
                    }, tag = "reader-tab-${item.name}")
                },
                value = tab.name, enabled = true, role = Role.Tab, compact = true,
                onChange = { recording = false; if (book) area = "local"; tab = BindingTab.valueOf(it) },
            )
            val scrolls = BindingTab.entries.map { rememberScrollState() }
            val scroll = scrolls[tab.ordinal]
            Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (failed) Text(stringResource(R.string.reader_preferences_save_failed))
                if (keyboard) ReaderCompactToggle("keyboard", stringResource(R.string.reader_input_defaults),
                    preferences.interaction.keyboardPageTurn, { enabled ->
                        onChange(preferences.copy(interaction = preferences.interaction.copy(keyboardPageTurn = enabled)))
                    }, description = stringResource(R.string.reader_input_defaults_hint))
                val localLabel = stringResource(when (morphology) {
                    ReaderMorphology.Comic -> R.string.reader_input_comic
                    ReaderMorphology.Pdf -> R.string.reader_input_pdf
                    ReaderMorphology.Reflowable -> R.string.reader_input_text
                })
                ReaderChoiceRow(
                    listOfNotNull(
                        if (tap && comic) ReaderCompactOption("book", stringResource(R.string.reader_input_book)) else null,
                        ReaderCompactOption("local", localLabel), ReaderCompactOption("common", stringResource(R.string.reader_input_all)),
                    ),
                    area, true, Role.RadioButton,
                    { area = it; shortcut = ""; recording = false },
                )
                if (common) Text(stringResource(R.string.reader_input_scope_hint), style = WarmPageThemeValues.typography.caption,
                    color = colors.textSecondary)
                if (tap) {
                    var choosing by remember { mutableStateOf(false) }
                    val presetTitle = stringResource(if (book) R.string.reader_input_book_layout else R.string.reader_input_preset)
                    val preset = if (book) preferences.comic.tapLayout.wireValue.let { if (it == "edges") "standard" else it }
                        else current.preset
                    val inherit = stringResource(R.string.reader_input_inherit)
                    val summary = ReaderPreferenceFields.presets.find { it.value == preset }?.let(::label)
                        ?: if (preset == "reversed") stringResource(R.string.reader_input_reversed) else inherit
                    ReaderSettingLink("inputBindings", presetTitle, summary) { choosing = true }
                    if (choosing) ReaderActionSheet(presetTitle, { choosing = false }) {
                        ReaderSettingGroup(Modifier.verticalScroll(rememberScrollState())) {
                            val choices = ReaderPreferenceFields.presets.map { it.value to label(it) }
                            val all = when {
                                book -> choices.filter { it.first in listOf("standard", "left", "right", "grid") }
                                common -> choices
                                else -> listOf("" to inherit) + choices
                            }
                            all.forEachIndexed { idx, (name, title) ->
                                if (idx > 0) ReaderSettingDivider()
                                ReaderSettingOption("inputBindings", title, name == preset) {
                                    if (book) {
                                        val layout = ReaderComicTapLayout.entries.firstOrNull { it.wireValue == name } ?: ReaderComicTapLayout.Edges
                                        onChange(preferences.copy(comic = preferences.comic.copy(tapLayout = layout)))
                                    } else applyProfile(current.withPreset(name))
                                    choosing = false
                                }
                            }
                        }
                    }
                    if (book) {
                        Text(stringResource(R.string.reader_input_book_hint), style = WarmPageThemeValues.typography.caption, color = colors.textSecondary)
                        Text(stringResource(R.string.reader_input_guided_preview), style = WarmPageThemeValues.typography.label)
                        Text(stringResource(R.string.reader_input_guided), style = WarmPageThemeValues.typography.caption, color = colors.textSecondary)
                    } else if (current.zones.isNotEmpty()) {
                        Text(stringResource(R.string.reader_input_custom_hint), style = WarmPageThemeValues.typography.caption, color = colors.textSecondary)
                    }
                    if (!book) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        ReaderPanelTool(R.string.reader_input_swap, Icons.Outlined.SwapHoriz, Modifier.weight(1f)) {
                            applyProfile(bindings.swap(common))
                        }
                        ReaderPanelTool(R.string.reader_comfort_preset, Icons.Outlined.Restore,
                            Modifier.weight(1f).testTag("reader-reset-zones"), enabled = current.zones.isNotEmpty()) {
                            applyProfile(current.restoreZones())
                        }
                    }
                    repeat(3) { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            repeat(3) { col ->
                                val n = row * 3 + col
                                val name = stringResource(R.string.reader_comfort_row, row + 1, col + 1)
                                BindingChoice(Modifier.weight(1f).heightIn(min = 68.dp).testTag("reader-zone-$n")
                                    .semantics { contentDescription = name }, !book && zone == n, { zone = n }, enabled = !book) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Icon(zoneIcon(zones[n], rtl), null, Modifier.size(GeneratedDesignTokens.ReaderControls.SettingIconSize.dp))
                                        Text(label(actions.first { it.value == zones[n] }), style = WarmPageThemeValues.typography.label,
                                            textAlign = TextAlign.Center)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    if (keyboard) {
                        ReaderPanelTool(if (recording) R.string.reader_comfort_cancel else R.string.reader_comfort_add,
                            if (recording) Icons.Outlined.Close else Icons.Outlined.Add,
                            Modifier.fillMaxWidth().testTag("reader-add-key")) { recording = !recording }
                    }
                    val names = if (keyboard) (keys.keys + defaults.keys + shortcut)
                        .filter { it.isNotEmpty() && mouse.none { m -> m.value == it } }.sorted()
                        else mouse.map { it.value }
                    if (recording || names.isEmpty()) {
                        ReaderPanelEmpty(Icons.Outlined.Keyboard,
                            if (recording) R.string.reader_comfort_press else R.string.reader_comfort_key_hint)
                    } else ReaderSettingGroup {
                        names.forEachIndexed { index, name ->
                            if (index > 0) ReaderSettingDivider()
                            val title = if (keyboard) name.uppercase(locale) else label(mouse.first { it.value == name })
                            val value = actions.firstOrNull { it.value == keys[name] }?.let(::label)
                                ?: keyLabels.firstOrNull { it.value == defaults[name] }?.let {
                                    label(it) + " · " + stringResource(R.string.reader_input_default)
                                }
                                ?: stringResource(if (keyboard) R.string.reader_comfort_assign else R.string.reader_comfort_default)
                            ReaderSettingOption(if (keyboard) "keyboard" else "mouse", title, name == key,
                                Modifier.testTag("reader-comfort-$name")
                                    .then(if (name == key && !LocalReaderEInk.current) Modifier.background(colors.accentSoft) else Modifier),
                                summary = value) {
                                if (keyboard) shortcut = name else mouseKey = name
                            }
                        }
                    }
                }
                if (!book && !recording && (tap || key.isNotEmpty())) {
                    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.reader_comfort_choose), Modifier.weight(1f),
                            style = WarmPageThemeValues.typography.label, color = colors.textSecondary)
                        if (tap) ReaderPanelTool(R.string.reader_input_restore_cell, Icons.Outlined.Restore,
                            Modifier.testTag("reader-reset-zone"), enabled = !current.zones.getOrNull(zone).isNullOrEmpty()) {
                            save("")
                        }
                    }
                    if (!tap && key in current.keys) {
                        val fallback = bindings.fallbackKey(key, common, preferences.interaction.keyboardPageTurn)
                        val target = keyLabels.firstOrNull { it.value == fallback }
                        val message = if (target != null) stringResource(R.string.reader_input_key_restore, label(target))
                            else stringResource(if (keyboard) R.string.reader_input_key_clear else R.string.reader_input_mouse_clear)
                        Text(message, style = WarmPageThemeValues.typography.caption, color = colors.textSecondary)
                    }
                    val options = actions.filterNot { !common && comic && it.value == "search" }.map { it.value to label(it) } + if (tap) emptyList() else listOf("" to stringResource(when {
                        !keyboard && !common -> R.string.reader_input_inherit
                        !keyboard -> R.string.reader_comfort_default
                        key !in current.keys -> R.string.reader_comfort_cancel
                        else -> R.string.reader_comfort_remove
                    }))
                    val style = WarmPageThemeValues.typography.callout.copy(fontSize = Metrics.SettingValueSize.sp)
                    val measurer = rememberTextMeasurer()
                    val widest = options.maxOf { measurer.measure(it.second, style, softWrap = false).size.width }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val required = with(LocalDensity.current) { widest.toDp() } + Metrics.SettingIconSize.dp + 12.dp
                        val columns = if (required * 3 + 12.dp <= maxWidth) 3 else 2
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            options.chunked(columns).forEach { group ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    group.forEach { (value, title) ->
                                        val active = if (value.isEmpty()) !keyboard && key !in current.keys else value == selected
                                        BindingChoice(Modifier.weight(1f).testTag("reader-action-$value"), active, { save(value) }) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Icon(if (value.isEmpty()) Icons.Outlined.Restore else zoneIcon(value, rtl), null,
                                                    Modifier.size(Metrics.SettingIconSize.dp))
                                                Text(title, style = style, textAlign = TextAlign.Center)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
