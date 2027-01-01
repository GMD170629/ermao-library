package com.ermao.library

import kotlinx.coroutines.launch

import android.app.Application
import androidx.media3.common.util.UnstableApi
import com.ermao.library.platform.persistence.AndroidServerProfileStore
import com.ermao.library.platform.persistence.AndroidLoginCredentialStore
import com.ermao.library.platform.persistence.LoginCredentialStore
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.createAndroidMobileRuntime
import com.ermao.library.shared.modules.auth.MobileRuntime
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.TlsMode
import com.ermao.library.shared.createAndroidPersonalSettingsRepository
import com.ermao.library.shared.createAndroidAdministrativeSettingsRepository
import com.ermao.library.shared.modules.administrativesettings.AdministrativeSettingsRepository
import com.ermao.library.shared.modules.personalsettings.PersonalSettingsRepository
import com.ermao.library.features.downloads.infrastructure.AndroidDownloadCatalog
import com.ermao.library.features.downloads.infrastructure.AtomicDownloadFileSink
import com.ermao.library.features.downloads.infrastructure.SharedDownloadCatalogAdapter
import com.ermao.library.features.me.platform.AndroidAvatarCache
import com.ermao.library.shared.modules.downloads.DownloadCatalogRepository
import com.ermao.library.application.ReaderProgressPresentationCenter
import com.ermao.library.shared.modules.workmanagement.application.WorkManagementRepository
import com.ermao.library.platform.persistence.AndroidMobileStorageContract
import com.ermao.library.features.audio.application.AndroidAudioPlaybackRuntime
import com.ermao.library.features.audio.infrastructure.AndroidAudioTransportRegistry
import com.ermao.library.features.audio.infrastructure.AuthenticatedAudioDataSourceProvider
import com.ermao.library.features.audio.infrastructure.RegisteredAuthenticatedAudioDataSourceProvider
class ErmaoLibraryApplication : Application() {
    private val downloadClientFactory by lazy {
        com.ermao.library.shared.core.network.ApiClientFactory(
            com.ermao.library.shared.core.network.AndroidEncryptedCookieVault(this),
            requestTimeoutMillis = 30L * 60L * 1000L,
        )
    }
    internal val packageUpdates by lazy {
        com.ermao.library.features.updates.AndroidPackageUpdates(
            mobileRuntime, downloadClientFactory, com.ermao.library.features.updates.AndroidPackageInstaller(this),
        )
    }
    internal val deviceDownloads by lazy { com.ermao.library.features.downloads.DeviceDownloads(this) }
    internal val backgroundUpdates by lazy {
        com.ermao.library.features.updates.BackgroundUpdates(this)
    }

    private val downloadsViewModelStore = androidx.lifecycle.ViewModelStore()
    private data class DownloadConnection(
        val namespace: PrivateDataNamespace,
        val profileId: String,
        val baseUrl: ServerBaseUrl,
        val tlsMode: TlsMode,
    )

    private fun AppSession.Authenticated.downloadConnection() =
        DownloadConnection(identity.namespace, profile.id, profile.baseUrl, profile.tlsMode)

    private var downloadsConnection: DownloadConnection? = null
    private var downloadsInstance: com.ermao.library.features.downloads.AccountDownloads? = null
    private var downloadsObservation: com.ermao.library.shared.modules.auth.Observation? = null
    private val lifecycleHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private var avatarCache: AndroidAvatarCache? = null

    internal fun accountAvatar(namespace: PrivateDataNamespace): AndroidAvatarCache {
        avatarCache?.takeIf { it.namespace == namespace }?.let { return it }
        avatarCache?.invalidate()
        return AndroidAvatarCache(cacheDir, namespace).also { avatarCache = it }
    }

    fun accountDownloads(session: com.ermao.library.shared.modules.auth.domain.AppSession.Authenticated):
        com.ermao.library.features.downloads.AccountDownloads {
        val namespace = session.identity.namespace
        val key = session.downloadConnection()
        if (downloadsConnection == key) downloadsInstance?.let { return it }
        if (downloadsConnection != key) {
            downloadsViewModelStore.clear()
            downloadsInstance = null
            downloadsConnection = key
        }
        val factory = com.ermao.library.features.downloads.AccountDownloads.factory(
            downloadCatalog, sharedDownloadCatalog, downloadFiles,
            com.ermao.library.shared.modules.downloads.createDownloadsGateway(
                downloadClientFactory, session.profile,
            ),
            com.ermao.library.shared.modules.downloads.DownloadRequestContext(
                session.profile,
                com.ermao.library.shared.modules.downloads.DownloadNamespace(namespace.serverIdentity, namespace.userId, namespace.authorizationVersion),
            ),
            offlineLibrary,
        )
        return androidx.lifecycle.ViewModelProvider(downloadsViewModelStore, factory)[com.ermao.library.features.downloads.AccountDownloads::class.java]
            .also { downloadsInstance = it }
    }

    private fun releaseAccountDownloads(downloads: com.ermao.library.features.downloads.AccountDownloads) {
        if (downloadsInstance !== downloads) return
        downloadsViewModelStore.clear()
        downloadsInstance = null
        downloadsConnection = null
    }
    lateinit var mobileRuntime: MobileRuntime
        private set
    lateinit var loginCredentialStore: LoginCredentialStore
        private set
    lateinit var offlineLibrary: com.ermao.library.shared.modules.offline.OfflineLibrary
        private set
    lateinit var contentRepository: ContentRepository
        private set
    lateinit var personalSettingsRepository: PersonalSettingsRepository
        private set
    lateinit var administrativeSettingsRepository: AdministrativeSettingsRepository
        private set
    lateinit var workManagementRepository: WorkManagementRepository
        private set
    lateinit var downloadCatalog: AndroidDownloadCatalog
        private set
    lateinit var downloadFiles: AtomicDownloadFileSink
        private set
    lateinit var sharedDownloadCatalog: DownloadCatalogRepository
        private set
    lateinit var readerProgressPresentationCenter: ReaderProgressPresentationCenter
        private set
    /**
     * Supplied by the shared Audio composition when that capability is available. The default
     * fails closed for remote media and never bypasses the shared Cookie/TLS transport policy.
     */
    @UnstableApi
    lateinit var audioTransportProvider: AuthenticatedAudioDataSourceProvider
        private set
    lateinit var audioTransportRegistry: AndroidAudioTransportRegistry
        private set
    internal val readerPositions by lazy {
        com.ermao.library.features.reader.infrastructure.AndroidReaderV5Database.SessionStores(this)
    }
    internal val readerPlayback by lazy {
        com.ermao.library.features.reader.infrastructure.ReaderPlayback(
            this, { audioPlaybackRuntime.output }, { audioPlaybackRuntime.yieldToSpeech() },
        )
    }
    lateinit var audioPlaybackRuntime: AndroidAudioPlaybackRuntime
        private set

    @UnstableApi
    override fun onCreate() {
        super.onCreate()
        if (android.os.Build.VERSION.SDK_INT >= 28 && getProcessName().endsWith(":fnos")) {
            android.webkit.WebView.setDataDirectorySuffix("fnos-login")
            return
        }
        AndroidMobileStorageContract.initialize(this)
        val mobileStore = AndroidServerProfileStore(this)
        loginCredentialStore = AndroidLoginCredentialStore(this)
        offlineLibrary = com.ermao.library.shared.createAndroidOfflineLibrary(this)
        contentRepository = offlineLibrary.content
        personalSettingsRepository = createAndroidPersonalSettingsRepository(this)
        administrativeSettingsRepository = createAndroidAdministrativeSettingsRepository(this)
        workManagementRepository = createAndroidWorkManagementRepository(this)
        val downloadRoot = java.io.File(filesDir, "managed-downloads-v3")
        downloadCatalog = AndroidDownloadCatalog(downloadRoot)
        downloadFiles = AtomicDownloadFileSink(downloadRoot, deviceDownloads::confirm)
        sharedDownloadCatalog = SharedDownloadCatalogAdapter(downloadCatalog, downloadFiles)
        readerProgressPresentationCenter = ReaderProgressPresentationCenter()
        audioTransportRegistry = AndroidAudioTransportRegistry()
        audioTransportProvider = RegisteredAuthenticatedAudioDataSourceProvider(audioTransportRegistry)
        audioPlaybackRuntime = AndroidAudioPlaybackRuntime(
            context = this,
            transportRegistry = audioTransportRegistry,
            publishProgressUpdate = readerProgressPresentationCenter::publish,
        )
        mobileRuntime = createAndroidMobileRuntime(
            context = this,
            profileRepository = mobileStore,
            verifiedSessionRepository = mobileStore,
        )
        deviceDownloads.start()
        downloadsObservation = mobileRuntime.observeSession {
            lifecycleHandler.post {
                val current = mobileRuntime.currentSession as? com.ermao.library.shared.modules.auth.domain.AppSession.Authenticated
                if (avatarCache?.namespace != current?.identity?.namespace) {
                    avatarCache?.invalidate()
                    avatarCache = null
                }
                if (current == null) {
                    offlineLibrary.detach()
                } else {
                    offlineLibrary.attach(
                        com.ermao.library.shared.modules.library.ContentRequestContext(
                            current.profile, current.identity.namespace,
                        ),
                        sharedDownloadCatalog,
                        com.ermao.library.features.reader.infrastructure.AndroidReaderV5PresentationQuery(this),
                        com.ermao.library.features.reader.infrastructure.AndroidReaderDeviceIdentity(this).stableDeviceId(),
                        transfers = { id ->
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                                val latest = mobileRuntime.currentSession as? com.ermao.library.shared.modules.auth.domain.AppSession.Authenticated
                                if (latest != null && latest.downloadConnection() == current.downloadConnection()) {
                                    accountDownloads(latest).downloadMissing(id)
                                }
                            }
                        },
                    )
                }
                if (packageUpdates.installer.managed) backgroundUpdates.sessionChanged(mobileRuntime.currentSession)
                readerPlayback.sessionChanged(current?.identity?.namespace?.let {
                    com.ermao.library.shared.modules.reader.ReaderSyncNamespace(it.serverIdentity, it.userId, it.authorizationVersion)
                })
                if (current?.downloadConnection() != downloadsConnection) downloadsInstance?.let(::releaseAccountDownloads)
            }
        }
    }

    override fun onTerminate() {
        downloadsObservation?.cancel()
        lifecycleHandler.removeCallbacksAndMessages(null)
        downloadsViewModelStore.clear()
        readerPlayback.close()
        audioPlaybackRuntime.close()
        audioTransportRegistry.clear()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { offlineLibrary.close() }
        mobileRuntime.close()
        super.onTerminate()
    }
}
