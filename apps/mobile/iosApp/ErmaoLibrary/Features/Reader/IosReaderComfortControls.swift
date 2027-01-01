import SwiftUI
import UIKit
@preconcurrency import ErmaoShared

@MainActor private let comfortOptions = ReaderPreferenceFields.shared

struct IosReaderComfortRow: View {
    static let settings = ["brightness", "inputBindings", "autoRead"]
    @ObservedObject var owner: IosReaderComfort
    @ObservedObject var editor: IosReaderPreferenceEditor
    let id: String
    let title: Text
    let palette: ReaderPalette
    @State private var showingBindings = false

    var body: some View {
        switch id {
        case "inputBindings":
            ReaderSettingLink(title: title, symbol: "hand.tap", palette: palette) {
                showingBindings = true
            }
            .sheet(isPresented: $showingBindings) {
                ReaderInputForm(editor: editor, palette: palette, format: owner.host?.controlMorphology ?? .reflowable,
                                scrolling: (owner.host as? IosComicReaderSession)?.scrolling)
            }
        case "brightness":
            ReaderSettingLine(title: title, symbol: "sun.max", palette: palette, stacksControls: true) {
                Slider(value: Binding(get: { owner.currentBrightness }, set: { owner.light($0) }), in: 0.01 ... 1) {
                    title
                }
                .labelsHidden()
                .controlSize(.small)
                .frame(maxWidth: 176, minHeight: .iosMinimumTouchTarget)
                .accessibilityLabel(title)
            }
        case "autoRead":
            ReaderAutoLink(owner: owner, title: title, palette: palette)
        default: EmptyView()
        }
    }
}

struct IosReaderBrightnessOptions: View {
    @ObservedObject var owner: IosReaderComfort
    @ObservedObject var editor: IosReaderPreferenceEditor
    let palette: ReaderPalette

    var body: some View {
        Section {
            ReaderSettingOptionButton(title: Text("reader.comfort.system"), symbol: "sun.max", palette: palette,
                                      selected: owner.brightness == nil) { owner.light(nil) }
                .accessibilityIdentifier("reader.setting.systemBrightness")
            Toggle(isOn: editor.binding(\.comfort.edgeLight)) {
                ReaderSettingLabel(title: Text("reader.comfort.edge"), symbol: "hand.draw", palette: palette)
            }
            .toggleStyle(PanelToggleStyle(palette: palette))
            .modifier(ReaderOptionFocus(palette: palette))
            .accessibilityIdentifier("reader.setting.edgeLight")
        } footer: {
            Text("reader.comfort.light_hint").font(.footnote).foregroundStyle(palette.secondary)
        }
    }
}

private struct ReaderInputForm: View {
    @ObservedObject var editor: IosReaderPreferenceEditor
    let palette: ReaderPalette
    let format: ErmaoShared.ReaderMorphology
    let scrolling: Bool?
    private enum Scope { case book, local, common }
    @State private var area = Scope.local
    private var common: Bool { area == .common }
    private var book: Bool { area == .book && tab == .zones }
    private var bindings: ReaderBindings { editor.draft.bindings(for: format, scrolling: scrolling) }
    private var profile: ReaderBindingProfile { bindings.profile(common: common) }
    private var keys: [String: String] { bindings.keys(common: common) }
    private var defaults: [String: String] { bindings.defaultKeys(enabled: editor.draft.keyboardPageTurn) }
    private var rightToLeft: Bool { bindings.rtl }
    private enum Tab: CaseIterable { case zones, keyboard, mouse }
    @State private var tab = Tab.zones
    @State private var zone = 4
    @State private var shortcut = ""
    @State private var mouseKey: String?
    @State private var recording = false
    @FocusState private var captureFocus: Bool
    @Environment(\.locale) private var locale
    private let columns = Array(repeating: GridItem(.flexible(), spacing: 6), count: 3)
    @ScaledMetric(relativeTo: .subheadline) private var valueSize = CGFloat(ReaderSettingMetrics.settingValueSize)

    private var key: String {
        tab == .keyboard ? shortcut : (mouseKey ?? comfortOptions.mouse.first?.value ?? "")
    }

    private var selected: String? {
        tab == .zones ? zones[zone] : keys[key]
    }

    private var shortcuts: [String] {
        let mouse = Set(comfortOptions.mouse.map(\.value))
        var keys = Set(self.keys.keys).union(defaults.keys).subtracting(mouse)
        if !shortcut.isEmpty { keys.insert(shortcut) }
        return keys.sorted()
    }

    private var zones: [String] { book ? bindings.guidedGrid() : bindings.grid(common: common) }

    private var localLabel: LocalizedStringKey {
        switch format {
        case .comic: "reader.input.comic"
        case .pdf: "reader.input.pdf"
        default: "reader.input.text"
        }
    }

    private func chooseScope(_ next: Scope) {
        recording = false
        captureFocus = false
        shortcut = ""
        area = next
    }

    @ViewBuilder private var scope: some View {
        if tab == .keyboard {
            Toggle("reader.input.defaults", isOn: editor.binding(\.keyboardPageTurn))
                .toggleStyle(PanelToggleStyle(palette: palette))
            Text("reader.input.defaults_hint").font(.footnote).foregroundStyle(palette.secondary)
        }
        PanelSegments(palette: palette) {
            if format == .comic, tab == .zones {
                PanelSegment(selected: book, palette: palette, choose: { chooseScope(.book) }) { Text("reader.input.book") }
            }
            PanelSegment(selected: area == .local, palette: palette, choose: { chooseScope(.local) }) { Text(localLabel) }
            PanelSegment(selected: common, palette: palette, choose: { chooseScope(.common) }) { Text("reader.input.all") }
        }
        if common { Text("reader.input.scope_hint").font(.footnote).foregroundStyle(palette.secondary) }
    }

    private var presetPicker: some View {
        var options = comfortOptions.presets.map { ReaderSettingChoice(id: $0.value, title: Text(LocalizedStringKey($0.key))) }
        let layout = editor.draft.comicTapLayout
        let value = book ? (layout == "edges" ? "standard" : layout) : profile.preset
        if book {
            options = options.filter { ["standard", "left", "right", "grid"].contains($0.id) }
        } else {
            if !common { options.insert(ReaderSettingChoice(id: "", title: Text("reader.input.inherit")), at: 0) }
            if value == "reversed" {
                options.insert(ReaderSettingChoice(id: "reversed", title: Text("reader.input.reversed")), at: 0)
            }
        }
        return ReaderSettingPicker(title: book ? "reader.input.book_layout" : "reader.input.preset",
                                   symbol: "square.grid.3x3", palette: palette,
                                   parent: "reader.comfort.bindings", selected: value, options: options,
                                   compact: false) { choice in
            if book { editor.change { $0.comicTapLayout = choice == "standard" ? "edges" : choice } }
            else { apply(profile.withPreset(value: choice)) }
        }
    }

    private var zoneTools: some View {
        HStack {
            Button { apply(bindings.swap(common: common)) } label: {
                ReaderPanelToolLabel(title: "reader.input.swap", symbol: "arrow.left.arrow.right")
            }
            Spacer(minLength: .space1)
            Button { apply(profile.restoreZones()) } label: {
                ReaderPanelToolLabel(title: "reader.comfort.preset", symbol: "arrow.counterclockwise")
            }.disabled(profile.zones.isEmpty).opacity(profile.zones.isEmpty ? 0.5 : 1)
        }.foregroundStyle(palette.accent).frame(minHeight: .iosMinimumTouchTarget)
    }

    private func action(_ key: String) -> Text {
        guard let item = (comfortOptions.actions + comfortOptions.keyNavigation).first(where: { $0.value == key }) else { return Text("reader.comfort.default") }
        return Text(LocalizedStringKey(item.key))
    }

    private func icon(_ value: String) -> String {
        let rtl = rightToLeft
        switch value {
        case "previous": return rtl ? "arrow.right" : "arrow.left"
        case "next": return rtl ? "arrow.left" : "arrow.right"
        case "menu": return "line.3.horizontal"
        case "contents": return "list.bullet"
        case "search": return "magnifyingglass"
        case "bookmark": return "bookmark"
        case "notes": return "note.text"
        case "appearance": return "paintpalette"
        case "settings": return "gearshape"
        case "auto": return "timer"
        default: return "minus"
        }
    }

    private func apply(_ next: ReaderBindingProfile) {
        editor.updateBindings(next, format: format, common: common)
    }

    private func assign(_ action: String?) {
        if tab == .zones {
            apply(profile.withZone(index: Int32(zone), action: action ?? ""))
        } else {
            if profile.keys[key] != action { apply(profile.withKey(key: key, action: action ?? "")) }
            if tab == .keyboard && action == nil { shortcut = "" }
        }
    }

    private func choice(_ active: Bool, symbol: String, title: Text, zone: Bool = false,
                        perform: @escaping () -> Void) -> some View {
        let shape = RoundedRectangle(cornerRadius: .space1Half)
        return Button(action: perform) {
            VStack(spacing: .spaceHalf) {
                ReaderSettingIcon(symbol: symbol, tint: active ? palette.accent : palette.secondary)
                title.font(.system(size: valueSize))
                    .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            }
            .foregroundStyle(active ? palette.accent : palette.foreground)
            .padding(.spaceHalf)
            .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight) + (zone ? .space1Half : 0))
            .background(active ? palette.accent.opacity(0.10) : palette.surface, in: shape)
            .overlay { if active { shape.strokeBorder(palette.accent, lineWidth: 1) } }
            .contentShape(shape)
        }
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    private func inputTabs(stacked: Bool) -> some View {
        PanelSegments(palette: palette) {
            segment(.zones, title: "reader.comfort.zones", icon: "square.grid.3x3", stacked: stacked)
            segment(.keyboard, title: "reader.comfort.keyboard", icon: "keyboard", stacked: stacked)
            segment(.mouse, title: "reader.comfort.mouse", icon: "computermouse", stacked: stacked)
        }
    }

    private func segment(_ item: Tab, title: LocalizedStringKey, icon: String, stacked: Bool) -> some View {
        let layout = stacked ? AnyLayout(VStackLayout(spacing: .spaceHalf)) : AnyLayout(HStackLayout(spacing: .spaceHalf))
        return PanelSegment(selected: item == tab, palette: palette, choose: {
            recording = false
            captureFocus = false
            if book { area = .local }
            tab = item
        }) {
            layout {
                Image(systemName: icon).accessibilityHidden(true)
                Text(title).fixedSize(horizontal: !stacked, vertical: true)
            }
        }
    }

    private var zoneGrid: some View {
        let values = zones
        return LazyVGrid(columns: columns, spacing: 6) {
            ForEach(0 ..< 9, id: \.self) { n in
                let title = String(format: String(localized: "reader.comfort.row"), locale: locale, n / 3 + 1, n % 3 + 1)
                choice(!book && zone == n, symbol: icon(values[n]), title: action(values[n]), zone: true) { zone = n }
                    .disabled(book)
                    .accessibilityLabel(Text(verbatim: title) + Text(" ") + action(values[n]))
                    .accessibilityIdentifier("reader.bindings.zone.\(n)")
            }
        }
    }

    private func inputRow(_ input: String, title: Text) -> some View {
        let active = key == input
        return Button {
            if tab == .keyboard { shortcut = input } else { mouseKey = input }
        } label: {
            ReaderSettingLine(title: title, symbol: tab == .keyboard ? "keyboard" : "computermouse",
                              palette: palette, stacksControls: true) {
                HStack(spacing: .space1) {
                    Group {
                        if let value = keys[input] { action(value) }
                        else if let value = defaults[input] {
                            action(value) + Text(verbatim: " · ") + Text("reader.input.default")
                        }
                        else { Text(tab == .keyboard ? "reader.comfort.assign" : "reader.comfort.default") }
                    }
                    .foregroundStyle(active ? palette.accent : palette.secondary)
                    .multilineTextAlignment(.trailing)
                    Image(systemName: "checkmark")
                        .font(.system(size: CGFloat(ReaderSettingMetrics.settingCheckSize), weight: .medium))
                        .foregroundStyle(palette.accent).opacity(active ? 1 : 0).accessibilityHidden(true)
                }
            }
        }
        .foregroundStyle(active ? palette.accent : palette.foreground)
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    private var keyboard: some View {
        ReaderPanelGroup(palette: palette) {
            Button {
                recording.toggle()
                captureFocus = recording
            } label: {
                ReaderSettingLabel(title: Text(recording ? "reader.comfort.cancel" : "reader.comfort.add"),
                                   symbol: recording ? "xmark" : "plus", palette: palette)
                    .foregroundStyle(palette.accent)
                    .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight), alignment: .leading)
                    .contentShape(Rectangle())
            }
            .focusable()
            .focused($captureFocus)
            .onKeyPress(phases: .down) { event in
                guard recording else { return .ignored }
                if event.key != .escape {
                    let input = ReaderComfortPolicy.shared.key(
                        name: name(event.key), ctrl: event.modifiers.contains(.control),
                        alt: event.modifiers.contains(.option), shift: event.modifiers.contains(.shift),
                        meta: event.modifiers.contains(.command)
                    )
                    guard !input.isEmpty else { return .handled }
                    shortcut = input
                }
                recording = false
                captureFocus = false
                return .handled
            }
            if recording || shortcuts.isEmpty {
                Divider().overlay(palette.divider)
                ReaderEmptyState(title: recording ? "reader.comfort.press" : "reader.comfort.key_hint", systemImage: "keyboard")
            } else {
                ForEach(shortcuts, id: \.self) { input in
                    Divider().overlay(palette.divider)
                    inputRow(input, title: Text(verbatim: input.uppercased(with: locale)))
                }
            }
        }
    }

    private var mouse: some View {
        ReaderPanelGroup(palette: palette) {
            ForEach(comfortOptions.mouse, id: \.value) { item in
                if item.value != comfortOptions.mouse.first?.value { Divider().overlay(palette.divider) }
                inputRow(item.value, title: Text(LocalizedStringKey(item.key)))
            }
        }
    }

    private var actions: some View {
        VStack(spacing: .spaceHalf) {
            HStack {
                Text("reader.comfort.choose").font(.subheadline.weight(.medium))
                Spacer(minLength: .space1)
                if tab == .zones {
                    let canRestore = profile.zones.indices.contains(zone) && !profile.zones[zone].isEmpty
                    Button { assign(nil) } label: {
                        ReaderPanelToolLabel(title: "reader.input.restore_cell", symbol: "arrow.counterclockwise")
                            .foregroundStyle(palette.accent)
                    }
                    .disabled(!canRestore)
                    .opacity(canRestore ? 1 : 0.5)
                }
            }.frame(minHeight: .iosMinimumTouchTarget)
            if tab != .zones, profile.keys[key] != nil {
                Group {
                    if let fallback = bindings.fallbackKey(name: key, common: common, enabled: editor.draft.keyboardPageTurn),
                       let item = (comfortOptions.actions + comfortOptions.keyNavigation).first(where: { $0.value == fallback }) {
                        Text(verbatim: String(format: String(localized: "reader.input.key_restore"), locale: locale,
                                              NSLocalizedString(item.key, comment: "")))
                    } else {
                        Text(tab == .keyboard ? "reader.input.key_clear" : "reader.input.mouse_clear")
                    }
                }.font(.footnote).foregroundStyle(palette.secondary)
            }
            LazyVGrid(columns: columns, spacing: 6) {
                ForEach(comfortOptions.actions.filter { common || format != .comic || $0.value != "search" }, id: \.value) { item in
                    choice(selected == item.value, symbol: icon(item.value), title: Text(LocalizedStringKey(item.key))) {
                        assign(item.value)
                    }
                    .accessibilityIdentifier("reader.bindings.action." + item.value)
                }
                if tab == .mouse {
                    choice(profile.keys[key] == nil, symbol: "arrow.counterclockwise", title: Text(common ? "reader.comfort.default" : "reader.input.inherit")) { assign(nil) }
                } else if tab == .keyboard {
                    choice(false, symbol: profile.keys[key] == nil ? "xmark" : "trash",
                           title: Text(profile.keys[key] == nil ? "reader.comfort.cancel" : "reader.comfort.remove")) { assign(nil) }
                }
            }
        }
    }

    var body: some View {
        VStack(spacing: 10) {
            ViewThatFits(in: .horizontal) {
                inputTabs(stacked: false)
                inputTabs(stacked: true)
            }
            ScrollView {
                VStack(spacing: 6) {
                    if editor.applyFailed { Text("reader.preferences.apply.failed") }
                    scope
                    switch tab {
                    case .zones:
                        presetPicker
                        if book {
                            Text("reader.input.book_hint").font(.footnote).foregroundStyle(palette.secondary)
                            Text("reader.input.guided_preview").font(.subheadline.weight(.medium))
                            Text("reader.input.guided").font(.footnote).foregroundStyle(palette.secondary)
                        } else {
                            if !profile.zones.isEmpty {
                                Text("reader.input.custom_hint").font(.footnote).foregroundStyle(palette.secondary)
                            }
                            zoneTools
                        }
                        zoneGrid
                    case .keyboard: keyboard
                    case .mouse: mouse
                    }
                    if !book && !recording && (tab == .zones || !key.isEmpty) { actions }
                }.padding(.bottom, 16)
            }
            .id(tab)
            .scrollBounceBehavior(.basedOnSize)
        }
        .font(.subheadline)
        .buttonStyle(.plain)
        .padding(.horizontal, .space2)
        .padding(.top, .space1Half)
        .background(palette.background.ignoresSafeArea())
        .foregroundStyle(palette.foreground)
        .readerActionSheet("reader.comfort.bindings", parent: "reader.catalog.section.turning", palette: palette, closeLabel: "reader.bindings.close")
        .presentationDetents([.height(640), .large])
    }

    private func name(_ key: KeyEquivalent) -> String {
        switch key {
        case .leftArrow: "ArrowLeft"
        case .rightArrow: "ArrowRight"
        case .downArrow: "ArrowDown"
        case .upArrow: "ArrowUp"
        case .pageDown: "PageDown"
        case .pageUp: "PageUp"
        case .home: "Home"
        case .end: "End"
        case .space: "Space"
        case .return: "Enter"
        case .delete: "Backspace"
        case .tab: "Tab"
        default: String(key.character)
        }
    }
}

@MainActor
protocol ReaderAutoOwner: ObservableObject {
    var auto: IosReaderComfort.Auto { get }
    var autoPanel: Bool { get set }
    var speaking: Bool { get }
    var scrolling: Bool { get }
    var speed: Double { get }
    var speedRange: ClosedRange<Double> { get }
    var seconds: Double { get }
    var remaining: TimeInterval { get }
    func configureAuto(scroll: Bool, interval: Double, rate: Double) async -> Bool
    func start()
    func pause()
    func stop()
}

extension ReaderAutoOwner {
    var verticalText: Bool { (self as? IosReaderComfort)?.reader?.preferences.writingMode == .vertical }

    /// Timed and scrolling page readers share the clock. Wait for a rendered
    /// page before advancing and exclude time spent waiting from the interval.
    func runPageTimer(
        clock: ComicTurnClock, readyPage: () -> Int?, advance: (CGFloat?) async -> Bool
    ) async {
        var last = CACurrentMediaTime()
        while auto == .running, !Task.isCancelled {
            do { try await Task.sleep(nanoseconds: scrolling ? 16_666_667 : 50_000_000) }
            catch { return }
            guard auto == .running, !Task.isCancelled else { return }
            let now = CACurrentMediaTime()
            defer { last = now }
            guard let index = readyPage() else { clock.pause(); continue }
            let distance: CGFloat?
            if scrolling {
                distance = CGFloat(now - last) * CGFloat(speed)
            } else {
                guard clock.begin(index: Int32(index), seconds: Int32(seconds)) == 0 else { continue }
                clock.reset()
                distance = nil
            }
            let moved = await advance(distance)
            guard !Task.isCancelled, auto == .running else { return }
            if !moved { stop(); return }
        }
    }
}

extension IosReaderComfort: ReaderAutoOwner {
    var speedRange: ClosedRange<Double> { 1 ... 150 }
}

struct ReaderAutoLink<Owner: ReaderAutoOwner>: View {
    @ObservedObject var owner: Owner
    let title: Text
    let palette: ReaderPalette
    @State private var showingAuto = false

    var body: some View {
        ReaderSettingLink(title: title, symbol: "timer", palette: palette,
                          value: Text(owner.scrolling ? "reader.comfort.continuous" : owner.verticalText ? "reader.auto.screen" : "reader.comfort.timed")) {
            showingAuto = true
        }
        .sheet(isPresented: $showingAuto) {
            ReaderAutoForm(owner: owner, palette: palette, fromSettings: true)
        }
    }
}

struct ReaderAutoForm<Owner: ReaderAutoOwner>: View {
    @Environment(\.locale) private var locale
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var owner: Owner
    let palette: ReaderPalette
    @State private var scrolling: Bool
    @State private var interval: Double
    @State private var rate: Double
    @State private var applying = false
    @State private var failed = false

    let fromSettings: Bool

    init(owner: Owner, palette: ReaderPalette, fromSettings: Bool = false) {
        self.fromSettings = fromSettings
        self.owner = owner
        self.palette = palette
        _scrolling = State(initialValue: owner.scrolling)
        _interval = State(initialValue: owner.seconds)
        _rate = State(initialValue: owner.speed)
    }

    private var vertical: Bool { owner.verticalText }
    private var amount: Double { scrolling ? rate : interval }
    private var amountLabel: String {
        let unit = scrolling ? String(localized: "reader.auto.pixels") : vertical ? String(localized: "reader.auto.per_screen") : String(localized: "reader.auto.unit")
        return Int(amount).formatted(.number.locale(locale)) + " " + unit
    }

    var body: some View {
        ScrollView {
            VStack(spacing: .space1Half) {
                PanelSegments(palette: palette) {
                    PanelTab(title: vertical ? "reader.auto.screen" : "reader.auto.page", symbol: "book", selected: !scrolling,
                                   palette: palette) { scrolling = false }
                        .accessibilityIdentifier("reader.auto.page")
                    PanelTab(title: "reader.auto.scroll", symbol: "arrow.down.to.line", selected: scrolling,
                                   palette: palette) { scrolling = true }
                        .accessibilityIdentifier("reader.auto.scroll")
                }
                ReaderPanelGroup(palette: palette) {
                    ReaderSettingAmount(title: Text(scrolling ? "reader.comfort.speed" : "reader.comfort.interval"),
                                        symbol: scrolling ? "speedometer" : "timer", palette: palette,
                                        value: amountLabel, identifier: "reader.auto.amount",
                                        canDecrease: amount > (scrolling ? owner.speedRange.lowerBound : 1),
                                        canIncrease: amount < (scrolling ? owner.speedRange.upperBound : 120)) { delta in
                        if scrolling { rate += Double(delta) } else { interval += Double(delta) }
                    }
                    Divider().overlay(palette.divider)
                    if scrolling {
                        Slider(value: Binding(get: { rate }, set: { rate = $0.rounded() }), in: owner.speedRange) {
                            Text("reader.comfort.speed")
                        }
                            .labelsHidden()
                            .controlSize(.small)
                            .accessibilityValue(Text(verbatim: amountLabel))
                            .accessibilityAdjustableAction { direction in
                                let next = rate + (direction == .increment ? 1 : -1)
                                if owner.speedRange.contains(next) { rate = next }
                            }
                            .frame(minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight))
                    } else {
                        PanelSegments(palette: palette) {
                            ForEach([5, 10, 15, 20, 30], id: \.self) { value in
                                PanelSegment(selected: interval == Double(value), palette: palette,
                                                     choose: { interval = Double(value) }) {
                                    Text(verbatim: String(format: String(localized: "reader.auto.preset"), locale: locale, value))
                                }
                            }
                        }.frame(minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight))
                    }
                }
                ReaderActionRow(palette: palette, prominent: true) {
                    Button { applying = true } label: {
                        Label {
                            if owner.auto == .off { Text(scrolling ? "reader.auto.flow" : "reader.auto.start") }
                            else { Text("reader.auto.continue") }
                        } icon: { Image(systemName: "play") }
                    }
                    .disabled(owner.speaking || applying)
                    .accessibilityIdentifier("reader.auto.start")
                }
                Text("reader.auto.layout").foregroundStyle(palette.secondary).font(.footnote)
                if (owner as? IosPdfReaderSession)?.speech?.state == .paused {
                    Text("reader.auto.paused_pdf").foregroundStyle(palette.secondary).font(.footnote)
                }
                Group {
                    if failed { Text("reader.preferences.apply.failed") }
                    else if owner.speaking { Text("reader.comfort.speech_hint") }
                    else { Text(owner.auto == .off ? "reader.auto.hint" : "reader.auto.paused") }
                }
                .foregroundStyle(failed ? Color.red : palette.secondary)
                .font(.footnote).multilineTextAlignment(.center)
            }
            .padding(.horizontal, .space2)
            .padding(.vertical, .space1Half)
        }
        .scrollBounceBehavior(.basedOnSize)
        .background(palette.background.ignoresSafeArea())
        .foregroundStyle(palette.foreground)
        .tint(palette.accent)
        .readerActionSheet("reader.comfort.auto", parent: fromSettings ? "reader.settings" : nil,
                           palette: palette, closeLabel: "reader.auto.close")
        .presentationDetents([.height(360), .large])
        .task(id: applying) {
            guard applying else { return }
            if await owner.configureAuto(scroll: scrolling, interval: interval, rate: rate) {
                dismiss()
            } else {
                applying = false
                failed = true
            }
        }
    }
}

struct IosReaderAutoBar<Owner: ReaderAutoOwner>: View {
    @ObservedObject var owner: Owner
    let palette: ReaderPalette

    var body: some View {
        let running = owner.auto == .running
        VStack(spacing: 2) {
            if !owner.scrolling {
                TimelineView(.animation(minimumInterval: 0.1, paused: !running)) { _ in
                    ProgressView(value: max(0, 1 - owner.remaining / owner.seconds))
                        .tint(palette.accent).progressViewStyle(.linear).accessibilityHidden(true)
                }
            }
            HStack(spacing: 0) {
                action(running ? "reader.auto.pause" : "reader.auto.resume", icon: running ? "pause.fill" : "play.fill") {
                    if running { owner.pause() } else { owner.start() }
                }.accessibilityLabel(Text(running ? "reader.comfort.pause" : "reader.comfort.resume"))
                action("reader.auto.adjust", icon: "slider.horizontal.3") {
                    owner.pause()
                    owner.autoPanel = true
                }
                action("reader.auto.end", icon: "stop.fill") {
                    owner.stop()
                }.accessibilityLabel(Text("reader.comfort.stop"))
            }
            .buttonStyle(.plain)
            .font(.subheadline.weight(.medium))
            .foregroundStyle(palette.accent)
        }
    }

    private func action(_ label: LocalizedStringKey, icon: String, perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            HStack(spacing: 6) {
                Image(systemName: icon).frame(width: 18, height: 18)
                Text(label)
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(Rectangle())
        }
    }
}

struct IosReaderComfortOverlay: View {
    @ObservedObject var owner: IosReaderComfort
    @ObservedObject var session: IosReflowableReaderSession
    let palette: ReaderPalette

    var body: some View {
        let zones = session.inputBindings.grid(common: false)
        ZStack(alignment: .bottomTrailing) {
            Color.clear.frame(width: 0, height: 0).allowsHitTesting(false)
            if !session.controlsVisible && session.activeControlPanel == nil {
                if !zones.contains("menu") {
                    Button(action: session.showControls) {
                        Image(systemName: "ellipsis").frame(width: 44, height: 44).background(palette.surface, in: Circle())
                    }
                    .accessibilityLabel(Text("reader.comfort.menu"))
                    .padding(.trailing, 12).padding(.bottom, 36)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                }
            }
        }
        .foregroundStyle(palette.foreground)
        .sheet(isPresented: $owner.autoPanel) {
            ReaderAutoForm(owner: owner, palette: palette)
        }
        .fullScreenCover(item: $owner.illustration) { item in ReaderImageView(item: item) }
    }
}

private struct ReaderImageView: View {
    @Environment(\.dismiss) private var dismiss
    let item: IosReaderIllustration
    @State private var share = false
    @State private var save = false
    @State private var notice: String?
    @State private var zoom: CGFloat = 1

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            ReaderMagnifier(image: item.image, zoom: $zoom)
            VStack {
                HStack {
                    Button { dismiss() } label: {
                        Image(systemName: "xmark").frame(width: 44, height: 44)
                    }.accessibilityLabel(Text("reader.comfort.close"))
                    Spacer()
                    Button { notice = nil; save = true } label: {
                        Image(systemName: "arrow.down.to.line").frame(width: 44, height: 44)
                    }.accessibilityLabel(Text("reader.comfort.save")).disabled(save)
                    Button { share = true } label: {
                        Image(systemName: "square.and.arrow.up").frame(width: 44, height: 44)
                    }.accessibilityLabel(Text("reader.comfort.share")).disabled(save)
                }.padding(.horizontal, 8).background(.black.opacity(0.65))
                Spacer()
                if let notice { Text(notice).font(.callout).padding(8).background(.black.opacity(0.7), in: Capsule()) }
                HStack(spacing: 8) {
                    Button { zoom = max(1, zoom / 1.5) } label: {
                        Image(systemName: "minus.magnifyingglass").frame(width: 44, height: 44)
                    }.accessibilityLabel(Text("reader.comfort.zoom_out"))
                    Button { zoom = 1 } label: {
                        Text(Double(zoom), format: .percent.precision(.fractionLength(0))).monospacedDigit()
                            .frame(minWidth: 56, minHeight: 44)
                    }.accessibilityLabel(Text("reader.comfort.reset_zoom"))
                    Button { zoom *= 1.5 } label: {
                        Image(systemName: "plus.magnifyingglass").frame(width: 44, height: 44)
                    }.accessibilityLabel(Text("reader.comfort.zoom_in"))
                }.background(.black.opacity(0.7), in: Capsule()).padding(.bottom)
            }
        }
        .foregroundStyle(.white).preferredColorScheme(.dark)
        .accessibilityAction(.escape) { dismiss() }
        .task(id: save) {
            guard save else { return }
            let message = await IosReaderImageExport(item.png).saveToPhotos()
            guard !Task.isCancelled else { return }
            notice = message
            save = false
        }
        .sheet(isPresented: $share) { ReaderActivityShare(image: IosReaderImageExport(item.png)) }
    }
}

private struct ReaderMagnifier: UIViewRepresentable {
    let image: UIImage
    @Binding var zoom: CGFloat

    func makeUIView(context: Context) -> ZoomView {
        let view = ZoomView(frame: .zero)
        view.image.image = image
        view.image.isAccessibilityElement = true
        view.image.accessibilityLabel = String(localized: "reader.comfort.image")
        return view
    }

    func updateUIView(_ view: ZoomView, context: Context) {
        view.changed = { zoom = $0 }
        if abs(view.zoomScale - zoom) > 0.001 && !view.isZooming {
            view.setZoomScale(zoom, animated: !UIAccessibility.isReduceMotionEnabled)
        }
    }

    final class ZoomView: UIScrollView, UIScrollViewDelegate {
        let image = UIImageView()
        private var viewport: CGSize = .zero
        var changed: ((CGFloat) -> Void)?

        override init(frame: CGRect) {
            super.init(frame: frame)
            delegate = self
            minimumZoomScale = 1
            maximumZoomScale = .greatestFiniteMagnitude
            showsVerticalScrollIndicator = false
            showsHorizontalScrollIndicator = false
            contentInsetAdjustmentBehavior = .never
            addSubview(image)
            let tap = UITapGestureRecognizer(target: self, action: #selector(toggle(_:)))
            tap.numberOfTapsRequired = 2
            addGestureRecognizer(tap)
        }

        required init?(coder: NSCoder) { nil }

        override func layoutSubviews() {
            super.layoutSubviews()
            guard bounds.size != viewport, bounds.width > 0, bounds.height > 0, let size = image.image?.size else { return }
            viewport = bounds.size
            let scale = min(viewport.width / size.width, viewport.height / size.height)
            let old = zoomScale
            zoomScale = 1
            image.frame = CGRect(origin: .zero, size: CGSize(width: size.width * scale, height: size.height * scale))
            contentSize = image.frame.size
            zoomScale = old
            centerImage()
        }

        private func centerImage() {
            let x = max(0, (bounds.width - image.frame.width) / 2)
            let y = max(0, (bounds.height - image.frame.height) / 2)
            contentInset = UIEdgeInsets(top: y, left: x, bottom: y, right: x)
        }

        func viewForZooming(in scrollView: UIScrollView) -> UIView? { image }
        func scrollViewDidZoom(_ scrollView: UIScrollView) { centerImage() }
        func scrollViewDidEndZooming(_ scrollView: UIScrollView, with view: UIView?, atScale scale: CGFloat) { changed?(scale) }

        @objc private func toggle(_ gesture: UITapGestureRecognizer) {
            let animate = !UIAccessibility.isReduceMotionEnabled
            if zoomScale > 1 {
                setZoomScale(1, animated: animate)
            } else {
                let point = gesture.location(in: image)
                zoom(to: CGRect(x: point.x - bounds.width / 4, y: point.y - bounds.height / 4,
                                width: bounds.width / 2, height: bounds.height / 2), animated: animate)
            }
            if !animate { changed?(zoomScale) }
        }
    }
}

struct ReaderDeviceForm: View {
    @Environment(\.locale) private var locale
    @ScaledMetric(relativeTo: .subheadline) private var fontSize = CGFloat(ReaderSettingMetrics.settingLabelSize)
    @ScaledMetric(relativeTo: .subheadline) private var valueSize = CGFloat(ReaderSettingMetrics.settingValueSize)
    let service: ReaderDeviceSync
    @ObservedObject var editor: IosReaderPreferenceEditor
    @ObservedObject var owner: IosReaderComfort
    @Environment(\.dismiss) private var dismiss
    @State private var applied = false
    @State private var sources: [ReaderSourceDevice]?
    @State private var source: ReaderSourceDevice?
    @State private var selected = Set<String>()
    @State private var retry = 0
    @State private var failed = false
    @State private var applying = false
    let palette: ReaderPalette
    private var categories: [ReaderSettingOption] {
        let fields = owner.reader == nil ? comfortOptions.commonDeviceCategories : comfortOptions.deviceCategories
        return comfortOptions.deviceCategoryOptions.filter { fields[$0.value] != nil }
    }
    private var all: Bool { selected.count == categories.count }

    var body: some View {
        ReaderSettingList(palette: palette) {
            if owner.waiting {
                Text("reader.comfort.waiting").font(.footnote).foregroundStyle(palette.secondary)
            }
            Section {
                if let sources, !sources.isEmpty {
                    ForEach(sources, id: \.id) { item in deviceRow(item, change: false) }
                } else if failed || sources != nil {
                    ReaderEmptyState(title: failed ? "reader.device.unavailable" : "reader.device.empty",
                                     systemImage: "desktopcomputer")
                } else {
                    ProgressView("reader.device.loading").controlSize(.small).font(.footnote)
                        .frame(maxWidth: .infinity, alignment: .center)
                }
            } header: {
                HStack {
                    Text("reader.device.source").font(.system(size: fontSize, weight: .medium))
                    Spacer(minLength: .space1)
                    Button {
                        failed = false
                        sources = nil
                        retry += 1
                    } label: {
                        ReaderPanelToolLabel(title: failed ? "reader.comfort.retry" : "reader.device.refresh",
                                             symbol: "arrow.clockwise")
                    }
                    .buttonStyle(.plain).foregroundStyle(palette.accent)
                    .disabled(!failed && sources == nil)
                    .accessibilityIdentifier("reader.device.refresh")
                }.textCase(nil)
            } footer: {
                if let sources {
                    Text(sources.isEmpty ? "reader.device.empty_hint" : "reader.device.hint")
                        .font(.footnote).foregroundStyle(palette.secondary)
                }
            }
        }
        .readerActionSheet("reader.comfort.sync", parent: "reader.settings", palette: palette, closeLabel: "reader.device.close")
        .presentationDetents([.height(390), .large])
        .task(id: retry) {
            guard sources == nil, !failed else { return }
            let items = try? await service.sources()
            guard !Task.isCancelled else { return }
            sources = items
            failed = items == nil
        }
        .sheet(isPresented: Binding(
            get: { source != nil }, set: { if !$0 { source = nil } }
        ), onDismiss: {
            applying = false
            failed = false
            if applied { dismiss() }
        }) {
            if let source {
                settings(source)
                    .readerActionSheet("reader.device.content", parent: "reader.comfort.sync", palette: palette)
                    .presentationDetents([.height(640), .large])
            }
        }
    }

    private func deviceRow(_ item: ReaderSourceDevice, change: Bool) -> some View {
        let icon: String
        switch item.kind {
        case "phone": icon = "iphone"
        case "tablet": icon = "ipad"
        case "desktop": icon = "desktopcomputer"
        default: icon = "desktopcomputer.and.macbook"
        }
        let updated = Date(timeIntervalSince1970: Double(item.updated) / 1000)
            .formatted(.dateTime.locale(locale).year().month().day().hour().minute())
        return Button {
            source = change ? nil : item
            failed = false
        } label: {
            HStack(spacing: 10) {
                ReaderSettingIcon(symbol: icon, tint: palette.secondary)
                VStack(alignment: .leading, spacing: 3) {
                    Text(verbatim: item.displayName).font(.system(size: fontSize)).lineLimit(2)
                    Text(verbatim: String(format: String(localized: "reader.device.updated"), locale: locale, updated))
                        .font(.caption).foregroundStyle(palette.secondary)
                }.padding(.vertical, 10)
                Spacer(minLength: 0)
                if change {
                    ReaderPanelToolLabel(title: "reader.device.change", symbol: "arrow.left.arrow.right")
                        .foregroundStyle(palette.accent)
                } else {
                    Image(systemName: "chevron.forward")
                        .font(.system(size: CGFloat(ReaderSettingMetrics.settingChevronSize), weight: .medium))
                        .foregroundStyle(palette.secondary.opacity(0.65)).accessibilityHidden(true)
                }
            }
            .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight), alignment: .leading)
            .multilineTextAlignment(.leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(change ? "reader.device.change" : "reader.device.source." + item.id)
    }

    private func settings(_ device: ReaderSourceDevice) -> some View {
        ReaderSettingList(palette: palette) {
            Section { deviceRow(device, change: true) }
            Section {
                ForEach(categories, id: \.value) { option in
                    let category = option.value
                    let checked = selected.contains(category)
                    Button {
                        failed = false
                        if checked { selected.remove(category) } else { selected.insert(category) }
                    } label: {
                        ReaderSettingLine(title: Text(LocalizedStringKey(option.key)),
                                          symbol: symbol(category), palette: palette) {
                            PanelSelectionMark(checked: checked, palette: palette)
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(checked ? .isSelected : [])
                    .accessibilityIdentifier("reader.device.category." + category)
                }
            } header: {
                HStack {
                    Text(verbatim: String(format: String(localized: "reader.device.selected"), locale: locale, selected.count))
                        .font(.system(size: valueSize)).foregroundStyle(palette.secondary)
                    Spacer(minLength: .space1)
                    Button {
                        failed = false
                        selected = all ? [] : Set(categories.map(\.value))
                    } label: {
                        ReaderPanelToolLabel(title: all ? "reader.device.none" : "reader.device.all",
                                             symbol: all ? "square" : "checkmark.square")
                    }
                    .buttonStyle(.plain).foregroundStyle(palette.accent)
                }.textCase(nil)
            }
        }
        .disabled(applying)
        .safeAreaInset(edge: .bottom, spacing: 0) { footer(device) }
    }

    private func symbol(_ category: String) -> String {
        switch category {
        case "theme": return "paintpalette"
        case "fonts": return "textformat"
        case "text": return "text.alignleft"
        case "layout": return "rectangle.split.3x1"
        case "mode": return "book"
        case "controls": return "keyboard"
        case "screen": return "lightbulb"
        default: return "rectangle.bottomthird.inset.filled"
        }
    }

    private func footer(_ device: ReaderSourceDevice) -> some View {
        VStack(spacing: .space1) {
            Text(failed ? "reader.device.failed" : selected.contains("controls") ? "reader.device.controls_scope" : "reader.device.scope")
                .font(.footnote).foregroundStyle(failed ? Color.red : palette.secondary).multilineTextAlignment(.center)
            ReaderActionRow(palette: palette, prominent: true) {
                Button {
                    failed = false
                    applying = true
                } label: {
                    Label { Text(applying ? "reader.device.applying" : "reader.device.apply") } icon: {
                        if applying { ProgressView().controlSize(.small) }
                        else { Image(systemName: "arrow.down.to.line") }
                    }
                }
                .disabled(selected.isEmpty || applying)
                .accessibilityIdentifier("reader.device.apply")
            }
        }
        .padding(.horizontal, .space2).padding(.vertical, .space1)
        .background(palette.background)
        .task(id: applying) { if applying { await apply(device) } }
    }

    @MainActor private func apply(_ device: ReaderSourceDevice) async {
        let draft = editor.draft
        guard let base = draft.sharedPreferences,
              let next = try? await service.load(id: device.id, base: base, selected: Array(selected)),
              editor.draft == draft, !Task.isCancelled else {
            guard !Task.isCancelled else { return }
            failed = true
            applying = false
            return
        }
        editor.changeLibrary { _ in next }
        await editor.flush()
        guard !Task.isCancelled else { return }
        guard !editor.applyFailed else {
            failed = true
            applying = false
            return
        }
        owner.reader?.quickActionFeedback.present(message: String(localized: "reader.device.applied"), kind: .success)
        applied = true
        source = nil
    }
}
