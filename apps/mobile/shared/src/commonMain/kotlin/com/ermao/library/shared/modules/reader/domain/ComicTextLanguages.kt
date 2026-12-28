package com.ermao.library.shared.modules.reader.domain

object ComicTextLanguages {
    val supported = listOf("zh-CN", "zh-TW", "ja", "ko", "en")

    fun source(locale: String): String = if (locale.startsWith("zh")) "zh-CN" else "en"

    fun target(source: String, locale: String): String = when {
        locale.startsWith("zh") -> if (source.startsWith("zh")) "en" else "zh-CN"
        else -> if (source == "en") "zh-CN" else "en"
    }
}
