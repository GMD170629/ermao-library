package com.ermao.library.shared.modules.auth.application

import com.ermao.library.shared.core.network.ApiResult
import com.ermao.library.shared.core.network.AppError
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.core.network.CookieVault
import com.ermao.library.shared.core.network.fnosCookieKey
import com.ermao.library.shared.core.network.forgetFnosSession
import com.ermao.library.shared.core.network.saveFnosSession
import com.ermao.library.shared.core.network.scopeLegacySession
import com.ermao.library.shared.modules.auth.MobileSignInRequest
import com.ermao.library.shared.modules.auth.FnosWebSession
import com.ermao.library.shared.modules.auth.PairingObserver
import com.ermao.library.shared.modules.auth.MobileRuntime
import com.ermao.library.shared.modules.auth.NavigationDirective
import com.ermao.library.shared.modules.auth.Observation
import com.ermao.library.shared.modules.auth.RuntimeOperationResult
import com.ermao.library.shared.modules.auth.SessionObserver
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.auth.domain.ServerConnectionFailureCode
import com.ermao.library.shared.modules.auth.domain.EpochMillisClock
import com.ermao.library.shared.modules.auth.domain.SessionIdentity
import com.ermao.library.shared.modules.auth.domain.SystemEpochMillisClock
import com.ermao.library.shared.modules.auth.domain.VerifiedSessionRecord
import com.ermao.library.shared.modules.servers.ProfileIdGenerator
import com.ermao.library.shared.modules.servers.RandomProfileIdGenerator
import com.ermao.library.shared.modules.servers.application.DuplicateServerIdentityException
import com.ermao.library.shared.modules.servers.application.ServerProbe
import com.ermao.library.shared.modules.servers.application.ServerProbeResult
import com.ermao.library.shared.modules.servers.application.ServerProfileRepository
import com.ermao.library.shared.modules.servers.application.orderedRoutes
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerConnectionDraft
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.ServerProfileSnapshot
import com.ermao.library.shared.modules.servers.domain.TlsMode
import com.ermao.library.shared.modules.servers.domain.toSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Platform facade for the bootstrap gate. Business work is delegated to the server probe,
 * authentication gateway and repositories; no transport wire crosses here.
 */
class DefaultMobileRuntime(
    private val profileRepository: ServerProfileRepository,
    private val cookieVault: CookieVault,
    private val verifiedSessionRepository: VerifiedSessionRepository,
    private val serverProbe: ServerProbe,
    private val authGateway: AuthGateway,
    private val clock: EpochMillisClock = SystemEpochMillisClock,
    private val profileIdGenerator: ProfileIdGenerator = RandomProfileIdGenerator(),
) : MobileRuntime {
    private val observers = mutableSetOf<SessionObserver>()
    private var lastConnectionDraft: ServerConnectionDraft? = null
    private var cachedProfiles = emptyList<ServerProfile>()
    private val draftIds = mutableMapOf<ServerBaseUrl, String>()
    private var scannedRoutes: PhoneInvitation? = null
    private var pendingFnos: Pair<ServerBaseUrl, FnosAccount>? = null

    override var currentSession: AppSession = AppSession.NoServer
        private set

    override val serverProfiles: List<ServerProfileSnapshot>
        get() = cachedProfiles.map(ServerProfile::toSnapshot)

    override fun observeSession(observer: SessionObserver): Observation {
        observers += observer
        observer.onSessionChanged(currentSession)
        return Observation { observers -= observer }
    }

    override suspend fun start(): RuntimeOperationResult = storageGuard {
        reloadProfiles()
        cachedProfiles.filterNot { it.isActive }.forEach { cookieVault.scopeLegacySession(it) }
        val profile = cachedProfiles.singleOrNull(ServerProfile::isActive)
        if (profile == null) {
            transition(AppSession.NoServer)
            success("NO_ACTIVE_SERVER", NavigationDirective.ShowServerProfiles)
        } else restoreSavedProfile(profile)
    }

    override suspend fun connectServer(command: ServerConnectionDraft): RuntimeOperationResult {
        lastConnectionDraft = command
        val sessionBeforeConnect = currentSession
        val parsed = ServerBaseUrl.parse(command.rawBaseUrl) as? ServerBaseUrlParseResult.Valid
            ?: return failConnection(command, invalidServerAddress())
        val provisional = ServerProfile(
            id = profileIdGenerator.generate(),
            displayName = command.displayName.trim().ifEmpty { parsed.baseUrl.origin },
            baseUrl = parsed.baseUrl,
            serverIdentity = "pending",
            isActive = false,
            tlsMode = command.tlsMode,
        )
        transition(AppSession.CheckingServer(command))
        return when (val probe = serverProbe.probe(provisional)) {
            is ServerProbeResult.Failure -> handleProbeFailure(command, probe)
            is ServerProbeResult.Compatible -> storageGuard {
                if (cachedProfiles.any { it.serverIdentity == probe.serverIdentity }) {
                    transition(AppSession.ServerConnectionFailed(command, ServerConnectionFailureCode.ProtocolViolation))
                    return@storageGuard failure(AppError(AppErrorKind.Conflict, "SERVER_ALREADY_SAVED"))
                }
                val profile = provisional.copy(serverIdentity = probe.serverIdentity, isActive = true)
                val previousActiveId = cachedProfiles.singleOrNull(ServerProfile::isActive)?.id
                when (val resolution = preflightGate(profile)) {
                    is GateResolution.Failed -> {
                        transition(AppSession.ServerConnectionFailed(command, ServerConnectionFailureCode.Unavailable))
                        failure(resolution.error)
                    }
                    else -> commitNewProfile(profile, resolution, previousActiveId, sessionBeforeConnect)
                }
            }
        }
    }

    override suspend fun editServer(
        profileId: String,
        command: ServerConnectionDraft,
    ): RuntimeOperationResult {
        val existing = findProfile(profileId) ?: return unknownProfile(profileId)
        val parsed = ServerBaseUrl.parse(command.rawBaseUrl) as? ServerBaseUrlParseResult.Valid
            ?: return failure(invalidServerAddress())
        val candidate = existing.copy(
            displayName = command.displayName.trim().ifEmpty { parsed.baseUrl.origin },
            baseUrl = parsed.baseUrl,
            tlsMode = command.tlsMode,
        )
        return when (val probe = serverProbe.probe(candidate)) {
            is ServerProbeResult.Failure -> failure(probe)
            is ServerProbeResult.Compatible -> {
                val currentCandidate = candidate.copy(serverIdentity = probe.serverIdentity)
                storageGuard {
                    try {
                        profileRepository.upsert(currentCandidate)
                        if (currentCandidate.baseUrl != existing.baseUrl) {
                            cookieVault.clear(profileId)
                            verifiedSessionRepository.removeSession(profileId)
                        }
                        reloadProfiles()
                        if (currentCandidate.isActive) restore(currentCandidate)
                        else success("SERVER_UPDATED")
                    } catch (cancelled: CancellationException) {
                        profileRepository.upsert(existing)
                        reloadProfiles()
                        throw cancelled
                    } catch (error: Exception) {
                        profileRepository.upsert(existing)
                        reloadProfiles()
                        throw error
                    }
                }
            }
        }
    }

    override suspend fun switchServer(profileId: String): RuntimeOperationResult {
        val target = findProfile(profileId) ?: return unknownProfile(profileId)
        if (target.isActive) return success("SERVER_ALREADY_ACTIVE")
        val previousSession = currentSession
        val candidate = target.copy(isActive = false)
        return when (val probe = serverProbe.probe(candidate)) {
            is ServerProbeResult.Failure -> {
                transition(previousSession)
                failure(probe)
            }
            is ServerProbeResult.Compatible -> {
                val currentTarget = target.withVerifiedServer(probe.serverIdentity)
                when (val resolution = preflightGate(currentTarget)) {
                    is GateResolution.Failed -> {
                        transition(previousSession)
                        failure(resolution.error)
                    }
                    else -> commitServerSwitch(
                        target = currentTarget,
                        resolution = resolution,
                        previousSession = previousSession,
                    )
                }
            }
        }
    }

    override suspend fun removeServer(profileId: String): RuntimeOperationResult {
        val profile = findProfile(profileId) ?: return unknownProfile(profileId)
        return storageGuard {
            cookieVault.clear(profileId)
            cookieVault.clear(fnosCookieKey(profileId))
            verifiedSessionRepository.removeSession(profileId)
            profileRepository.remove(profileId)
            reloadProfiles()
            if (profile.isActive) transition(AppSession.NoServer)
            success("SERVER_REMOVED", NavigationDirective.ShowServerProfiles)
        }
    }

    override suspend fun restoreSystemTrust(profileId: String): RuntimeOperationResult {
        val profile = findProfile(profileId) ?: return unknownProfile(profileId)
        val updated = profile.copy(tlsMode = TlsMode.SystemTrust)
        return storageGuard {
            profileRepository.upsert(updated)
            cookieVault.clear(profileId)
            verifiedSessionRepository.removeSession(profileId)
            reloadProfiles()
            if (updated.isActive) restore(updated)
            else success("SYSTEM_TRUST_RESTORED")
        }
    }

    override suspend fun acceptInsecureTls(): RuntimeOperationResult {
        val draft = (currentSession as? AppSession.TlsRisk)?.draft
            ?: return failure(AppError(AppErrorKind.InvalidRequest, "TLS_CONFIRMATION_NOT_PENDING"))
        val existing = cachedProfiles.singleOrNull(ServerProfile::isActive)?.takeIf {
            it.baseUrl.value == draft.rawBaseUrl
        }
        val insecureDraft = draft.copy(tlsMode = TlsMode.InsecureSkipAllValidation)
        return if (existing == null) connectServer(insecureDraft) else editServer(existing.id, insecureDraft)
    }

    override suspend fun retry(): RuntimeOperationResult {
        val draft = when (val session = currentSession) {
            is AppSession.ServerConnectionFailed -> session.draft
            is AppSession.IncompatibleServer -> session.draft
            is AppSession.TlsRisk -> session.draft
            else -> lastConnectionDraft
        }
        if (draft != null && currentProfile() == null) return connectServer(draft)
        return refreshCurrentSession()
    }

    override suspend fun login(account: String, password: String): RuntimeOperationResult {
        val profile = currentProfile() ?: return noActiveServer()
        val previousIdentity = lastKnownIdentity()
        transition(AppSession.Authenticating(profile))
        return when (val result = authGateway.login(profile, account.trim(), password)) {
            is ApiResult.Success -> verifyAfterAuthentication(profile, previousIdentity)
            is ApiResult.Failure -> handleLoginFailure(profile, account.trim(), result.error)
        }
    }

    override suspend fun loginToServer(
        baseUrl: String,
        account: String,
        password: String,
    ): RuntimeOperationResult = loginToServer(
        baseUrl = baseUrl,
        account = account,
        password = password,
        tlsMode = TlsMode.SystemTrust,
    )

    override suspend fun loginToServerAcceptingInsecureTls(
        baseUrl: String,
        account: String,
        password: String,
    ): RuntimeOperationResult = loginToServer(
        baseUrl = baseUrl,
        account = account,
        password = password,
        tlsMode = TlsMode.InsecureSkipAllValidation,
    )

    override suspend fun setupInitialAdmin(
        name: String,
        account: String,
        password: String,
        locale: String,
    ): RuntimeOperationResult {
        val profile = currentProfile() ?: return noActiveServer()
        val sessionBeforeSetup = currentSession
        val normalizedName = name.trim()
        val validation = validateSetup(normalizedName, account, password, locale)
        if (validation != null) return failure(validation)
        transition(AppSession.SettingUp(profile))
        return when (
            val result = authGateway.setupInitialAdmin(
                profile,
                normalizedName,
                account.trim(),
                password,
                locale,
            )
        ) {
            is ApiResult.Success -> verifyAndCommitAfterSetup(profile, sessionBeforeSetup)
            is ApiResult.Failure -> if (result.error.kind == AppErrorKind.Conflict) {
                when (val status = authGateway.setupStatus(profile)) {
                    is ApiResult.Success -> if (status.value) {
                        transition(AppSession.SignedOut(profile))
                        success("SETUP_ALREADY_COMPLETED")
                    } else {
                        transition(AppSession.SetupFailed(profile, result.error.code))
                        failure(result.error)
                    }
                    is ApiResult.Failure -> {
                        transition(AppSession.SetupFailed(profile, status.error.code))
                        failure(status.error)
                    }
                }
            } else {
                transition(AppSession.SetupFailed(profile, result.error.code))
                failure(result.error)
            }
        }
    }

    override suspend fun refreshCurrentSession(): RuntimeOperationResult {
        val profile = currentProfile() ?: return noActiveServer()
        return when (val result = authGateway.verifyCurrentSession(profile)) {
            is ApiResult.Success -> authenticate(profile, result.value, lastKnownIdentity())
            is ApiResult.Failure -> handleSessionFailure(profile, result.error)
        }
    }

    override suspend fun logout(): RuntimeOperationResult {
        pendingFnos = null
        scannedRoutes = null
        val profile = currentProfile() ?: return noActiveServer()
        try {
            verifiedSessionRepository.removeSession(profile.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return storageFailure(error.message ?: "Unable to clear the verified session")
        }
        transition(AppSession.SignedOut(profile))
        var remote: ApiResult<Unit>? = null
        var cookieFailure: Exception? = null
        try {
            remote = authGateway.logout(profile)
        } finally {
            try {
                cookieVault.clear(profile.id)
            } catch (error: Exception) {
                cookieFailure = error
            }
        }
        return when {
            cookieFailure != null -> storageFailure(
                cookieFailure.message ?: "Unable to clear local session cookie",
            )
            remote is ApiResult.Failure -> success(
                "LOGGED_OUT_REMOTE_UNCONFIRMED",
                NavigationDirective.HidePrivateShell,
            )
            else -> success("LOGGED_OUT", NavigationDirective.HidePrivateShell)
        }
    }

    override fun close() {
        observers.clear()
    }

    private suspend fun restoreSavedProfile(profile: ServerProfile): RuntimeOperationResult {
        val appCookies = cookieVault.scopeLegacySession(profile)
        val record = verifiedSessionRepository.load(profile.id)
        // Signing out clears both of these, but deliberately retains the separate fnOS login.
        // Probing the gateway now could interrupt the chooser with an unrelated renewal prompt.
        if (record == null && appCookies.isEmpty() && profile.baseUrl.isFnosGateway) {
            transition(AppSession.SignedOut(profile))
            return success("SIGNED_OUT", NavigationDirective.HidePrivateShell)
        }
        if (
            record == null ||
            !record.belongsToProfile(profile.id) ||
            record.serverIdentity != profile.serverIdentity
        ) {
            if (record != null) {
                verifiedSessionRepository.removeSession(profile.id)
                cookieVault.clear(profile.id)
            }
            return restore(profile)
        }

        val restoredIdentity = record.toIdentity()
        transition(AppSession.Authenticated(profile, restoredIdentity, record.toAuthorization()))
        return when (val probe = serverProbe.probe(profile)) {
            is ServerProbeResult.Failure -> {
                if (profile.alternateUrls.isNotEmpty() && probe.error.canRetryRoute()) {
                    val switched = switchRoute(profile, restoredIdentity, profile.alternateUrls)
                    if (switched != null) return switched
                }
                if (probe.error.needsFnosSession()) return failure(probe)
                success("SESSION_RESTORED_VALIDATION_DEFERRED", NavigationDirective.RestoreSelectedTab)
            }
            is ServerProbeResult.Compatible -> {
                val currentProfile = persistCurrentServerIdentity(profile, probe.serverIdentity)
                if (probe.serverIdentity != record.serverIdentity) {
                    verifiedSessionRepository.removeSession(profile.id)
                    cookieVault.clear(profile.id)
                    transition(AppSession.SignedOut(currentProfile))
                    return success(
                        "SERVER_IDENTITY_CHANGED",
                        NavigationDirective.HidePrivateShell,
                    )
                }
                when (val resolution = preflightGate(currentProfile)) {
                    is GateResolution.Failed -> success(
                        "SESSION_RESTORED_VALIDATION_DEFERRED",
                        NavigationDirective.RestoreSelectedTab,
                    )
                    GateResolution.SetupRequired -> success(
                        "SESSION_RESTORED_VALIDATION_DEFERRED",
                        NavigationDirective.RestoreSelectedTab,
                    )
                    else -> {
                        applyGateResolution(currentProfile, resolution)
                        when (resolution) {
                            is GateResolution.Authenticated -> success(
                                "AUTHENTICATED",
                                resolution.navigationDirective,
                            )
                            GateResolution.SetupRequired -> error("Handled above")
                            is GateResolution.SignedOut -> failure(resolution.error)
                            is GateResolution.AccountDisabled -> success(
                                "ACCOUNT_DISABLED",
                                NavigationDirective.HidePrivateShell,
                            )
                            is GateResolution.Failed -> error("Handled above")
                        }
                    }
                }
            }
        }
    }

    private suspend fun restore(profile: ServerProfile): RuntimeOperationResult {
        val draft = profile.toDraft()
        transition(AppSession.CheckingServer(draft))
        return when (val probe = serverProbe.probe(profile)) {
            is ServerProbeResult.Failure -> handleSavedProbeFailure(profile, draft, probe)
            is ServerProbeResult.Compatible -> resolveGate(
                persistCurrentServerIdentity(profile, probe.serverIdentity),
                activateBeforeTransition = false,
            )
        }
    }

    override suspend fun signIn(
        request: MobileSignInRequest,
        webSession: FnosWebSession?,
        observer: PairingObserver,
    ): RuntimeOperationResult = storageGuard {
        reloadProfiles()
        val invitation = if (request.invitation.isBlank()) null else PhoneInvitation.parse(request.invitation)
            ?: return@storageGuard failure(mobileError("PAIR_INVALID"))
        val gateway = if (request.fnosAddress.isBlank()) null else ServerBaseUrl.fnos(request.fnosAddress)
            ?: return@storageGuard failure(invalidServerAddress())
        val saved = cachedProfiles.firstOrNull { it.serverIdentity == invitation?.server }
        val addresses = when {
            gateway != null -> listOf(gateway)
            invitation != null -> (invitation.endpoints + saved?.routes.orEmpty()).orderedRoutes(request.preferLocal)
            else -> return@storageGuard failure(mobileError("PAIR_INVALID"))
        }
        if (webSession != null && addresses.none { it.value == webSession.baseUrl && it.isFnosGateway }) {
            return@storageGuard failure(mobileError("FNOS_USER_CHANGED"), "FNOS_LOGIN_FAILED")
        }
        var failureReason: RuntimeOperationResult.Failure? = null
        for (base in addresses.sortedBy { if (it.value == webSession?.baseUrl) 0 else 1 }) {
            currentCoroutineContext().ensureActive()
            val known = saved ?: profileForAddress(base)
            val provisional = known?.at(base) ?: provisionalProfile(base)
            val submitted = webSession?.takeIf { it.baseUrl == base.value }
            if (submitted != null && !cookieVault.saveFnosSession(provisional, submitted.cookies)) {
                return@storageGuard failure(mobileError("FNOS_LOGIN_FAILED"))
            }
            val server = when (val probe = serverProbe.probe(provisional)) {
                is ServerProbeResult.Compatible -> probe.serverIdentity
                is ServerProbeResult.Failure -> {
                    failureReason = failure(probe)
                    continue
                }
            }
            if (invitation != null && server != invitation.server) {
                failureReason = failure(mobileError("PAIR_WRONG_SERVER"))
                continue
            }
            val profile = loginCandidate(provisional, server, invitation)
            val existing = cachedProfiles.firstOrNull { it.id == profile.id }
            draftIds[base] = profile.id
            when (val setup = authGateway.setupStatus(profile)) {
                is ApiResult.Failure -> {
                    if (!setup.error.canRetryRoute()) return@storageGuard failure(setup.error)
                    failureReason = failure(setup.error)
                    continue
                }
                is ApiResult.Success -> if (!setup.value) {
                    transition(AppSession.SetupRequired(profile))
                    return@storageGuard success("SETUP_REQUIRED")
                }
            }
            if (request.addressOnly) {
                scannedRoutes = invitation
                return@storageGuard RuntimeOperationResult.Success("ADDRESS_READY", parameters = mapOf("baseUrl" to base.value))
            }
            if (invitation != null) {
                val grant = PhoneGrant(
                    authGateway.grants.pairing(profile), invitation, request.deviceName.trim().ifEmpty { "Mobile" }, observer,
                )
                var delivered = false
                try {
                    val result = authenticateAndCommitProfile(profile, existing, grant = grant::authorize)
                    delivered = result is RuntimeOperationResult.Success
                    return@storageGuard if (result is RuntimeOperationResult.Failure) {
                        failure(result.error, result.error.pairingReason())
                    } else result
                } finally {
                    grant.finish(delivered)
                }
            }
            val identity = when (val status = authGateway.grants.fnosStatus(profile)) {
                is ApiResult.Failure -> return@storageGuard failure(status.error)
                is ApiResult.Success -> status.value
            }
            val problem = identity.signInError(base)
            pendingFnos = if (problem?.code == "FNOS_BINDING_REQUIRED") base to identity else null
            if (problem != null) return@storageGuard failure(problem)
            return@storageGuard authenticateAndCommitProfile(profile, existing, grant = {
                authGateway.grants.fnosLogin(profile, requireNotNull(identity.subject))
            })
        }
        failureReason ?: failure(invalidServerAddress())
    }

    private fun profileForAddress(base: ServerBaseUrl): ServerProfile? =
        cachedProfiles.firstOrNull { it.baseUrl == base } ?: cachedProfiles.firstOrNull { base in it.alternateUrls }

    // An explicit sign-in can reconnect to a reinstalled instance. A scanned invitation
    // must first match the probe. A previous instance's other routes never follow it.
    private suspend fun loginCandidate(
        provisional: ServerProfile,
        server: String,
        invitation: PhoneInvitation?,
    ): ServerProfile {
        val base = provisional.baseUrl
        val same = cachedProfiles.firstOrNull { it.serverIdentity == server }
        val target = same?.at(base) ?: cachedProfiles.firstOrNull { it.baseUrl == base }
            ?: if (cachedProfiles.none { it.id == provisional.id }) provisional else provisionalProfile(base)
        val candidate = target.copy(
            displayName = same?.displayName ?: base.hostName,
            baseUrl = base,
            serverIdentity = server,
            alternateUrls = (same?.routes.orEmpty() + invitation?.endpoints.orEmpty()).distinct().filterNot { it == base },
            isActive = true,
            tlsMode = provisional.tlsMode,
        )
        if (candidate.id != provisional.id && base.isFnosGateway) moveDraftSession(provisional, candidate)
        return candidate
    }

    private fun provisionalProfile(base: ServerBaseUrl): ServerProfile = ServerProfile(
        draftIds.getOrPut(base) { profileIdGenerator.generate() }, base.hostName, base, "pending", false, TlsMode.SystemTrust,
    )

    private suspend fun moveDraftSession(source: ServerProfile, target: ServerProfile) {
        val key = fnosCookieKey(source.id)
        val cookies = cookieVault.load(key).filter { it.deployment == target.baseUrl.value }
        if (cookies.isEmpty()) return
        cookieVault.mutate(fnosCookieKey(target.id)) { current ->
            current.filterNot { it.deployment == target.baseUrl.value } + cookies
        }
        cookieVault.forgetFnosSession(source.id, target.baseUrl)
    }

    override suspend fun bindFnos(subject: String, userId: String): RuntimeOperationResult = storageGuard {
        val signed = currentSession as? AppSession.Authenticated ?: return@storageGuard noActiveServer()
        if (!signed.profile.baseUrl.isFnosGateway) return@storageGuard failure(mobileError("FNOS_LOGIN_FAILED"))
        if (signed.identity.userId != userId) {
            return@storageGuard failure(mobileError("FNOS_USER_CHANGED"))
        }
        when (val binding = authGateway.grants.bind(signed.profile, subject, userId)) {
            is ApiResult.Success -> success("FNOS_BOUND")
            is ApiResult.Failure -> failure(binding.error)
        }
    }

    override suspend fun forgetFnos(address: String): RuntimeOperationResult = storageGuard {
        val base = ServerBaseUrl.fnos(address) ?: return@storageGuard failure(invalidServerAddress())
        val ids = cachedProfiles.filter { base in it.routes }.map { it.id } + listOfNotNull(draftIds.remove(base))
        ids.distinct().forEach { cookieVault.forgetFnosSession(it, base) }
        if (pendingFnos?.first == base) pendingFnos = null
        success("FNOS_FORGOTTEN")
    }

    override suspend fun networkChanged(preferLocal: Boolean): RuntimeOperationResult = storageGuard {
        val session = currentSession as? AppSession.Authenticated
            ?: return@storageGuard success("ROUTE_UNCHANGED")
        val profile = session.profile
        if (profile.alternateUrls.isEmpty()) return@storageGuard success("ROUTE_UNCHANGED")
        switchRoute(profile, session.identity, profile.routes.orderedRoutes(preferLocal)) ?: success("ROUTE_UNCHANGED")
    }

    private suspend fun switchRoute(
        profile: ServerProfile,
        identity: SessionIdentity,
        routes: List<ServerBaseUrl>,
    ): RuntimeOperationResult? {
        var lastFailure: RuntimeOperationResult.Failure? = null
        for (base in routes) {
            currentCoroutineContext().ensureActive()
            val candidate = profile.at(base)
            when (val probe = serverProbe.probe(candidate)) {
                is ServerProbeResult.Failure -> {
                    lastFailure = failure(probe)
                    if (!probe.error.canRetryRoute() && base == profile.baseUrl) return lastFailure
                    continue
                }
                is ServerProbeResult.Compatible -> if (probe.serverIdentity != profile.serverIdentity) {
                    lastFailure = failure(mobileError("LOGIN_SERVER_CHANGED"))
                    continue
                }
            }
            if (currentSession !is AppSession.Authenticated) return null
            if (base == profile.baseUrl) return success("ROUTE_UNCHANGED")
            val setup = authGateway.setupStatus(candidate)
            if (setup !is ApiResult.Success || !setup.value) {
                lastFailure = failure((setup as? ApiResult.Failure)?.error ?: mobileError("SERVER_NOT_INITIALIZED"))
                continue
            }
            val checked = authGateway.verifyCurrentSession(candidate)
            val result = authenticateAndCommitProfile(
                candidate, profile, expectedUser = identity.userId, alreadyVerified = (checked as? ApiResult.Success)?.value,
            ) {
                if (checked is ApiResult.Failure && checked.error.kind == AppErrorKind.Unauthorized && base.isFnosGateway) {
                    when (val status = authGateway.grants.fnosStatus(candidate)) {
                        is ApiResult.Failure -> status
                        is ApiResult.Success -> {
                            val account = status.value
                            val problem = account.signInError(base)
                            if (problem != null) ApiResult.Failure(problem)
                            else authGateway.grants.fnosLogin(candidate, requireNotNull(account.subject))
                        }
                    }
                } else if (checked is ApiResult.Failure) checked else ApiResult.Success(identity.userId)
            }
            if (result is RuntimeOperationResult.Success) return result
            if (result is RuntimeOperationResult.Failure) {
                if (result.error.code == "ACCOUNT_DISABLED") return result
                lastFailure = result
            }
        }
        // Keep the verified session during a transient outage. Only an explicit
        // challenge from the final route can request an interactive sign-in.
        return lastFailure?.takeIf { it.error.needsFnosSession() }
    }

    private suspend fun loginToServer(
        baseUrl: String,
        account: String,
        password: String,
        tlsMode: TlsMode,
    ): RuntimeOperationResult {
        reloadProfiles()
        val parsed = ServerBaseUrl.parse(baseUrl) as? ServerBaseUrlParseResult.Valid
            ?: return failConnection(
                ServerConnectionDraft("", baseUrl, tlsMode),
                invalidServerAddress(),
            )
        val normalizedAccount = account.trim()
        val draft = ServerConnectionDraft(
            displayName = parsed.baseUrl.hostName,
            rawBaseUrl = parsed.baseUrl.value,
            tlsMode = tlsMode,
        )
        lastConnectionDraft = draft
        val previousSession = currentSession
        val matchingByAddress = profileForAddress(parsed.baseUrl)
        val provisional = (matchingByAddress?.at(parsed.baseUrl) ?: provisionalProfile(parsed.baseUrl)).copy(tlsMode = tlsMode)
        transition(AppSession.CheckingServer(draft))
        return when (val probe = serverProbe.probe(provisional)) {
            is ServerProbeResult.Failure -> handleProbeFailure(draft, probe)
            is ServerProbeResult.Compatible -> {
                val scanned = scannedRoutes?.takeIf { parsed.baseUrl in it.endpoints }
                if (scanned != null && scanned.server != probe.serverIdentity) {
                    transition(previousSession)
                    return failure(mobileError("PAIR_WRONG_SERVER"))
                }
                val candidate = loginCandidate(provisional, probe.serverIdentity, scanned)
                    .copy(displayName = parsed.baseUrl.hostName)
                val existingProfile = cachedProfiles.firstOrNull { it.id == candidate.id }
                when (val setup = authGateway.setupStatus(candidate)) {
                    is ApiResult.Failure -> handleProbeFailure(draft, ServerProbeResult.Failure(setup.error))
                    is ApiResult.Success -> if (!setup.value) {
                        transition(AppSession.SetupRequired(candidate))
                        success("SETUP_REQUIRED")
                    } else {
                        authenticateAndCommitProfile(
                            candidate = candidate,
                            existingProfile = existingProfile,
                            account = normalizedAccount,
                            previousSession = previousSession,
                        ) {
                            when (val result = authGateway.login(candidate, normalizedAccount, password)) {
                                is ApiResult.Success -> ApiResult.Success(null, result.metadata)
                                is ApiResult.Failure -> result
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun authenticateAndCommitProfile(
        candidate: ServerProfile,
        existingProfile: ServerProfile?,
        account: String? = null,
        previousSession: AppSession = currentSession,
        expectedUser: String? = null,
        alreadyVerified: VerifiedSession? = null,
        grant: suspend () -> ApiResult<String?>,
    ): RuntimeOperationResult {
        val previousActiveId = cachedProfiles.singleOrNull(ServerProfile::isActive)?.id
        val record = verifiedSessionRepository.load(candidate.id)
        val previousCookies = cookieVault.load(candidate.id)
        var committed = false
        if (account != null) transition(AppSession.Authenticating(candidate))
        suspend fun rejected(error: AppError): RuntimeOperationResult {
            if (account != null) transitionLoginFailure(candidate, account, error)
            return failure(error)
        }
        return try {
            if (alreadyVerified == null) {
                val changed = existingProfile != null && existingProfile.serverIdentity != candidate.serverIdentity
                cookieVault.mutate(candidate.id) { cookies ->
                    if (changed) emptyList() else cookies.filterNot { it.deployment == candidate.baseUrl.value }
                }
            }
            val grantedUser = when (val result = grant()) {
                is ApiResult.Failure -> return rejected(result.error)
                is ApiResult.Success -> result.value
            }
            val verified = alreadyVerified ?: when (val checked = authGateway.verifyCurrentSession(candidate)) {
                is ApiResult.Failure -> return rejected(
                    if (checked.error.kind == AppErrorKind.Unauthorized) checked.error.copy(code = "SESSION_CHECK_FAILED")
                    else checked.error,
                )
                is ApiResult.Success -> checked.value
            }
            val user = verified.identity
            if (user.namespace.serverIdentity != candidate.serverIdentity) {
                return rejected(mobileError("LOGIN_SERVER_CHANGED"))
            }
            if ((grantedUser != null && user.userId != grantedUser) ||
                (expectedUser != null && expectedUser != user.userId)
            ) return rejected(mobileError("LOGIN_USER_CHANGED"))
            currentCoroutineContext().ensureActive()
            val result = storageGuard {
                try {
                    profileRepository.upsert(candidate)
                    reloadProfiles()
                    val previousIdentity = (previousSession as? AppSession.Authenticated)?.identity
                    val result = authenticate(activeProfile(candidate.id), verified, previousIdentity)
                    committed = true
                    result
                } catch (error: Exception) {
                    withContext(NonCancellable) {
                        compensateProfileCommit(candidate.id, existingProfile, previousActiveId, previousSession)
                        if (record != null) verifiedSessionRepository.save(record)
                    }
                    throw error
                }
            }
            if (result is RuntimeOperationResult.Success) {
                val offer = pendingFnos?.takeIf { it.first == candidate.baseUrl }?.second
                pendingFnos = null
                scannedRoutes = null
                draftIds.remove(candidate.baseUrl)
                if (offer?.subject != null) return result.copy(parameters = mapOf(
                    "fnosSubject" to offer.subject, "fnosUsername" to offer.username.orEmpty(),
                    "userId" to user.userId, "account" to user.account,
                ))
            }
            result
        } finally {
            if (!committed) withContext(NonCancellable) {
                if (previousCookies.isEmpty()) cookieVault.clear(candidate.id)
                else cookieVault.mutate(candidate.id) { previousCookies }
                if (currentSession is AppSession.Authenticating) transition(previousSession)
            }
        }
    }

    private suspend fun transitionLoginFailure(
        candidate: ServerProfile,
        account: String,
        error: AppError,
    ) {
        when {
            error.kind == AppErrorKind.Unauthorized && error.code != "SESSION_CHECK_FAILED" -> transition(
                AppSession.LoginFailed(candidate, account, "INVALID_CREDENTIALS"),
            )
            error.code == "ACCOUNT_DISABLED" -> transition(
                AppSession.AccountDisabled(candidate, account),
            )
            else -> transition(AppSession.LoginFailed(candidate, account, error.code, error.loginReason()))
        }
    }

    private suspend fun verifyAndCommitAfterSetup(
        profile: ServerProfile,
        previousSession: AppSession,
    ): RuntimeOperationResult = when (val verified = authGateway.verifyCurrentSession(profile)) {
        is ApiResult.Failure -> {
            transition(AppSession.SetupFailed(profile, verified.error.code))
            failure(verified.error)
        }
        is ApiResult.Success -> {
            val existingProfile = cachedProfiles.firstOrNull { it.id == profile.id }
            val previousActiveId = cachedProfiles.singleOrNull(ServerProfile::isActive)?.id
            storageGuard {
                try {
                    profileRepository.upsert(profile.copy(isActive = true))
                    reloadProfiles()
                    authenticate(activeProfile(profile.id), verified.value, previousIdentity = null)
                } catch (cancelled: CancellationException) {
                    compensateProfileCommit(profile.id, existingProfile, previousActiveId, previousSession)
                    throw cancelled
                } catch (error: Exception) {
                    compensateProfileCommit(profile.id, existingProfile, previousActiveId, previousSession)
                    throw error
                }
            }
        }
    }

    private suspend fun resolveGate(
        profile: ServerProfile,
        activateBeforeTransition: Boolean,
    ): RuntimeOperationResult = when (val resolution = preflightGate(profile)) {
        is GateResolution.Failed -> handleSessionFailure(profile, resolution.error)
        else -> {
            if (activateBeforeTransition) profileRepository.activate(profile.id)
            applyGateResolution(profile, resolution)
            when (resolution) {
                is GateResolution.Authenticated -> success("AUTHENTICATED", resolution.navigationDirective)
                GateResolution.SetupRequired -> success("SETUP_REQUIRED")
                is GateResolution.SignedOut -> failure(resolution.error)
                is GateResolution.AccountDisabled -> success("ACCOUNT_DISABLED", NavigationDirective.HidePrivateShell)
                is GateResolution.Failed -> error("Handled above")
            }
        }
    }

    private suspend fun commitNewProfile(
        profile: ServerProfile,
        resolution: GateResolution,
        previousActiveId: String?,
        previousSession: AppSession,
    ): RuntimeOperationResult = storageGuard {
        try {
            profileRepository.upsert(profile)
            reloadProfiles()
            applyGateResolution(activeProfile(profile.id), resolution)
            when (resolution) {
                is GateResolution.Authenticated -> success("AUTHENTICATED", resolution.navigationDirective)
                GateResolution.SetupRequired -> success("SETUP_REQUIRED")
                is GateResolution.SignedOut -> failure(resolution.error)
                is GateResolution.AccountDisabled -> success("ACCOUNT_DISABLED", NavigationDirective.HidePrivateShell)
                is GateResolution.Failed -> error("A failed gate cannot be committed")
            }
        } catch (cancelled: CancellationException) {
            compensateNewProfile(profile.id, previousActiveId, previousSession)
            throw cancelled
        } catch (error: Exception) {
            compensateNewProfile(profile.id, previousActiveId, previousSession)
            throw error
        }
    }

    private suspend fun commitServerSwitch(
        target: ServerProfile,
        resolution: GateResolution,
        previousSession: AppSession,
    ): RuntimeOperationResult {
        val previousActiveId = cachedProfiles.singleOrNull(ServerProfile::isActive)?.id
        return storageGuard {
            try {
                profileRepository.upsert(target)
                profileRepository.activate(target.id)
                reloadProfiles()
                applyGateResolution(activeProfile(target.id), resolution)
                success("SERVER_SWITCHED", NavigationDirective.ResetAllStacksHome)
            } catch (cancelled: CancellationException) {
                compensateActivation(previousActiveId, previousSession)
                throw cancelled
            } catch (error: Exception) {
                compensateActivation(previousActiveId, previousSession)
                throw error
            }
        }
    }

    private fun ServerProfile.withVerifiedServer(server: String) =
        if (serverIdentity == server) this else copy(serverIdentity = server, alternateUrls = emptyList())

    private suspend fun persistCurrentServerIdentity(
        profile: ServerProfile,
        serverIdentity: String,
    ): ServerProfile {
        val currentProfile = profile.withVerifiedServer(serverIdentity)
        profileRepository.upsert(currentProfile)
        reloadProfiles()
        return findProfile(profile.id) ?: currentProfile
    }

    private suspend fun compensateNewProfile(
        newProfileId: String,
        previousActiveId: String?,
        previousSession: AppSession,
    ) {
        runCatching { cookieVault.clear(newProfileId) }
        runCatching { verifiedSessionRepository.removeSession(newProfileId) }
        runCatching { profileRepository.remove(newProfileId) }
        if (previousActiveId != null) runCatching { profileRepository.activate(previousActiveId) }
        reloadProfiles()
        transition(previousSession)
    }

    private suspend fun compensateProfileCommit(
        candidateId: String,
        existingProfile: ServerProfile?,
        previousActiveId: String?,
        previousSession: AppSession,
    ) {
        runCatching { cookieVault.clear(candidateId) }
        runCatching { verifiedSessionRepository.removeSession(candidateId) }
        if (existingProfile == null) {
            runCatching { profileRepository.remove(candidateId) }
        } else {
            runCatching { profileRepository.upsert(existingProfile) }
        }
        if (previousActiveId != null && previousActiveId != candidateId) {
            runCatching { profileRepository.activate(previousActiveId) }
        }
        reloadProfiles()
        transition(previousSession)
    }

    private suspend fun compensateActivation(
        previousActiveId: String?,
        previousSession: AppSession,
    ) {
        if (previousActiveId != null) profileRepository.activate(previousActiveId)
        reloadProfiles()
        transition(previousSession)
    }

    private suspend fun preflightGate(profile: ServerProfile): GateResolution =
        when (val setup = authGateway.setupStatus(profile)) {
            is ApiResult.Failure -> GateResolution.Failed(setup.error)
            is ApiResult.Success -> if (!setup.value) {
                GateResolution.SetupRequired
            } else {
                when (val me = authGateway.verifyCurrentSession(profile)) {
                    is ApiResult.Success -> GateResolution.Authenticated(me.value, NavigationDirective.ResetAllStacksHome)
                    is ApiResult.Failure -> when {
                        me.error.kind == AppErrorKind.Unauthorized -> GateResolution.SignedOut(me.error)
                        me.error.code == "ACCOUNT_DISABLED" -> GateResolution.AccountDisabled(lastKnownIdentity()?.account)
                        else -> GateResolution.Failed(me.error)
                    }
                }
            }
        }

    private suspend fun applyGateResolution(profile: ServerProfile, resolution: GateResolution) {
        when (resolution) {
            GateResolution.SetupRequired -> {
                verifiedSessionRepository.removeSession(profile.id)
                cookieVault.clear(profile.id)
                transition(AppSession.SetupRequired(profile))
            }
            is GateResolution.SignedOut -> {
                val previousIdentity = lastKnownIdentity()
                verifiedSessionRepository.removeSession(profile.id)
                cookieVault.clear(profile.id)
                transition(AppSession.SessionExpired(profile, previousIdentity))
            }
            is GateResolution.Authenticated -> authenticate(profile, resolution.session, lastKnownIdentity())
            is GateResolution.AccountDisabled -> {
                verifiedSessionRepository.removeSession(profile.id)
                cookieVault.clear(profile.id)
                transition(AppSession.AccountDisabled(profile, resolution.account.orEmpty()))
            }
            is GateResolution.Failed -> Unit
        }
    }

    private suspend fun verifyAfterAuthentication(
        profile: ServerProfile,
        previousIdentity: SessionIdentity?,
    ): RuntimeOperationResult = when (val verified = authGateway.verifyCurrentSession(profile)) {
        is ApiResult.Success -> authenticate(profile, verified.value, previousIdentity)
        is ApiResult.Failure -> handleSessionFailure(profile, verified.error)
    }

    private suspend fun authenticate(
        profile: ServerProfile,
        verified: VerifiedSession,
        previousIdentity: SessionIdentity?,
    ): RuntimeOperationResult {
        val now = clock.now()
        verifiedSessionRepository.save(
            VerifiedSessionRecord.from(
                profileId = profile.id,
                identity = verified.identity,
                authorization = verified.authorization,
                validatedAtEpochMillis = now,
            ),
        )
        transition(AppSession.Authenticated(profile, verified.identity, verified.authorization))
        val directive = when {
            previousIdentity == null -> NavigationDirective.ResetAllStacksHome
            previousIdentity.namespace == verified.identity.namespace -> NavigationDirective.RestoreSelectedTab
            previousIdentity.namespace.serverIdentity == verified.identity.namespace.serverIdentity &&
                previousIdentity.namespace.userId == verified.identity.namespace.userId ->
                NavigationDirective.RevalidatePrivateShell
            else -> NavigationDirective.ResetAllStacksHome
        }
        return success("AUTHENTICATED", directive)
    }

    private suspend fun handleLoginFailure(
        profile: ServerProfile,
        account: String,
        error: AppError,
    ): RuntimeOperationResult {
        when {
            error.code == "SETUP_REQUIRED" -> transition(AppSession.SetupRequired(profile))
            error.kind == AppErrorKind.Unauthorized && error.code != "SESSION_CHECK_FAILED" -> transition(
                AppSession.LoginFailed(profile, account, "INVALID_CREDENTIALS"),
            )
            error.code == "ACCOUNT_DISABLED" -> {
                verifiedSessionRepository.removeSession(profile.id)
                cookieVault.clear(profile.id)
                transition(AppSession.AccountDisabled(profile, account))
            }
            else -> transition(AppSession.LoginFailed(profile, account, error.code, error.loginReason()))
        }
        return failure(error)
    }

    private suspend fun handleSessionFailure(
        profile: ServerProfile,
        error: AppError,
    ): RuntimeOperationResult {
        val previousIdentity = lastKnownIdentity()
        when {
            error.code == "ACCOUNT_DISABLED" -> {
                verifiedSessionRepository.removeSession(profile.id)
                cookieVault.clear(profile.id)
                transition(AppSession.AccountDisabled(profile, previousIdentity?.account.orEmpty()))
            }
            error.kind == AppErrorKind.Unauthorized -> {
                verifiedSessionRepository.removeSession(profile.id)
                cookieVault.clear(profile.id)
                transition(AppSession.SessionExpired(profile, previousIdentity))
            }
            currentSession !is AppSession.Authenticated -> transition(AppSession.SignedOut(profile))
        }
        return failure(error)
    }

    private suspend fun handleSavedProbeFailure(
        profile: ServerProfile,
        draft: ServerConnectionDraft,
        probe: ServerProbeResult.Failure,
    ): RuntimeOperationResult =
        if (probe.versionMismatch != null ||
            (probe.error.certificateRejected() && profile.tlsMode == TlsMode.SystemTrust)
        ) handleProbeFailure(draft, probe) else handleSessionFailure(profile, probe.error)

    private fun handleProbeFailure(
        draft: ServerConnectionDraft,
        probe: ServerProbeResult.Failure,
    ): RuntimeOperationResult {
        val version = probe.versionMismatch
        when {
            probe.error.certificateRejected() && draft.tlsMode == TlsMode.SystemTrust ->
                transition(AppSession.TlsRisk(draft, "TLS_SYSTEM_TRUST_FAILED"))
            version != null -> transition(AppSession.IncompatibleServer(draft, version))
            else -> transition(
                AppSession.ServerConnectionFailed(
                    draft, ServerConnectionFailureCode.Unavailable, probe.error.loginReason(),
                ),
            )
        }
        return failure(probe)
    }

    private fun validateSetup(
        name: String,
        account: String,
        password: String,
        locale: String,
    ): AppError? {
        val violations = buildMap {
            if (name.isBlank()) put("name", listOf("REQUIRED"))
            else if (name.length > 40) put("name", listOf("TOO_LONG"))
            if (account.isBlank()) put("account", listOf("REQUIRED"))
            else if (!com.ermao.library.shared.modules.auth.isValidNewAccount(account)) put("account", listOf("INVALID_ACCOUNT"))
            if (password.length < com.ermao.library.shared.modules.auth.MIN_NEW_PASSWORD_LENGTH) put("password", listOf("TOO_SHORT"))
            else if (password.length > 128) put("password", listOf("TOO_LONG"))
            if (locale !in setOf("zh-CN", "en-US")) put("locale", listOf("UNSUPPORTED"))
        }
        return violations.takeIf { it.isNotEmpty() }?.let {
            AppError(AppErrorKind.Validation, "VALIDATION", fieldErrors = it)
        }
    }

    private suspend fun reloadProfiles() {
        cachedProfiles = profileRepository.profiles().sortedWith(
            compareByDescending<ServerProfile> { it.isActive }.thenBy { it.displayName.lowercase() },
        )
    }

    private suspend fun findProfile(profileId: String): ServerProfile? {
        if (cachedProfiles.isEmpty()) reloadProfiles()
        return cachedProfiles.firstOrNull { it.id == profileId }
    }

    private fun activeProfile(profileId: String): ServerProfile =
        cachedProfiles.first { it.id == profileId }.copy(isActive = true)

    private fun currentProfile(): ServerProfile? = when (val session = currentSession) {
        is AppSession.SetupRequired -> session.profile
        is AppSession.SettingUp -> session.profile
        is AppSession.SetupFailed -> session.profile
        is AppSession.SignedOut -> session.profile
        is AppSession.Authenticating -> session.profile
        is AppSession.LoginFailed -> session.profile
        is AppSession.AccountDisabled -> session.profile
        is AppSession.Authenticated -> session.profile
        is AppSession.SessionExpired -> session.profile
        else -> cachedProfiles.singleOrNull(ServerProfile::isActive)
    }

    private fun lastKnownIdentity(): SessionIdentity? = when (val session = currentSession) {
        is AppSession.Authenticated -> session.identity
        is AppSession.SessionExpired -> session.lastKnownIdentity
        else -> null
    }

    private fun transition(session: AppSession) {
        currentSession = session
        observers.toList().forEach { it.onSessionChanged(session) }
    }

    private suspend fun storageGuard(block: suspend () -> RuntimeOperationResult): RuntimeOperationResult = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (duplicate: DuplicateServerIdentityException) {
        failure(AppError(AppErrorKind.Conflict, "SERVER_ALREADY_SAVED"))
    } catch (error: Exception) {
        storageFailure(error.message ?: "Mobile storage failure")
    }

    private fun failConnection(draft: ServerConnectionDraft, error: AppError): RuntimeOperationResult {
        transition(AppSession.ServerConnectionFailed(draft, ServerConnectionFailureCode.InvalidAddress))
        return failure(error)
    }

    private fun noActiveServer() = failure(AppError(AppErrorKind.InvalidRequest, "NO_ACTIVE_SERVER"))

    private fun unknownProfile(profileId: String) = failure(
        AppError(AppErrorKind.NotFoundOrUnavailable, "SERVER_PROFILE_NOT_FOUND", parameters = mapOf("profileId" to profileId)),
    )

    private fun invalidServerAddress() = AppError(AppErrorKind.InvalidRequest, "INVALID_SERVER_ADDRESS")

    private fun storageFailure(message: String) = failure(
        AppError(AppErrorKind.StorageFailure, "STORAGE_FAILURE", message),
    )

    private fun success(
        code: String,
        directive: NavigationDirective = NavigationDirective.KeepCurrentStacks,
    ) = RuntimeOperationResult.Success(code, directive)

    private fun failure(probe: ServerProbeResult.Failure) =
        failure(probe.error, probe.versionMismatch ?: probe.error.loginReason())

    private fun failure(error: AppError, reason: String = error.loginReason()) = RuntimeOperationResult.Failure(
        error.copy(parameters = error.parameters + ("loginReason" to reason)),
    )

    private fun ServerProfile.toDraft() = ServerConnectionDraft(displayName, baseUrl.value, tlsMode)

    private sealed interface GateResolution {
        data object SetupRequired : GateResolution
        data class SignedOut(val error: AppError) : GateResolution
        data class Authenticated(
            val session: VerifiedSession,
            val navigationDirective: NavigationDirective,
        ) : GateResolution
        data class AccountDisabled(val account: String?) : GateResolution
        data class Failed(val error: AppError) : GateResolution
    }
}
