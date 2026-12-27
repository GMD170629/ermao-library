package com.ermao.library.shared.modules.shelf.application

import com.ermao.library.shared.modules.library.LibrarySort
import com.ermao.library.shared.modules.library.ReadingStatus
import com.ermao.library.shared.modules.shelf.domain.CreateShelfInput
import com.ermao.library.shared.modules.shelf.domain.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.domain.ShelfCatalogPage
import com.ermao.library.shared.modules.shelf.domain.ShelfRequestContext
import com.ermao.library.shared.modules.shelf.domain.ShelfResult

interface ShelfCatalogRepository {
    suspend fun loadCatalog(context: ShelfRequestContext): ShelfResult<List<ShelfCatalogEntry>>
    /** Null sort preserves the shelf's own order, independently of the reading status filter. */
    suspend fun loadPage(
        context: ShelfRequestContext,
        shelfId: String,
        page: Int,
        sort: LibrarySort? = null,
        status: ReadingStatus? = null,
    ): ShelfResult<ShelfCatalogPage>
    /** Explicit user submission only. No optimistic publication; reload after server acknowledgement. */
    suspend fun createShelf(context: ShelfRequestContext, input: CreateShelfInput): ShelfResult<String>
}
