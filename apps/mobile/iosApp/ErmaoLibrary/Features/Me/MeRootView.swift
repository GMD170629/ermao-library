import SwiftUI
@preconcurrency import ErmaoShared

struct MeRootView: View {
    @ObservedObject var viewModel: SettingsViewModel
    @ObservedObject var administrativeStore: AdministrativeSettingsStore
    let onOpenRoute: @MainActor @Sendable (SettingsRoute) -> Void
    let onOpenDownloads: @MainActor @Sendable () -> Void
    let downloadStatus: String?
    let onOpenEmailAndKindle: @MainActor @Sendable () -> Void
    let onOpenKindleQueue: @MainActor @Sendable () -> Void
    let onOpenAdministrativeRoute: @MainActor @Sendable (AdministrativeSettingsRoute) -> Void

    @State private var confirmsLogout = false
    @State private var refreshAttempt = 0
    @EnvironmentObject private var offline: OfflineLibraryStore

    @Environment(\.appTheme) private var theme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    init(
        viewModel: SettingsViewModel,
        administrativeStore: AdministrativeSettingsStore,
        onOpenRoute: @escaping @MainActor @Sendable (SettingsRoute) -> Void,
        onOpenDownloads: @escaping @MainActor @Sendable () -> Void,
        downloadStatus: String? = nil,
        onOpenEmailAndKindle: @escaping @MainActor @Sendable () -> Void,
        onOpenKindleQueue: @escaping @MainActor @Sendable () -> Void,
        onOpenAdministrativeRoute: @escaping @MainActor @Sendable (AdministrativeSettingsRoute) -> Void
    ) {
        self.viewModel = viewModel
        self.administrativeStore = administrativeStore
        self.onOpenRoute = onOpenRoute
        self.onOpenDownloads = onOpenDownloads
        self.downloadStatus = downloadStatus
        self.onOpenEmailAndKindle = onOpenEmailAndKindle
        self.onOpenKindleQueue = onOpenKindleQueue
        self.onOpenAdministrativeRoute = onOpenAdministrativeRoute
    }

    var body: some View {
        SettingsScreen("tab.me") {
            ForEach(visibleCatalogGroups, id: \.id.wireValue) { group in
                SettingsSection(groupTitle(group.id.wireValue)) {
                    ForEach(group.itemIds, id: \.wireValue) { item in
                        settingsRow(item.wireValue)
                    }
                }
            }
            SettingsSection {
                signOutRow
            }
        }
        .settingsAlert(viewModel: viewModel)
        .onChange(of: offline.offline) { _, disconnected in
            if !disconnected && viewModel.refreshFailed { refreshAttempt += 1 }
        }
        .task(id: refreshAttempt) {
            administrativeStore.updateLocale(administrativeLocale)
            await viewModel.loadIfNeeded()
            guard !Task.isCancelled, !viewModel.refreshFailed else { return }
            guard administrativeStore.permissions.isAdmin || administrativeStore.permissions.canManageSystem else {
                return
            }
            await administrativeStore.loadSummary()
        }
        .onChange(of: viewModel.snapshot.locale) { _, _ in
            administrativeStore.updateLocale(administrativeLocale)
        }
        .environment(\.locale, activeLocale)
    }

    private var profileRow: some View {
        Button {
            onOpenRoute(.profile)
        } label: {
            HStack(spacing: SettingsMetrics.iconTitleSpacing) {
                SettingsAvatarView(data: viewModel.avatarData, size: SettingsMetrics.identityAvatarSize)
                VStack(alignment: .leading, spacing: .spaceHalf) {
                    Text(viewModel.snapshot.account.displayName)
                        .appTextStyle(.headline)
                        .foregroundStyle(theme.textPrimary)
                        .lineLimit(1)
                    Text("settings.profile.title")
                        .appTextStyle(.label)
                        .foregroundStyle(theme.textSecondary)
                }
                Spacer(minLength: .space1)
                SettingsChevron()
            }
            .frame(minHeight: SettingsMetrics.identityContentMinimumHeight)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowInsets(SettingsMetrics.rowInsets)
        .accessibilityLabel(Text("settings.profile.title"))
        .accessibilityValue(Text(viewModel.snapshot.account.displayName))
    }

    private var signOutRow: some View {
        Button(role: .destructive) {
            confirmsLogout = true
        } label: {
            Label("me.logout.action", systemImage: "rectangle.portrait.and.arrow.right")
                .appTextStyle(.callout)
                .foregroundStyle(theme.danger)
                .frame(maxWidth: .infinity, minHeight: SettingsMetrics.rowContentMinimumHeight)
                .contentShape(Rectangle())
        }
        .listRowInsets(SettingsMetrics.rowInsets)
        .disabled(viewModel.isBusy)
        .sheet(isPresented: $confirmsLogout) {
            AppConfirmationSheet(title: Text("me.logout.confirm.title"), parent: Text("tab.me"),
                                 message: Text("me.logout.confirm.message"), confirm: Text("me.logout.confirm.action")) {
                Task { await viewModel.signOut() }
            }
        }
    }

    private var syncDescription: String {
        let snapshot = offline.snapshot
        let key: String = switch snapshot?.server ?? .checking {
        case .online: "offline_sync_online"
        case .offline, .sessionchanged: "offline_sync_offline"
        case .syncfailed: "offline_sync_failed"
        case .legacy: "offline_sync_old"
        default: "offline_sync_check"
        }
        var labels = [localizedAppString(key, locale: activeLocale)]
        if snapshot?.server != .legacy {
            if let time = snapshot?.lastCatalogSync, time > 0 {
                let formatter = DateFormatter()
                formatter.locale = activeLocale
                formatter.dateStyle = .short
                formatter.timeStyle = .short
                let last = formatter.string(from: Date(timeIntervalSince1970: Double(time) / 1000))
                labels.append(String(format: localizedAppString("offline_sync_date", locale: activeLocale), locale: activeLocale, last))
            } else {
                labels.append(localizedAppString("offline_sync_never", locale: activeLocale))
            }
        }
        if offline.conflict != nil {
            labels.append(localizedAppString("offline_sync_conflict", locale: activeLocale))
        } else if snapshot?.hasPendingChanges == true {
            labels.append(localizedAppString("offline_sync_pending", locale: activeLocale))
        }
        return labels.joined(separator: " · ")
    }

    private var syncRow: some View {
        Button(action: offline.syncNow) {
            HStack(spacing: SettingsMetrics.iconTitleSpacing) {
                AppRowIcon(systemImage: "arrow.clockwise")
                VStack(alignment: .leading, spacing: .spaceHalf) {
                    Text("offline_sync_title").appTextStyle(.callout).foregroundStyle(theme.textPrimary)
                    Text(verbatim: syncDescription).appTextStyle(.label).foregroundStyle(theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: .spaceHalf)
                Text(LocalizedStringKey(offline.snapshot?.syncing == true ? "offline_sync_updating" : "offline_sync_now"))
                    .appTextStyle(.label).foregroundStyle(theme.actionAccent)
            }
            .frame(minHeight: SettingsMetrics.rowContentMinimumHeight)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowInsets(SettingsMetrics.rowInsets)
        .accessibilityIdentifier("settings.sync")
    }

    private var serverIdentityRow: some View {
        HStack(alignment: .center, spacing: SettingsMetrics.iconTitleSpacing) {
            AppRowIcon(systemImage: "server.rack")
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: .spaceHalf) {
                    serverIdentityText
                    Text("settings.server.current")
                        .appTextStyle(.label)
                        .foregroundStyle(theme.textSecondary)
                }
                Spacer(minLength: 0)
            } else {
                serverIdentityText
                Spacer(minLength: 0)
                Text("settings.server.current")
                    .appTextStyle(.label)
                    .foregroundStyle(theme.textSecondary)
            }
        }
        .frame(minHeight: SettingsMetrics.rowContentMinimumHeight)
        .listRowInsets(SettingsMetrics.rowInsets)
        .alignmentGuide(.listRowSeparatorLeading) { _ in
            SettingsMetrics.separatorLeading
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(
            Text(
                String(
                    format: String(
                        localized: "settings.server.accessibility.format",
                        locale: activeLocale
                    ),
                    locale: activeLocale,
                    viewModel.snapshot.server.displayName,
                    viewModel.snapshot.server.displayAddress
                )
            )
        )
    }

    private var serverIdentityText: some View {
        let server = viewModel.snapshot.server
        let showsName = !server.displayName.isEmpty && server.displayName != server.displayAddress
            && server.displayName != URL(string: server.baseURL)?.host
        return VStack(alignment: .leading, spacing: .spaceHalf) {
            if showsName {
                Text(server.displayName)
                    .appTextStyle(.callout)
                    .foregroundStyle(theme.textPrimary)
            }
            Text(server.displayAddress)
                .appTextStyle(showsName ? .label : .callout)
                .foregroundStyle(showsName ? theme.textSecondary : theme.textPrimary)
                .textSelection(.enabled)
        }
    }

    private var activeLocale: Locale {
        Locale(identifier: viewModel.snapshot.locale.rawValue)
    }

    private var administrativeCopy: AdministrativeCopyCatalog {
        AdministrativeCopyCatalog(locale: administrativeLocale)
    }

    private var administrativeLocale: AdministrativeSettingsLocale {
        viewModel.snapshot.locale == .zhCN ? .zhCN : .enUS
    }

    private var visibleCatalogGroups: [SettingsCatalogGroup] {
        SettingsCenterPublicKt.visibleSettingsGroups(
            isAdmin: administrativeStore.permissions.isAdmin,
            canManageSystem: administrativeStore.permissions.canManageSystem
        )
    }

    private func groupTitle(_ groupID: String) -> LocalizedStringKey? {
        switch groupID {
        case SettingsGroupId.userSettings.wireValue: "settings.user.section"
        case SettingsGroupId.systemSettings.wireValue: "settings.system.section"
        case SettingsGroupId.systemMaintenance.wireValue: "settings.maintenance.section"
        case SettingsGroupId.device.wireValue: "settings.device.section"
        case SettingsGroupId.product.wireValue: nil
        default: nil
        }
    }

    @ViewBuilder
    private func settingsRow(_ itemID: String) -> some View {
        switch itemID {
        case SettingsItemId.profile.wireValue:
            profileRow
            if viewModel.refreshFailed && !offline.offline {
                HStack(spacing: .space2) {
                    Text("settings.profile.refreshFailed")
                        .appTextStyle(.caption)
                        .foregroundStyle(theme.textSecondary)
                    Spacer(minLength: 0)
                    Button { refreshAttempt += 1 } label: {
                        Text("common.retry")
                            .font(.subheadline.weight(.medium))
                            .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.borderless)
                    .tint(theme.brandAccent)
                    .disabled(viewModel.isBusy)
                    .accessibilityIdentifier("settings.profile.retry")
                }
            }
        case SettingsItemId.security.wireValue:
            SettingsNavigationRow("settings.security.title", systemImage: "lock.shield") { onOpenRoute(.security) }
        case SettingsItemId.downloads.wireValue:
            SettingsNavigationRow(
                "downloads.title",
                status: downloadStatus,
                systemImage: "arrow.down.circle",
                action: onOpenDownloads
            )
        case SettingsItemId.emailKindle.wireValue:
            SettingsNavigationRow(
                "settings.emailKindle.title",
                statusKey: kindleStatusKey,
                systemImage: "envelope",
                action: onOpenEmailAndKindle
            )
        case SettingsItemId.kindleQueue.wireValue:
            SettingsNavigationRow(
                "settings.kindleQueue.title",
                status: kindleQueueStatus,
                systemImage: "paperplane",
                action: onOpenKindleQueue
            )
        case SettingsItemId.users.wireValue:
            administrativeRow(.usersPermissions, icon: "person.2", route: .users)
        case SettingsItemId.opds.wireValue:
            administrativeRow(.opds, icon: "network", route: .opds)
        case SettingsItemId.smtp.wireValue:
            administrativeRow(.outgoingMail, icon: "at", route: .smtp)
        case SettingsItemId.logs.wireValue:
            administrativeRow(.systemLogs, icon: "doc.text", route: .logs)
        case SettingsItemId.language.wireValue:
            SettingsNavigationRow(
                "settings.language.title",
                statusKey: LocalizedStringKey(viewModel.snapshot.locale.titleKey),
                systemImage: "globe"
            ) { onOpenRoute(.language) }
        case SettingsItemId.sync.wireValue:
            syncRow
        case SettingsItemId.currentServer.wireValue:
            serverIdentityRow
        case SettingsItemId.about.wireValue:
            SettingsNavigationRow(
                "settings.about.title",
                status: "v\(viewModel.snapshot.app.version)",
                systemImage: "info.circle"
            ) { onOpenAdministrativeRoute(.about) }
        default:
            EmptyView()
        }
    }

    private var kindleStatusKey: LocalizedStringKey? {
        guard case let .loaded(summary) = administrativeStore.summary, summary.kindleConfigured else {
            return nil
        }
        return "settings.status.configured"
    }

    private var kindleQueueStatus: String? {
        guard case let .loaded(summary) = administrativeStore.summary, summary.failedKindleCount > 0 else {
            return nil
        }
        return String(summary.failedKindleCount)
    }

    private func administrativeRow(
        _ title: AdministrativeCopyKey,
        icon: String,
        route: AdministrativeSettingsRoute
    ) -> some View {
        SettingsNavigationRow(
            verbatim: administrativeCopy[title],
            systemImage: icon
        ) {
            onOpenAdministrativeRoute(route)
        }
    }
}

struct SettingsDestinationView: View {
    let route: SettingsRoute
    @ObservedObject var viewModel: SettingsViewModel

    init(route: SettingsRoute, viewModel: SettingsViewModel) {
        self.route = route
        self.viewModel = viewModel
    }

    var body: some View {
        Group {
            switch route {
            case .profile:
                ProfileSettingsView(viewModel: viewModel)
            case .security:
                SecuritySettingsView(viewModel: viewModel)
            case .language:
                LanguageSettingsView(viewModel: viewModel)
            case .about:
                AboutSettingsView(viewModel: viewModel)
            }
        }
        .environment(\.locale, Locale(identifier: viewModel.snapshot.locale.rawValue))
    }
}
