import SwiftUI
@preconcurrency import ErmaoShared

struct AppRootView: View {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var offline = OfflineLibraryStore()
    @ObservedObject var store: SessionStore
    @ObservedObject var audioRuntime: AudioPlaybackRuntime
    let contentClient: any ContentClient
    let shelfClient: any ShelfClient
    let coverCache: AuthenticatedCoverCache
    @ObservedObject var downloads: DownloadCenterStore
    let settingsRepository: (any ErmaoShared.PersonalSettingsRepository)?
    let administrativeSettingsRepository: (any ErmaoShared.AdministrativeSettingsRepository)?
    let workManagementRepository: (any ErmaoShared.WorkManagementRepository)?
    let settingsClientOverride: (any SettingsClient)?
    let readerComposition: IosReaderComposition?
    @StateObject private var feedbackPresenter = OperationFeedbackPresenter()
    @State private var showUpdate = false
    @State private var preparedAudioID: String?

    init(
        store: SessionStore,
        audioRuntime: AudioPlaybackRuntime = AudioCompositionRoot.makeRuntime(),
        contentClient: any ContentClient = ContentCompositionRoot.makeClient(),
        shelfClient: any ShelfClient = ShelfCompositionRoot.makeClient(),
        coverCache: AuthenticatedCoverCache = AuthenticatedCoverCache(),
        downloads: DownloadCenterStore = DownloadCenterStore(),
        settingsRepository: (any ErmaoShared.PersonalSettingsRepository)? = nil,
        administrativeSettingsRepository: (any ErmaoShared.AdministrativeSettingsRepository)? = nil,
        workManagementRepository: (any ErmaoShared.WorkManagementRepository)? = nil,
        settingsClientOverride: (any SettingsClient)? = nil,
        readerComposition: IosReaderComposition? = nil
    ) {
        self.store = store
        self.audioRuntime = audioRuntime
        self.contentClient = contentClient
        self.shelfClient = shelfClient
        self.coverCache = coverCache
        self.downloads = downloads
        self.settingsRepository = settingsRepository
        self.administrativeSettingsRepository = administrativeSettingsRepository
        self.workManagementRepository = workManagementRepository
        self.settingsClientOverride = settingsClientOverride
        self.readerComposition = readerComposition
    }

    var body: some View {
        AudioApplicationHost(
            runtime: audioRuntime, context: authenticatedContext,
            client: contentClient, cache: coverCache
        ) {
            rootContent
        }
            .modifier(MobileAccessPresenter(store: store))
            .environmentObject(feedbackPresenter)
            .environmentObject(offline)
            .environment(\.catalogRevision, offline.revision)
            .environment(\.offlineArtwork, OfflineArtwork(
                copies: downloads.copies, offline: offline.offline,
                shelfOptions: offline.shelfOptionsRevision, revision: offline.revision
            ))
            .onChange(of: scenePhase, initial: true) { _, phase in
                offline.foreground(phase == .active)
            }
            .onChange(of: offline.sessionChange) { _, _ in
                Task { await store.refreshCurrentSession() }
            }
            .onChange(of: downloads.records) { before, after in
                // Byte counters alone cannot change whether a resource is available.
                let unchanged = before.elementsEqual(after) { lhs, rhs in
                    lhs.id == rhs.id && lhs.state == rhs.state && lhs.verification == rhs.verification &&
                        lhs.localRelativePath == rhs.localRelativePath && lhs.stableErrorCode == rhs.stableErrorCode
                }
                if !unchanged { offline.downloadsChanged() }
            }
            .onChange(of: audioRuntime.snapshot.hasSession, initial: true) { _, active in
                offline.audioActive = active
            }
            .onChange(of: audioRuntime.snapshot.isPlaying ? audioRuntime.snapshot.resourceID : nil) { _, id in
                if audioRuntime.snapshot.resourceID == nil { preparedAudioID = nil }
                guard let context = authenticatedContext, let id, preparedAudioID != id,
                      audioRuntime.snapshot.namespace == context.namespaceKey else { return }
                preparedAudioID = id
                downloads.prepareOffline(id, context: context)
            }
            .environment(\.appTheme, AppTheme.app)
            .environment(\.locale, activeLocale)
            .tint(AppTheme.app.actionAccent)
            .appCanvas()
            .onChange(of: authenticatedContext, initial: true) { _, context in
                preparedAudioID = nil
                offline.bind(context: context, downloads: downloads)
                AppUpdateStore.shared.bind(context)
                if context != nil && AppUpdateStore.shared.openFromNotification {
                    showUpdate = true
                }
                if context == nil { showUpdate = false }
            }
            .onReceive(AppUpdateStore.shared.$openFromNotification) { requested in
                if requested && authenticatedContext != nil {
                    showUpdate = true
                }
            }
            .sheet(isPresented: $showUpdate, onDismiss: {
                AppUpdateStore.shared.openFromNotification = false
            }) { UpdateNotificationView() }
            .alert(
                infrastructureErrorTitle,
                isPresented: Binding(
                    get: { store.isPresentingInfrastructureError },
                    set: { isPresented in
                        if !isPresented {
                            store.dismissInfrastructureError()
                        }
                    }
                )
            ) {
                Button("common.ok", role: .cancel) {
                    store.dismissInfrastructureError()
                }
            } message: {
                Text(infrastructureErrorMessage)
            }
            .onChange(of: store.snapshot.phase) { _, phase in
                audioRuntime.sessionDidChange(
                    isAuthenticated: phase == .authenticated,
                    session: audioSessionContext
                )
                if phase != .authenticated {
                    Task { await downloads.cancelAllTransfers() }
                    feedbackPresenter.clear()
                }
            }
            .onChange(of: audioSessionContext) { _, session in
                audioRuntime.sessionDidChange(
                    isAuthenticated: store.snapshot.phase == .authenticated,
                    session: session
                )
            }
            .task {
                audioRuntime.sessionDidChange(
                    isAuthenticated: store.snapshot.phase == .authenticated,
                    session: audioSessionContext
                )
            }
            .onChange(of: audioRuntime.snapshot.recoverableError?.code) { _, code in
                if code == .unauthorized {
                    audioRuntime.pause()
                    store.requireReauthentication()
                } else if code == .networkRetryable {
                    fallbackToVerifiedLocalAudio()
                }
            }
    }

    private var activeLocale: Locale {
        guard store.snapshot.phase == .authenticated else {
            return .autoupdatingCurrent
        }
        switch store.snapshot.userLocale {
        case "zh-CN": return Locale(identifier: "zh-Hans-CN")
        case "en-US": return Locale(identifier: "en-US")
        default: return .autoupdatingCurrent
        }
    }

    private var infrastructureErrorTitle: LocalizedStringKey {
        store.operationErrorCode == "CREDENTIAL_STORAGE_FAILED"
            ? "auth.credentials.storageFailed.title"
            : "common.operationFailed.title"
    }

    private var infrastructureErrorMessage: LocalizedStringKey {
        store.operationErrorCode == "CREDENTIAL_STORAGE_FAILED"
            ? "auth.credentials.storageFailed.message"
            : "common.operationFailed"
    }

    @ViewBuilder
    private var rootContent: some View {
        if store.isSelectingServer {
            LoginView(store: store, canCancel: true)
        } else {
            switch store.snapshot.phase {
            case .noServer, .checkingServer, .serverConnectionFailed, .tlsRisk, .incompatibleServer,
                 .signedOut, .authenticating, .loginFailed, .sessionExpired, .accountDisabled:
                LoginView(store: store)
            case .setupRequired, .settingUp, .setupFailed:
                SetupRequiredView(store: store)
            case .authenticated:
                if settingsRepository != nil || settingsClientOverride != nil {
                    AuthenticatedShellHost(
                        store: store,
                contentClient: contentClient,
                shelfClient: shelfClient,
                        cache: coverCache,
                        downloads: downloads,
                        settingsRepository: settingsRepository,
                        administrativeSettingsRepository: administrativeSettingsRepository,
                        workManagementRepository: workManagementRepository,
                        settingsClientOverride: settingsClientOverride,
                        readerComposition: readerComposition
                    )
                    .id(authenticatedShellIdentity)
                } else {
                    MainTabView(
                        store: store,
                        downloads: downloads,
                        contentClient: contentClient,
                        shelfClient: shelfClient,
                        cache: coverCache,
                        workManagementRepository: workManagementRepository,
                        readerComposition: readerComposition
                    )
                    .id(authenticatedShellIdentity)
                }
            }
        }
    }

    private var authenticatedShellIdentity: String {
        let authorizationVersion = store.snapshot.authorization?.authorizationVersion ?? 0
        return [
            String(store.navigationGeneration),
            store.snapshot.profile?.serverIdentity ?? "",
            store.snapshot.userID ?? "",
            String(authorizationVersion),
            store.snapshot.userLocale ?? "",
        ].joined(separator: "|")
    }

    private var audioSessionContext: IosAudioSessionContext? {
        guard
            store.snapshot.phase == .authenticated,
            let profile = store.snapshot.profile,
            let userID = store.snapshot.userID,
            let authorizationVersion = store.snapshot.authorization?.authorizationVersion
        else { return nil }
        return IosAudioSessionContext(
            profile: profile,
            userID: userID,
            authorizationVersion: authorizationVersion
        )
    }

    private var authenticatedContext: ContentRequestContext? {
        guard let session = audioSessionContext else { return nil }
        return ContentRequestContext(
            profileID: session.profile.id,
            profileDisplayName: session.profile.displayName,
            serverIdentity: session.profile.serverIdentity,
            userID: session.userID,
            authorizationVersion: session.authorizationVersion,
            baseURL: session.profile.baseURL,
            acceptsInsecureTLS: session.profile.tlsMode == .insecureSkipAllValidation
        )
    }

    private func fallbackToVerifiedLocalAudio() {
        guard let context = authenticatedContext, let resource = audioRuntime.snapshot.resourceID,
              let asset = audioRuntime.snapshot.track?.assetID else { return }
        downloads.play(
            AudioLaunchIntent(
                resourceID: resource, assetID: asset, positionMillis: audioRuntime.snapshot.positionMillis,
                autoplay: true
            ),
            context: context, runtime: audioRuntime, localOnly: true,
            durationMillis: audioRuntime.snapshot.durationMillis
        )
    }
}

private struct AuthenticatedShellHost: View {
    @ObservedObject var store: SessionStore
    let contentClient: any ContentClient
    let shelfClient: any ShelfClient
    let cache: AuthenticatedCoverCache
    @ObservedObject var downloads: DownloadCenterStore
    let administrativeSettingsRepository: (any ErmaoShared.AdministrativeSettingsRepository)?
    let workManagementRepository: (any ErmaoShared.WorkManagementRepository)?
    let readerComposition: IosReaderComposition?
    @StateObject private var settingsViewModel: SettingsViewModel
    @State private var administrativeSettingsStore: AdministrativeSettingsStore?

    @MainActor
    init(
        store: SessionStore,
        contentClient: any ContentClient,
        shelfClient: any ShelfClient,
        cache: AuthenticatedCoverCache,
        downloads: DownloadCenterStore,
        settingsRepository: (any ErmaoShared.PersonalSettingsRepository)?,
        administrativeSettingsRepository: (any ErmaoShared.AdministrativeSettingsRepository)?,
        workManagementRepository: (any ErmaoShared.WorkManagementRepository)?,
        settingsClientOverride: (any SettingsClient)?,
        readerComposition: IosReaderComposition?
    ) {
        self.store = store
        self.contentClient = contentClient
        self.shelfClient = shelfClient
        self.cache = cache
        self.downloads = downloads
        self.administrativeSettingsRepository = administrativeSettingsRepository
        self.workManagementRepository = workManagementRepository
        self.readerComposition = readerComposition
        guard
            let profile = store.snapshot.profile,
            let userID = store.snapshot.userID,
            let displayName = store.snapshot.userDisplayName,
            let account = store.snapshot.userAccount
        else { preconditionFailure("Authenticated shell requires a complete session projection") }
        let client: any SettingsClient
        if let settingsClientOverride {
            client = settingsClientOverride
        } else {
            guard let settingsRepository else {
                preconditionFailure("Settings composition requires a client or repository")
            }
            let context = PersonalSettingsPublicKt.createPersonalSettingsContext(
                profileId: profile.id,
                displayName: profile.displayName,
                baseUrl: profile.baseURL,
                serverIdentity: profile.serverIdentity,
                acceptsInsecureTls: profile.tlsMode == .insecureSkipAllValidation
            )
            client = SharedSettingsClient(repository: settingsRepository, context: context)
        }
        _settingsViewModel = StateObject(
            wrappedValue: SettingsViewModel(
                initialSnapshot: SettingsSnapshot(
                account: SettingsAccount(
                    id: userID,
                    displayName: displayName,
                    account: account,
                    avatarURL: store.snapshot.userAvatarURL
                ),
                locale: store.snapshot.userLocale == "en-US" ? .enUS : .zhCN,
                server: SettingsServer(
                    displayName: profile.displayName,
                    baseURL: profile.baseURL,
                    serverIdentity: profile.serverIdentity,
                    version: nil
                ),
                app: .current()
                ),
                client: client,
                lifecycle: SettingsLifecycleHooks(
                    refreshSession: { await store.refreshCurrentSession() },
                    showReauthentication: { store.requireReauthentication() },
                    purgeCurrentNamespace: {
                        try await store.purgeCurrentNamespace()
                    },
                    logout: {
                        try await store.logoutAwaitingCompletion(purgeNamespace: false)
                    }
                ),
                avatar: store.settingsAvatar
            )
        )
        if let administrativeSettingsRepository,
           let authorization = store.snapshot.authorization {
            let administrativePermissions = AdministrativePermission(
                isAdmin: authorization.isAdmin,
                canManageSystem: authorization.canManageSystem
            )
            let administrativeContext = AdministrativeSettingsContractKt.createAdministrativeSettingsContext(
                profileId: profile.id,
                displayName: profile.displayName,
                baseUrl: profile.baseURL,
                serverIdentity: profile.serverIdentity,
                acceptsInsecureTls: profile.tlsMode == .insecureSkipAllValidation
            )
            let administrativeClient = SharedAdministrativeSettingsClient(
                repository: administrativeSettingsRepository,
                context: administrativeContext,
                appIdentity: .current(supportedFormats: IosReaderComposition.supportedFileKinds + ["Comic", "Audiobook"]),
                permissions: administrativePermissions,
                serverVersionLoader: { try await client.loadServerVersion() }
            )
            _administrativeSettingsStore = State(
                initialValue: AdministrativeSettingsStore(
                    client: administrativeClient,
                    permissions: administrativePermissions,
                    locale: store.snapshot.userLocale == "en-US" ? .enUS : .zhCN,
                    onUnauthorized: { store.requireReauthentication() }
                )
            )
        } else {
            _administrativeSettingsStore = State(initialValue: nil)
        }
    }

    var body: some View {
        MainTabView(
            store: store,
            downloads: downloads,
            contentClient: contentClient,
            shelfClient: shelfClient,
            cache: cache,
            settingsViewModel: settingsViewModel,
            administrativeSettingsStore: administrativeSettingsStore,
            workManagementRepository: workManagementRepository,
            readerComposition: readerComposition
        )
    }
}
