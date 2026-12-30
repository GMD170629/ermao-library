package com.ermao.library.shared.modules.reader.infrastructure

import com.ermao.library.shared.modules.reader.domain.ReaderFontFamily
import com.ermao.library.shared.modules.reader.domain.ReaderNavigationEntry
import com.ermao.library.shared.modules.reader.domain.ReaderNavigationIndex
import com.ermao.library.shared.modules.reader.domain.ReaderPreferences
import com.ermao.library.shared.modules.reader.domain.ReaderStyleLibrary
import com.ermao.library.shared.modules.reader.domain.ReaderTheme
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

class ReaderChapterProbe internal constructor(val script: String, private val entries: List<ReaderNavigationEntry>) {
    fun entryId(index: Int): String? = entries.getOrNull(index)?.id
}

/** The document receives presentation values and its own fragment IDs only. */
object ReaderDocumentPresentation {
    fun autoScroll(command: String, speed: Double, horizontal: Boolean, rtl: Boolean): String {
        require(command in listOf("start", "stop", "status") && speed.isFinite())
        return "(() => {\n$READER_COMFORT_DOCUMENT\nreturn readerAutoScroll(document,'$command',$speed,$horizontal,$rtl);\n})()"
    }

    fun illustration(x: Double, y: Double): String {
        require(x.isFinite() && y.isFinite())
        return "(() => {\n$READER_COMFORT_DOCUMENT\nreturn readerIllustration(document,$x,$y);\n})()"
    }

    private val json = Json { encodeDefaults = true }

    fun textQuoteScript(selected: Boolean): String {
        val capture = if (selected) "readerSelectedQuote" else "readerBookmarkQuote"
        return "(() => {\n$READER_TEXT_QUOTE\nreturn $capture(document);\n})()"
    }

    fun locatorProbe(fragments: List<String>, selector: String?): String? {
        if (fragments.isEmpty() && selector.isNullOrBlank()) return null
        return """
            (() => {
              $READER_CHAPTER_VISIBILITY
              return readerLocatorAnchorExists(document, ${json.encodeToString(fragments)}, ${json.encodeToString(selector)});
            })()
        """.trimIndent()
    }

    fun chapterProbe(index: ReaderNavigationIndex, href: String, preferredId: String?): ReaderChapterProbe? {
        val targets = index.anchorCandidates(href) ?: return null
        val fragments = targets.map { it.href.substringAfter('#', "") }
        val preferred = preferredId?.let { id -> targets.indexOfFirst { it.id == id } } ?: -1
        val script = """
            (() => {
              $READER_CHAPTER_VISIBILITY
              const fragments = ${json.encodeToString(fragments)};
              const items = readerAnchorElements(document, fragments);
              const requested = $preferred < 0 ? null : items.find(item => item.index === $preferred)?.node.id;
              return visibleReaderAnchor(document, items, requested);
            })()
        """.trimIndent()
        return ReaderChapterProbe(script, targets)
    }

    fun script(
        preferences: ReaderPreferences,
        systemDark: Boolean,
        fontSources: Map<String, String>,
        declaredFonts: Set<String>,
    ): String {
        val epub = preferences.epub
        val personal = epub.personal
        val theme = ReaderStyleLibrary.theme(preferences, systemDark)
        val custom = ReaderStyleLibrary.active(personal, theme).takeUnless { preferences.appearance.eInk }
        val input = buildJsonObject {
            put("typography", json.encodeToJsonElement(epub.typography))
            put("optimization", json.encodeToJsonElement(epub.optimization))
            put("design", json.encodeToJsonElement(epub.design))
            put("letterSpacing", epub.letterSpacing)
            put("flow", epub.flow.wireValue)
            put("spreadMode", epub.spreadMode.wireValue)
            put("writingMode", epub.writingMode.wireValue)
        }
        val faces = StringBuilder()
        val families = mutableListOf<String>()
        if (!epub.typography.preservePublisherStyles) {
            for ((id, latin) in listOf(personal.latinFont to true, personal.chineseFont to false)) {
                if (id.isEmpty()) continue
                val family = if (latin) "Shuku Latin" else "Shuku File $id"
                if (!latin && id in declaredFonts) {
                    families.add("\"$family\"")
                    continue
                }
                val source = when (id) {
                    "serif" -> "local('Times New Roman'),local('Noto Serif'),local('Georgia')"
                    "sans-serif" -> "local('Arial'),local('Roboto'),local('Helvetica')"
                    "monospace" -> "local('Courier New'),local('Droid Sans Mono'),local('Menlo')"
                    else -> fontSources[id]?.let { "url('data:font/ttf;base64,$it')" } ?: continue
                }
                faces.append("@font-face{font-family:'$family';src:$source;font-display:swap;")
                if (latin) faces.append("unicode-range: U+0000-024F,U+1E00-1EFF,U+2000-206F;")
                faces.append("}")
                families.add("\"$family\"")
            }
        }
        val surface = buildJsonObject {
            custom?.let { put("link", it.link) }
            if (!preferences.appearance.eInk) {
                val texture = ReaderStyleLibrary.texture(personal, custom)
                val image = ReaderStyleLibrary.paperImage(personal, custom)
                if (texture != "none" || image.isNotEmpty()) {
                    faces.append("html:is(#shuku-style#shuku-style#shuku-style, *), body:is(#shuku-style#shuku-style#shuku-style, *) { background: transparent !important; }")
                }
            }
            if (families.isNotEmpty()) {
                families.add(when (epub.fontFamily) {
                    ReaderFontFamily.Pingfang -> "\"Shuku Sans\",sans-serif"
                    ReaderFontFamily.Songti -> "\"Shuku Songti\",serif"
                    ReaderFontFamily.Kaiti -> "\"Shuku Kaiti\",serif"
                })
                put("fontStack", families.joinToString(","))
            }
        }
        return """
            (() => {
              if (!document.head || !document.body) return false;
              $READER_DOCUMENT_STYLE
              const epub = $input;
              const css = ${json.encodeToString(faces.toString())} + readerTextStyle(epub, $surface);
              let node = document.head.querySelector('style[data-shuku-document-style]');
              if (!node) {
                node = document.createElementNS(document.documentElement.namespaceURI, 'style');
                node.setAttribute('data-shuku-document-style', '1');
                document.head.appendChild(node);
                // Readium observes body size. A new indent or a late font can move text
                // inside an unchanged paginated viewport, including after rotation.
                let pending = false;
                node.refreshMarks = () => {
                  if (pending || document.hidden) return;
                  pending = true;
                  requestAnimationFrame(() => {
                    pending = false;
                    if (!window.readium?.getDecorations) return;
                    for (const layer of document.body.querySelectorAll(':scope > [id^="r2-decoration-"][data-group^="reader-"]')) {
                      window.readium.getDecorations(layer.dataset.group).requestLayout();
                    }
                  });
                };
                // Readium may commit its CSS variables after our style pass.
                // A hidden chapter can also return with a different layout.
                new MutationObserver(node.refreshMarks).observe(document.documentElement, {
                  attributes: true, attributeFilter: ['style']
                });
                document.addEventListener('visibilitychange', node.refreshMarks);
                window.addEventListener('resize', node.refreshMarks);
                document.fonts?.addEventListener('loadingdone', node.refreshMarks);
              }
              if (node.textContent !== css) node.textContent = css;
              markReaderParagraphs(document, epub.typography, epub.optimization);
              node.refreshMarks();
              return true;
            })()
        """.trimIndent()
    }
}
