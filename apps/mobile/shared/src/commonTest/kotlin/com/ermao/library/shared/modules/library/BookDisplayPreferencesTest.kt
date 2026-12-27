package com.ermao.library.shared.modules.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class BookDisplayPreferencesTest {
    @Test fun shelvesKeepTheirOwnDefaultOrderAndHaveIndependentSavedViews() {
        val preferences = BookDisplayPreferences
        val library = preferences.storageKey("server", "reader", 1, null)
        val first = preferences.storageKey("server", "reader", 1, "one")
        val second = preferences.storageKey("server", "reader", 1, "two")
        assertNotEquals(first, preferences.storageKey("other", "reader", 1, "one"))
        assertNotEquals(first, preferences.storageKey("server", "other", 1, "one"))
        assertNotEquals(first, preferences.storageKey("server", "reader", 2, "one"))
        val values = mapOf(
            first to preferences.encode(LibrarySort.Author, LibraryViewMode.List),
            second to preferences.encode(null, LibraryViewMode.Grid),
        )
        assertEquals(BookDisplayPreference(LibrarySort.RecentlyAdded, LibraryViewMode.Grid), preferences.decode(values[library], false))
        assertEquals(BookDisplayPreference(LibrarySort.Author, LibraryViewMode.List), preferences.decode(values[first], true))
        assertEquals(BookDisplayPreference(null, LibraryViewMode.Grid), preferences.decode(values[second], true))
        assertEquals(BookDisplayPreference(null, LibraryViewMode.Grid), preferences.decode("stale", true))
    }
}
