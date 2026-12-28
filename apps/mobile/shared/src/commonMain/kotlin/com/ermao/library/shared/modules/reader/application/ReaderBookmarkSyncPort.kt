package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.reader.domain.ReaderBookmark
import com.ermao.library.shared.modules.reader.domain.ReaderBookmarkSyncTarget

data class ReaderBookmarkSyncResponse(
    val succeeded: Boolean,
    val bookmarks: List<ReaderBookmark> = emptyList(),
    val failureCode: String? = null,
    val etag: String? = null,
) {
    init {
        require(succeeded == (failureCode == null))
        require(failureCode == null || failureCode.isNotBlank())
    }
}

interface ReaderBookmarkSyncPort {
    val preferences: ReaderPreferenceSyncPort? get() = null
    val notes: ReaderNoteSyncPort? get() = null

    suspend fun load(target: ReaderBookmarkSyncTarget): ReaderBookmarkSyncResponse

    suspend fun replace(
        target: ReaderBookmarkSyncTarget,
        bookmarks: List<ReaderBookmark>,
        ifMatch: String? = null,
    ): ReaderBookmarkSyncResponse
}
