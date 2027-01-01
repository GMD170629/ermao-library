package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.downloads.DownloadCatalogRepository
import com.ermao.library.shared.modules.downloads.toDownloadNamespace
import com.ermao.library.shared.modules.library.BookContentReadingOrder
import com.ermao.library.shared.modules.library.domain.Resource
import com.ermao.library.shared.modules.reader.application.inReadingOrder

enum class OfflineDownloadMode(internal val key: String) {
    OnDemand("manual"), Current("current"), CurrentAndNext("next"),
}

internal fun SQLiteConnection.preference(owner: String): OfflineDownloadMode {
    val key = rows("SELECT downloads FROM preference WHERE owner=?", owner) { getText(0) }.singleOrNull()
    return OfflineDownloadMode.entries.firstOrNull { it.key == key } ?: OfflineDownloadMode.OnDemand
}

internal fun List<Resource>.nextVolume(ns: PrivateDataNamespace, book: String, id: String): String? {
    val current = firstOrNull { it.id == id } ?: return null
    val ordered = filter { it.readerType == current.readerType && !it.hidden && it.readable }
        .inReadingOrder(
            { it.resourceIndex }, { it.sortOrder }, { it.title }, { it.id },
            BookContentReadingOrder.ranks(ns.serverIdentity, ns.userId, ns.authorizationVersion, book),
        )
    val index = ordered.indexOfFirst { it.id == id }
    return if (index < 0) null else ordered.getOrNull(index + 1)?.id
}

/** Only a successful open can schedule work. Never resume a paused task or supersede a manual transfer. */
internal suspend fun CatalogStore.downloadPlan(
    ns: PrivateDataNamespace,
    resourceId: String,
    downloads: DownloadCatalogRepository,
): List<String> {
    val ids = database.read {
        val mode = preference(ns.owner)
        if (mode == OfflineDownloadMode.OnDemand) return@read emptyList()
        val next = if (mode == OfflineDownloadMode.CurrentAndNext && checkpoint(ns.owner).ready) {
            findResource(ns.owner, resourceId)?.bookId?.let { book ->
                volumes(ns.owner, book).nextVolume(ns, book, resourceId)
            }
        } else null
        listOfNotNull(resourceId, next).filterNot { id ->
            rows("SELECT 1 FROM available WHERE owner=? AND resource=?", ns.owner, id) { true }.isNotEmpty()
        }
    }
    if (ids.isEmpty()) return ids
    val owner = ns.toDownloadNamespace()
    val existing = downloads.listTasks(owner).map { it.descriptor.identity }
        .filter { it.namespace == owner }.mapTo(mutableSetOf()) { it.resourceId }
    return ids.filterNot { it in existing }
}
