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
        override fun read(resourceId: String): String? = records[resourceId]
        override fun save(resourceId: String, payload: String): Boolean {
            records[resourceId] = payload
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
