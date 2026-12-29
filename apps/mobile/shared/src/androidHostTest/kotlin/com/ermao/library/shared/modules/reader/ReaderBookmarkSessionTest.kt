package com.ermao.library.shared.modules.reader

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class BookmarkCases(val cases: List<BookmarkCase>)

@Serializable
private data class BookmarkCase(
    val id: String,
    val local: List<Int>,
    val pending: List<Int>,
    val remote: List<Int>,
    val expected: List<Int>,
)

class ReaderBookmarkSessionTest {
    private val lookup = ComicPageIndex(List(42) { "pages/$it" })
    private val target = ReaderBookmarkSyncTarget("server", "resource")

    private fun page(number: Int) = checkNotNull(lookup.resolve("pages/${number - 1}", 0))

    private fun entry(number: Int): ReaderBookmark {
        val page = page(number)
        return ReaderBookmark(
            id = page.bookmarkId,
            position = ReaderPositionReport(
                locator = ReaderOpaqueLocator.parse(
                    """{"href":"${page.resourceHref}","type":"image/png","locations":{"progression":0},"extension":true}""",
                ),
                presentation = ReaderPositionPresentation(
                    displayPercent = 0.0,
                    totalProgression = 0.0,
                    currentHref = null,
                    page = null,
                    chapter = null,
                    playback = null,
                ),
            ),
            label = "Page $number",
            createdAt = "2026-08-13T01:00:00Z",
        )
    }

    private inner class Device(
        var saved: ReaderBookmarkSnapshot = ReaderBookmarkSnapshot(),
        var remote: List<ReaderBookmark> = emptyList(),
    ) : ReaderBookmarkStore, ReaderBookmarkSyncPort {
        var pendingGet: CompletableDeferred<Unit>? = null
        var pendingPut: CompletableDeferred<Unit>? = null
        var online = true
        var etag: String? = "\"v1\""
        val preconditions = mutableListOf<String?>()
        var writeable = true
        var saveErrors = 0
        var displayed = ReaderBookmarkSnapshot()
        val uploads = mutableListOf<List<String>>()

        override fun load() = saved
        override fun save(snapshot: ReaderBookmarkSnapshot): Boolean {
            if (writeable) saved = snapshot
            return writeable
        }

        override suspend fun load(target: ReaderBookmarkSyncTarget): ReaderBookmarkSyncResponse {
            pendingGet?.await()
            return if (online) ReaderBookmarkSyncResponse(true, remote, etag = etag)
            else ReaderBookmarkSyncResponse(false, failureCode = "OFFLINE")
        }

        override suspend fun replace(
            target: ReaderBookmarkSyncTarget,
            bookmarks: List<ReaderBookmark>,
            ifMatch: String?,
        ): ReaderBookmarkSyncResponse {
            assertTrue(saved.hasPending)
            // The storage and transport omit the publication's transient page lookup.
            assertEquals(saved.bookmarks.map { it.copy(comicPage = null) }, bookmarks.map { it.copy(comicPage = null) })
            uploads += bookmarks.map { it.id }
            preconditions += ifMatch
            pendingPut?.await()
            if (!online) return ReaderBookmarkSyncResponse(false, failureCode = "OFFLINE")
            if (ifMatch != etag) {
                return ReaderBookmarkSyncResponse(false, failureCode = "READER_BOOKMARKS_CHANGED")
            }
            remote = bookmarks.map { it.copy(comicPage = null) }
            return ReaderBookmarkSyncResponse(true, remote, etag = etag)
        }

        fun session() = ReaderBookmarkSession(
            store = this,
            port = this,
            target = target,
            resolveComicPage = { position ->
                // SDK decoding belongs to the native adapters. Use opaque fixture identity here.
                (1..42).firstOrNull { entry(it).position == position }?.let(::page)
            },
            onChange = { displayed = it },
            onStorageFailure = { saveErrors++ },
        ).also { it.load() }

        fun pdfSession() = ReaderBookmarkSession(
            store = this,
            port = this,
            target = target,
            resolveComicPage = null,
            onChange = { displayed = it },
            onStorageFailure = { saveErrors++ },
            resolvePdfPage = { position ->
                // Stand in for SDK decoding. Neither the name nor the displayed percentage identifies a page.
                pdfEntries.firstOrNull { it.second.position == position }?.first
            },
        ).also { it.load() }
    }

    private fun pdfEntry(index: Int, href: String) = ReaderBookmark(
        id = pdfBookmarkId(index),
        position = ReaderPositionReport(
            locator = ReaderOpaqueLocator.parse(
                """{"href":"$href","type":"application/pdf","locations":{"position":${index + 1}}}""",
            ),
            presentation = ReaderPositionPresentation(0.0, 0.0, href, null, null, null),
        ),
        label = "Page ${index + 1}",
        createdAt = "2026-09-01T00:00:00Z",
    )

    private val mobilePage = pdfEntry(1, "publication.pdf")
    private val webPage = pdfEntry(1, "document.pdf").copy(
        id = "old-web-digest", label = "实验数据", createdAt = "2026-08-20T00:00:00Z",
    )
    private val lastPage = pdfEntry(3, "document.pdf")
    private val pdfEntries = listOf(1 to mobilePage, 1 to webPage, 3 to lastPage)

    @Test
    fun pdfDuplicateKeepsNamedRecordAndTheOriginalIdDuringRenameToggleUndoAndReconnection() = runBlocking {
        val device = Device(remote = listOf(mobilePage, webPage))
        val owner = device.pdfSession()
        owner.bind(this)
        yield()
        assertEquals(listOf(webPage), device.displayed.bookmarks)
        assertEquals(webPage, owner.pdfBookmarkAt(mobilePage.position))
        assertTrue(owner.rename(webPage.id, "References"))
        yield()
        val renamed = webPage.copy(label = "References")
        assertEquals(listOf(renamed), device.remote)
        device.online = false
        assertTrue(owner.toggle(mobilePage.id, mobilePage.position, mobilePage.label, mobilePage.createdAt))
        assertEquals(webPage.id, owner.undoId)
        assertTrue(owner.undo(webPage.id))
        assertEquals(listOf(renamed), device.displayed.bookmarks)
        assertTrue(owner.remove(webPage.id))
        yield()
        assertEquals(listOf("page:" + mobilePage.id), device.saved.pendingIds)
        assertTrue(device.saved.bookmarks.isEmpty())
        owner.close()

        device.online = true
        device.remote = listOf(mobilePage.copy(id = "another-device"), lastPage)
        val reopened = device.pdfSession()
        reopened.bind(this)
        yield()
        assertEquals(listOf(lastPage), device.remote)
        assertFalse(device.displayed.hasPending)
        reopened.close()
    }

    @Test
    fun pdfDeletionDoesNotDeleteAnotherPageThatReusedTheWireIdWhileOffline() = runBlocking {
        for (original in listOf(webPage, mobilePage)) {
            val device = Device(saved = ReaderBookmarkSnapshot(listOf(original)))
            val owner = device.pdfSession()
            assertTrue(owner.remove(original.id))
            owner.close()

            val other = lastPage.copy(id = original.id, label = "Saved elsewhere")
            device.remote = listOf(mobilePage.copy(id = "replacement"), other)
            val reopened = device.pdfSession()
            reopened.bind(this)
            yield()
            assertEquals(listOf(other), device.remote)
            assertFalse(device.displayed.hasPending)
            reopened.close()
        }
    }

    @Test
    fun pdfMisleadingWireIdCannotRemoveAnUnrelatedRecord() {
        for (foreign in listOf(lastPage, entry(3))) {
            val existing = foreign.copy(id = mobilePage.id)
            val device = Device(saved = ReaderBookmarkSnapshot(listOf(existing)))
            val owner = device.pdfSession()
            assertFalse(owner.toggle(mobilePage.id, mobilePage.position, mobilePage.label, mobilePage.createdAt))
            assertEquals(existing, device.displayed.bookmarks.single())
            assertFalse(device.saved.hasPending)
            assertTrue(device.uploads.isEmpty())
            owner.close()
        }
    }

    @Test
    fun pdfOfflineAdditionDoesNotOverwriteAnUnrelatedRemotePageWithTheSameId() = runBlocking {
        val foreign = lastPage.copy(id = mobilePage.id)
        val device = Device(remote = listOf(foreign))
        val owner = device.pdfSession()
        assertTrue(owner.toggle(mobilePage.id, mobilePage.position, "New page", mobilePage.createdAt))
        owner.bind(this)
        yield()
        assertEquals(listOf(foreign), device.remote)
        assertTrue(device.uploads.isEmpty())
        assertTrue(device.saved.hasPending)
        assertEquals(mobilePage.position, device.saved.bookmarks.single().position)
        owner.close()
    }

    @Test
    fun pdfNewMarkUsesThePageIdAndAStalePutDoesNotRestoreAnotherMarkOnTheSamePage() = runBlocking {
        val device = Device()
        val owner = device.pdfSession()
        owner.bind(this)
        yield()
        device.remote = listOf(webPage, lastPage)
        device.etag = "\"v2\""
        assertTrue(owner.toggle("ignored-wire-id", mobilePage.position, "Local", mobilePage.createdAt))
        yield()
        assertEquals(listOf<String?>("\"v1\"", "\"v2\""), device.preconditions)
        assertEquals(listOf(mobilePage.copy(label = "Local"), lastPage), device.remote)
        assertFalse(owner.toggle("invalid", entry(3).position, "Not a PDF page", mobilePage.createdAt))
        assertFalse(device.displayed.hasPending)
        owner.close()
    }

    @Test
    fun mobileMatchesWebOnOfflineChangesAndConfirmedRemoteDeletions() = runBlocking {
        val path = Path.of(System.getProperty("readerComicSemanticsFixturePath"))
            .resolveSibling("comic-bookmarks-v1.json")
        val fixture = Json.decodeFromString<BookmarkCases>(Files.readString(path))
        fixture.cases.forEach { case ->
            val device = Device(
                ReaderBookmarkSnapshot(case.local.map(::entry), case.pending.map { page(it).bookmarkId }),
                case.remote.map(::entry),
            )
            val owner = device.session()
            owner.bind(this)
            yield()
            assertEquals(case.expected.map { page(it).bookmarkId }, device.displayed.bookmarks.map { it.id }, case.id)
            assertEquals(if (case.pending.isEmpty()) 0 else 1, device.uploads.size, case.id)
            assertFalse(device.saved.hasPending, case.id)
            owner.close()
        }
    }

    @Test
    fun nameSurvivesReopenWithTheSamePageIdentityAndDate() = runBlocking {
        val original = entry(18)
        val device = Device(remote = listOf(original))
        val owner = device.session()
        owner.bind(this)
        yield()
        assertFalse(owner.rename(original.id, "   "))
        assertTrue(owner.rename(original.id, "  城市地图  "))
        yield()
        assertEquals(listOf(original.copy(label = "城市地图")), device.remote)
        owner.close()
        val reopened = device.session()
        assertEquals("城市地图", reopened.bookmark(original.id)?.comicName)
        assertFalse(device.displayed.hasPending)
        reopened.close()
    }

    @Test
    fun concurrentDeviceChangesArePreservedWhenReplacingAStaleCollection() = runBlocking {
        val device = Device(remote = listOf(entry(2), entry(18)))
        val owner = device.session()
        owner.bind(this)
        yield()
        device.remote = listOf(entry(18), entry(33))
        device.etag = "\"v2\""
        assertTrue(owner.remove(entry(18).id))
        yield()
        assertEquals(listOf<String?>("\"v1\"", "\"v2\""), device.preconditions)
        assertEquals(listOf(entry(33)), device.remote)
        assertFalse(device.displayed.hasPending)
        assertTrue(owner.undo(entry(18).id))
        yield()
        assertEquals(listOf(entry(18), entry(33)), device.remote)
        owner.close()
    }

    @Test
    fun unversionedServerRefreshesBeforeWriteAndFailedStorageCanStillDisplayRemoteBookmarks() = runBlocking {
        val device = Device(remote = listOf(entry(2), entry(18)))
        device.etag = null
        device.writeable = false
        val owner = device.session()
        owner.bind(this)
        yield()
        assertEquals(2, device.displayed.bookmarks.size)
        assertFalse(owner.remove(entry(18).id))
        assertEquals(2, device.saveErrors)
        device.remote = listOf(entry(18), entry(33))
        device.writeable = true
        assertTrue(owner.remove(entry(18).id))
        yield()
        assertEquals(listOf(entry(33)), device.remote)
        owner.close()
    }

    @Test
    fun samePageWithLegacyIdsIsDeduplicatedAndOfflineEmptySnapshotIsDurable() = runBlocking {
        val old = entry(18).copy(id = "legacy-web-id")
        val newer = entry(18).copy(createdAt = "2026-08-13T01:00:00.100Z", label = "Newest")
        val device = Device(remote = listOf(newer, old))
        val owner = device.session()
        owner.bind(this)
        yield()
        assertEquals("Newest", device.displayed.bookmarks.single().label)
        device.online = false
        assertTrue(owner.toggle(old.id, old.position, old.label, old.createdAt))
        yield()
        assertTrue(device.saved.bookmarks.isEmpty())
        assertEquals(listOf(newer.id), device.saved.pendingIds)
        owner.close()
        val reopened = device.session()
        reopened.bind(this)
        yield()
        assertTrue(device.displayed.hasPending)
        assertTrue(device.displayed.bookmarks.isEmpty())
        device.online = true
        reopened.refresh()
        yield()
        assertFalse(device.saved.hasPending)
        assertTrue(device.remote.isEmpty())
        reopened.close()
    }

    @Test
    fun editsDuringLoadAndPutAreSerializedAndUndoOnlyAffectsOneBookmark() = runBlocking {
        val device = Device(remote = listOf(entry(2)))
        val get = CompletableDeferred<Unit>()
        val put = CompletableDeferred<Unit>()
        device.pendingGet = get
        device.pendingPut = put
        val owner = device.session()
        owner.bind(this)
        yield()
        val item = entry(18)
        assertTrue(owner.toggle(item.id, item.position, item.label, item.createdAt))
        get.complete(Unit)
        yield()
        assertEquals(listOf(entry(2).id, item.id), device.uploads.single())
        assertTrue(owner.remove(item.id))
        assertTrue(owner.remove(entry(2).id))
        assertTrue(owner.undo(entry(2).id))
        assertEquals(1, device.uploads.size)
        put.complete(Unit)
        yield()
        assertEquals(listOf(entry(2).id), device.uploads[1])
        assertFalse(device.displayed.hasPending)
        assertEquals(entry(2).position, device.displayed.bookmarks.single().position)
        owner.close()
    }

    @Test
    fun storageFailureNeverReportsAnUncommittedChangeAndCloseCancelsInFlightLoad() = runBlocking {
        val device = Device(remote = listOf(entry(2)))
        val get = CompletableDeferred<Unit>()
        device.pendingGet = get
        val owner = device.session()
        owner.bind(this)
        yield()
        device.writeable = false
        val item = entry(18)
        assertFalse(owner.toggle(item.id, item.position, item.label, item.createdAt))
        assertEquals(1, device.saveErrors)
        owner.close()
        get.complete(Unit)
        yield()
        assertEquals(ReaderBookmarkSnapshot(), device.displayed)
        assertTrue(device.uploads.isEmpty())
    }
}
