package com.ermao.library.shared.modules.downloads.application

import com.ermao.library.shared.modules.downloads.DownloadBatch
import com.ermao.library.shared.modules.downloads.DownloadDevice
import com.ermao.library.shared.modules.downloads.DownloadRules
import com.ermao.library.shared.modules.downloads.domain.DownloadTaskEvent
import com.ermao.library.shared.modules.downloads.domain.transition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import com.ermao.library.shared.modules.downloads.domain.DownloadDescriptor
import com.ermao.library.shared.modules.downloads.domain.DownloadIdentity
import com.ermao.library.shared.modules.downloads.domain.DownloadNamespace
import com.ermao.library.shared.modules.downloads.domain.DownloadReaderType
import com.ermao.library.shared.modules.downloads.domain.DownloadSource
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlin.test.assertFailsWith
import com.ermao.library.shared.modules.downloads.domain.DownloadTaskStatus
import com.ermao.library.shared.modules.downloads.infrastructure.DownloadCatalogCodec
import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class DownloadResourceRuntimeTest {
    @Test
    fun readerExpectationRejectsChangedAssetBeforeTaskOrTransfer() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val changed = descriptor.copy(source = descriptor.source.copy(totalBytes = 20))
        val gateway = SuccessfulGateway(changed)
        val result = DownloadResourceRuntime(catalog, gateway, { 42 }).download(
            context, "resource", "task", NoopSink, expectedDescriptor = descriptor,
        )
        assertEquals("ASSET_VERSION_CHANGED", assertIs<DownloadResourceResult.Failure>(result).error.code)
        assertEquals(0, gateway.requests.size)
        assertEquals(0, catalog.listTasks(namespace).size)
    }
    @Test
    fun emitsResourceProgressAndCompletionOnlyAfterCompletedArtifactIsPersisted() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val observations = mutableListOf<DownloadResourceObservation>()
        val runtime = DownloadResourceRuntime(catalog, SuccessfulGateway(descriptor), nowEpochMillis = { 42 })

        val result = runtime.download(
            context = context,
            resourceId = "resource",
            taskId = "task",
            sink = NoopSink,
            observer = DownloadResourceObserver(observations::add),
        )

        val ready = assertIs<DownloadResourceResult.Completed>(result)
        assertEquals("resource", ready.artifact.descriptor.identity.resourceId)
        assertEquals("asset", ready.artifact.descriptor.identity.assetId)
        assertEquals(
            listOf(
                DownloadResourceObservationKind.Preparing,
                DownloadResourceObservationKind.TaskCreated,
                DownloadResourceObservationKind.Downloading,
                DownloadResourceObservationKind.Progress,
                DownloadResourceObservationKind.Progress,
                DownloadResourceObservationKind.Completed,
            ),
            observations.map(DownloadResourceObservation::kind),
        )
        assertEquals(listOf(4L, 10L), observations.filter { it.kind == DownloadResourceObservationKind.Progress }.map { it.transferredBytes })
        assertEquals(ready.artifact, catalog.listArtifacts(namespace).single())
    }

    @Test
    fun concurrentRequestsReuseOneTaskAndTransfer() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = SuccessfulGateway(descriptor)
        val runtime = DownloadResourceRuntime(catalog, gateway, { 42 })
        val results = (0..4).map { index -> async { runtime.download(context, "resource", "task-$index", NoopSink) } }.awaitAll()
        results.forEach { assertIs<DownloadResourceResult.Completed>(it) }
        assertEquals(1, gateway.requests.size)
        assertEquals(1, catalog.listTasks(namespace).size)
        assertEquals(1, catalog.listArtifacts(namespace).size)
    }

    @Test
    fun nativeCancellationPersistsPauseAndResumeUsesSameTaskAndOffset() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = SuccessfulGateway(descriptor)
        val runtime = DownloadResourceRuntime(catalog, gateway, { 42 })
        val cancellation = DownloadCancellation()
        assertFailsWith<CancellationException> {
            runtime.download(context, "resource", "task", NoopSink,
                observer = DownloadResourceObserver { if (it.transferredBytes == 4L) cancellation.cancel() },
                cancellation = cancellation)
        }
        val paused = catalog.listTasks(namespace).single()
        assertEquals(DownloadTaskStatus.Paused, paused.status)
        assertEquals(4, paused.transferredBytes)
        assertEquals(0, catalog.listArtifacts(namespace).size)
        assertIs<DownloadResourceResult.Completed>(runtime.download(context, "resource", "duplicate", NoopSink))
        assertEquals(listOf("task", "task"), gateway.requests.map { it.taskId })
        assertEquals(listOf(0L, 4L), gateway.requests.map { it.resumeFromBytes })
    }

    @Test
    fun resumedTwoGiBDownloadKeepsLongCountersThroughCompletionAndPersistence() = runBlocking {
        val total = 2L * 1024 * 1024 * 1024
        val large = descriptor.copy(source = descriptor.source.copy(totalBytes = total))
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = SuccessfulGateway(large)
        val observations = mutableListOf<DownloadResourceObservation>()
        val sink = object : DownloadByteSink {
            override suspend fun inspect(request: DownloadSinkRequest) = DownloadStoredBytes(total - 1)
            override suspend fun begin(request: DownloadSinkRequest): DownloadByteSinkSession = error("Unused by fake gateway")
        }
        val result = DownloadResourceRuntime(catalog, gateway, { 42 }).download(
            context, "resource", "large", sink, observer = DownloadResourceObserver(observations::add),
        )
        assertEquals(total - 1, gateway.requests.single().resumeFromBytes)
        assertEquals(total, assertIs<DownloadResourceResult.Completed>(result).artifact.verifiedBytes)
        assertEquals(listOf(total - 1, total), observations
            .filter { it.kind == DownloadResourceObservationKind.Progress }.map { it.transferredBytes })
        val completed = catalog.listTasks(namespace).single()
        assertEquals(total, DownloadCatalogCodec.decode(DownloadCatalogCodec.encode(completed)).transferredBytes)
    }

    @Test
    fun failedTransferRetriesFromZeroAndReusesTask() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = SuccessfulGateway(descriptor, failuresRemaining = 1)
        val runtime = DownloadResourceRuntime(catalog, gateway, { 42 })
        assertIs<DownloadResourceResult.Failure>(runtime.download(context, "resource", "task", NoopSink))
        assertEquals(DownloadTaskStatus.FailedRetryable, catalog.listTasks(namespace).single().status)
        assertEquals(0, catalog.listArtifacts(namespace).size)
        assertIs<DownloadResourceResult.Completed>(runtime.download(context, "resource", "retry", NoopSink))
        assertEquals(listOf(0L, 0L), gateway.requests.map { it.resumeFromBytes })
        assertEquals(1, catalog.listTasks(namespace).size)
    }

    @Test
    fun persistedTaskCodecKeepsIdentityProgressAndRejectsInvalidBody(): Unit = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val runtime = DownloadResourceRuntime(catalog, SuccessfulGateway(descriptor), { 42 })
        runtime.download(context, "resource", "task", NoopSink)
        val completed = catalog.listTasks(namespace).single()
        val encoded = DownloadCatalogCodec.encode(completed)
        assertEquals(completed, DownloadCatalogCodec.decode(encoded))
        assertFailsWith<IllegalArgumentException> { DownloadCatalogCodec.decode(encoded.replace("\"transferredBytes\":10", "\"transferredBytes\":11")) }
        assertFailsWith<IllegalArgumentException> { DownloadCatalogCodec.decode("{}") }
    }

    @Test
    fun reconcilesDurablePartialAfterProcessDeathInsteadOfTrustingProgressRecord() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        catalog.saveTask(com.ermao.library.shared.modules.downloads.domain.DownloadTask(
            "original-task", descriptor, DownloadTaskStatus.Downloading, 3,
        ))
        val gateway = SuccessfulGateway(descriptor)
        val runtime = DownloadResourceRuntime(catalog, gateway, { 42 })
        runtime.recoverInterrupted(namespace)
        val sink = object : DownloadByteSink {
            override suspend fun inspect(request: DownloadSinkRequest) = DownloadStoredBytes(6)
            override suspend fun begin(request: DownloadSinkRequest): DownloadByteSinkSession = error("Unused")
        }
        assertIs<DownloadResourceResult.Completed>(runtime.download(context, "resource", "new-task", sink))
        assertEquals("original-task", gateway.requests.single().taskId)
        assertEquals(6, gateway.requests.single().resumeFromBytes)
    }

    @Test
    fun registersAtomicallyPublishedFileAfterInterruptedCatalogCommitWithoutTransfer() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = SuccessfulGateway(descriptor)
        val sink = object : DownloadByteSink {
            override suspend fun inspect(request: DownloadSinkRequest) = DownloadStoredBytes(0, "published/file")
            override suspend fun begin(request: DownloadSinkRequest): DownloadByteSinkSession = error("Published file must not be rewritten")
        }
        val result = DownloadResourceRuntime(catalog, gateway, { 42 }).download(context, "resource", "task", sink)
        assertEquals("published/file", assertIs<DownloadResourceResult.Completed>(result).artifact.localReference)
        assertEquals(0, gateway.requests.size)
        assertEquals(DownloadTaskStatus.Completed, catalog.listTasks(namespace).single().status)
        assertEquals(1, catalog.listArtifacts(namespace).size)
    }

    @Test
    fun titleChangesReuseCompletedTaskButSourceVersionReplacesStaleTask() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val original = descriptor.copy(source = descriptor.source.copy(sourceModifiedAtMillis = 100))
        val first = SuccessfulGateway(original)
        DownloadResourceRuntime(catalog, first, { 42 }).download(context, "resource", "first", NoopSink)
        val renamed = SuccessfulGateway(original.copy(bookTitle = "New title"))
        DownloadResourceRuntime(catalog, renamed, { 42 }).download(context, "resource", "renamed", NoopSink)
        assertEquals(0, renamed.requests.size)
        val revised = SuccessfulGateway(original.copy(source = original.source.copy(sourceModifiedAtMillis = 101)))
        DownloadResourceRuntime(catalog, revised, { 42 }).download(context, "resource", "revised", NoopSink)
        assertEquals(1, revised.requests.size)
        assertEquals(1, catalog.listTasks(namespace).size)
        assertEquals(101, catalog.listTasks(namespace).single().descriptor.source.sourceModifiedAtMillis)
    }

    @Test
    fun terminalOrMissingFileRecordIsDiscardedAndRebuilt() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        catalog.saveTask(com.ermao.library.shared.modules.downloads.domain.DownloadTask(
            id = "broken",
            descriptor = descriptor,
            status = DownloadTaskStatus.FailedTerminal,
            failureCode = "DOWNLOAD_LOCAL_FILE_INVALID",
        ))
        val discarded = mutableListOf<String>()
        val sink = object : DownloadByteSink {
            override suspend fun discard(request: DownloadSinkRequest) {
                discarded += request.taskId
            }
            override suspend fun begin(request: DownloadSinkRequest): DownloadByteSinkSession = error("Unused")
        }
        val gateway = SuccessfulGateway(descriptor)

        assertIs<DownloadResourceResult.Completed>(
            DownloadResourceRuntime(catalog, gateway, { 42 }).ensure(context, "resource", "rebuilt", sink),
        )

        assertEquals(listOf("broken"), discarded)
        assertEquals("rebuilt", catalog.listTasks(namespace).single().id)
        assertEquals(1, gateway.requests.size)
    }

    @AfterTest
    fun resetNetwork() = DownloadRules.configure(wifiOnly = true, wifi = false, limitGB = 0)

    private class Device(var used: Long, val approved: Boolean = true) : DownloadDevice, DownloadByteSink {
        val prompts = mutableListOf<Long>()
        var measurements = 0
        override suspend fun confirmData(bytes: Long): Boolean = approved.also { prompts += bytes }
        override suspend fun downloadUsage(): Long = used.also { measurements++ }
        override suspend fun begin(request: DownloadSinkRequest): DownloadByteSinkSession = error("Fake gateway")
    }

    @Test
    fun readerOnlyTakesOverAnInactiveAutomaticHold() {
        for (reason in listOf(DownloadRules.WIFI, DownloadRules.LIMIT)) {
            assertEquals(true, DownloadRules.needsReaderTransfer(false, reason))
            assertEquals(false, DownloadRules.needsReaderTransfer(true, reason))
        }
        assertEquals(false, DownloadRules.needsReaderTransfer(false, null))
        assertEquals(false, DownloadRules.needsReaderTransfer(false, "INSUFFICIENT_SPACE"))
    }

    @Test
    fun wifiWaitSurvivesReloadAndUserPausePreventsAutomaticRestart() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = SuccessfulGateway(descriptor)
        val runtime = DownloadResourceRuntime(catalog, gateway)
        val device = Device(0)
        DownloadRules.configure(true, false, 1)
        assertIs<DownloadResourceResult.Held>(runtime.ensure(context, "resource", "task", device, batch = DownloadBatch(true)))
        val waiting = DownloadCatalogCodec.decode(DownloadCatalogCodec.encode(catalog.listTasks(namespace).single()))
        assertEquals(DownloadTaskStatus.WaitingForWifi, waiting.status)
        assertEquals(0, gateway.requests.size)
        assertEquals(0, device.prompts.size)
        DownloadRules.configure(true, true, 1)
        assertEquals(true, DownloadRules.shouldResume(waiting.failureCode))
        assertEquals(false, DownloadRules.shouldResume(waiting.transition(DownloadTaskEvent.Pause).failureCode))
    }

    private suspend fun waitingCatalog(): InMemoryDownloadCatalogRepository {
        val catalog = InMemoryDownloadCatalogRepository()
        DownloadRules.configure(true, false, 0)
        val runtime = DownloadResourceRuntime(catalog, SuccessfulGateway(descriptor))
        assertIs<DownloadResourceResult.Held>(runtime.ensure(context, "resource", "waiting", Device(0), batch = DownloadBatch(true)))
        DownloadRules.configure(true, true, 0)
        return catalog
    }

    @Test
    fun wifiResumeRetriesTransportFailureOnTheSameTask() = runBlocking {
        val catalog = waitingCatalog()
        val gateway = SuccessfulGateway(descriptor, failuresRemaining = 1)
        val runtime = DownloadResourceRuntime(catalog, gateway)
        val device = Device(0)
        assertIs<DownloadResourceResult.Completed>(runtime.ensure(context, "resource", "new", device, batch = DownloadBatch(true)))
        assertEquals(listOf(0L, 0L), gateway.requests.map { it.resumeFromBytes })
        assertEquals("waiting", catalog.listTasks(namespace).single().id)
        assertEquals(0, device.prompts.size)
    }

    @Test
    fun wifiResumeSharesBoundedRetriesWithBootstrap() = runBlocking {
        val catalog = waitingCatalog()
        val transfers = SuccessfulGateway(descriptor, failuresRemaining = 5)
        var loads = 0
        val gateway = object : DownloadsGateway by transfers {
            override suspend fun load(context: DownloadRequestContext, resourceId: String): DownloadBootstrapResult =
                if (++loads == 1) DownloadBootstrapResult.Failure(AppError(AppErrorKind.Timeout, "TIMEOUT"))
                else transfers.load(context, resourceId)
        }
        val runtime = DownloadResourceRuntime(catalog, gateway)
        assertIs<DownloadResourceResult.Failure>(runtime.ensure(context, "resource", "new", Device(0), batch = DownloadBatch(true)))
        assertEquals(2, loads)
        assertEquals(2, transfers.requests.size)
        assertEquals(DownloadTaskStatus.FailedRetryable, catalog.listTasks(namespace).single().status)
    }

    @Test
    fun wifiLossDuringBackoffReturnsToWaitingAndManualPauseStaysPaused() = runBlocking {
        for (manualPause in listOf(false, true)) {
            val catalog = waitingCatalog()
            val firstFailure = CompletableDeferred<Unit>()
            val transfers = SuccessfulGateway(descriptor, failuresRemaining = 1)
            val gateway = object : DownloadsGateway by transfers {
                override suspend fun transfer(context: DownloadRequestContext, request: DownloadTransferRequest,
                    sink: DownloadByteSink, progressObserver: DownloadProgressObserver?): DownloadTransferResult =
                    transfers.transfer(context, request, sink, progressObserver).also { firstFailure.complete(Unit) }
            }
            val runtime = DownloadResourceRuntime(catalog, gateway)
            val cancellation = DownloadCancellation()
            withTimeout(5000) {
                val job = async {
                    runtime.ensure(context, "resource", "new", Device(0), cancellation = cancellation, batch = DownloadBatch(true))
                }
                firstFailure.await()
                delay(50)
                if (manualPause) {
                    cancellation.cancel()
                    assertFailsWith<CancellationException> { job.await() }
                } else {
                    DownloadRules.configure(true, false, 0)
                    assertIs<DownloadResourceResult.Held>(job.await())
                }
            }
            DownloadRules.configure(true, true, 0)
            val task = catalog.listTasks(namespace).single()
            assertEquals(!manualPause, DownloadRules.shouldResume(task.failureCode))
            assertEquals(if (manualPause) DownloadTaskStatus.Paused else DownloadTaskStatus.WaitingForWifi, task.status)
            assertEquals(1, transfers.requests.size)
        }
    }

    @Test
    fun wifiResumeDoesNotRetryPermissionFailure() = runBlocking {
        val catalog = waitingCatalog()
        var loads = 0
        val gateway = object : DownloadsGateway by SuccessfulGateway(descriptor) {
            override suspend fun load(context: DownloadRequestContext, resourceId: String): DownloadBootstrapResult {
                loads++
                return DownloadBootstrapResult.Failure(AppError(AppErrorKind.Forbidden, "FORBIDDEN"))
            }
        }
        val runtime = DownloadResourceRuntime(catalog, gateway)
        assertIs<DownloadResourceResult.Failure>(runtime.ensure(context, "resource", "new", Device(0), batch = DownloadBatch(true)))
        assertEquals(1, loads)
        assertEquals("FORBIDDEN", catalog.listTasks(namespace).single().failureCode)
    }

    @Test
    fun wifiLossInterruptsStalledTransferAndKeepsResumeOffset() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = SuccessfulGateway(descriptor)
        val started = CompletableDeferred<Unit>()
        val stalled = object : DownloadsGateway by gateway {
            override suspend fun transfer(context: DownloadRequestContext, request: DownloadTransferRequest,
                sink: DownloadByteSink, progressObserver: DownloadProgressObserver?): DownloadTransferResult {
                progressObserver?.onProgress(4, 10)
                started.complete(Unit)
                awaitCancellation()
            }
        }
        val device = Device(0)
        DownloadRules.configure(true, true, 0)
        withTimeout(5000) {
            val task = async {
                DownloadResourceRuntime(catalog, stalled).ensure(context, "resource", "task", device, batch = DownloadBatch(true))
            }
            started.await()
            DownloadRules.configure(true, false, 0)
            assertIs<DownloadResourceResult.Held>(task.await())
        }
        val saved = catalog.listTasks(namespace).single()
        assertEquals(DownloadRules.WIFI, saved.failureCode)
        assertEquals(4L, saved.transferredBytes)
        DownloadRules.configure(false, false, 0)
        assertIs<DownloadResourceResult.Completed>(
            DownloadResourceRuntime(catalog, gateway).ensure(context, "resource", "new", device, batch = DownloadBatch(true)))
        assertEquals(4L, gateway.requests.single().resumeFromBytes)
        assertEquals(0, device.prompts.size)
    }

    @Test
    fun crossingLimitHoldsOnlyAutomaticWorkAndManualResumeAsksForRemainingData() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = SuccessfulGateway(descriptor)
        val runtime = DownloadResourceRuntime(catalog, gateway)
        val device = Device(999_999_998L)
        DownloadRules.configure(false, false, 1)
        assertIs<DownloadResourceResult.Held>(runtime.ensure(context, "resource", "task", device, batch = DownloadBatch(true)))
        val held = catalog.listTasks(namespace).single()
        assertEquals(DownloadRules.LIMIT, held.failureCode)
        assertEquals(4L, held.transferredBytes)
        assertEquals(1, gateway.requests.size)
        device.used += 4
        assertIs<DownloadResourceResult.Completed>(runtime.ensure(context, "resource", "new", device))
        assertEquals(listOf(6L), device.prompts)
        assertEquals(1, device.measurements)
        assertEquals(4L, gateway.requests.last().resumeFromBytes)
    }

    @Test
    fun networkFailureOnWifiHandoverDoesNotBecomeManualRetry() = runBlocking {
        DownloadRules.configure(true, true, 0)
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = object : DownloadsGateway by SuccessfulGateway(descriptor) {
            override suspend fun transfer(context: DownloadRequestContext, request: DownloadTransferRequest,
                sink: DownloadByteSink, progressObserver: DownloadProgressObserver?): DownloadTransferResult {
                DownloadRules.configure(true, false, 0)
                return DownloadTransferResult.Failure(AppError(AppErrorKind.NetworkUnavailable, "OFFLINE"))
            }
        }
        val result = DownloadResourceRuntime(catalog, gateway).ensure(
            context, "resource", "task", Device(0), batch = DownloadBatch(true))
        assertIs<DownloadResourceResult.Held>(result)
        assertEquals(DownloadRules.WIFI, catalog.listTasks(namespace).single().failureCode)
    }

    @Test
    fun failedUsageReadLeavesRetryableTaskInsteadOfPhantomTransfer() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = SuccessfulGateway(descriptor)
        val device = object : DownloadByteSink by NoopSink, DownloadDevice {
            override suspend fun downloadUsage(): Long = error("Unable to read staging folder")
            override suspend fun confirmData(bytes: Long): Boolean = error("Automatic transfer")
        }
        DownloadRules.configure(false, true, 1)
        val result = DownloadResourceRuntime(catalog, gateway).ensure(
            context, "resource", "task", device, batch = DownloadBatch(true))
        assertEquals(AppErrorKind.StorageFailure, assertIs<DownloadResourceResult.Failure>(result).error.kind)
        assertEquals(0, gateway.requests.size)
        assertEquals(DownloadTaskStatus.FailedRetryable, catalog.listTasks(namespace).single().status)
    }

    @Test
    fun declinedFirstVolumeCancelsBatchWithoutCreatingTasks() = runBlocking {
        val catalog = InMemoryDownloadCatalogRepository()
        val gateway = SuccessfulGateway(descriptor)
        val runtime = DownloadResourceRuntime(catalog, gateway)
        val batch = DownloadBatch(false)
        val device = Device(0, approved = false)
        val first = runtime.ensure(context, "resource", "first", device, batch = batch)
        assertEquals(AppErrorKind.Cancelled, assertIs<DownloadResourceResult.Failure>(first).error.kind)
        assertIs<DownloadResourceResult.Held>(runtime.ensure(context, "second", "second", device, batch = batch))
        assertEquals(listOf(10L), device.prompts)
        assertEquals(0, gateway.requests.size)
        assertEquals(0, catalog.listTasks(namespace).size)
    }

    @Test
    fun acceptedBatchOnlyExemptsFirstVolumeFromLimit() = runBlocking {
        DownloadRules.configure(false, false, 1)
        val batch = DownloadBatch(false)
        val device = Device(1_000_000_000L)
        val first = DownloadResourceRuntime(InMemoryDownloadCatalogRepository(), SuccessfulGateway(descriptor))
        assertIs<DownloadResourceResult.Completed>(first.ensure(context, "resource", "first", device, batch = batch))
        val next = SuccessfulGateway(descriptor.copy(identity = descriptor.identity.copy(resourceId = "second")))
        val catalog = InMemoryDownloadCatalogRepository()
        assertIs<DownloadResourceResult.Held>(
            DownloadResourceRuntime(catalog, next).ensure(context, "second", "next", device, batch = batch))
        assertEquals(DownloadRules.LIMIT, catalog.listTasks(namespace).single().failureCode)
        assertEquals(0, next.requests.size)
        assertEquals(listOf(10L), device.prompts)
    }

    private class SuccessfulGateway(
        private val descriptor: DownloadDescriptor,
        private var failuresRemaining: Int = 0,
    ) : DownloadsGateway {
        val requests = mutableListOf<DownloadTransferRequest>()
        override suspend fun load(context: DownloadRequestContext, resourceId: String): DownloadBootstrapResult =
            DownloadBootstrapResult.Success(DownloadBootstrap(descriptor))

        override suspend fun transfer(
            context: DownloadRequestContext,
            request: DownloadTransferRequest,
            sink: DownloadByteSink,
            progressObserver: DownloadProgressObserver?,
        ): DownloadTransferResult {
            requests += request
            progressObserver?.onProgress(maxOf(4, request.resumeFromBytes), descriptor.totalBytes)
            delay(1)
            if (failuresRemaining-- > 0) return DownloadTransferResult.Failure(AppError(AppErrorKind.NetworkUnavailable, "OFFLINE"))
            progressObserver?.onProgress(descriptor.totalBytes, descriptor.totalBytes)
            return DownloadTransferResult.Success(CompletedTransfer("managed/asset.bin", descriptor.totalBytes, null, null))
        }
    }

    private object NoopSink : DownloadByteSink {
        override suspend fun begin(request: DownloadSinkRequest): DownloadByteSinkSession = error("Unused by fake gateway")
    }

    private val namespace = DownloadNamespace("server", "user", 1)
    private val profile = ServerProfile(
        id = "profile",
        displayName = "Books",
        baseUrl = (ServerBaseUrl.parse("https://books.example/base") as ServerBaseUrlParseResult.Valid).baseUrl,
        serverIdentity = "server",
        isActive = true,
        tlsMode = TlsMode.SystemTrust,
    )
    private val context = DownloadRequestContext(profile, namespace)
    private val descriptor = DownloadDescriptor(
        identity = DownloadIdentity(namespace, "book", "resource", "asset"),
        bookTitle = "Book",
        bookAuthor = "Author",
        coverApiPath = "/api/books/book/cover",
        resourceTitle = "Resource",
        format = "epub",
        readerType = DownloadReaderType.Reflowable,
        source = DownloadSource("/api/assets/asset", "application/epub+zip", 10),
    )
}
