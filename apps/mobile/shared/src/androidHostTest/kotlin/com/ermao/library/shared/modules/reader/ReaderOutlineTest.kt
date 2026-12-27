package com.ermao.library.shared.modules.reader

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class ReaderOutlineTest {
    @Serializable private data class Entry(val id: String, val title: String, val depth: Int, val navigable: Boolean)
    @Serializable private data class Case(val query: String, val visible: List<Int>)
    @Serializable private data class Fixture(val entries: List<Entry>, val cases: List<Case>)

    @Test fun chapterSearchUsesAuthoredNumbersThenNavigableOrder() {
        val fixture = Json.decodeFromString<Fixture>(File(requireNotNull(System.getProperty("readerOutlineFixturePath"))).readText())
        val outline = ReaderOutline(fixture.entries.map { ReaderOutlineEntry(it.id, it.title, it.depth, it.navigable) })
        assertEquals(listOf("4", "5"), outline.ancestors(7))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), outline.visible("", setOf("5")))
        fixture.cases.forEach { assertEquals(it.visible, outline.visible(it.query, outline.branches), it.query) }
    }

    @Test fun longDirectoryOrdinalExcludesSections() {
        val outline = ReaderOutline(List(12_000) {
            ReaderOutlineEntry(it.toString(), "Section", if (it % 3 == 0) 0 else 1, it % 3 != 0)
        })
        assertEquals(listOf(11999), outline.visible("第八千章", outline.branches))
        assertEquals(4000, outline.visible("", outline.branches).size)
    }
}
