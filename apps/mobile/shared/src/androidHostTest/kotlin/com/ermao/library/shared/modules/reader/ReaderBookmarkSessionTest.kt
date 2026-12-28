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
    fun nameAndAreaSurviveReopenWithTheSamePageIdentityAndDate() = runBlocking {
        val original = entry(18)
        val device = Device(remote = listOf(original))
        val owner = device.session()
        owner.bind(this)
        yield()
        assertFalse(owner.rename(original.id, "   "))
        assertTrue(owner.rename(original.id, "  城市地图  "))
        yield()
        assertTrue(owner.saveRegion(original.position, "Page 18", "later"))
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
