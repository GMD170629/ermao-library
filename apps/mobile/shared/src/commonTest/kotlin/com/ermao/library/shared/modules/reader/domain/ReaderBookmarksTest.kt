package com.ermao.library.shared.modules.reader.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class ReaderBookmarksTest {
    private fun report(href: String, progression: Double): ReaderPositionReport = ReaderPositionReport(
        locator = ReaderOpaqueLocator.parse("{\"href\":\"$href\"}"),
        presentation = ReaderPositionPresentation(
            displayPercent = progression * 100.0,
            totalProgression = progression,
            currentHref = href,
            chapter = ReaderChapterPresentation(href, href, null),
            page = null,
            playback = null,
        ),
    )

    private val first = ReaderBookmark(
        id = "first",
        position = report("chapter-1.xhtml", 0.25),
        label = "Chapter 1",
        createdAt = "2026-08-13T00:00:00Z",
    )
    private val second = ReaderBookmark(
        id = "second",
        position = report("chapter-2.xhtml", 0.5),
        label = "Chapter 2",
        createdAt = "2026-08-13T01:00:00Z",
    )

    @Test
    fun matchesTheTextPositionWithoutDependingOnTheDeviceThatCreatedTheBookmark() {
        val position = first.position.presentation
        assertEquals(true, position.isTextBookmarkAt("chapter-1.xhtml#start", 0.25))
        assertEquals(false, position.isTextBookmarkAt("chapter-2.xhtml", 0.25))
        assertEquals(false, position.isTextBookmarkAt("chapter-1.xhtml", 0.75))
    }

    @Test
    fun pendingEditsOverrideOnlyTheAffectedRemoteEntries() {
        val remote = listOf(first, second)
        val removed = ReaderBookmarkSnapshot(emptyList(), listOf(first.id))
        assertEquals(listOf(second), removed.reconcile(remote).bookmarks)
        val added = ReaderBookmarkSnapshot(listOf(first), listOf(first.id))
        assertEquals(remote, added.reconcile(listOf(second)).bookmarks)
        val confirmed = ReaderBookmarkSnapshot(remote)
        assertEquals(listOf(second), confirmed.reconcile(listOf(second)).bookmarks)
    }

    @Test
    fun oldPendingSnapshotIsACompleteReplacementEvenWhenEmpty() {
        for (entries in listOf(listOf(second), emptyList())) {
            val pending = ReaderBookmarkSnapshot(entries, pendingIds = null)
            assertEquals(pending, pending.reconcile(listOf(first)))
        }
    }

    @Test
    fun bookmarksExposeTheSharedPresentationProjection() {
        assertEquals("chapter-1.xhtml", first.currentHref)
        assertEquals(25.0, first.displayPercent)
    }
}
