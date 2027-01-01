package com.ermao.library.features.downloads.infrastructure

import com.ermao.library.shared.modules.library.AuthorDisplay

import com.ermao.library.features.downloads.model.AndroidDownloadNamespace
import com.ermao.library.features.downloads.model.AndroidDownloadMemberRecord
import com.ermao.library.features.downloads.model.AndroidDownloadRecord
import com.ermao.library.features.downloads.model.AndroidDownloadStatus
import com.ermao.library.shared.modules.downloads.CompletedDownloadArtifact
import com.ermao.library.shared.modules.downloads.DownloadCatalogRepository
import com.ermao.library.shared.modules.downloads.DownloadDescriptor
import com.ermao.library.shared.modules.downloads.DownloadArtifactKind
import com.ermao.library.shared.modules.downloads.DownloadBundleMember
import com.ermao.library.shared.modules.downloads.DownloadIdentity
import com.ermao.library.shared.modules.downloads.DownloadNamespace
import com.ermao.library.shared.modules.downloads.DownloadSource
import com.ermao.library.shared.modules.downloads.DownloadTask
import com.ermao.library.shared.modules.downloads.DownloadTaskStatus
import com.ermao.library.shared.modules.downloads.DownloadSinkRequest
import com.ermao.library.shared.modules.downloads.downloadReaderType

class SharedDownloadCatalogAdapter(
    private val catalog: AndroidDownloadCatalog,
    private val files: AtomicDownloadFileSink,
    private val nowEpochMillis: () -> Long = System::currentTimeMillis,
) : DownloadCatalogRepository {
    override suspend fun listArtifacts(namespace: DownloadNamespace): List<CompletedDownloadArtifact> =
        catalog.records(namespace.toAndroid()).mapNotNull { record ->
            record.takeIf(AndroidDownloadRecord::isReadable)
                ?.takeIf { files.hasLocalArtifact(it) }
                ?.toArtifact()
        }

    override suspend fun deleteArtifact(namespace: DownloadNamespace, identity: DownloadIdentity) {
        catalog.records(namespace.toAndroid())
            .filter {
                it.bookId == identity.bookId &&
                    it.resourceId == identity.resourceId &&
                    it.assetId == identity.assetId &&
                    it.isReadable
            }
            .forEach { record -> removeRecord(record) }
    }

    override suspend fun listTasks(namespace: DownloadNamespace): List<DownloadTask> =
        catalog.records(namespace.toAndroid()).map { record ->
            if (record.status == AndroidDownloadStatus.Completed &&
                (!record.verified || !files.hasLocalArtifact(record))
            ) {
                record.copy(status = AndroidDownloadStatus.FailedTerminal, verified = false,
                    errorCode = "DOWNLOAD_LOCAL_FILE_INVALID").toTask()
            } else record.toTask()
        }

    override suspend fun saveTask(task: DownloadTask) {
        val namespace = task.descriptor.identity.namespace.toAndroid()
        val existing = catalog.record(namespace, task.id)
        val now = nowEpochMillis()
        replaceRecord(task.toRecord(existing?.createdAtEpochMillis ?: now, now))
    }

    override suspend fun deleteTask(namespace: DownloadNamespace, taskId: String) {
        catalog.record(namespace.toAndroid(), taskId)?.let { removeRecord(it) }
    }

    override suspend fun clearNamespace(namespace: DownloadNamespace) {
        catalog.records(namespace.toAndroid()).forEach { removeRecord(it) }
    }

    /** Keep the durable row until both the published and resumable bytes are removed. */
    private suspend fun removeRecord(record: AndroidDownloadRecord) {
        record.localReference?.let { reference ->
            val artifact = files.resolveLocalReference(reference)
                ?: throw AndroidDownloadStorageException("Invalid managed download reference")
            artifact.deleteManagedFile()
        }
        files.discard(DownloadSinkRequest(
            namespace = DownloadNamespace(record.namespace.serverIdentity, record.namespace.userId,
                record.namespace.authorizationVersion),
            taskId = record.taskId,
            resourceId = record.resourceId,
            assetId = record.assetId,
            expectedTotalBytes = record.expectedBytes,
            resumeFromBytes = 0,
            artifactKind = DownloadArtifactKind.valueOf(record.artifactKind),
        ))
        catalog.remove(record.namespace, record.taskId)
    }

    private suspend fun replaceRecord(record: AndroidDownloadRecord) {
        catalog.upsert(record).forEach { replaced ->
            if (replaced.localReference != record.localReference) {
                replaced.localReference?.let(files::resolveLocalReference)?.deleteManagedFile()
            }
        }
    }
}

private fun java.io.File.deleteManagedFile() {
    if (exists() && !deleteRecursively()) throw AndroidDownloadStorageException("Unable to delete managed download")
}

private fun DownloadNamespace.toAndroid() = AndroidDownloadNamespace(serverIdentity, userId, authorizationVersion)

private fun AndroidDownloadRecord.toTask(): DownloadTask = DownloadTask(
    id = taskId,
    descriptor = descriptor(),
    status = if (status == AndroidDownloadStatus.Paused && errorCode == "DOWNLOAD_WAITING_WIFI")
        DownloadTaskStatus.WaitingForWifi else status.toShared(),
    transferredBytes = transferredBytes,
    failureCode = errorCode,
    artifact = takeIf(AndroidDownloadRecord::isReadable)?.toArtifact(),
)

private fun AndroidDownloadRecord.descriptor() = DownloadDescriptor(
    identity = DownloadIdentity(
        namespace = DownloadNamespace(namespace.serverIdentity, namespace.userId, namespace.authorizationVersion),
        bookId = bookId,
        resourceId = resourceId,
        assetId = assetId,
    ),
    bookTitle = bookTitle,
    bookAuthor = author.takeIf(String::isNotBlank),
    coverApiPath = coverUrl.takeIf(String::isNotBlank),
    resourceTitle = resourceTitle,
    format = format,
    readerType = downloadReaderType(readerType),
    source = DownloadSource(sourceApiPath, sourceMimeType, sourceBytes ?: expectedBytes, sourceModifiedAtMillis),
    resourceIndex = resourceIndex,
    resourceSortOrder = resourceSortOrder,
    artifactKind = DownloadArtifactKind.valueOf(artifactKind),
    members = members.map { member ->
        DownloadBundleMember(
            assetId = member.assetId,
            sequenceIndex = member.sequenceIndex,
            source = DownloadSource(
                member.sourceApiPath,
                member.sourceMimeType,
                member.expectedBytes,
                member.sourceModifiedAtMillis,
            ),
            trackTitle = member.trackTitle,
            durationMillis = member.durationMillis,
        )
    },
)

private fun AndroidDownloadRecord.toArtifact() = CompletedDownloadArtifact(
    descriptor = descriptor(),
    localReference = checkNotNull(localReference),
    verifiedBytes = expectedBytes,
    completedAtEpochMillis = updatedAtEpochMillis,
    lastOpenedAtEpochMillis = lastOpenedAtEpochMillis,
)

private fun DownloadTask.toRecord(createdAtEpochMillis: Long, updatedAtEpochMillis: Long): AndroidDownloadRecord {
    val descriptor = descriptor
    return AndroidDownloadRecord(
        taskId = id,
        namespace = descriptor.identity.namespace.toAndroid(),
        bookId = descriptor.identity.bookId,
        bookTitle = descriptor.bookTitle,
        author = AuthorDisplay.label(descriptor.bookAuthor),
        coverUrl = descriptor.coverApiPath.orEmpty(),
        resourceId = descriptor.identity.resourceId,
        resourceTitle = descriptor.resourceTitle,
        format = descriptor.format,
        readerType = descriptor.readerType.name.lowercase(),
        assetId = descriptor.identity.assetId,
        sourceApiPath = descriptor.source.apiPath,
        sourceMimeType = descriptor.source.mimeType,
        sourceModifiedAtMillis = descriptor.source.sourceModifiedAtMillis,
        expectedBytes = descriptor.totalBytes,
        sourceBytes = descriptor.source.totalBytes,
        artifactKind = descriptor.artifactKind.name,
        members = descriptor.members.map { member ->
            AndroidDownloadMemberRecord(
                assetId = member.assetId,
                sequenceIndex = member.sequenceIndex,
                sourceApiPath = member.source.apiPath,
                sourceMimeType = member.source.mimeType,
                sourceModifiedAtMillis = member.source.sourceModifiedAtMillis,
                expectedBytes = member.source.totalBytes,
                trackTitle = member.trackTitle,
                durationMillis = member.durationMillis,
            )
        },
        transferredBytes = transferredBytes,
        status = status.toAndroid(),
        localReference = artifact?.localReference,
        verified = artifact != null,
        errorCode = failureCode,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        lastOpenedAtEpochMillis = artifact?.lastOpenedAtEpochMillis,
        resourceIndex = descriptor.resourceIndex,
        resourceSortOrder = descriptor.resourceSortOrder,
    )
}

fun AndroidDownloadStatus.toShared(): DownloadTaskStatus = when (this) {
    AndroidDownloadStatus.Queued -> DownloadTaskStatus.Queued
    AndroidDownloadStatus.Downloading, AndroidDownloadStatus.Verifying -> DownloadTaskStatus.Downloading
    AndroidDownloadStatus.Paused -> DownloadTaskStatus.Paused
    AndroidDownloadStatus.Completed -> DownloadTaskStatus.Completed
    AndroidDownloadStatus.FailedRetryable -> DownloadTaskStatus.FailedRetryable
    AndroidDownloadStatus.FailedTerminal -> DownloadTaskStatus.FailedTerminal
}

private fun DownloadTaskStatus.toAndroid(): AndroidDownloadStatus = when (this) {
    DownloadTaskStatus.Queued -> AndroidDownloadStatus.Queued
    DownloadTaskStatus.Downloading -> AndroidDownloadStatus.Downloading
    DownloadTaskStatus.Paused, DownloadTaskStatus.WaitingForWifi -> AndroidDownloadStatus.Paused
    DownloadTaskStatus.InsufficientSpace, DownloadTaskStatus.FailedRetryable -> AndroidDownloadStatus.FailedRetryable
    DownloadTaskStatus.FailedTerminal, DownloadTaskStatus.Cancelled -> AndroidDownloadStatus.FailedTerminal
    DownloadTaskStatus.Completed -> AndroidDownloadStatus.Completed
}
