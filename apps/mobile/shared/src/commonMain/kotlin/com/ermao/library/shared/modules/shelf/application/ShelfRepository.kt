package com.ermao.library.shared.modules.shelf.application

import com.ermao.library.shared.modules.shelf.domain.BookShelfSelection
import com.ermao.library.shared.modules.shelf.domain.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.domain.ShelfResult

interface ShelfRepository {
    suspend fun loadShelves(
        context: ShelfRequestContext,
        bookId: String,
    ): ShelfResult<BookShelfSelection>

    suspend fun addBook(context: ShelfRequestContext, shelfId: String, bookId: String): ShelfResult<Unit> {
        val selection = when (val result = loadShelves(context, bookId)) {
            is ShelfResult.Failure -> return result
            is ShelfResult.Content -> result.value
        }
        if (shelfId in selection.initialShelfIds) return ShelfResult.Content(Unit)
        return saveMemberships(context, selection, selection.initialShelfIds + shelfId)
    }

    suspend fun saveMemberships(
        context: ShelfRequestContext,
        selection: BookShelfSelection,
        selectedShelfIds: Set<String>,
    ): ShelfResult<Unit>
}
