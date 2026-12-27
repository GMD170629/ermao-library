package com.ermao.library.features.reader.infrastructure

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import com.ermao.library.shared.modules.reader.ReaderComfortPolicy
import com.ermao.library.shared.modules.reader.ReaderDeviceIdentity
import java.util.UUID

internal class AndroidReaderDeviceIdentity(context: Context) : ReaderDeviceIdentity {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val resources = context.applicationContext.resources

    fun settingsName(): String {
        val name = androidSettingsLabel(Build.BRAND, Build.MANUFACTURER, Build.MODEL)
        val width = resources.configuration.smallestScreenWidthDp
        val kind = if (ReaderComfortPolicy.screen(width.toDouble()) == "phone") "Phone" else "Tablet"
        return "$name · $kind"
    }

    override fun stableDeviceId(): String {
        preferences.getString(DEVICE_ID_KEY, null)?.let { return it }
        val generated = UUID.randomUUID().toString()
        preferences.edit(commit = true) { putString(DEVICE_ID_KEY, generated) }
        check(preferences.getString(DEVICE_ID_KEY, null) == generated) {
            "Reader device identity could not be persisted"
        }
        return generated
    }

    private companion object {
        const val PREFERENCES_NAME = "reader-device-identity"
        const val DEVICE_ID_KEY = "installation-id"
    }
}

internal fun androidSettingsLabel(brand: String, manufacturer: String, model: String): String {
    fun String.available() = trim().takeUnless { it.isEmpty() || it.equals(Build.UNKNOWN, ignoreCase = true) }
    val maker = brand.available() ?: manufacturer.available()
    val product = model.available()
    return when {
        maker == null -> product ?: "Android"
        product == null -> maker.replaceFirstChar { it.uppercase() }
        product.startsWith(maker, ignoreCase = true) -> product
        else -> "${maker.replaceFirstChar { it.uppercase() }} $product"
    }
}
