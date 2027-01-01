package com.ermao.library.shared.modules.downloads

import com.ermao.library.shared.core.network.AppErrorKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Native storage and presentation for the current device. */
interface DownloadDevice {
    @Throws(Exception::class)
    suspend fun downloadUsage(): Long

    @Throws(Exception::class)
    suspend fun confirmData(bytes: Long): Boolean
}

/** The queue serializes members. Only the first actual transfer is interactive. */
class DownloadBatch(automatic: Boolean) {
    internal var automatic = automatic
    internal var declined = false
    internal var stoppedAtLimit = false
}

internal class DownloadUsageFailure(cause: Throwable) : Exception("DOWNLOAD_USAGE_FAILED", cause)

private suspend fun DownloadDevice.measuredBytes() = try {
    downloadUsage()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    throw DownloadUsageFailure(error)
}

internal class DownloadHold(val reason: String) : CancellationException(reason)

object DownloadRules {
    const val WIFI = "DOWNLOAD_WAITING_WIFI"
    const val LIMIT = "DOWNLOAD_LIMIT_REACHED"
    val defaultLimitGB = 10L
    private const val BYTES_PER_GB = 1_000_000_000L
    private data class Settings(val waitForWifi: Boolean, val limit: Long)
    private val settings = MutableStateFlow(Settings(true, defaultLimitGB * BYTES_PER_GB))
    val networkReady = settings.map { !it.waitForWifi }.distinctUntilChanged()
    val waitingForWifi: Boolean get() = settings.value.waitForWifi

    internal fun needsWifi(wifiOnly: Boolean, wifi: Boolean) = wifiOnly && !wifi

    fun configure(wifiOnly: Boolean, wifi: Boolean, limitGB: Long) {
        settings.value = Settings(needsWifi(wifiOnly, wifi), limitGB.coerceIn(0, Long.MAX_VALUE / BYTES_PER_GB) * BYTES_PER_GB)
    }

    internal fun isNetworkFailure(kind: AppErrorKind): Boolean =
        kind == AppErrorKind.NetworkUnavailable || kind == AppErrorKind.Timeout

    internal fun lostWifi(automatic: Boolean, kind: AppErrorKind): Boolean =
        automatic && waitingForWifi && isNetworkFailure(kind)

    // A satisfied path can precede a usable route. Stop the backoff as soon as Wi-Fi drops.
    internal suspend fun awaitHandoverRetry(attempt: Int): Boolean {
        if (attempt >= 2 || waitingForWifi) return false
        return withTimeoutOrNull(1_000L shl attempt) { networkReady.first { !it } } ?: !waitingForWifi
    }

    fun shouldResume(reason: String?): Boolean = reason == WIFI && !waitingForWifi

    /** A reader joining an automatic transfer still needs the file when that transfer is held. */
    fun needsReaderTransfer(active: Boolean, reason: String?): Boolean =
        !active && (reason == WIFI || reason == LIMIT)

    // The queue owns one transfer. Count actual bytes already stored, including partial files,
    // then only the bytes written since that measurement. A manual transfer never consults this.
    internal suspend fun <T> automatic(
        device: DownloadDevice,
        offset: Long,
        transfer: suspend ((Long) -> Unit) -> T,
    ): T = coroutineScope {
        if (waitingForWifi) throw DownloadHold(WIFI)
        val baseline = MutableStateFlow(if (settings.value.limit > 0) device.measuredBytes() else null)
        val written = MutableStateFlow(0L)
        fun reason(): String? {
            val state = settings.value
            val stored = baseline.value
            return when {
                state.waitForWifi -> WIFI
                state.limit > 0 && stored != null && written.value >= state.limit - stored -> LIMIT
                else -> null
            }
        }
        reason()?.let { throw DownloadHold(it) }
        val owner = coroutineContext.job
        val watcher = launch {
            settings.collect { state ->
                if (state.waitForWifi) owner.cancel(DownloadHold(WIFI))
                else {
                    if (state.limit > 0 && baseline.value == null) {
                        baseline.value = device.measuredBytes() - written.value
                    }
                    reason()?.let { owner.cancel(DownloadHold(it)) }
                }
            }
        }
        try {
            transfer { received ->
                written.value = received - offset
                reason()?.let { throw DownloadHold(it) }
            }
        } finally {
            watcher.cancel()
        }
    }
}
