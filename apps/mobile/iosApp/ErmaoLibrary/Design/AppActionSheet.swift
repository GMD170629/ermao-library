import SwiftUI
import UIKit

typealias PanelMetrics = GeneratedDesignTokens.ReaderControls

/// Reader pages supply their active book palette. App panels use the current app theme.
protocol PanelPalette {
    var surface: Color { get }
    var foreground: Color { get }
    var secondary: Color { get }
    var divider: Color { get }
    var accent: Color { get }
    var danger: Color { get }
}

extension AppTheme: PanelPalette {
    var foreground: Color { textPrimary }
    var secondary: Color { textSecondary }
    var accent: Color { actionAccent }
}

private struct CurrentSettingsLayerKey: EnvironmentKey {
    static let defaultValue = true
}

extension EnvironmentValues {
    var isCurrentSettingsLayer: Bool {
        get { self[CurrentSettingsLayerKey.self] }
        set { self[CurrentSettingsLayerKey.self] = newValue }
    }
}

private struct PanelHeaderHeight: PreferenceKey {
    static var defaultValue: CGFloat { 0 }
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) }
}

// Apply inside the presenting .sheet so dismiss always targets the top window.
struct AppActionSheet: ViewModifier {
    @Environment(\.dismiss) private var dismiss
    let title: Text
    let palette: any PanelPalette
    let closeLabel: Text
    let closeIdentifier: String
    var showsBackButton = false
    let onClose: (() -> Void)?

    @ScaledMetric(relativeTo: .headline) private var titleSize = CGFloat(PanelMetrics.settingTitleSize)

    private func close() {
        if let onClose { onClose() } else { dismiss() }
    }

    func body(content: Content) -> some View {
        VStack(spacing: 0) {
            HStack(spacing: .space1) {
                if showsBackButton {
                    Button { dismiss() } label: { AppToolbarIcon(symbol: "chevron.backward") }
                        .accessibilityLabel(Text("common.back"))
                } else {
                    Color.clear.frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                        .accessibilityHidden(true)
                }
                title.font(.system(size: titleSize, weight: .semibold)).multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity)
                    .accessibilityAddTraits(.isHeader)
                Button(action: close) {
                    AppToolbarIcon(symbol: "xmark")
                }
                .accessibilityLabel(closeLabel)
                .accessibilityIdentifier(closeIdentifier)
                .keyboardShortcut(.cancelAction)
            }
            .buttonStyle(.plain)
            .padding(.horizontal, .space1Half)
            .padding(.top, .space2).padding(.bottom, .space1)
            .background {
                GeometryReader { proxy in
                    Color.clear.preference(key: PanelHeaderHeight.self, value: proxy.size.height)
                }
            }
            Divider().overlay(palette.divider)
            content
        }
        .foregroundStyle(palette.foreground, palette.secondary)
        .tint(palette.accent)
        .presentationBackground(palette.surface)
        .presentationDragIndicator(.visible)
        .accessibilityAction(.escape, close)
    }
}

private struct ThemedActionSheet: ViewModifier {
    @Environment(\.appTheme) private var theme
    let title: Text
    let onClose: (() -> Void)?

    func body(content: Content) -> some View {
        content
            .modifier(AppActionSheet(title: title, palette: theme,
                                     closeLabel: Text("common.close"), closeIdentifier: "panel.close",
                                     onClose: onClose))
            .background(theme.navigation.ignoresSafeArea())
            .presentationCompactAdaptation(.none)
            .toggleStyle(PanelToggleStyle(rowHeight: .iosMinimumTouchTarget, palette: theme))
    }
}

extension View {
    func appActionSheet(_ title: Text, onClose: (() -> Void)? = nil) -> some View {
        modifier(ThemedActionSheet(title: title, onClose: onClose))
    }
}

/// A short choice or confirmation follows its actual content, including wrapping at larger text sizes.
struct CompactActionSheet<Content: View>: View {
    let title: Text
    var onClose: (() -> Void)? = nil
    @ViewBuilder let content: Content
    @State private var contentHeight = CGFloat(PanelMetrics.settingRowHeight) * 3
    @State private var headerHeight = CGFloat.iosMinimumTouchTarget + .space3
    @State private var expanded = false

    private var fittedDetent: PresentationDetent { .height(contentHeight + headerHeight + 1) }

    var body: some View {
        ScrollView {
            VStack(spacing: .space1Half) { content }
                .frame(maxWidth: .infinity)
                .padding(.horizontal, .space2)
                .padding(.vertical, .space1Half)
                .background {
                    GeometryReader { proxy in
                        Color.clear.preference(key: BodyHeight.self, value: proxy.size.height)
                    }
                }
        }
        .scrollBounceBehavior(.basedOnSize)
        .scrollDismissesKeyboard(.interactively)
        .onPreferenceChange(BodyHeight.self) { value in
            if value > 0 { contentHeight = value.rounded(.up) }
        }
        .appActionSheet(title, onClose: onClose)
        .onPreferenceChange(PanelHeaderHeight.self) { value in
            if value > 0 { headerHeight = value.rounded(.up) }
        }
        .presentationDetents([fittedDetent, .large], selection: Binding(
            get: { expanded ? .large : fittedDetent },
            set: { expanded = $0 == .large }
        ))
    }

    private struct BodyHeight: PreferenceKey {
        static var defaultValue: CGFloat { 0 }
        static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) }
    }
}

struct AppConfirmationSheet: View {
    @Environment(\.dismiss) private var dismiss
    let title: Text
    var message: Text?
    let confirm: Text
    var destructive = true
    let action: () -> Void

    var body: some View {
        CompactActionSheet(title: title) {
            if let message {
                message.appTextStyle(.callout).multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            HStack(spacing: .space1) {
                Button(role: .cancel) { dismiss() } label: {
                    Label("common.cancel", systemImage: "xmark")
                }.accessibilityIdentifier("panel.cancel")
                Button(role: destructive ? .destructive : nil) {
                    dismiss()
                    action()
                } label: {
                    Label { confirm } icon: { Image(systemName: "checkmark") }
                }.accessibilityIdentifier("panel.confirm")
            }
            .buttonStyle(PanelActionStyle())
            .fixedSize(horizontal: false, vertical: true)
        }
    }
}

struct PanelActionStyle: ButtonStyle {
    @Environment(\.appTheme) private var theme
    @Environment(\.isEnabled) private var enabled

    var palette: (any PanelPalette)?
    var prominent = false

    func makeBody(configuration: Configuration) -> some View {
        let colors = palette ?? theme
        let destructive = configuration.role == .destructive
        let tint = destructive ? colors.danger : colors.accent
        let emphasis = configuration.isPressed ? 0.20 : 0.12
        let fill = prominent || destructive ? tint.opacity(emphasis)
            : colors.foreground.opacity(configuration.isPressed ? 0.12 : 0.06)
        return configuration.label
            .labelStyle(.titleAndIcon)
            .appTextStyle(.callout)
            .fontWeight(prominent ? .semibold : .medium)
            .foregroundStyle(configuration.role == .cancel ? colors.foreground : tint)
            .multilineTextAlignment(.center)
            .padding(.horizontal, .spaceHalf).padding(.vertical, .space1)
            .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget, maxHeight: .infinity)
            .background(fill, in: RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.control)))
            .opacity(enabled ? 1 : 0.45)
            .contentShape(Rectangle())
    }
}

struct PanelToggleStyle: ToggleStyle {
    var rowHeight = CGFloat(PanelMetrics.settingRowHeight)
    let palette: any PanelPalette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        Button { configuration.isOn.toggle() } label: {
            HStack(spacing: .space1) {
                configuration.label
                Spacer(minLength: 0)
                Capsule()
                    .fill(configuration.isOn ? palette.accent : palette.foreground.opacity(0.17))
                    .frame(width: CGFloat(PanelMetrics.settingSwitchWidth),
                           height: CGFloat(PanelMetrics.settingSwitchHeight))
                    .overlay(alignment: configuration.isOn ? .trailing : .leading) {
                        let diameter = CGFloat(PanelMetrics.settingSwitchHeight) - 4
                        Circle().fill(.white).frame(width: diameter, height: diameter).padding(2)
                    }
                    .animation(reduceMotion ? nil : .easeInOut(duration: 0.16), value: configuration.isOn)
            }
            .frame(minHeight: rowHeight)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityRepresentation {
            Toggle(isOn: configuration.$isOn) { configuration.label }
                .toggleStyle(.switch)
        }
    }
}

struct PanelSegments<Content: View>: View {
    let palette: any PanelPalette
    @ViewBuilder let content: Content

    var body: some View {
        HStack(spacing: 0) { content }
            .padding(.horizontal, 3)
            .background {
                RoundedRectangle(cornerRadius: .space1Half)
                    .fill(palette.foreground.opacity(0.06))
                    .padding(.vertical, (.iosMinimumTouchTarget - CGFloat(PanelMetrics.settingSegmentHeight)) / 2)
            }
            .buttonStyle(.plain)
    }
}

struct PanelSegment<Label: View>: View {
    let selected: Bool
    let palette: any PanelPalette
    let choose: () -> Void
    @ViewBuilder let label: Label
    @ScaledMetric(relativeTo: .subheadline) private var fontSize = CGFloat(PanelMetrics.settingValueSize)

    var body: some View {
        Button(action: choose) {
            label
                .font(.system(size: fontSize, weight: .medium))
                .foregroundStyle(selected ? palette.accent : palette.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, .space1)
                .frame(minWidth: .iosMinimumTouchTarget, maxWidth: .infinity,
                       minHeight: CGFloat(PanelMetrics.settingSegmentHeight) - 6)
                .background(selected ? palette.surface : Color.clear, in: RoundedRectangle(cornerRadius: .space1))
                .padding(.vertical, (.iosMinimumTouchTarget - CGFloat(PanelMetrics.settingSegmentHeight) + 6) / 2)
                .contentShape(Rectangle())
        }
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct PanelSelectionMark: View {
    let checked: Bool
    let palette: any PanelPalette

    var body: some View {
        Image(systemName: checked ? "checkmark.square.fill" : "square")
            .font(.system(size: CGFloat(PanelMetrics.settingCheckSize)))
            .foregroundStyle(checked ? palette.accent : palette.secondary)
            .accessibilityHidden(true)
    }
}

struct PanelTab: View {
    let title: LocalizedStringKey
    let symbol: String
    let selected: Bool
    let palette: any PanelPalette
    var labelInset: CGFloat = 0
    let choose: () -> Void

    var body: some View {
        PanelSegment(selected: selected, palette: palette, choose: choose) {
            HStack(spacing: .spaceHalf) {
                Image(systemName: symbol).accessibilityHidden(true)
                Text(title).fixedSize(horizontal: false, vertical: true)
            }
            .padding(.horizontal, labelInset)
        }
    }
}

struct PanelGroup<Content: View>: View {
    @Environment(\.appTheme) private var theme
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) { content }
            .padding(.horizontal, .space2)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(theme.surfaceRaised, in: RoundedRectangle(cornerRadius: .space1Half))
    }
}

struct PanelSearchField: View {
    let prompt: Text
    @Binding var text: String
    var submit: () -> Void = {}
    @Environment(\.appTheme) private var theme

    var body: some View {
        HStack(spacing: .space1) {
            AppRowIcon(systemImage: "magnifyingglass")
            TextField(text: $text, prompt: prompt) { prompt }
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .submitLabel(.search).onSubmit(submit)
                .appTextStyle(.callout)
            if !text.isEmpty {
                Button {
                    text = ""
                    submit()
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: CGFloat(PanelMetrics.settingCheckSize)))
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                }
                .foregroundStyle(theme.textSecondary)
                .accessibilityLabel(Text("common.clear"))
            }
        }
        .padding(.leading, .space1Half)
        .frame(minHeight: .iosMinimumTouchTarget)
        .background(theme.surfaceRaised, in: RoundedRectangle(cornerRadius: .space1Half))
    }
}

/// Route a downward swipe through the same draft / pending-save check as the header buttons.
struct PanelDismissGuard: UIViewControllerRepresentable {
    let blocked: Bool
    let onAttempt: () -> Void

    func makeUIViewController(context: Context) -> Controller { Controller() }
    func updateUIViewController(_ controller: Controller, context: Context) {
        controller.blocked = blocked
        controller.onAttempt = onAttempt
        controller.updateGesture()
    }
    static func dismantleUIViewController(_ controller: Controller, coordinator: ()) { controller.restoreGesture() }

    final class Controller: UIViewController, UIAdaptivePresentationControllerDelegate {
        var blocked = false
        var onAttempt: () -> Void = {}
        private weak var guardedPresentation: UIPresentationController?
        private weak var previousDelegate: UIAdaptivePresentationControllerDelegate?

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            updateGesture()
        }

        func updateGesture() {
            guard blocked else { restoreGesture(); return }
            var host = parent
            while let controller = host, controller.presentingViewController == nil {
                host = controller.parent
            }
            guard let current = host?.presentationController, current.delegate !== self else { return }
            restoreGesture()
            guardedPresentation = current
            previousDelegate = current.delegate
            current.delegate = self
        }

        func restoreGesture() {
            if let guardedPresentation, guardedPresentation.delegate === self {
                guardedPresentation.delegate = previousDelegate
            }
            guardedPresentation = nil
            previousDelegate = nil
        }

        func presentationControllerShouldDismiss(_ presentationController: UIPresentationController) -> Bool {
            !blocked
        }

        func presentationControllerDidAttemptToDismiss(_ presentationController: UIPresentationController) {
            if blocked { onAttempt() }
        }
    }
}
