package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import com.ermao.library.shared.modules.downloads.DownloadManagementItem
import com.ermao.library.shared.modules.downloads.DownloadManagementPolicy
import com.ermao.library.shared.modules.downloads.DownloadManagementStatus
import com.ermao.library.shared.modules.downloads.DownloadTask
import com.ermao.library.shared.modules.downloads.DownloadTaskStatus

enum class OfflineCopyStatus { OnlineOnly, Ready, Partial, Downloading, Paused, Failed, Outdated, Invalid }

data class OfflineBookCopies(val downloaded: Int, val total: Int, val status: OfflineCopyStatus)

/** A sparse snapshot of this account's downloads. Cover rows never load the database individually. */
@ConsistentCopyVisibility
data class OfflineCopies internal constructor(
    private val books: Map<String, OfflineBookCopies> = emptyMap(),
    private val resources: Map<String, OfflineCopyStatus> = emptyMap(),
    private val outdatedTasks: Set<String> = emptySet(),
) {
    fun book(id: String): OfflineBookCopies? = books[id]
    fun resource(id: String): OfflineCopyStatus = resources[id] ?: OfflineCopyStatus.OnlineOnly
    fun outdatedTask(id: String): Boolean = id in outdatedTasks
}

private fun DownloadTask.copyStatus(): OfflineCopyStatus {
    val item = DownloadManagementItem(
        descriptor.identity.resourceId, status, artifact != null,
        status == DownloadTaskStatus.Downloading || status == DownloadTaskStatus.Queued, true, failureCode,
    )
    return when (DownloadManagementPolicy.project(item).status) {
        DownloadManagementStatus.Queued, DownloadManagementStatus.Downloading -> OfflineCopyStatus.Downloading
        DownloadManagementStatus.Paused -> OfflineCopyStatus.Paused
        DownloadManagementStatus.InvalidLocal -> OfflineCopyStatus.Invalid
        DownloadManagementStatus.FailedRetryable, DownloadManagementStatus.FailedTerminal -> OfflineCopyStatus.Failed
        else -> OfflineCopyStatus.OnlineOnly
    }
}

internal fun SQLiteConnection.copySummary(
    owner: String, tasks: List<DownloadTask>, verified: Set<String>, outdatedTasks: Set<String>,
): OfflineCopies {
    if (tasks.isEmpty()) return OfflineCopies()
    val resources = mutableMapOf<String, OfflineCopyStatus>()
    val books = mutableMapOf<String, OfflineBookCopies>()
    val groups = tasks.groupBy { it.descriptor.identity.bookId }
    groups.keys.chunked(250).forEach { ids ->
        val totals = rows(
            "SELECT book,total FROM book_state WHERE owner=? AND book IN (${ids.joinToString(",") { "?" }})",
            owner, *ids.toTypedArray(),
        ) { getText(0) to getInt(1) }.toMap()
        for (book in ids) {
            val statuses = groups.getValue(book).groupBy { it.descriptor.identity.resourceId }.map { (id, versions) ->
                val pending = versions.firstOrNull { it.status == DownloadTaskStatus.Downloading || it.status == DownloadTaskStatus.Queued }
                val status = when {
                    id in verified -> OfflineCopyStatus.Ready
                    pending != null -> OfflineCopyStatus.Downloading
                    versions.any { it.id in outdatedTasks } -> OfflineCopyStatus.Outdated
                    else -> versions.first().copyStatus()
                }
                resources[id] = status
                status
            }
            val downloaded = statuses.count { it == OfflineCopyStatus.Ready }
            val total = totals[book] ?: statuses.size
            val status = when {
                downloaded > 0 && downloaded == total -> OfflineCopyStatus.Ready
                OfflineCopyStatus.Downloading in statuses -> OfflineCopyStatus.Downloading
                OfflineCopyStatus.Outdated in statuses -> OfflineCopyStatus.Outdated
                OfflineCopyStatus.Invalid in statuses -> OfflineCopyStatus.Invalid
                OfflineCopyStatus.Failed in statuses -> OfflineCopyStatus.Failed
                OfflineCopyStatus.Paused in statuses -> OfflineCopyStatus.Paused
                downloaded > 0 -> OfflineCopyStatus.Partial
                else -> OfflineCopyStatus.OnlineOnly
            }
            books[book] = OfflineBookCopies(downloaded, total, status)
        }
    }
    return OfflineCopies(books, resources, outdatedTasks)
}
