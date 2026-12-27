package com.ermao.library.features.content

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.library.BookDisplayPreference
import com.ermao.library.shared.modules.library.BookDisplayPreferences

/** One device-local preference per library or shelf. Only user actions call save. */
interface BookDisplayStore {
    fun read(): BookDisplayPreference
    fun save(value: BookDisplayPreference)
}

@Composable
fun rememberBookDisplayStore(namespace: PrivateDataNamespace, shelfId: String? = null): BookDisplayStore {
    val application = LocalContext.current.applicationContext
    return remember(application, namespace, shelfId) {
        val preferences = application.getSharedPreferences("book-display", Context.MODE_PRIVATE)
        val key = BookDisplayPreferences.storageKey(
            namespace.serverIdentity, namespace.userId, namespace.authorizationVersion, shelfId,
        )
        object : BookDisplayStore {
            override fun read() = BookDisplayPreferences.decode(preferences.getString(key, null), shelfId != null)

            override fun save(value: BookDisplayPreference) {
                preferences.edit { putString(key, BookDisplayPreferences.encode(value.sort, value.viewMode)) }
            }
        }
    }
}
