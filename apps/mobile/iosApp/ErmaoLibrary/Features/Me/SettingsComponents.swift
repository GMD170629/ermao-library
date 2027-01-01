import SwiftUI
import UIKit

enum SettingsMetrics {
    static let rowMinimumHeight = CGFloat(PanelMetrics.settingRowHeight)
    static let horizontalInset = CGFloat(GeneratedDesignTokens.Settings.horizontalInset)
    static let verticalInset = CGFloat.spaceHalf
    static let iconSlotSize = CGFloat(PanelMetrics.settingIconSize)
    static let iconSize = CGFloat(PanelMetrics.settingIconSize)
    static let iconTitleSpacing = CGFloat(GeneratedDesignTokens.Settings.iconTitleSpacing)
    static let trailingSlotWidth = CGFloat(GeneratedDesignTokens.Settings.trailingSlotWidth)
    static let sectionSpacing = CGFloat(GeneratedDesignTokens.Settings.sectionSpacing)
    static let sectionHeaderBottomSpacing = CGFloat(GeneratedDesignTokens.Settings.sectionHeaderBottomSpacing)
    static let identityAvatarSize = CGFloat(GeneratedDesignTokens.Settings.identityAvatarSize)
    static let identityMinimumHeight = CGFloat(GeneratedDesignTokens.Settings.identityMinimumHeight)
    static let bottomActionHeight = CGFloat(GeneratedDesignTokens.Settings.bottomActionHeight)
    static let rowContentMinimumHeight = max(0, rowMinimumHeight - (verticalInset * 2))
    static let identityContentMinimumHeight = max(0, identityMinimumHeight - (verticalInset * 2))
    static let separatorLeading = iconSlotSize + iconTitleSpacing

    static var rowInsets: EdgeInsets {
        EdgeInsets(
            top: verticalInset,
            leading: horizontalInset,
            bottom: verticalInset,
            trailing: horizontalInset
        )
    }
}

struct SettingsAvatarView: View {
    @ObservedObject var avatar: SettingsAvatarCache
    var size: CGFloat = 64

    @Environment(\.appTheme) private var theme

    var body: some View {
        Group {
            if let data = avatar.content?.data, let image = UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Image(systemName: "person.crop.circle.fill")
                    .resizable()
                    .scaledToFit()
                    .foregroundStyle(theme.textSecondary)
            }
        }
        .frame(width: size, height: size)
        .clipShape(Circle())
        .overlay(Circle().stroke(theme.divider, lineWidth: 1))
        .accessibilityHidden(true)
    }
}

struct SettingsToolbarAction: View {
    let title: Text
    var working = false
    var disabled = false
    let action: @MainActor () -> Void

    init(
        _ titleKey: LocalizedStringKey,
        working: Bool = false,
        disabled: Bool = false,
        action: @escaping @MainActor () -> Void
    ) {
        title = Text(titleKey)
        self.working = working
        self.disabled = disabled
        self.action = action
    }

    init(
        verbatim title: String,
        working: Bool = false,
        disabled: Bool = false,
        action: @escaping @MainActor () -> Void
    ) {
        self.title = Text(verbatim: title)
        self.working = working
        self.disabled = disabled
        self.action = action
    }

    var body: some View {
        let unavailable = disabled || working
        Button(action: action) {
            Group {
                if working {
                    ProgressView().controlSize(.small).tint(.black)
                } else {
                    AppToolbarIcon(symbol: "checkmark")
                        .accessibilityHidden(true)
                }
            }
            .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
            .contentShape(Rectangle())
        }
        .accessibilityLabel(title)
        .opacity(disabled && !working ? 0.32 : 1)
        .disabled(unavailable)
    }
}

struct SettingsRowLabel: View {
    let titleKey: String
    let systemImage: String

    @Environment(\.appTheme) private var theme

    var body: some View {
        HStack(spacing: SettingsMetrics.iconTitleSpacing) {
            AppRowIcon(systemImage: systemImage)
            Text(LocalizedStringKey(titleKey))
                .appTextStyle(.callout)
                .foregroundStyle(theme.textPrimary)
        }
    }
}

struct SettingsChevron: View {
    @Environment(\.appTheme) private var theme

    var body: some View {
        Image(systemName: "chevron.forward")
            .font(.system(size: CGFloat(PanelMetrics.settingChevronSize), weight: .medium))
            .foregroundStyle(theme.textTertiary)
            .frame(width: SettingsMetrics.trailingSlotWidth)
            .accessibilityHidden(true)
    }
}

struct SettingsSectionHeader: View {
    let title: Text

    @Environment(\.appTheme) private var theme

    init(title: Text) {
        self.title = title
    }

    init(_ titleKey: LocalizedStringKey) {
        title = Text(titleKey)
    }

    init(verbatim title: String) {
        self.title = Text(verbatim: title)
    }

    var body: some View {
        title
            .appTextStyle(.headline)
            .foregroundStyle(theme.textSecondary)
            .textCase(nil)
            .padding(.bottom, SettingsMetrics.sectionHeaderBottomSpacing)
    }
}

struct SettingsSection<Content: View>: View {
    private let title: Text?
    private let content: Content

    init(_ titleKey: LocalizedStringKey? = nil, @ViewBuilder content: () -> Content) {
        title = titleKey.map { Text($0) }
        self.content = content()
    }

    var body: some View {
        Section {
            content
        } header: {
            if let title {
                SettingsSectionHeader(title: title)
            }
        }
    }
}

private struct SettingsRowText: View {
    let title: Text
    let detail: Text?
    @Environment(\.appTheme) private var theme

    var body: some View {
        if let detail {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: .space1) {
                    title.appTextStyle(.callout).foregroundStyle(theme.textPrimary).fixedSize()
                    Spacer(minLength: 0)
                    detail.appTextStyle(.label).foregroundStyle(theme.textSecondary).fixedSize()
                }
                VStack(alignment: .leading, spacing: .spaceHalf) {
                    title.appTextStyle(.callout).foregroundStyle(theme.textPrimary)
                    detail.appTextStyle(.label).foregroundStyle(theme.textSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .multilineTextAlignment(.leading)
            }
        } else {
            title.appTextStyle(.callout).foregroundStyle(theme.textPrimary)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

struct SettingsNavigationRow: View {
    let title: Text
    let status: Text?
    let systemImage: String
    let action: @MainActor () -> Void

    init(
        _ titleKey: LocalizedStringKey,
        statusKey: LocalizedStringKey? = nil,
        systemImage: String,
        action: @escaping @MainActor () -> Void
    ) {
        title = Text(titleKey)
        status = statusKey.map { Text($0) }
        self.systemImage = systemImage
        self.action = action
    }

    init(
        _ titleKey: LocalizedStringKey,
        status: String?,
        systemImage: String,
        action: @escaping @MainActor () -> Void
    ) {
        title = Text(titleKey)
        self.status = status.map { Text(verbatim: $0) }
        self.systemImage = systemImage
        self.action = action
    }

    init(
        verbatim title: String,
        status: String? = nil,
        systemImage: String,
        action: @escaping @MainActor () -> Void
    ) {
        self.title = Text(verbatim: title)
        self.status = status.map { Text(verbatim: $0) }
        self.systemImage = systemImage
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            HStack(spacing: SettingsMetrics.iconTitleSpacing) {
                AppRowIcon(systemImage: systemImage)
                SettingsRowText(title: title, detail: status)
                SettingsChevron()
            }
            .frame(minHeight: SettingsMetrics.rowContentMinimumHeight)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowInsets(SettingsMetrics.rowInsets)
        .alignmentGuide(.listRowSeparatorLeading) { _ in
            SettingsMetrics.separatorLeading
        }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }
}

struct SettingsValueRow: View {
    let title: Text
    let value: Text
    let systemImage: String?

    init(_ titleKey: LocalizedStringKey, value: String, systemImage: String? = nil) {
        title = Text(titleKey)
        self.value = Text(verbatim: value)
        self.systemImage = systemImage
    }

    init(verbatim title: String, value: String, systemImage: String? = nil) {
        self.title = Text(verbatim: title)
        self.value = Text(verbatim: value)
        self.systemImage = systemImage
    }

    var body: some View {
        HStack(alignment: .center, spacing: SettingsMetrics.iconTitleSpacing) {
            if let systemImage {
                AppRowIcon(systemImage: systemImage)
            }
            SettingsRowText(title: title, detail: value)
        }
        .frame(minHeight: SettingsMetrics.rowContentMinimumHeight)
        .listRowInsets(SettingsMetrics.rowInsets)
        .alignmentGuide(.listRowSeparatorLeading) { _ in
            systemImage == nil ? 0 : SettingsMetrics.separatorLeading
        }
    }
}

/// Draft selection belongs to the caller. Closing this sheet without a choice never writes to it.
struct SettingsChoiceRow<Value: Hashable>: View {
    let title: String
    let systemImage: String
    let options: [Value]
    @Binding var selection: Value
    let label: (Value) -> String
    var onOpen: (() -> Void)?
    var onReturn: (() -> Void)?
    @State private var presented = false
    @AccessibilityFocusState private var focused: Bool

    var body: some View {
        SettingsNavigationRow(verbatim: title, status: label(selection), systemImage: systemImage) {
            onOpen?()
            presented = true
        }
        .accessibilityFocused($focused)
        .sheet(isPresented: $presented, onDismiss: {
            onReturn?()
            focused = true
        }) {
            CompactActionSheet(title: Text(verbatim: title)) {
                PanelGroup {
                    ForEach(options, id: \.self) { option in
                        if option != options.first { Divider() }
                        AppSelectionRow(Text(verbatim: label(option)), systemImage: systemImage, selected: selection == option) {
                            selection = option
                            presented = false
                        }
                        .padding(.vertical, .spaceHalf)
                    }
                }
            }
        }
    }
}

struct SettingsToggleRow: View {
    @Environment(\.appTheme) private var theme
    let title: Text
    private var subtitle: String?
    let systemImage: String?
    @Binding var isOn: Bool

    init(_ titleKey: LocalizedStringKey, systemImage: String? = nil, isOn: Binding<Bool>) {
        title = Text(titleKey)
        self.systemImage = systemImage
        _isOn = isOn
    }

    init(verbatim title: String, subtitle: String? = nil, systemImage: String? = nil, isOn: Binding<Bool>) {
        self.title = Text(verbatim: title)
        self.subtitle = subtitle
        self.systemImage = systemImage
        _isOn = isOn
    }

    var body: some View {
        Toggle(isOn: $isOn) {
            HStack(spacing: SettingsMetrics.iconTitleSpacing) {
                if let systemImage {
                    AppRowIcon(systemImage: systemImage)
                }
                VStack(alignment: .leading, spacing: .spaceHalf) {
                    title.appTextStyle(.callout)
                    if let subtitle, !subtitle.isEmpty {
                        Text(verbatim: subtitle)
                            .appTextStyle(.label)
                            .foregroundStyle(theme.textSecondary)
                            .lineLimit(2)
                            .truncationMode(.middle)
                    }
                }
            }
        }
        .frame(minHeight: SettingsMetrics.rowContentMinimumHeight)
        .listRowInsets(SettingsMetrics.rowInsets)
        .alignmentGuide(.listRowSeparatorLeading) { _ in
            systemImage == nil ? 0 : SettingsMetrics.separatorLeading
        }
    }
}

struct SettingsFieldRow<Field: View>: View {
    let label: Text
    let field: Field

    init(_ labelKey: LocalizedStringKey, @ViewBuilder field: () -> Field) {
        label = Text(labelKey)
        self.field = field()
    }

    init(verbatim label: String, @ViewBuilder field: () -> Field) {
        self.label = Text(verbatim: label)
        self.field = field()
    }

    var body: some View {
        LabeledContent {
            field
        } label: {
            label.appTextStyle(.callout)
        }
        .frame(minHeight: SettingsMetrics.rowContentMinimumHeight)
        .listRowInsets(SettingsMetrics.rowInsets)
        .alignmentGuide(.listRowSeparatorLeading) { _ in 0 }
    }
}

/// A settings form row for editable text values.
///
/// Text input controls in settings use the trailing edge so values line up
/// across a form while labels and supporting copy retain the system leading
/// alignment. Keep this component for `TextField` and `SecureField` only;
/// pickers, toggles and other controls should use their dedicated row types.
struct SettingsTextInputRow<Field: View>: View {
    private let label: Text
    private let systemImage: String?
    private let field: Field

    init(_ labelKey: LocalizedStringKey, systemImage: String? = nil, @ViewBuilder field: () -> Field) {
        label = Text(labelKey)
        self.systemImage = systemImage
        self.field = field()
    }

    init(verbatim label: String, systemImage: String? = nil, @ViewBuilder field: () -> Field) {
        self.label = Text(verbatim: label)
        self.systemImage = systemImage
        self.field = field()
    }

    var body: some View {
        HStack(spacing: SettingsMetrics.iconTitleSpacing) {
            if let systemImage { AppRowIcon(systemImage: systemImage) }
            LabeledContent {
                field.appTextStyle(.label).multilineTextAlignment(.trailing)
                    .frame(minHeight: .iosMinimumTouchTarget)
            } label: {
                label.appTextStyle(.callout)
            }
        }
        .frame(minHeight: SettingsMetrics.rowContentMinimumHeight)
        .listRowInsets(SettingsMetrics.rowInsets)
        .alignmentGuide(.listRowSeparatorLeading) { _ in systemImage == nil ? 0 : SettingsMetrics.separatorLeading }
    }
}

struct SettingsActionRow: View {
    let title: Text
    let systemImage: String?
    let role: ButtonRole?
    let action: @MainActor () -> Void

    init(_ titleKey: LocalizedStringKey, systemImage: String? = nil, role: ButtonRole? = nil, action: @escaping @MainActor () -> Void) {
        title = Text(titleKey)
        self.systemImage = systemImage
        self.role = role
        self.action = action
    }

    init(verbatim title: String, systemImage: String? = nil, role: ButtonRole? = nil, action: @escaping @MainActor () -> Void) {
        self.title = Text(verbatim: title)
        self.systemImage = systemImage
        self.role = role
        self.action = action
    }

    var body: some View {
        Button(role: role, action: action) {
            HStack(spacing: SettingsMetrics.iconTitleSpacing) {
                if let systemImage {
                    Image(systemName: systemImage).font(.system(size: SettingsMetrics.iconSize))
                        .frame(width: SettingsMetrics.iconSlotSize).accessibilityHidden(true)
                }
                title.appTextStyle(.callout)
            }
                .frame(maxWidth: .infinity, minHeight: SettingsMetrics.rowContentMinimumHeight, alignment: .leading)
                .contentShape(Rectangle())
        }
        .listRowInsets(SettingsMetrics.rowInsets)
        .alignmentGuide(.listRowSeparatorLeading) { _ in systemImage == nil ? 0 : SettingsMetrics.separatorLeading }
    }
}

struct SettingsLoadingState: View {
    let title: LocalizedStringKey

    var body: some View {
        ProgressView(title)
            .frame(maxWidth: .infinity, minHeight: 160)
    }
}

struct SettingsEmptyState: View {
    let title: Text
    let systemImage: String

    var body: some View {
        ContentUnavailableView {
            Label { title } icon: { Image(systemName: systemImage) }
        }
    }
}

struct SettingsErrorState: View {
    let title: Text
    let message: Text?
    let retryTitle: Text
    let retry: @MainActor () -> Void

    var body: some View {
        ContentUnavailableView {
            Label { title } icon: { Image(systemName: "exclamationmark.triangle") }
        } description: {
            message
        } actions: {
            Button(action: retry) { retryTitle }
                .buttonStyle(.bordered)
        }
    }
}

struct SettingsBottomActionBar: View {
    let title: Text
    var destructive = false
    var working = false
    var disabled = false
    let action: @MainActor () -> Void

    @Environment(\.appTheme) private var theme

    init(
        _ titleKey: LocalizedStringKey,
        destructive: Bool = false,
        working: Bool = false,
        disabled: Bool = false,
        action: @escaping @MainActor () -> Void
    ) {
        title = Text(titleKey)
        self.destructive = destructive
        self.working = working
        self.disabled = disabled
        self.action = action
    }

    init(
        verbatim title: String,
        destructive: Bool = false,
        working: Bool = false,
        disabled: Bool = false,
        action: @escaping @MainActor () -> Void
    ) {
        self.title = Text(verbatim: title)
        self.destructive = destructive
        self.working = working
        self.disabled = disabled
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            ZStack {
                Label {
                    title.appTextStyle(.callout)
                } icon: {
                    Image(systemName: destructive ? "trash" : "checkmark")
                        .font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
                }
                .opacity(working ? 0 : 1)
                if working { ProgressView().tint(theme.onAction) }
            }
            .frame(maxWidth: .infinity, minHeight: SettingsMetrics.bottomActionHeight)
            .foregroundStyle(theme.onAction)
            .background(destructive ? theme.danger : theme.actionAccent,
                        in: RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.control)))
        }
        .buttonStyle(.plain)
        .opacity(disabled && !working ? 0.48 : 1)
        .disabled(disabled || working)
        .padding(.horizontal, SettingsMetrics.horizontalInset)
        .padding(.vertical, .space1)
        .background(.bar)
    }
}

struct SettingsScreen<Content: View>: View {
    let title: LocalizedStringKey
    var titleDisplayMode: NavigationBarItem.TitleDisplayMode = .inline
    let content: Content

    init(
        _ title: LocalizedStringKey,
        titleDisplayMode: NavigationBarItem.TitleDisplayMode = .inline,
        @ViewBuilder content: () -> Content
    ) {
        self.title = title
        self.titleDisplayMode = titleDisplayMode
        self.content = content()
    }

    var body: some View {
        AppGroupedList { content }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(titleDisplayMode)
    }
}

private struct SettingsAlertModifier: ViewModifier {
    @Environment(\.isCurrentSettingsLayer) private var active
    @ObservedObject var viewModel: SettingsViewModel

    func body(content: Content) -> some View {
        content.sheet(item: alertBinding) { alert in
            CompactActionSheet(title: Text(LocalizedStringKey(alert.titleKey))) {
                alertMessage(alert).appTextStyle(.callout).frame(maxWidth: .infinity, alignment: .leading)
                Button { viewModel.dismissAlert() } label: {
                    Label("common.ok", systemImage: "checkmark")
                }
                .buttonStyle(PanelActionStyle())
            }
        }
    }

    private func alertMessage(_ alert: SettingsAlert) -> Text {
        let message = Text(LocalizedStringKey(alert.messageKey))
        guard let referenceCode = alert.referenceCode else { return message }
        return message + Text("\n\n") + Text("settings.error.referenceCode") + Text(verbatim: ": \(referenceCode)")
    }

    private var alertBinding: Binding<SettingsAlert?> {
        Binding(
            get: { active ? viewModel.alert : nil },
            set: { value in
                if active, value == nil { viewModel.dismissAlert() }
            }
        )
    }
}

extension View {
    func settingsAlert(viewModel: SettingsViewModel) -> some View {
        modifier(SettingsAlertModifier(viewModel: viewModel))
    }
}
