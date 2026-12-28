package com.ermao.library.shared.modules.reader.infrastructure

import io.ktor.http.URLBuilder

/** Build a browser destination only after the reader chooses the external provider. */
object ComicTextBrowser {
    fun translationUrl(text: String, source: String, target: String): String =
        URLBuilder("https://translate.google.com/").apply {
            parameters.append("sl", source)
            parameters.append("tl", target)
            parameters.append("text", text)
            parameters.append("op", "translate")
        }.buildString()
}
