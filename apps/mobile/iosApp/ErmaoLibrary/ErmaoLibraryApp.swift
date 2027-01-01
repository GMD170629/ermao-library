import SwiftUI
import UIKit
@preconcurrency import ErmaoShared

@main
@MainActor
struct ErmaoLibraryApp: App {
    @UIApplicationDelegateAdaptor(UpdateAppDelegate.self) private var updateDelegate
    @Environment(\.colorScheme) private var systemColorScheme
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var sessionStore: SessionStore
    @StateObject private var downloadCenter: DownloadCenterStore
    @StateObject private var audioRuntime: AudioPlaybackRuntime
    private let contentClient: any ContentClient
    private let shelfClient: any ShelfClient
    private let coverCache: AuthenticatedCoverCache
    private let settingsRepository: (any ErmaoShared.PersonalSettingsRepository)?
    private let administrativeSettingsRepository: (any ErmaoShared.AdministrativeSettingsRepository)?
    private let workManagementRepository: (any ErmaoShared.WorkManagementRepository)?
    private let settingsClientOverride: (any SettingsClient)?
    private let readerComposition: IosReaderComposition?

    init() {
        UINavigationBar.appearance().tintColor = .black
        let usesContentFixture = ContentUITestFixture.isEnabled
        let cookieStore = KeychainCookiePayloadStore()
        let managedDownloads = ManagedDownloadStore()
        let readerPrivateContentCache = IosReaderPrivateContentCache()
        let audioRuntime = AudioCompositionRoot.makeRuntime()
        let runtime: any MobileRuntimeClient = usesContentFixture
            ? ContentUITestFixture.makeRuntime()
            : AppCompositionRoot.makeRuntimeClient(cookieStore: cookieStore)
        let coverCache = AuthenticatedCoverCache()
        let downloadTransfer: any ManagedDownloadTransferring = usesContentFixture
            ? UnavailableManagedDownloadTransfer()
            : SharedManagedDownloadTransfer(cookieStore: cookieStore)
        let downloadCenter = DownloadCenterStore(repository: managedDownloads, transfer: downloadTransfer)
        let readerContentClient: any ContentClient = usesContentFixture
            ? ContentUITestFixture.makeContentClient()
            : ContentCompositionRoot.makeClient()
        contentClient = readerContentClient
        shelfClient = usesContentFixture
            ? ContentUITestFixture.makeShelfClient()
            : ShelfCompositionRoot.makeClient()
        settingsRepository = usesContentFixture
            ? nil
            : IosCompositionKt.createIosPersonalSettingsRepository(cookieStore: cookieStore)
        administrativeSettingsRepository = usesContentFixture
            ? nil
            : IosCompositionKt.createIosAdministrativeSettingsRepository(cookieStore: cookieStore)
        let workManagementRepository: (any ErmaoShared.WorkManagementRepository)? = usesContentFixture
            ? ContentUITestFixture.makeWorkManagementRepository()
            : ErmaoShared.PublicKt.withReadingStatusReset(
                repository: IosCompositionKt.createIosWorkManagementRepository(cookieStore: cookieStore),
                resetPort: IosReadingStatusResetPort()
            )
        self.workManagementRepository = workManagementRepository
        settingsClientOverride = usesContentFixture
            ? ContentUITestFixture.makeSettingsClient()
            : nil
        let readerComposition = usesContentFixture ? nil : try? IosReaderComposition(
            cookieStore: cookieStore, completedDownloads: managedDownloads, downloads: downloadCenter,
            contentClient: readerContentClient, coverCache: coverCache, workManagement: workManagementRepository
        )
        readerComposition?.audio = audioRuntime
        self.readerComposition = readerComposition
        self.coverCache = coverCache
        _downloadCenter = StateObject(
            wrappedValue: downloadCenter
        )
        _sessionStore = StateObject(
            wrappedValue: SessionStore(
                runtime: runtime,
                privateContentCache: CompositePrivateContentCache(
                    coverCache: coverCache,
                    downloads: managedDownloads,
                    reader: usesContentFixture ? nil : readerPrivateContentCache
                ),
                preparePrivateNamespaceTransition: {
                    await audioRuntime.prepareForNamespaceTransition()
                    await readerComposition?.closeActiveReader()
                    await downloadCenter.cancelAllTransfers()
                }
            )
        )
        _audioRuntime = StateObject(wrappedValue: audioRuntime)
    }

    var body: some Scene {
        WindowGroup {
            AppRootView(
                store: sessionStore,
                audioRuntime: audioRuntime,
                contentClient: contentClient,
                shelfClient: shelfClient,
                coverCache: coverCache,
                downloads: downloadCenter,
                settingsRepository: settingsRepository,
                administrativeSettingsRepository: administrativeSettingsRepository,
                workManagementRepository: workManagementRepository,
                settingsClientOverride: settingsClientOverride,
                readerComposition: readerComposition
            )
                .environment(\.systemColorScheme, systemColorScheme)
                .preferredColorScheme(.light)
                .task {
                    sessionStore.start()
                }
                .onChange(of: scenePhase) { _, phase in
                    audioRuntime.handleScenePhase(phase)
                    if phase == .active {
                        sessionStore.refreshForForeground()
                    }
                }
                .onReceive(
                    NotificationCenter.default.publisher(for: UIApplication.willTerminateNotification)
                ) { _ in
                    Task { @MainActor in
                        await audioRuntime.shutdown()
                        sessionStore.close()
                    }
                }
        }
    }
}
