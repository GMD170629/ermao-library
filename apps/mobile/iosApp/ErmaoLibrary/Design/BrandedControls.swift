import SwiftUI

struct PrimaryActionButton: View {
    let title: LocalizedStringKey
    let systemImage: String?
    let expands: Bool
    let isWorking: Bool
    let isDisabled: Bool
    let action: () -> Void

    @Environment(\.appTheme) private var theme

    init(
        _ title: LocalizedStringKey,
        systemImage: String? = nil,
        expands: Bool = true,
        isWorking: Bool = false,
        isDisabled: Bool = false,
        action: @escaping () -> Void
    ) {
        self.title = title
        self.systemImage = systemImage
        self.expands = expands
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
                .appTextStyle(.button)
                .opacity(isWorking ? 0 : 1)
                if isWorking {
                    ProgressView()
                        .tint(theme.onAction)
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
        .tint(theme.actionAccent)
        .foregroundStyle(theme.onAction)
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

struct AppRowIcon: View {
    let systemImage: String
    private let slotSize = CGFloat(GeneratedDesignTokens.Settings.iconSlotSize)

    @Environment(\.appTheme) private var theme

    var body: some View {
        Image(systemName: systemImage)
            .font(.system(size: CGFloat(GeneratedDesignTokens.Settings.iconSize), weight: .regular))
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
    let action: () -> Void

    init(_ title: Text, selected: Bool, action: @escaping () -> Void) {
        self.title = title
        self.selected = selected
        self.action = action
    }

    init(_ title: String, id: String, selection: Binding<Set<String>>) {
        self.init(Text(verbatim: title), selected: selection.wrappedValue.contains(id)) {
            if !selection.wrappedValue.insert(id).inserted { selection.wrappedValue.remove(id) }
        }
    }

    var body: some View {
        Button(action: action) {
            HStack {
                title.foregroundStyle(theme.textPrimary)
                Spacer()
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(selected ? theme.brandAccent : theme.textTertiary)
                    .accessibilityHidden(true)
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
                .font(.title2)
                .foregroundStyle(theme.textSecondary)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: .spaceHalf) {
                Text(profile.displayName)
                    .appTextStyle(.headline)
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
