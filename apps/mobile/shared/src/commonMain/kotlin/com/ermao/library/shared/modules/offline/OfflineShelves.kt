package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiClientFactory
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.ReadingStatus
import com.ermao.library.shared.modules.shelf.application.ShelfCatalogRepository
import com.ermao.library.shared.modules.shelf.application.ShelfRepository
import com.ermao.library.shared.modules.shelf.domain.BookShelfSelection
import com.ermao.library.shared.modules.shelf.domain.CreateShelfInput
import com.ermao.library.shared.modules.shelf.domain.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.domain.ShelfCatalogPage
import com.ermao.library.shared.modules.shelf.domain.ShelfError
import com.ermao.library.shared.modules.shelf.domain.ShelfErrorKind
import com.ermao.library.shared.modules.shelf.domain.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.domain.ShelfResult
import com.ermao.library.shared.modules.shelf.infrastructure.KtorShelfCatalogRepository
import com.ermao.library.shared.modules.shelf.infrastructure.KtorShelfRepository
import com.ermao.library.shared.modules.shelf.infrastructure.protocolFailure
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.uuid.Uuid

private data class Edit(val shelf: String, val book: String, val selected: Boolean, val token: String)

private fun SQLiteConnection.pendingEdits(owner: String) =
    rows("SELECT shelf,book,selected,token FROM membership_edit WHERE owner=?", owner) {
        Edit(getText(0), getText(1), getInt(2) != 0, getText(3))
    }

private fun SQLiteConnection.confirm(owner: String, edits: List<Edit>, serverIds: Set<String>) {
    for (edit in edits) {
        if (edit.shelf in serverIds) {
            runSql(
                """INSERT OR IGNORE INTO member(owner,shelf,book,ordinal)
                   SELECT ?,?,?,coalesce(max(ordinal)+1,0) FROM member WHERE owner=? AND shelf=?""",
                owner, edit.shelf, edit.book, owner, edit.shelf,
            )
        } else {
            runSql("DELETE FROM member WHERE owner=? AND shelf=? AND book=?", owner, edit.shelf, edit.book)
        }
        // A new tap while the request was in flight always wins over its acknowledgement.
        runSql(
            "DELETE FROM membership_edit WHERE owner=? AND shelf=? AND book=? AND token=?",
            owner, edit.shelf, edit.book, edit.token,
        )
    }
}

internal class OfflineShelves(
    private val library: OfflineLibrary,
    clients: ApiClientFactory,
) : ShelfRepository, ShelfCatalogRepository {
    private val catalog = KtorShelfCatalogRepository(clients)
    private val remote = KtorShelfRepository(clients)
    private val store get() = library.store
    private val db get() = store.database

    private suspend fun <T : Any> read(
        context: ShelfRequestContext,
        online: suspend () -> ShelfResult<T>,
        local: SQLiteConnection.(String) -> T?,
    ): ShelfResult<T> {
        val state = library.currentState
        if (state.namespace != context.namespace || state.server == ServerReachability.SessionChanged) {
            return protocolFailure("SHELF_CONTEXT_CHANGED")
        }
        if (state.server == ServerReachability.Legacy) return online()
        val owner = context.namespace.owner
        val result = db.read {
            if (hasShelves(owner)) {
                local(owner)?.let { ShelfResult.Content(it) }
                    ?: ShelfResult.Failure(ShelfError(ShelfErrorKind.Inaccessible, "SHELF_NOT_AVAILABLE"))
            } else null
        }
        if (result != null) return result
        if (state.offline) return ShelfResult.Failure(ShelfError(ShelfErrorKind.Offline, "SHELVES_NOT_SYNCED"))
        return online()
    }

    override suspend fun loadCatalog(context: ShelfRequestContext): ShelfResult<List<ShelfCatalogEntry>> =
        read(context, { catalog.loadCatalog(context) }) { shelfCatalog(it) }

    override suspend fun loadPage(
        context: ShelfRequestContext, shelfId: String, page: Int, sort: LibrarySort?, status: ReadingStatus?,
    ): ShelfResult<ShelfCatalogPage> =
        read(context, { catalog.loadPage(context, shelfId, page, sort, status) }) {
            shelfPage(it, shelfId, page, sort, status)
        }

    override suspend fun createShelf(context: ShelfRequestContext, input: CreateShelfInput): ShelfResult<String> {
        if (context.namespace != library.currentState.namespace) return protocolFailure("SHELF_CONTEXT_CHANGED")
        val result = catalog.createShelf(context, input)
        if (result is ShelfResult.Content && context.namespace == library.currentState.namespace) {
            if (library.currentState.server != ServerReachability.Legacy) {
                db.write { createdShelf(context.namespace.owner, result.value, input) }
                library.changed(context.namespace)
            }
            library.refresh()
        }
        return result
    }

    override suspend fun loadShelves(context: ShelfRequestContext, bookId: String): ShelfResult<BookShelfSelection> =
        read(context, { remote.loadShelves(context, bookId) }) { selection(context, bookId) }

    override suspend fun saveMemberships(
        context: ShelfRequestContext, selection: BookShelfSelection, selectedShelfIds: Set<String>,
    ): ShelfResult<Unit> {
        val state = library.currentState
        if (context != selection.context || state.namespace != context.namespace ||
            state.server == ServerReachability.SessionChanged
        ) return protocolFailure("SHELF_CONTEXT_CHANGED")
        val owner = context.namespace.owner
        if (state.server == ServerReachability.Legacy || !db.read { hasShelves(owner) }) {
            return remote.saveMemberships(context, selection, selectedShelfIds).also { library.refresh() }
        }
        val changes = selection.changes(selectedShelfIds) ?: return protocolFailure("UNKNOWN_SHELF")
        if (changes.add.isEmpty() && changes.remove.isEmpty()) return ShelfResult.Content(Unit)
        db.write {
            for (id in changes.add + changes.remove) {
                runSql(
                    "INSERT OR REPLACE INTO membership_edit VALUES(?,?,?,?,?)",
                    owner, id, selection.bookId, id in selectedShelfIds, Uuid.random().toString(),
                )
            }
        }
        library.memberships(context.namespace, pending(context.namespace))
        library.changed(context.namespace)
        library.refresh()
        return ShelfResult.Content(Unit)
    }

    suspend fun pending(ns: PrivateDataNamespace): Int = db.read {
        rows("SELECT count(*) FROM membership_edit WHERE owner=?", ns.owner) { getInt(0) }.single()
    }

    suspend fun synchronize(context: ContentRequestContext, client: ApiClient): ShelfError? {
        val ns = context.namespace
        val owner = ns.owner
        val mode = store.cursor(ns).shelvesDirty
        if (mode != 0 || !db.read { hasShelves(owner) }) {
            store.pullShelves(ns, client, mode)?.let { return it }
            library.changed(ns)
        }
        val edits = db.read { pendingEdits(owner) }
        val request = ShelfRequestContext(context.profile, ns)
        for ((book, batch) in edits.groupBy { it.book }) {
            currentCoroutineContext().ensureActive()
            val result = remote.loadShelves(request, book)
            if (result is ShelfResult.Failure) {
                if (result.error.kind != ShelfErrorKind.Inaccessible) return result.error
                db.write { confirm(owner, batch, emptySet()) }
                library.changed(ns)
                continue
            }
            val actual = (result as ShelfResult.Content).value
            val active = actual.shelves.mapTo(mutableSetOf()) { it.id }
            val desired = actual.initialShelfIds.toMutableSet()
            batch.forEach {
                if (it.selected && it.shelf in active) desired.add(it.shelf) else desired.remove(it.shelf)
            }
            if (desired != actual.initialShelfIds) {
                val saved = remote.saveMemberships(request, actual, desired)
                if (saved is ShelfResult.Failure) return saved.error
            }
            currentCoroutineContext().ensureActive()
            db.write { confirm(owner, batch, desired) }
            library.changed(ns)
        }
        if (edits.isNotEmpty()) library.refresh()
        return null
    }
}
