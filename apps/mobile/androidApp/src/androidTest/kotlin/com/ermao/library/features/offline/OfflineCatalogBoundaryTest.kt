package com.ermao.library.features.offline

import android.content.ContextWrapper
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.features.downloads.AccountDownloads
import com.ermao.library.features.downloads.infrastructure.AndroidDownloadCatalog
import com.ermao.library.features.downloads.infrastructure.AtomicDownloadFileSink
import com.ermao.library.features.downloads.infrastructure.SharedDownloadCatalogAdapter
import com.ermao.library.features.downloads.model.AndroidDownloadNamespace
import com.ermao.library.features.downloads.model.AndroidDownloadRecord
import com.ermao.library.features.downloads.model.AndroidDownloadStatus
import com.ermao.library.platform.persistence.AndroidCoverCache
import com.ermao.library.shared.core.network.AndroidEncryptedCookieVault
import com.ermao.library.shared.core.network.ApiClientFactory
import com.ermao.library.shared.createAndroidOfflineLibrary
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.downloads.DownloadCatalogRepository
import com.ermao.library.shared.modules.downloads.DownloadRequestContext
import com.ermao.library.shared.modules.downloads.createDownloadsGateway
import com.ermao.library.shared.modules.downloads.toDownloadNamespace
import com.ermao.library.shared.modules.library.BooksQuery
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.ContentResult
import com.ermao.library.shared.modules.library.ResourceReadingUnitsQuery
import com.ermao.library.shared.modules.offline.OfflineCache
import com.ermao.library.shared.modules.offline.OfflineCopyStatus
import com.ermao.library.shared.modules.offline.OfflineDownloadMode
import com.ermao.library.shared.modules.offline.OfflineLibrary
import com.ermao.library.shared.modules.offline.ServerReachability
import com.ermao.library.shared.modules.offline.ShelfDownloadTarget
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real mobile transport and bundled SQLite with a test-only loopback server and directory. */
@RunWith(AndroidJUnit4::class)
class OfflineCatalogBoundaryTest {
    private val app = ApplicationProvider.getApplicationContext<ErmaoLibraryApplication>()
    private val folder = File(app.cacheDir, "catalog-" + UUID.randomUUID()).apply { check(mkdirs()) }
    private val user = PrivateDataNamespace("fixture", "a", 1)

    @After
    fun discardFixture() {
        check(folder.canonicalFile.parentFile == app.cacheDir.canonicalFile && folder.name.startsWith("catalog-"))
        folder.deleteRecursively()
    }

    private fun open() = createAndroidOfflineLibrary(object : ContextWrapper(app) {
        override fun getNoBackupFilesDir(): File = folder
    })

    private fun OfflineLibrary.bind(
        endpoint: Endpoint, ns: PrivateDataNamespace = user, files: DownloadCatalogRepository = app.sharedDownloadCatalog,
        target: ShelfDownloadTarget? = null,
    ): ContentRequestContext {
        val parsed = ServerBaseUrl.parse("http://127.0.0.1:" + endpoint.port) as ServerBaseUrlParseResult.Valid
        val profile = ServerProfile(folder.name, "Test", parsed.baseUrl, ns.serverIdentity, true, TlsMode.SystemTrust)
        val context = ContentRequestContext(profile, ns)
        attach(context, files, null, null, target)
        foreground(true)
        return context
    }

    private suspend fun OfflineLibrary.settled(expected: ServerReachability) {
        val snapshot = withTimeout(10_000) {
            state.first { it.server != ServerReachability.Checking && !it.syncing }
        }
        assertEquals(snapshot.lastError, expected, snapshot.server)
    }

    @Test
    fun interruptedPageResumesAndRepeatedRowsDoNotDuplicate() = runBlocking {
        Endpoint().use { service ->
            service.answer = { uri ->
                if (uri.getQueryParameter("after") == "0") 200 to page(1, 2, listOf(1))
                else 503 to "<html>Unavailable</html>"
            }
            val first = open()
            try {
                val context = first.bind(service)
                first.settled(ServerReachability.Offline)
                assertFalse(first.currentState.ready)
                assertEquals(0L, first.currentState.lastCatalogSync)
                assertEquals(1, first.availability(user, "b").total)
                assertEquals(1, (first.content.loadBooks(context, BooksQuery()) as ContentResult.Content).value.total)
                first.setDownloadMode(user, OfflineDownloadMode.CurrentAndNext)
            } finally {
                first.close()
            }
            service.paths.clear()
            service.answer = { uri ->
                when {
                    uri.path == "/api/mobile/shelves" -> 200 to shelves
                    uri.getQueryParameter("after") == "1" -> 200 to page(2, 2, listOf(2, 1))
                    else -> 200 to page(2, 2, emptyList())
                }
            }
            val next = open()
            try {
                next.bind(service)
                next.settled(ServerReachability.Online)
                assertEquals("1", service.paths.first().getQueryParameter("after"))
                assertEquals("2", service.paths.first().getQueryParameter("until"))
                assertTrue(next.currentState.ready)
                assertTrue(next.currentState.lastCatalogSync > 0)
                assertEquals(2, next.availability(user, "b").total)
                assertEquals(OfflineDownloadMode.CurrentAndNext, next.currentState.downloadMode)
                assertEquals(listOf("r1", "r2"), next.downloadPlan(user, "r1"))
                assertEquals(listOf("r2"), next.downloadPlan(user, "r2"))
                next.setDownloadMode(user, OfflineDownloadMode.Current)
                assertEquals(listOf("r1"), next.downloadPlan(user, "r1"))
                val directory = requireNotNull(next.comicDirectory(user, "b", "r1", emptyList()))
                assertEquals("r2", directory.adjacent(true)?.resourceId)
                next.setDownloadMode(user, OfflineDownloadMode.OnDemand)
                assertTrue(next.downloadPlan(user, "r1").isEmpty())
                next.purge(user.copy(userId = "other"))
                assertEquals(2, next.availability(user, "b").total)
                next.purge(user)
                assertEquals(0, next.availability(user, "b").total)
            } finally {
                next.close()
            }
        }
    }

    @Test
    fun latePageCannotEnterAnotherAccountAndLegacyFallsBackToBooks() = runBlocking {
        Endpoint().use { service ->
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val local = open()
            try {
                service.answer = {
                    started.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    200 to page(1, 1, listOf(1))
                }
                local.bind(service)
                assertTrue(started.await(10, TimeUnit.SECONDS))
                val second = user.copy(userId = "b")
                local.bind(service, second)
                release.countDown()
                local.settled(ServerReachability.SessionChanged)
                assertEquals(second, local.currentState.namespace)
                assertEquals(0, local.availability(second, "b").total)
                assertEquals(0, local.availability(user, "b").total)
                service.answer = { uri ->
                    if (uri.path == "/api/books") {
                        200 to """{"books":[],"page":1,"pageSize":24,"total":0,"totalPages":0}"""
                    } else 404 to "{}"
                }
                val context = local.bind(service)
                local.settled(ServerReachability.Legacy)
                val result = local.content.loadBooks(context, BooksQuery())
                assertTrue(result.toString(), result is ContentResult.Content)
                assertTrue(service.paths.any { it.path == "/api/books" })
            } finally {
                release.countDown()
                local.close()
            }
        }
    }

    private fun localRecord(reference: String) = AndroidDownloadRecord(
        taskId = "read", namespace = AndroidDownloadNamespace("fixture", "a", 1),
        bookId = "b", bookTitle = "Book", author = "Author", coverUrl = "",
        resourceId = "r1", resourceTitle = "Chapter", format = "CBZ", readerType = "comic",
        assetId = "asset", sourceApiPath = "/api/assets/asset", sourceMimeType = "application/zip",
        expectedBytes = 4, transferredBytes = 4, status = AndroidDownloadStatus.Completed,
        localReference = reference, verified = true, createdAtEpochMillis = 1, updatedAtEpochMillis = 2,
    )

    @Test
    fun storageClearsOnlyChosenCachesAndRemovesOnlyFilesFromThePreview() = runBlocking {
        val downloads = AndroidDownloadCatalog(folder)
        val sink = AtomicDownloadFileSink(folder)
        val adapter = SharedDownloadCatalogAdapter(downloads, sink)
        val files = object : ContextWrapper(app) { override fun getCacheDir(): File = folder }
        val saved = folder.resolve("first.bin").apply { writeText("book") }
        val original = localRecord(saved.name)
        downloads.upsert(original)
        val paused = original.copy(
            resourceId = "r2", taskId = "pause", status = AndroidDownloadStatus.Paused, verified = false,
            localReference = null, transferredBytes = 2,
        )
        val part = sink.begin(paused.namespace, paused.resourceId, paused.assetId, taskId = paused.taskId)
        part.write(byteArrayOf(1, 2))
        part.pause()
        downloads.upsert(paused)
        Endpoint().use { service ->
            service.answer = { uri ->
                when (uri.path) {
                    "/api/mobile/shelves" -> 200 to shelves
                    "/api/books/b/cover" -> 200 to "image"
                    "/api/books/b/resources/r1/reading-units" -> 200 to """{"bookId":"b","resourceId":"r1",
                        "page":{"page":1,"pageSize":50,"total":0,"totalPages":1},"progress":0.0}"""
                    else -> 200 to page(2, 2, listOf(1, 2))
                }
            }
            val local = open()
            val context = local.bind(service, files = adapter)
            val models = ViewModelStore()
            try {
                local.settled(ServerReachability.Online)
                val actions = withContext(Dispatchers.Main) {
                    val gateway = createDownloadsGateway(ApiClientFactory(AndroidEncryptedCookieVault(app)), context.profile)
                    val factory = AccountDownloads.factory(
                        downloads, adapter, sink, gateway, DownloadRequestContext(context.profile, user.toDownloadNamespace()), local,
                    )
                    ViewModelProvider(models, factory)[AccountDownloads::class.java]
                }
                val path = "/api/books/b/cover?v=fixture"
                assertEquals(5, AndroidCoverCache.load(files, context, path, local.content)?.size)
                val units = local.content.loadResourceReadingUnits(context, ResourceReadingUnitsQuery("b", "r1"))
                assertTrue(units is ContentResult.Content)
                suspend fun measured() = local.storage(user, actions.fileUsage(), AndroidCoverCache.storedBytes(files, context))
                val preview = measured()
                assertEquals(10L, preview.covers)
                assertTrue(preview.navigation > 0)
                assertEquals(2L, preview.partial)
                assertEquals(4L, preview.comics)
                local.clearCache(user, OfflineCache.Covers)
                AndroidCoverCache.clearNamespace(files, context)
                assertEquals(0L, measured().covers)
                assertEquals(preview.navigation, measured().navigation)
                local.clearCache(user, OfflineCache.Navigation)
                assertEquals(6L, measured().total)
                assertEquals("book", saved.readText())
                val added = folder.resolve("new.bin").apply { writeText("next") }
                downloads.upsert(original.copy(taskId = "added", resourceId = "r3", localReference = added.name))
                assertTrue(withContext(Dispatchers.Main) { actions.removeStored(preview.books.single()) })
                assertFalse(saved.exists())
                assertEquals("next", added.readText())
                assertEquals(2L, measured().partial)
                assertEquals(listOf("added"), measured().books.single().taskIds)
            } finally {
                withContext(Dispatchers.Main) { models.clear() }
                AndroidCoverCache.clearNamespace(files, context)
                local.close()
            }
        }
    }

    @Test
    fun existingDownloadSurvivesOfflineUpgradeAndTracksFileRemoval() = runBlocking {
        val downloads = AndroidDownloadCatalog(folder)
        val sink = AtomicDownloadFileSink(folder)
        val adapter = SharedDownloadCatalogAdapter(downloads, sink)
        val file = folder.resolve("read.bin").apply { writeText("test") }
        val item = localRecord(file.name)
        downloads.upsert(item)
        downloads.upsert(item.copy(
            taskId = "paused", resourceId = "r2", assetId = "asset2", status = AndroidDownloadStatus.Paused,
            transferredBytes = 1, localReference = null, verified = false,
        ))
        Endpoint().use { service ->
            val local = open()
            suspend fun expect(count: Int) {
                local.localChanged()
                withTimeout(5_000) {
                    while (local.availability(user, "b").downloaded != count) delay(20)
                }
            }
            try {
                val context = local.bind(service, files = adapter)
                local.settled(ServerReachability.Offline)
                expect(1)
                assertEquals("b", (local.content.loadHome(context) as ContentResult.Content).value.downloaded.single().id)
                assertTrue((local.content.loadRecentAdded(context) as ContentResult.Content).value.isEmpty())
                assertFalse(local.missingOffline(context, "r1"))
                assertTrue(local.missingOffline(context, "r2"))
                assertEquals(4L, sink.usage(item).savedBytes)
                file.writeText("x")
                assertEquals(1L, sink.usage(item).savedBytes)
                expect(0)
                withTimeout(10_000) { local.state.first { it.copies.resource("r1") == OfflineCopyStatus.Invalid } }
                assertTrue(local.missingOffline(context, "r1"))
                file.writeText("test")
                expect(1)
                service.answer = { uri ->
                    if (uri.path == "/api/mobile/shelves") 200 to shelves else 200 to page(2, 2, listOf(1, 2))
                }
                local.refresh()
                withTimeout(10_000) { local.state.first { it.ready && !it.syncing } }
                local.setDownloadMode(user, OfflineDownloadMode.CurrentAndNext)
                assertTrue(local.downloadPlan(user, "r1").isEmpty())
                assertEquals(OfflineCopyStatus.Ready, local.currentState.copies.resource("r1"))
                assertEquals(OfflineCopyStatus.Paused, local.currentState.copies.resource("r2"))
                assertEquals(1, local.currentState.copies.book("b")?.downloaded)
                assertEquals(2, local.currentState.copies.book("b")?.total)
                val copies = adapter.listArtifacts(user.toDownloadNamespace())
                val copy = copies.single()
                assertTrue(local.accepts(copy))
                assertFalse(local.accepts(copy.copy(
                    descriptor = copy.descriptor.copy(identity = copy.identity.copy(assetId = "older")),
                )))
                service.answer = { 503 to "{}" }
                local.refresh()
                withTimeout(10_000) { local.state.first { it.offline && !it.syncing } }
                val directory = requireNotNull(local.comicDirectory(user, "b", "r1", copies))
                assertTrue(directory.offline)
                assertEquals(listOf("r1", "r2"), directory.ordered.map { it.resourceId })
                assertEquals(null, directory.adjacent(true))
                service.answer = { uri ->
                    if (uri.path == "/api/mobile/shelves") 200 to shelves else 200 to page(2, 2, emptyList())
                }
                local.refresh()
                withTimeout(10_000) { local.state.first { it.server == ServerReachability.Online && !it.syncing } }
                assertEquals(AndroidDownloadStatus.Paused, downloads.record(item.namespace, "paused")?.status)
                service.answer = { 200 to page(3, 3, listOf(1)).replace("\"asset\"", "\"asset-new\"") }
                local.refresh()
                withTimeout(10_000) { local.state.first { it.copies.resource("r1") == OfflineCopyStatus.Outdated && !it.syncing } }
                assertEquals(0, local.availability(user, "b").downloaded)
                assertTrue(file.exists())
                assertFalse(local.accepts(copy))
                val newer = folder.resolve("newer.bin").apply { writeText("next") }
                val current = item.copy(
                    taskId = "new", assetId = "asset-new", localReference = newer.name, updatedAtEpochMillis = 3,
                )
                downloads.upsert(current)
                expect(1)
                val mixed = withTimeout(10_000) {
                    local.state.first { it.copies.resource("r1") == OfflineCopyStatus.Ready }.copies
                }
                assertTrue(mixed.outdatedTask(item.taskId))
                assertFalse(mixed.outdatedTask(current.taskId))
                assertEquals(1, mixed.book("b")?.downloaded)
                adapter.deleteTask(user.toDownloadNamespace(), current.taskId)
                adapter.deleteTask(user.toDownloadNamespace(), item.taskId)
                local.removedDownload(user, item.resourceId)
                expect(0)
                assertFalse(file.exists())
                assertEquals(listOf("r1"), local.downloadPlan(user, "r1"))
                assertEquals(AndroidDownloadStatus.Paused, downloads.record(item.namespace, "paused")?.status)
            } finally {
                local.close()
            }
        }
    }

    @Test
    fun successfulSyncTimeSurvivesDisconnectAndManualRetrySignalsNotes() = runBlocking {
        Endpoint().use { endpoint ->
            fun online(uri: Uri) = if (uri.path == "/api/mobile/shelves") 200 to shelves else 200 to page(1, 1, listOf(1))
            endpoint.answer = ::online
            val first = open()
            val last = try {
                first.bind(endpoint)
                first.settled(ServerReachability.Online)
                first.currentState.lastCatalogSync.also { assertTrue(it > 0) }
            } finally {
                first.close()
            }
            endpoint.answer = { 503 to "{}" }
            val next = open()
            try {
                next.bind(endpoint)
                next.settled(ServerReachability.Offline)
                assertEquals(last, next.currentState.lastCatalogSync)
                val before = next.currentState.noteRetry
                endpoint.answer = ::online
                next.refresh()
                withTimeout(10_000) { next.state.first { it.server == ServerReachability.Online && !it.syncing } }
                assertTrue(next.currentState.noteRetry > before)
                assertTrue(next.currentState.lastCatalogSync > last)
                val automatic = next.currentState
                next.syncNow()
                withTimeout(10_000) { next.state.first { it.lastCatalogSync > automatic.lastCatalogSync && !it.syncing } }
                assertTrue(next.currentState.noteRetry > automatic.noteRetry)
            } finally {
                next.close()
            }
        }
    }

    @Test
    fun shelfDownloadsUseTheWholeSnapshotAndRespectManualChoicesAcrossRestarts() = runBlocking {
        val downloads = AndroidDownloadCatalog(folder)
        val adapter = SharedDownloadCatalogAdapter(downloads, AtomicDownloadFileSink(folder))
        val owner = AndroidDownloadNamespace("fixture", "a", 1)
        val calls = ConcurrentLinkedQueue<String>()
        val catalog = shelves.replace(
            """"shelves":[],"members":{}""",
            """"shelves":[
                {"id":"static","name":"Reading","kind":"STATIC","collectionIds":["group"],"rulesSupported":true},
                {"id":"smart","name":"Recent","kind":"SMART","collectionIds":["group"],"rulesSupported":true},
                {"id":"group","name":"Both","kind":"COLLECTION","collectionIds":[],"rulesSupported":true}
            ],"members":{"static":["b"]}""",
        ).replace(""""nextBatch":null""", """"nextBatch":1""")
        val smart = shelves.replace(
            """"shelves":[],"members":{}""", """"shelves":null,"members":{"smart":["b"]}""",
        )
        suspend fun OfflineLibrary.awaitCopy(id: String, status: OfflineCopyStatus) {
            val snapshot = kotlinx.coroutines.withTimeoutOrNull(10_000) {
                state.first { it.copies.resource(id) == status || it.server == ServerReachability.SyncFailed }
            } ?: currentState
            assertEquals("calls=$calls state=$snapshot", status, snapshot.copies.resource(id))
        }
        fun item(id: String) = AndroidDownloadRecord(
            taskId = id, namespace = owner, bookId = "b", bookTitle = "Book", author = "", coverUrl = "",
            resourceId = id, resourceTitle = "Chapter", format = "CBZ", readerType = "comic",
            assetId = "asset", sourceApiPath = "/api/assets/asset", sourceMimeType = "application/zip",
            expectedBytes = 4, transferredBytes = 4, status = AndroidDownloadStatus.Completed,
            localReference = "$id.bin", verified = true, createdAtEpochMillis = 1, updatedAtEpochMillis = 2,
        )
        val transfer = ShelfDownloadTarget { id ->
            calls.add(id)
            folder.resolve("$id.bin").writeText("data")
            downloads.upsert(item(id))
        }
        downloads.upsert(item("r2").copy(
            status = AndroidDownloadStatus.Paused, verified = false, transferredBytes = 1, localReference = null,
        ))
        Endpoint().use { endpoint ->
            fun respond(revision: Int, ids: List<Int>) {
                endpoint.answer = { uri ->
                    when {
                        uri.path != "/api/mobile/shelves" -> 200 to page(revision, revision, ids)
                        uri.getQueryParameter("batch") == "0" -> 200 to catalog
                        else -> 200 to smart
                    }
                }
            }
            respond(2, listOf(1, 2))
            val first = open()
            try {
                first.bind(endpoint, files = adapter, target = transfer)
                first.settled(ServerReachability.Online)
                assertEquals(2, first.shelfSummary(user, "group")?.total)
                first.keepShelf(user, "group", true)
                first.awaitCopy("r1", OfflineCopyStatus.Ready)
                assertEquals(listOf("r1"), calls.toList())
                assertEquals(1, first.shelfSummary(user, "group")?.paused)
                first.keepShelf(user, "smart", true)
                adapter.deleteTask(user.toDownloadNamespace(), "r1")
                first.removedDownload(user, "r1")
                first.awaitCopy("r1", OfflineCopyStatus.OnlineOnly)
                assertEquals(1, first.shelfSummary(user, "group")?.excluded)
                assertEquals(false, first.shelfSummary(user, "group")?.awaitingDownload)
                first.setDownloadMode(user, OfflineDownloadMode.Current)
                assertEquals(listOf("r1"), first.downloadPlan(user, "r1"))
                assertEquals(null, first.shelfSummary(user.copy(userId = "other"), "group"))
            } finally {
                first.close()
            }
            val next = open()
            try {
                respond(3, listOf(3))
                next.bind(endpoint, files = adapter, target = transfer)
                next.awaitCopy("r3", OfflineCopyStatus.Ready)
                assertEquals(listOf("r1", "r3"), calls.toList())
                assertEquals(true, next.shelfSummary(user, "group")?.enabled)
                next.keepShelf(user, "group", false)
                next.keepShelf(user, "smart", false)
                endpoint.answer = { 503 to "{}" }
                next.refresh()
                withTimeout(10_000) { next.state.first { it.offline && !it.syncing } }
                next.downloadShelfOnce(user, "static")
                assertEquals(1, next.shelfSummary(user, "static")?.requested)
                assertEquals(true, next.shelfSummary(user, "static")?.awaitingDownload)
                respond(4, listOf(4))
                next.refresh()
                next.awaitCopy("r1", OfflineCopyStatus.Ready)
                assertEquals(listOf("r1", "r3", "r1"), calls.toList())
                assertTrue(folder.resolve("r3.bin").exists())
                assertEquals(AndroidDownloadStatus.Paused, downloads.record(owner, "r2")?.status)
                assertEquals(4, next.shelfSummary(user, "group")?.total)
                val files = downloads.records(owner).map(AtomicDownloadFileSink(folder)::usage)
                val used = next.storage(user, files + files, 12L)
                assertEquals(20L, used.total)
                assertEquals(8L, used.comics)
                assertEquals(8L, used.libraries.single().bytes)
                assertEquals(setOf("r1", "r3"), used.books.single().taskIds.toSet())
                assertEquals(setOf("group", "static", "smart"), used.shelves.map { it.key }.toSet())
                assertTrue(used.shelves.all { it.bytes == 8L && it.count == 2 })
                assertTrue(runCatching { next.clearCache(user.copy(userId = "other"), OfflineCache.Covers) }.isFailure)
                next.clearCache(user, OfflineCache.Covers)
                next.clearCache(user, OfflineCache.Navigation)
                assertEquals(8L, next.storage(user, files, 0L).total)
                assertEquals(2, next.availability(user, "b").downloaded)
                assertTrue(folder.resolve("r1.bin").isFile)
            } finally {
                next.close()
            }
        }
    }

    private fun page(cursor: Int, until: Int, resources: List<Int>): String {
        val rows = resources.joinToString(",") {
            """{"key":"k$it","id":"r$it","sourceNodeId":"n$it","bookId":"b","title":"$it",
                "format":"CBZ","assetId":"asset","readerType":"comic","resourceIndex":$it}"""
        }
        return """{"serverIdentity":"fixture","userId":"a","authzVersion":1,"scope":"catalog",
            "cursor":$cursor,"until":$until,"reset":false,"books":[{"key":"key","id":"b","title":"Book"}],
            "resources":[$rows],"reading":[],"removedBooks":[],"removedResources":[],"shelvesChanged":false}"""
    }

    private val shelves = """{"serverIdentity":"fixture","userId":"a","authzVersion":1,"revision":1,
        "shelves":[],"members":{},"nextBatch":null,"nextOffset":0}"""

    private class Endpoint : Closeable {
        private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val port: Int = server.localPort
        val paths = ConcurrentLinkedQueue<Uri>()
        @Volatile var answer: (Uri) -> Pair<Int, String> = { 503 to "{}" }
        private val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 10_000
                        val reader = socket.getInputStream().bufferedReader()
                        val path = reader.readLine()?.split(" ")?.getOrNull(1) ?: return@use
                        while (!reader.readLine().isNullOrEmpty()) { /* Discard request headers. */ }
                        val uri = Uri.parse(path)
                        paths.add(uri)
                        val (code, body) = answer(uri)
                        val image = code == 200 && uri.path?.endsWith("/cover") == true
                        val mime = if (image) "image/png" else "application/json"
                        val bytes = (if (code == 200 && !image) """{"ok":true,"data":$body}""" else body).encodeToByteArray()
                        val headers = "HTTP/1.1 $code Fixture\r\nConnection: close\r\n" +
                            "Content-Type: $mime\r\nContent-Length: " + bytes.size + "\r\n\r\n"
                        socket.getOutputStream().apply { write(headers.encodeToByteArray()); write(bytes); flush() }
                    }
                } catch (_: IOException) {
                    // Cancellation while the endpoint is holding a response closes the connection.
                }
            }
        }

        override fun close() {
            server.close()
            worker.join(1_000)
        }
    }
}
