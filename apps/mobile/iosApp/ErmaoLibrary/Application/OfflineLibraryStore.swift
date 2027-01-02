import Foundation
import OSLog
import SwiftUI
@preconcurrency import ErmaoShared

/// One KMP owner for the application. Book files and the Reader v5 database keep their own stores.
final class OfflineServices: @unchecked Sendable {
    static let shared = OfflineServices()
    let library: ErmaoShared.OfflineLibrary

    private init() {
        let fileManager = FileManager.default
        let directory = fileManager.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("LibraryCatalog", isDirectory: true)
        var folder = directory
        do {
            try fileManager.createDirectory(
                at: directory, withIntermediateDirectories: true,
                attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
            )
            var attributes = URLResourceValues()
            attributes.isExcludedFromBackup = true
            try folder.setResourceValues(attributes)
        } catch {
            // A storage error is reported by the shared coordinator. Online requests remain available.
            Logger(subsystem: "com.ermao.library", category: "offline").error("Library catalog setup failed: \(error.localizedDescription, privacy: .private)")
        }
        library = IosCompositionKt.createIosOfflineLibrary(
            path: directory.appendingPathComponent("mobile-catalog.sqlite").path,
            cookieStore: KeychainCookiePayloadStore()
        )
    }
}

@MainActor
final class OfflineLibraryStore: ObservableObject {
    @Published private(set) var snapshot: ErmaoShared.OfflineLibraryState?
    var offline: Bool { snapshot?.offline == true }
    var downloadMode: ErmaoShared.OfflineDownloadMode { snapshot?.downloadMode ?? .ondemand }
    var revision: Int64 { snapshot?.revision ?? 0 }
    var shelfOptionsRevision: Int64 { snapshot?.shelfOptionsRevision ?? 0 }
    @Published private(set) var sessionChange = 0
    private var observation: (any ErmaoShared.Observation)?
    private var sessionInvalid = false
    private var bindingID = UUID()
    private weak var downloads: DownloadCenterStore?
    private var library: ErmaoShared.OfflineLibrary? {
        ContentUITestFixture.isEnabled ? nil : OfflineServices.shared.library
    }

    func bind(context: ContentRequestContext?, downloads: DownloadCenterStore) {
        guard let library else { return }
        self.downloads = downloads
        downloads.copies = nil
        bindingID = UUID()
        observation?.cancel()
        observation = nil
        guard let context else {
            library.detach()
            snapshot = nil
            sessionInvalid = false
            return
        }
        library.attach(
            context: context.sharedContentContext, downloads: downloads.offlineCatalog(context: context),
            positions: IosLibraryPositions(), clientId: IosReaderDeviceIdentity().stableDeviceId(),
            transfers: IosShelfTransfers { [weak downloads] resourceID in
                await downloads?.downloadMissing(resourceID, context: context)
            }
        )
        library.mediaActive(active: readerPresented || audioActive)
        apply(library.currentState)
        observation = library.observe(observer: LibraryObserver { [weak self, bindingID] in
            guard let self, self.bindingID == bindingID, let library = self.library else { return }
            // A callback queued before a rebind must not publish the previous account's snapshot.
            self.apply(library.currentState)
        })
    }

    private func apply(_ state: ErmaoShared.OfflineLibraryState) {
        if downloads?.copies != state.copies { downloads?.copies = state.copies }
        if snapshot != state { snapshot = state }
        let invalid = state.server == .sessionchanged
        if invalid && !sessionInvalid { sessionChange += 1 }
        sessionInvalid = invalid
    }

    var readerPresented = false { didSet { library?.mediaActive(active: readerPresented || audioActive) } }
    var audioActive = false { didSet { library?.mediaActive(active: readerPresented || audioActive) } }

    func foreground(_ active: Bool) { library?.foreground(started: active) }
    func syncNow() { library?.syncNow() }
    func downloadsChanged() { library?.localChanged() }
}

private final class IosShelfTransfers: NSObject, ErmaoShared.ShelfDownloadTarget, @unchecked Sendable {
    private let transfer: @MainActor @Sendable (String) async -> Void
    init(_ transfer: @escaping @MainActor @Sendable (String) async -> Void) {
        self.transfer = transfer
    }
    func downloadMissing(resourceId: String) async throws { await transfer(resourceId) }
}

private final class LibraryObserver: ErmaoShared.OfflineLibraryObserver {
    private let receive: @MainActor @Sendable () -> Void

    init(_ receive: @escaping @MainActor @Sendable () -> Void) {
        self.receive = receive
    }

    func changed(state: ErmaoShared.OfflineLibraryState) {
        Task { @MainActor [receive] in receive() }
    }
}

private enum CatalogRevisionKey: EnvironmentKey {
    static let defaultValue: Int64 = 0
}

struct OfflineArtwork: Equatable, @unchecked Sendable {
    let copies: ErmaoShared.OfflineCopies?
    let offline: Bool
    var shelfOptions: Int64 = 0
    var revision: Int64 = 0
}

private enum OfflineArtworkKey: EnvironmentKey {
    static let defaultValue = OfflineArtwork(copies: nil, offline: false)
}

extension EnvironmentValues {
    var offlineArtwork: OfflineArtwork {
        get { self[OfflineArtworkKey.self] }
        set { self[OfflineArtworkKey.self] = newValue }
    }

    var catalogRevision: Int64 {
        get { self[CatalogRevisionKey.self] }
        set { self[CatalogRevisionKey.self] = newValue }
    }
}
