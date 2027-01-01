package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.downloads.DownloadCatalogRepository
import com.ermao.library.shared.modules.downloads.toDownloadNamespace
import com.ermao.library.shared.modules.library.infrastructure.ResourceWire

/** The platform owns the existing transfer job. Wait for it before offering the next volume. */
fun interface ShelfDownloadTarget {
    @Throws(Exception::class)
    suspend fun downloadMissing(resourceId: String)
}

data class OfflineShelfSummary(
    val enabled: Boolean, val total: Int, val downloaded: Int, val excluded: Int,
    val failed: Int, val paused: Int, val requested: Int, val canRequest: Boolean,
    val awaitingDownload: Boolean,
)

internal fun SQLiteConnection.keptShelves(owner: String): Set<String> =
    rows("SELECT shelf FROM kept_shelf WHERE owner=?", owner) { getText(0) }.toSet()

private fun SQLiteConnection.shelfResources(owner: String, selected: Set<String>, missingOnly: Boolean): Set<String> {
    val shelves = memberShelves(owner, selected)
    if (shelves.isEmpty()) return emptySet()
    val missing = if (missingOnly) """AND NOT EXISTS (SELECT 1 FROM available WHERE owner=r.owner AND resource=r.id)
        AND NOT EXISTS (SELECT 1 FROM shelf_choice WHERE owner=r.owner AND resource=r.id AND requested=0)""" else ""
    val result = linkedSetOf<String>()
    shelves.chunked(250).forEach { ids ->
        rows(
            """SELECT r.payload FROM resource r JOIN (
                SELECT DISTINCT book FROM effective_member WHERE owner=? AND shelf IN (${ids.joinToString(",") { "?" }})
               ) m ON m.book=r.book JOIN book b ON b.owner=r.owner AND b.id=r.book
               WHERE r.owner=? $missing ORDER BY r.book,r.ordinal IS NULL,r.ordinal,r.id""",
            owner, *ids.toTypedArray(), owner,
        ) {
            val resource = catalogJson.decodeFromString<ResourceWire>(getText(0))
            if (resource.readable && !resource.hidden) result.add(resource.id)
            Unit
        }
    }
    return result
}

internal fun SQLiteConnection.shelfSummary(owner: String, id: String, copies: OfflineCopies): OfflineShelfSummary? {
    if (!hasShelves(owner) || rows("SELECT 1 FROM shelf WHERE owner=? AND id=?", owner, id) { true }.isEmpty()) return null
    val ids = shelfResources(owner, setOf(id), missingOnly = false)
    val choices = rows("SELECT resource,requested FROM shelf_choice WHERE owner=?", owner) {
        getText(0) to (getInt(1) != 0)
    }.toMap()
    val enabled = id in keptShelves(owner)
    return OfflineShelfSummary(
        enabled, ids.size, ids.count { copies.resource(it) == OfflineCopyStatus.Ready },
        ids.count { choices[it] == false },
        ids.count { copies.resource(it) in setOf(OfflineCopyStatus.Invalid, OfflineCopyStatus.Outdated, OfflineCopyStatus.Failed) },
        ids.count { copies.resource(it) == OfflineCopyStatus.Paused }, ids.count { choices[it] == true },
        ids.any { copies.resource(it) == OfflineCopyStatus.OnlineOnly && choices[it] != true },
        ids.any { copies.resource(it) == OfflineCopyStatus.OnlineOnly && (choices[it] ?: enabled) },
    )
}

internal fun SQLiteConnection.requestShelf(owner: String, id: String, copies: OfflineCopies) {
    for (resource in shelfResources(owner, setOf(id), missingOnly = false)) {
        if (copies.resource(resource) == OfflineCopyStatus.OnlineOnly) {
            runSql("INSERT OR REPLACE INTO shelf_choice VALUES(?,?,1)", owner, resource)
        }
    }
}

/** A removal cancels a one-off request and takes precedence over shelves currently keeping the file. */
internal fun SQLiteConnection.excludeFromKeptShelves(owner: String, resource: String) {
    runSql("DELETE FROM shelf_choice WHERE owner=? AND resource=?", owner, resource)
    val kept = memberShelves(owner, keptShelves(owner))
    if (kept.isEmpty()) return
    val members = rows(
        """SELECT m.shelf FROM resource r JOIN effective_member m ON m.owner=r.owner AND m.book=r.book
           WHERE r.owner=? AND r.id=?""", owner, resource,
    ) { getText(0) }
    if (members.any(kept::contains)) runSql("INSERT INTO shelf_choice VALUES(?,?,0)", owner, resource)
}

internal suspend fun CatalogStore.shelfPlan(ns: PrivateDataNamespace, downloads: DownloadCatalogRepository): List<String> {
    val owner = ns.owner
    val (once, automatic) = database.read {
        val cursor = checkpoint(owner)
        if (!cursor.ready || cursor.until != null || !hasShelves(owner)) return@read emptyList<String>() to emptySet<String>()
        val once = rows(
            """SELECT c.resource FROM shelf_choice c JOIN resource r ON r.owner=c.owner AND r.id=c.resource
               WHERE c.owner=? AND c.requested=1 ORDER BY r.book,r.ordinal IS NULL,r.ordinal,r.id""", owner,
        ) { getText(0) }
        once to shelfResources(owner, keptShelves(owner), missingOnly = true)
    }
    if (once.isEmpty() && automatic.isEmpty()) return emptyList()
    // A paused or failed task belongs to Download Center. A refresh never silently resumes it.
    val namespace = ns.toDownloadNamespace()
    val existing = downloads.listTasks(namespace).map { it.descriptor.identity }
        .filter { it.namespace == namespace }.mapTo(mutableSetOf()) { it.resourceId }
    if (once.any { it in existing }) database.write {
        for (id in once) if (id in existing) runSql(
            "DELETE FROM shelf_choice WHERE owner=? AND resource=? AND requested=1", owner, id,
        )
    }
    return (once + automatic).distinct().filterNot(existing::contains)
}
