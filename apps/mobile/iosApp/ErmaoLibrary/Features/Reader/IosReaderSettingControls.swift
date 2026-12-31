import SwiftUI

typealias ReaderSettingMetrics = GeneratedDesignTokens.ReaderControls

/// Keep keyboard focus visible independently of the selected value and its checkmark.
struct ReaderOptionFocus: ViewModifier {
    let palette: ReaderPalette
    @FocusState private var focused: Bool

    func body(content: Content) -> some View {
        content
            .focused($focused)
            .focusEffectDisabled()
            .background(focused ? palette.foreground.opacity(0.12) : .clear,
                        in: RoundedRectangle(cornerRadius: .space1))
    }
}

/// The visual sizes of accessory controls are independent of the row's touch target.
struct ReaderSettingList<Content: View>: View {
    let palette: ReaderPalette
    @ViewBuilder let content: Content

    var body: some View {
        List {
            content
                .listRowInsets(EdgeInsets(top: 0, leading: .space1Half, bottom: 0, trailing: .space1Half))
                .listRowBackground(palette.surface)
                .listRowSeparatorTint(palette.divider)
        }
        .environment(\.defaultMinListRowHeight, CGFloat(ReaderSettingMetrics.settingRowHeight))
        .listStyle(.insetGrouped)
        .listSectionSpacing(.custom(.space1Half))
        .contentMargins(.horizontal, .space2, for: .scrollContent)
        .contentMargins(.vertical, .space1Half, for: .scrollContent)
        .scrollContentBackground(.hidden)
        .background(palette.background)
        .foregroundStyle(palette.foreground, palette.secondary)
        .tint(palette.accent)
    }
}

struct ReaderSettingLabel: View {
    let title: Text
    let symbol: String
    let palette: ReaderPalette
    @ScaledMetric(relativeTo: .subheadline) private var fontSize = CGFloat(ReaderSettingMetrics.settingLabelSize)

    var body: some View {
        HStack(spacing: .space1Half) {
            ReaderSettingIcon(symbol: symbol, tint: palette.secondary)
            title.font(.system(size: fontSize)).lineLimit(nil)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

struct ReaderSettingLine<Accessory: View>: View {
    let title: Text
    let symbol: String
    let palette: ReaderPalette
    var stacksControls = false
    @ViewBuilder let accessory: Accessory
    @Environment(\.dynamicTypeSize) private var dynamicType
    @ScaledMetric(relativeTo: .subheadline) private var valueSize = CGFloat(ReaderSettingMetrics.settingValueSize)

    var body: some View {
        let stacked = stacksControls && dynamicType.isAccessibilitySize
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: .spaceHalf))
            : AnyLayout(HStackLayout(spacing: .space1))
        layout {
            ReaderSettingLabel(title: title, symbol: symbol, palette: palette)
                .layoutPriority(1)
            if !stacked { Spacer(minLength: 0) }
            accessory.font(.system(size: valueSize)).layoutPriority(stacksControls ? 1 : 0)
        }
        .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight), alignment: .leading)
        .padding(.vertical, stacked ? .space1 : 0)
        .contentShape(Rectangle())
    }
}

struct ReaderSettingLink: View {
    let title: Text
    let symbol: String
    let palette: ReaderPalette
    var value: Text?
    let open: () -> Void

    var body: some View {
        Button(action: open) {
            ReaderSettingLine(title: title, symbol: symbol, palette: palette, stacksControls: value != nil) {
                HStack(spacing: .spaceHalf) {
                    if let value {
                        value.foregroundStyle(palette.secondary)
                            .multilineTextAlignment(.trailing)
                            .lineLimit(2).fixedSize(horizontal: false, vertical: true)
                    }
                    Image(systemName: "chevron.forward")
                        .font(.system(size: CGFloat(ReaderSettingMetrics.settingChevronSize), weight: .medium))
                        .foregroundStyle(palette.secondary.opacity(0.65))
                        .accessibilityHidden(true)
                }
            }
        }
        .buttonStyle(.plain)
        .modifier(ReaderOptionFocus(palette: palette))
        .accessibilityLabel(title)
        .accessibilityValue(value ?? Text(verbatim: ""))
    }
}

struct ReaderSettingOptionButton: View {
    let title: Text
    let symbol: String
    let palette: ReaderPalette
    let selected: Bool
    let choose: () -> Void

    var body: some View {
        Button(action: choose) {
            ReaderSettingLine(title: title, symbol: symbol, palette: palette) {
                Image(systemName: "checkmark")
                    .font(.system(size: CGFloat(ReaderSettingMetrics.settingCheckSize), weight: .semibold))
                    .foregroundStyle(palette.accent)
                    .opacity(selected ? 1 : 0)
                    .accessibilityHidden(true)
            }
        }
        .buttonStyle(.plain)
        .modifier(ReaderOptionFocus(palette: palette))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct ReaderSettingAmount: View {
    let title: Text
    let symbol: String
    let palette: ReaderPalette
    let value: String
    let identifier: String
    let canDecrease: Bool
    let canIncrease: Bool
    let adjust: (Int) -> Void

    var body: some View {
        ReaderSettingLine(title: title, symbol: symbol, palette: palette, stacksControls: true) {
            HStack(spacing: 0) {
                step(-1).disabled(!canDecrease)
                Text(verbatim: value).monospacedDigit().fixedSize()
                    .accessibilityIdentifier(identifier)
                step(1).disabled(!canIncrease)
            }
        }
    }

    private func step(_ direction: Int) -> some View {
        Button { adjust(direction) } label: {
            Image(systemName: direction < 0 ? "minus" : "plus")
                .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .modifier(ReaderOptionFocus(palette: palette))
        .accessibilityLabel(Text(direction < 0 ? "reader.auto.less" : "reader.auto.more") + Text(" ") + title)
        .accessibilityValue(Text(verbatim: value))
        .accessibilityIdentifier(identifier + (direction < 0 ? ".less" : ".more"))
    }
}

struct ReaderSettingChoice: Identifiable {
    let id: String
    let title: Text
}

/// A single-choice list stays available when a segmented control wouldn't fit in one line.
struct ReaderSettingPicker: View {
    let title: LocalizedStringKey
    let symbol: String
    let palette: ReaderPalette
    let parent: LocalizedStringKey
    let selected: String
    let options: [ReaderSettingChoice]
    let compact: Bool
    let choose: (String) -> Void
    @State private var showing = false

    var body: some View {
        Group {
            if compact && (2 ... 3).contains(options.count) {
                ViewThatFits(in: .horizontal) {
                    ReaderSettingLine(title: Text(title), symbol: symbol, palette: palette) {
                        PanelSegments(palette: palette) {
                            ForEach(options) { option in
                                PanelSegment(selected: selected == option.id, palette: palette, choose: {
                                    choose(option.id)
                                }) { option.title.fixedSize() }
                                .modifier(ReaderOptionFocus(palette: palette))
                            }
                        }
                        .frame(minWidth: 156)
                        .fixedSize(horizontal: true, vertical: false)
                    }
                    .accessibilityElement(children: .contain)
                    link
                }
            } else {
                link
            }
        }
        .sheet(isPresented: $showing) {
            ReaderSettingList(palette: palette) {
                ForEach(options) { option in
                    ReaderSettingOptionButton(title: option.title, symbol: symbol, palette: palette,
                                              selected: option.id == selected) {
                        choose(option.id)
                        showing = false
                    }
                }
            }
            .readerActionSheet(title, parent: parent, palette: palette)
            .presentationDetents([.medium, .large])
        }
    }

    private var link: some View {
        ReaderSettingLink(title: Text(title), symbol: symbol, palette: palette,
                          value: options.first { $0.id == selected }?.title) { showing = true }
    }
}

struct ReaderSettingIcon: View {
    let symbol: String
    let tint: Color

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: CGFloat(ReaderSettingMetrics.settingIconSize)))
            .frame(width: CGFloat(ReaderSettingMetrics.settingIconSize))
            .foregroundStyle(tint)
            .accessibilityHidden(true)
    }
}

/// Groups a small number of controls inside an existing scroll view.
struct ReaderPanelGroup<Content: View>: View {
    let palette: ReaderPalette
    @ViewBuilder let content: Content

    var body: some View {
        VStack(spacing: 0) { content }
            .padding(.horizontal, .space1Half)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: .space1Half))
    }
}

struct ReaderPanelToolLabel: View {
    let title: LocalizedStringKey
    let symbol: String
    @ScaledMetric(relativeTo: .subheadline) private var fontSize = CGFloat(ReaderSettingMetrics.settingValueSize)

    var body: some View {
        HStack(spacing: .spaceHalf) {
            Image(systemName: symbol).accessibilityHidden(true)
            Text(title).fixedSize(horizontal: false, vertical: true)
        }
        .font(.system(size: fontSize))
        .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
        .contentShape(Rectangle())
    }
}

/// The field shares focus with its owner so navigation and search keep their own submit behavior.
struct ReaderPanelSearch: View {
    let hint: LocalizedStringKey
    let palette: ReaderPalette
    @Binding var query: String
    let focus: FocusState<Bool>.Binding
    let identifier: String
    let submit: () -> Void
    @ScaledMetric(relativeTo: .subheadline) private var fontSize = CGFloat(ReaderSettingMetrics.settingLabelSize)

    var body: some View {
        HStack(spacing: .space1) {
            ReaderSettingIcon(symbol: "magnifyingglass", tint: palette.secondary)
            TextField(hint, text: $query)
                .font(.system(size: fontSize))
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .focused(focus).submitLabel(.search).onSubmit(submit)
                .frame(minHeight: .iosMinimumTouchTarget)
                .accessibilityIdentifier(identifier)
            if !query.isEmpty {
                Button { query = ""; focus.wrappedValue = true } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: CGFloat(ReaderSettingMetrics.settingCheckSize)))
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain).foregroundStyle(palette.secondary)
                .accessibilityLabel(Text("reader.notes.clear"))
                .accessibilityIdentifier(identifier + ".clear")
            }
        }
        .padding(.leading, .space1Half)
        .padding(.trailing, query.isEmpty ? .space1Half : 0)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: .space1Half))
        .overlay(RoundedRectangle(cornerRadius: .space1Half).stroke(palette.divider).allowsHitTesting(false))
    }
}
