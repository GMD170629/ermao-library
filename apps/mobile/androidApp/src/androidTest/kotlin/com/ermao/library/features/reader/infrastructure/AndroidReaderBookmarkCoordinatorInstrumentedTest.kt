package com.ermao.library.features.reader.infrastructure

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderBookmarkSnapshot
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncPort
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncResponse
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncTarget
import com.ermao.library.shared.modules.reader.ReaderOpaqueLocator
import com.ermao.library.shared.modules.reader.ReaderPositionPresentation
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.reader.ReaderPagePresentation
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class AndroidReaderBookmarkCoordinatorInstrumentedTest {
    @Test
    fun failedPdfMigrationDoesNotStartSyncOrOverwritePendingDeletion() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val namespace = ReaderSyncNamespace("bookmark-test-${UUID.randomUUID()}", "user", 0)
        val resourceId = "pdf-test"
        val legacy = AndroidReaderBookmarkStore(context, namespace, resourceId)
        val deleted = ReaderBookmarkSnapshot(pendingIds = listOf("pdf:position:2"))
        var commits = 0
        val failingContext = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val storage = super.getSharedPreferences(name, mode)
                return object : SharedPreferences by storage {
                    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by storage.edit() {
                        override fun commit(): Boolean {
                            commits++
                            return false
                        }
                    }
                }
            }
        }
        var requests = 0
        val remote = object : ReaderBookmarkSyncPort {
            override suspend fun load(target: ReaderBookmarkSyncTarget): ReaderBookmarkSyncResponse {
                requests++
                return ReaderBookmarkSyncResponse(true)
            }

            override suspend fun replace(
                target: ReaderBookmarkSyncTarget, bookmarks: List<ReaderBookmark>, ifMatch: String?,
            ): ReaderBookmarkSyncResponse {
                requests++
                return ReaderBookmarkSyncResponse(true)
            }
        }
        val coordinator = AndroidReaderBookmarkCoordinator(
            AndroidReaderBookmarkStore(failingContext, namespace, resourceId), remote,
            ReaderBookmarkSyncTarget(namespace.serverIdentity, resourceId),
            currentPosition = ::pdfPosition, bookmarkLabel = { "3" }, bookmarkId = { "pdf:position:2" },
            navigateToPosition = { true }, resolvePdfPage = { 2 },
        )
        try {
            assertTrue(legacy.save(deleted))
            coordinator.bindPdfEdition("edition-a")
            coordinator.load()
            coordinator.bind(this)
            coordinator.refresh()
            assertEquals(null, coordinator.toggleCurrentBookmark())
            yield()
            assertEquals(1, commits)
            assertEquals(0, requests)
            assertEquals(deleted, legacy.load())
            val restored = AndroidReaderBookmarkStore(context, namespace, resourceId)
            restored.bindPdf("edition-a")
            assertEquals(deleted, restored.load())
            val replacement = AndroidReaderBookmarkStore(context, namespace, resourceId)
            replacement.bindPdf("edition-b")
            assertEquals(ReaderBookmarkSnapshot(), replacement.load())
        } finally {
            coordinator.release()
            AndroidReaderBookmarkStore.clearNamespace(context, namespace)
        }
    }

    @Test
    fun pendingLastDeletionSurvivesReloadUntilItIsConfirmed() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val namespace = ReaderSyncNamespace("bookmark-test-${UUID.randomUUID()}", "user", 0)
        val resourceId = "comic-${UUID.randomUUID()}"
        fun store() = AndroidReaderBookmarkStore(context, namespace, resourceId)
        try {
            val deleted = ReaderBookmarkSnapshot(pendingIds = listOf("comic:position:pages/17:17"))
            assertTrue(store().save(deleted))
            assertEquals(deleted, store().load())
            val legacy = ReaderBookmarkSnapshot(pendingIds = null)
            assertTrue(store().save(legacy))
            assertEquals(legacy, store().load())
            assertTrue(store().save(ReaderBookmarkSnapshot()))
            assertEquals(ReaderBookmarkSnapshot(), store().load())
        } finally {
            AndroidReaderBookmarkStore.clearNamespace(context, namespace)
        }
    }

    @Test
    fun persistsReloadsNavigatesAndDeletesAComicPosition() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val namespace = ReaderSyncNamespace(
            serverIdentity = "bookmark-test-${UUID.randomUUID()}",
            userId = "instrumented-user",
            authorizationVersion = 0,
        )
        val resourceId = "comic-${UUID.randomUUID()}"
        val store = AndroidReaderBookmarkStore(context, namespace, resourceId)
        try {
            val position = comicPosition()
            var navigated: ReaderPositionReport? = null
            val first = AndroidReaderBookmarkCoordinator(
                bookmarkStore = store,
                bookmarkSyncPort = null,
                bookmarkSyncTarget = null,
                currentPosition = { position },
                bookmarkLabel = { "第 2 页" },
                bookmarkId = { "comic:position:pages/2.jpg:1" },
                navigateToPosition = {
                    navigated = it
                    true
                },
            )

            first.load()
            val change = first.toggleCurrentBookmark()
            assertNotNull(change)
            assertTrue(change!!.added)
            assertEquals(1, first.bookmarks.value.size)
            assertEquals(1, store.load().bookmarks.size)
            assertEquals(emptyList<String>(), store.load().pendingIds)

            val reloaded = AndroidReaderBookmarkCoordinator(
                bookmarkStore = store,
                bookmarkSyncPort = null,
                bookmarkSyncTarget = null,
                currentPosition = { position },
                bookmarkLabel = { "第 2 页" },
                bookmarkId = { "comic:position:pages/2.jpg:1" },
                navigateToPosition = {
                    navigated = it
                    true
                },
            )
            reloaded.load()
            assertEquals(listOf(change.bookmarkId), reloaded.bookmarks.value.map { it.id })
            assertTrue(reloaded.goToBookmark(change.bookmarkId))
            assertEquals(position, navigated)

            reloaded.removeBookmark(change.bookmarkId)
            assertTrue(reloaded.bookmarks.value.isEmpty())
            assertTrue(store.load().bookmarks.isEmpty())
        } finally {
            AndroidReaderBookmarkStore.clearNamespace(context, namespace)
        }
    }

    @Test
    fun persistsReloadsNavigatesAndDeletesAPdfPosition() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val namespace = ReaderSyncNamespace(
            serverIdentity = "bookmark-test-${UUID.randomUUID()}",
            userId = "instrumented-user",
            authorizationVersion = 0,
        )
        val resourceId = "pdf-${UUID.randomUUID()}"
        val store = AndroidReaderBookmarkStore(context, namespace, resourceId)
        try {
            val position = pdfPosition()
            var navigated: ReaderPositionReport? = null
            val coordinator = AndroidReaderBookmarkCoordinator(
                bookmarkStore = store,
                bookmarkSyncPort = null,
                bookmarkSyncTarget = null,
                currentPosition = { position },
                bookmarkLabel = { "第 3 页" },
                bookmarkId = { "pdf:position:2" },
                navigateToPosition = {
                    navigated = it
                    true
                },
            )

            coordinator.load()
            val change = coordinator.toggleCurrentBookmark()
            assertNotNull(change)
            assertTrue(change!!.added)
            assertEquals(1, coordinator.bookmarks.value.size)

            val reloaded = AndroidReaderBookmarkCoordinator(
                bookmarkStore = store,
                bookmarkSyncPort = null,
                bookmarkSyncTarget = null,
                currentPosition = { position },
                bookmarkLabel = { "第 3 页" },
                bookmarkId = { "pdf:position:2" },
                navigateToPosition = {
                    navigated = it
                    true
                },
            )
            reloaded.load()
            assertEquals(listOf(change.bookmarkId), reloaded.bookmarks.value.map { it.id })
            assertTrue(reloaded.goToBookmark(change.bookmarkId))
            assertEquals(position, navigated)

            reloaded.removeBookmark(change.bookmarkId)
            assertTrue(reloaded.bookmarks.value.isEmpty())
            assertTrue(store.load().bookmarks.isEmpty())
        } finally {
            AndroidReaderBookmarkStore.clearNamespace(context, namespace)
        }
    }

    private fun comicPosition(): ReaderPositionReport = ReaderPositionReport(
        locator = ReaderOpaqueLocator.parse(
            """{"href":"pages/2.jpg","type":"image/jpeg","locations":{"position":2,"progression":0}}""",
        ),
        presentation = ReaderPositionPresentation(
            displayPercent = 50.0,
            totalProgression = 0.5,
            currentHref = "pages/2.jpg",
            chapter = null,
            page = ReaderPagePresentation(number = 2, total = 4),
            playback = null,
        ),
    )

    private fun pdfPosition(): ReaderPositionReport = ReaderPositionReport(
        locator = ReaderOpaqueLocator.parse(
            """{"href":"publication.pdf","type":"application/pdf","locations":{"position":3,"progression":0.4}}""",
        ),
        presentation = ReaderPositionPresentation(
            displayPercent = 40.0,
            totalProgression = 0.4,
            currentHref = "publication.pdf",
            chapter = null,
            page = ReaderPagePresentation(number = 3, total = 6),
            playback = null,
        ),
    )
}
