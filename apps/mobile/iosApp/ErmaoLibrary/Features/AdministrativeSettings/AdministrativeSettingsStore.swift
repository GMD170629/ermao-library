import Foundation

@MainActor
final class AdministrativeSettingsStore: ObservableObject {
    @Published private(set) var summary: AdministrativeLoadState<AdministrativeManagementSummary> = .idle
    @Published private(set) var operationInFlight: String?
    @Published private(set) var notice: AdministrativeNotice?
    @Published private(set) var directorySelection: AdministrativeDirectorySelection?
    @Published private(set) var userRevision = 0

    func userListChanged() { userRevision += 1 }

    let client: any AdministrativeSettingsClient
    let permissions: AdministrativePermission
    @Published private(set) var copy: AdministrativeCopyCatalog
    private let onUnauthorized: @MainActor @Sendable () -> Void
    private var generations: [String: Int] = [:]

    init(
        client: any AdministrativeSettingsClient,
        permissions: AdministrativePermission,
        locale: AdministrativeSettingsLocale,
        onUnauthorized: @escaping @MainActor @Sendable () -> Void
    ) {
        self.client = client
        self.permissions = permissions
        copy = AdministrativeCopyCatalog(locale: locale)
        self.onUnauthorized = onUnauthorized
    }

    func updateLocale(_ locale: AdministrativeSettingsLocale) {
        guard copy.locale != locale else { return }
        copy = AdministrativeCopyCatalog(locale: locale)
        notice = nil
    }

    func loadSummary(force: Bool = false) async {
        if !force, case .loaded = summary { return }
        let request = beginRequest(scope: "summary")
        summary = .loading
        do {
            let value = try await client.loadManagementSummary()
            guard isCurrent(request, scope: "summary") else { return }
            summary = .loaded(value)
        } catch is CancellationError {
            return
        } catch {
            guard isCurrent(request, scope: "summary") else { return }
            let failure = map(error)
            summary = .failed(failure)
            handle(failure)
        }
    }

    func updateKindleSummary(_ settings: KindleSettings) {
        guard case let .loaded(current) = summary else { return }
        summary = .loaded(AdministrativeManagementSummary(
            kindleConfigured: settings.hasRecipient,
            failedKindleCount: current.failedKindleCount
        ))
    }

    func perform(
        id: String,
        success: AdministrativeCopyKey = .saved,
        operation: @escaping @Sendable () async throws -> Void
    ) async -> Bool {
        let result: AdministrativeOperationResult<Void> = await performValue(id: id, success: success) {
            try await operation()
        }
        if case .success = result { return true }
        return false
    }

    func performValue<Value: Sendable>(
        id: String,
        success: AdministrativeCopyKey? = .saved,
        operation: @escaping @Sendable () async throws -> Value
    ) async -> AdministrativeOperationResult<Value> {
        guard operationInFlight == nil else { return .cancelled }
        let request = beginRequest(scope: "operation")
        operationInFlight = id
        defer {
            // A cancelled child sheet still owns its operation until this request finishes.
            if generations["operation"] == request { operationInFlight = nil }
        }
        do {
            let value = try await operation()
            guard isCurrent(request, scope: "operation") else { return .cancelled }
            if let success { notice = AdministrativeNotice(style: .success, message: copy[success]) }
            return .success(value)
        } catch is CancellationError {
            return .cancelled
        } catch {
            guard isCurrent(request, scope: "operation") else { return .cancelled }
            handle(map(error))
            return .failed
        }
    }

    func load<Value: Equatable & Sendable>(
        scope: String = "load",
        operation: @escaping @Sendable () async throws -> Value
    ) async -> AdministrativeLoadState<Value> {
        let request = beginRequest(scope: scope)
        do {
            let value = try await operation()
            guard isCurrent(request, scope: scope) else { return .idle }
            return .loaded(value)
        } catch is CancellationError {
            return .idle
        } catch {
            guard isCurrent(request, scope: scope) else { return .idle }
            let failure = map(error)
            handle(failure, presentedInline: true)
            return .failed(failure)
        }
    }

    func loadValue<Value: Sendable>(
        scope: String = "load",
        operation: @escaping @Sendable () async throws -> Value
    ) async -> Value? {
        let request = beginRequest(scope: scope)
        do {
            let value = try await operation()
            guard isCurrent(request, scope: scope) else { return nil }
            return value
        } catch is CancellationError {
            return nil
        } catch {
            guard isCurrent(request, scope: scope) else { return nil }
            handle(map(error))
            return nil
        }
    }

    // Several layers can be mounted together. The foreground layer hands a success to
    // the app feedback presenter once, which keeps its lifetime across sheet dismissal.
    func takeSuccessNotice() -> AdministrativeNotice? {
        guard let value = notice, value.style == .success else { return nil }
        notice = nil
        return value
    }

    func replaceNotice(_ notice: AdministrativeNotice?) {
        self.notice = notice
    }

    func cancelPendingRequests() {
        for scope in generations.keys { generations[scope, default: 0] += 1 }
        operationInFlight = nil
        Task { try? await client.invalidatePendingResponses() }
    }

    func selectServerDirectory(_ path: String, for purpose: ServerDirectoryPurpose) {
        directorySelection = AdministrativeDirectorySelection(purpose: purpose, path: path)
    }

    func consumeServerDirectorySelection(for purpose: ServerDirectoryPurpose) -> String? {
        guard directorySelection?.purpose == purpose else { return nil }
        defer { directorySelection = nil }
        return directorySelection?.path
    }

    private func beginRequest(scope: String) -> Int {
        generations[scope, default: 0] += 1
        return generations[scope, default: 0]
    }

    private func isCurrent(_ request: Int, scope: String) -> Bool {
        request == generations[scope, default: 0] && !Task.isCancelled
    }

    private func map(_ error: Error) -> AdministrativeFailure {
        error as? AdministrativeFailure
            ?? AdministrativeFailure(kind: .transport, code: "transport")
    }

    private func handle(_ failure: AdministrativeFailure, presentedInline: Bool = false) {
        if failure.kind == .unauthorized {
            onUnauthorized()
        }
        notice = AdministrativeNotice(
            style: .error, message: copy.failureMessage(failure), presentedInline: presentedInline
        )
    }
}

enum AdministrativeOperationResult<Value: Sendable>: Sendable {
    case success(Value)
    case failed
    case cancelled
}

struct AdministrativeNotice: Identifiable, Equatable, Sendable {
    enum Style: Equatable, Sendable { case success, error, information }
    let id = UUID()
    let style: Style
    let message: String
    var presentedInline = false

    static func == (lhs: AdministrativeNotice, rhs: AdministrativeNotice) -> Bool {
        lhs.style == rhs.style && lhs.message == rhs.message && lhs.presentedInline == rhs.presentedInline
    }
}
