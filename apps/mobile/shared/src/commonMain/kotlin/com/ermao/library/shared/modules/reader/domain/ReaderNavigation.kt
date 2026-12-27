package com.ermao.library.shared.modules.reader.domain

/** Transient TOC projection; the native renderer remains the owner of its locator. */
data class ReaderNavigationEntry(val id: String, val href: String, val depth: Int)

private fun String.resourceKey(): String = substringBefore('#').removePrefix("./")

/** Bound locator matching to the chapters in one resource, preserving ambiguous peers. */
class ReaderNavigationIndex(entries: List<ReaderNavigationEntry>) {
    private val byResource = entries.filter { it.href.substringBefore('#').isNotBlank() }.groupBy { it.href.resourceKey() }

    private val chapterOrder = entries.withIndex().associate { (index, entry) -> entry.id to index }

    fun chapterJump(currentId: String?, targetId: String): ReaderJump {
        val target = chapterOrder[targetId] ?: return ReaderJump.Direct
        val current = chapterOrder[currentId] ?: return ReaderJump.Chapter
        return when (kotlin.math.abs(target - current)) {
            0 -> ReaderJump.Direct
            1 -> ReaderJump.Chapter
            else -> ReaderJump.Seek
        }
    }

    internal fun anchorCandidates(href: String): List<ReaderNavigationEntry>? =
        byResource[href.resourceKey()]?.takeIf { entries -> entries.size > 1 && entries.any { '#' in it.href } }

    fun currentId(currentHref: String, fragments: Set<String>, cssSelector: String?): String? {
        val candidates = byResource[currentHref.resourceKey()] ?: return null
        return resolveCurrentReaderNavigationEntryId(candidates, currentHref, fragments, cssSelector)
    }
}

/** Resolve only evidenced targets. Duplicate peer targets cannot identify a unique chapter. */
fun resolveCurrentReaderNavigationEntryId(
    entries: List<ReaderNavigationEntry>,
    currentHref: String?,
    fragments: Set<String> = emptySet(),
    cssSelector: String? = null,
): String? {
    if (currentHref.isNullOrBlank()) return null
    val candidates = entries.filter { entry ->
        entry.href.substringBefore('#').isNotBlank() &&
            entry.href.resourceKey() == currentHref.resourceKey()
    }
    val evidenced = candidates.filter { entry ->
        entry.href.substringAfter('#', "").isNotEmpty() &&
            matchesReaderNavigationHref(currentHref, entry.href, fragments, cssSelector)
    }
    return evidenced.singleOrNull()?.id ?: candidates.singleOrNull()?.id
}

/**
 * Matches a renderer-neutral navigation href against the current UI location.
 * The opaque v5 Locator is not decoded here; fragment/selector arguments are
 * supplied only by a native navigation projection when available.
 */
fun matchesReaderNavigationHref(
    currentHref: String,
    expectedHref: String,
    fragments: Set<String> = emptySet(),
    cssSelector: String? = null,
): Boolean {
    if (currentHref.resourceKey() != expectedHref.resourceKey()) return false
    val fragment = expectedHref.substringAfter('#', "")
    if (fragment.isEmpty()) return true
    return currentHref.substringAfter('#', "") == fragment || fragment in fragments ||
        cssSelector == "#$fragment" || cssSelector?.startsWith("#$fragment > ") == true
}
