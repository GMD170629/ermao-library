import SwiftUI

struct PrimaryActionButton: View {
    let title: LocalizedStringKey
    let systemImage: String?
    let expands: Bool
    let secondary: Bool
    let isWorking: Bool
    let isDisabled: Bool
    let action: () -> Void

    @Environment(\.appTheme) private var theme

    init(
        _ title: LocalizedStringKey,
        systemImage: String? = nil,
        expands: Bool = true,
        secondary: Bool = false,
        isWorking: Bool = false,
        isDisabled: Bool = false,
        action: @escaping () -> Void
    ) {
        self.title = title
        self.systemImage = systemImage
        self.expands = expands
        self.secondary = secondary
        self.isWorking = isWorking
        self.isDisabled = isDisabled
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            ZStack {
                Group {
                    if let systemImage {
                        Label(title, systemImage: systemImage)
                    } else {
                        Text(title)
                    }
                }
                .appTextStyle(.callout).fontWeight(.medium)
                .opacity(isWorking ? 0 : 1)
                if isWorking {
                    ProgressView()
                        .tint(secondary ? theme.actionAccent : theme.onAction)
                        .accessibilityLabel(Text("common.loading"))
                }
            }
            .frame(maxWidth: expands ? .infinity : nil)
            .contentShape(Rectangle())
        }
        .buttonStyle(.borderedProminent)
        .controlSize(.large)
        .buttonBorderShape(
            .roundedRectangle(radius: CGFloat(GeneratedDesignTokens.Radii.control))
        )
        .tint(secondary ? theme.accentSoft : theme.actionAccent)
        .foregroundStyle(secondary ? theme.actionAccent : theme.onAction)
        .disabled(isDisabled || isWorking)
        .accessibilityAddTraits(.isButton)
    }
}

struct AppBrandMark: View {
    let size: CGFloat

    var body: some View {
        Image("BrandMark")
            .resizable()
            .scaledToFit()
            .frame(width: size, height: size)
            .clipShape(Circle())
            .accessibilityHidden(true)
    }
}

struct AppToolbarIcon: View {
    let symbol: String
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        PanelIcon(symbol: symbol)
            .symbolRenderingMode(.monochrome)
            .foregroundStyle(Color.black)
            .background {
                if colorScheme == .dark {
                    Circle().fill(.white).padding(.spaceHalf)
                }
            }
    }
}

struct PanelIcon: View {
    let symbol: String

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: CGFloat(PanelMetrics.settingIconSize), weight: .medium))
            .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
            .contentShape(Rectangle())
    }
}

struct PanelShortcutLabel: View {
    let title: LocalizedStringKey
    let symbol: String

    var body: some View {
        VStack(spacing: .spaceHalf) {
            Image(systemName: symbol)
                .font(.system(size: CGFloat(PanelMetrics.settingIconSize), weight: .medium))
                .frame(height: CGFloat(PanelMetrics.settingIconSize))
                .accessibilityHidden(true)
            Text(title).appTextStyle(.caption).fontWeight(.medium)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.vertical, .spaceHalf)
        .frame(maxWidth: .infinity, minHeight: CGFloat(PanelMetrics.settingRowHeight))
        .contentShape(Rectangle())
    }
}

struct AppRowIcon: View {
    let systemImage: String
    private let slotSize = CGFloat(PanelMetrics.settingIconSize)

    @Environment(\.appTheme) private var theme

    var body: some View {
        Image(systemName: systemImage)
            .font(.system(size: CGFloat(PanelMetrics.settingIconSize), weight: .regular))
            .symbolVariant(.none)
            .symbolRenderingMode(.monochrome)
            .foregroundStyle(theme.textPrimary)
            .frame(width: slotSize, height: slotSize)
            .accessibilityHidden(true)
    }
}

struct AppSelectionRow: View {
    @Environment(\.appTheme) private var theme
    let title: Text
    let selected: Bool
    let multiple: Bool
    let systemImage: String?
    let action: () -> Void

    init(_ title: Text, systemImage: String? = nil, multiple: Bool = false, selected: Bool, action: @escaping () -> Void) {
        self.title = title
        self.selected = selected
        self.multiple = multiple
        self.systemImage = systemImage
        self.action = action
    }

    init(_ title: String, id: String, selection: Binding<Set<String>>) {
        self.init(Text(verbatim: title), multiple: true, selected: selection.wrappedValue.contains(id)) {
            if !selection.wrappedValue.insert(id).inserted { selection.wrappedValue.remove(id) }
        }
    }

    var body: some View {
        Button(action: action) {
            HStack(spacing: .space1Half) {
                if let systemImage { AppRowIcon(systemImage: systemImage) }
                title.appTextStyle(.callout).multilineTextAlignment(.leading)
                    .foregroundStyle(selected ? theme.actionAccent : theme.textPrimary)
                Spacer()
                if multiple {
                    PanelSelectionMark(checked: selected, palette: theme)
                } else {
                    Image(systemName: "checkmark")
                        .font(.system(size: CGFloat(PanelMetrics.settingCheckSize), weight: .medium))
                        .foregroundStyle(theme.actionAccent)
                        .opacity(selected ? 1 : 0)
                        .accessibilityHidden(true)
                }
            }
            .frame(minHeight: .iosMinimumTouchTarget)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct ServerIdentityView: View {
    let profile: RuntimeServerProfile

    @Environment(\.appTheme) private var theme

    var body: some View {
        HStack(spacing: .space1Half) {
            Image(systemName: "server.rack")
                .font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
                .foregroundStyle(theme.textSecondary)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: .spaceHalf) {
                Text(profile.displayName)
                    .appTextStyle(.callout)
                Text(displayHost)
                    .appTextStyle(.label)
                    .foregroundStyle(theme.textSecondary)
                    .textSelection(.enabled)
            }
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text(accessibilityDescription))
    }

    private var displayHost: String {
        guard let url = URL(string: profile.baseURL), let host = url.host else {
            return profile.baseURL
        }
        let path = url.path == "/" ? "" : url.path
        return host + path
    }

    private var accessibilityDescription: String {
        String(
            format: String(localized: "server.identity.accessibility.format"),
            locale: .current,
            profile.displayName,
            displayHost
        )
    }
}
