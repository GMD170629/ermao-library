package com.ermao.library.shared.modules.reader.domain

data class ComicArchiveSection(val name: String, val firstPage: Int)

/** Logical page numbers are contiguous. Only the archive reader uses source indices. */
class ComicArchiveOrder(paths: List<String>) {
    val pageIndices: List<Int>
    val comicInfoIndex: Int?

    init {
        val textSuffix = ReaderSafetyPolicy.formats.getValue(ReaderSafetyFormat.TXT).extension
        val indices = mutableListOf<Int>()
        var metadata: Int? = null
        var metadataDepth = Int.MAX_VALUE
        paths.forEachIndexed { index, path ->
            val parts = path.replace('\\', '/').split('/')
            val name = parts.last()
            when {
                "__MACOSX" in parts || name == ".DS_Store" || name == "Thumbs.db" || name.startsWith("._") -> Unit
                name.equals("ComicInfo.xml", ignoreCase = true) -> {
                    val depth = path.split("!/").lastIndex
                    if (depth < metadataDepth) {
                        metadata = index
                        metadataDepth = depth
                    }
                }
                textSuffix != null && name.length > textSuffix.length && name.endsWith(textSuffix, ignoreCase = true) -> Unit
                // Unknown image extensions must still reach the native decoder.
                else -> indices.add(index)
            }
        }
        pageIndices = indices
        comicInfoIndex = metadata
    }

    companion object {
        fun pageTitle(path: String, hint: String?): String =
            if ("!/" in path) path else hint ?: path.substringAfterLast('/')

        /** Child archive names are display text. Only the physical index is navigable. */
        fun sections(titles: List<String>): List<ComicArchiveSection> {
            val seen = mutableSetOf<String>()
            return titles.mapIndexedNotNull { index, title ->
                val path = title.substringBeforeLast("!/", "")
                if (path.isBlank() || !seen.add(path)) null
                else ComicArchiveSection(path.replace("!/", " › "), index)
            }
        }
    }

    fun readingDirection(xml: String): String? {
        fun field(name: String): String? {
            val tag = """(?:[\w]+:)?$name"""
            val value = Regex("""<$tag\b[^>]*>([\s\S]*?)</$tag>""", RegexOption.IGNORE_CASE)
                .find(xml)?.groupValues?.get(1) ?: return null
            return value.trim().removeSurrounding("<![CDATA[", "]]>").trim().lowercase()
        }
        for (name in listOf("ReadingDirection", "PageProgressionDirection")) {
            when (field(name)?.replace("-", "")) {
                "ltr", "lefttoright" -> return "ltr"
                "rtl", "righttoleft" -> return "rtl"
            }
        }
        return if (field("Manga") == "yesandrighttoleft") "rtl" else null
    }
}
