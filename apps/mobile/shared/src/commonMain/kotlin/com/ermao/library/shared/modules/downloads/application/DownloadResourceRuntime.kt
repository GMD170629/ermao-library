package com.ermao.library.shared.modules.downloads.application

import com.ermao.library.shared.modules.downloads.domain.DownloadDescriptor
import com.ermao.library.shared.modules.downloads.DownloadBatch
import com.ermao.library.shared.modules.downloads.DownloadDevice
import com.ermao.library.shared.modules.downloads.DownloadRules
import com.ermao.library.shared.modules.downloads.DownloadHold
import com.ermao.library.shared.modules.downloads.DownloadUsageFailure

import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.core.time.currentEpochMillis
import com.ermao.library.shared.modules.downloads.domain.CompletedDownloadArtifact
import com.ermao.library.shared.modules.downloads.domain.DownloadTask
import com.ermao.library.shared.modules.downloads.domain.DownloadTaskEvent
import com.ermao.library.shared.modules.downloads.domain.DownloadTaskStatus
import com.ermao.library.shared.modules.downloads.domain.DownloadArtifactKind
import com.ermao.library.shared.modules.downloads.domain.DownloadNamespace
import com.ermao.library.shared.modules.downloads.domain.matchesVersion
import com.ermao.library.shared.modules.downloads.domain.transition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class DownloadResourceObservationKind {
    Preparing,
    TaskCreated,
    Downloading,
    Progress,
    Completed,
    Failed,
    Paused,
}

data class DownloadResourceObservation(
    val resourceId: String,
    val kind: DownloadResourceObservationKind,
    val task: DownloadTask? = null,
    val transferredBytes: Long = 0,
    val totalBytes: Long? = null,
    val artifact: CompletedDownloadArtifact? = null,
    val error: AppError? = null,
) {
    init {
        require(resourceId.isNotBlank())
        require(transferredBytes >= 0)
        require(totalBytes == null || totalBytes > 0)
        require(totalBytes == null || transferredBytes <= totalBytes)
        require((kind == DownloadResourceObservationKind.Completed) == (artifact != null))
        require((kind == DownloadResourceObservationKind.Failed) == (error != null))
    }
}

fun interface DownloadResourceObserver {
    fun onChanged(observation: DownloadResourceObservation)
}

sealed interface DownloadResourceResult {
    data object Held : DownloadResourceResult
    data class Completed(val artifact: CompletedDownloadArtifact) : DownloadResourceResult
    data class Failure(val error: AppError) : DownloadResourceResult
}

/** Explicit cancellation bridge for Swift Task cancellation and native lifecycle adapters. */
class DownloadCancellation {
    private data class State(val cancelled: Boolean = false, val job: Job? = null)
    private val state = MutableStateFlow(State())
    fun cancel() {
        state.update { it.copy(cancelled = true) }
        state.value.job?.cancel()
    }
    internal fun attach(job: Job) {
        state.update { it.copy(job = job) }
        if (state.value.cancelled) job.cancel()
    }
    internal fun detach() { state.update { it.copy(job = null) } }
}

/** One owner for explicit download task creation, resume, verification and registration.
 * The instance belongs to an authenticated application's lifecycle. Cancellation pauses;
 * removal is a separate command after the owning job has joined.
 */
class DownloadResourceRuntime(
    private val catalog: DownloadCatalogRepository,
    private val gateway: DownloadsGateway,
    private val nowEpochMillis: () -> Long = ::currentEpochMillis,
) {
    private val runtime = DownloadsRuntime(catalog)
    private val queue = Mutex()

    @Throws(Exception::class)
    suspend fun recoverInterrupted(namespace: DownloadNamespace) = queue.withLock {
        catalog.listTasks(namespace).filter { it.status == DownloadTaskStatus.Downloading }.forEach {
            catalog.saveTask(it.transition(DownloadTaskEvent.Pause))
        }
    }

    @Throws(Exception::class)
    suspend fun download(
        context: DownloadRequestContext,
        resourceId: String,
        taskId: String,
        sink: DownloadByteSink,
        observer: DownloadResourceObserver? = null,
        cancellation: DownloadCancellation? = null,
        expectedDescriptor: DownloadDescriptor? = null,
    ): DownloadResourceResult = ensure(
        context,
        resourceId,
        taskId,
        sink,
        observer,
        cancellation,
        expectedDescriptor,
    )

    /** Ensures one exact, readable task for the latest authorized resource descriptor.
     * Paused/retryable transfers resume; stale, cancelled, terminal, or missing-file records are rebuilt.
     */
    @Throws(Exception::class)
    suspend fun ensure(
        context: DownloadRequestContext,
        resourceId: String,
        taskId: String,
        sink: DownloadByteSink,
        observer: DownloadResourceObserver? = null,
        cancellation: DownloadCancellation? = null,
        expectedDescriptor: DownloadDescriptor? = null,
        batch: DownloadBatch = DownloadBatch(automatic = false),
    ): DownloadResourceResult = coroutineScope {
        cancellation?.attach(coroutineContext.job)
        try {
            var result = attempt(context, resourceId, taskId, sink, observer, expectedDescriptor, batch)
            while (result == null) {
                DownloadRules.networkReady.first { it }
                result = attempt(context, resourceId, taskId, sink, observer, expectedDescriptor, batch)
            }
            result
        } finally {
            cancellation?.detach()
        }
    }

    private suspend fun attempt(
        context: DownloadRequestContext,
        resourceId: String,
        taskId: String,
        sink: DownloadByteSink,
        observer: DownloadResourceObserver?,
        expectedDescriptor: DownloadDescriptor?,
        batch: DownloadBatch,
    ): DownloadResourceResult? = queue.withLock {
        if (batch.declined) return@withLock DownloadResourceResult.Held
        require(resourceId.isNotBlank() && taskId.isNotBlank())
        observer.emit(DownloadResourceObservation(resourceId, DownloadResourceObservationKind.Preparing))
        val resourceTasks = catalog.listTasks(context.namespace).filter {
            it.descriptor.identity.resourceId == resourceId
        }
        val waiting = resourceTasks.firstOrNull {
            batch.automatic && it.status == DownloadTaskStatus.WaitingForWifi && it.failureCode == DownloadRules.WIFI
        }
        // Share one retry budget across metadata and file requests for this Wi-Fi resume only.
        var retries = 0
        suspend fun retryHandover(error: AppError): Boolean =
            waiting != null && DownloadRules.isNetworkFailure(error.kind) && DownloadRules.awaitHandoverRetry(retries++)

        if (waiting != null && DownloadRules.waitingForWifi) return@withLock DownloadResourceResult.Held
        var bootstrap = gateway.load(context, resourceId)
        while (bootstrap is DownloadBootstrapResult.Failure && retryHandover(bootstrap.error)) {
            bootstrap = gateway.load(context, resourceId)
        }
        val descriptor = when (val result = bootstrap) {
            is DownloadBootstrapResult.Success -> result.bootstrap.descriptor
            is DownloadBootstrapResult.Failure -> {
                // A LAN-only library may be unreachable before we even have a task descriptor.
                // Wait outside the queue so another, manual transfer can still proceed.
                if (DownloadRules.lostWifi(batch.automatic, result.error.kind)) {
                    return@withLock if (waiting != null) DownloadResourceResult.Held else null
                }
                if (waiting != null) {
                    val failed = waiting.transition(DownloadTaskEvent.Fail(result.error.code, result.error.kind.isRetryableDownloadFailure()))
                    catalog.saveTask(failed)
                    return@withLock failure(resourceId, result.error, observer, failed)
                }
                return@withLock failure(resourceId, result.error, observer)
            }
        }
        require(descriptor.identity.namespace == context.namespace && descriptor.identity.resourceId == resourceId)
        if (expectedDescriptor != null && !expectedDescriptor.matchesVersion(descriptor)) {
            return@withLock failure(resourceId, AppError(AppErrorKind.Conflict, "ASSET_VERSION_CHANGED"), observer)
        }
        if (!descriptor.isDownloadable) return@withLock failure(
            resourceId, AppError(AppErrorKind.InvalidRequest, "DOWNLOAD_NOT_AVAILABLE_OFFLINE"), observer,
        )
        val exactTasks = resourceTasks.filter { it.matchesDescriptor(descriptor) }
        var existing = exactTasks.firstOrNull { it.artifact != null }
            ?: exactTasks.firstOrNull { it.status !in setOf(DownloadTaskStatus.Cancelled, DownloadTaskStatus.FailedTerminal) }
        val automatic = batch.automatic
        val device = sink as? DownloadDevice
        if (!automatic && device != null && existing?.artifact == null) {
            val local = existing?.let { previous ->
                sink.inspect(DownloadSinkRequest(
                    context.namespace, previous.id, resourceId, descriptor.identity.assetId,
                    descriptor.totalBytes, previous.transferredBytes, descriptor.artifactKind,
                ))
            }
            val remaining = descriptor.totalBytes - (local?.partialBytes ?: 0L)
            if (local?.completedReference == null && !device.confirmData(remaining)) {
                batch.declined = true
                return@withLock failure(resourceId, AppError(AppErrorKind.Cancelled, "DOWNLOAD_CANCELLED"), observer)
            }
        }
        currentCoroutineContext().ensureActive()
        for (obsolete in resourceTasks.filter { it !== existing }) {
            discard(obsolete, sink)
        }
        if (existing?.status in setOf(DownloadTaskStatus.Cancelled, DownloadTaskStatus.FailedTerminal)) {
            discard(checkNotNull(existing), sink)
            existing = null
        }
        existing?.artifact?.let {
            observer.emit(existing.observation(DownloadResourceObservationKind.Completed, artifact = it))
            return@withLock DownloadResourceResult.Completed(it)
        }
        var task = existing ?: DownloadTask(taskId, descriptor).also {
            catalog.saveTask(it)
            observer.emit(it.observation(DownloadResourceObservationKind.TaskCreated))
        }
        val stored = sink.inspect(DownloadSinkRequest(
            context.namespace, task.id, resourceId, descriptor.identity.assetId,
            descriptor.totalBytes, task.transferredBytes, descriptor.artifactKind,
        ))
        require(stored.partialBytes <= descriptor.totalBytes)
        if (task.status == DownloadTaskStatus.Downloading) task = task.transition(DownloadTaskEvent.Pause)
        task = task.copy(transferredBytes = if (stored.partialBytes < descriptor.totalBytes) stored.partialBytes else 0)
        if (automatic && stored.completedReference == null && DownloadRules.waitingForWifi && device != null) {
            val waiting = task.transition(DownloadTaskEvent.WaitForWifi).copy(failureCode = DownloadRules.WIFI)
            catalog.saveTask(waiting)
            observer.emit(waiting.observation(DownloadResourceObservationKind.Paused))
            return@withLock DownloadResourceResult.Held
        }
        task = task.transition(if (task.status == DownloadTaskStatus.Queued) DownloadTaskEvent.Start else DownloadTaskEvent.Resume)
        catalog.saveTask(task)
        observer.emit(task.observation(DownloadResourceObservationKind.Downloading))
        stored.completedReference?.let { reference ->
            val artifact = CompletedDownloadArtifact(descriptor, reference, descriptor.totalBytes, nowEpochMillis())
            task = runtime.transitionTask(context.namespace, task.id, DownloadTaskEvent.Complete(artifact))
            observer.emit(task.observation(DownloadResourceObservationKind.Completed, artifact = artifact))
            return@withLock DownloadResourceResult.Completed(artifact)
        }
        batch.automatic = true
        var received = task.transferredBytes
        try {
            suspend fun transferOnce() = coroutineScope {
                val updates = Channel<Long>(Channel.CONFLATED)
                val persist = launch {
                    for (bytes in updates) {
                        // Track sets persist the full playlist. Avoid rewriting it for every network buffer.
                        val step = if (descriptor.artifactKind == DownloadArtifactKind.AudioTrackSet) 4L * 1024 * 1024 else 1L
                        if (bytes - task.transferredBytes >= step) {
                            task = runtime.transitionTask(context.namespace, task.id, DownloadTaskEvent.BytesTransferred(bytes))
                        }
                    }
                }
                try {
                    suspend fun transfer(check: (Long) -> Unit): DownloadTransferResult = gateway.transfer(
                        context, DownloadTransferRequest(
                            task.id, descriptor,
                            resumeFromBytes = if (descriptor.artifactKind == DownloadArtifactKind.SingleOriginalAsset) task.transferredBytes else 0,
                            preservePartialOnCancellation = true,
                            automatic = automatic,
                        ), sink, DownloadProgressObserver { bytes, total ->
                            received = bytes
                            if (bytes < total) check(bytes)
                            updates.trySend(bytes)
                            observer.emit(task.observation(DownloadResourceObservationKind.Progress, bytes, total))
                        },
                    )
                    if (batch.stoppedAtLimit) throw DownloadHold(DownloadRules.LIMIT)
                    if (automatic && device != null) DownloadRules.automatic(device, received, ::transfer)
                    else transfer {}
                } finally {
                    updates.close()
                    persist.join()
                }
            }
            var result = transferOnce()
            while (result is DownloadTransferResult.Failure && waiting?.id == task.id &&
                DownloadRules.isNetworkFailure(result.error.kind)
            ) {
                // The gateway aborts failed writes. Never resume from an unverified progress callback.
                val local = sink.inspect(DownloadSinkRequest(
                    context.namespace, task.id, resourceId, descriptor.identity.assetId,
                    descriptor.totalBytes, 0, descriptor.artifactKind,
                ))
                received = local.partialBytes.takeIf { it < descriptor.totalBytes } ?: 0
                task = task.copy(transferredBytes = received)
                if (!retryHandover(result.error)) break
                catalog.saveTask(task)
                result = transferOnce()
            }
            when (result) {
                is DownloadTransferResult.Success -> {
                    val artifact = CompletedDownloadArtifact(descriptor, result.transfer.localReference, result.transfer.verifiedBytes, nowEpochMillis())
                    task = runtime.transitionTask(context.namespace, task.id, DownloadTaskEvent.Complete(artifact))
                    observer.emit(task.observation(DownloadResourceObservationKind.Completed, artifact = artifact))
                    DownloadResourceResult.Completed(artifact)
                }
                is DownloadTransferResult.Failure -> {
                    // The socket can report disconnection before the network observer cancels the job.
                    if (DownloadRules.lostWifi(automatic, result.error.kind)) throw DownloadHold(DownloadRules.WIFI)
                    // A failed transfer aborts its temporary file. Retry starts at zero.
                    task = task.copy(transferredBytes = 0).transition(DownloadTaskEvent.Fail(result.error.code, result.error.kind.isRetryableDownloadFailure()))
                    catalog.saveTask(task)
                    failure(resourceId, result.error, observer, task)
                }
            }
        } catch (error: DownloadUsageFailure) {
            val problem = AppError(AppErrorKind.StorageFailure, "DOWNLOAD_USAGE_FAILED", cause = error)
            task = task.transition(DownloadTaskEvent.Fail(problem.code, retryable = true))
            catalog.saveTask(task)
            failure(resourceId, problem, observer, task)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                // Persist the final acknowledged write, even if the conflated progress worker was cancelled.
                task = task.copy(transferredBytes = if (descriptor.artifactKind == DownloadArtifactKind.SingleOriginalAsset) received else 0)
                    .transition(DownloadTaskEvent.Pause)
                if (cancelled is DownloadHold) {
                    if (cancelled.reason == DownloadRules.WIFI) task = task.transition(DownloadTaskEvent.WaitForWifi)
                    if (cancelled.reason == DownloadRules.LIMIT) batch.stoppedAtLimit = true
                    task = task.copy(failureCode = cancelled.reason)
                }
                catalog.saveTask(task)
            }
            observer.emit(task.observation(DownloadResourceObservationKind.Paused))
            if (cancelled is DownloadHold) return@withLock DownloadResourceResult.Held
            throw cancelled
        }
    }

    private suspend fun discard(task: DownloadTask, sink: DownloadByteSink) {
        val descriptor = task.descriptor
        sink.discard(
            DownloadSinkRequest(
                namespace = descriptor.identity.namespace,
                taskId = task.id,
                resourceId = descriptor.identity.resourceId,
                assetId = descriptor.identity.assetId,
                expectedTotalBytes = descriptor.totalBytes,
                resumeFromBytes = task.transferredBytes,
                artifactKind = descriptor.artifactKind,
            ),
        )
        catalog.deleteTask(descriptor.identity.namespace, task.id)
    }

    private fun failure(resourceId: String, error: AppError, observer: DownloadResourceObserver?, task: DownloadTask? = null): DownloadResourceResult.Failure {
        observer.emit(DownloadResourceObservation(resourceId, DownloadResourceObservationKind.Failed, task = task, error = error))
        return DownloadResourceResult.Failure(error)
    }
}

private fun DownloadTask.observation(
    kind: DownloadResourceObservationKind,
    transferredBytes: Long = this.transferredBytes,
    totalBytes: Long = descriptor.totalBytes,
    artifact: CompletedDownloadArtifact? = null,
    error: AppError? = null,
) = DownloadResourceObservation(
    resourceId = descriptor.identity.resourceId,
    kind = kind,
    task = this,
    transferredBytes = transferredBytes,
    totalBytes = totalBytes,
    artifact = artifact,
    error = error,
)

private fun DownloadResourceObserver?.emit(observation: DownloadResourceObservation) {
    this?.onChanged(observation)
}

private fun AppErrorKind.isRetryableDownloadFailure(): Boolean = this in setOf(
    AppErrorKind.NetworkUnavailable,
    AppErrorKind.Timeout,
    AppErrorKind.RateLimited,
    AppErrorKind.ServiceUnavailable,
    AppErrorKind.ServerFailure,
    AppErrorKind.TlsFailure,
    AppErrorKind.StorageFailure,
)
