package com.ermao.library.features.downloads

import androidx.core.content.edit

import android.app.Activity
import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.text.format.Formatter
import androidx.appcompat.app.AlertDialog
import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.R
import com.ermao.library.shared.modules.downloads.DownloadRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

internal class DeviceDownloads(private val app: ErmaoLibraryApplication) : Application.ActivityLifecycleCallbacks {
    private val network = app.getSystemService(ConnectivityManager::class.java)
    private val preferences = app.getSharedPreferences("download-settings", 0)
    private val limit = MutableStateFlow(preferences.getLong("limitGB", DownloadRules.defaultLimitGB))
    val limitGB = limit.asStateFlow()
    private var foreground: Activity? = null
    private val prompts = mutableMapOf<Activity, AlertDialog>()
    private val capabilities get() = network.getNetworkCapabilities(network.activeNetwork)
    val cellular get() = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true

    fun start() {
        app.registerActivityLifecycleCallbacks(this)
        network.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = refresh()
            override fun onLost(network: Network) = refresh()
        })
        refresh()
    }

    fun setLimit(value: Long) {
        preferences.edit { putLong("limitGB", value) }
        limit.value = value
        refresh()
    }

    private fun refresh() {
        DownloadRules.configure(app.backgroundUpdates.state.value.preferences.wifiOnly,
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true, limit.value)
    }

    fun setWifiOnly(value: Boolean) {
        val updates = app.backgroundUpdates
        updates.updateSettings(updates.state.value.preferences.copy(wifiOnly = value),
            app.resources.configuration.locales[0].language == "zh")
        refresh()
    }

    suspend fun confirm(bytes: Long = 0): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!cellular) return@withContext true
        val activity = foreground?.takeUnless { it.isFinishing || it.isDestroyed } ?: return@withContext false
        suspendCancellableCoroutine { response ->
            val message = if (bytes > 0) activity.getString(R.string.download_data_bytes,
                Formatter.formatFileSize(activity, bytes)) else activity.getString(R.string.download_data_unknown)
            prompts.remove(activity)?.dismiss()
            val dialog = AlertDialog.Builder(activity)
                .setTitle(R.string.download_data_title)
                .setMessage(message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.download_data_continue) { _, _ ->
                    if (response.isActive) response.resume(true)
                }
                .setOnDismissListener { dismissed ->
                    if (prompts[activity] === dismissed) prompts.remove(activity)
                    if (response.isActive) response.resume(false)
                }
                .show()
            prompts[activity] = dialog
            response.invokeOnCancellation { activity.runOnUiThread { dialog.dismiss() } }
        }
    }

    override fun onActivityResumed(activity: Activity) { foreground = activity }
    override fun onActivityPaused(activity: Activity) { if (foreground === activity) foreground = null }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivityDestroyed(activity: Activity) { prompts.remove(activity)?.dismiss() }
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
}
