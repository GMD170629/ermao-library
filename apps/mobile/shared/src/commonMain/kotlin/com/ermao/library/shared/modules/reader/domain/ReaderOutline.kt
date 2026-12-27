package com.ermao.library.shared.modules.reader.domain

data class ReaderOutlineEntry(val id: String, val title: String, val depth: Int, val navigable: Boolean)

private const val NUMERAL = "[0-9零〇一二两兩三四五六七八九十百千万萬亿億]+"
private val queryNumber = Regex("^(?:第|chapter|ch\\.?)?($NUMERAL)[章回节節话話篇]?$")
private val titleNumber = Regex("(?:第|^chapter|^ch\\.?)($NUMERAL)|^($NUMERAL)(?:[章回节節话話篇]|$|[.、：:—_-])|^([0-9]+)")

private fun compact(value: String) = buildString {
    for (char in value.lowercase()) when {
        char in '０'..'９' -> append(char - '０')
        !char.isWhitespace() -> append(char)
    }
}

private fun ordinal(token: String?): Long? {
    if (token.isNullOrEmpty()) return null
    var total = 0L
    var section = 0L
    var digits = 0L
    for (char in token) {
        val unit = when (char) {
            '十' -> 10
            '百' -> 100
            '千' -> 1_000
            '万', '萬' -> 10_000
            '亿', '億' -> 100_000_000
            else -> 0
        }
        if (unit == 0) {
            val digit = when (char) {
                '〇' -> 0
                '两', '兩' -> 2
                in '0'..'9' -> char - '0'
                else -> "零一二三四五六七八九".indexOf(char)
            }
            digits = digits * 10 + digit
        } else {
            if (unit >= 10_000) {
                total += (section + digits).coerceAtLeast(1) * unit
                section = 0
            } else section += digits.coerceAtLeast(1) * unit
            digits = 0
        }
        if (total + section + digits > 9_007_199_254_740_991L || total < 0 || section < 0) return null
    }
    return total + section + digits
}

/** Row indices refer to the original ordered entries. Only real targets count as ordinal chapters. */
class ReaderOutline(private val entries: List<ReaderOutlineEntry>) {
    private val titles = entries.map { compact(it.title) }
    private val parents = IntArray(entries.size) { -1 }
    private val numbered = mutableMapOf<Long, MutableList<Int>>()
    private val targets = mutableListOf<Int>()
    private val branchIds = mutableSetOf<String>()
    val branches: Set<String> get() = branchIds

    init {
        val stack = mutableListOf<Int>()
        entries.forEachIndexed { index, entry ->
            while (stack.isNotEmpty() && entries[stack.last()].depth >= entry.depth) stack.removeAt(stack.lastIndex)
            stack.lastOrNull()?.let {
                parents[index] = it
                branchIds += entries[it].id
            }
            stack += index
            if (entry.navigable) {
                targets += index
                val token = titleNumber.find(titles[index])?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
                ordinal(token)?.let { numbered.getOrPut(it) { mutableListOf() } += index }
            }
        }
    }

    fun ancestors(index: Int): List<String> = buildList {
        var current = parents.getOrNull(index) ?: -1
        while (current >= 0) {
            add(entries[current].id)
            current = parents[current]
        }
        reverse()
    }

    fun visible(query: String, folded: Set<String>): List<Int> {
        val key = compact(query)
        ordinal(queryNumber.matchEntire(key)?.groupValues?.get(1))?.let { number ->
            numbered[number]?.let { return it }
            if (number in 1L..targets.size.toLong()) return listOf(targets[number.toInt() - 1])
        }
        if (key.isNotEmpty()) return titles.indices.filter { key in titles[it] }
        var hiddenAfter = Int.MAX_VALUE
        return buildList {
            entries.forEachIndexed { index, entry ->
                if (entry.depth <= hiddenAfter) {
                    add(index)
                    hiddenAfter = if (entry.id in folded) entry.depth else Int.MAX_VALUE
                }
            }
        }
    }
}
