package com.ermao.library.shared.modules.shelf.domain

import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.servers.domain.ServerProfile

data class ShelfRequestContext(
    val profile: ServerProfile,
    val namespace: PrivateDataNamespace,
) {
    init {
        require(profile.serverIdentity == namespace.serverIdentity)
    }
}

enum class ShelfKind { Static, Smart, Collection }

data class ShelfSummary(
    val id: String,
    val name: String,
    val containsBook: Boolean,
)

/** Only editable, personal shelves belong to this book's selection. */
data class BookShelfSelection(
    val context: ShelfRequestContext,
    val bookId: String,
    val shelves: List<ShelfSummary>,
    val supportsAtomicChanges: Boolean,
) {
    val initialShelfIds: Set<String> = shelves.filter(ShelfSummary::containsBook).mapTo(mutableSetOf(), ShelfSummary::id)

    internal fun changes(selectedShelfIds: Set<String>): BookShelfChanges? {
        if (!shelves.mapTo(mutableSetOf(), ShelfSummary::id).containsAll(selectedShelfIds)) return null
        return BookShelfChanges(
            add = shelves.filter { !it.containsBook && it.id in selectedShelfIds }.map(ShelfSummary::id),
            remove = shelves.filter { it.containsBook && it.id !in selectedShelfIds }.map(ShelfSummary::id),
        )
    }
}

internal data class BookShelfChanges(val add: List<String>, val remove: List<String>)

enum class ShelfErrorKind {
    Unauthorized,
    Offline,
    Inaccessible,
    InvalidRequest,
    Server,
    Protocol,
}

data class ShelfError(val kind: ShelfErrorKind, val code: String)

sealed interface ShelfResult<out T> {
    data class Content<T>(val value: T) : ShelfResult<T>
    data class Failure(val error: ShelfError) : ShelfResult<Nothing>
}
