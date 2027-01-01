package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import com.ermao.library.shared.modules.library.BooksQuery
import com.ermao.library.shared.modules.library.FacetPage
import com.ermao.library.shared.modules.library.FacetQuery
import com.ermao.library.shared.modules.library.FacetSort
import com.ermao.library.shared.modules.library.GroupingQuery
import com.ermao.library.shared.modules.library.GroupingSummary
import com.ermao.library.shared.modules.library.LibraryOption
import com.ermao.library.shared.modules.library.LibraryPage
import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.LibraryTagOption
import com.ermao.library.shared.modules.library.LibraryTagOptionPage
import com.ermao.library.shared.modules.library.domain.AppliedFacet
import com.ermao.library.shared.modules.library.domain.BookSummary
import com.ermao.library.shared.modules.library.infrastructure.facetKindWire

internal fun pages(count: Int, size: Int): Int = if (count == 0) 1 else (count - 1) / size + 1

internal fun SQLiteConnection.options(owner: String): List<LibraryOption> =
    rows("SELECT id,name FROM library WHERE owner=? ORDER BY ordinal", owner) {
        LibraryOption(getText(0), getText(1))
    }

private const val lastReadOrder = "s.lastRead DESC,b.added DESC,b.id DESC"

internal fun SQLiteConnection.books(
    owner: String,
    query: BooksQuery,
    facet: FacetQuery? = null,
    shelf: String? = null,
    shelfOrder: Boolean = false,
): LibraryPage<BookSummary> {
    val args = mutableListOf<Any>(owner)
    val from = if (shelf == null) summaries else
        "$summaries JOIN effective_member m ON m.owner=b.owner AND m.book=b.id"
    val where = buildString {
        append("b.owner=?")
        if (shelf != null) {
            append(" AND m.shelf=?")
            args += shelf
        }
        if (query.query.isNotBlank()) {
            append(" AND instr(b.search,?)>0")
            args += query.query.trim().lowercase()
        }
        query.libraryId?.takeIf(String::isNotBlank)?.let {
            append(" AND b.library=?")
            args += it
        }
        query.filters.readingStatus?.let {
            append(" AND coalesce(s.status,'UNREAD')=?")
            args += it.wireValue
        }
        if (query.filters.downloadedOnly) append(" AND $downloaded")
        if (facet != null) {
            append(" AND EXISTS(SELECT 1 FROM facet f WHERE f.owner=b.owner AND f.book=b.id AND f.kind=? AND f.id=?)")
            args += facetKindWire(facet.kind)
            args += facet.facetId
        }
    }
    val order = if (shelfOrder) "m.ordinal,b.id" else when (facet?.sort) {
        FacetSort.SeriesIndex -> "b.seriesIndex IS NULL,b.seriesIndex,b.title,b.id"
        FacetSort.RecentlyRead -> lastReadOrder
        null -> when (query.sort) {
            LibrarySort.RecentlyAdded -> "b.added DESC,b.id DESC"
            LibrarySort.RecentlyRead -> lastReadOrder
            LibrarySort.Title -> "b.title,b.id"
            LibrarySort.Author -> "b.author,b.title,b.id"
        }
    }
    val count = rows("SELECT count(*) FROM $from WHERE $where", *args.toTypedArray()) { getInt(0) }.single()
    val page = rows(
        "SELECT $summaryColumns FROM $from WHERE $where ORDER BY $order LIMIT ? OFFSET ?",
        *args.toTypedArray(), query.pageSize, (query.page - 1L) * query.pageSize,
    ) { summary() }
    return LibraryPage(page, query.page, query.pageSize, count, pages(count, query.pageSize))
}

internal fun SQLiteConnection.facet(owner: String, query: FacetQuery): FacetPage? {
    val name = rows(
        "SELECT name FROM facet WHERE owner=? AND kind=? AND id=? LIMIT 1",
        owner, facetKindWire(query.kind), query.facetId,
    ) { getText(0) }.firstOrNull() ?: return null
    return FacetPage(
        AppliedFacet(query.facetId, query.kind, name),
        books(owner, BooksQuery(page = query.page, pageSize = query.pageSize), query),
    )
}

internal fun SQLiteConnection.tags(owner: String, query: String, limit: Int): LibraryTagOptionPage {
    val items = rows(
        """SELECT name,count(*) FROM facet WHERE owner=? AND kind='TAG' AND instr(search,?)>0
           GROUP BY id ORDER BY count(*) DESC, search, id LIMIT ?""",
        owner, query.trim().lowercase(), limit + 1,
    ) { LibraryTagOption(getText(0), getText(0), getInt(1)) }
    return LibraryTagOptionPage(items.take(limit), items.size > limit, indexReady = true)
}

internal fun SQLiteConnection.groups(owner: String, query: GroupingQuery): LibraryPage<GroupingSummary> {
    val kind = facetKindWire(query.kind)
    val term = query.query.trim().lowercase()
    val count = rows(
        "SELECT count(DISTINCT id) FROM facet WHERE owner=? AND kind=? AND instr(search,?)>0", owner, kind, term,
    ) { getInt(0) }.single()
    val matches = rows(
        """SELECT f.id,f.name,count(*),max(b.added) FROM facet f
           JOIN book b ON b.owner=f.owner AND b.id=f.book
           WHERE f.owner=? AND f.kind=? AND instr(f.search,?)>0
           GROUP BY f.id ORDER BY f.search,f.id LIMIT ? OFFSET ?""",
        owner, kind, term, query.pageSize, (query.page - 1L) * query.pageSize,
    ) { GroupingSummary(getText(0), getText(1), getInt(2), longOrNull(3).instant().orEmpty(), emptyList()) }
    val previews = if (matches.isEmpty()) emptyMap() else rows(
        """SELECT payload,progress,status,groupId FROM (
            SELECT b.payload,coalesce(s.progress,0) AS progress,coalesce(s.status,'UNREAD') AS status,f.id AS groupId,
                   row_number() OVER(PARTITION BY f.id ORDER BY b.added DESC,b.id) AS rank
            FROM facet f JOIN book b ON b.owner=f.owner AND b.id=f.book
            LEFT JOIN book_state s ON s.owner=b.owner AND s.book=b.id
            WHERE f.owner=? AND f.kind=? AND f.id IN (${matches.joinToString(",") { "?" }})
        ) WHERE rank<=3 ORDER BY groupId,rank""",
        owner, kind, *matches.map { it.id }.toTypedArray(),
    ) { getText(3) to summary() }.groupBy({ it.first }, { it.second })
    return LibraryPage(
        matches.map { it.copy(representativeBooks = previews[it.id].orEmpty()) },
        query.page, query.pageSize, count, pages(count, query.pageSize),
    )
}
