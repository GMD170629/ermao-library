import Combine
import Foundation
import Network

@MainActor
final class SessionStore: ObservableObject {
    private(set) var settingsAvatar: SettingsAvatarCache

    private static func avatarCache(for snapshot: RuntimeSessionSnapshot) -> SettingsAvatarCache {
        guard snapshot.phase == .authenticated, let server = snapshot.profile?.serverIdentity,
              let user = snapshot.userID, !server.isEmpty, !user.isEmpty else { return SettingsAvatarCache() }
        return SettingsAvatarCache(server: server, user: user)
    }

    @Published private(set) var snapshot: RuntimeSessionSnapshot
    @Published private(set) var serverProfiles: [RuntimeServerProfile]
    @Published private(set) var isSelectingServer = false
    @Published private(set) var operationFailure: RuntimeOperationFailure?
    @Published private(set) var isPerformingOperation = false
    @Published private(set) var navigationGeneration = 0
    @Published private(set) var editingProfileID: String?
    @Published private(set) var selectedLoginProfileID: String?
    @Published private(set) var serverLoginSummaries: [SavedServerLoginSummary] = []
    @Published var serverDisplayName = ""
    @Published var serverBaseURL = ""
    @Published var account = ""
    @Published var password = ""
    @Published private(set) var mobile = MobileAccessState()

    @Published private(set) var networkRevision = 0
    private let pathMonitor = NWPathMonitor()
    private var preferLocal = true
    private var pendingAccess: MobileAccessRequest?
    private var accessID: UUID?
    private var resumePassword = false

    private let runtime: MobileRuntimeClient
    private let credentialStore: ServerCredentialStore
    private let privateContentCache: any PrivateContentCacheClearing
    private let preparePrivateNamespaceTransition: @MainActor @Sendable () async -> Void
    private var observation: RuntimeObservationToken?
    private var operation: Task<Void, Never>?
    private var activeOperationID: UUID?
    private var hasStarted = false
    private var isConnectingServer = false
    private var credentialStorageCause: Error?
    private var preparedTransitionNamespace: String?

    init(
        runtime: MobileRuntimeClient,
        credentialStore: ServerCredentialStore = KeychainServerCredentialStore(),
        privateContentCache: any PrivateContentCacheClearing = AuthenticatedCoverCache(),
        preparePrivateNamespaceTransition: @escaping @MainActor @Sendable () async -> Void = {}
    ) {
        self.runtime = runtime
        self.credentialStore = credentialStore
        self.privateContentCache = privateContentCache
        self.preparePrivateNamespaceTransition = preparePrivateNamespaceTransition
        let initial = runtime.currentSnapshot
        snapshot = initial
        settingsAvatar = Self.avatarCache(for: initial)
        serverProfiles = runtime.serverProfiles
        observation = runtime.observe { [weak self] snapshot in
            self?.receive(snapshot)
        }
        if let profile = snapshot.profile {
            populateLoginForm(from: profile)
        }
        refreshLoginSummaries()
    }

    func close() {
        pathMonitor.cancel()
        pendingAccess = nil
        accessID = nil
        operation?.cancel()
        operation = nil
        activeOperationID = nil
        isPerformingOperation = false
        observation?.cancel()
        observation = nil
        runtime.close()
    }

    func start() {
        guard !hasStarted else { return }
        hasStarted = true
        observeRouteChanges()
        perform { [runtime] in try await runtime.start() }
    }

    func refreshForForeground() {
        guard hasStarted, snapshot.phase.canRefreshSession, !isPerformingOperation, pendingAccess == nil else { return }
        perform { [runtime] in try await runtime.refreshCurrentSession() }
    }

    func refreshCurrentSession() async {
        do {
            let outcome = try await runtime.refreshCurrentSession()
            refreshProfiles()
            apply(outcome.navigationDirective)
        } catch let failure as RuntimeOperationFailure {
            operationFailure = failure
        } catch is CancellationError {
            return
        } catch {
            operationFailure = RuntimeOperationFailure(
                errorKind: "ServerFailure",
                errorCode: "RUNTIME_FAILURE",
                fieldViolations: [],
                parameters: [:]
            )
        }
    }

    func requireReauthentication() {
        refreshForForeground()
    }

    func beginAddingServer() {
        editingProfileID = nil
        serverDisplayName = ""
        serverBaseURL = ""
        operationFailure = nil
    }

    func beginEditingServer(_ profile: RuntimeServerProfile) {
        editingProfileID = profile.id
        serverDisplayName = profile.displayName
        serverBaseURL = profile.baseURL
        operationFailure = nil
    }

    func connectServer() {
        let request = currentServerRequest
        isConnectingServer = true
        if let editingProfileID {
            perform { [runtime] in
                try await runtime.editServer(profileID: editingProfileID, request: request)
            }
        } else {
            perform { [runtime] in try await runtime.connectServer(request) }
        }
    }

    func switchServer(profileID: String) {
        password = ""
        performPrivateNamespaceTransition {
            try await self.runtime.switchServer(profileID: profileID)
        }
    }

    func selectServerForLogin(_ profile: RuntimeServerProfile) {
        operationFailure = nil
        mobile = MobileAccessState()
        populateLoginForm(from: profile)
    }

    func selectServerForLogin(profileID: String) {
        guard let profile = serverProfiles.first(where: { $0.id == profileID }) else { return }
        selectServerForLogin(profile)
    }

    var loginDestination: String? {
        resolveLoginAddress(serverBaseURL)
    }

    func updateLoginAddress(_ address: String) {
        serverBaseURL = address
        dismissMobileNotice()
        reconcileSelectedLoginProfileWithAddress()
    }

    func reconcileSelectedLoginProfileWithAddress() {
        let enteredBaseURL = loginDestination
        if mobile.gateway != enteredBaseURL { mobile.gateway = nil }
        guard let selectedLoginProfileID else { return }
        let selectedBaseURL = serverProfiles.first { $0.id == selectedLoginProfileID }?.baseURL
        if selectedBaseURL != enteredBaseURL {
            self.selectedLoginProfileID = nil
            account = ""
            password = ""
        }
    }

    var selectedLoginProfile: RuntimeServerProfile? {
        if let selectedLoginProfileID {
            return serverProfiles.first { $0.id == selectedLoginProfileID }
        }
        guard let url = loginDestination else { return nil }
        return serverProfiles.first { $0.baseURL == url }
    }

    var otherServerLoginSummaries: [SavedServerLoginSummary] {
        serverLoginSummaries.filter { $0.id != selectedLoginProfile?.id }
    }

    func deleteSelectedLoginServer() {
        guard let profile = selectedLoginProfile else { return }
        perform(
            { [runtime] in try await runtime.removeServer(profileID: profile.id) },
            onSuccess: { [weak self] _ in
                guard let self else { return }
                self.clearLoginForm()
                do {
                    try self.credentialStore.clear(profileID: profile.id)
                } catch {
                    self.recordCredentialStorageFailure(error)
                }
            }
        )
    }

    func clearLoginForm() {
        mobile = MobileAccessState()
        selectedLoginProfileID = nil
        serverDisplayName = ""
        serverBaseURL = ""
        account = ""
        password = ""
        operationFailure = nil
    }

    func removeServer(profileID: String) {
        perform { [runtime] in try await runtime.removeServer(profileID: profileID) }
    }

    func restoreSystemTrust(profileID: String) {
        perform { [runtime] in try await runtime.restoreSystemTrust(profileID: profileID) }
    }

    func acceptInsecureTLS() {
        perform { [runtime] in try await runtime.acceptInsecureTLS() }
    }

    func scanInvitation(_ text: String, device: String) {
        let selected = mobile.gateway == serverBaseURL ? serverBaseURL : ""
        submitMobile(MobileAccessRequest(
            invitation: text, deviceName: device, fnosAddress: selected,
            addressOnly: false, preferLocal: preferLocal
        ))
    }

    func signInWithFnos(_ address: String) {
        submitMobile(MobileAccessRequest(
            invitation: "", deviceName: "", fnosAddress: address,
            addressOnly: false, preferLocal: preferLocal
        ))
    }

    func finishFnosWebLogin(_ session: GatewayWebSession) {
        guard let request = pendingAccess, session.address == mobile.webAddress else { return }
        submitMobile(request, session: session)
    }

    func updateLoginAccount(_ value: String) {
        guard account != value else { return }
        dismissMobileNotice()
        account = value
    }

    func updateLoginPassword(_ value: String) {
        guard password != value else { return }
        dismissMobileNotice()
        password = value
    }

    func dismissMobileNotice() {
        operationFailure = nil
        mobile.notice = nil
        pendingAccess = nil
        resumePassword = false
    }

    func cancelMobileLogin() {
        if mobile.checking {
            operation?.cancel()
            activeOperationID = nil
            operation = nil
            isPerformingOperation = false
        }
        pendingAccess = nil
        accessID = nil
        operationFailure = nil
        resumePassword = false
        mobile = MobileAccessState()
    }

    func answerBinding(_ offer: FnosLinkOffer, confirm: Bool) {
        mobile.offer = nil
        guard confirm else { return }
        perform(
            { [runtime] in try await runtime.bindFnos(subject: offer.id, userID: offer.userID) },
            onSuccess: { [weak self] _ in self?.mobile = MobileAccessState() },
            onFailure: { [weak self] failure in self?.mobile = MobileAccessState(notice: failure.loginReason) }
        )
    }

    func forgetFnos(_ address: String) {
        perform(
            { [runtime] in try await runtime.forgetFnos(address: address) },
            onSuccess: { [weak self] _ in self?.mobile = MobileAccessState() },
            onFailure: { [weak self] failure in self?.mobile = MobileAccessState(notice: failure.loginReason) }
        )
    }

    private func submitMobile(_ request: MobileAccessRequest, session: GatewayWebSession? = nil) {
        let id = UUID()
        accessID = id
        pendingAccess = request
        mobile = MobileAccessState(checking: true)
        perform(
            { [runtime, weak self] in
                try await runtime.signIn(request, session: session) { [weak self] _ in
                    guard let self, self.accessID == id, self.mobile.checking else { return }
                    self.mobile.awaitingApproval = true
                }
            },
            onSuccess: { [weak self] outcome in
                guard let self else { return }
                accessID = nil
                pendingAccess = nil
                let resume = resumePassword
                resumePassword = false
                mobile = MobileAccessState()
                if outcome.outcomeCode == "ADDRESS_READY", let url = outcome.parameters["baseUrl"] {
                    serverBaseURL = url
                    reconcileSelectedLoginProfileWithAddress()
                    if resume { loginToCurrentServer() }
                }
            },
            onFailure: { [weak self] failure in
                guard let self else { return }
                accessID = nil
                let address = failure.parameters["baseUrl"]
                if failure.requiresFnosSignIn, let address, session == nil, address.hasPrefix("https://") {
                    mobile = MobileAccessState(webAddress: address)
                    return
                }
                pendingAccess = nil
                resumePassword = false
                if let address, ["FNOS_BINDING_REQUIRED", "FNOS_IDENTITY_UNAVAILABLE"].contains(failure.errorCode) {
                    serverBaseURL = address
                    reconcileSelectedLoginProfileWithAddress()
                    mobile = MobileAccessState(gateway: address, notice: failure.loginReason)
                } else {
                    mobile = MobileAccessState(
                        gateway: failure.requiresFnosSignIn ? address : nil,
                        notice: failure.requiresFnosSignIn && address?.hasPrefix("https://") != true
                            ? "FNOS_HTTPS" : failure.loginReason
                    )
                }
            }
        )
    }

    private func observeRouteChanges() {
        pathMonitor.pathUpdateHandler = { [weak self] path in
            guard path.status == .satisfied else { return }
            let local = path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet)
                || path.usesInterfaceType(.other)
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.preferLocal = local
                guard self.snapshot.phase == .authenticated, !self.isPerformingOperation,
                      self.pendingAccess == nil else { return }
                self.perform(
                    { [runtime = self.runtime] in try await runtime.networkChanged(preferLocal: local) },
                    onSuccess: { [weak self] _ in self?.networkRevision += 1 }
                )
            }
        }
        pathMonitor.start(queue: DispatchQueue(label: "com.ermao.library.network"))
    }

    func loginToCurrentServer(acceptingInsecureTLS: Bool = false) {
        guard let baseURL = loginDestination else {
            mobile.notice = "INVALID_SERVER_ADDRESS"
            return
        }
        let normalizedAccount = account.trimmingCharacters(in: .whitespacesAndNewlines)
        let submittedPassword = password
        mobile.notice = nil
        perform(
            { [runtime] in
                if acceptingInsecureTLS {
                    return try await runtime.loginToServerAcceptingInsecureTLS(
                        baseURL: baseURL,
                        account: normalizedAccount,
                        password: submittedPassword
                    )
                }
                return try await runtime.loginToServer(
                    baseURL: baseURL,
                    account: normalizedAccount,
                    password: submittedPassword
                )
            },
            onSuccess: { [weak self] _ in
                self?.persistAuthenticatedCredentials(
                    account: normalizedAccount,
                    password: submittedPassword
                )
            },
            onFailure: { [weak self] failure in
                guard let self else { return }
                guard failure.requiresFnosSignIn, let address = failure.parameters["baseUrl"] else {
                    operationFailure = failure
                    return
                }
                resumePassword = true
                submitMobile(MobileAccessRequest(
                    invitation: "", deviceName: "", fnosAddress: address,
                    addressOnly: true, preferLocal: preferLocal
                ))
            }
        )
    }

    func setup(name: String, account: String, password: String, locale: String) {
        let normalizedAccount = account.trimmingCharacters(in: .whitespacesAndNewlines)
        let submittedPassword = password
        let request = SetupRequest(
            name: name.trimmingCharacters(in: .whitespacesAndNewlines),
            account: normalizedAccount,
            password: submittedPassword,
            locale: locale
        )
        perform(
            { [runtime] in try await runtime.setup(request) },
            onSuccess: { [weak self] _ in
                self?.persistAuthenticatedCredentials(
                    account: normalizedAccount,
                    password: submittedPassword
                )
            }
        )
    }

    func retry() {
        perform { [runtime] in try await runtime.retry() }
    }

    func logout() {
        Task {
            do {
                try await logoutAwaitingCompletion()
            } catch let failure as RuntimeOperationFailure {
                operationFailure = failure
            } catch is CancellationError {
                return
            } catch {
                operationFailure = RuntimeOperationFailure(
                    errorKind: "ServerFailure",
                    errorCode: "RUNTIME_FAILURE",
                    fieldViolations: [],
                    parameters: [:]
                )
            }
        }
    }

    func purgeCurrentNamespace() async throws {
        guard let namespace = currentPrivateNamespace else { return }
        await preparePrivateNamespaceTransition()
        try await removePrivateNamespace(namespace)
    }

    private func removePrivateNamespace(_ namespace: String) async throws {
        do {
            try await privateContentCache.removeNamespace(namespace)
        } catch {
            throw RuntimeOperationFailure(
                errorKind: "StorageFailure",
                errorCode: "CACHE_PURGE_FAILED",
                fieldViolations: [],
                parameters: [:]
            )
        }
    }

    func logoutAwaitingCompletion(purgeNamespace: Bool = false) async throws {
        password = ""
        let previousNamespace = currentPrivateNamespace
        await preparePrivateNamespaceTransition()
        if purgeNamespace, let previousNamespace {
            try await removePrivateNamespace(previousNamespace)
        }
        preparedTransitionNamespace = previousNamespace
        do {
            let outcome = try await runtime.logout()
            refreshProfiles()
            apply(outcome.navigationDirective)
        } catch {
            if preparedTransitionNamespace == previousNamespace {
                preparedTransitionNamespace = nil
            }
            throw error
        }
    }

    func chooseAnotherServer() {
        password = ""
        operationFailure = nil
        isConnectingServer = false
        editingProfileID = nil
        isSelectingServer = true
        refreshProfiles()
    }

    func cancelServerSelection() {
        guard snapshot.profile != nil else { return }
        isConnectingServer = false
        editingProfileID = nil
        isSelectingServer = false
    }

    func fieldViolation(for field: String) -> RuntimeFieldViolation? {
        operationFailure?.fieldViolations.first { $0.field == field }
    }

    var operationErrorCode: String? { operationFailure?.errorCode }

    var isPresentingInfrastructureError: Bool {
        operationErrorCode == "STORAGE_FAILURE" ||
            operationErrorCode == "RUNTIME_FAILURE" ||
            operationErrorCode == "CREDENTIAL_STORAGE_FAILED" ||
            operationErrorCode == "CACHE_PURGE_FAILED"
    }

    func dismissInfrastructureError() {
        operationFailure = nil
        credentialStorageCause = nil
    }

    private var currentServerRequest: ConnectServerRequest {
        ConnectServerRequest(
            displayName: serverDisplayName.trimmingCharacters(in: .whitespacesAndNewlines),
            baseURL: serverBaseURL.trimmingCharacters(in: .whitespacesAndNewlines),
            tlsMode: editingProfileID.flatMap { identifier in
                serverProfiles.first(where: { $0.id == identifier })?.tlsMode
            } ?? .systemTrust
        )
    }

    private var currentPrivateNamespace: String? {
        privateNamespace(for: snapshot)
    }

    private func privateNamespace(for snapshot: RuntimeSessionSnapshot) -> String? {
        guard
            let profile = snapshot.profile,
            let userID = snapshot.userID,
            let authorizationVersion = snapshot.authorization?.authorizationVersion
        else { return nil }
        return "\(profile.serverIdentity)|\(userID)|\(authorizationVersion)"
    }

    private func receive(_ newSnapshot: RuntimeSessionSnapshot) {
        let previousNamespace = privateNamespace(for: snapshot)
        let nextNamespace = privateNamespace(for: newSnapshot)
        if let previousNamespace, previousNamespace != nextNamespace {
            if preparedTransitionNamespace == previousNamespace {
                preparedTransitionNamespace = nil
            } else {
                // Runtime-driven expiry is the only unprepared transition. User-
                // initiated transitions prepare teardown first; ordinary sign-out retains local content.
                Task { @MainActor [weak self] in
                    do {
                        await self?.preparePrivateNamespaceTransition()
                        try await self?.removePrivateNamespace(previousNamespace)
                    } catch {
                        self?.recordPrivateNamespaceRemovalFailure()
                    }
                }
            }
        }
        if snapshot.profile?.serverIdentity != newSnapshot.profile?.serverIdentity
            || snapshot.userID != newSnapshot.userID
            || (snapshot.phase == .authenticated) != (newSnapshot.phase == .authenticated) {
            settingsAvatar.invalidate()
            settingsAvatar = Self.avatarCache(for: newSnapshot)
        }
        snapshot = newSnapshot
        refreshProfiles()
        if let profile = newSnapshot.profile, !isSelectingServer {
            serverDisplayName = profile.displayName
            serverBaseURL = profile.baseURL
            selectedLoginProfileID = profile.id
            if [.signedOut, .sessionExpired].contains(newSnapshot.phase) {
                populateLoginForm(from: profile)
            }
        }
        if isConnectingServer, !newSnapshot.phase.isServerConnectionPhase {
            isConnectingServer = false
            editingProfileID = nil
            isSelectingServer = false
        }
        if [.authenticated, .accountDisabled].contains(newSnapshot.phase) {
            isSelectingServer = false
            password = ""
        }
    }

    private func refreshProfiles() {
        serverProfiles = runtime.serverProfiles
        refreshLoginSummaries()
    }

    private func performPrivateNamespaceTransition(
        _ work: @escaping @MainActor () async throws -> RuntimeOperationOutcome
    ) {
        let previousNamespace = currentPrivateNamespace
        perform { [weak self] in
            guard let self else { throw CancellationError() }
            await self.preparePrivateNamespaceTransition()
            if let previousNamespace {
                try await self.removePrivateNamespace(previousNamespace)
            }
            self.preparedTransitionNamespace = previousNamespace
            do {
                return try await work()
            } catch {
                if self.preparedTransitionNamespace == previousNamespace {
                    self.preparedTransitionNamespace = nil
                }
                throw error
            }
        }
    }

    private func recordPrivateNamespaceRemovalFailure() {
        operationFailure = RuntimeOperationFailure(
            errorKind: "StorageFailure",
            errorCode: "CACHE_PURGE_FAILED",
            fieldViolations: [],
            parameters: [:]
        )
    }

    private func perform(
        _ work: @escaping @MainActor () async throws -> RuntimeOperationOutcome,
        onSuccess: @escaping @MainActor (RuntimeOperationOutcome) -> Void = { _ in },
        onFailure: (@MainActor (RuntimeOperationFailure) -> Void)? = nil
    ) {
        operation?.cancel()
        operationFailure = nil
        isPerformingOperation = true
        let operationID = UUID()
        activeOperationID = operationID
        operation = Task { @MainActor in
            defer {
                if activeOperationID == operationID {
                    activeOperationID = nil
                    operation = nil
                    isPerformingOperation = false
                }
            }
            do {
                let outcome = try await work()
                guard activeOperationID == operationID, !Task.isCancelled else { return }
                refreshProfiles()
                onSuccess(outcome)
                if outcome.outcomeCode == "ACCOUNT_DISABLED" { mobile.notice = "ACCOUNT_DISABLED" }
                if let subject = outcome.parameters["fnosSubject"], let userID = outcome.parameters["userId"] {
                    mobile = MobileAccessState(offer: FnosLinkOffer(
                        id: subject, username: outcome.parameters["fnosUsername"] ?? "",
                        userID: userID, account: outcome.parameters["account"] ?? ""
                    ))
                }
                apply(outcome.navigationDirective)
            } catch let failure as RuntimeOperationFailure {
                guard activeOperationID == operationID, !Task.isCancelled else { return }
                refreshProfiles()
                if let onFailure {
                    onFailure(failure)
                } else if failure.requiresFnosSignIn {
                    mobile = MobileAccessState(gateway: failure.parameters["baseUrl"], notice: failure.loginReason)
                } else {
                    operationFailure = failure
                }
            } catch is CancellationError {
                return
            } catch {
                guard activeOperationID == operationID, !Task.isCancelled else { return }
                if mobile.checking { cancelMobileLogin() }
                operationFailure = RuntimeOperationFailure(
                    errorKind: "ServerFailure",
                    errorCode: "RUNTIME_FAILURE",
                    fieldViolations: [],
                    parameters: [:]
                )
            }
        }
    }

    private func populateLoginForm(from profile: RuntimeServerProfile) {
        selectedLoginProfileID = profile.id
        serverDisplayName = profile.displayName
        serverBaseURL = profile.baseURL
        do {
            guard let credentials = try credentialStore.load(profileID: profile.id) else {
                account = profile.isActive ? snapshot.userAccount ?? "" : ""
                password = ""
                return
            }
            account = credentials.account
            password = credentials.password
        } catch {
            account = profile.isActive ? snapshot.userAccount ?? "" : ""
            password = ""
            recordCredentialStorageFailure(error)
        }
    }

    private func refreshLoginSummaries() {
        serverLoginSummaries = serverProfiles.map { profile in
            do {
                let savedAccount = try credentialStore.loadAccount(profileID: profile.id)
                return SavedServerLoginSummary(
                    id: profile.id,
                    displayName: profile.displayName,
                    accountOrAddress: savedAccount ?? profile.baseURL
                )
            } catch {
                recordCredentialStorageFailure(error)
                return SavedServerLoginSummary(
                    id: profile.id,
                    displayName: profile.displayName,
                    accountOrAddress: profile.baseURL
                )
            }
        }
    }

    private func recordCredentialStorageFailure(_ error: Error) {
        credentialStorageCause = error
        operationFailure = RuntimeOperationFailure(
            errorKind: "StorageFailure",
            errorCode: "CREDENTIAL_STORAGE_FAILED",
            fieldViolations: [],
            parameters: [:]
        )
    }

    private func persistAuthenticatedCredentials(account: String, password: String) {
        guard
            runtime.currentSnapshot.phase == .authenticated,
            let profile = runtime.currentSnapshot.profile
        else { return }
        do {
            try credentialStore.save(
                profileID: profile.id,
                credentials: SavedServerCredentials(account: account, password: password)
            )
            clearCredentialStorageFailureIfPresent()
            refreshLoginSummaries()
        } catch {
            recordCredentialStorageFailure(error)
        }
        selectedLoginProfileID = profile.id
    }

    private func clearCredentialStorageFailureIfPresent() {
        guard operationErrorCode == "CREDENTIAL_STORAGE_FAILED" else { return }
        operationFailure = nil
        credentialStorageCause = nil
    }

    private func apply(_ directive: RuntimeNavigationDirective) {
        switch directive {
        case .resetAllStacksHome:
            navigationGeneration += 1
            isSelectingServer = false
        case .showServerProfiles:
            isSelectingServer = true
        case .hidePrivateShell:
            navigationGeneration += 1
            isSelectingServer = false
        case .keepCurrentStacks, .restoreSelectedTab, .revalidatePrivateShell:
            break
        }
    }
}

extension RuntimeOperationFailure {
    var loginReason: String { parameters["loginReason"] ?? errorCode }

    var requiresFnosSignIn: Bool {
        errorCode == "FNOS_LOGIN_REQUIRED"
    }
}

private extension SessionPhase {
    var isServerConnectionPhase: Bool {
        switch self {
        case .checkingServer, .serverConnectionFailed, .tlsRisk, .incompatibleServer:
            true
        default:
            false
        }
    }

    var canRefreshSession: Bool {
        switch self {
        case .authenticated:
            true
        default:
            false
        }
    }
}
