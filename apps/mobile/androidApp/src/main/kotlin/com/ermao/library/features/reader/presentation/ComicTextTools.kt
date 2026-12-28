package com.ermao.library.features.reader.presentation

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.features.reader.infrastructure.recognizeComicText
import com.ermao.library.features.reader.infrastructure.translateComicText
import com.ermao.library.shared.modules.reader.ComicPageRegion
import com.ermao.library.shared.modules.reader.ComicTextBrowser
import com.ermao.library.shared.modules.reader.ComicTextLanguages
import kotlinx.coroutines.CancellationException

private enum class TextOperation { Read, Translate }

@Composable
private fun LanguagePicker(label: Int, language: String, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(label)
    @Composable fun name(tag: String) = stringResource(when (tag) {
        "zh-CN" -> R.string.reader_comic_text_chinese
        "zh-TW" -> R.string.reader_comic_text_traditional
        "ja" -> R.string.reader_comic_text_japanese
        "ko" -> R.string.reader_comic_text_korean
        else -> R.string.reader_comic_text_english
    })
    Column {
        TextButton(onClick = { expanded = true }, modifier = Modifier.semantics { contentDescription = description }) {
            Text(name(language) + " ▾")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ComicTextLanguages.supported.forEach { tag ->
                DropdownMenuItem(text = { Text(name(tag)) }, onClick = { expanded = false; onSelect(tag) })
            }
        }
    }
}

@Composable
internal fun ComicTextTools(image: Bitmap, area: ComicPageRegion?) {
    val configuration = LocalConfiguration.current
    val locale = configuration.locales[0].toLanguageTag()
    var source by remember { mutableStateOf(ComicTextLanguages.source(locale)) }
    var target by remember(source) { mutableStateOf(ComicTextLanguages.target(source, locale)) }
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    fun copy(text: String) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(context.getString(R.string.reader_comic_text_result), text))
        Toast.makeText(context, R.string.reader_comic_text_copied, Toast.LENGTH_SHORT).show()
    }
    key(area, source) {
        var operation by remember { mutableStateOf<TextOperation?>(null) }
        var text by remember { mutableStateOf<String?>(null) }
        var translation by remember(text, target) { mutableStateOf<String?>(null) }
        var fallback by remember(text, target) { mutableStateOf(false) }
        var failure by remember { mutableStateOf<Int?>(null) }
        val busy = operation != null
        LaunchedEffect(operation, target) {
            val request = operation ?: return@LaunchedEffect
            failure = null
            try {
                if (request == TextOperation.Read) {
                    val result = recognizeComicText(image, area, source)
                    text = result
                    fallback = false
                    translation = null
                    if (result.isBlank()) failure = R.string.reader_comic_text_empty
                } else {
                    translation = translateComicText(text.orEmpty(), source, target)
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
        Column(
            Modifier.fillMaxWidth().heightIn(max = (configuration.screenHeightDp * 0.48f).dp)
                .verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier.fillMaxWidth()) {
                LanguagePicker(R.string.reader_comic_text_source, source) { source = it }
                Button({ operation = TextOperation.Read }, enabled = !busy) {
                    Text(stringResource(if (area == null) R.string.reader_comic_text_page else R.string.reader_comic_text_area))
                }
            }
            if (text != null) {
                OutlinedTextField(
                    value = text.orEmpty(), onValueChange = { text = it; failure = null }, maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("comic-recognized-text"),
                    label = { Text(stringResource(R.string.reader_comic_text_result)) }, readOnly = busy,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly,
                    modifier = Modifier.fillMaxWidth()) {
                    TextButton({ copy(text.orEmpty()) }, enabled = !text.isNullOrBlank()) {
                        Text(stringResource(R.string.reader_comic_text_copy))
                    }
                    LanguagePicker(R.string.reader_comic_text_target, target) { target = it }
                }
                Button({ operation = TextOperation.Translate }, enabled = !busy && !text.isNullOrBlank()) {
                    Text(stringResource(R.string.reader_comic_text_translate))
                }
            }
            if (busy) Text(stringResource(if (operation == TextOperation.Read)
                R.string.reader_comic_text_reading else R.string.reader_comic_text_translating))
            failure?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            if (fallback) {
                Text(stringResource(R.string.reader_comic_text_external), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    try {
                        browser.openUri(ComicTextBrowser.translationUrl(text.orEmpty(), source, target))
                    } catch (_: IllegalArgumentException) {
                        failure = R.string.reader_comic_text_browser_failed
                    }
                }) { Text(stringResource(R.string.reader_comic_text_browser)) }
            }
            translation?.takeIf { it.isNotBlank() }?.let { value ->
                Text(value, modifier = Modifier.testTag("comic-translation"))
                if (source != target) {
                    Image(
                        painter = painterResource(R.drawable.powered_by_google_translate),
                        contentDescription = stringResource(R.string.reader_comic_text_provider),
                    )
                }
                TextButton({ copy(value) }) { Text(stringResource(R.string.reader_comic_text_copy_translation)) }
            }
        }
    }
}
