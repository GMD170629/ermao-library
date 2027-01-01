package com.ermao.library.shared.modules.reader.domain

data class ReaderSyncNamespace(
    val serverIdentity: String,
    val userId: String,
    val authorizationVersion: Long,
) {
    init {
        require(serverIdentity.isNotBlank()) { "Reader sync server identity is blank" }
        require(userId.isNotBlank()) { "Reader sync user identity is blank" }
        require(authorizationVersion >= 0) { "Reader sync authorization version is negative" }
    }

    val stableKey: String
        get() = lengthPrefixed(serverIdentity, userId, authorizationVersion.toString())
}

/** Stable local identity. Authorization changes do not erase an exact location. */
data class ReaderLocalProgressIdentity(
    val namespace: ReaderSyncNamespace,
    val clientId: String,
    val bookId: String,
    val resourceId: String,
) {
    init {
        require(clientId.isNotBlank()) { "Reader local client id is blank" }
        require(bookId.isNotBlank()) { "Reader local book id is blank" }
        require(resourceId.isNotBlank()) { "Reader local resource id is blank" }
    }

    val clientStoragePrefix: String
        get() = clientProgressPrefix(namespace, clientId)

    val bookStoragePrefix: String
        get() = clientStoragePrefix + lengthPrefixed(bookId)

    val stableKey: String
        get() = bookStoragePrefix + lengthPrefixed(resourceId)

}

data class ReaderProgressSyncTarget(
    val namespace: ReaderSyncNamespace,
    val bookId: String,
    val resourceId: String,
    val sourceFormat: ReaderFormat,
) {
    init {
        require(bookId.isNotBlank()) { "Reader sync book id is blank" }
        require(resourceId.isNotBlank()) { "Reader sync resource id is blank" }
    }

    val slotKey: String
        get() = lengthPrefixed(namespace.stableKey, resourceId)
}

internal fun clientProgressPrefix(namespace: ReaderSyncNamespace, clientId: String): String =
    lengthPrefixed(namespace.serverIdentity, namespace.userId, clientId)

fun decodeOwnerSuffix(value: String): Pair<String, String>? {
    fun read(start: Int): Pair<String, Int>? {
        val separator = value.indexOf(':', start)
        if (separator <= start) return null
        val length = value.substring(start, separator).toIntOrNull() ?: return null
        if (length !in 1..(value.length - separator - 1)) return null
        val end = separator + 1 + length
        return value.substring(separator + 1, end) to end
    }
    val book = read(0) ?: return null
    val resource = read(book.second) ?: return null
    return (book.first to resource.first).takeIf { resource.second == value.length }
}

private fun lengthPrefixed(vararg values: String): String = buildString {
    values.forEach { value ->
        append(value.length)
        append(':')
        append(value)
    }
}
