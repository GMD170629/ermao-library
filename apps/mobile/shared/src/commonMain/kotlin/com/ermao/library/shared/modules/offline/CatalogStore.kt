package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.downloads.CompletedDownloadArtifact
import com.ermao.library.shared.modules.downloads.DownloadTask
import com.ermao.library.shared.modules.downloads.toDownloadNamespace
import com.ermao.library.shared.modules.library.AuthenticatedCover
import com.ermao.library.shared.modules.library.domain.smallCoverRequestPath
import com.ermao.library.shared.modules.library.domain.hasVersionedCover
import com.ermao.library.shared.modules.library.infrastructure.ResourceWire
import com.ermao.library.shared.modules.reader.ReaderPositionPresentationSnapshot
import kotlin.time.Instant

internal fun String?.timestamp(): Long? = this?.let { Instant.parse(it).toEpochMilliseconds() }
internal fun Long?.instant(): String? = this?.let { Instant.fromEpochMilliseconds(it).toString() }

internal fun SQLiteConnection.checkpoint(owner: String): CatalogCursor = rows(
    "SELECT scope,cursor,boundary,ready,shelvesDirty,succeeded FROM sync WHERE owner=?", owner,
) { CatalogCursor(getText(0), getLong(1), longOrNull(2), getInt(3) != 0, getInt(4), getLong(5)) }
    .firstOrNull() ?: CatalogCursor()

private fun SQLiteConnection.saveBook(owner: String, book: CatalogBook) {
    val search = listOfNotNull(book.title, book.author, book.seriesName)
        .plus(book.facets.map { it.name }).joinToString("\n").lowercase()
    runSql(
        """INSERT OR REPLACE INTO book(owner,id,recordKey,library,title,author,search,added,seriesIndex,cover,payload)
           VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
        owner, book.id, book.key, book.libraryId, book.title.lowercase(), book.author.orEmpty().lowercase(),
        search, book.createdAt.timestamp() ?: 0L, book.seriesIndex, book.coverUrl, catalogJson.encodeToString(book),
    )
    runSql("DELETE FROM facet WHERE owner=? AND book=?", owner, book.id)
    book.facets.forEach {
        runSql(
            "INSERT OR REPLACE INTO facet(owner,book,kind,id,name,search) VALUES(?,?,?,?,?,?)",
            owner, book.id, it.kind, it.id, it.name, it.name.lowercase(),
        )
    }
}

private fun SQLiteConnection.saveResource(owner: String, resource: ResourceWire) {
    val version = listOf(
        resource.assetId, resource.format, resource.assetCount, resource.modifiedMs, resource.sizeBytes,
    ).joinToString("|")
    runSql(
        """DELETE FROM navigation WHERE owner=? AND resource=? AND EXISTS(
           SELECT 1 FROM resource WHERE owner=? AND id=? AND version<>?)""",
        owner, resource.id, owner, resource.id, version,
    )
    runSql(
        "INSERT OR REPLACE INTO resource(owner,id,book,recordKey,ordinal,version,payload,source) VALUES(?,?,?,?,?,?,?,?)",
        owner, resource.id, resource.bookId, resource.key, resource.resourceIndex, version,
        catalogJson.encodeToString(resource), resource.sourceNodeId,
    )
}

internal fun SQLiteConnection.rebuild(owner: String, books: Set<String>) {
    // Work is proportional to the changed books. Browsing a page never scans all volumes.
    books.chunked(250).forEach { ids ->
        val placeholders = ids.joinToString(",") { "?" }
        val args = ids.toTypedArray()
        runSql("DELETE FROM book_state WHERE owner=? AND book IN ($placeholders)", owner, *args)
        runSql(
            """INSERT INTO book_state(owner,book,resume,progress,lastRead,status,total)
               SELECT owner,book,id,progress,recent,
                   CASE WHEN done=1 THEN 'FINISHED' WHEN started=1 THEN 'READING' ELSE 'UNREAD' END,total
               FROM (
                 SELECT owner,book,id,progress,
                    max(lastRead) OVER w AS recent, min(completed) OVER w AS done,
                    max(progress>0 OR completed) OVER w AS started, count(*) OVER w AS total,
                    row_number() OVER (PARTITION BY book ORDER BY completed,lastRead DESC,
                        ordinal IS NULL,ordinal,CASE WHEN lastRead IS NOT NULL THEN id END DESC,id) AS choice
                 FROM position WHERE owner=? AND book IN ($placeholders) WINDOW w AS (PARTITION BY book)
               ) WHERE choice=1""",
            owner, *args,
        )
    }
}

private fun SQLiteConnection.removeCoverVersions(owner: String, base: String) {
    // Only this endpoint's query string. The range uses the (owner,path) index, including IDs with "_".
    runSql("DELETE FROM cover WHERE owner=? AND path>=? AND path<?", owner, "$base?", "$base@")
}

private fun SQLiteConnection.removeResource(owner: String, id: String) {
    removeCoverVersions(owner, "/api/resources/$id/cover")
    for (table in listOf("reading", "navigation", "available", "shelf_choice")) {
        runSql("DELETE FROM $table WHERE owner=? AND resource=?", owner, id)
    }
    runSql("DELETE FROM resource WHERE owner=? AND id=?", owner, id)
}

private fun SQLiteConnection.removeBook(owner: String, id: String) {
    val prefix = "/api/books/$id"
    runSql("DELETE FROM cover WHERE owner=? AND path>=? AND path<?", owner, "$prefix/", "${prefix}0")
    rows("SELECT id FROM resource WHERE owner=? AND book=?", owner, id) { getText(0) }
        .forEach { removeResource(owner, it) }
    for (table in listOf("facet", "book_state", "member", "node")) {
        runSql("DELETE FROM $table WHERE owner=? AND book=?", owner, id)
    }
    runSql("DELETE FROM book WHERE owner=? AND id=?", owner, id)
}

private fun SQLiteConnection.resetProjection(owner: String) {
    // Local intent, progress outbox and verified originals survive a server index rebuild.
    for (table in listOf(
        "sync", "library", "book", "resource", "reading", "facet", "book_state",
        "navigation", "cover", "shelf", "member", "node", "shelf_sync", "incoming_member",
    )) runSql("DELETE FROM $table WHERE owner=?", owner)
}

internal class CatalogStore(val database: CatalogDatabase) {
    suspend fun purge(namespace: PrivateDataNamespace) = database.write {
        val owner = namespace.owner
        resetProjection(owner)
        for (table in listOf("local_reading", "membership_edit", "available", "preference", "kept_shelf", "shelf_choice")) {
            runSql("DELETE FROM $table WHERE owner=?", owner)
        }
    }

    suspend fun cursor(namespace: PrivateDataNamespace): CatalogCursor =
        database.read { checkpoint(namespace.owner) }

    suspend fun apply(namespace: PrivateDataNamespace, previous: CatalogCursor, page: CatalogPage): Boolean {
        require(page.matches(namespace))
        page.validate(previous)
        val owner = namespace.owner
        return database.write {
            check(previous == checkpoint(owner)) { "Stale catalog response" }
            if (page.reset) resetProjection(owner)
            var changed = page.changes || !previous.ready
            val touched = mutableSetOf<String>()
            page.libraries?.let { libraries ->
                val old = rows("SELECT id,name FROM library WHERE owner=? ORDER BY ordinal", owner) {
                    CatalogLibrary(getText(0), getText(1))
                }
                if (old != libraries) {
                    changed = true
                    runSql("DELETE FROM library WHERE owner=?", owner)
                    libraries.forEachIndexed { index, library ->
                        runSql("INSERT INTO library VALUES(?,?,?,?)", owner, library.id, library.name, index)
                    }
                }
            }
            page.removedBooks.forEach { key ->
                rows("SELECT id FROM book WHERE owner=? AND recordKey=?", owner, key) { getText(0) }
                    .forEach { removeBook(owner, it) }
            }
            page.removedResources.forEach { key ->
                rows("SELECT id,book FROM resource WHERE owner=? AND recordKey=?", owner, key) {
                    getText(0) to getText(1)
                }.forEach { (id, book) -> removeResource(owner, id); touched += book }
            }
            page.books.forEach { saveBook(owner, it) }
            page.nodes.forEach { node ->
                runSql(
                    "INSERT OR REPLACE INTO node VALUES(?,?,?,?,?)",
                    owner, node.bookId, node.id, node.parentId, catalogJson.encodeToString(node),
                )
            }
            page.resources.forEach {
                touched += it.bookId
                touched += bookForResource(owner, it.id)
                saveResource(owner, it)
            }
            page.reading.forEach {
                touched += bookForResource(owner, it.resourceId)
                runSql(
                    """INSERT OR REPLACE INTO reading(
                         owner,resource,revision,progress,completed,lastRead,chapter,mutation
                       ) VALUES(?,?,?,?,?,?,?,?)""",
                    owner, it.resourceId, it.revision, it.progress, it.completed, it.lastReadAt.timestamp(), it.chapter,
                    it.mutationId,
                )
            }
            if (!page.more && (!previous.ready || page.reset)) {
                rows("SELECT id FROM book WHERE owner=? AND recordKey IS NULL", owner) { getText(0) }
                    .forEach { removeBook(owner, it) }
                rows("SELECT id,book FROM resource WHERE owner=? AND recordKey IS NULL", owner) {
                    getText(0) to getText(1)
                }.forEach { (id, book) -> removeResource(owner, id); touched += book }
            }
            rebuild(owner, touched)
            runSql(
                "INSERT OR REPLACE INTO sync(owner,scope,cursor,boundary,ready,shelvesDirty,succeeded) VALUES(?,?,?,?,?,?,?)",
                owner, page.scope, page.cursor, page.until.takeIf { page.more },
                !page.more || (previous.ready && !page.reset),
                when {
                    page.shelvesChanged || page.reset || previous.shelvesDirty == ALL_SHELVES -> ALL_SHELVES
                    page.changes && rows("SELECT 1 FROM shelf WHERE owner=? AND smart=1 LIMIT 1", owner) { true }.isNotEmpty() ->
                        SMART_SHELVES
                    else -> previous.shelvesDirty
                },
                when {
                    !page.more -> kotlin.time.Clock.System.now().toEpochMilliseconds()
                    page.reset -> 0L
                    else -> previous.lastCatalogSync
                },
            )
            changed
        }
    }

    suspend fun downloads(namespace: PrivateDataNamespace, records: List<DownloadTask>): Pair<Boolean, OfflineCopies> {
        val owner = namespace.owner
        val tasks = records.filter { it.descriptor.identity.namespace == namespace.toDownloadNamespace() }
        val valid = tasks.filter { it.artifact != null }.sortedByDescending { it.artifact?.completedAtEpochMillis }
        return database.write {
            val before = rows("SELECT resource FROM available WHERE owner=?", owner) { getText(0) }.toSet()
            val ready = checkpoint(owner).ready
            val after = mutableSetOf<String>()
            val outdatedTasks = mutableSetOf<String>()
            val touched = mutableSetOf<String>()
            valid.forEach { task ->
                val item = checkNotNull(task.artifact)
                val id = item.identity
                val descriptor = item.descriptor
                val resource = findResource(owner, id.resourceId)
                if (resource == null && ready) return@forEach
                if (resource != null && !resource.matches(item)) {
                    outdatedTasks += task.id
                    return@forEach
                }
                if (id.resourceId in after) return@forEach
                if (resource == null) {
                    // Bridge upgrades when the phone already has downloads but has never synchronized.
                    if (rows("SELECT 1 FROM book WHERE owner=? AND id=?", owner, id.bookId) { true }.isEmpty()) {
                        saveBook(
                            owner,
                            CatalogBook(
                                id.bookId, descriptor.bookTitle, descriptor.bookAuthor,
                                descriptor.coverApiPath.orEmpty(), sourceNodeId = localRoot(id.bookId),
                                createdAt = item.completedAtEpochMillis.instant(),
                            ),
                        )
                    }
                    saveResource(
                        owner,
                        ResourceWire(
                            id = id.resourceId, bookId = id.bookId, sourceNodeId = id.resourceId,
                            title = descriptor.resourceTitle, resourceIndex = descriptor.resourceIndex,
                            format = descriptor.format, readerType = descriptor.readerType.name.lowercase(),
                            sizeBytes = descriptor.totalBytes, coverUrl = descriptor.coverApiPath.orEmpty(),
                        ),
                    )
                    touched += id.bookId
                }
                after += id.resourceId
                if (id.resourceId !in before) {
                    runSql("DELETE FROM shelf_choice WHERE owner=? AND resource=?", owner, id.resourceId)
                    runSql("INSERT OR REPLACE INTO available VALUES(?,?,?)", owner, id.resourceId, id.bookId)
                    runSql("UPDATE reading SET prepared=0 WHERE owner=? AND resource=?", owner, id.resourceId)
                }
            }
            for (missing in before - after) {
                runSql("DELETE FROM available WHERE owner=? AND resource=?", owner, missing)
                if (!ready) {
                    val resource = findResource(owner, missing)
                    if (resource != null && resource.key == null) {
                        removeResource(owner, missing)
                        touched += resource.bookId
                        runSql(
                            """DELETE FROM book WHERE owner=? AND id=? AND recordKey IS NULL AND NOT EXISTS
                               (SELECT 1 FROM resource WHERE owner=? AND book=?)""",
                            owner, resource.bookId, owner, resource.bookId,
                        )
                    }
                }
            }
            rebuild(owner, touched)
            (before != after || touched.isNotEmpty()) to copySummary(owner, tasks, after, outdatedTasks)
        }
    }

    suspend fun presentations(
        namespace: PrivateDataNamespace,
        pending: List<ReaderPositionPresentationSnapshot>,
        existing: List<ReaderPositionPresentationSnapshot>,
    ): Boolean {
        val owner = namespace.owner
        return database.write {
            val snapshots = if (existing.isEmpty()) pending else {
                // A catalog page may have arrived while the native store was being read.
                val baselines = localPositionBaselines(owner)
                (pending + existing.filter { baselines[it.resourceId]?.accepts(it) == true }).distinctBy { it.resourceId }
            }
            val before = rows("SELECT resource,lastRead FROM local_reading WHERE owner=?", owner) {
                getText(0) to getLong(1)
            }.toMap()
            if (before == snapshots.associate { it.resourceId to it.capturedAtEpochMillis }) return@write false
            val touched = snapshots.mapTo(mutableSetOf()) { it.bookId }
            before.keys.forEach { touched += bookForResource(owner, it) }
            runSql("DELETE FROM local_reading WHERE owner=?", owner)
            snapshots.forEach {
                runSql(
                    "INSERT OR REPLACE INTO local_reading VALUES(?,?,?,?,?)",
                    owner, it.resourceId, it.presentation.displayPercent, it.capturedAtEpochMillis,
                    it.presentation.chapter?.title,
                )
            }
            rebuild(owner, touched)
            true
        }
    }

    suspend fun missingCovers(owner: String): List<String> = database.read {
        // A download may never have appeared on screen. Keep its book and volume thumbnails available.
        val paths = rows(
            """SELECT b.cover FROM book b JOIN available a ON b.owner=a.owner AND b.id=a.book
               WHERE a.owner=?
               UNION
               SELECT json_extract(r.payload,'$.coverUrl') FROM resource r
               JOIN available a ON a.owner=r.owner AND a.resource=r.id WHERE a.owner=?""",
            owner, owner,
        ) { textOrNull(0) }.filterNotNull().filter(::hasVersionedCover).map(::smallCoverRequestPath).distinct()
        paths.chunked(250).flatMap { batch ->
            val keys = batch.joinToString(",") { "?" }
            val saved = rows("SELECT path FROM cover WHERE owner=? AND path IN ($keys)", owner, *batch.toTypedArray()) {
                getText(0)
            }.toHashSet()
            batch.filterNot { it in saved }
        }
    }

    suspend fun cover(owner: String, path: String): AuthenticatedCover? = database.read {
        rows(
            "SELECT data,mime,etag FROM cover WHERE owner=? AND path=?", owner, smallCoverRequestPath(path),
        ) { AuthenticatedCover(getBlob(0), textOrNull(1), textOrNull(2)) }.firstOrNull()
    }

    suspend fun saveCover(owner: String, path: String, cover: AuthenticatedCover) {
        if (cover.notModified || cover.bytes.isEmpty()) return
        database.write {
            val small = smallCoverRequestPath(path)
            if (hasVersionedCover(small)) removeCoverVersions(owner, small.substringBefore('?'))
            runSql(
                "INSERT OR REPLACE INTO cover VALUES(?,?,?,?,?)",
                owner, small, cover.mimeType, cover.etag, cover.bytes,
            )
        }
    }
}

internal fun SQLiteConnection.bookForResource(owner: String, id: String): List<String> =
    rows("SELECT book FROM resource WHERE owner=? AND id=?", owner, id) { getText(0) }

internal fun SQLiteConnection.findResource(owner: String, id: String): ResourceWire? =
    rows("SELECT payload FROM resource WHERE owner=? AND id=?", owner, id) {
        catalogJson.decodeFromString<ResourceWire>(getText(0))
    }.firstOrNull()

internal fun ResourceWire.matches(file: CompletedDownloadArtifact): Boolean {
    val descriptor = file.descriptor
    if (id != file.identity.resourceId || bookId != file.identity.bookId ||
        !format.equals(descriptor.format, ignoreCase = true)
    ) return false
    if (key == null) return true
    val members = descriptor.bundleMembers
    if (assetId != null && assetId != file.identity.assetId) return false
    if (assetCount != null && assetCount != members.size) return false
    if (sizeBytes > 0 && sizeBytes != file.verifiedBytes) return false
    val modified = members.mapNotNull { it.source.sourceModifiedAtMillis }.maxOrNull()
    return modifiedMs == null || modified == null || modifiedMs == modified
}
