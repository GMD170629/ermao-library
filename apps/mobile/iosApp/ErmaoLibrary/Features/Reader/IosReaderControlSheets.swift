import AVFoundation
import SwiftUI
@preconcurrency import ErmaoShared

struct ReaderControlButton: View {
    let title: LocalizedStringKey
    let systemImage: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: .spaceHalf) {
                Image(systemName: systemImage).font(.title3)
                Text(title).font(.caption.weight(.medium))
            }
            .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
        }
        .accessibilityLabel(Text(title))
    }
}

struct ReaderClockView: View {
    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { context in
            Text(context.date, format: .dateTime.hour().minute())
        }
        .accessibilityLabel(Text("reader.clock"))
    }
}

struct ReaderTOCSheet<Session: IosReaderControlSession>: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var session: Session
    let palette: ReaderPalette
    @State private var pendingEntryID: String?
    @State private var navigationFailed = false
    @State private var didInitialScroll = false
    @State private var initialScrollTarget: String?

    var body: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                Group {
                    if session.controlContents.isEmpty {
                        ReaderEmptyState(title: "reader.toc.empty", systemImage: "list.bullet")
                    } else {
                        let currentID = session.currentNavigationEntryID
                        List {
                            if navigationFailed {
                                Text("reader.navigation.failed")
                                    .font(.caption2)
                                    .foregroundStyle(.red)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16))
                                    .listRowSeparator(.hidden)
                                    .listRowBackground(Color.clear)
                            }
                            ForEach(session.controlContents) { entry in
                                let selected = entry.id == currentID
                                Button {
                                    Task {
                                        pendingEntryID = entry.id
                                        navigationFailed = false
                                        if await session.goToTOCEntry(entry) { dismiss() }
                                        else { navigationFailed = true }
                                        pendingEntryID = nil
                                    }
                                } label: {
                                    HStack {
                                        Text(entry.title)
                                            .lineLimit(1)
                                            .truncationMode(.tail)
                                            .padding(.leading, CGFloat(entry.depth) * 16)
                                        Spacer()
                                        if pendingEntryID == entry.id {
                                            ProgressView()
                                        } else if selected {
                                            Image(systemName: "checkmark").accessibilityHidden(true)
                                        }
                                    }
                                    .font(.body.weight(selected ? .semibold : .regular))
                                    .foregroundStyle(selected ? palette.accent : palette.foreground)
                                    .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget, alignment: .leading)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .disabled(pendingEntryID != nil)
                                .accessibilityLabel(Text(entry.title))
                                .accessibilityAddTraits(selected ? .isSelected : [])
                                .listRowInsets(EdgeInsets(top: 0, leading: .space2, bottom: 0, trailing: .space2))
                                .listRowSeparator(.hidden)
                                .listRowBackground(selected ? palette.accent.opacity(0.1) : palette.surface)
                                .id(entry.id)
                            }
                        }
                        .listStyle(.plain)
                        .scrollContentBackground(.hidden)
                    }
                }
                .onAppear { scrollToCurrentEntry() }
                .onChange(of: session.controlContents.map(\.id)) { _, _ in scrollToCurrentEntry() }
                .onChange(of: session.currentNavigationEntryID) { _, _ in scrollToCurrentEntry() }
                .onChange(of: session.controlNavigationReady) { _, _ in scrollToCurrentEntry() }
                .task(id: initialScrollTarget) {
                    guard let target = initialScrollTarget else { return }
                    await Task.yield()
                    guard !Task.isCancelled else { return }
                    proxy.scrollTo(target, anchor: .center)
                }
            }
            .background(palette.surface.ignoresSafeArea())
            .navigationTitle("reader.toc")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { closeToolbar }
        }
        .presentationDetents([.medium, .large])
        .presentationContentInteraction(.resizes)
    }

    private func scrollToCurrentEntry() {
        guard !didInitialScroll,
              session.controlNavigationReady,
              !session.controlContents.isEmpty
        else { return }
        didInitialScroll = true
        guard let currentID = session.currentNavigationEntryID,
              session.controlContents.contains(where: { $0.id == currentID })
        else { return }
        initialScrollTarget = currentID
    }

    @ToolbarContentBuilder private var closeToolbar: some ToolbarContent {
        ToolbarItem(placement: .confirmationAction) { Button("common.done") { dismiss() }.accessibilityIdentifier("reader.panel.done") }
    }
}

struct ReaderNotesSheet<Session: IosReaderControlSession>: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var session: Session
    let palette: ReaderPalette
    @State private var navigationFailed = false

    var body: some View {
        NavigationStack {
            VStack {
                if navigationFailed { Text("reader.navigation.failed").foregroundStyle(.red) }
                if session.bookmarkSyncPending {
                    Text("reader.bookmarks.pending").font(.caption).foregroundStyle(.tint)
                }
                if session.bookmarks.isEmpty {
                    ReaderEmptyState(title: "reader.bookmarks.empty", systemImage: "bookmark")
                } else {
                    List(session.bookmarks) { bookmark in
                        HStack {
                            Button {
                                Task {
                                    if await session.goToBookmark(id: bookmark.id) { dismiss() }
                                    else { navigationFailed = true }
                                }
                            } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(bookmark.label).lineLimit(1)
                                    Text(bookmark.percent / 100, format: .percent.precision(.fractionLength(0)))
                                        .font(.caption).foregroundStyle(.secondary)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .buttonStyle(.plain)
                            Button(role: .destructive) { session.removeBookmark(id: bookmark.id) } label: {
                                Image(systemName: "trash")
                            }
                            .accessibilityLabel(Text("reader.bookmark.remove"))
                            .buttonStyle(.borderless)
                        }
                        .listRowBackground(palette.surface)
                        .listRowSeparatorTint(palette.divider)
                    }
                    .appGroupedLayout()
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(palette.background.ignoresSafeArea())
            .navigationTitle("reader.bookmarks")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("common.done") { dismiss() }.accessibilityIdentifier("reader.panel.done") }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationContentInteraction(.resizes)
    }
}

/// Resolve the whole panel from one snapshot so section headers and controls stay in sync.
struct IosReaderSettingRow {
    let definition: ReaderSettingDefinition
    let options: [ReaderSettingOption]
    let value: String

    static func visible(
        definitions: [ReaderSettingDefinition],
        preferences: ErmaoShared.ReaderPreferences,
        morphology: ErmaoShared.ReaderMorphology,
        capabilities: ErmaoShared.ReaderCapabilities,
        nativeUnavailable: Set<ErmaoShared.ReaderControl>,
        wideViewport: Bool,
        ready: Bool
    ) -> [Self] {
        let catalog = ReaderSettingsCatalog.shared
        return definitions.compactMap { setting in
            guard catalog.resolveReaderSetting(
                setting: setting,
                morphology: morphology,
                capabilities: capabilities,
                preferences: preferences,
                ready: ready,
                nativeUnavailable: nativeUnavailable,
                wideViewport: wideViewport,
                wakeLockSupported: true,
                canZoom: true
            ).availability == .available else { return nil }
            var options = setting.options
            var value = setting.value(preferences: preferences)
            if setting.id == "letterSpacing" && !capabilities.supportsNegativeLetterSpacing {
                options.removeAll { (Double($0.value) ?? 0) < 0 }
                // Readium renders a saved negative spacing as zero. Keep the stored preference intact.
                if (Double(value) ?? 0) < 0 { value = "0" }
            }
            return Self(definition: setting, options: options, value: value)
        }
    }
}

struct ReaderPreferenceSheet<Session: IosReaderControlSession>: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.locale) private var locale
    @ObservedObject var session: Session
    @ObservedObject var editor: IosReaderPreferenceEditor
    let palette: ReaderPalette
    let panel: String
    let wideViewport: Bool
    @State private var advanced = false

    var body: some View {
        let catalog = ReaderSettingsCatalog.shared
        let sections = catalog.sections.filter { $0.panel == panel && $0.id != "reset" }
        let sectionIDs = Set(sections.map(\.id))
        let definitions = catalog.settings.filter {
            $0.section != "speech" || (session as? IosReflowableReaderSession)?.speech != nil
        }
        let preferences = try? ReaderPreferencesJson.shared.decode(payload: editor.draft.canonicalJSON())
        let rows = preferences.map {
            IosReaderSettingRow.visible(
                definitions: definitions.filter { sectionIDs.contains($0.section) },
                preferences: $0,
                morphology: session.controlMorphology,
                capabilities: session.controlCapabilities,
                nativeUnavailable: session.nativeUnavailableControls,
                wideViewport: wideViewport,
                ready: session.controlReady
            )
        } ?? []
        let grouped = Dictionary(grouping: rows) { $0.definition.section }
        let visibleSections = sections.filter { grouped[$0.id] != nil }
        let advancedSections = visibleSections.filter(\.advanced)
        NavigationStack {
            Form {
                Group {
                    if editor.applyFailed || preferences == nil {
                        Text("reader.preferences.apply.failed").foregroundStyle(.red).accessibilityIdentifier("reader.preferences.failure")
                    }
                    ForEach(visibleSections.filter { !$0.advanced }, id: \.id) { section in
                        catalogSection(section, rows: grouped[section.id] ?? [])
                    }
                    if !advancedSections.isEmpty {
                        DisclosureGroup("reader.settings.advanced", isExpanded: $advanced) {
                            ForEach(advancedSections, id: \.id) { section in
                                catalogSection(section, rows: grouped[section.id] ?? [])
                            }
                        }
                    }
                    if panel == "settings", let reset = definitions.first(where: { $0.id == "reset" }) {
                        Button(
                            catalogText(key: reset.key, chinese: reset.chinese, english: reset.english),
                            role: .destructive
                        ) { editor.reset() }
                    }
                }
                .listRowBackground(palette.surface)
                .listRowSeparatorTint(palette.divider)
            }
            .appGroupedLayout()
            .background(palette.background.ignoresSafeArea())
            .navigationBarTitleDisplayMode(.inline)
            .navigationTitle(panel == "appearance" ? "reader.appearance" : "reader.settings")
            .accessibilityIdentifier("reader.panel.\(panel)")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("common.done") { dismiss() }.accessibilityIdentifier("reader.panel.done") } }
        }
        .presentationDetents([.medium, .large])
        .presentationContentInteraction(.resizes)
    }

    @ViewBuilder private func catalogSection(_ section: ReaderSettingSection, rows: [IosReaderSettingRow]) -> some View {
        Section {
            ForEach(rows, id: \.definition.id) { row in settingRow(row) }
        } header: {
            if !section.chinese.isEmpty {
                Text(verbatim: catalogText(key: section.key, chinese: section.chinese, english: section.english))
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(palette.secondary)
                    .textCase(nil)
            }
        }
    }

    @ViewBuilder private func settingRow(_ row: IosReaderSettingRow) -> some View {
        let setting = row.definition
        let stored = setting.id == "theme" ? palette.theme.rawValue : row.value
        let value = row.options.first { option in
            option.value == stored || Double(option.value).map { $0 == Double(stored) } == true
        }?.value ?? stored
        let title = catalogText(key: setting.key, chinese: setting.chinese, english: setting.english)
        let identifier = setting.id == "preservePublisherStyles" ? "reader.setting.publisherStyles" : "reader.setting.\(setting.id)"
        if setting.id == "speechVoice" {
            ReaderSpeechVoicePicker(selected: editor.binding(\.speechVoice))
                .accessibilityIdentifier(identifier)
        } else if setting.id == "speechSpeed" {
            let rate = editor.draft.speechSpeed
            let maximum = Double(AVSpeechUtteranceMaximumSpeechRate / AVSpeechUtteranceDefaultSpeechRate)
            Stepper(value: editor.binding(\.speechSpeed), in: 0.1 ... maximum, step: 0.1) {
                Text(verbatim: "\(title)  \(rate.formatted(.number.precision(.fractionLength(1))))×")
            }
            .accessibilityIdentifier(identifier)
        } else if setting.kind == "toggle" {
            Toggle(isOn: Binding(
                get: { stored == "true" || stored == "system" },
                set: { editor.changeSetting(setting, value: setting.id == "themeMode" ? ($0 ? "system" : "manual") : String($0)) }
            )) {
                Text(verbatim: title)
            }
            .accessibilityIdentifier(identifier)
        } else if setting.kind == "number" {
            ReaderValueSlider(
                title: title,
                value: Binding(get: { Double(stored) ?? setting.minimum }, set: { number in
                    let value = setting.step >= 1 ? String(Int(number.rounded())) : String((number * 100).rounded() / 100)
                    editor.changeSetting(setting, value: value)
                }),
                range: setting.minimum ... setting.maximum,
                step: setting.step,
                valueText: (Double(stored) ?? 0).formatted(),
                identifier: identifier
            )
        } else {
            Picker(selection: Binding(get: { value }, set: { editor.changeSetting(setting, value: $0) })) {
                ForEach(row.options, id: \.value) { option in
                    Text(verbatim: catalogText(key: option.key, chinese: option.chinese, english: option.english))
                        .tag(option.value)
                }
                if !row.options.contains(where: { $0.value == value }) {
                    Text(verbatim: Double(value)?.formatted(.number.precision(.fractionLength(0 ... 4))) ?? value).tag(value)
                }
            } label: {
                Text(verbatim: title)
            }
            .accessibilityIdentifier(identifier)
        }
    }

    private func catalogText(key: String, chinese: String, english: String) -> String {
        let localized = localizedAppString(key, locale: locale)
        guard localized == key else { return localized }
        return locale.language.languageCode?.identifier == "zh" ? chinese : english
    }
}

struct ReaderValueSlider: View {
    let title: String
    @Binding var value: Double
    let range: ClosedRange<Double>
    let step: Double
    let valueText: String
    var identifier: String = ""

    var body: some View {
        VStack(alignment: .leading, spacing: .space1) {
            HStack {
                Text(verbatim: title)
                Spacer()
                Text(valueText).monospacedDigit().foregroundStyle(.secondary)
            }
            Slider(value: $value, in: range, step: step)
                .accessibilityLabel(Text(verbatim: title))
                .accessibilityValue(Text(valueText))
                .accessibilityIdentifier(identifier)
        }
        .accessibilityElement(children: .contain)
    }
}

struct ReaderEmptyState: View {
    let title: LocalizedStringKey
    let systemImage: String

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: systemImage).font(.largeTitle)
            Text(title).multilineTextAlignment(.center)
        }
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(24)
    }
}
