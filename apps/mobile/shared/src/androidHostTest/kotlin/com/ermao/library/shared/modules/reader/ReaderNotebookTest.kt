package com.ermao.library.shared.modules.reader

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

class ReaderNotebookTest {
    private val fixture = Json.decodeFromString<ReaderNoteChange>(
        File(requireNotNull(System.getProperty("readerNotesFixturePath"))).readText(),
    )
    private val value = requireNotNull(fixture.value)
    private val storage = object : ReaderNoteStorage {
        private val records = mutableMapOf<String, String>()
        var appearance: String? = null
        var failWrites = false
        override fun read(resourceId: String): String? = records[resourceId]
        override fun readMarkStyle() = appearance
        override fun save(resourceId: String, payload: String, markStyle: String?): Boolean {
            if (failWrites) return false
            records[resourceId] = payload
            if (markStyle != null) appearance = markStyle
            return true
        }
        override fun all() = records.values.toList()
    }

    private val server = object : ReaderNoteSyncPort {
        var row: ReaderNoteChange? = null
        var offline = false
        override suspend fun changes(resourceId: String, after: Long) =
            if (offline) null else listOfNotNull(row?.takeIf { it.revision > after })
        override suspend fun put(resourceId: String, change: ReaderNoteChange): ReaderNoteChange? {
            if (offline) return null
            if (change.revision == (row?.revision ?: 0L)) row = change.copy(revision = change.revision + 1)
            return row
        }
        override suspend fun library(): List<ReaderLibraryNote>? = null
    }

    @Test fun libraryGroupsKeepBookIdentityAndAllTags() {
        val first = ReaderLibraryNote("a", "book-1", "r", "Book", value.quote, value.chapter,
            "yellow", "highlight", "spring", listOf("one", "two"), 1, 2)
        val other = first.copy(id = "b", bookId = "book-2", tags = emptyList(), color = "blue")
        val shelf = ReaderNoteLibrary(listOf(first, other), offline = true)
        assertEquals(2, shelf.sections("books") { "today" }.size)
        assertEquals(listOf("one", "two", ""), shelf.sections("topics") { "today" }.map { it.key })
        val matches = shelf.filtered("Book", "blue", "highlight")
        assertEquals(listOf(other), matches.notes)
        assertTrue(matches.offline)
        val content = ReaderMarks.exportLibrary(shelf.filtered("one", "", "").notes, "Notes", true)
        assertTrue(content.contains("## Book · " + first.chapter))
        assertEquals(1, content.lines().count { it == "spring" })
        val day = matches.sections("timeline") { "today" }.single()
        assertEquals(listOf(other), day.notes)
    }

    private fun book() = ReaderNotebook(storage, server, "resource", "book", "Book")

    @Test fun quickMarkKeepsThePassageAndRemembersBothChoicesForTheNextBook() {
        val first = book()
        assertEquals(value, first.styledDraft(value))
        assertTrue(first.save("old", value))
        assertTrue(first.save(fixture.id, value))
        assertTrue(first.restyle(fixture.id, "green", null, value.updatedAt + 1))
        assertTrue(first.restyle(fixture.id, null, "wavy", value.updatedAt + 2))
        val edited = value.copy(color = "green", style = "wavy", updatedAt = value.updatedAt + 2)
        assertEquals(edited, book().state.notes.single { it.id == fixture.id }.value)
        assertTrue(first.save("old", value.copy(body = "Revised")))
        assertTrue(first.remember("search"))
        assertTrue(first.remove(listOf(fixture.id)))
        assertFalse(first.restyle(fixture.id, "pink", null, value.updatedAt + 3))
        val other = ReaderNotebook(storage, null, "other", "other-book", "Other")
        assertEquals(value.copy(color = "green", style = "wavy"), other.styledDraft(value))
    }

    @Test fun failedEditsAndRemoteChangesDoNotReplaceTheLocalChoice() = runBlocking {
        val first = book()
        val local = value.copy(color = "purple", style = "underline")
        assertTrue(first.save(fixture.id, local))
        assertTrue(first.synchronize(false))
        storage.failWrites = true
        assertFalse(first.restyle(fixture.id, "green", null, value.updatedAt + 1))
        assertEquals(local, first.state.notes.single().value)
        storage.failWrites = false
        server.row = fixture.copy(mutationId = "remote", revision = 2)
        assertTrue(first.synchronize(true))
        assertEquals(value, first.state.notes.single().value)
        assertEquals(local, book().styledDraft(value))
        storage.appearance = """{"color":"pink","style":"unknown"}"""
        assertEquals(value, book().styledDraft(value))
        storage.appearance = "invalid"
        assertEquals(value, book().styledDraft(value))
    }

    @Test fun offlineCreateAndDeleteSurviveCloseAndReopen() = runBlocking {
        val first = book()
        server.offline = true
        assertTrue(first.save(fixture.id, value))
        assertTrue(first.remember(value.quote))
        assertFalse(first.synchronize(false))
        val reopened = book()
        assertEquals(listOf(value.quote), reopened.state.history)
        assertEquals(value, reopened.state.notes.single().value)
        assertTrue(ReaderMarks.export(reopened.state.notes, "Book", true).contains("> " + value.quote))
        server.offline = false
        assertTrue(reopened.synchronize(true))
        assertEquals(value, server.row?.value)
        assertTrue(reopened.remove(listOf(fixture.id)))
        assertTrue(book().state.notes.isEmpty())
        ReaderNoteShelf(storage, server).flush()
        assertNull(server.row?.value)
        assertFalse(book().state.needsSync)
    }

    @Test fun independentEditsMergeAndDeletedRemoteNeverResurrects() = runBlocking {
        server.row = fixture.copy(revision = 1)
        val book = book()
        assertTrue(book.synchronize(true))
        assertTrue(book.save(fixture.id, value.copy(body = "My note")))
        server.row = fixture.copy(revision = 2, mutationId = "other", value = value.copy(color = "purple"))
        assertTrue(book.synchronize(false))
        assertEquals("purple", server.row?.value?.color)
        assertEquals("My note", server.row?.value?.body)
        assertEquals(1L, book.state.cursor)
        book.save(fixture.id, value.copy(body = "New draft"))
        server.row = fixture.copy(revision = 4, mutationId = "deleted", value = null)
        assertTrue(book.synchronize(true))
        assertEquals("New draft", book.state.conflicts.single().pending?.value?.body)
        assertTrue(book.resolve(fixture.id, true))
        assertTrue(book.state.notes.single().id != fixture.id)
        assertNull(server.row?.value)
    }

    @Test fun concurrentCommentEditsPreserveBothVersions() = runBlocking {
        server.row = fixture.copy(revision = 1)
        val book = book()
        assertTrue(book.synchronize(true))
        assertTrue(book.save(fixture.id, value.copy(body = "Local")))
        server.row = fixture.copy(revision = 2, mutationId = "other", value = value.copy(body = "Remote"))
        assertTrue(book.synchronize(true))
        assertEquals("Local", book.state.conflicts.single().pending?.value?.body)
        assertTrue(book.resolve(fixture.id, false))
        assertEquals("Remote", book.state.notes.single().value.body)
    }
}
