package com.ermao.library.features.offline

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.downloads.toDownloadNamespace
import com.ermao.library.shared.modules.offline.OfflineCopyStatus
import com.ermao.library.shared.modules.offline.ServerReachability
import com.ermao.library.shared.modules.library.BookContentSort
import com.ermao.library.shared.modules.library.BookContentTarget
import com.ermao.library.shared.modules.library.BooksQuery
import com.ermao.library.shared.modules.library.FacetQuery
import com.ermao.library.shared.modules.library.GroupingQuery
import com.ermao.library.shared.modules.library.LibraryFilters
import com.ermao.library.shared.modules.library.ResourceReadingUnitsQuery
import com.ermao.library.shared.modules.library.domain.FacetKind
import com.ermao.library.shared.modules.library.loadBookContentPage
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.ContentResult
import com.ermao.library.shared.modules.reader.ReaderLaunchLocal
import com.ermao.library.shared.modules.shelf.domain.ShelfKind
import com.ermao.library.shared.modules.shelf.domain.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.domain.ShelfResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Run against a disposable local instance with a scanned fixture, then repeat with its USB route removed. */
@RunWith(AndroidJUnit4::class)
class OfflineLibraryDeviceTest {
    @Test
    fun opensPrivateCatalogAfterRestart() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("offlineServer")
        val disconnected = args.getString("offlineOnly") == "true"
        val selectedBook = args.getString("offlineBook")
        if (!disconnected) assumeNotNull(url, selectedBook)
        val app = ApplicationProvider.getApplicationContext<ErmaoLibraryApplication>()
        val runtime = app.mobileRuntime
        val db = app.offlineLibrary
        if (disconnected) {
            runtime.start()
        } else {
            runtime.loginToServer(
                requireNotNull(url), requireNotNull(args.getString("offlineUser")),
                requireNotNull(args.getString("offlinePassword")),
            )
        }
        val session = runtime.currentSession
        check(session is AppSession.Authenticated) { session::class.simpleName.orEmpty() }
        val namespace = session.identity.namespace
        db.foreground(true)
        val state = withTimeout(45_000) {
            db.state.first {
                it.namespace == namespace && !it.syncing && it.server != ServerReachability.Checking
            }
        }
        assertEquals(
            state.lastError,
            if (disconnected) ServerReachability.Offline else ServerReachability.Online, state.server,
        )
        assertTrue(state.ready)
        // With only offlineOnly, exercise the installed fixtures in place. No identifiers or credentials in adb.
        val saved = if (disconnected && selectedBook == null) {
            app.sharedDownloadCatalog.listArtifacts(namespace.toDownloadNamespace())
                .filter { db.accepts(it) }
                .distinctBy { it.identity.bookId }
                .also { assertTrue("No local fixtures", it.isNotEmpty()) }
        } else emptyList()
        val book = selectedBook ?: saved.first().identity.bookId
        assertTrue(db.availability(namespace, requireNotNull(book)).total > 0)
        assertEquals(0, db.availability(namespace.copy(userId = "another-user"), book).total)
        assertEquals(0, db.availability(namespace.copy(serverIdentity = "different-server"), book).total)
        assertEquals(0, db.availability(namespace.copy(authorizationVersion = namespace.authorizationVersion + 1), book).total)
        val fixtures = args.getString("offlineResources")?.split(",") ?: saved.map { it.identity.resourceId }
        if (fixtures.isNotEmpty()) {
            val downloads = withContext(Dispatchers.Main) { app.accountDownloads(session) }
            val context = ContentRequestContext(session.profile, namespace)
            if (saved.isNotEmpty()) {
                val usage = db.storage(namespace, downloads.fileUsage(), 0L)
                val books = usage.books.map { it.key }.toSet()
                for (item in saved) {
                    assertTrue(item.identity.bookId in books)
                    assertEquals(OfflineCopyStatus.Ready, state.copies.resource(item.identity.resourceId))
                }
                InstrumentationRegistry.getInstrumentation().sendStatus(1, android.os.Bundle().apply {
                    putString("offlineFormats", saved.map { it.descriptor.format }.distinct().sorted().joinToString())
                })
            }
            val repository = app.contentRepository
            val listing = repository.loadBooks(context, BooksQuery()) as ContentResult.Content
            assertTrue("Local library", listing.value.total >= fixtures.size)
            assertTrue((repository.loadLibraryOptions(context) as ContentResult.Content).value.isNotEmpty())
            val first = listing.value.items.first()
            val matching = repository.loadBooks(context, BooksQuery(query = first.title)) as ContentResult.Content
            assertTrue(matching.value.items.any { it.id == first.id })
            for (kind in FacetKind.entries) {
                val groups = repository.loadGroupings(context, GroupingQuery(kind)) as ContentResult.Content
                val item = groups.value.items.firstOrNull() ?: continue
                val same = repository.loadFacet(context, FacetQuery(kind, item.id)) as ContentResult.Content
                assertEquals(item.bookCount, same.value.books.total)
            }
            val coordinator = downloads.readerLaunchCoordinator(db)
            for (id in fixtures) {
                if (!disconnected) {
                    withContext(Dispatchers.Main) { downloads.requestDownload(id) }
                    withTimeout(30_000) {
                        while (downloads.recordsByResource.value[id]?.isReadable != true) {
                            check(downloads.failureByResource.value[id] == null) {
                                "$id: ${downloads.failureByResource.value[id]}"
                            }
                            delay(100)
                        }
                    }
                }
                val artifact = app.sharedDownloadCatalog.listArtifacts(downloads.requestContext.namespace)
                    .first { it.identity.resourceId == id }
                assertTrue("Catalog version mismatch for $id", db.accepts(artifact))
                val detail = loadBookContentPage(
                    repository, context, artifact.identity.bookId, BookContentTarget.Root,
                    BookContentSort.NameAscending, 1,
                ) as ContentResult.Content
                assertTrue(detail.value.book.resources.any { it.id == id })
                assertTrue(detail.value.contents?.currentResourceIds?.contains(id) == true)
                val units = repository.loadResourceReadingUnits(
                    context, ResourceReadingUnitsQuery(artifact.identity.bookId, id),
                )
                if (disconnected) assertTrue(units is ContentResult.Content)
                if (artifact.descriptor.readerType.name == "Audio") {
                    assertEquals(artifact, db.localAudio(context, id, null))
                } else {
                    val open = withTimeout(2_000) { coordinator.prepare(downloads.requestContext, id) }
                    assertTrue("$id: $open", open is ReaderLaunchLocal)
                }
            }
            db.localChanged()
            withTimeout(10_000) {
                do {
                    delay(50)
                    val home = app.contentRepository.loadHome(context) as ContentResult.Content
                } while (home.value.downloaded.size < fixtures.size)
            }
            val local = repository.loadBooks(
                context, BooksQuery(filters = LibraryFilters(downloadedOnly = true)),
            ) as ContentResult.Content
            assertTrue(local.value.total >= fixtures.size)
        }
        args.getString("offlineShelf")?.let { name ->
            val context = ShelfRequestContext(session.profile, namespace)
            val catalog = (db.shelfCatalog.loadCatalog(context) as ShelfResult.Content).value
            val shelf = catalog.single { it.name == name }
            val group = catalog.first { it.id in shelf.collectionIds }
            val groupPage = (db.shelfCatalog.loadPage(context, group.id, 1) as ShelfResult.Content).value
            assertTrue(groupPage.members.any { it.id == shelf.id })
            val smart = catalog.first { it.kind == ShelfKind.Smart }
            val computed = (db.shelfCatalog.loadPage(context, smart.id, 1) as ShelfResult.Content).value
            assertEquals(smart.count, computed.shelf.count)
            val target = requireNotNull(args.getString("shelfBook"))
            val memberships = db.shelves
            suspend fun current() = (memberships.loadShelves(context, target) as ShelfResult.Content).value
            if (args.getString("shelfToggle") == "yes") {
                check(disconnected)
                repeat(3) {
                    val selection = current()
                    val ids = selection.initialShelfIds
                    val desired = if (shelf.id in ids) ids - shelf.id else ids + shelf.id
                    assertTrue(memberships.saveMemberships(context, selection, desired) is ShelfResult.Content)
                    assertEquals(desired, current().initialShelfIds)
                }
            }
            val selected = args.getString("shelfExpected") == "yes"
            assertEquals(selected, shelf.id in current().initialShelfIds)
            val detail = (db.shelfCatalog.loadPage(context, shelf.id, 1) as ShelfResult.Content).value
            assertEquals(selected, detail.shelf.books.any { it.id == target })
            if (disconnected && args.getString("shelfPending") == "yes") {
                assertEquals(1, db.currentState.pendingMemberships)
            } else if (!disconnected) {
                withTimeout(20_000) { db.state.first { it.pendingMemberships == 0 && !it.syncing } }
            }
        }
        db.foreground(false)
    }
}
