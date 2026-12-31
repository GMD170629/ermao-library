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
    // Readium attaches decoration groups directly to body. Their gradients and
    // highlights must survive the reset of the publication's own backgrounds.
    val publicationBackgroundCss = """
        :root[style*="--USER__backgroundColor"] { background-image: none !important; }
        :root[style*="--USER__backgroundColor"] body,
        :root[style*="--USER__backgroundColor"] body > :not([id^="r2-decoration-"]),
        :root[style*="--USER__backgroundColor"] body > :not([id^="r2-decoration-"]) *,
        :root[style*="--USER__backgroundColor"] body *::before,
        :root[style*="--USER__backgroundColor"] body *::after {
          background-color: transparent !important;
          background-image: none !important;
        }
    """.trimIndent()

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
                $READER_TEXT_DECORATIONS
                // Readium observes body size. A new indent or a late font can move text
                // inside an unchanged paginated viewport, including after rotation.
                let pending = false;
                node.refreshMarks = () => {
                  if (pending || document.hidden) return;
                  pending = true;
                  requestAnimationFrame(() => {
                    pending = false;
                    if (!window.readium?.getDecorations) return;
                    const groups = new Set([notesName]);
                    for (const layer of document.body.querySelectorAll(':scope > [id^="r2-decoration-"][data-group^="reader-"]')) {
                      groups.add(layer.dataset.group);
                    }
                    for (const name of groups) {
                      const group = window.readium.getDecorations(name);
                      if (name === notesName || name === focusName) prepareTextRanges(group);
                      if (group.items.length) group.requestLayout();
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

private const val READER_TEXT_DECORATIONS = """
// Readium Kotlin 3.4 / Swift 3.11 feed Range.getClientRects() to their
// boxes templates. A multi-node Range includes entire intervening elements.
// Limit just that SDK-owned range to text. Readium still does line merging,
// writing-mode positioning, hit testing and reflow with the original locator.
function selectedTextRects() {
  const walker = document.createTreeWalker(this.commonAncestorContainer, NodeFilter.SHOW_TEXT);
  walker.currentNode = this.startContainer;
  const part = document.createRange();
  const rects = [];
  for (let text = walker.currentNode; text; text = walker.nextNode()) {
    const from = text === this.startContainer ? this.startOffset : 0;
    const to = text === this.endContainer ? this.endOffset : text.length;
    if (to > from && text.data.slice(from, to).trim() && !text.parentElement.closest('rt,rp')) {
      part.setStart(text, from);
      part.setEnd(text, to);
      for (const rect of part.getClientRects()) {
        if (rect.width > 0 && rect.height > 0) rects.push(rect);
      }
    }
    if (text === this.endContainer) break;
  }
  return rects;
}

function prepareTextRanges(group) {
  let changed = false;
  for (const {range, decoration} of group.items) {
    if (!decoration.locator.text?.highlight || range.startContainer === range.endContainer ||
        range.startContainer.nodeType !== Node.TEXT_NODE || range.endContainer.nodeType !== Node.TEXT_NODE ||
        range.getClientRects === selectedTextRects) continue;
    range.getClientRects = selectedTextRects;
    changed = true;
  }
  return changed;
}

// Android appends the group first, iOS appends it on the next frame with
// its children already present. Handle both orders and relayout once per batch.
const notesName = 'reader-notes', focusName = 'reader-focus';
const watchMarks = new MutationObserver(changes => {
  if (!window.readium?.getDecorations) return;
  const changed = new Set();
  for (const {target, addedNodes, removedNodes} of changes) {
    if (target !== document.body) {
      changed.add(target.dataset.group);
      continue;
    }
    for (const layer of [...addedNodes, ...removedNodes]) {
      const name = layer.dataset?.group;
      if ((name === notesName || name === focusName) && layer.id.startsWith('r2-decoration-')) {
        if (layer.isConnected) watchMarks.observe(layer, {childList: true});
        changed.add(name);
      }
    }
  }
  for (const name of changed) {
    const group = window.readium.getDecorations(name);
    if (prepareTextRanges(group)) group.requestLayout();
  }
  // Let Readium finish attaching its layer before repairing missing boxes.
  // A real deletion has already removed the item from the SDK's live list.
  if (changed.size) requestAnimationFrame(() => {
    const notes = window.readium.getDecorations(notesName);
    const missing = notes.items.some(({container}) => container &&
      (!container.isConnected || (changed.has(focusName) && !container.childElementCount)));
    if (missing) notes.requestLayout();
  });
});
watchMarks.observe(document.body, {childList: true});
"""
