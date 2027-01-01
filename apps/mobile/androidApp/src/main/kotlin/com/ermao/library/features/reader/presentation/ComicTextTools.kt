package com.ermao.library.features.reader.presentation

import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.features.updates.ReaderComponentDownload
import com.ermao.library.shared.modules.updates.AndroidPart
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.DocumentScanner
import com.ermao.library.ui.theme.WarmPageThemeValues
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.ermao.library.R
import com.ermao.library.features.reader.infrastructure.recognizeComicText
import com.ermao.library.features.reader.infrastructure.comicTranslationPair
import com.ermao.library.features.reader.infrastructure.translateComicText
import com.ermao.library.shared.modules.reader.ComicPageRegion
import com.ermao.library.shared.modules.reader.ComicTextBrowser
import com.ermao.library.shared.modules.reader.ComicTextLanguages
import kotlinx.coroutines.CancellationException

private enum class TextOperation { Read, Translate }

@Composable
private fun LanguagePicker(label: Int, language: String, modifier: Modifier, enabled: Boolean, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(label)
    @Composable fun name(tag: String) = stringResource(when (tag) {
        "zh-CN" -> R.string.reader_comic_text_chinese
        "zh-TW" -> R.string.reader_comic_text_traditional
        "ja" -> R.string.reader_comic_text_japanese
        "ko" -> R.string.reader_comic_text_korean
        else -> R.string.reader_comic_text_english
    })
    val theme = WarmPageThemeValues
    Column(modifier.clickable(enabled, role = Role.Button) { expanded = true }
        .semantics { contentDescription = description }.padding(theme.spacing.one),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(description, style = theme.typography.caption, color = theme.colors.textSecondary)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name(language), Modifier.weight(1f, fill = false), style = theme.typography.callout,
                color = theme.colors.actionAccent, textAlign = TextAlign.Center)
            Icon(Icons.Outlined.ExpandMore, null, Modifier.size(theme.spacing.two), tint = theme.colors.actionAccent)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ComicTextLanguages.supported.forEach { tag ->
                DropdownMenuItem(text = { Text(name(tag)) }, onClick = { expanded = false; onSelect(tag) })
            }
        }
    }
}

@Composable
internal fun ReaderTranslationTools(
    image: Bitmap?, area: ComicPageRegion?, modifier: Modifier, initialText: String? = null, clear: () -> Unit,
) {
    val theme = WarmPageThemeValues
    val configuration = LocalConfiguration.current
    val locale = configuration.locales[0].toLanguageTag()
    var source by remember { mutableStateOf(ComicTextLanguages.source(locale)) }
    var target by remember(source) { mutableStateOf(ComicTextLanguages.target(source, locale)) }
    val context = LocalContext.current
    val copyLabel = stringResource(R.string.reader_comic_text_result)
    val browser = LocalUriHandler.current
    fun copy(text: String) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(copyLabel, text))
        Toast.makeText(context, R.string.reader_comic_text_copied, Toast.LENGTH_SHORT).show()
    }
    key(area, if (image == null) initialText else source) {
        var operation by remember { mutableStateOf<TextOperation?>(null) }
        var component by remember { mutableStateOf<AndroidPart?>(null) }
        var text by remember { mutableStateOf(initialText) }
        var translation by remember(text, source, target) { mutableStateOf<String?>(null) }
        var fallback by remember(text, source, target) { mutableStateOf(false) }
        var failure by remember { mutableStateOf<Int?>(null) }
        component?.let { part ->
            ReaderComponentDownload(part) {
                component = null
                if (part == AndroidPart.Translate) fallback = true
            }
        }
        val busy = operation != null
        LaunchedEffect(operation, target) {
            val request = operation ?: return@LaunchedEffect
            failure = null
            try {
                val installer = (context.applicationContext as ErmaoLibraryApplication).packageUpdates.installer
                if (request == TextOperation.Read) {
                    if (AndroidPart.Ocr !in installer.installed()) {
                        component = AndroidPart.Ocr
                        return@LaunchedEffect
                    }
                    val result = recognizeComicText(requireNotNull(image), area, source)
                    text = result
                    fallback = false
                    translation = null
                    if (result.isBlank()) failure = R.string.reader_comic_text_empty
                } else {
                    val languages = comicTranslationPair(source, target)
                    translation = when {
                        source == target -> text
                        languages == null -> null
                        AndroidPart.Translate !in installer.installed() -> {
                            component = AndroidPart.Translate
                            return@LaunchedEffect
                        }
                        else -> {
                            val downloads = (context.applicationContext as ErmaoLibraryApplication).deviceDownloads
                            if (downloads.cellular &&
                                com.ermao.library.features.reader.infrastructure.needsTranslationDownload(languages) &&
                                !downloads.confirm()
                            ) return@LaunchedEffect
                            translateComicText(text.orEmpty(), languages)
                        }
                    }
                    fallback = translation.isNullOrBlank()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (request == TextOperation.Translate) fallback = true else failure = R.string.reader_comic_text_failed
            } catch (_: OutOfMemoryError) {
                failure = R.string.reader_comic_text_failed
            } finally {
                operation = null
            }
        }
        val read = if (area == null) R.string.reader_comic_text_page else R.string.reader_comic_text_area
        val hasText = !text.isNullOrBlank()
        Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
            if (text == null) {
                Box(Modifier.heightIn(min = READER_ANDROID_TOUCH_TARGET), contentAlignment = Alignment.Center) {
                    if (area != null) ReaderPanelTool(R.string.reader_comic_text_clear, Icons.Outlined.Close, onClick = clear)
                    else Text(stringResource(R.string.reader_comic_text_hint), style = theme.typography.caption,
                        color = theme.colors.textSecondary, textAlign = TextAlign.Center)
                }
            }
            Row(Modifier.fillMaxWidth().readerGroupSurface(), verticalAlignment = Alignment.CenterVertically) {
                LanguagePicker(R.string.reader_comic_text_source, source, Modifier.weight(1f), !busy) { source = it }
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(theme.spacing.two), tint = theme.colors.textSecondary)
                LanguagePicker(R.string.reader_comic_text_target, target, Modifier.weight(1f), !busy) { target = it }
            }
            if (text != null) {
                OutlinedTextField(
                    value = text.orEmpty(), onValueChange = { text = it; failure = null }, minLines = 2, maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("comic-recognized-text"),
                    shape = RoundedCornerShape(theme.radii.task),
                    label = { Text(stringResource(if (image == null) R.string.reader_pdf_selected_text else R.string.reader_comic_text_result)) }, readOnly = busy,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    if (area != null) ReaderPanelTool(R.string.reader_comic_text_clear, Icons.Outlined.Close,
                        Modifier.weight(1f), onClick = clear)
                    if (image != null && hasText) ReaderPanelTool(read, Icons.Outlined.DocumentScanner, Modifier.weight(1f), enabled = !busy) { operation = TextOperation.Read }
                    ReaderPanelTool(R.string.reader_comic_text_copy, Icons.Outlined.ContentCopy, Modifier.weight(1f),
                        enabled = hasText) { copy(text.orEmpty()) }
                }
            }
            Button({ operation = if (hasText) TextOperation.Translate else TextOperation.Read },
                Modifier.fillMaxWidth().heightIn(min = READER_ANDROID_TOUCH_TARGET),
                enabled = !busy && (image != null || hasText), shape = RoundedCornerShape(theme.radii.task)) {
                Icon(if (image == null || hasText) Icons.Outlined.Translate else Icons.Outlined.DocumentScanner, null, Modifier.size(theme.spacing.two))
                Text(stringResource(if (image == null || hasText) R.string.reader_comic_text_translate else read),
                    Modifier.padding(start = theme.spacing.one))
            }
            if (busy) Text(stringResource(if (operation == TextOperation.Read)
                R.string.reader_comic_text_reading else R.string.reader_comic_text_translating))
            failure?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            if (fallback) {
                Text(stringResource(R.string.reader_comic_text_external), style = MaterialTheme.typography.bodySmall)
                ReaderPanelTool(R.string.reader_comic_text_browser, Icons.Outlined.OpenInBrowser) {
                    try {
                        browser.openUri(ComicTextBrowser.translationUrl(text.orEmpty(), source, target))
                    } catch (_: IllegalArgumentException) {
                        failure = R.string.reader_comic_text_browser_failed
                    }
                }
            }
            translation?.takeIf { it.isNotBlank() }?.let { value ->
                Column(Modifier.fillMaxWidth().readerGroupSurface().padding(theme.spacing.oneAndHalf),
                    verticalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
                    Text(value, modifier = Modifier.testTag("comic-translation"))
                    if (source != target) {
                        Image(
                            painter = painterResource(R.drawable.powered_by_google_translate),
                            modifier = Modifier.size(176.dp, 16.dp),
                            contentDescription = stringResource(R.string.reader_comic_text_provider),
                        )
                    }
                    ReaderPanelTool(R.string.reader_comic_text_copy_translation, Icons.Outlined.ContentCopy) { copy(value) }
                }
            }
        }
    }
}
