package com.ermao.library.features.reader.infrastructure

import android.content.Context
import androidx.core.content.edit
import com.ermao.library.shared.createAndroidReaderBookmarkSyncPort
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.reader.ReaderNoteShelf
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal data class AndroidReaderBookmarkRecord(
    val id: String,
    val positionJson: String,
    val label: String,
    val createdAt: String,
)

internal data class AndroidReaderBookmarkState(
    val bookmarks: List<AndroidReaderBookmarkRecord> = emptyList(),
    val pending: List<AndroidReaderBookmarkRecord>? = null,
)

internal class AndroidReaderBookmarkStore(
    context: Context,
    namespace: ReaderSyncNamespace,
    resourceId: String,
) {
    private val preferences = context.getSharedPreferences(
        "reader_bookmarks_v5_${sha256(readerAccountStorageKey(namespace))}",
        Context.MODE_PRIVATE,
    )
    val notes = AndroidReaderNoteStorage(context, namespace)

    private val key = listOf(namespace.stableKey, resourceId)
        .joinToString("\u0000")
        .sha256()

    fun visited(edition: String): Set<String> =
        preferences.getStringSet("$key:visited:$edition", emptySet()).orEmpty().toSet()

    fun saveVisited(edition: String, chapters: Set<String>) {
        preferences.edit { putStringSet("$key:visited:$edition", chapters) }
    }

    fun load(): AndroidReaderBookmarkState {
        val stored = try {
            preferences.getString(key, null)
        } catch (_: ClassCastException) {
            // An incompatible preference is neither a bookmark nor an empty replacement.
            null
        }
        return stored?.let(::decode) ?: AndroidReaderBookmarkState()
    }

    fun save(state: AndroidReaderBookmarkState) {
        val encodedState = encode(state)
        preferences.edit(commit = true) { putString(key, encodedState) }
        check(preferences.getString(key, null) == encodedState) {
            "Unable to atomically save reader bookmarks"
        }
    }

    private fun encode(state: AndroidReaderBookmarkState): String = JSONObject()
        .put("bookmarks", records(state.bookmarks))
        .put("pending", state.pending?.let(::records) ?: JSONObject.NULL)
        .toString()

    private fun decode(raw: String): AndroidReaderBookmarkState = runCatching {
        val root = JSONObject(raw)
        AndroidReaderBookmarkState(
            bookmarks = parseRecords(root.optJSONArray("bookmarks")),
            pending = root.optJSONArray("pending")?.let { array ->
                parseRecords(array).takeIf { it.size == array.length() }
            },
        )
    }.getOrDefault(AndroidReaderBookmarkState())

    private fun records(values: List<AndroidReaderBookmarkRecord>) = JSONArray().apply {
        values.forEach { value ->
            put(JSONObject()
                .put("id", value.id)
                .put("position", JSONObject(value.positionJson))
                .put("label", value.label)
                .put("createdAt", value.createdAt))
        }
    }

    private fun parseRecords(array: JSONArray?): List<AndroidReaderBookmarkRecord> = buildList {
        if (array == null) return@buildList
        repeat(array.length()) { index ->
            val item = array.optJSONObject(index) ?: return@repeat
            val id = item.opt("id") as? String ?: return@repeat
            val label = item.opt("label") as? String ?: return@repeat
            val createdAt = item.opt("createdAt") as? String ?: return@repeat
            val position = item.optJSONObject("position")?.toString() ?: return@repeat
            add(AndroidReaderBookmarkRecord(
                id = id,
                positionJson = position,
                label = label,
                createdAt = createdAt,
            ))
        }
    }

    companion object {
        internal fun clearNamespace(context: Context, namespace: ReaderSyncNamespace) {
            context.deleteSharedPreferences("reader_bookmarks_v5_${sha256(readerAccountStorageKey(namespace))}")
        }
    }
}

/** Stored beside the existing signed-in reader data so logout clears both atomically. */
internal fun androidReaderNoteShelf(context: Context, account: AppSession.Authenticated): ReaderNoteShelf {
    val ns = account.identity.namespace
    val storage = AndroidReaderNoteStorage(context, ReaderSyncNamespace(ns.serverIdentity, ns.userId, ns.authorizationVersion))
    return ReaderNoteShelf(storage, createAndroidReaderBookmarkSyncPort(context, account.profile).notes)
}

internal class AndroidReaderNoteStorage(context: Context, namespace: ReaderSyncNamespace) :
    com.ermao.library.shared.modules.reader.ReaderNoteStorage {
    private val preferences = context.getSharedPreferences(
        "reader_bookmarks_v5_${sha256(readerAccountStorageKey(namespace))}", Context.MODE_PRIVATE,
    )
    private val prefix = "notes:" + namespace.stableKey.sha256() + ":"
    override fun read(resourceId: String) = preferences.getString(prefix + resourceId, null)
    override fun save(resourceId: String, payload: String): Boolean =
        preferences.commitReaderData { putString(prefix + resourceId, payload) }

    override fun all() = preferences.all.mapNotNull { (key, value) -> if (key.startsWith(prefix)) value as? String else null }
}

private fun String.sha256(): String = MessageDigest.getInstance("SHA-256")
    .digest(toByteArray())
    .joinToString("") { "%02x".format(it) }
