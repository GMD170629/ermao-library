package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import com.ermao.library.shared.modules.library.BookContentEntry
import com.ermao.library.shared.modules.library.BookContentSort
import com.ermao.library.shared.modules.library.BookContentsPage
import com.ermao.library.shared.modules.library.BookContentsQuery
import com.ermao.library.shared.modules.library.BookDetailQuery
import com.ermao.library.shared.modules.library.BookResourcePage
import com.ermao.library.shared.modules.library.BookResourcePageQuery
import com.ermao.library.shared.modules.library.domain.BookDetailSummary
import com.ermao.library.shared.modules.library.domain.FacetKind
import com.ermao.library.shared.modules.library.domain.Resource
import com.ermao.library.shared.modules.library.infrastructure.ResourceWire
import com.ermao.library.shared.modules.library.infrastructure.toDomain

internal fun SQLiteConnection.volumeRows(
    owner: String,
    book: String,
    ids: Set<String>? = null,
    page: BookResourcePageQuery? = null,
): List<ResourceWire> {
    if (ids != null && ids.isEmpty()) return emptyList()
    val filter = if (ids == null) "" else " AND r.id IN (${ids.joinToString(",") { "?" }})"
    val limit = if (page == null) "" else " LIMIT ? OFFSET ?"
    val bounds = page?.let { arrayOf<Any>(it.pageSize, (it.page - 1L) * it.pageSize) } ?: emptyArray()
    return rows(
        """SELECT r.payload,p.progress,p.completed,p.lastRead
           FROM resource r JOIN position p ON p.owner=r.owner AND p.id=r.id
           WHERE r.owner=? AND r.book=?$filter
           ORDER BY r.ordinal IS NULL,r.ordinal,r.id$limit""",
        owner, book, *ids.orEmpty().toTypedArray(), *bounds,
    ) {
        catalogJson.decodeFromString<ResourceWire>(getText(0)).copy(
            progress = getDouble(1), resourceCompleted = getInt(2) != 0, lastReadAt = longOrNull(3).instant(),
        )
    }
}

internal fun SQLiteConnection.volumes(
    owner: String, book: String, ids: Set<String>? = null, page: BookResourcePageQuery? = null,
): List<Resource> = volumeRows(owner, book, ids, page).map { it.toDomain() }

internal fun SQLiteConnection.resourcePage(owner: String, query: BookResourcePageQuery): BookResourcePage? {
    val count = rows(
        "SELECT coalesce(s.total,0) FROM $summaries WHERE b.owner=? AND b.id=?", owner, query.bookId,
    ) { getInt(0) }.firstOrNull() ?: return null
    return BookResourcePage(
        query.bookId, volumes(owner, query.bookId, page = query), query.page, query.pageSize,
        count, pages(count, query.pageSize),
    )
}

internal fun SQLiteConnection.bookDetail(owner: String, query: BookDetailQuery): BookDetailSummary? {
    val book = rows(
        "SELECT $summaryColumns,s.resume FROM $summaries WHERE b.owner=? AND b.id=?", owner, query.bookId,
    ) {
        val data = catalogJson.decodeFromString<CatalogBook>(getText(0))
        val facets = data.facets.map { it.toDomain() }
        BookDetailSummary(
            id = data.id, sourceNodeId = data.sourceNodeId, title = data.title, author = data.author,
            description = data.description, tags = facets.filter { it.kind == FacetKind.Tag }.map { it.name },
            seriesName = data.seriesName, seriesIndex = data.seriesIndex,
            seriesFacet = facets.firstOrNull { it.kind == FacetKind.Series },
            authorFacets = facets.filter { it.kind == FacetKind.Author },
            coverStatus = data.coverStatus, coverUrl = data.coverUrl,
            continueResourceId = textOrNull(3), continueResourceProgress = getDouble(1),
            completed = getText(2) == "FINISHED", resources = emptyList(),
            metadataPending = data.metadataPending, metadataState = data.metadataState,
            externalEntries = data.externalEntries.map { it.toDomain() },
        )
    }.firstOrNull() ?: return null
    val first = volumes(owner, query.bookId, page = BookResourcePageQuery(query.bookId, 1))
    val missing = setOfNotNull(query.resourceId, book.continueResourceId) - first.map { it.id }.toSet()
    return book.copy(resources = first + volumes(owner, query.bookId, missing))
}

private data class Branch(
    val node: CatalogNode,
    var resource: String? = null,
    var representative: String? = null,
    var hasChildren: Boolean = false,
) {
    fun entry(): BookContentEntry = BookContentEntry(
        node.id, node.parentId, node.name, node.title?.takeIf(String::isNotBlank) ?: node.name,
        node.description, if (node.physicalKind == "DIRECTORY") "FOLDER" else "FILE",
        node.physicalKind, node.sizeBytes, node.observedAt, hasChildren, resource,
        representative ?: resource, node.coverUrl.takeIf(String::isNotEmpty),
    )
}

private fun BookContentSort.order(): Comparator<Branch> {
    val primary = when (this) {
        BookContentSort.NameAscending -> compareBy<Branch> { it.node.name.lowercase() }
        BookContentSort.NameDescending -> compareByDescending { it.node.name.lowercase() }
        BookContentSort.UpdatedDescending -> compareByDescending { it.node.observedAt }
        BookContentSort.UpdatedAscending -> compareBy { it.node.observedAt }
        BookContentSort.TypeAscending -> compareBy { it.node.physicalKind }
        BookContentSort.SizeDescending -> compareByDescending { it.node.sizeBytes ?: 0L }
    }
    return compareBy<Branch> { it.node.physicalKind != "DIRECTORY" }.then(primary)
        .thenBy { it.node.name.lowercase() }.thenBy { it.node.id }
}

internal fun localRoot(bookId: String) = "local:$bookId"

/** Only paths ending at a currently visible resource participate, even during a paged move or deletion. */
internal fun SQLiteConnection.contents(owner: String, query: BookContentsQuery): BookContentsPage? {
    val book = rows("SELECT payload FROM book WHERE owner=? AND id=?", owner, query.bookId) {
        catalogJson.decodeFromString<CatalogBook>(getText(0))
    }.firstOrNull() ?: return null
    val tree = rows("SELECT payload FROM node WHERE owner=? AND book=?", owner, book.id) {
        Branch(catalogJson.decodeFromString<CatalogNode>(getText(0)))
    }.associateByTo(mutableMapOf()) { it.node.id }
    val resources = rows("SELECT id,source FROM resource WHERE owner=? AND book=?", owner, book.id) {
        getText(0) to textOrNull(1)
    }
    if (book.key == null) {
        // An upgrade can start disconnected. A local collection represents files without a synced tree.
        val root = CatalogNode(book.id, localRoot(book.id), null, book.title, "DIRECTORY", observedAt = "")
        tree[root.id] = Branch(root)
        volumes(owner, book.id).forEach { file ->
            tree[file.id] = Branch(
                CatalogNode(
                    book.id, file.id, root.id, file.title, "REGULAR_FILE",
                    observedAt = "", sizeBytes = file.sizeBytes, coverUrl = file.coverUrl,
                ),
            )
        }
    }
    val root = tree[if (book.key == null) localRoot(book.id) else book.sourceNodeId] ?: return null
    val current = query.sourceNodeId?.let { tree[it] ?: return null } ?: root
    fun lineage(start: Branch): List<Branch> {
        val path = mutableListOf<Branch>()
        val seen = mutableSetOf<String>()
        var entry = start
        while (seen.add(entry.node.id)) {
            path += entry
            if (entry === root) return path
            entry = tree[entry.node.parentId] ?: break
        }
        return emptyList()
    }
    val visible = resources.mapNotNull { (id, source) ->
        val path = lineage(tree[source] ?: return@mapNotNull null)
        if (path.isEmpty()) null else Triple(
            id, path, path.asReversed().joinToString("/") { branch -> branch.node.name.lowercase() },
        )
    }.sortedWith(compareBy({ it.third }, { it.first }))
    val ids = mutableListOf<String>()
    for ((id, path) in visible) {
        if (path.first().resource == null) path.first().resource = id
        path.forEachIndexed { index, item ->
            if (item.representative == null) item.representative = id
            if (index > 0) item.hasChildren = true
            if (item === current) ids += id
        }
    }
    if (root.node.physicalKind != "DIRECTORY") {
        if (current !== root) return null
        val node = root.entry()
        return BookContentsPage(
            book.id, null, root.resource, node, listOfNotNull(root.resource), null,
            emptyList(), listOf(node), 1, query.pageSize, 1, 1,
        )
    }
    if (current.node.physicalKind != "DIRECTORY" || (current !== root && ids.isEmpty())) return null
    val path = lineage(current)
    val children = tree.values.filter { it.node.parentId == current.node.id && it.representative != null }
        .sortedWith(query.sort.order())
    val offset = ((query.page - 1L) * query.pageSize).coerceAtMost(children.size.toLong()).toInt()
    return BookContentsPage(
        book.id, current.node.id, current.resource, current.entry(), ids, path.getOrNull(1)?.node?.id,
        path.dropLast(1).asReversed().map(Branch::entry), children.drop(offset).take(query.pageSize).map(Branch::entry),
        query.page, query.pageSize, children.size, pages(children.size, query.pageSize),
    )
}
