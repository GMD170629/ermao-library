package com.ermao.library

import android.os.Bundle
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.ermao.library.features.auth.prefersLocalRoute
import com.ermao.library.features.updates.ACTION_SHOW_UPDATE
import com.ermao.library.features.updates.UpdateSettingsSheet
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.ermao.library.features.reader.infrastructure.androidReaderNoteShelf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.ermao.library.shared.modules.auth.domain.AppSession
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ermao.library.bootstrap.ErmaoLibraryRoot
import com.ermao.library.bootstrap.MainActions
import com.ermao.library.bootstrap.MainViewModel
import com.ermao.library.ui.theme.WarmPageTheme
import com.ermao.library.features.me.platform.AndroidXAppLocaleController

class MainActivity : AppCompatActivity() {
    private var previousNetwork: Network? = null
    private var noteNetwork by mutableStateOf<Network?>(null)
    private var previousLocal: Boolean? = null
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val local = prefersLocalRoute()
                if (previousLocal != null && (network != previousNetwork || local != previousLocal)) {
                    mainViewModel.onNetworkChanged(local)
                    (application as ErmaoLibraryApplication).offlineLibrary.refresh()
                }
                previousLocal = local
                previousNetwork = network
                noteNetwork = network
            }
        }
    }
    private var hasStarted = false
    private var audioPlayerRequested by mutableStateOf(false)
    private var updateRequested by mutableStateOf(false)
    private val localeController = AndroidXAppLocaleController()
    private val mainViewModel: MainViewModel by viewModels {
        val app = application as ErmaoLibraryApplication
        MainViewModel.factory(
            runtime = app.mobileRuntime,
            credentialStore = app.loginCredentialStore,
            appContext = app,
            localeController = localeController,
            initialLoginForm = localLoginDefaults(),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
        audioPlayerRequested = savedInstanceState == null && intent?.action == ACTION_OPEN_AUDIO_PLAYER
        updateRequested = savedInstanceState == null && intent?.action == ACTION_SHOW_UPDATE
        // The App shell owns the light navigation surface, including the gesture inset.
        // An automatic platform scrim would insert a differently colored strip below it.
        enableEdgeToEdge(
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        setContent {
            WarmPageTheme {
                val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
                val account = uiState.session as? AppSession.Authenticated
                LaunchedEffect(account, noteNetwork) {
                    if (account == null) return@LaunchedEffect
                    // The open Reader owns its resource while the shelf is in the background.
                    repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        val library = (application as ErmaoLibraryApplication).offlineLibrary
                        val notes = androidReaderNoteShelf(applicationContext, account)
                        library.state.map { it.noteRetry }.distinctUntilChanged().collect { notes.flush() }
                    }
                }
                ErmaoLibraryRoot(
                    state = uiState,
                    contentRepository = (application as ErmaoLibraryApplication).contentRepository,
                    personalSettingsRepository = (application as ErmaoLibraryApplication).personalSettingsRepository,
                    administrativeSettingsRepository = (application as ErmaoLibraryApplication).administrativeSettingsRepository,
                    workManagementRepository = (application as ErmaoLibraryApplication).workManagementRepository,
                    downloadCatalog = (application as ErmaoLibraryApplication).downloadCatalog,
                    downloadFiles = (application as ErmaoLibraryApplication).downloadFiles,
                    sharedDownloadCatalog = (application as ErmaoLibraryApplication).sharedDownloadCatalog,
                    localeController = localeController,
                    actions = MainActions(
                        mobileAccess = mainViewModel,
                        onOpenServerCenter = mainViewModel::openServerCenter,
                        onCloseServerCenter = mainViewModel::closeServerCenter,
                        onLoginAccountChanged = mainViewModel::updateLoginAccount,
                        onLoginPasswordChanged = mainViewModel::updateLoginPassword,
                        onLoginServerAddressChanged = mainViewModel::updateLoginServerAddress,
                        onLoginEntry = mainViewModel::loginFromEntry,
                        onSelectLoginServer = mainViewModel::selectLoginServer,
                        onDeleteLoginServer = mainViewModel::deleteDisplayedServer,
                        onAcceptLoginUnsafeTls = mainViewModel::acceptUnsafeTlsAndLogin,
                        onDismissOperationError = mainViewModel::dismissOperationError,
                        onSetupNameChanged = mainViewModel::updateSetupName,
                        onSetupAccountChanged = mainViewModel::updateSetupAccount,
                        onSetupPasswordChanged = mainViewModel::updateSetupPassword,
                        onSetupConfirmationChanged = mainViewModel::updateSetupConfirmation,
                        onSetup = mainViewModel::setupInitialAdmin,
                        onRetrySession = mainViewModel::retrySession,
                        onRequireReauthentication = mainViewModel::requireReauthentication,
                        onRefreshSessionAwaiting = mainViewModel::refreshSessionAwaitingCompletion,
                        onPurgeCurrentNamespace = mainViewModel::purgeCurrentNamespace,
                        onLogoutAwaiting = mainViewModel::logoutAwaitingCompletion,
                        onLogout = mainViewModel::logout,
                    ),
                    audioPlayerRequested = audioPlayerRequested,
                    onAudioPlayerRequestConsumed = { audioPlayerRequested = false },
                )
                if (updateRequested && account != null) {
                    UpdateSettingsSheet { updateRequested = false }
                }
            }
        }
    }

    override fun onDestroy() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        super.onDestroy()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_OPEN_AUDIO_PLAYER) audioPlayerRequested = true
        if (intent.action == ACTION_SHOW_UPDATE) updateRequested = true
    }

    override fun onStart() {
        super.onStart()
        (application as ErmaoLibraryApplication).offlineLibrary.foreground(true)
        if (hasStarted) mainViewModel.onForegrounded() else hasStarted = true
    }

    override fun onStop() {
        (application as ErmaoLibraryApplication).offlineLibrary.foreground(false)
        super.onStop()
    }

    companion object {
        const val ACTION_OPEN_AUDIO_PLAYER = "com.ermao.library.action.OPEN_AUDIO_PLAYER"
    }
}
