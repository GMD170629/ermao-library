package com.ermao.library.bootstrap

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewModelScope
import com.ermao.library.platform.persistence.LoginCredentialStore
import com.ermao.library.platform.persistence.NoOpLoginCredentialStore
import com.ermao.library.platform.persistence.SavedLoginCredential
import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.modules.auth.MobileRuntime
import com.ermao.library.shared.modules.auth.MobileSignInRequest
import com.ermao.library.shared.modules.auth.FnosWebSession
import com.ermao.library.features.auth.MobileAccessActions
import com.ermao.library.features.auth.MobileAccessState
import com.ermao.library.features.auth.BindingOffer
import com.ermao.library.features.auth.prefersLocalRoute
import com.ermao.library.shared.modules.auth.NavigationDirective
import com.ermao.library.shared.modules.auth.Observation
import com.ermao.library.shared.modules.auth.RuntimeOperationResult
import com.ermao.library.shared.modules.auth.SessionObserver
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.servers.application.resolveLoginAddress
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerConnectionDraft
import com.ermao.library.shared.modules.servers.domain.ServerProfileSnapshot
import com.ermao.library.shared.modules.servers.domain.TlsMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Context
import com.ermao.library.features.me.platform.AppLocaleController
import com.ermao.library.shared.modules.reader.PdfRangeMemory
import com.ermao.library.platform.persistence.AndroidCoverCache
import com.ermao.library.platform.persistence.AndroidReaderPrivateStateStore
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import java.io.File

data class ServerFormState(
    val displayName: String = "",
    val rawBaseUrl: String = "",
    val displayNameError: ServerFormError? = null,
    val baseUrlError: ServerFormError? = null,
)

enum class ServerFormError { RequiredDisplayName, InvalidBaseUrl }

data class LoginFormState(
    val serverAddress: String = "",
    val account: String = "",
    val password: String = "",
    val serverAddressError: Boolean = false,
    val accountRequired: Boolean = false,
    val passwordRequired: Boolean = false,
    val invalidCredentials: Boolean = false,
) {
    fun clearErrors() = copy(
        serverAddressError = false, accountRequired = false, passwordRequired = false, invalidCredentials = false,
    )

    val destination get() = resolveLoginAddress(serverAddress)
}

data class SetupFormState(
    val name: String = "",
    val account: String = "",
    val password: String = "",
    val passwordConfirmation: String = "",
    val nameError: SetupFieldError? = null,
    val accountError: SetupFieldError? = null,
    val passwordError: SetupFieldError? = null,
    val confirmationError: SetupFieldError? = null,
)

enum class SetupFieldError { Required, InvalidAccount, PasswordTooShort, PasswordMismatch, Rejected }

enum class ServerEditorMode { Add, Edit }

data class MainUiState(
    val session: AppSession,
    val serverProfiles: List<ServerProfileSnapshot> = emptyList(),
    val serverForm: ServerFormState = ServerFormState(),
    val loginForm: LoginFormState = LoginFormState(),
    val setupForm: SetupFormState = SetupFormState(),
    val showServerCenter: Boolean = false,
    val showServerEditor: Boolean = false,
    val serverEditorMode: ServerEditorMode = ServerEditorMode.Add,
    val editingProfileId: String? = null,
    val selectedProfileId: String? = null,
    val loginProfileId: String? = null,
    val savedLoginAccounts: Map<String, String> = emptyMap(),
    val operationInProgress: Boolean = false,
    val operationErrorCode: String? = null,
    val operationErrorKind: AppErrorKind? = null,
    val shellEpoch: Int = 0,
    val mobileAccess: MobileAccessState = MobileAccessState(),
)

class MainViewModel(
    private val runtime: MobileRuntime,
    private val credentialStore: LoginCredentialStore = NoOpLoginCredentialStore,
    private val appContext: Context? = null,
    private val localeController: AppLocaleController? = null,
    private val runtimeDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialLoginForm: LoginFormState = LoginFormState(),
) : ViewModel(), MobileAccessActions {
    private var loadedCredentialProfileId: String? = null
    private var initialSessionRestoreJob: Job? = null
    private val mutableUiState = MutableStateFlow(
        MainUiState(
            session = runtime.currentSession,
            serverProfiles = runtime.serverProfiles,
            loginForm = initialLoginForm,
        ),
    )
    val uiState: StateFlow<MainUiState> = mutableUiState.asStateFlow()

    private val observation: Observation = runtime.observeSession(
        SessionObserver { session ->
            val sessionProfileId = session.profileIdOrNull()
            val profile = sessionProfileId?.let { id -> runtime.serverProfiles.firstOrNull { it.id == id } }
            val sessionProfileAddress = session.profileBaseUrlOrNull()
            mutableUiState.update { current ->
                current.copy(
                    session = session,
                    serverProfiles = runtime.serverProfiles,
                    serverForm = session.draftOrNull()?.toFormState() ?: current.serverForm,
                    loginForm = current.loginForm.copy(
                        serverAddress = sessionProfileAddress ?: current.loginForm.serverAddress,
                        account = session.lastKnownAccount() ?: current.loginForm.account,
                        password = if (session is AppSession.Authenticated) "" else current.loginForm.password,
                        invalidCredentials = false,
                    ),
                    setupForm = if (session.keepsSetupSecrets()) {
                        current.setupForm
                    } else {
                        current.setupForm.copy(password = "", passwordConfirmation = "")
                    },
                    operationErrorCode = if (session is AppSession.AccountDisabled) "ACCOUNT_DISABLED" else null,
                    operationErrorKind = null,
                    loginProfileId = profile?.id ?: current.loginProfileId,
                    savedLoginAccounts = current.savedLoginAccounts,
                )
            }
            if (profile != null && session !is AppSession.Authenticated) loadCredential(profile.id)
            loadSavedLoginAccounts(runtime.serverProfiles)
        },
    )

    init {
        runtime.serverProfiles.singleOrNull { it.isActive }?.let { activeProfile ->
            mutableUiState.update {
                it.copy(
                    loginProfileId = activeProfile.id,
                    loginForm = it.loginForm.copy(serverAddress = activeProfile.baseUrl),
                    savedLoginAccounts = it.savedLoginAccounts,
                )
            }
            loadCredential(activeProfile.id)
            loadSavedLoginAccounts(runtime.serverProfiles)
        }
        initialSessionRestoreJob = viewModelScope.launch {
            try {
                val result = withContext(runtimeDispatcher) { runtime.start() }
                if (result is RuntimeOperationResult.Failure) showFnosReauthentication(result.error)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableUiState.update {
                    it.copy(
                        operationErrorCode = "RUNTIME_FAILURE",
                        operationErrorKind = AppErrorKind.ServerFailure,
                    )
                }
            }
        }
    }

    private var mobileJob: Job? = null
    private var networkJob: Job? = null
    private var pendingRequest: MobileSignInRequest? = null
    private var resumePassword = false

    override fun scanInvitation(text: String) {
        beginMobileLogin(text, uiState.value.mobileAccess.gateway.orEmpty(), addressOnly = false)
    }

    override fun loginWithFnos(address: String) = beginMobileLogin("", address, false)

    private fun beginMobileLogin(text: String, gateway: String, addressOnly: Boolean) {
        val request = MobileSignInRequest(
            invitation = text, deviceName = android.os.Build.MODEL.orEmpty(), fnosAddress = gateway,
            addressOnly = addressOnly, preferLocal = appContext?.prefersLocalRoute() ?: true,
        )
        submitMobile(request, null)
    }

    private fun submitMobile(request: MobileSignInRequest, web: FnosWebSession?) {
        if (uiState.value.operationInProgress) return
        pendingRequest = request
        mutableUiState.update { it.clearLoginFeedback().copy(mobileAccess = MobileAccessState(checking = true)) }
        mobileJob = viewModelScope.launch {
            cancelInitialSessionRestore()
            val result = performRuntimeOperation {
                runtime.signIn(request, web) {
                    mutableUiState.update { it.copy(mobileAccess = MobileAccessState(checking = true, awaitingApproval = true)) }
                }
            }
            val error = (result as? RuntimeOperationResult.Failure)?.error
            val address = error?.parameters?.get("baseUrl")
            if (error != null && address != null && error.code == "FNOS_LOGIN_REQUIRED") {
                if (address.startsWith("https://") && web == null) {
                    mutableUiState.update { it.copy(mobileAccess = MobileAccessState(webAddress = address)) }
                } else {
                    pendingRequest = null
                    resumePassword = false
                    val message = if (address.startsWith("https://")) error.code else "FNOS_HTTPS"
                    mutableUiState.update { it.copy(mobileAccess = MobileAccessState(message = message, gateway = address)) }
                }
                return@launch
            }
            pendingRequest = null
            val resume = resumePassword
            resumePassword = false
            if (result is RuntimeOperationResult.Success) {
                if (result.outcomeCode == "ADDRESS_READY") {
                    val selected = result.parameters["baseUrl"].orEmpty()
                    updateLoginServerAddress(selected)
                    mutableUiState.update { it.copy(mobileAccess = MobileAccessState()) }
                    if (resume) loginFromEntry()
                } else if (result.parameters["fnosSubject"] == null) {
                    mutableUiState.update { it.copy(mobileAccess = MobileAccessState()) }
                }
            } else {
                val through = address?.takeIf { error.code == "FNOS_BINDING_REQUIRED" || error.code == "FNOS_IDENTITY_UNAVAILABLE" }
                if (through != null) updateLoginServerAddress(through)
                mutableUiState.update { it.copy(mobileAccess = MobileAccessState(
                    message = error?.parameters?.get("loginReason") ?: error?.code ?: "RUNTIME_FAILURE",
                    gateway = through ?: request.fnosAddress.takeIf { value ->
                        request.invitation.isNotBlank() && value.isNotBlank() && it.loginForm.serverAddress == value
                    },
                )) }
            }
        }
    }

    override fun finishFnosWebLogin(address: String?, cookies: String?) {
        val request = pendingRequest
        if (address == null || request == null || address != uiState.value.mobileAccess.webAddress || cookies == null) {
            cancelMobileLogin()
        } else {
            submitMobile(request, FnosWebSession(address, cookies))
        }
    }

    override fun cancelMobileLogin() {
        mobileJob?.cancel()
        pendingRequest = null
        resumePassword = false
        mutableUiState.update { it.clearLoginFeedback().copy(mobileAccess = MobileAccessState()) }
    }

    override fun forgetFnos(address: String) {
        if (uiState.value.operationInProgress) return
        viewModelScope.launch {
            val result = performRuntimeOperation { runtime.forgetFnos(address) }
            val message = when (result) {
                is RuntimeOperationResult.Success -> null
                is RuntimeOperationResult.Failure -> result.error.parameters["loginReason"] ?: result.error.code
                null -> "RUNTIME_FAILURE"
            }
            mutableUiState.update { it.copy(mobileAccess = MobileAccessState(message = message)) }
        }
    }

    override fun answerBinding(confirm: Boolean) {
        val offer = uiState.value.mobileAccess.offer ?: return
        mutableUiState.update { it.copy(mobileAccess = MobileAccessState()) }
        if (!confirm) return
        viewModelScope.launch {
            val result = performRuntimeOperation { runtime.bindFnos(offer.subject, offer.userId) }
            val message = when (result) {
                is RuntimeOperationResult.Success -> null
                is RuntimeOperationResult.Failure -> result.error.parameters["loginReason"] ?: result.error.code
                null -> "RUNTIME_FAILURE"
            }
            mutableUiState.update { it.copy(mobileAccess = MobileAccessState(message = message)) }
        }
    }

    override fun dismissMobileMessage() = mutableUiState.update { it.clearLoginFeedback() }

    private fun MainUiState.clearLoginFeedback(form: LoginFormState = loginForm) = copy(
        mobileAccess = mobileAccess.copy(message = null),
        operationErrorCode = null,
        operationErrorKind = null,
        loginForm = form.clearErrors(),
    )

    fun onNetworkChanged(preferLocal: Boolean) {
        if (uiState.value.session !is AppSession.Authenticated || uiState.value.operationInProgress) return
        val previous = networkJob
        networkJob = viewModelScope.launch {
            previous?.cancelAndJoin()
            val result = withContext(runtimeDispatcher) { runtime.networkChanged(preferLocal) }
            if (result is RuntimeOperationResult.Failure) showFnosReauthentication(result.error)
        }
    }

    private fun showFnosReauthentication(error: AppError) {
        if (error.code != "FNOS_LOGIN_REQUIRED") return
        val gateway = error.parameters["baseUrl"] ?: return
        mutableUiState.update { it.copy(mobileAccess = MobileAccessState(message = error.code, gateway = gateway)) }
    }

    fun updateServerDisplayName(value: String) = mutableUiState.update {
        it.copy(serverForm = it.serverForm.copy(displayName = value, displayNameError = null))
    }

    fun updateServerBaseUrl(value: String) = mutableUiState.update {
        it.copy(serverForm = it.serverForm.copy(rawBaseUrl = value, baseUrlError = null))
    }

    fun openServerCenter() {
        val activeProfile = runtime.serverProfiles.singleOrNull { it.isActive }
        mutableUiState.update {
            it.copy(
                showServerCenter = true,
                showServerEditor = false,
                selectedProfileId = null,
                loginProfileId = activeProfile?.id ?: it.loginProfileId,
                loginForm = it.loginForm.copy(
                    serverAddress = activeProfile?.baseUrl ?: it.loginForm.serverAddress,
                    invalidCredentials = false,
                ),
                operationErrorCode = null,
                operationErrorKind = null,
            )
        }
        if (activeProfile != null) {
            loadedCredentialProfileId = null
            loadCredential(activeProfile.id)
        }
    }

    fun closeServerCenter() = mutableUiState.update {
        it.copy(showServerCenter = false, showServerEditor = false, selectedProfileId = null, operationErrorCode = null)
    }

    fun selectServerProfile(profileId: String) = mutableUiState.update {
        it.copy(selectedProfileId = profileId, operationErrorCode = null)
    }

    fun closeServerDetail() = mutableUiState.update { it.copy(selectedProfileId = null, operationErrorCode = null) }

    fun openAddServer() = mutableUiState.update {
        it.copy(
            showServerCenter = it.showServerCenter || it.serverProfiles.isNotEmpty(),
            showServerEditor = true,
            serverEditorMode = ServerEditorMode.Add,
            editingProfileId = null,
            serverForm = ServerFormState(),
            operationErrorCode = null,
        )
    }

    fun openEditServer(profileId: String) {
        val profile = mutableUiState.value.serverProfiles.firstOrNull { it.id == profileId } ?: return
        mutableUiState.update {
            it.copy(
                showServerEditor = true,
                serverEditorMode = ServerEditorMode.Edit,
                editingProfileId = profileId,
                serverForm = ServerFormState(profile.displayName, profile.baseUrl),
                operationErrorCode = null,
            )
        }
    }

    fun closeServerEditor() = mutableUiState.update {
        it.copy(showServerEditor = false, editingProfileId = null, operationErrorCode = null)
    }

    fun reopenConnectionDraft() = mutableUiState.update {
        it.copy(showServerEditor = true, serverEditorMode = ServerEditorMode.Add, operationErrorCode = null)
    }

    fun saveServer() {
        val state = mutableUiState.value
        val draft = validatedServerDraft(state.serverForm) ?: return
        viewModelScope.launch {
            val result = performRuntimeOperation {
                if (state.serverEditorMode == ServerEditorMode.Edit) {
                    runtime.editServer(requireNotNull(state.editingProfileId), draft)
                } else {
                    runtime.connectServer(draft)
                }
            }
            if (result is RuntimeOperationResult.Success) {
                mutableUiState.update {
                    val returnToDetail = state.serverEditorMode == ServerEditorMode.Edit &&
                        runtime.currentSession is AppSession.Authenticated
                    it.copy(
                        showServerEditor = false,
                        showServerCenter = returnToDetail,
                        selectedProfileId = state.editingProfileId.takeIf { returnToDetail },
                    )
                }
            }
        }
    }

    fun retryServerConnection() = launchOperation { runtime.retry() }
    fun permanentlyIgnoreTlsAndConnect() = launchOperation { runtime.acceptInsecureTls() }
    fun switchServer(profileId: String) = launchOperation { runtime.switchServer(profileId) }
    fun removeServer(profileId: String) = launchOperation { runtime.removeServer(profileId) }
    fun restoreSystemTrust(profileId: String) = launchOperation { runtime.restoreSystemTrust(profileId) }
    fun retrySession() = launchOperation { runtime.refreshCurrentSession() }
    fun requireReauthentication() = retrySession()

    suspend fun refreshSessionAwaitingCompletion() {
        performRuntimeOperation { runtime.refreshCurrentSession() }
    }

    fun logout() {
        viewModelScope.launch {
            try {
                logoutAwaitingCompletion(purgeNamespace = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SettingsLifecycleFailure) {
                // performRuntimeOperation already published the stable UI failure.
            }
        }
    }

    suspend fun purgeCurrentNamespace() {
        val session = runtime.currentSession as? AppSession.Authenticated
        if (session != null && appContext != null) {
            val context = ContentRequestContext(session.profile, session.identity.namespace)
            try {
                (appContext.applicationContext as? com.ermao.library.ErmaoLibraryApplication)
                    ?.offlineLibrary?.purge(session.identity.namespace)
                AndroidCoverCache.clearNamespace(appContext, context)
                AndroidReaderPrivateStateStore.clearNamespace(
                    appContext,
                    ReaderSyncNamespace(
                        session.identity.namespace.serverIdentity,
                        session.identity.namespace.userId,
                        session.identity.namespace.authorizationVersion,
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                throw CachePurgeFailure(error)
            }
        }
    }

    suspend fun logoutAwaitingCompletion(purgeNamespace: Boolean) {
        val result = performRuntimeOperation {
            if (purgeNamespace) purgeCurrentNamespace()
            runtime.logout()
        }
        if (runtime.currentSession !is AppSession.Authenticated) {
            localeController?.restoreSystemLanguage()
        }
        if (result !is RuntimeOperationResult.Success) throw SettingsLifecycleFailure()
    }

    fun onForegrounded() {
        if (mutableUiState.value.operationInProgress || pendingRequest != null) return
        when (mutableUiState.value.session) {
            is AppSession.Authenticated ->
                launchOperation { runtime.refreshCurrentSession() }
            else -> Unit
        }
    }

    fun updateLoginAccount(value: String) = mutableUiState.update {
        it.clearLoginFeedback(it.loginForm.copy(account = value))
    }

    fun updateLoginPassword(value: String) = mutableUiState.update {
        it.clearLoginFeedback(it.loginForm.copy(password = value))
    }

    fun updateLoginServerAddress(value: String) {
        val url = resolveLoginAddress(value)?.value
        val matchingProfileId = mutableUiState.value.serverProfiles
            .firstOrNull { profile -> profile.baseUrl == url }
            ?.id
        mutableUiState.update {
            val switching = it.loginProfileId != null && it.loginProfileId != matchingProfileId
            it.copy(
                loginProfileId = matchingProfileId,
                mobileAccess = if (url != null && it.mobileAccess.gateway == url) it.mobileAccess.copy(message = null) else MobileAccessState(),
                loginForm = if (switching) LoginFormState(serverAddress = value)
                    else it.loginForm.clearErrors().copy(serverAddress = value),
                operationErrorCode = null,
                operationErrorKind = null,
            )
        }
        if (matchingProfileId != null) loadCredential(matchingProfileId) else loadedCredentialProfileId = null
    }

    fun selectLoginServer(profileId: String) {
        val profile = mutableUiState.value.serverProfiles.firstOrNull { it.id == profileId } ?: return
        mutableUiState.update {
            it.copy(
                loginProfileId = profileId,
                loginForm = LoginFormState(serverAddress = profile.baseUrl),
                mobileAccess = MobileAccessState(),
                operationErrorCode = null,
                operationErrorKind = null,
            )
        }
        loadedCredentialProfileId = null
        loadCredential(profileId)
    }

    fun loginFromEntry() {
        val state = mutableUiState.value
        if (state.operationInProgress) return
        val form = state.loginForm
        val destination = form.destination
        val accountRequired = form.account.isBlank()
        val passwordRequired = form.password.isBlank()
        if (destination == null || accountRequired || passwordRequired) {
            mutableUiState.update {
                it.clearLoginFeedback().copy(
                    loginForm = it.loginForm.clearErrors().copy(
                        serverAddressError = destination == null,
                        accountRequired = accountRequired,
                        passwordRequired = passwordRequired,
                    ),
                )
            }
            return
        }

        launchEntryLogin(destination.value, form.account.trim(), form.password, acceptUnsafeTls = false)
    }

    fun acceptUnsafeTlsAndLogin() {
        if (mutableUiState.value.operationInProgress) return
        val form = mutableUiState.value.loginForm
        val destination = form.destination ?: return
        if (form.account.isBlank() || form.password.isBlank()) return
        launchEntryLogin(destination.value, form.account.trim(), form.password, acceptUnsafeTls = true)
    }

    fun deleteDisplayedServer() {
        val profileId = mutableUiState.value.loginProfileId
        if (profileId == null) {
            clearLoginEntry()
            return
        }
        viewModelScope.launch {
            val result = performRuntimeOperation { runtime.removeServer(profileId) }
            if (result is RuntimeOperationResult.Success) {
                var credentialRemovalFailed = false
                try {
                    withContext(runtimeDispatcher) { credentialStore.remove(profileId) }
                } catch (_: Exception) {
                    credentialRemovalFailed = true
                }
                clearLoginEntry()
                if (credentialRemovalFailed) {
                    mutableUiState.update {
                        it.copy(
                            operationErrorCode = "CREDENTIAL_STORAGE_FAILED",
                            operationErrorKind = AppErrorKind.StorageFailure,
                        )
                    }
                }
            }
        }
    }

    fun updateSetupName(value: String) = mutableUiState.update {
        it.copy(setupForm = it.setupForm.copy(name = value, nameError = null))
    }
    fun updateSetupAccount(value: String) = mutableUiState.update {
        it.copy(setupForm = it.setupForm.copy(account = value, accountError = null))
    }
    fun updateSetupPassword(value: String) = mutableUiState.update {
        it.copy(setupForm = it.setupForm.copy(password = value, passwordError = null, confirmationError = null))
    }
    fun updateSetupConfirmation(value: String) = mutableUiState.update {
        it.copy(setupForm = it.setupForm.copy(passwordConfirmation = value, confirmationError = null))
    }

    fun setupInitialAdmin(locale: String) {
        val form = mutableUiState.value.setupForm
        val validated = form.validated()
        if (validated != form) {
            mutableUiState.update { it.copy(setupForm = validated) }
            return
        }
        val account = form.account.trim()
        val password = form.password
        viewModelScope.launch {
            val result = performRuntimeOperation {
                runtime.setupInitialAdmin(form.name, form.account, form.password, locale)
            }
            if (result is RuntimeOperationResult.Failure && result.error.kind == AppErrorKind.Validation) {
                applySetupFieldErrors(result.error)
            }
            if (result is RuntimeOperationResult.Success && result.outcomeCode == "SETUP_ALREADY_COMPLETED") {
                mutableUiState.update { it.copy(setupForm = SetupFormState()) }
            }
            if (result is RuntimeOperationResult.Success && runtime.currentSession is AppSession.Authenticated) {
                val profileId = runtime.serverProfiles.singleOrNull { it.isActive }?.id
                if (profileId != null) saveCredential(profileId, account, password)
            }
        }
    }

    fun dismissOperationError() = mutableUiState.update {
        it.copy(operationErrorCode = null, operationErrorKind = null)
    }

    private suspend fun submitEntryLogin(
        baseUrl: String,
        account: String,
        password: String,
        acceptUnsafeTls: Boolean,
    ) {
        val result = performRuntimeOperation {
            if (acceptUnsafeTls) {
                runtime.loginToServerAcceptingInsecureTls(baseUrl, account, password)
            } else {
                runtime.loginToServer(baseUrl, account, password)
            }
        }
        if (result is RuntimeOperationResult.Failure && result.error.code == "FNOS_LOGIN_REQUIRED") {
            resumePassword = true
            beginMobileLogin("", baseUrl, true)
        } else if (result is RuntimeOperationResult.Success && runtime.currentSession is AppSession.Authenticated) {
            val profileId = runtime.serverProfiles.singleOrNull { it.isActive }?.id
            if (profileId != null) {
                saveCredential(profileId, account, password)
            }
        } else if (result is RuntimeOperationResult.Failure &&
            (result.error.code == "INVALID_CREDENTIALS" ||
                (runtime.currentSession as? AppSession.LoginFailed)?.reasonCode == "INVALID_CREDENTIALS")
        ) {
            mutableUiState.update {
                it.copy(loginForm = it.loginForm.copy(invalidCredentials = true))
            }
        }
    }

    private fun launchEntryLogin(
        baseUrl: String,
        account: String,
        password: String,
        acceptUnsafeTls: Boolean,
    ) {
        mutableUiState.update {
            it.clearLoginFeedback().copy(operationInProgress = true)
        }
        viewModelScope.launch {
            cancelInitialSessionRestore()
            submitEntryLogin(baseUrl, account, password, acceptUnsafeTls)
        }
    }

    private suspend fun cancelInitialSessionRestore() {
        val restoreJob = initialSessionRestoreJob ?: return
        initialSessionRestoreJob = null
        restoreJob.cancelAndJoin()
    }

    private suspend fun saveCredential(profileId: String, account: String, password: String) {
        try {
            withContext(runtimeDispatcher) {
                credentialStore.save(profileId, SavedLoginCredential(account, password))
            }
            loadedCredentialProfileId = null
            mutableUiState.update {
                it.copy(savedLoginAccounts = it.savedLoginAccounts + (profileId to account))
            }
        } catch (_: Exception) {
            mutableUiState.update {
                it.copy(
                    operationErrorCode = "CREDENTIAL_STORAGE_FAILED",
                    operationErrorKind = AppErrorKind.StorageFailure,
                )
            }
        }
    }

    private fun loadCredential(profileId: String) {
        if (loadedCredentialProfileId == profileId) return
        loadedCredentialProfileId = profileId
        viewModelScope.launch {
            val credential = withContext(runtimeDispatcher) { credentialStore.load(profileId) } ?: return@launch
            mutableUiState.update { state ->
                if (state.loginProfileId != profileId) state else state.copy(
                    loginForm = state.loginForm.copy(account = credential.account, password = credential.password),
                    savedLoginAccounts = state.savedLoginAccounts + (profileId to credential.account),
                )
            }
        }
    }

    private fun loadSavedLoginAccounts(profiles: List<ServerProfileSnapshot>) {
        viewModelScope.launch {
            val accounts = withContext(runtimeDispatcher) {
                profiles.mapNotNull { profile ->
                    runCatching { credentialStore.load(profile.id) }
                        .getOrNull()
                        ?.account
                        ?.let { profile.id to it }
                }.toMap()
            }
            mutableUiState.update { it.copy(savedLoginAccounts = accounts) }
        }
    }

    private fun clearLoginEntry() {
        loadedCredentialProfileId = null
        mutableUiState.update {
            it.copy(
                showServerCenter = false,
                loginProfileId = null,
                loginForm = LoginFormState(),
                mobileAccess = MobileAccessState(),
                operationErrorCode = null,
                operationErrorKind = null,
            )
        }
    }

    private fun validatedServerDraft(form: ServerFormState): ServerConnectionDraft? {
        val nameError = ServerFormError.RequiredDisplayName.takeIf { form.displayName.isBlank() }
        val urlError = ServerFormError.InvalidBaseUrl.takeIf {
            ServerBaseUrl.parse(form.rawBaseUrl) !is ServerBaseUrlParseResult.Valid
        }
        if (nameError != null || urlError != null) {
            mutableUiState.update {
                it.copy(serverForm = it.serverForm.copy(displayNameError = nameError, baseUrlError = urlError))
            }
            return null
        }
        val tlsMode = mutableUiState.value.editingProfileId
            ?.let { id -> mutableUiState.value.serverProfiles.firstOrNull { it.id == id }?.tlsMode }
            ?: TlsMode.SystemTrust
        return ServerConnectionDraft(form.displayName.trim(), form.rawBaseUrl.trim(), tlsMode)
    }

    private fun SetupFormState.validated(): SetupFormState {
        val normalizedAccount = account.trim()
        return copy(
            nameError = SetupFieldError.Required.takeIf { name.isBlank() },
            accountError = when {
                normalizedAccount.isBlank() -> SetupFieldError.Required
                !com.ermao.library.shared.modules.auth.isValidNewAccount(normalizedAccount) -> SetupFieldError.InvalidAccount
                else -> null
            },
            passwordError = when {
                password.isBlank() -> SetupFieldError.Required
                password.length < com.ermao.library.shared.modules.auth.MIN_NEW_PASSWORD_LENGTH -> SetupFieldError.PasswordTooShort
                else -> null
            },
            confirmationError = when {
                passwordConfirmation.isBlank() -> SetupFieldError.Required
                passwordConfirmation != password -> SetupFieldError.PasswordMismatch
                else -> null
            },
        )
    }

    private fun applySetupFieldErrors(error: AppError) {
        val fields = error.fieldErrors.keys
        mutableUiState.update {
            it.copy(
                setupForm = it.setupForm.copy(
                    nameError = SetupFieldError.Rejected.takeIf { "name" in fields },
                    accountError = SetupFieldError.Rejected.takeIf { "account" in fields },
                    passwordError = SetupFieldError.Rejected.takeIf { "password" in fields },
                ),
            )
        }
    }

    private fun launchOperation(operation: suspend () -> RuntimeOperationResult) {
        viewModelScope.launch { performRuntimeOperation(operation) }
    }

    private suspend fun performRuntimeOperation(
        operation: suspend () -> RuntimeOperationResult,
    ): RuntimeOperationResult? {
        mutableUiState.update { it.copy(operationInProgress = true, operationErrorCode = null) }
        return try {
            networkJob?.cancelAndJoin()
            withContext(runtimeDispatcher) { operation() }.also { result ->
                mutableUiState.update { current ->
                    val directive = (result as? RuntimeOperationResult.Success)?.navigationDirective
                    val params = (result as? RuntimeOperationResult.Success)?.parameters.orEmpty()
                    val binding = params["fnosSubject"]?.let { subject ->
                        BindingOffer(subject, params["fnosUsername"].orEmpty(), params["userId"].orEmpty(), params["account"].orEmpty())
                    }
                    current.copy(
                        mobileAccess = if (binding != null) MobileAccessState(offer = binding) else current.mobileAccess,
                        serverProfiles = runtime.serverProfiles,
                        operationInProgress = false,
                        operationErrorCode = (result as? RuntimeOperationResult.Failure)?.error?.code
                            ?: (result as? RuntimeOperationResult.Success)?.outcomeCode?.takeIf { it == "ACCOUNT_DISABLED" },
                        operationErrorKind = (result as? RuntimeOperationResult.Failure)?.error?.kind,
                        showServerCenter = when (directive) {
                            NavigationDirective.ResetAllStacksHome -> false
                            NavigationDirective.ShowServerProfiles ->
                                current.showServerCenter && runtime.serverProfiles.isNotEmpty()
                            NavigationDirective.KeepCurrentStacks,
                            NavigationDirective.RestoreSelectedTab,
                            NavigationDirective.RevalidatePrivateShell,
                            NavigationDirective.HidePrivateShell,
                            null,
                            -> current.showServerCenter
                        },
                        selectedProfileId = if (directive == NavigationDirective.ResetAllStacksHome) null else current.selectedProfileId,
                        shellEpoch = if (directive == NavigationDirective.ResetAllStacksHome) current.shellEpoch + 1 else current.shellEpoch,
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            mutableUiState.update { it.copy(operationInProgress = false) }
            throw cancelled
        } catch (_: CachePurgeFailure) {
            mutableUiState.update {
                it.copy(
                    operationInProgress = false,
                    operationErrorCode = "CACHE_PURGE_FAILED",
                    operationErrorKind = AppErrorKind.StorageFailure,
                )
            }
            null
        } catch (_: Exception) {
            mutableUiState.update {
                it.copy(
                    operationInProgress = false,
                    operationErrorCode = "RUNTIME_FAILURE",
                    operationErrorKind = AppErrorKind.ServerFailure,
                )
            }
            null
        }
    }

    override fun onCleared() {
        observation.cancel()
        mobileJob?.cancel()
        networkJob?.cancel()
        super.onCleared()
    }

    companion object {
        fun factory(
            runtime: MobileRuntime,
            credentialStore: LoginCredentialStore = NoOpLoginCredentialStore,
            appContext: Context? = null,
            localeController: AppLocaleController? = null,
            initialLoginForm: LoginFormState = LoginFormState(),
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                MainViewModel(
                    runtime = runtime,
                    credentialStore = credentialStore,
                    appContext = appContext,
                    localeController = localeController,
                    initialLoginForm = initialLoginForm,
                )
            }
        }
    }
}

private class CachePurgeFailure(cause: Throwable) : Exception(cause)
private class SettingsLifecycleFailure : Exception()


private fun AppSession.keepsSetupSecrets(): Boolean = when (this) {
    is AppSession.SetupRequired,
    is AppSession.SettingUp,
    is AppSession.SetupFailed,
    -> true
    else -> false
}

private fun AppSession.lastKnownAccount(): String? = when (this) {
    is AppSession.Authenticated -> identity.account
    is AppSession.SessionExpired -> lastKnownIdentity?.account
    is AppSession.LoginFailed -> account
    is AppSession.AccountDisabled -> account
    else -> null
}

private fun AppSession.profileIdOrNull(): String? = when (this) {
    is AppSession.SetupRequired -> profile.id
    is AppSession.SettingUp -> profile.id
    is AppSession.SetupFailed -> profile.id
    is AppSession.SignedOut -> profile.id
    is AppSession.Authenticating -> profile.id
    is AppSession.LoginFailed -> profile.id
    is AppSession.AccountDisabled -> profile.id
    is AppSession.Authenticated -> profile.id
    is AppSession.SessionExpired -> profile.id
    else -> null
}

private fun AppSession.profileBaseUrlOrNull(): String? = when (this) {
    is AppSession.SetupRequired -> profile.baseUrl.value
    is AppSession.SettingUp -> profile.baseUrl.value
    is AppSession.SetupFailed -> profile.baseUrl.value
    is AppSession.SignedOut -> profile.baseUrl.value
    is AppSession.Authenticating -> profile.baseUrl.value
    is AppSession.LoginFailed -> profile.baseUrl.value
    is AppSession.AccountDisabled -> profile.baseUrl.value
    is AppSession.Authenticated -> profile.baseUrl.value
    is AppSession.SessionExpired -> profile.baseUrl.value
    is AppSession.CheckingServer -> draft.rawBaseUrl
    is AppSession.ServerConnectionFailed -> draft.rawBaseUrl
    is AppSession.TlsRisk -> draft.rawBaseUrl
    is AppSession.IncompatibleServer -> draft.rawBaseUrl
    AppSession.NoServer -> null
}

private fun AppSession.draftOrNull(): ServerConnectionDraft? = when (this) {
    is AppSession.CheckingServer -> draft
    is AppSession.ServerConnectionFailed -> draft
    is AppSession.TlsRisk -> draft
    is AppSession.IncompatibleServer -> draft
    else -> null
}

private fun ServerConnectionDraft.toFormState() = ServerFormState(displayName, rawBaseUrl)
