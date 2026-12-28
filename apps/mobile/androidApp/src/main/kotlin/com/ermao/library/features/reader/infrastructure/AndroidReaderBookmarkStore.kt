package com.ermao.library.features.reader.infrastructure

import android.content.Context
import androidx.core.content.edit
import com.ermao.library.shared.createAndroidReaderBookmarkSyncPort
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.reader.ReaderNoteShelf
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderBookmarkSnapshot
import com.ermao.library.shared.modules.reader.ReaderBookmarkStore
import com.ermao.library.shared.modules.reader.ReaderPositionReportJson
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal class AndroidReaderBookmarkStore(
    context: Context,
    namespace: ReaderSyncNamespace,
    resourceId: String,
) : ReaderBookmarkStore {
    private val preferences = context.getSharedPreferences(
        "reader_bookmarks_v5_${sha256(readerAccountStorageKey(namespace))}",
        Context.MODE_PRIVATE,
    )
    val notes = AndroidReaderNoteStorage(context, namespace)

    private val key = listOf(namespace.stableKey, resourceId)
        .joinToString("\u0000")
        .sha256()
    private val positionJson = ReaderPositionReportJson()

    fun visited(edition: String): Set<String> =
        preferences.getStringSet("$key:visited:$edition", emptySet()).orEmpty().toSet()

    fun saveVisited(edition: String, chapters: Set<String>) {
        preferences.edit { putStringSet("$key:visited:$edition", chapters) }
    }

    override fun load(): ReaderBookmarkSnapshot {
        val stored = try { preferences.getString(key, null) } catch (_: ClassCastException) { null }
        val root = stored?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return ReaderBookmarkSnapshot()
        val pendingIds = root.optJSONArray("pendingIds")
        val records = root.optJSONArray("bookmarks") ?: return ReaderBookmarkSnapshot()
        val bookmarks = (0 until records.length()).mapNotNull { index ->
            runCatching {
                val item = records.getJSONObject(index)
                ReaderBookmark(
                    id = item.getString("id"),
                    position = positionJson.decode(item.getJSONObject("position").toString()),
                    label = item.getString("label"),
                    createdAt = item.getString("createdAt"),
                )
            }.getOrNull()
        }
        return ReaderBookmarkSnapshot(
            bookmarks = bookmarks,
            pendingIds = when {
                bookmarks.size != records.length() -> emptyList()
                pendingIds != null -> List(pendingIds.length()) { pendingIds.getString(it) }
                !root.isNull("pending") -> null // Before per-ID edits, pending was an entire replacement.
                else -> emptyList()
            },
        )
    }

    override fun save(snapshot: ReaderBookmarkSnapshot): Boolean {
        if (snapshot.bookmarks.isEmpty() && !snapshot.hasPending) {
            return preferences.edit().remove(key).commit()
        }
        val records = JSONArray()
        snapshot.bookmarks.forEach { value ->
            records.put(JSONObject()
                .put("id", value.id)
                .put("position", JSONObject(positionJson.encode(value.position)))
                .put("label", value.label)
                .put("createdAt", value.createdAt))
        }
        val encoded = JSONObject()
            .put("bookmarks", records)
            .put("pendingIds", snapshot.pendingIds?.let(::JSONArray))
            .put("pending", if (snapshot.pendingIds == null) records else JSONObject.NULL)
            .toString()
        return preferences.edit().putString(key, encoded).commit()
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
