import SwiftUI
import UniformTypeIdentifiers
@preconcurrency import ErmaoShared

struct HomeUpdateCard: View {
    @ObservedObject private var updates = AppUpdateStore.shared

    var body: some View {
        if !updates.hidden, updates.release != nil {
            UpdateCard(updates: updates, later: updates.later)
        }
    }
}

struct UpdateNotificationView: View {
    @ObservedObject private var updates = AppUpdateStore.shared
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
            if updates.release != nil {
                UpdateCard(updates: updates, later: { dismiss() })
            } else {
                Text("updates.unavailable").padding(.space3)
            }
        }
        .padding(.space2)
        .appActionSheet(Text("updates.title"))
    }
}

private struct UpdateCard: View {
    @ObservedObject var updates: AppUpdateStore
    var later: (() -> Void)?
    @Environment(\.appTheme) private var theme
    @Environment(\.locale) private var locale
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var notes = false

    var body: some View {
        if let release = updates.release {
            VStack(alignment: .leading, spacing: .space1Half) {
                let format = updates.file == nil
                    ? String(localized: "updates.available", locale: locale)
                    : String(localized: "updates.ready", locale: locale)
                Text(verbatim: String(format: format, locale: locale, release.version))
                    .appTextStyle(.headline)
                    .foregroundStyle(theme.textPrimary)
                status
                    .appTextStyle(.callout)
                    .foregroundStyle(theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                if !release.notes.isEmpty && (updates.phase != .downloading || later == nil) {
                    DisclosureGroup(isExpanded: $notes) {
                        Text(verbatim: release.notes)
                            .appTextStyle(.callout)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.vertical, .space1)
                    } label: {
                        Text("updates.notes").appTextStyle(.callout).foregroundStyle(theme.actionAccent)
                    }
                }
                if updates.file != nil || [.available, .failed, .waitingForWifi, .importFailed].contains(updates.phase) {
                    let layout = typeSize.isAccessibilitySize
                        ? AnyLayout(VStackLayout(spacing: .space1))
                        : AnyLayout(HStackLayout(spacing: .space2))
                    layout {
                        if let later {
                            Button("updates.later", action: later)
                                .buttonStyle(.bordered)
                                .controlSize(.large)
                                .frame(maxWidth: .infinity)
                        }
                        if let file = updates.file {
                            ShareLink(item: file) {
                                Text("updates.export").appTextStyle(.callout).fontWeight(.medium)
                            }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.large)
                            .tint(theme.actionAccent)
                            .accessibilityIdentifier("update-export")
                        } else {
                            PrimaryActionButton(updates.phase == .failed ? "common.retry" : "updates.download") {
                                updates.start(manual: true)
                            }
                            .accessibilityIdentifier("update-download")
                        }
                    }
                }
            }
            .padding(.space2)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(theme.surfaceRaised, in: RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.task)))
            .accessibilityIdentifier("update-card")
        }
    }

    @ViewBuilder private var status: some View {
        switch updates.phase {
        case .available: Text("updates.available.hint")
        case .waitingForWifi: Text("updates.wifi.wait")
        case .downloading:
            if updates.total > 0 {
                let size = ByteCountFormatter.string(fromByteCount: updates.total, countStyle: .file)
                let downloaded = ByteCountFormatter.string(fromByteCount: updates.received, countStyle: .file)
                Text(verbatim: "\(downloaded) / \(size)").monospacedDigit()
                ProgressView(value: Double(updates.received), total: Double(updates.total))
            } else {
                Text("updates.downloading")
            }
        case .preparing: Text("updates.verifying")
        case .retrying: Text("updates.retrying")
        case .ready: Text("updates.export.hint")
        case .failed: Text("updates.failed")
        case .importFailed: Text("updates.import.failed")
        case .importing: Text("updates.importing")
        default: EmptyView()
        }
    }
}

struct UpdateSettingsSection: View {
    @ObservedObject private var updates = AppUpdateStore.shared
    @Environment(\.appTheme) private var theme
    @Environment(\.openURL) private var openURL
    @State private var importing = false

    private func preference(_ option: AppUpdateOption) -> Binding<Bool> {
        Binding(get: { option.enabled }, set: { updates.set(option, enabled: $0) })
    }

    var body: some View {
        SettingsSection("updates.title") {
            if updates.release != nil {
                UpdateCard(updates: updates).buttonStyle(.borderless)
            }
            if updates.release == nil || updates.canCheck || updates.recheck == .checking {
                SettingsActionRow("updates.check", systemImage: "arrow.clockwise") { updates.check(manual: true) }
                    .disabled(!updates.canCheck)
                    .accessibilityIdentifier("update-check")
                switch updates.recheck ?? updates.phase {
                case .current where updates.release != nil: Text("updates.no.newer")
                case .current: Text("updates.current")
                case .checking: Text("updates.checking")
                case .checkFailed: Text("updates.unavailable")
                case .imported: Text("updates.imported")
                case .importFailed where updates.release == nil: Text("updates.import.failed")
                case .importing where updates.release == nil: Text("updates.importing")
                default: EmptyView()
                }
            }
            SettingsToggleRow("updates.auto.check", isOn: preference(.autoCheck))
            SettingsToggleRow("updates.auto.download", isOn: preference(.autoDownload))
            SettingsToggleRow("updates.auto.wifi", isOn: preference(.wifiOnly))
                .disabled(!updates.preferences.autoDownload)
            SettingsToggleRow("updates.notify", isOn: preference(.notifyReady))
            if updates.preferences.notifyReady && updates.notificationsDenied {
                SettingsActionRow("updates.notifications.settings", systemImage: "bell") {
                    if let url = URL(string: UIApplication.openNotificationSettingsURLString) { openURL(url) }
                }
            }
        }
        if updates.file == nil && ![.downloading, .preparing, .retrying, .importing].contains(updates.phase) {
            SettingsSection {
                SettingsActionRow("updates.import", systemImage: "square.and.arrow.down") { importing = true }
                    .fileImporter(isPresented: $importing, allowedContentTypes: [UTType(filenameExtension: "ipa") ?? .data]) {
                        if case let .success(url) = $0 { updates.importSource(url) }
                    }
                Text("updates.import.hint").appTextStyle(.callout).foregroundStyle(theme.textSecondary)
            }
        }
    }
}
