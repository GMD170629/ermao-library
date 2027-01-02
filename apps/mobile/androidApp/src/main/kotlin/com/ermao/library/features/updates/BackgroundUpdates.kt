package com.ermao.library.features.updates

import androidx.core.content.edit
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.ermao.library.BuildConfig
import com.ermao.library.ErmaoLibraryApplication
import com.ermao.library.platform.persistence.AndroidServerProfileStore
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.updates.AndroidPart
import com.ermao.library.shared.modules.updates.MobileUpdatePreferences
import com.ermao.library.shared.modules.updates.UpdateAction
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val WORK = "mobile-package-download"
private const val TOKEN = "token"
private class WifiLost : CancellationException()

internal enum class UpdatePhase {
    Idle, Checking, Current, CheckFailed, Available, Waiting, Downloading, Retrying, Failed, Ready, Installing, InstallFailed,
}

internal data class UpdateState(
    val preferences: MobileUpdatePreferences,
    val phase: UpdatePhase = UpdatePhase.Idle,
    val offer: Offer? = null,
    val received: Long = 0,
    val total: Long = 0,
    val hidden: Boolean = false,
    val recheck: UpdatePhase? = null,
)

@Serializable
private data class PendingUpdate(
    val owner: String,
    val offer: Offer,
    val manual: Boolean = false,
    val ready: Boolean = false,
    val token: String? = null,
)

private fun ServerProfile.owner(namespace: PrivateDataNamespace): String {
    val identity = listOf(id, baseUrl.value, tlsMode.name, namespace.serverIdentity, namespace.userId,
        namespace.authorizationVersion.toString()).joinToString("\u0000")
    return MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray()).toHexString()
}

private fun AppSession.Authenticated.owner() = profile.owner(identity.namespace)

/** Main-thread owner of the home banner, preferences and the durable WorkManager job. */
internal class BackgroundUpdates(private val app: ErmaoLibraryApplication) {
    private val services = app.packageUpdates
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preferences = app.getSharedPreferences("mobile-updates", Context.MODE_PRIVATE)
    private val jobs by lazy { WorkManager.getInstance(app) }
    private val network = app.getSystemService(ConnectivityManager::class.java)
    private val filesRoot = File(app.noBackupFilesDir, "mobile-updates")
    private val disk = Mutex()
    private val mutable = MutableStateFlow(UpdateState(read<MobileUpdatePreferences>("settings") ?: MobileUpdatePreferences()))
    val state = mutable.asStateFlow()
    private var owner: String? = null
    private var checkJob: Job? = null
    @Volatile private var pending = read<PendingUpdate>("pending")

    private inline fun <reified T> read(key: String): T? =
        preferences.getString(key, null)?.let { runCatching { Json.decodeFromString<T>(it) }.getOrNull() }

    private fun save(next: PendingUpdate?) {
        pending = next
        preferences.edit { putString("pending", next?.let { Json.encodeToString(it) }) }
    }

    private fun directory(request: PendingUpdate) =
        File(filesRoot, "${request.owner}-${request.offer.release.base.sha256}")

    private fun cleanup() = scope.launch(Dispatchers.IO) {
        disk.withLock {
            filesRoot.listFiles()?.forEach { if (it != pending?.let(::directory)) it.deleteRecursively() }
        }
    }

    fun sessionChanged(session: AppSession) {
        val next = (session as? AppSession.Authenticated)?.owner()
        if (next == null && owner == null && session == AppSession.NoServer) return
        if (next != null && next == owner) return
        checkJob?.cancel()
        owner = next
        mutable.value = UpdateState(mutable.value.preferences)
        val saved = pending
        if (saved != null && (saved.owner != next || saved.offer.release.code <= BuildConfig.VERSION_CODE)) {
            clear()
        } else if (saved != null && next != null) {
            restore(saved)
        }
    }

    private fun clear() {
        save(null)
        jobs.cancelUniqueWork(WORK)
        cancelUpdateNotification(app)
        mutable.value = UpdateState(mutable.value.preferences)
        cleanup()
    }

    private fun restore(saved: PendingUpdate) {
        val release = saved.offer.release
        val parts = release.plan(AndroidPart.Base, services.installer.installed(), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        if (parts != saved.offer.parts) {
            val adjusted = saved.copy(offer = saved.offer.copy(parts = parts), ready = false, token = null)
            save(adjusted)
            schedule(adjusted)
        } else if (saved.ready && parts.all { UpdateFiles(directory(saved)).apk(it).length() == release.artifact(it).size }) {
            mutable.value = UpdateState(mutable.value.preferences, UpdatePhase.Ready, saved.offer)
        } else {
            schedule(saved.copy(ready = false), keep = saved.token != null)
        }
    }

    fun onHome(chinese: Boolean) {
        sessionChanged(app.mobileRuntime.currentSession)
        if (owner == null) return
        mutable.update { it.copy(hidden = false) }
        val saved = pending
        if (saved != null && services.installer.installed() != saved.offer.parts.drop(1).toSet()) restore(saved)
        if (mutable.value.preferences.autoCheck && pending?.token == null) checkLatest(chinese)
    }

    fun checkLatest(chinese: Boolean, manual: Boolean = false) {
        val account = owner ?: return
        if (checkJob?.isActive == true || mutable.value.phase == UpdatePhase.Installing) return
        checkJob = scope.launch {
            val previous = pending
            if (previous == null) mutable.update { it.copy(phase = UpdatePhase.Checking) }
            else if (manual) mutable.update { it.copy(recheck = UpdatePhase.Checking) }
            try {
                val offer = withContext(Dispatchers.IO) { services.latest(chinese) }
                if (owner != account || previous != pending) return@launch
                if (offer == null) {
                    if (previous == null) mutable.update { it.copy(phase = UpdatePhase.Current) }
                } else if (previous?.offer?.release != offer.release || previous.offer.parts != offer.parts) {
                    val next = PendingUpdate(account, offer)
                    save(next)
                    cancelUpdateNotification(app)
                    schedule(next)
                    cleanup()
                } else if (previous.offer.notes != offer.notes && offer.notes.isNotBlank()) {
                    save(previous.copy(offer = offer))
                    mutable.update { it.copy(offer = offer) }
                }
                if (manual && previous != null && pending?.offer?.release == previous.offer.release) {
                    mutable.update { it.copy(recheck = UpdatePhase.Current) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (pending == null) mutable.update { it.copy(phase = UpdatePhase.CheckFailed) }
                else if (manual) mutable.update { it.copy(recheck = UpdatePhase.CheckFailed) }
            } finally {
                mutable.update { if (it.recheck == UpdatePhase.Checking) it.copy(recheck = null) else it }
            }
        }
    }

    fun updateSettings(settings: MobileUpdatePreferences, chinese: Boolean) {
        val old = mutable.value.preferences
        preferences.edit { putString("settings", Json.encodeToString(settings)) }
        mutable.update { it.copy(preferences = settings) }
        if (!settings.notifyReady) cancelUpdateNotification(app)
        if (!old.autoCheck && settings.autoCheck) checkLatest(chinese)
        val saved = pending ?: return
        if (!saved.ready && !saved.manual && (old.autoDownload != settings.autoDownload || old.wifiOnly != settings.wifiOnly)) {
            schedule(saved)
        }
    }

    fun download() {
        val saved = pending ?: return
        if (saved.owner != owner || saved.ready) return
        scope.launch {
            if (app.deviceDownloads.confirm(saved.offer.bytes) && saved == pending && saved.owner == owner) {
                schedule(saved.copy(manual = true))
            }
        }
    }

    fun later() {
        mutable.update { it.copy(hidden = true) }
        cancelUpdateNotification(app)
    }

    private fun wifi(): Boolean = network.getNetworkCapabilities(network.activeNetwork)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

    // WorkManager cannot constrain the transport on Android 8. On newer versions
    // its matching Wi-Fi network may also differ from the app's default route.
    private suspend fun whileOnWifi(transfer: suspend () -> Unit) = coroutineScope {
        val transferScope = this
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) transferScope.cancel(WifiLost())
            }
            override fun onLost(network: Network) = transferScope.cancel(WifiLost())
        }
        network.registerDefaultNetworkCallback(callback)
        try {
            if (!wifi()) throw WifiLost()
            transfer()
        } finally {
            network.unregisterNetworkCallback(callback)
        }
    }

    private fun schedule(request: PendingUpdate, keep: Boolean = false) {
        val settings = mutable.value.preferences
        val action = settings.action(request.manual, wifi())
        if (action == UpdateAction.Offer) {
            save(request.copy(token = null))
            jobs.cancelUniqueWork(WORK)
            mutable.value = UpdateState(settings, UpdatePhase.Available, request.offer)
            return
        }
        val token = request.token?.takeIf { keep } ?: UUID.randomUUID().toString()
        save(request.copy(token = token))
        val phase = if (action == UpdateAction.WaitForWifi) UpdatePhase.Waiting else UpdatePhase.Downloading
        mutable.value = UpdateState(settings, phase, request.offer)
        val constraints = Constraints.Builder()
        if (!request.manual && settings.wifiOnly && Build.VERSION.SDK_INT >= 28) {
            val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            constraints.setRequiredNetworkRequest(wifi, NetworkType.CONNECTED)
        } else constraints.setRequiredNetworkType(NetworkType.CONNECTED)
        val work = OneTimeWorkRequestBuilder<PackageDownloadWorker>()
            .setConstraints(constraints.build()).setInputData(workDataOf(TOKEN to token)).build()
        jobs.enqueueUniqueWork(WORK, if (keep) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, work)
    }

    /** When WorkManager restarts the process, use the already verified active account.
     * Never run a second sign-in flow or put credentials into the work input. */
    private suspend fun profileFor(owner: String): ServerProfile? {
        val session = app.mobileRuntime.currentSession
        if (session is AppSession.Authenticated) return session.profile.takeIf { session.owner() == owner }
        if (session != AppSession.NoServer) return null
        val store = AndroidServerProfileStore(app)
        val profile = store.activeProfile() ?: return null
        val record = store.load(profile.id) ?: return null
        return profile.takeIf { it.owner(record.toIdentity().namespace) == owner }
    }

    suspend fun runDownload(token: String): Boolean = withContext(Dispatchers.IO) {
        disk.withLock {
            val request = pending?.takeIf { it.token == token } ?: return@withLock true
            if (request.offer.release.code <= BuildConfig.VERSION_CODE) return@withLock true
            val context = currentCoroutineContext()
            try {
                val profile = profileFor(request.owner) ?: return@withLock false
                if (mutable.value.preferences.action(request.manual, wifi()) != UpdateAction.Download) {
                    if (pending?.token == token) mutable.update { it.copy(phase = UpdatePhase.Waiting) }
                    return@withLock false
                }
                val verify = {
                    context.ensureActive()
                    if (pending?.token != token) throw CancellationException("Update superseded")
                }
                verify()
                suspend fun stage() {
                    services.stage(profile, request.offer, UpdateFiles(directory(request)), verify) { received, total ->
                        verify()
                        mutable.update { it.copy(phase = UpdatePhase.Downloading, received = received, total = total) }
                    }
                }
                if (!request.manual && mutable.value.preferences.wifiOnly) whileOnWifi { stage() } else stage()
                if (profileFor(request.owner) == null) return@withLock false
                withContext(Dispatchers.Main.immediate) {
                    verify()
                    save(request.copy(ready = true, token = null))
                    mutable.update { it.copy(phase = UpdatePhase.Ready, offer = request.offer, hidden = false) }
                    if (mutable.value.preferences.notifyReady) postUpdateNotification(app, request.offer.release.version)
                }
                true
            } catch (cancelled: CancellationException) {
                if (pending?.token == token && !request.manual && mutable.value.preferences.wifiOnly && !wifi()) {
                    mutable.update { it.copy(phase = UpdatePhase.Waiting) }
                }
                if (cancelled !is WifiLost) throw cancelled
                context.ensureActive()
                false
            } catch (error: Exception) {
                val retry = error is IOException || error.cause is IOException ||
                    error.message in setOf("REQUEST_TIMEOUT", "NETWORK_UNAVAILABLE", "DOWNLOAD_INTERRUPTED")
                withContext(Dispatchers.Main.immediate) {
                    if (pending?.token == token) {
                        if (!retry) save(request.copy(token = null))
                        mutable.update { it.copy(phase = if (retry) UpdatePhase.Retrying else UpdatePhase.Failed) }
                    }
                }
                !retry
            }
        }
    }

    fun install() {
        val request = pending?.takeIf { it.ready && it.owner == owner } ?: return
        if (mutable.value.phase == UpdatePhase.Installing) return
        mutable.update { it.copy(phase = UpdatePhase.Installing) }
        scope.launch {
            try {
                disk.withLock {
                    services.installer.installPrepared(request.offer, UpdateFiles(directory(request))) {
                        check((app.mobileRuntime.currentSession as? AppSession.Authenticated)?.owner() == request.owner)
                        check(pending == request)
                    }
                }
                if (pending == request) mutable.update { it.copy(phase = UpdatePhase.Ready) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val intact = withContext(Dispatchers.IO) {
                    val files = UpdateFiles(directory(request))
                    request.offer.parts.all { files.apk(it).matches(request.offer.release.artifact(it)) }
                }
                if (pending == request) {
                    if (!intact) save(request.copy(ready = false))
                    mutable.update { it.copy(phase = if (intact) UpdatePhase.InstallFailed else UpdatePhase.Failed) }
                }
            }
        }
    }
}

class PackageDownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val token = inputData.getString(TOKEN) ?: return Result.failure()
        val app = applicationContext as ErmaoLibraryApplication
        return if (app.backgroundUpdates.runDownload(token)) Result.success() else Result.retry()
    }
}
