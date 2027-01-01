import Foundation
import Network
import SwiftUI
import UIKit
import UserNotifications
@preconcurrency import ErmaoShared

enum AppUpdatePhase: Equatable {
    case idle, checking, current, checkFailed, available, waitingForWifi
    case preparing, downloading, retrying, failed, ready, importing, imported, importFailed
}

enum AppUpdateOption: String, CaseIterable {
    case autoCheck, autoDownload, wifiOnly, notifyReady

    var key: String { "update." + rawValue }

    var enabled: Bool { UserDefaults.standard.object(forKey: key) as? Bool ?? true }
}

@MainActor
final class AppUpdateStore: ObservableObject {
    static let shared = AppUpdateStore()

    @Published private(set) var phase: AppUpdatePhase = .idle
    @Published private(set) var recheck: AppUpdatePhase?
    @Published private(set) var release: IpaRelease?
    @Published private(set) var file: URL?
    @Published private(set) var received: Int64 = 0
    @Published private(set) var total: Int64 = 0
    @Published private(set) var hidden = false
    @Published private(set) var notificationsDenied = false
    @Published var openFromNotification = false
    @Published private(set) var preferences = settings()

    private static func settings() -> MobileUpdatePreferences {
        MobileUpdatePreferences(
            autoCheck: AppUpdateOption.autoCheck.enabled,
            autoDownload: AppUpdateOption.autoDownload.enabled,
            wifiOnly: AppUpdateOption.wifiOnly.enabled,
            notifyReady: AppUpdateOption.notifyReady.enabled
        )
    }

    private var context: ContentRequestContext?
    private var owner: String?
    private var locale = Locale.current
    private let monitor = NWPathMonitor()
    private let archives = UpdateArchives.shared
    private var wifi = false
    @Published private(set) var automaticNetworkReady = false

    @Published private(set) var downloadLimitGB = UserDefaults.standard.object(forKey: "download.limitGB") as? Int
        ?? Int(DownloadRules.shared.defaultLimitGB)

    func setDownloadLimit(_ size: Int) {
        UserDefaults.standard.set(size, forKey: "download.limitGB")
        downloadLimitGB = size
        refreshDownloadRules()
    }

    private func refreshDownloadRules() {
        DownloadRules.shared.configure(wifiOnly: preferences.wifiOnly, wifi: wifi,
            limitGB: Int64(downloadLimitGB))
        let ready = !DownloadRules.shared.waitingForWifi
        if automaticNetworkReady != ready { automaticNetworkReady = ready }
    }

    func confirmMobileData(bytes: Int64 = 0) async -> Bool {
        guard monitor.currentPath.usesInterfaceType(.cellular) else { return true }
        let window = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .first(where: { $0.activationState == .foregroundActive })?.keyWindow
        guard var presenter = window?.rootViewController else { return false }
        while let next = presenter.presentedViewController { presenter = next }
        guard !(presenter is UIAlertController), !presenter.isBeingDismissed else { return false }
        let message = bytes > 0
            ? String(format: localizedAppString("download_data_bytes", locale: locale),
                     ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file))
            : localizedAppString("download_data_unknown", locale: locale)
        let alert = UIAlertController(title: localizedAppString("download_data_title", locale: locale),
                                      message: message, preferredStyle: .alert)
        return await withCheckedContinuation { reply in
            alert.addAction(UIAlertAction(title: localizedAppString("common.cancel", locale: locale),
                                          style: .cancel) { _ in reply.resume(returning: false) })
            alert.addAction(UIAlertAction(title: localizedAppString("download_data_continue", locale: locale),
                                          style: .default) { _ in reply.resume(returning: true) })
            presenter.present(alert, animated: true)
        }
    }
    private var preparingManually = false
    private var checkAfterRestore = false
    private var sessionCompletion: (() -> Void)?
    private lazy var session = UpdateSession.create()
    private var download: URLSessionDownloadTask?
    private var operation: Task<Void, Never>?
    private var verification: Task<Void, Never>?
    private var retryTask: Task<Void, Never>?
    private var retryDelay: UInt64 = 2
    private var job: IpaJob? = UpdateSession.job {
        didSet { UpdateSession.job = job }
    }

    private init() {
        refreshDownloadRules()
        monitor.pathUpdateHandler = { path in
            let connected = path.status == .satisfied && path.usesInterfaceType(.wifi)
            Task { @MainActor in AppUpdateStore.shared.networkChanged(wifi: connected) }
        }
        monitor.start(queue: DispatchQueue(label: "com.ermao.library.update-network"))
    }

    func bind(_ account: ContentRequestContext?) {
        guard !ContentUITestFixture.isEnabled, context?.connectionKey != account?.connectionKey else { return }
        let key = account.map {
            UpdateArchives.digest([$0.profileID, $0.namespaceKey, $0.baseURL, String($0.acceptsInsecureTLS)].joined(separator: "\u{0}"))
        }
        context = account
        owner = key
        operation?.cancel()
        operation = nil
        recheck = nil
        preparingManually = false
        checkAfterRestore = false
        if job?.owner != key {
            cancelDownload()
            clearNotification()
            openFromNotification = false
        }
        hidden = false
        file = nil
        release = nil
        phase = .idle
        guard let saved = job, saved.owner == key else { return }
        guard sharedRelease(saved.release).newerThan(current: SettingsAppInfo.current().version) else {
            cancelDownload()
            clearNotification()
            openFromNotification = false
            return
        }
        release = saved.release
        phase = .preparing
        operation = Task {
            let existing = try? await archives.verified(saved.release, owner: saved.owner)
            guard !Task.isCancelled, job?.id == saved.id else { return }
            if let existing {
                file = existing
                phase = .ready
                if checkAfterRestore && preferences.autoCheck { check() }
                return
            }
            let tasks = await sessionTasks()
            guard !Task.isCancelled, job?.id == saved.id, phase != .ready else { return }
            if let active = tasks.first(where: { $0.taskDescription == saved.id.uuidString }) as? URLSessionDownloadTask {
                download = active
                total = saved.downloadSize
                received = active.countOfBytesReceived
                phase = transferPhase(for: saved)
            } else if verification == nil {
                start(manual: saved.manual, previouslyApproved: true)
            }
        }
    }

    func home(_ account: ContentRequestContext, locale: Locale) {
        bind(account)
        self.locale = locale
        hidden = false
        if preferences.autoCheck {
            checkAfterRestore = phase == .preparing
            check()
        }
    }

    private func sessionTasks() async -> [URLSessionTask] {
        await withCheckedContinuation { continuation in
            session.getAllTasks { continuation.resume(returning: $0) }
        }
    }

    var canCheck: Bool {
        download == nil && recheck != .checking &&
            ![.checking, .preparing, .downloading, .retrying, .importing].contains(phase)
    }

    func check(manual: Bool = false) {
        guard let owner, let context, canCheck else { return }
        let previous = phase
        operation?.cancel()
        recheck = manual && release != nil ? .checking : nil
        if release == nil { phase = .checking }
        operation = Task {
            let client = client(for: context)
            defer { client.close() }
            do {
                let next = try await client.latest()
                try Task.checkCancellation()
                guard next.newerThan(current: SettingsAppInfo.current().version) else {
                    if release == nil { phase = .current }
                    if manual && release != nil { recheck = .current }
                    return
                }
                if release?.sha256 == next.ipa.sha256, file != nil || manual {
                    if manual { recheck = .current }
                    return
                }
                let chinese = locale.language.languageCode?.identifier == "zh"
                let notes = (try? await client.notes(release: next, chinese: chinese)) ?? ""
                try Task.checkCancellation()
                let candidate = IpaRelease(
                    version: next.version, size: next.ipa.size, sha256: next.ipa.sha256, notes: notes
                )
                let cached = try await archives.verified(candidate, owner: owner)
                try Task.checkCancellation()
                if job?.release.sha256 != candidate.sha256 { cancelDownload() }
                recheck = nil
                release = candidate
                file = cached
                if cached != nil {
                    phase = .ready
                } else {
                    start(manual: false)
                }
            } catch {
                guard !Task.isCancelled else { return }
                phase = release == nil ? .checkFailed : previous
                if manual && release != nil { recheck = .checkFailed }
            }
        }
    }

    private func sharedRelease(_ release: IpaRelease) -> IosRelease {
        IosRelease(version: release.version, ipa: MobileArtifact(size: release.size, sha256: release.sha256))
    }

    private func client(for context: ContentRequestContext) -> IosPackageClient {
        let profile = ErmaoShared.PublicKt.createReaderServerProfile(
            id: context.profileID, displayName: context.profileDisplayName, baseUrl: context.baseURL,
            serverIdentity: context.serverIdentity, isActive: true, acceptsInsecureTls: context.acceptsInsecureTLS
        )
        return IosCompositionKt.createIosPackageClient(cookieStore: KeychainCookiePayloadStore(), profile: profile)
    }

    func start(manual: Bool, previouslyApproved: Bool = false) {
        guard let owner, let context, let release, file == nil, verification == nil else { return }
        if let waiting = download {
            guard manual, phase == .waitingForWifi else { return }
            if !previouslyApproved, let current = job {
                // Keep the system's partial download until the user approves replacing it.
                Task {
                    let approved = await confirmMobileData(bytes: current.downloadSize)
                    guard approved, self.owner == owner, job?.id == current.id,
                          download === waiting, phase == .waitingForWifi else { return }
                    start(manual: true, previouslyApproved: true)
                }
                return
            }
            cancelDownload()
        }
        recheck = nil
        let action = preferences.action(manual: manual, wifi: wifi)
        if action == .offer { phase = .available; return }
        if action == .waitforwifi { phase = .waitingForWifi; return }
        operation?.cancel()
        retryTask?.cancel()
        phase = .preparing
        preparingManually = manual
        operation = Task {
            defer { if !Task.isCancelled { preparingManually = false } }
            let client = client(for: context)
            defer { client.close() }
            do {
                let source = try await archives.source(owner: owner)
                try Task.checkCancellation()
                let request = try await client.request(
                    release: sharedRelease(release), source: source?.sha256, sourceSize: source?.size ?? 0
                )
                try Task.checkCancellation()
                guard let url = URL(string: request.url), let host = url.host else { throw IpaError.invalidPackage }
                let pending = IpaJob(
                    id: UUID(), owner: owner, release: release,
                    pieces: request.plan.pieces.map { IpaPiece(offset: $0.offset, size: $0.size) },
                    manual: manual,
                    insecureOrigin: context.acceptsInsecureTLS ? UpdateSession.origin(host: host, port: url.port ?? 443) : nil
                )
                if manual && !previouslyApproved && pending.downloadSize > 0 {
                    let approved = await confirmMobileData(bytes: pending.downloadSize)
                    guard !Task.isCancelled, self.owner == owner else { return }
                    guard approved else {
                        phase = preferences.action(manual: false, wifi: wifi) == .waitforwifi ? .waitingForWifi : .available
                        return
                    }
                }
                job = pending
                total = pending.downloadSize
                received = 0
                if total == 0 {
                    let empty = URL.temporaryDirectory.appending(path: pending.id.uuidString)
                    try Data().write(to: empty)
                    delivered(id: pending.id.uuidString, payload: empty)
                    return
                }
                var message = URLRequest(url: url)
                message.httpShouldHandleCookies = false
                message.allowsCellularAccess = manual || !preferences.wifiOnly
                message.setValue(request.cookie, forHTTPHeaderField: "Cookie")
                message.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
                run(session.downloadTask(with: message), for: pending)
                if preferences.notifyReady { await notificationAccess(explicit: false) }
            } catch {
                if !Task.isCancelled { phase = .failed }
            }
        }
    }

    private func transferPhase(for job: IpaJob) -> AppUpdatePhase {
        preferences.action(manual: job.manual, wifi: wifi) == .waitforwifi ? .waitingForWifi : .downloading
    }

    private func run(_ task: URLSessionDownloadTask, for job: IpaJob) {
        download = task
        task.taskDescription = job.id.uuidString
        phase = transferPhase(for: job)
        task.resume()
    }

    func progress(id: String, received: Int64) {
        guard let job, job.id.uuidString == id, job.owner == owner else { return }
        self.received = min(received, job.downloadSize)
        total = job.downloadSize
        phase = transferPhase(for: job)
    }

    func interrupted(id: String, resume: Data?, retry: Bool) {
        guard let job, job.id.uuidString == id else { return }
        download = nil
        guard retry else { phase = .failed; return }
        phase = .retrying
        retryTask?.cancel()
        retryTask = Task {
            try? await Task.sleep(for: .seconds(retryDelay))
            guard !Task.isCancelled, self.job?.id == job.id else { return }
            retryDelay = min(retryDelay * 2, 60)
            if let resume {
                run(session.downloadTask(withResumeData: resume), for: job)
            } else if owner == job.owner {
                start(manual: job.manual, previouslyApproved: true)
            }
        }
    }

    func delivered(id: String, payload: URL?) {
        guard let job, job.id.uuidString == id else {
            if let payload { try? FileManager.default.removeItem(at: payload) }
            return
        }
        download = nil
        guard let payload else { phase = .failed; return }
        phase = .preparing
        verification = Task {
            defer { if self.job?.id == job.id { verification = nil } }
            do {
                let url = try await archives.finish(job, payload: payload)
                guard !Task.isCancelled, self.job?.id == job.id else { return }
                retryDelay = 2
                if owner == job.owner {
                    file = url
                    release = job.release
                    phase = .ready
                    hidden = false
                }
                if preferences.notifyReady { await postReady(job) }
            } catch {
                if !Task.isCancelled && self.job?.id == job.id { phase = .failed }
            }
        }
    }

    func reconnect(completion: @escaping () -> Void) {
        sessionCompletion = completion
        _ = session
    }

    func finishBackgroundEvents() {
        Task {
            await verification?.value
            let completion = sessionCompletion
            sessionCompletion = nil
            completion?()
        }
    }

    func later() {
        hidden = true
        clearNotification()
    }

    private func cancelDownload() {
        let previous = job?.id.uuidString
        job = nil
        retryTask?.cancel()
        verification?.cancel()
        verification = nil
        if let download {
            download.cancel()
            self.download = nil
        } else if let previous {
            Task {
                for task in await sessionTasks() where task.taskDescription == previous { task.cancel() }
            }
        }
    }

    func importSource(_ url: URL) {
        guard let owner, file == nil, download == nil, verification == nil else { return }
        operation?.cancel()
        recheck = nil
        cancelDownload()
        phase = .importing
        operation = Task {
            do {
                try await archives.importOriginal(url, owner: owner)
                guard !Task.isCancelled else { return }
                if release != nil { start(manual: false) } else { phase = .imported }
            } catch {
                if !Task.isCancelled { phase = .importFailed }
            }
        }
    }

    func set(_ option: AppUpdateOption, enabled: Bool) {
        guard option.enabled != enabled || option == .notifyReady else { return }
        UserDefaults.standard.set(enabled, forKey: option.key)
        preferences = Self.settings()
        refreshDownloadRules()
        switch option {
        case .notifyReady:
            if enabled {
                Task { await notificationAccess(explicit: true) }
            } else {
                clearNotification()
            }
        case .autoCheck:
            if enabled { check() }
        case .autoDownload, .wifiOnly:
            if option == .wifiOnly, job?.manual == false, download != nil || phase == .retrying {
                // A URLSession request's cellular policy cannot be changed in flight.
                cancelDownload()
                phase = .available
            }
            applyNetworkPreference()
        }
    }

    private func networkChanged(wifi: Bool) {
        guard wifi != self.wifi else { return }
        self.wifi = wifi
        refreshDownloadRules()
        guard preferences.autoDownload && preferences.wifiOnly else { return }
        // The background session already enforces allowsCellularAccess. Keep its
        // partial file and task when Wi-Fi drops, including across app suspension.
        if let job, download != nil {
            phase = transferPhase(for: job)
            return
        }
        if phase == .retrying || phase == .preparing { return }
        applyNetworkPreference()
    }

    private func applyNetworkPreference() {
        guard release != nil, file == nil, !preparingManually, job?.manual != true,
              verification == nil, phase != .importing else { return }
        let action = preferences.action(manual: false, wifi: wifi)
        if action == .download {
            if phase == .available || phase == .waitingForWifi { start(manual: false) }
        } else {
            operation?.cancel()
            recheck = nil
            cancelDownload()
            phase = action == .waitforwifi ? .waitingForWifi : .available
        }
    }

    private func notificationAccess(explicit: Bool) async {
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        if settings.authorizationStatus == .notDetermined || (explicit && settings.authorizationStatus == .provisional) {
            let options: UNAuthorizationOptions = explicit ? [.alert, .sound] : [.alert, .provisional]
            _ = try? await center.requestAuthorization(options: options)
        }
        notificationsDenied = await center.notificationSettings().authorizationStatus == .denied
    }

    private func clearNotification() {
        let center = UNUserNotificationCenter.current()
        center.removeDeliveredNotifications(withIdentifiers: [UpdateSession.notification])
        center.removePendingNotificationRequests(withIdentifiers: [UpdateSession.notification])
    }

    private func postReady(_ job: IpaJob) async {
        let content = UNMutableNotificationContent()
        content.title = String(format: String(localized: "updates.ready", locale: locale), job.release.version)
        content.body = String(localized: "updates.ready.notification", locale: locale)
        content.userInfo = ["owner": job.owner]
        let request = UNNotificationRequest(identifier: UpdateSession.notification, content: content, trigger: nil)
        try? await UNUserNotificationCenter.current().add(request)
    }
}
