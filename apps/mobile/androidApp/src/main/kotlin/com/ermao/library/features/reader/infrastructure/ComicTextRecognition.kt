package com.ermao.library.features.reader.infrastructure

import android.graphics.Bitmap
import com.ermao.library.shared.modules.reader.ComicPageRegion
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

internal suspend fun recognizeComicText(image: Bitmap, region: ComicPageRegion?, language: String): String =
    withContext(Dispatchers.Default) {
        val area = region ?: ComicPageRegion.Full
        val x = (area.left * image.width).toInt().coerceAtMost(image.width - 1)
        val y = (area.top * image.height).toInt().coerceAtMost(image.height - 1)
        val crop = Bitmap.createBitmap(
            image, x, y, ceil(area.right * image.width).toInt() - x, ceil(area.bottom * image.height).toInt() - y,
        )
        val options = when (language) {
            "zh-CN", "zh-TW" -> ChineseTextRecognizerOptions.Builder().build()
            "ja" -> JapaneseTextRecognizerOptions.Builder().build()
            "ko" -> KoreanTextRecognizerOptions.Builder().build()
            else -> TextRecognizerOptions.DEFAULT_OPTIONS
        }
        val recognizer = TextRecognition.getClient(options)
        try {
            // ML Kit retains the bitmap while processing, even after a cancelled await.
            recognizer.process(InputImage.fromBitmap(crop, 0)).await().text.trim()
        } finally {
            recognizer.close()
        }
    }

// ML Kit registers both Chinese script variants under one "zh" language model.
internal fun comicTranslationLanguage(tag: String): String? = TranslateLanguage.fromLanguageTag(tag.substringBefore('-'))

internal fun comicTranslationPair(source: String, target: String): Pair<String, String>? {
    val from = comicTranslationLanguage(source) ?: return null
    val to = comicTranslationLanguage(target) ?: return null
    if (from == to || target == "zh-TW") return null
    return Pair(from, to)
}

internal suspend fun needsTranslationDownload(languages: Pair<String, String>): Boolean {
    val models = com.google.mlkit.common.model.RemoteModelManager.getInstance()
    return languages.toList().any { language ->
        language != "en" && !models.isModelDownloaded(
            com.google.mlkit.nl.translate.TranslateRemoteModel.Builder(language).build(),
        ).await()
    }
}

internal suspend fun translateComicText(text: String, languages: Pair<String, String>): String {
    val (from, to) = languages
    val translator = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build())
    return try {
        translator.downloadModelIfNeeded().await()
        translator.translate(text).await()
    } finally {
        translator.close()
    }
}
