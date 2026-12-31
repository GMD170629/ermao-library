package com.ermao.library.shared.modules.shelf.application

import com.ermao.library.shared.modules.shelf.domain.BookShelfSelection
import com.ermao.library.shared.modules.shelf.domain.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.domain.ShelfResult

interface ShelfRepository {
    suspend fun loadShelves(
        context: ShelfRequestContext,
        bookId: String,
    ): ShelfResult<BookShelfSelection>

    suspend fun saveMemberships(
        context: ShelfRequestContext,
        selection: BookShelfSelection,
        selectedShelfIds: Set<String>,
    ): ShelfResult<Unit>
}
