package com.ermao.library.shared.modules.reader

import com.ermao.library.shared.modules.downloads.CompletedDownloadArtifact
import com.ermao.library.shared.modules.downloads.DownloadDescriptor
import com.ermao.library.shared.modules.downloads.DownloadIdentity
import com.ermao.library.shared.modules.downloads.DownloadNamespace
import com.ermao.library.shared.modules.downloads.DownloadReaderType
import com.ermao.library.shared.modules.downloads.DownloadSource
import com.ermao.library.shared.modules.offline.LocalPositionBaseline
import com.ermao.library.shared.modules.reader.application.POSITION_CHANGED
import com.ermao.library.shared.modules.reader.application.ReaderPositionPushResult
import com.ermao.library.shared.modules.reader.application.ReaderPositionQueryResult
import com.ermao.library.shared.modules.reader.application.ReaderPositionServerPort
import com.ermao.library.shared.modules.reader.application.ReaderPositionSyncCoordinator
import com.ermao.library.shared.modules.reader.application.ReaderPositionSyncStateStore
import com.ermao.library.shared.modules.reader.application.ReaderPositionWriteResponse
import com.ermao.library.shared.modules.reader.application.ReaderPositionUpload
import com.ermao.library.shared.modules.reader.infrastructure.ReaderPositionSyncStateJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ReaderPositionSyncTest {
    @Test
    fun downloadedPositionBridgesOnlyTheGapBetweenAcknowledgementAndCatalogRefresh() {
        val receipt = ReaderPositionPresentationSnapshot(
            "book", "resource", 1000L, report().presentation, confirmedRevision = 5L,
        )
        assertTrue(LocalPositionBaseline("book", 4L).accepts(receipt))
        assertTrue(!LocalPositionBaseline("book", 5L).accepts(receipt))
        assertTrue(!LocalPositionBaseline("book", 6L).accepts(receipt))
        assertTrue(!LocalPositionBaseline("other-book", 4L).accepts(receipt))
        assertTrue(!LocalPositionBaseline("book", 4L).accepts(receipt.copy(confirmedRevision = null)))
        assertTrue(LocalPositionBaseline("book", null).accepts(receipt.copy(confirmedRevision = 0L)))
    }

    @Test
    fun comicVolumeLookaheadUsesOnlyAuthorizedNeighborsAndDoesNotWriteProgress() = runBlocking {
        val namespace = DownloadNamespace("server", "user", 1)
        fun copy(id: String, order: Int, owner: DownloadNamespace = namespace) = CompletedDownloadArtifact(
            DownloadDescriptor(
                identity = DownloadIdentity(owner, "book-1", id, "asset-$id"), bookTitle = "Book", bookAuthor = null,
                coverApiPath = null, resourceTitle = id, format = "cbz", readerType = DownloadReaderType.Comic,
                source = DownloadSource("/api/assets/asset-$id", "application/zip", 10), resourceSortOrder = order,
            ),
            "managed/$id", 10, 42,
        )
        val artifacts = listOf(
            copy("resource-1", 3), copy("other-user", 2, namespace.copy(userId = "bob")),
            copy("current", 1), copy("previous", 0),
        )
        val current = ReaderBootstrapResource("current", "Volume 1", "book-1", ReaderSourceFormat.Cbz)
        val next = current.copy(resourceId = "resource-1", sortOrder = 3, progress = 50.0, displayTitle = "Volume 2")
        val listed = listOf(
            next, current, current.copy(resourceId = "other-book", bookId = "book-2", sortOrder = 1),
            current.copy(resourceId = "other-format", sourceFormat = ReaderSourceFormat.Epub, sortOrder = 2),
        )
        val numbered = listOf(
            current.copy(resourceIndex = 1.0),
            next.copy(resourceId = "duplicate", sortOrder = 1, resourceIndex = 1.0),
            next.copy(resourceId = "finished", sortOrder = 2, resourceIndex = 2.0, resourceCompleted = true),
            next.copy(resourceIndex = 3.0),
            next.copy(resourceId = "another", sortOrder = 4, resourceIndex = 3.0),
            next.copy(resourceId = "special", sortOrder = 5),
            next.copy(resourceId = "afterword", sortOrder = 6),
        )
        val order = ComicVolumeNavigation(namespace, "book-1", "current", numbered, artifacts)
        val filtered = order.filtered(skipRead = true, skipDuplicates = true)
        assertEquals("duplicate", order.next?.resourceId)
        assertEquals(null, order.coverCandidate(0, 3))
        assertEquals("duplicate", order.coverCandidate(1, 3)?.resourceId)
        assertEquals(null, filtered.coverCandidate(1, 3))
        assertEquals("resource-1", filtered.next?.resourceId)
        assertEquals(listOf("special", "afterword"), filtered.downloadable.map { it.resourceId })
        assertEquals("duplicate", filtered.filtered(false, false).next?.resourceId)
        val baseOffline = ComicVolumeNavigation(namespace, "book-1", "current", null, artifacts)
        val gap = baseOffline.withOfflineOrder(order.snapshot())
        assertEquals(order.ordered.map { it.resourceId }, gap.ordered.map { it.resourceId })
        assertEquals(null, gap.next)
        assertEquals(null, ComicVolumeNavigation(namespace, "book-1", "resource-1", null, artifacts)
            .withOfflineOrder(order.snapshot()).previous)
        val adjacentCopies = artifacts + copy("duplicate", 20)
        assertEquals("duplicate", ComicVolumeNavigation(namespace, "book-1", "current", null, adjacentCopies)
            .withOfflineOrder(order.snapshot()).next?.resourceId)
        assertEquals(baseOffline, baseOffline.withOfflineOrder("invalid"))
        assertEquals(baseOffline, baseOffline.withOfflineOrder(
            ComicVolumeNavigation(namespace.copy(userId = "bob"), "book-1", "current", numbered, artifacts).snapshot(),
        ))
        val online = ComicVolumeNavigation(namespace, "book-1", "current", listed, artifacts)
        assertEquals("Volume 2", online.next?.title)
        assertEquals(true, online.next?.downloaded)
        assertEquals(null, online.pendingProgressIdentity("android-client"))
        val state = FakeStore().apply { value = local(1234) }
        val offline = ComicVolumeNavigation(namespace, "book-1", "current", null, artifacts)
        assertEquals(null, offline.pendingProgressIdentity("android-client"))
        assertTrue(offline.downloadable.isEmpty())
        val pending = ReaderProgressMutationV5(
            "resource-1", "android-client", "0b65b4fd-29d3-4a33-8c61-3a286a31d81f", 1234, report(),
        )
        state.commitPositionAndPending(local(1234), pending)
        val refreshed = online.filtered(skipRead = true, skipDuplicates = false)
        refreshed.readAdjacentProgress(state)
        assertEquals(25, refreshed.next?.percent)
        assertEquals(null, refreshed.pendingProgressIdentity("android-client"))
        assertEquals(pending, state.state.pending)
        assertEquals(local(1234), state.value)

        val done = report().let { it.copy(presentation = it.presentation.copy(displayPercent = 100.0, totalProgression = 1.0)) }
        state.commitPositionAndPending(local(1235).copy(position = done), pending.copy(position = done))
        filtered.readAdjacentProgress(state)
        assertEquals("special", filtered.next?.resourceId)
        assertEquals("special", filtered.pendingProgressIdentity("android-client")?.resourceId)
        filtered.readAdjacentProgress(FakeStore())
        assertEquals(null, filtered.pendingProgressIdentity("android-client"))
        val localOnly = offline.filtered(skipRead = true, skipDuplicates = false)
        localOnly.readAdjacentProgress(state)
        assertTrue(localOnly.downloadable.isEmpty())
        assertEquals(null, localOnly.pendingProgressIdentity("android-client"))
        assertEquals(null, ComicVolumeNavigation(namespace, "book-1", "current", emptyList(), artifacts).next)
        val last = ComicVolumeNavigation(namespace, "book-1", "resource-1", listed, artifacts)
        assertEquals(null, last.next)
        val unread = ComicVolumeNavigation(namespace, "book-1", "current", listOf(current, next.copy(progress = 0.0)), emptyList())
        assertEquals(false, unread.next?.hasProgress)
        assertEquals(false, unread.next?.downloaded)
    }

    @Test
    fun remembersTheOriginalRestoredReportWithoutUploadingOrOverwritingNewerWork() = runBlocking {
        val store = FakeStore()
        val coordinator = ReaderPositionSyncCoordinator(store, object : ReaderPositionServerPort {
            override suspend fun push(upload: ReaderPositionUpload): ReaderPositionPushResult =
                error("Restoring an existing position must not upload a mutation")

            override suspend fun load(target: ReaderProgressSyncTarget, etag: String?): ReaderPositionQueryResult =
                error("The snapshot has already been loaded")
        }, this)
        val original = snapshot("58a3ac3c-52d0-41ed-9c85-0524b532f25b", revision = 3)
        coordinator.rememberRestoredPosition(original, "android-client")
        assertEquals(local(original.capturedAtEpochMillis), store.value)
        assertEquals(ReaderPositionDurableState(confirmedRevision = 3, confirmedMutationId = original.mutationId), store.state)

        coordinator.rememberRestoredPosition(original.copy(revision = 2, capturedAtEpochMillis = 0), "android-client")
        assertEquals(local(original.capturedAtEpochMillis), store.value)
        val pending = ReaderProgressMutationV5(
            "resource-1", "android-client", "f4743f84-16dc-4202-ab50-729e4d036d16", 2_000, report(),
        )
        store.commitPositionAndPending(local(2_000), pending)
        coordinator.rememberRestoredPosition(original.copy(revision = 4), "android-client")
        assertEquals(local(2_000), store.value)
        assertEquals(pending, store.state.pending)
    }

    @Test
    fun durableStateCodecKeepsPendingMutation() {
        val mutation = ReaderProgressMutationV5(
            resourceId = "resource-1",
            clientId = "android-client",
            mutationId = "58a3ac3c-52d0-41ed-9c85-0524b532f25b",
            capturedAtEpochMillis = 1_000,
            position = report(),
        )
        val state = ReaderPositionDurableState(pending = mutation)
        assertNotNull(state.pending)
        val encoded = ReaderPositionSyncStateJson().encode(state)
        assertTrue(encoded.contains("\"pending\":{"))
        assertEquals(mutation.mutationId, ReaderPositionSyncStateJson().decode(encoded).pending?.mutationId)
    }

    @Test
    fun malformedAcceptedMutationDoesNotClearTheExactPendingBody() = runBlocking {
        val store = FakeStore()
        val expectedMutationId = "58a3ac3c-52d0-41ed-9c85-0524b532f25b"
        val coordinator = ReaderPositionSyncCoordinator(
            stateStore = store,
            server = object : ReaderPositionServerPort {
                override suspend fun push(upload: ReaderPositionUpload): ReaderPositionPushResult =
                    ReaderPositionPushResult.Accepted(
                        ReaderPositionWriteResponse(
                            acceptedMutationId = "f4743f84-16dc-4202-ab50-729e4d036d16",
                            acceptedRevision = 2,
                            currentSnapshot = snapshot(upload.mutation.mutationId),
                        ),
                    )

                override suspend fun load(
                    target: ReaderProgressSyncTarget,
                    etag: String?,
                ): ReaderPositionQueryResult = ReaderPositionQueryResult.Current(null, null)
            },
            scope = CoroutineScope(coroutineContext),
            createMutationId = { expectedMutationId },
        )

        coordinator.saveLocalAndSubmit(target(), local(1_000))
        coordinator.awaitIdle()

        assertEquals(expectedMutationId, store.state.pending?.mutationId)
        assertEquals("INVALID_PROGRESS_RESPONSE", store.state.terminalFailureCode)
        assertNotNull(store.state.pending)
        Unit
    }

    @Test
    fun responseMayCarryASeparateCurrentSnapshotRevision() {
        val report = report()
        val response = ReaderPositionWriteResponse(
            acceptedMutationId = "58a3ac3c-52d0-41ed-9c85-0524b532f25b",
            acceptedRevision = 4,
            currentSnapshot = snapshot(
                mutationId = "f4743f84-16dc-4202-ab50-729e4d036d16",
                revision = 9,
            ),
        )
        assertEquals(4, response.acceptedRevision)
        assertEquals(9, response.currentSnapshot.revision)
        assertEquals(report, response.currentSnapshot.position)
    }

    private fun target() = ReaderProgressSyncTarget(
        namespace = ReaderSyncNamespace("server", "user", 1),
        bookId = "book-1",
        resourceId = "resource-1",
        sourceFormat = ReaderFormat.Epub,
    )

    private fun local(timestamp: Long) = ReaderPositionLocalState(
        resourceId = "resource-1",
        clientId = "android-client",
        capturedAtEpochMillis = timestamp,
        position = report(),
    )

    private fun report() = ReaderPositionReport(
        locator = ReaderOpaqueLocator.parse(
            "{\"href\":\"chapter.xhtml\",\"locations\":{\"progression\":0.25},\"text\":{}}",
        ),
        presentation = ReaderPositionPresentation(
            displayPercent = 25.0,
            totalProgression = 0.25,
            currentHref = "chapter.xhtml",
            chapter = null,
            page = null,
            playback = null,
        ),
    )

    private fun snapshot(
        mutationId: String,
        revision: Long = 1,
    ) = ReaderProgressSnapshotV5(
        resourceId = "resource-1",
        clientId = "ios-client",
        revision = revision,
        mutationId = mutationId,
        capturedAtEpochMillis = 1_000,
        receivedAtEpochMillis = 2_000,
        position = report(),
    )

    @Test
    fun changedDeviceKeepsBothPositionsAndOnlyAppliesChoiceToTheSeenMutation() = runBlocking {
        val store = FakeStore()
        val old = snapshot("11111111-1111-4111-8111-111111111111", revision = 7)
        val remote = snapshot("22222222-2222-4222-8222-222222222222", revision = 8)
        val sent = mutableListOf<ReaderPositionUpload>()
        val coordinator = ReaderPositionSyncCoordinator(store, object : ReaderPositionServerPort {
            override suspend fun push(upload: ReaderPositionUpload): ReaderPositionPushResult {
                sent.add(upload)
                return if (upload.expectedRevision != 8L) ReaderPositionPushResult.Rejected(POSITION_CHANGED)
                else ReaderPositionPushResult.Accepted(
                    ReaderPositionWriteResponse(
                        upload.mutation.mutationId, 9, remote.copy(
                            clientId = upload.mutation.clientId, mutationId = upload.mutation.mutationId, revision = 9,
                        ),
                    ),
                )
            }
            override suspend fun load(target: ReaderProgressSyncTarget, etag: String?) =
                ReaderPositionQueryResult.Current(remote, null)
        }, CoroutineScope(coroutineContext))
        coordinator.rememberRestoredPosition(old, "android-client")
        coordinator.saveLocalAndSubmit(target(), local(1234))
        coordinator.awaitIdle()
        assertEquals(7L, sent.single().expectedRevision)
        assertEquals(POSITION_CHANGED, store.state.terminalFailureCode)
        assertEquals(remote, coordinator.remotePositionNotice()?.snapshot)
        val initial = requireNotNull(store.state.pending)
        coordinator.saveLocalAndSubmit(target(), local(1600))
        coordinator.awaitIdle()
        assertEquals(1, sent.size)
        assertEquals(null, ReaderPositionChoice(initial.mutationId, remote, false).replacement(store.state))
        val next = requireNotNull(store.state.pending)
        val chooseServer = ReaderPositionChoice(next.mutationId, remote, false)
        assertEquals(ReaderPositionDurableState(8, confirmedMutationId = remote.mutationId), chooseServer.replacement(store.state))
        assertEquals(remote.position, chooseServer.position("android-client")?.position)
        store.state = requireNotNull(ReaderPositionChoice(next.mutationId, remote, true).replacement(store.state))
        coordinator.retryPending(target())
        coordinator.awaitIdle()
        assertEquals(8L, sent.last().expectedRevision)
        assertEquals(remote.mutationId, sent.last().expectedMutationId)
        assertEquals(next, sent.last().mutation)
        assertEquals(ReaderPositionDurableState(9, confirmedMutationId = sent.last().mutation.mutationId), store.state)
    }

    @Test
    fun concurrentForegroundAndReaderDeliverOnceAndRebaseOnlySameDevice() = runBlocking {
        val store = FakeStore()
        val sent = mutableListOf<ReaderPositionUpload>()
        val previous = snapshot("11111111-1111-4111-8111-111111111111", revision = 3).copy(clientId = "android-client")
        val server = object : ReaderPositionServerPort {
            override suspend fun push(upload: ReaderPositionUpload): ReaderPositionPushResult {
                sent.add(upload)
                kotlinx.coroutines.yield()
                return if (upload.expectedRevision != 3L) ReaderPositionPushResult.Rejected(POSITION_CHANGED)
                else ReaderPositionPushResult.Accepted(
                    ReaderPositionWriteResponse(
                        upload.mutation.mutationId, 4, previous.copy(mutationId = upload.mutation.mutationId, revision = 4),
                    ),
                )
            }
            override suspend fun load(target: ReaderProgressSyncTarget, etag: String?) =
                ReaderPositionQueryResult.Current(previous, null)
        }
        val a = ReaderPositionSyncCoordinator(store, server, this)
        val b = ReaderPositionSyncCoordinator(store, server, this)
        a.saveLocalAndSubmit(target(), local(1234))
        b.retryPending(target())
        a.awaitIdle()
        b.awaitIdle()
        assertEquals(listOf<Long?>(0, 3), sent.map { it.expectedRevision })
        assertEquals(1, sent.map { it.mutation }.distinct().size)
        assertEquals(ReaderPositionDurableState(4, confirmedMutationId = sent.last().mutation.mutationId), store.state)
    }

    @Test
    fun backgroundPositionOnlyReplacesTheObservedCleanSlotAndKeepsExistingDocumentsReadable() {
        val codec = ReaderPositionSyncStateJson()
        val observed = ReaderPositionDurableState(confirmedRevision = 1)
        val old = codec.encode(observed)
        assertTrue("confirmedMutationId" !in old)
        assertEquals(observed, codec.decode(old))
        val remote = snapshot("11111111-1111-4111-8111-111111111111", revision = 1)
        val cache = ReaderPositionChoice(observed, remote)
        val newer = requireNotNull(cache.replacement(observed))
        assertEquals(remote.mutationId, newer.confirmedMutationId)
        assertEquals(newer, codec.decode(codec.encode(newer)))
        assertEquals(null, cache.replacement(newer))
        val edit = local(1200).toMutation("22222222-2222-4222-8222-222222222222")
        assertEquals(null, cache.replacement(observed.replacing(edit)))
        assertEquals(ReaderPositionDurableState(), ReaderPositionChoice(newer, null).replacement(newer))
    }

    @Test
    fun replayOfAnEarlierReceiptDoesNotConfirmTheNewerRemotePosition() {
        val pending = local(1500).toMutation("11111111-1111-4111-8111-111111111111")
        val server = snapshot("22222222-2222-4222-8222-222222222222", revision = 5)
        val receipt = ReaderPositionWriteResponse(pending.mutationId, 2, server)
        val state = ReaderPositionDurableState(1, pending)
        assertEquals(ReaderPositionDurableState(2, confirmedMutationId = pending.mutationId), state.acknowledged(pending.mutationId, receipt))
        assertEquals(state, state.acknowledged(server.mutationId, receipt))
    }

    private class FakeStore : ReaderPositionSyncStateStore {
        var value: ReaderPositionLocalState? = null
        var state = ReaderPositionDurableState()

        override suspend fun loadPosition(resourceId: String) = value
        override suspend fun savePosition(position: ReaderPositionLocalState) { value = position }
        override suspend fun deletePosition(resourceId: String) {
            value = null
            state = ReaderPositionDurableState()
        }
        override suspend fun loadPositionSyncState() = state
        override suspend fun commitPositionAndPending(
            position: ReaderPositionLocalState,
            pending: ReaderProgressMutationV5,
        ) {
            value = position
            state = state.replacing(pending)
        }
        override suspend fun acknowledgePosition(
            mutationId: String,
            response: ReaderPositionWriteResponse,
        ) {
            state = state.acknowledged(mutationId, response)
        }
        override suspend fun acceptRemotePosition(
            position: ReaderPositionLocalState,
            snapshot: ReaderProgressSnapshotV5,
        ) {
            value = position
            state = ReaderPositionDurableState(confirmedRevision = snapshot.revision, confirmedMutationId = snapshot.mutationId)
        }
        override suspend fun recordPositionTerminalFailure(mutationId: String, failureCode: String) {
            if (state.pending?.mutationId == mutationId) state = state.copy(terminalFailureCode = failureCode)
        }
    }
}
