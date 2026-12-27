import Foundation
import SwiftUI
import UIKit
import XCTest
@testable import ErmaoLibrary

final class AdministrativeSettingsTests: XCTestCase {
    func testUserDraftDefaultsAndPermissionsMatchSharedForm() {
        var draft = UserDraft.empty
        XCTAssertEqual(draft.locale, .zhCN)
        XCTAssertEqual(draft.role, .member)
        XCTAssertTrue(draft.enabled)
        XCTAssertFalse(draft.canViewManualImports)
        XCTAssertTrue(draft.libraryIDs.isEmpty)
        draft.displayName = "Reader"
        draft.account = "reader"
        draft.initialPassword = "1234567890"
        draft.canViewManualImports = true
        draft.libraryIDs = ["library-1"]
        XCTAssertTrue(draft.shared.isValid(creating: true))
        XCTAssertEqual(draft.shared.forCreation().libraryIds, ["library-1"])
        XCTAssertTrue(draft.shared.forCreation().canViewManualImports)
        XCTAssertEqual(draft.shared.forUpdate().libraryIds, ["library-1"])
        XCTAssertTrue(AdministrativeInputValidation.validDeletion(account: draft.account, confirmation: " READER "))
        XCTAssertFalse(AdministrativeInputValidation.validDeletion(account: draft.account, confirmation: "DELETE"))
    }

    func testCopyCatalogHasStrictZhEnglishParity() {
        XCTAssertTrue(AdministrativeCopyCatalog.hasCompleteParity())
        let zh = AdministrativeCopyCatalog(locale: .zhCN)
        let en = AdministrativeCopyCatalog(locale: .enUS)
        for key in AdministrativeCopyKey.allCases {
            XCTAssertFalse(zh[key].isEmpty, "Missing zh-CN copy: \(key)")
            XCTAssertFalse(en[key].isEmpty, "Missing en-US copy: \(key)")
        }
        XCTAssertEqual(zh[.managementTitle], "管理")
        XCTAssertEqual(en[.managementTitle], "Management")
        XCTAssertEqual(zh.importTaskKind("IMPORT_BOOK"), "导入图书")
        XCTAssertEqual(en.importTaskKind("IMPORT_BOOK"), "Import book")
    }

    func testPeriodicScanToggleUsesDailyIntervalAndKeepsFileWatchingIndependent() {
        for watchEnabled in [false, true] {
            var settings = LibraryScanSettings(watchEnabled: watchEnabled, intervalMinutes: 1_440)
            XCTAssertTrue(settings.periodicScanEnabled)

            settings.periodicScanEnabled = false
            XCTAssertEqual(settings.intervalMinutes, 0)
            XCTAssertFalse(settings.periodicScanEnabled)
            XCTAssertEqual(settings.watchEnabled, watchEnabled)

            settings.periodicScanEnabled = true
            XCTAssertEqual(settings.intervalMinutes, 1_440)
            XCTAssertTrue(settings.periodicScanEnabled)
            XCTAssertEqual(settings.watchEnabled, watchEnabled)
        }
    }

    @MainActor
    func testStoreCopyTracksAChangedLocale() {
        let store = AdministrativeSettingsStore(
            client: AdministrativeSettingsClientFake(),
            permissions: .init(isAdmin: true, canManageSystem: true),
            locale: .enUS,
            onUnauthorized: {}
        )

        store.updateLocale(.zhCN)

        XCTAssertEqual(store.copy.locale, .zhCN)
        XCTAssertEqual(store.copy[.managementTitle], "管理")
    }

    func testPermissionsKeepUserManagementAdminOnly() {
        let member = AdministrativePermission(isAdmin: false, canManageSystem: false)
        let systemManager = AdministrativePermission(isAdmin: false, canManageSystem: true)
        let admin = AdministrativePermission(isAdmin: true, canManageSystem: true)

        XCTAssertTrue(member.permits(.emailAndKindle))
        XCTAssertFalse(member.permits(.smtp))
        XCTAssertFalse(AdministrativePermission(isAdmin: true, canManageSystem: false).permits(.smtp))
        XCTAssertTrue(systemManager.permits(.smtp))
        XCTAssertTrue(systemManager.permits(.opds))
        XCTAssertTrue(systemManager.permits(.logs))
        XCTAssertFalse(systemManager.permits(.users))
        XCTAssertTrue(admin.permits(.users))
    }

    func testRetiredMobileAdministrativeRoutesAreNotPermitted() {
        let manager = AdministrativePermission(isAdmin: true, canManageSystem: true)
        let retired: [AdministrativeSettingsRoute] = [
            .librarySources,
            .librarySourceEditor(sourceID: nil),
            .serverDirectoryPicker(purpose: .scanDirectory),
            .importTasks(libraryID: "library"),
            .importTaskDetail(taskID: "task"),
            .importScans,
            .importPreferences,
            .organizeQueue,
            .organizeCandidates,
            .organizeRuns,
            .recognitionPolicy,
            .libraryOperations,
            .categoryGovernance,
            .metadataProviders,
            .metadataProvider(providerID: "provider"),
            .workDetailOrder,
        ]

        XCTAssertTrue(retired.allSatisfy { !$0.isAvailableOnMobile && !manager.permits($0) })
    }

    @MainActor
    func testUnauthorizedOperationRequestsReauthenticationAndDoesNotReportSuccess() async {
        let client = AdministrativeSettingsClientFake()
        client.nextError = AdministrativeFailure(kind: .unauthorized, code: "SESSION_EXPIRED")
        var reauthenticationCount = 0
        let store = AdministrativeSettingsStore(
            client: client,
            permissions: .init(isAdmin: true, canManageSystem: true),
            locale: .enUS,
            onUnauthorized: { reauthenticationCount += 1 }
        )

        let result = await store.perform(id: "save") {
            _ = try await client.saveKindle(.init(recipient: "reader@kindle.com", smtpConfigured: true, senderEmail: "sender@example.com"))
        }

        XCTAssertFalse(result)
        XCTAssertEqual(reauthenticationCount, 1)
        XCTAssertEqual(store.notice?.style, .error)
    }

    @MainActor
    func testStaleSummaryResponseCannotReplaceNewerResponse() async {
        let client = AdministrativeSettingsClientFake()
        client.summaryDelay = 150_000_000
        let store = AdministrativeSettingsStore(
            client: client,
            permissions: .init(isAdmin: true, canManageSystem: true),
            locale: .enUS,
            onUnauthorized: {}
        )

        let first = Task { await store.loadSummary(force: true) }
        await Task.yield()
        client.summaryDelay = 0
        client.summary = AdministrativeManagementSummary(kindleConfigured: true, failedKindleCount: 0)
        await store.loadSummary(force: true)
        await first.value

        guard case let .loaded(summary) = store.summary else {
            return XCTFail("Expected loaded summary")
        }
        XCTAssertTrue(summary.kindleConfigured)
    }

    @MainActor
    func testKindleStatusUsesPersonalRecipientAndPreservesQueueCount() async {
        let client = AdministrativeSettingsClientFake()
        client.summary = AdministrativeManagementSummary(kindleConfigured: true, failedKindleCount: 2)
        let store = AdministrativeSettingsStore(
            client: client,
            permissions: .init(isAdmin: false, canManageSystem: true),
            locale: .zhCN,
            onUnauthorized: {}
        )
        await store.loadSummary()
        store.updateKindleSummary(KindleSettings(recipient: "  ", smtpConfigured: true, senderEmail: "sender@example.test"))
        XCTAssertEqual(store.summary, .loaded(.init(kindleConfigured: false, failedKindleCount: 2)))
        store.updateKindleSummary(KindleSettings(recipient: "reader@example.test", smtpConfigured: false, senderEmail: ""))
        XCTAssertEqual(store.summary, .loaded(.init(kindleConfigured: true, failedKindleCount: 2)))
    }

    func testEveryAvailableMobileDestinationHasAStableRoute() {
        let routes: [AdministrativeSettingsRoute] = [
            .emailAndKindle, .kindleQueue, .users, .userEditor(userID: nil),
            .opds, .smtp, .logs, .about
        ]
        XCTAssertEqual(Set(routes).count, routes.count)
        XCTAssertTrue(routes.allSatisfy { $0.isAvailableOnMobile })
    }

    @MainActor
    func testUsersKeepListAndFilterPositionAcrossLoadingAndOutOfOrderResponses() async throws {
        let requests = UserListRequests()
        addTeardownBlock { await requests.cancelAll() }
        let client = AdministrativeSettingsClientFake()
        client.usersHandler = { _, enabled in try await requests.load(enabled: enabled) }
        let store = AdministrativeSettingsStore(
            client: client,
            permissions: .init(isAdmin: true, canManageSystem: true),
            locale: .enUS,
            onUnauthorized: {}
        )
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let originalWindow = scene.windows.first(where: \.isKeyWindow)
        let window = UIWindow(windowScene: scene)
        let search = UsersSettingsView.Search()
        window.rootViewController = UIHostingController(rootView:
            UsersSettingsView(store: store, search: search)
                .environmentObject(OperationFeedbackPresenter())
                .environment(\.administrativeCopy, store.copy)
                .environment(\.appTheme, AppTheme.app)
        )
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            window.rootViewController = nil
            originalWindow?.makeKey()
        }
        try await waitForUsersUI { await requests.count == 1 }
        try await waitForUsersUI { Self.descendant(UITextField.self, in: window) != nil }
        let field = try XCTUnwrap(Self.descendant(UITextField.self, in: window))
        let list = try XCTUnwrap(Self.descendant(UICollectionView.self, in: window))
        // The filter strip occupies the space between these two controls.
        let fieldY = field.convert(field.bounds, to: window).minY
        let listY = list.convert(list.bounds, to: window).minY

        func rowCount() -> Int { (0..<list.numberOfSections).reduce(0) { $0 + list.numberOfItems(inSection: $1) } }
        func assertStable(file: StaticString = #filePath, line: UInt = #line) {
            XCTAssertTrue(Self.descendant(UICollectionView.self, in: window) === list, file: file, line: line)
            XCTAssertEqual(field.convert(field.bounds, to: window).minY, fieldY, accuracy: 1, file: file, line: line)
            XCTAssertEqual(list.convert(list.bounds, to: window).minY, listY, accuracy: 1, file: file, line: line)
        }
        func capture(_ name: String) {
            let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
                window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
            }
            let attachment = XCTAttachment(image: image)
            attachment.name = name
            attachment.lifetime = .keepAlways
            add(attachment)
        }

        capture("users-initial-loading")
        await requests.finish(0, result: .success(Self.userPage(count: 3)))
        try await waitForUsersUI { rowCount() == 3 }
        assertStable()
        capture("users-loaded")

        search.filter = .enabled
        try await waitForUsersUI { await requests.count == 2 }
        XCTAssertEqual(rowCount(), 3, "Old rows should remain mounted during loading")
        assertStable()
        capture("users-switch-loading")

        search.filter = .disabled
        try await waitForUsersUI { await requests.count == 3 }
        let filters = await requests.filters
        XCTAssertEqual(filters, [nil, true, false])
        await requests.finish(2, result: .success(Self.userPage(count: 1, enabled: false)))
        try await waitForUsersUI { rowCount() == 1 }
        // Deliberately complete the cancelled request last, like a transport ignoring cancellation.
        await requests.finish(1, result: .success(Self.userPage(count: 2)))
        try await Task.sleep(for: .milliseconds(200))
        XCTAssertEqual(rowCount(), 1, "A stale response must not replace or clear the current result")
        assertStable()

        search.filter = .all
        try await waitForUsersUI { await requests.count == 4 }
        await requests.finish(3, result: .success(Self.userPage(count: 0)))
        try await waitForUsersUI { rowCount() == 0 }
        assertStable()
        capture("users-empty")

        search.filter = .enabled
        try await waitForUsersUI { await requests.count == 5 }
        await requests.finish(4, result: .failure(AdministrativeFailure(kind: .transport, code: "fixture")))
        try await waitForUsersUI { store.notice?.style == .error }
        assertStable()
        capture("users-failed")

        search.filter = .disabled
        try await waitForUsersUI { await requests.count == 6 }
        await requests.finish(5, result: .success(Self.userPage(count: 1, enabled: false)))
        try await waitForUsersUI { rowCount() == 1 }
        assertStable()
    }

    @MainActor
    private func waitForUsersUI(_ condition: () async -> Bool) async throws {
        for _ in 0..<100 {
            if await condition() { return }
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTFail("User list did not reach its expected state")
        throw AdministrativeFailure(kind: .transport, code: "test-timeout")
    }

    @MainActor
    private static func descendant<T: UIView>(_ type: T.Type, in view: UIView) -> T? {
        if let match = view as? T { return match }
        for child in view.subviews {
            if let match = descendant(type, in: child) { return match }
        }
        return nil
    }

    private static func userPage(count: Int, enabled: Bool = true) -> UserPage {
        UserPage(users: (0..<count).map {
            AdministrativeUser(id: "user-\($0)", displayName: "User \($0)", account: "user\($0)@example.com", role: .member,
                               enabled: enabled, canManageSystem: false, libraryIDs: [], canViewManualImports: false, locale: .enUS)
        }, page: 1, pageCount: 1, total: count)
    }

    @MainActor
    func testOnlyOneSettingsLayerHandlesSuccessAndExportPreparationIsSilent() async {
        let store = AdministrativeSettingsStore(
            client: AdministrativeSettingsClientFake(),
            permissions: .init(isAdmin: true, canManageSystem: true),
            locale: .enUS,
            onUnauthorized: {}
        )
        _ = await store.performValue(id: "saved") { true }
        XCTAssertEqual(store.takeSuccessNotice()?.style, .success)
        XCTAssertNil(store.takeSuccessNotice())
        _ = await store.performValue(id: "export-logs", success: nil) { true }
        XCTAssertNil(store.notice)
        store.replaceNotice(AdministrativeNotice(style: .error, message: "Retry"))
        XCTAssertNil(store.takeSuccessNotice())
        XCTAssertEqual(store.notice?.style, .error)
    }

    @MainActor
    func testServerDirectorySelectionIsScopedAndConsumedOnce() {
        let store = AdministrativeSettingsStore(
            client: AdministrativeSettingsClientFake(),
            permissions: .init(isAdmin: true, canManageSystem: true),
            locale: .enUS,
            onUnauthorized: {}
        )
        store.selectServerDirectory("/library/new", for: .createSource)
        XCTAssertNil(store.consumeServerDirectorySelection(for: .scanDirectory))
        XCTAssertEqual(store.consumeServerDirectorySelection(for: .createSource), "/library/new")
        XCTAssertNil(store.consumeServerDirectorySelection(for: .createSource))

        store.selectServerDirectory("/library/existing", for: .updateSource(sourceID: "source-1"))
        XCTAssertEqual(
            store.consumeServerDirectorySelection(for: .updateSource(sourceID: "source-1")),
            "/library/existing"
        )
    }
}

private actor UserListRequests {
    private(set) var filters: [Bool?] = []
    private var pending: [Int: CheckedContinuation<UserPage, Error>] = [:]
    var count: Int { filters.count }

    func load(enabled: Bool?) async throws -> UserPage {
        let id = filters.count
        filters.append(enabled)
        return try await withCheckedThrowingContinuation { pending[id] = $0 }
    }

    func finish(_ id: Int, result: Result<UserPage, Error>) {
        pending.removeValue(forKey: id)?.resume(with: result)
    }

    func cancelAll() {
        for continuation in pending.values { continuation.resume(throwing: CancellationError()) }
        pending.removeAll()
    }
}

private final class AdministrativeSettingsClientFake: AdministrativeSettingsClient, @unchecked Sendable {
    var usersHandler: (@Sendable (String, Bool?) async throws -> UserPage)?
    var nextError: Error?
    var summaryDelay: UInt64 = 0
    var summary = AdministrativeManagementSummary(kindleConfigured: false, failedKindleCount: 0)

    func invalidatePendingResponses() async throws {}
    func loadManagementSummary() async throws -> AdministrativeManagementSummary { if summaryDelay > 0 { try await Task.sleep(nanoseconds: summaryDelay) }; return summary }
    private func fail() throws { if let nextError { throw nextError } }
    func loadKindleSettings() async throws -> KindleSettings { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }
    func loadSMTPSettings() async throws -> SMTPSettings { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }
    func saveKindle(_ settings: KindleSettings) async throws -> KindleSettings { try fail(); return settings }
    func saveSMTP(_ settings: SMTPSettings) async throws -> SMTPSettings { try fail(); return settings }
    func sendSMTPTest(_ settings: SMTPSettings) async throws { try fail() }
    func loadKindleTasks(status: KindleTaskStatus?) async throws -> [KindleSendTask] { try fail(); return [] }
    func cancelKindleTask(id: String) async throws { try fail() }; func retryKindleTask(id: String) async throws { try fail() }; func deleteKindleTask(id: String) async throws { try fail() }
    func loadUsers(query: String, enabled: Bool?, page: Int) async throws -> UserPage {
        if let usersHandler { return try await usersHandler(query, enabled) }
        try fail()
        return .init(users: [], page: 1, pageCount: 1, total: 0)
    }
    func loadUserEditor(id: String?) async throws -> UserEditorSnapshot { try fail(); return .init(user: nil, scopes: []) }
    func loadUser(id: String) async throws -> AdministrativeUser { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }
    func createUser(_ draft: UserDraft) async throws -> AdministrativeUser { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }
    func updateUser(id: String, draft: UserDraft) async throws -> AdministrativeUser { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }
    func setUserEnabled(id: String, enabled: Bool) async throws -> AdministrativeUser { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }
    func deleteUser(id: String, confirmation: String) async throws { try fail() }; func resetUserPassword(id: String, newPassword: String) async throws { try fail() }
    func loadLibrarySources() async throws -> LibrarySourcesSnapshot { try fail(); return .init(storage: nil, sources: [], activeScan: nil) }
    func loadLibrarySource(id: String) async throws -> LibrarySource { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }
    func createLibrarySource(_ source: LibrarySource) async throws -> LibrarySource { try fail(); return source }; func updateLibrarySource(_ source: LibrarySource) async throws -> LibrarySource { try fail(); return source }
    func deleteLibrarySource(id: String) async throws { try fail() }; func rescanLibrarySource(id: String) async throws { try fail() }
    func loadServerDirectories(path: String?) async throws -> ServerDirectoryPage { try fail(); return .init(currentPath: "/", breadcrumbs: [], directories: []) }; func scanDirectory(path: String) async throws { try fail() }; func cancelDirectoryScan() async throws { try fail() }
    func loadImportTasks(libraryID: String) async throws -> [ImportTask] { try fail(); return [] }; func retryImportTask(id: String) async throws { try fail() }; func deleteImportTask(id: String) async throws { try fail() }; func clearCompletedImportTasks() async throws { try fail() }; func rescanAllLibrarySources() async throws { try fail() }
    func loadImportTaskDetail(id: String) async throws -> ImportTaskDetail { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }
    func loadImportScans() async throws -> [ImportScanJob] { try fail(); return [] }; func cancelImportScan(id: String) async throws { try fail() }
    func loadImportPreferences() async throws -> ImportPreferences { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }; func saveImportPreferences(_ preferences: ImportPreferences) async throws -> ImportPreferences { try fail(); return preferences }
    func loadLibraryScanSettings() async throws -> LibraryScanSettings { try fail(); return .init(watchEnabled: true, intervalMinutes: 1_440) }; func saveLibraryScanSettings(_ settings: LibraryScanSettings) async throws -> LibraryScanSettings { try fail(); return settings }
    func loadOrganizeJobs(status: OrganizeJobStatus?) async throws -> [OrganizeJob] { try fail(); return [] }; func loadPendingOrganizeJobs() async throws -> [OrganizeJob] { try fail(); return [] }; func loadOrganizeRuns() async throws -> [OrganizeRun] { try fail(); return [] }; func recognizeOrganizeJob(id: String) async throws { try fail() }; func deleteOrganizeJob(id: String) async throws { try fail() }; func loadRecognitionCandidates() async throws -> [RecognitionCandidate] { try fail(); return [] }
    func loadRecognitionPolicy() async throws -> RecognitionPolicy { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }; func saveRecognitionPolicy(_ policy: RecognitionPolicy) async throws -> RecognitionPolicy { try fail(); return policy }
    func loadLibraryOperations() async throws -> [LibraryOperation] { try fail(); return [] }; func undoLibraryOperation(id: String) async throws { try fail() }
    func loadCategories(kind: CategoryKind, query: String) async throws -> [GovernedCategory] { try fail(); return [] }; func renameCategory(id: String, name: String) async throws -> String { try fail(); return "operation" }; func mergeCategories(_ request: MergeCategoryRequest) async throws -> String { try fail(); return "operation" }; func deleteCategory(id: String) async throws { try fail() }
    func loadMetadataProviders() async throws -> [MetadataProvider] { try fail(); return [] }; func setMetadataProviderEnabled(id: String, enabled: Bool) async throws -> MetadataProvider { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }; func loadMetadataProviderConfiguration(id: String) async throws -> MetadataProviderConfiguration { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }; func saveMetadataProviderConfiguration(_ configuration: MetadataProviderConfiguration) async throws -> MetadataProviderConfiguration { try fail(); return configuration }; func testMetadataProvider(id: String) async throws -> MetadataProvider { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }
    func loadOPDSConfiguration() async throws -> OPDSConfiguration { try fail(); return .init(enabled: false, publicBaseURL: "", catalogURL: nil, running: false) }; func saveOPDSConfiguration(_ configuration: OPDSConfiguration) async throws -> OPDSConfiguration { try fail(); return configuration }
    func loadWorkDetailOrder() async throws -> [AdministrativeWorkDetailSection] { try fail(); return AdministrativeWorkDetailSection.allCases }; func saveWorkDetailOrder(_ order: [AdministrativeWorkDetailSection]) async throws -> [AdministrativeWorkDetailSection] { try fail(); return order }
    func loadLogs(filter: LogFilter) async throws -> LogPage { try fail(); return .init(events: [], usedBytes: 0, retentionDays: 1) }; func loadLogSettings() async throws -> LogSettings { try fail(); return .init(retentionDays: 50) }; func saveLogSettings(_ settings: LogSettings) async throws -> LogSettings { try fail(); return settings }; func prepareLogExport(filter: LogFilter) async throws -> AdministrativeExportFile { try fail(); throw AdministrativeFailure(kind: .notFound, code: "fixture") }; func clearLogs() async throws { try fail() }
    func loadAbout() async throws -> AdministrativeAbout { try fail(); return .init(appVersion: "", appBuild: "", serverVersion: "", supportedFormats: [], license: "", repositoryURL: nil, releases: []) }
}
