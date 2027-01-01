import Foundation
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
            NSLog("Library catalog setup failed: %@", error.localizedDescription)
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
    var syncFailed: Bool { snapshot?.server == .syncfailed }
    var progressFailed: Bool { snapshot?.progressFailed == true }
    var conflict: ErmaoShared.OfflinePositionConflict? { snapshot?.positionConflict }
    var notice: LocalizedStringKey {
        if pendingMemberships > 0 { return "offline_shelves_waiting" }
        return offline ? "offline_banner" : "offline_sync_problem"
    }
    var revision: Int64 { snapshot?.revision ?? 0 }
    var shelfOptionsRevision: Int64 { snapshot?.shelfOptionsRevision ?? 0 }
    @Published private(set) var sessionChange = 0
    var pendingMemberships: Int { Int(snapshot?.pendingMemberships ?? 0) }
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
    func refresh() { library?.refresh() }
    func syncNow() { library?.syncNow() }
    func downloadsChanged() { library?.localChanged() }

    func resolve(_ item: ErmaoShared.OfflinePositionConflict, local: Bool) async throws {
        try await library?.resolvePosition(conflict: item, keepLocal: local)
    }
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


struct OfflineReadingNotice: View {
    @ObservedObject var store: OfflineLibraryStore
    @Environment(\.appTheme) private var theme
    @Environment(\.locale) private var locale
    @State private var presented = false
    @State private var saving = false
    @State private var failed = false

    var body: some View {
        Button {
            if store.conflict == nil {
                store.refresh()
            } else {
                failed = false
                presented = true
            }
        } label: {
            Text(LocalizedStringKey(store.conflict == nil ? "offline_position_delayed" : "offline_position_diff"))
                .appTextStyle(.label).foregroundStyle(theme.actionAccent)
                .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
        }
        .accessibilityIdentifier("offline-positions")
        .sheet(isPresented: $presented) {
            if let conflict = store.conflict {
                CompactActionSheet(title: Text("offline_position_choose")) {
                    Text(verbatim: conflict.title).appTextStyle(.callout).fontWeight(.semibold)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    PanelGroup {
                        SettingsNavigationRow(
                            "offline_position_local", status: conflict.local, systemImage: "iphone"
                        ) { choose(conflict, local: true) }
                        Divider()
                        SettingsNavigationRow(
                            "offline_position_remote",
                            status: conflict.other ?? localizedAppString("offline_position_start", locale: locale),
                            systemImage: "icloud"
                        ) { choose(conflict, local: false) }
                    }.disabled(saving)
                    Text(LocalizedStringKey(failed ? "offline_choice_failed" : "offline_position_explain"))
                        .appTextStyle(.label).foregroundStyle(theme.textSecondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
        .onChange(of: store.conflict == nil) { _, cleared in if cleared { presented = false } }
    }

    private func choose(_ item: ErmaoShared.OfflinePositionConflict, local: Bool) {
        guard !saving else { return }
        saving = true
        Task { @MainActor in
            defer { saving = false }
            do {
                try await store.resolve(item, local: local)
                presented = false
            } catch {
                failed = true
            }
        }
    }
}
