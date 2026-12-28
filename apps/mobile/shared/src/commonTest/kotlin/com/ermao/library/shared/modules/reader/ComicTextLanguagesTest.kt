package com.ermao.library.shared.modules.reader

import io.ktor.http.Url
import kotlin.test.Test
import kotlin.test.assertEquals

class ComicTextLanguagesTest {
    @Test fun defaultsAndExplicitWebTranslationKeepTheSelectedTextIntact() {
        assertEquals("zh-CN", ComicTextLanguages.target("ja", "zh-Hans"))
        assertEquals("en", ComicTextLanguages.target("ja", "en-US"))
        assertEquals("en", ComicTextLanguages.target("zh-TW", "zh-CN"))
        val text = "书 & page #1?\n日本語+100%"
        val url = Url(ComicTextBrowser.translationUrl(text, "ja", "zh-CN"))
        assertEquals("translate.google.com", url.host)
        assertEquals("ja", url.parameters["sl"])
        assertEquals("zh-CN", url.parameters["tl"])
        assertEquals(text, url.parameters["text"])
    }
}
