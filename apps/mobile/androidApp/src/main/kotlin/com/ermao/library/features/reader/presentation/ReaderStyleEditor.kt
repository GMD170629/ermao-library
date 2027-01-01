package com.ermao.library.features.reader.presentation

import android.graphics.BitmapFactory
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.core.graphics.scale
import androidx.core.graphics.toColorInt
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.features.reader.application.ReaderStyleAssets
import com.ermao.library.shared.modules.reader.ReaderSettingsCatalog
import com.ermao.library.shared.modules.reader.ReaderCustomTheme
import com.ermao.library.shared.modules.reader.ReaderLocalFont
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderStyleLibrary
import com.ermao.library.shared.modules.reader.ReaderTheme
import com.ermao.library.ui.components.WarmPageInsetAction
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.ermao.library.ui.theme.readerColors
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ReaderStyleEditor(
    setting: com.ermao.library.shared.modules.reader.ReaderSettingDefinition,
    chinese: Boolean,
    preferences: ReaderPreferences,
    assets: ReaderStyleAssets,
    assetRevision: Int,
    onUpdate: (ReaderPreferences) -> Unit,
) {
    val fonts = setting.id == "fontFamily"
    val theme = WarmPageThemeValues
    val personal = preferences.epub.personal
    val active = ReaderStyleLibrary.theme(preferences, isSystemInDarkTheme())
    val selected = ReaderStyleLibrary.active(personal, active)
    var deleting by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(preferences)
    val update by rememberUpdatedState(onUpdate)
    var draft by remember { mutableStateOf<ReaderCustomTheme?>(null) }
    var paper by remember { mutableStateOf<ByteArray?>(null) }
    var saving by remember { mutableStateOf(false) }
    var importLatin by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<ReaderLocalFont?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            error = false
            var pending: String? = null
            try {
                val (fileName, bytes) = withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: uri.lastPathSegment.orEmpty()
                    val data = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
                    if (!fonts) {
                        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(data, 0, data.size, size)
                        require(size.outWidth > 0 && size.outHeight > 0)
                    }
                    displayName.substringBeforeLast('.').ifBlank { displayName } to data
                }
                if (fonts) {
                    val id = assets.save(bytes)
                    pending = id
                    checkNotNull(assets.typeface(id))
                    val old = restoring
                    val original = current.epub.personal
                    val stored = ReaderStyleLibrary.saveFont(current, ReaderLocalFont(id, old?.name ?: fileName))
                    var next = if (old != null) ReaderStyleLibrary.deleteFont(stored, old.id) else stored
                    if (old == null) next = ReaderStyleLibrary.selectFont(next, id, importLatin)
                    else if (original.chineseFont == old.id) next = ReaderStyleLibrary.selectFont(next, id, false)
                    if (old != null && original.latinFont == old.id) next = ReaderStyleLibrary.selectFont(next, id, true)
                    update(next)
                } else if (draft == null) {
                    val id = assets.save(bytes)
                    pending = id
                    update(ReaderStyleLibrary.withPaper(current, "image", id))
                } else {
                    val previous = draft ?: return@launch
                    paper = bytes
                    draft = previous.copy(backgroundId = "", texture = "none")
                }
                pending = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                pending?.let { assets.remove(it) }
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        if (fonts) {
            var showingFonts by remember { mutableStateOf(false) }
            val label = if (chinese) setting.chinese else setting.english
            val currentFont = personal.fonts.firstOrNull { it.id == personal.chineseFont }?.name
                ?: setting.options.firstOrNull { it.value == preferences.epub.fontFamily.wireValue }?.let {
                    if (chinese) it.chinese else it.english
                }
            ComfortLink(label, currentFont.orEmpty(), tag = "fontFamily") { showingFonts = true }
            if (showingFonts) ReaderActionSheet(label, { showingFonts = false }) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    ReaderFonts(preferences, assets, assetRevision, { font, latin ->
                        restoring = font
                        importLatin = latin
                        pick.launch(arrayOf("*/*"))
                    }, { deleting = it }, onUpdate)
                    if (error) Text(stringResource(R.string.reader_style_invalid), color = theme.colors.textSecondary)
                }
            }
        } else if (setting.id == "customThemes") {
            val follow = if (!selected?.backgroundId.isNullOrEmpty()) stringResource(R.string.reader_style_theme_image)
                else stringResource(R.string.reader_style_follow)
            val options = listOf("theme" to follow) + paperOptions() +
                if (personal.paperImage.isNotEmpty()) listOf("image" to stringResource(R.string.reader_style_image)) else emptyList()
            PaperChoice(personal.paper, options,
                onImport = { pick.launch(arrayOf("image/*")) },
                onRemove = if (personal.paperImage.isEmpty()) null else ({
                    onUpdate(ReaderStyleLibrary.withPaper(preferences, if (personal.paper == "image") "theme" else personal.paper, ""))
                }),
            ) { onUpdate(ReaderStyleLibrary.withPaper(preferences, it, personal.paperImage)) }
        } else {
            val titleText = stringResource(R.string.reader_style_newtheme)
            ReaderThemeChoices(
                setting, selected?.id ?: active.wireValue, chinese, true,
                onChange = { onUpdate(ReaderStyleLibrary.selectTheme(preferences, it)) },
                custom = personal.themes,
                onEdit = { draft = it },
                onDelete = { deleting = it },
                onAdd = {
                    val colors = readerColors(active)
                    draft = ReaderCustomTheme(
                        UUID.randomUUID().toString(), titleText, active, colors.canvas.hex(), colors.textPrimary.hex(),
                        colors.actionAccent.hex(), "none", "",
                    )
                },
            )
            draft?.let { editing ->
                val cancel = { paper = null; draft = null; error = false }
                ReaderActionSheet(stringResource(R.string.reader_style_theme), { if (!saving) cancel() },
                    canHide = { !saving }) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ReaderThemeDraft(
                            editing, assets, assetRevision, paper, saving, change = { draft = it },
                            chooseImage = { pick.launch(arrayOf("image/*")) }, clearImage = { paper = null },
                            onCancel = cancel,
                            onSave = { item ->
                                val bytes = paper
                                saving = true
                                scope.launch {
                                    try {
                                        val next = if (bytes == null) item else item.copy(backgroundId = assets.save(bytes))
                                        update(ReaderStyleLibrary.saveTheme(current, next))
                                        paper = null
                                        draft = null
                                        error = false
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        error = true
                                    } finally {
                                        saving = false
                                    }
                                }
                            },
                        )
                        if (error) Text(stringResource(R.string.reader_style_invalid), color = theme.colors.textSecondary)
                    }
                }
            }
        }
        if (!fonts && draft == null && error) Text(stringResource(R.string.reader_style_invalid), color = theme.colors.textSecondary)
    }
    deleting?.let { id ->
        ReaderConfirm(stringResource(R.string.reader_style_remove), R.string.reader_style_delete, { deleting = null }) {
            onUpdate(if (fonts) ReaderStyleLibrary.deleteFont(preferences, id) else ReaderStyleLibrary.deleteTheme(preferences, id))
            deleting = null
        }
    }
}

internal fun Color.hex() = "#%06X".format(toArgb() and 0xffffff)

@Composable
private fun paperOptions() = listOf(
    "none" to stringResource(R.string.reader_style_plain),
    "paper" to stringResource(R.string.reader_style_paper),
    "linen" to stringResource(R.string.reader_style_linen),
    "grid" to stringResource(R.string.reader_paper_grid),
    "lines" to stringResource(R.string.reader_paper_lines),
    "dots" to stringResource(R.string.reader_paper_dots),
    "mist" to stringResource(R.string.reader_paper_mist),
    "dusk" to stringResource(R.string.reader_paper_dusk),
    "aurora" to stringResource(R.string.reader_paper_aurora),
)

@Composable
private fun StyleChoice(
    label: String, selected: String, items: List<Pair<String, String>>,
    onImport: (() -> Unit)? = null,
    onSelect: (String) -> Unit,
) {
    ReaderSettingHeading(label, Modifier.padding(top = WarmPageThemeValues.spacing.one))
    ReaderSettingGroup {
        items.forEachIndexed { index, (id, name) ->
            if (index > 0) ReaderSettingDivider()
            ReaderSettingOption("fontFamily", name, id == selected) { if (selected != id) onSelect(id) }
        }
        if (onImport != null) {
            ReaderSettingDivider()
            ReaderSettingAction("importFont", stringResource(R.string.reader_style_importfont), onClick = onImport)
        }
    }
}

@Composable
private fun ReaderFonts(
    preferences: ReaderPreferences, assets: ReaderStyleAssets, assetRevision: Int, pick: (ReaderLocalFont?, Boolean) -> Unit,
    remove: (String) -> Unit, update: (ReaderPreferences) -> Unit,
) {
    val personal = preferences.epub.personal
    var edit by remember { mutableStateOf<ReaderLocalFont?>(null) }
    val zh = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language == "zh"
    val setting = ReaderSettingsCatalog.androidSettings.first { it.id == "fontFamily" }
    val builtIns = setting.options.map { it.value to if (zh) it.chinese else it.english }
    val options = personal.fonts.map { it.id to it.name }
    val missing by produceState(emptySet<String>(), personal.fonts, assetRevision) {
        value = personal.fonts.filter { assets.typeface(it.id) == null }.mapTo(mutableSetOf()) { it.id }
    }
    val primary = personal.chineseFont.ifEmpty { preferences.epub.fontFamily.wireValue }
    StyleChoice(stringResource(R.string.reader_style_chinese), primary, builtIns + options, onImport = { pick(null, false) }) { id ->
        if (builtIns.any { it.first == id }) {
            update(ReaderStyleLibrary.selectFont(setting.change(preferences, id), "", false))
        } else {
            update(ReaderStyleLibrary.selectFont(preferences, id, false))
        }
    }
    StyleChoice(stringResource(R.string.reader_style_latin), personal.latinFont,
        listOf("" to stringResource(R.string.reader_style_match), "serif" to stringResource(R.string.reader_style_serif),
            "sans-serif" to stringResource(R.string.reader_style_sans), "monospace" to stringResource(R.string.reader_style_mono)) + options,
        onImport = { pick(null, true) }) {
        update(ReaderStyleLibrary.selectFont(preferences, it, true))
    }
    personal.fonts.forEach { font ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val item = edit
            if (item?.id == font.id) {
                var name by remember(font.id) { mutableStateOf(item.name) }
                OutlinedTextField(name, { name = it }, Modifier.weight(1f), singleLine = true, label = { Text(stringResource(R.string.reader_style_fontname)) })
                TextButton(onClick = { edit = null }) { Text(stringResource(R.string.reader_style_cancel)) }
                TextButton(enabled = name.isNotBlank(), onClick = {
                    update(ReaderStyleLibrary.saveFont(preferences, item.copy(name = name.trim())))
                    edit = null
                }) { Text(stringResource(R.string.reader_style_save)) }
            } else {
                Text(font.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { edit = font }) { Icon(Icons.Default.Edit, stringResource(R.string.reader_style_rename), Modifier.size(Metrics.SettingIconSize.dp)) }
                IconButton(onClick = { remove(font.id) }) { Icon(Icons.Default.Delete, stringResource(R.string.reader_style_delete), Modifier.size(Metrics.SettingIconSize.dp)) }
            }
        }
        if (font.id in missing) TextButton(onClick = { pick(font, false) }) { Text(stringResource(R.string.reader_style_missing)) }
    }
}

@Composable
private fun ReaderThemeDraft(
    draft: ReaderCustomTheme, assets: ReaderStyleAssets, assetRevision: Int, paper: ByteArray?, saving: Boolean,
    change: (ReaderCustomTheme) -> Unit, chooseImage: () -> Unit, clearImage: () -> Unit,
    onCancel: () -> Unit, onSave: (ReaderCustomTheme) -> Unit,
) {
    val theme = WarmPageThemeValues
    var name by remember(draft.id) { mutableStateOf(draft.name) }
    val base = readerColors(draft.base)
    val image = androidx.compose.runtime.key(assetRevision) { rememberPaperImage(draft.backgroundId, assets, paper) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
        ReaderThemeSample(draft, image)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.reader_style_themename)) })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            ReaderColorField(stringResource(R.string.reader_style_text), draft.color, { change(draft.copy(color = it)) }) {
                ReaderThemeSample(draft.copy(color = it), image)
            }
            ReaderColorField(stringResource(R.string.reader_style_background), draft.background, { change(draft.copy(background = it)) }) {
                ReaderThemeSample(draft.copy(background = it), image)
            }
            ReaderColorField(stringResource(R.string.reader_style_link), draft.link, { change(draft.copy(link = it)) }) {
                ReaderThemeSample(draft.copy(link = it), image)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            ReaderColorField(stringResource(R.string.reader_style_panel), draft.panel.ifEmpty { base.surface.hex() }, { change(draft.copy(panel = it)) }) {
                ReaderThemeSample(draft.copy(panel = it), image)
            }
            ReaderColorField(stringResource(R.string.reader_style_paneltext), draft.panelText.ifEmpty { base.textPrimary.hex() }, { change(draft.copy(panelText = it)) }) {
                ReaderThemeSample(draft.copy(panelText = it), image)
            }
            ReaderColorField(stringResource(R.string.reader_style_accent), draft.accent.ifEmpty { base.actionAccent.hex() }, { change(draft.copy(accent = it)) }) {
                ReaderThemeSample(draft.copy(accent = it), image)
            }
        }
        ReaderChoiceRow(
            options = listOf(
                ReaderCompactOption("day", stringResource(R.string.reader_style_day)),
                ReaderCompactOption("night", stringResource(R.string.reader_style_night)),
            ),
            value = if (draft.base == ReaderTheme.Night || draft.base == ReaderTheme.Black) "night" else "day",
            enabled = true, role = Role.RadioButton,
            onChange = { change(draft.copy(base = if (it == "night") ReaderTheme.Night else ReaderTheme.Day)) },
        )
        PaperChoice(if (paper != null || draft.backgroundId.isNotEmpty()) "image" else draft.texture, paperOptions()) { clearImage(); change(draft.copy(texture = it, backgroundId = "")) }
        ReaderActionRow {
            ReaderActionButton(stringResource(R.string.reader_style_image), Icons.Default.Image, enabled = !saving, onClick = chooseImage)
            if (paper != null || draft.backgroundId.isNotEmpty()) {
                ReaderActionButton(stringResource(R.string.reader_style_removeimage), Icons.Default.Delete, destructive = true) {
                    clearImage()
                    change(draft.copy(backgroundId = ""))
                }
            }
        }
        ReaderActionRow {
            ReaderActionButton(stringResource(R.string.reader_style_cancel), Icons.Default.Close, enabled = !saving, onClick = onCancel)
            ReaderActionButton(stringResource(R.string.reader_style_save), Icons.Default.Check, enabled = !saving && name.isNotBlank()) {
                onSave(draft.copy(name = name.trim()))
            }
        }
    }
}

// A small filtered bitmap keeps fine details (including text in screenshots) out of the
// reading layer on all supported Android versions. Never resample the stored file.
@Composable
private fun rememberPaperImage(id: String, assets: ReaderStyleAssets?, pending: ByteArray? = null): androidx.compose.ui.graphics.ImageBitmap? {
    return androidx.compose.runtime.key(id, assets, pending) {
        produceState<androidx.compose.ui.graphics.ImageBitmap?>(null) {
            value = withContext(Dispatchers.IO) {
                val bytes = pending ?: id.takeIf { it.isNotEmpty() }?.let { assets?.read(it) } ?: return@withContext null
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                val shorter = minOf(options.outWidth, options.outHeight)
                if (shorter <= 0) return@withContext null
                options.inJustDecodeBounds = false
                options.inSampleSize = 1
                while (shorter / options.inSampleSize >= 96) options.inSampleSize *= 2
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return@withContext null
                val scale = minOf(1f, 48f / minOf(bitmap.width, bitmap.height))
                bitmap.scale(
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1), true).asImageBitmap()
            }
        }.value
    }
}

@Composable
private fun PaperImage(image: androidx.compose.ui.graphics.ImageBitmap, modifier: Modifier) {
    Image(image, null, modifier, contentScale = ContentScale.Crop, alpha = .24f,
        filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
}

internal data class ReaderPagePaper(
    val background: Color,
    val ink: Color,
    val accent: Color,
    val texture: String,
    val image: ImageBitmap?,
)

@Composable
internal fun rememberReaderPagePaper(
    preferences: ReaderPreferences, custom: ReaderCustomTheme?, assets: ReaderStyleAssets?, enabled: Boolean,
): ReaderPagePaper {
    val colors = WarmPageThemeValues.colors
    val personal = preferences.epub.personal
    val id = if (enabled) ReaderStyleLibrary.paperImage(personal, custom) else ""
    return ReaderPagePaper(
        colors.canvas, custom?.let { Color(it.color.toColorInt()) } ?: colors.textPrimary,
        colors.actionAccent, if (enabled) ReaderStyleLibrary.texture(personal, custom) else "none",
        rememberPaperImage(id, assets),
    )
}

@Composable
internal fun ReaderPaperBackdrop(paper: ReaderPagePaper, modifier: Modifier) {
    if (paper.image != null) PaperImage(paper.image, modifier)
    else PaperLayer(paper.texture, paper.background.luminance() < .45f, modifier)
}

@Composable
private fun PaperLayer(texture: String, dark: Boolean, modifier: Modifier) {
    if (texture == "none" || texture == "image" || texture == "theme") return
    Canvas(modifier) { drawPaperTexture(texture, dark) }
}

internal fun DrawScope.drawPaperTexture(texture: String, dark: Boolean) {
    if (texture == "none" || texture == "image" || texture == "theme") return
    val ink = if (dark) Color.White else Color(0xff38260c)
    val tint = when (texture) {
        "mist" -> Color(0xff438c86)
        "dusk" -> Color(0xffe47b55)
        "aurora" -> Color(0xff5767e5)
        else -> null
    }
    if (tint != null) {
        drawRect(Brush.linearGradient(listOf(tint.copy(alpha = .23f), Color.Transparent, tint.copy(alpha = .24f))))
        when (texture) {
            "mist" -> for (x in listOf(-.42f, .36f)) {
                drawOval(tint.copy(alpha = .18f), Offset(x * size.width, size.height * (.7f - x / 4)),
                    androidx.compose.ui.geometry.Size(size.width * 1.2f, size.height * .8f))
            }
            "dusk" -> drawRect(Brush.radialGradient(listOf(Color(0x7dffb544), Color.Transparent),
                Offset(size.width * .78f, size.height * .22f), size.minDimension * .48f))
            else -> drawRect(Brush.radialGradient(listOf(Color(0x701dcfac), Color.Transparent),
                Offset(size.width * .18f, size.height * .22f), size.minDimension * .8f))
        }
    } else if (texture == "dots") {
        val gap = 15.dp.toPx()
        for (x in 0..(size.width / gap).toInt()) for (y in 0..(size.height / gap).toInt())
            drawCircle(ink.copy(alpha = .24f), 1.dp.toPx(), Offset(x * gap, y * gap))
    } else if (texture == "paper") {
        val random = kotlin.random.Random(42)
        repeat((size.width * size.height / 36.dp.toPx() / density).toInt()) {
            drawCircle(ink.copy(alpha = .09f + random.nextFloat() * .12f), (.5f + random.nextFloat() * .65f).dp.toPx(),
                Offset(random.nextFloat() * size.width, random.nextFloat() * size.height))
        }
    } else {
        val gap = (if (texture == "linen") 5 else 24).dp.toPx()
        if (texture != "lines") for (x in 0..(size.width / gap).toInt())
            drawLine(ink.copy(alpha = .13f), Offset(x * gap, 0f), Offset(x * gap, size.height), 1.dp.toPx())
        for (y in 0..(size.height / gap).toInt())
            drawLine(ink.copy(alpha = .12f), Offset(0f, y * gap), Offset(size.width, y * gap), 1.dp.toPx())
    }
}

@Composable
private fun PaperChoice(
    selected: String, items: List<Pair<String, String>>, onImport: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null, onSelect: (String) -> Unit,
) {
    val theme = WarmPageThemeValues
    val colors = theme.colors
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.reader_style_paper_background)
    ReaderSettingLink("paper", label,
        items.firstOrNull { it.first == selected }?.second ?: stringResource(R.string.reader_style_image),
        Modifier.testTag(if (onImport == null) "reader-draft-paper" else "reader-paper")) { open = true }
    if (!open) return
    ReaderActionSheet(label, { open = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            val groups = listOf(listOf("theme", "image"), listOf("none", "paper", "linen", "grid", "lines", "dots"), listOf("mist", "dusk", "aurora"))
            groups.forEachIndexed { group, ids ->
                if (group > 0) Text(stringResource(if (group == 1) R.string.reader_textures else R.string.reader_backgrounds),
                    Modifier.padding(vertical = 6.dp), style = theme.typography.caption, color = colors.textSecondary)
                items.filter { it.first in ids }.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (id, choice) ->
                            val active = id == selected
                            val shape = RoundedCornerShape(10.dp)
                            Box(Modifier.weight(1f).heightIn(min = if (group == 0) READER_ANDROID_TOUCH_TARGET else 60.dp).clip(shape)
                                .background(colors.canvas).border(if (active) 2.dp else 1.dp, if (active) colors.actionAccent else colors.divider, shape)
                                .selectable(active) { onSelect(id); open = false }, contentAlignment = Alignment.Center) {
                                PaperLayer(id, colors.canvas.luminance() < .45f, Modifier.matchParentSize())
                                Text(choice, Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                                    style = theme.typography.caption, color = colors.textPrimary)
                                if (active) Icon(Icons.Default.Check, null, Modifier.align(Alignment.TopEnd).padding(4.dp).size(Metrics.SettingCheckSize.dp), tint = colors.actionAccent)
                            }
                        }
                    }
                }
            }
            if (onImport != null) ReaderActionRow {
                ReaderActionButton(stringResource(R.string.reader_style_pick_image), Icons.Default.Image) { open = false; onImport() }
                if (onRemove != null) ReaderActionButton(stringResource(R.string.reader_style_removeimage), Icons.Default.Delete, destructive = true, onClick = onRemove)
            }
        }
    }
}

@Composable
private fun ReaderThemeSample(draft: ReaderCustomTheme, image: androidx.compose.ui.graphics.ImageBitmap?) {
    val theme = WarmPageThemeValues
    val base = readerColors(draft.base)
    fun paint(value: String, fallback: Color) = if (value.isEmpty()) fallback else Color(value.toColorInt())
    val background = paint(draft.background, base.canvas)
    val outline = if (background.luminance() > 0.18f) Color.Black else Color.White
    val shape = RoundedCornerShape(theme.radii.control)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
        Box(
            Modifier.fillMaxWidth().clip(shape).background(background)
                .border(2.dp, outline.copy(alpha = 0.6f), shape),
        ) {
            if (image != null) PaperImage(image, Modifier.matchParentSize())
            else PaperLayer(draft.texture, draft.base == ReaderTheme.Night || draft.base == ReaderTheme.Black, Modifier.matchParentSize())
            Text(
                stringResource(R.string.reader_style_preview),
                modifier = Modifier.padding(theme.spacing.two),
                color = paint(draft.color, base.textPrimary),
            )
        }
        Row(Modifier.fillMaxWidth().background(paint(draft.panel, base.surface)).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly) {
            val text = paint(draft.panelText, base.textPrimary)
            Text(stringResource(R.string.reader_table_of_contents), color = text, style = theme.typography.caption)
            Text(stringResource(R.string.reader_appearance), color = paint(draft.accent, base.actionAccent), style = theme.typography.caption)
            Text(stringResource(R.string.reader_settings_title), color = text, style = theme.typography.caption)
        }
    }
}

@Composable
private fun ReaderColorField(title: String, value: String, onChange: (String) -> Unit, preview: @Composable (String) -> Unit) {
    val theme = WarmPageThemeValues
    var editing by remember { mutableStateOf(false) }
    WarmPageInsetAction(
        onClick = { editing = true },
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = theme.spacing.half),
    ) { feedback ->
        Row(horizontalArrangement = Arrangement.spacedBy(theme.spacing.half), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).then(feedback).background(Color(value.toColorInt()))
                .border(1.dp, theme.colors.divider, CircleShape))
            Text(title, style = theme.typography.callout)
        }
    }
    if (!editing) return
    var hsv by remember(value) { mutableStateOf(parseHsv(value)) }
    val code = Color.hsv(hsv[0], hsv[1], hsv[2]).hex()
    val hueLabel = stringResource(R.string.reader_style_hue)
    val saturationLabel = stringResource(R.string.reader_style_saturation)
    val brightnessLabel = stringResource(R.string.reader_style_brightness)
    ReaderActionSheet(title, { editing = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            preview(code)
            Canvas(Modifier.padding(top = 16.dp).size(208.dp).testTag("reader-color-wheel")
                .semantics {
                    contentDescription = title + " " + code
                    customActions = listOf(
                        CustomAccessibilityAction(hueLabel) { hsv = floatArrayOf((hsv[0] + 15f) % 360f, hsv[1], hsv[2]); true },
                        CustomAccessibilityAction(saturationLabel) { hsv = floatArrayOf(hsv[0], if (hsv[1] >= 1f) 0f else (hsv[1] + .1f).coerceAtMost(1f), hsv[2]); true },
                    )
                }
                .pointerInput(Unit) {
                    val radius = minOf(size.width, size.height) / 2f
                    fun pick(point: Offset) {
                        val delta = point - Offset(size.width / 2f, size.height / 2f)
                        val hue = (Math.toDegrees(atan2(delta.y, delta.x).toDouble()).toFloat() + 360f) % 360f
                        hsv = floatArrayOf(hue, (delta.getDistance() / radius).coerceIn(0f, 1f), if (hsv[2] == 0f) 1f else hsv[2])
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        pick(down.position)
                        drag(down.id) { change -> change.consume(); pick(change.position) }
                    }
                }) {
                val radius = size.minDimension / 2f
                drawCircle(Brush.sweepGradient((0..6).map { Color.hsv(it * 60f, 1f, 1f) }))
                drawCircle(Brush.radialGradient(listOf(Color.White, Color.Transparent), radius = radius))
                val angle = Math.toRadians(hsv[0].toDouble())
                val cursor = center + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * (hsv[1] * radius)
                drawCircle(Color.Black.copy(alpha = .6f), 8.dp.toPx(), cursor, style = Stroke(3.dp.toPx()))
                drawCircle(Color.White, 8.dp.toPx(), cursor, style = Stroke(2.dp.toPx()))
            }
            ReaderSlider(
                value = hsv[2], onValueChange = { hsv = floatArrayOf(hsv[0], hsv[1], it) },
                enabled = true, onValueChangeFinished = null,
                colorTrack = Brush.horizontalGradient(listOf(Color.Black, Color.hsv(hsv[0], hsv[1], 1f))),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = brightnessLabel },
            )
            TextButton(onClick = { onChange(code); editing = false }) { Text(stringResource(R.string.reader_style_apply)) }
        }
    }
}

private fun parseHsv(hex: String) = FloatArray(3).also {
    android.graphics.Color.colorToHSV(hex.toColorInt(), it)
}
