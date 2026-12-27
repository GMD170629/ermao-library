package com.ermao.library.features.reader.application

import com.ermao.library.shared.modules.reader.ReaderJump
import com.ermao.library.shared.modules.reader.ReaderNavigationResult
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.shared.modules.reader.ReaderVisitState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

internal enum class ReaderDirectory { Chapters, Pages, Illustrations, Tables, Audio, Video, Volumes }

internal data class ReaderFootnoteLink(val title: String, val href: String)
internal data class ReaderFootnote(val text: String, val href: String, val links: List<ReaderFootnoteLink>)

internal interface ReaderTextNavigation {
    val visit: StateFlow<ReaderVisitState>
    val quickReturns: Flow<suspend () -> Boolean>
    val footnote: StateFlow<ReaderFootnote?>
    val visited: StateFlow<Set<String>>
    val directories: Map<ReaderDirectory, List<ReaderTocNode>>
    val endReached: StateFlow<Boolean>

    suspend fun awaitFirstPage(): Boolean
    suspend fun consult(entry: ReaderTocEntry): ReaderNavigationResult
    suspend fun travel(kind: ReaderJump): Boolean
    suspend fun continueHere(): Boolean
    fun closeFootnote()
    suspend fun followFootnote(href: String): Boolean
}
