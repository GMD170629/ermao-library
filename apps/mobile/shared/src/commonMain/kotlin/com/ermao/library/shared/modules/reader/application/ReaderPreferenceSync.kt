package com.ermao.library.shared.modules.reader.application

import com.ermao.library.shared.modules.reader.domain.ReaderDeviceSnapshot
import com.ermao.library.shared.modules.reader.domain.ReaderPreferences
import com.ermao.library.shared.modules.reader.domain.ReaderSourceDevice
import com.ermao.library.shared.modules.reader.domain.copySelected
import com.ermao.library.shared.modules.reader.domain.deviceSnapshot
import com.ermao.library.shared.modules.reader.domain.ReaderPreferenceDelta
import com.ermao.library.shared.modules.reader.domain.ReaderPreferenceLayers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

interface ReaderPreferenceSyncPort {
    suspend fun devices(): List<ReaderSourceDevice>? = null
    suspend fun snapshot(id: String): ReaderDeviceSnapshot? = null
    suspend fun publish(id: String, value: ReaderDeviceSnapshot): List<String>? = null
    suspend fun exchange(resourceId: String, patch: ReaderPreferenceDelta?): ReaderPreferenceDelta?
    suspend fun download(id: String): ByteArray?
    suspend fun upload(id: String, bytes: ByteArray): Boolean
}

/** Account-scoped personal files, always called off the main thread. */
interface ReaderPreferenceFiles {
    fun hasOriginal(id: String): Boolean
    fun readOriginal(id: String): ByteArray?
    fun storeOriginal(id: String, bytes: ByteArray): Boolean
}

/** One foreground session. Recheck ownership after every suspension, including Swift callers. */
class ReaderPreferenceSync(
    private val layers: ReaderPreferenceLayers,
    private val port: ReaderPreferenceSyncPort?,
    private val files: ReaderPreferenceFiles?,
    private val resourceId: String,
) {
    private var generation = 0
    var assetRevision = 0
        private set

    fun cancel() { generation++ }

    // Publish the layout independently of the (potentially much larger) original files.
    // The reader can now save and present it before waiting for any downloads.
    suspend fun synchronize(): Boolean = exchange { service, active ->
        var remote = service.exchange(resourceId, null) ?: return@exchange false
        if (!active()) return@exchange false
        val delta = layers.delta(remote)
        if (delta.defaults != null || delta.book != null) {
            remote = service.exchange(resourceId, delta) ?: return@exchange false
            if (!active()) return@exchange false
        }
        layers.receive(remote, delta)
        true
    }

    suspend fun synchronizeFiles(): Boolean = exchange { service, active ->
        if (!layers.files) return@exchange true
        val storage = files ?: return@exchange false
        var complete = true
        for (id in layers.assets()) {
            if (!active() || !layers.files) return@exchange false
            if (layers.transferred(id) && withContext(Dispatchers.Default) { storage.hasOriginal(id) }) continue
            val bytes = withContext(Dispatchers.Default) { storage.readOriginal(id) }
            if (!active() || !layers.files) return@exchange false
            if (id !in layers.assets()) continue
            if (bytes == null) {
                val downloaded = service.download(id)
                if (downloaded == null) { complete = false; continue }
                if (!active() || !layers.files) return@exchange false
                if (id !in layers.assets()) continue
                if (!withContext(Dispatchers.Default) { storage.storeOriginal(id, downloaded) }) {
                    complete = false
                    continue
                }
                if (!active()) return@exchange false
                assetRevision++
            } else if (!service.upload(id, bytes)) {
                complete = false
                continue
            }
            if (!active()) return@exchange false
            layers.markTransferred(id)
        }
        complete
    }

    private suspend fun exchange(operation: suspend (ReaderPreferenceSyncPort, suspend () -> Boolean) -> Boolean): Boolean {
        if (!layers.enabled) return true
        val service = port ?: return false
        val token = ++generation
        return try {
            operation(service) {
                currentCoroutineContext().ensureActive()
                token == generation && layers.enabled
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }
}

/** Device copies never pull changes into the reader without a user selection. */
class ReaderDeviceSync(
    private val port: ReaderPreferenceSyncPort,
    private val files: ReaderPreferenceFiles?,
    private val clientId: String,
    private val name: String,
    private val commonOnly: Boolean = false,
) {
    private val writer = kotlinx.coroutines.sync.Mutex()
    private suspend fun <T> attempt(block: suspend () -> T?): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun sources(): List<ReaderSourceDevice>? = attempt {
        port.devices()?.filter { it.id != clientId }
    }

    suspend fun upload(value: ReaderPreferences): Boolean = attempt {
        writer.lock()
        try {
            val missing = port.publish(clientId, deviceSnapshot(name, value))
                ?: return@attempt false
            var complete = true
            for (id in missing) {
                currentCoroutineContext().ensureActive()
                val bytes = withContext(Dispatchers.Default) { files?.readOriginal(id) }
                if (bytes == null || !port.upload(id, bytes)) complete = false
            }
            complete
        } finally {
            writer.unlock()
        }
    } == true

    suspend fun load(id: String, base: ReaderPreferences, selected: List<String>): ReaderPreferences? = attempt {
        val (next, assets) = port.snapshot(id)?.copySelected(base, selected, commonOnly) ?: return@attempt null
        for (asset in assets) {
            val storage = files ?: return@attempt null
            if (withContext(Dispatchers.Default) { storage.hasOriginal(asset) }) continue
            val bytes = port.download(asset) ?: return@attempt null
            if (!withContext(Dispatchers.Default) { storage.storeOriginal(asset, bytes) }) return@attempt null
        }
        next
    }
}
