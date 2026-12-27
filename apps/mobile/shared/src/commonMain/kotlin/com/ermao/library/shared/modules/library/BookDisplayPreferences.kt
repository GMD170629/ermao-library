package com.ermao.library.shared.modules.library

/** Only explicit display choices survive a visit. Filters and adaptive layout stay in the view. */
data class BookDisplayPreference(val sort: LibrarySort?, val viewMode: LibraryViewMode)

object BookDisplayPreferences {
    fun storageKey(serverIdentity: String, userId: String, authorizationVersion: Long, shelfId: String?): String =
        buildString {
            append("book-display:")
            append(serverIdentity.length).append(':').append(serverIdentity)
            append(userId.length).append(':').append(userId)
            append(':').append(authorizationVersion)
            if (shelfId == null) append(":library") else append(":shelf:").append(shelfId)
        }

    fun encode(sort: LibrarySort?, viewMode: LibraryViewMode): String =
        "${sort?.wireValue.orEmpty()}:${viewMode.name}"

    fun decode(value: String?, shelf: Boolean): BookDisplayPreference {
        val sort = LibrarySort.entries.firstOrNull { it.wireValue == value?.substringBefore(':') }
        val mode = LibraryViewMode.entries.firstOrNull { it.name == value?.substringAfter(':', "") }
        return BookDisplayPreference(
            sort = sort ?: LibrarySort.RecentlyAdded.takeUnless { shelf },
            viewMode = mode ?: LibraryViewMode.Grid,
        )
    }
}
