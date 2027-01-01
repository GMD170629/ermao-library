package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiMethod
import com.ermao.library.shared.core.network.ApiRequest
import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.library.BooksQuery
import com.ermao.library.shared.modules.library.LibraryFilters
import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.ReadingStatus
import com.ermao.library.shared.modules.library.domain.BookSummary
import com.ermao.library.shared.modules.shelf.domain.BookShelfSelection
import com.ermao.library.shared.modules.shelf.domain.CreateShelfInput
import com.ermao.library.shared.modules.shelf.domain.ShelfBookPreview
import com.ermao.library.shared.modules.shelf.domain.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.domain.ShelfCatalogPage
import com.ermao.library.shared.modules.shelf.domain.ShelfError
import com.ermao.library.shared.modules.shelf.domain.ShelfErrorKind
import com.ermao.library.shared.modules.shelf.domain.ShelfKind
import com.ermao.library.shared.modules.shelf.domain.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.domain.ShelfSummary
import com.ermao.library.shared.modules.shelf.infrastructure.toShelfError
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

internal const val ALL_SHELVES = 1
internal const val SMART_SHELVES = 2

@Serializable
internal data class Header(
    val id: String,
    val name: String,
    val description: String? = null,
    val kind: String,
    val collectionIds: List<String>,
    val rulesSupported: Boolean,
) {
    val type: ShelfKind get() = when (kind) {
        "STATIC" -> ShelfKind.Static
        "SMART" -> ShelfKind.Smart
        "COLLECTION" -> ShelfKind.Collection
        else -> error("Unknown shelf kind")
    }

    fun entry(count: Int, preview: List<ShelfBookPreview>) =
        ShelfCatalogEntry(id, name, description, type, count, preview, collectionIds, rulesSupported)
}

@Serializable
private data class ShelfWindow(
    val serverIdentity: String,
    val userId: String,
    val authzVersion: Long,
    val revision: Long,
    val shelves: List<Header>?,
    val members: Map<String, List<String>>,
    val nextBatch: Int?,
    val nextOffset: Long,
)

internal fun SQLiteConnection.hasShelves(owner: String): Boolean =
    rows("SELECT 1 FROM shelf_sync WHERE owner=?", owner) { true }.isNotEmpty()

internal fun SQLiteConnection.headers(owner: String): List<Header> =
    rows("SELECT payload FROM shelf WHERE owner=? ORDER BY ordinal", owner) {
        catalogJson.decodeFromString<Header>(getText(0))
    }

/** Collections contain shelves. Smart membership comes from the last complete server snapshot. */
internal fun SQLiteConnection.memberShelves(owner: String, selected: Set<String>): Set<String> =
    if (selected.isEmpty()) emptySet() else headers(owner).filter {
        it.type != ShelfKind.Collection && (it.id in selected || it.collectionIds.any(selected::contains))
    }.mapTo(mutableSetOf()) { it.id }

/** The server has committed this creation. Let the next screen read it before the next delta arrives. */
internal fun SQLiteConnection.createdShelf(owner: String, id: String, input: CreateShelfInput) {
    if (!hasShelves(owner)) return
    val kind = if (input.kind == ShelfKind.Collection) "COLLECTION" else "STATIC"
    val header = Header(id, input.name.trim(), input.description.trim().ifEmpty { null }, kind, emptyList(), true)
    runSql(
        """INSERT OR IGNORE INTO shelf(owner,id,ordinal,payload,smart)
           SELECT ?,?,coalesce(max(ordinal)+1,0),?,0 FROM shelf WHERE owner=?""",
        owner, id, catalogJson.encodeToString(header), owner,
    )
    if (input.kind == ShelfKind.Collection) {
        val members = input.memberShelfIds.toSet()
        headers(owner).filter { it.id in members && id !in it.collectionIds }.forEach {
            val member = it.copy(collectionIds = it.collectionIds + id)
            runSql("UPDATE shelf SET payload=? WHERE owner=? AND id=?", catalogJson.encodeToString(member), owner, it.id)
        }
    }
}

private fun BookSummary.preview() = ShelfBookPreview(id, title, author, coverUrl, progress)

internal fun SQLiteConnection.shelfCatalog(owner: String): List<ShelfCatalogEntry> {
    val headers = headers(owner)
    val counts = headers.flatMap { it.collectionIds }.groupingBy { it }.eachCount()
    val preview = rows(
        """WITH ranked AS (
              SELECT m.shelf,m.book,m.owner,row_number() OVER (
                  PARTITION BY m.shelf ORDER BY m.ordinal,m.book
              ) AS n,count(*) OVER (PARTITION BY m.shelf) AS total
              FROM effective_member m JOIN book b ON b.owner=m.owner AND b.id=m.book WHERE m.owner=?
           )
           SELECT $summaryColumns,m.shelf,m.total FROM $summaries
           JOIN ranked m ON m.book=b.id AND m.owner=b.owner WHERE m.n<=3 ORDER BY m.shelf,m.n""",
        owner,
    ) { Triple(getText(3), getInt(4), summary().preview()) }.groupBy { it.first }
    return headers.map { header ->
        val items = preview[header.id].orEmpty()
        header.entry(counts[header.id] ?: items.firstOrNull()?.second ?: 0, items.map { it.third })
    }
}

internal fun SQLiteConnection.shelfPage(
    owner: String, id: String, page: Int, sort: LibrarySort?, status: ReadingStatus?,
): ShelfCatalogPage? {
    val header = rows("SELECT payload FROM shelf WHERE owner=? AND id=?", owner, id) {
        catalogJson.decodeFromString<Header>(getText(0))
    }.firstOrNull() ?: return null
    if (header.type == ShelfKind.Collection) {
        val members = shelfCatalog(owner).filter { id in it.collectionIds }
        return ShelfCatalogPage(
            header.entry(members.size, emptyList()), members.drop((page - 1) * 24).take(24), page, pages(members.size, 24),
        )
    }
    val items = books(
        owner, BooksQuery(page = page, sort = sort ?: LibrarySort.RecentlyAdded, filters = LibraryFilters(status)),
        shelf = id, shelfOrder = sort == null,
    )
    return ShelfCatalogPage(
        header.entry(items.total, items.items.map { it.preview() }), emptyList(), page, items.totalPages,
    )
}

internal fun SQLiteConnection.selection(context: ShelfRequestContext, book: String): BookShelfSelection? {
    val owner = context.namespace.owner
    if (rows("SELECT 1 FROM book WHERE owner=? AND id=?", owner, book) { true }.isEmpty()) return null
    val current = rows("SELECT shelf FROM effective_member WHERE owner=? AND book=?", owner, book) { getText(0) }.toSet()
    val personal = headers(owner).filter { it.type == ShelfKind.Static }
    return BookShelfSelection(
        context, book, personal.map { ShelfSummary(it.id, it.name, it.id in current) }, supportsAtomicChanges = true,
    )
}

/** The last complete set remains visible until every page in this generation has been staged. */
internal suspend fun CatalogStore.pullShelves(ns: PrivateDataNamespace, client: ApiClient, mode: Int): ShelfError? {
    val owner = ns.owner
    val smartOnly = mode == SMART_SHELVES && database.read { hasShelves(owner) }
    var batch = if (smartOnly) 1 else 0
    var offset = 0L
    var headers: List<Header>? = null
    var revision: Long? = null
    database.write { runSql("DELETE FROM incoming_member WHERE owner=?", owner) }
    while (true) {
        val response = client.execute(ApiRequest(
            ApiMethod.Get, "/api/mobile/shelves", ShelfWindow.serializer(),
            queryParameters = mapOf("batch" to listOf(batch.toString()), "offset" to listOf(offset.toString())),
        ))
        currentCoroutineContext().ensureActive()
        if (response is ApiResult.Failure) return response.error.toShelfError()
        val page = (response as ApiResult.Success).value
        if (page.serverIdentity != ns.serverIdentity || page.userId != ns.userId ||
            page.authzVersion != ns.authorizationVersion
        ) return ShelfError(ShelfErrorKind.Unauthorized, "SESSION_CHANGED")
        if (revision != null && revision != page.revision) return ShelfError(ShelfErrorKind.Server, "SHELVES_CHANGED")
        revision = page.revision
        if (batch == 0 && offset == 0L) {
            headers = requireNotNull(page.shelves)
            require(headers.distinctBy { it.id }.size == headers.size)
        }
        database.write {
            for ((shelf, books) in page.members) {
                books.forEachIndexed { index, book ->
                    runSql("INSERT INTO incoming_member VALUES(?,?,?,?)", owner, shelf, book, offset + index)
                }
            }
        }
        val next = page.nextBatch ?: break
        require(next > batch || next == batch && page.nextOffset > offset)
        batch = next
        offset = page.nextOffset
    }
    database.write {
        if (smartOnly) {
            runSql(
                "DELETE FROM member WHERE owner=? AND shelf IN (SELECT id FROM shelf WHERE owner=? AND smart=1)",
                owner, owner,
            )
        } else {
            runSql("DELETE FROM member WHERE owner=?", owner)
            runSql("DELETE FROM shelf WHERE owner=?", owner)
            requireNotNull(headers).forEachIndexed { index, item ->
                runSql(
                    "INSERT INTO shelf VALUES(?,?,?,?,?)", owner, item.id, index, catalogJson.encodeToString(item),
                    item.type == ShelfKind.Smart,
                )
            }
            runSql(
                "DELETE FROM kept_shelf WHERE owner=? AND shelf NOT IN (SELECT id FROM shelf WHERE owner=?)",
                owner, owner,
            )
        }
        runSql(
            """INSERT INTO member SELECT m.* FROM incoming_member m
               JOIN shelf s ON s.owner=m.owner AND s.id=m.shelf WHERE m.owner=?""", owner,
        )
        runSql("DELETE FROM incoming_member WHERE owner=?", owner)
        runSql("INSERT OR REPLACE INTO shelf_sync VALUES(?,?)", owner, revision)
        runSql("UPDATE sync SET shelvesDirty=0 WHERE owner=?", owner)
    }
    return null
}
