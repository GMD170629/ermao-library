import SwiftUI
@preconcurrency import ErmaoShared
import UniformTypeIdentifiers
import UIKit

struct OPDSSettingsView: View {
    @ObservedObject var store: AdministrativeSettingsStore
    @State private var state: AdministrativeLoadState<OPDSConfiguration> = .idle
    @State private var editor: OpdsEditState?
    @State private var catalogURL: String?
    @State private var addressShown = false
    @State private var focusCommit: Task<Void, Never>?
    @State private var updateTask: Task<Void, Never>?
    @FocusState private var addressFocused: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var closeAfterUpdate = false

    private var finishingAddress: Bool {
        addressFocused || focusCommit != nil || editor?.isSubmitting == true
    }
    @Environment(\.administrativeCopy) private var copy
    @Environment(\.appTheme) private var theme

    var body: some View {
        AdministrativeStateView(state: state, retry: load) { _ in
            if let editor {
                AppForm {
                    Section {
                        SettingsToggleRow(
                            LocalizedStringKey(copy[.opdsEnabled]), systemImage: "network",
                            isOn: Binding(get: { editor.draft.enabled }, set: { value in changeEnabled(value) })
                        )
                        .disabled(editor.isSubmitting || store.operationInFlight != nil)
                        .accessibilityIdentifier("opds-enabled")
                    }
                    Section {
                        SettingsTextInputRow(verbatim: copy[.publicBaseURL], systemImage: "link") {
                            TextField(LocalizedStringKey(copy[.publicBaseURL]), text: Binding(
                                get: { editor.draft.publicBaseUrl },
                                set: { self.editor = self.editor?.editAddress(address: $0) }
                            ), prompt: Text(verbatim: "https://…"))
                            .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                            .submitLabel(.done).focused($addressFocused)
                            .disabled(editor.isSubmitting || store.operationInFlight != nil)
                            .accessibilityIdentifier("opds-public-url")
                            .onSubmit { submit(); addressFocused = false }
                            .onChange(of: addressFocused) { wasFocused, focused in
                                if wasFocused && !focused { scheduleFocusCommit() }
                                if focused { focusCommit?.cancel() }
                            }
                        }
                        if let catalogURL {
                            HStack {
                                AppRowIcon(systemImage: "books.vertical")
                                Text(copy[.catalogURL]).appTextStyle(.callout)
                                Spacer()
                                Button { addressShown = true } label: {
                                    Image(systemName: "eye").font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
                                        .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
                                }
                                .accessibilityLabel(copy[.viewCatalogURL])
                                .accessibilityIdentifier("opds-view-url")
                                Button {
                                    UIPasteboard.general.string = catalogURL
                                    store.replaceNotice(AdministrativeNotice(style: .success, message: copy[.copied]))
                                } label: {
                                    Image(systemName: "doc.on.doc").font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
                                        .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
                                }
                                .accessibilityLabel(copy[.copyCatalogURL])
                                .accessibilityIdentifier("opds-copy-url")
                            }
                            .buttonStyle(.borderless)
                        }
                    }
                    Section { Text(copy[.opdsInstructions]).appTextStyle(.label).foregroundStyle(theme.textSecondary) }
                }.administrativeNotice(store: store)
            }
        }
        .sheet(isPresented: $addressShown) {
            CompactActionSheet(title: Text(verbatim: copy[.catalogURL])) {
                Text(verbatim: catalogURL ?? "").appTextStyle(.callout).textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .interactiveDismissDisabled(finishingAddress)
        .background(PanelDismissGuard(blocked: finishingAddress, onAttempt: requestClose))
        .appActionSheet(Text(verbatim: copy[.opds]), parent: Text("tab.me"), onClose: requestClose)
        .presentationDetents([.large])
        .task { if editor == nil { await loadAsync() } }
        .onDisappear {
            guard !addressShown else { return }
            focusCommit?.cancel()
            updateTask?.cancel()
            store.cancelPendingRequests()
        }
    }

    private func requestClose() {
        guard finishingAddress else { dismiss(); return }
        addressFocused = false
        focusCommit?.cancel()
        focusCommit = nil
        closeAfterUpdate = true
        if editor?.isSubmitting != true { submit() }
        if editor?.isSubmitting != true { dismiss() }
    }

    private func load() { Task { await loadAsync() } }

    private func loadAsync() async {
        state = .loading
        let loaded = await store.load(scope: "opds") { try await store.client.loadOPDSConfiguration() }
        state = loaded
        if case let .loaded(value) = loaded {
            editor = OpdsEditingPublicKt.createOpdsEditState(enabled: value.enabled, publicBaseUrl: value.publicBaseURL)
            catalogURL = value.catalogURL
        }
    }

    private func changeEnabled(_ enabled: Bool) {
        focusCommit?.cancel()
        editor = editor?.changeEnabled(enabled: enabled)
        submit()
        addressFocused = false
    }

    private func scheduleFocusCommit() {
        guard editor?.isSubmitting == false else { return }
        focusCommit?.cancel()
        focusCommit = Task { @MainActor in
            do {
                try await Task.sleep(for: .milliseconds(OpdsEditingPublicKt.opdsFocusCommitDelayMilliseconds()))
            } catch {
                // Task.sleep only throws when the focus-delay task is cancelled.
                return
            }
            guard !Task.isCancelled else { return }
            focusCommit = nil
            submit()
        }
    }

    private func submit() {
        focusCommit?.cancel()
        focusCommit = nil
        guard let current = editor, !current.isSubmitting, store.operationInFlight == nil else { return }
        let next = current.beginSubmission()
        guard let request = next.submission else { return }
        editor = next
        let update = OPDSConfiguration(enabled: request.enabled, publicBaseURL: request.publicBaseUrl, catalogURL: nil, running: false)
        updateTask = Task {
            let result = await store.performValue(id: "update-opds") { try await store.client.saveOPDSConfiguration(update) }
            switch result {
            case let .success(updated):
                editor = editor?.accept(enabled: updated.enabled, publicBaseUrl: updated.publicBaseURL)
                catalogURL = updated.catalogURL
                if catalogURL == nil { addressShown = false }
                state = .loaded(updated)
                if closeAfterUpdate { dismiss() }
            case .failed, .cancelled:
                closeAfterUpdate = false
                editor = editor?.reject()
            }
        }
    }
}

struct WorkDetailOrderView: View {
    @ObservedObject var store: AdministrativeSettingsStore
    @State private var state: AdministrativeLoadState<[AdministrativeWorkDetailSection]> = .idle
    @State private var order: [AdministrativeWorkDetailSection] = []
    @Environment(\.administrativeCopy) private var copy

    var body: some View {
        AdministrativeStateView(state: state, retry: load) { _ in
            AppGroupedList {
                Section { Text(copy[.workOrderHint]).font(.footnote).foregroundStyle(.secondary).listRowInsets(SettingsMetrics.rowInsets) }
                Section {
                    SettingsActionRow(LocalizedStringKey(copy[.restoreDefault])) { order = AdministrativeWorkDetailSection.allCases }
                    ForEach(Array(order.enumerated()), id: \.element) { index, item in
                        HStack {
                            AppRowIcon(systemImage: "line.3.horizontal")
                            Text("\(index + 1)")
                            Text(title(item))
                            Spacer()
                            Button { move(index, -1) } label: { Image(systemName: "chevron.up") }.disabled(index == 0)
                            Button { move(index, 1) } label: { Image(systemName: "chevron.down") }.disabled(index == order.count - 1)
                        }
                        .frame(minHeight: SettingsMetrics.rowContentMinimumHeight)
                        .listRowInsets(SettingsMetrics.rowInsets)
                    }
                }
            }.administrativeNotice(store: store)
        }.navigationTitle(copy[.workOrderTitle]).navigationBarTitleDisplayMode(.inline).task { await loadAsync() }.onDisappear { store.cancelPendingRequests() }
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                AdministrativeToolbarAction(
                    title: copy[.saveOrder],
                    working: store.operationInFlight == "save-work-order",
                    disabled: order.isEmpty || store.operationInFlight != nil,
                    action: save
                )
            }
        }
    }
    private func title(_ value: AdministrativeWorkDetailSection) -> String { switch value { case .ebook: copy[.ebook]; case .comic: copy[.comic]; case .audiobook: copy[.audiobook]; case .chaptersAndContent: copy[.chaptersContent] } }
    private func move(_ index: Int, _ delta: Int) { order.swapAt(index, index + delta) }
    private func load() { Task { await loadAsync() } }; private func loadAsync() async { state = .loading; let loaded = await store.load(scope: "work-order") { try await store.client.loadWorkDetailOrder() }; state = loaded; if case let .loaded(value) = loaded { order = value } }
    private func save() {
        guard store.operationInFlight == nil else { return }
        let value = order
        Task {
            let result = await store.performValue(id: "save-work-order") { try await store.client.saveWorkDetailOrder(value) }
            if case let .success(updated) = result {
                order = updated
                state = .loaded(updated)
            }
        }
    }
}

struct SystemLogsView: View {
    @ObservedObject var store: AdministrativeSettingsStore
    @State private var state: AdministrativeLoadState<LogPage> = .idle
    @State private var filter = LogFilter(query: "", levels: Set(LogLevel.allCases), source: nil, since: Calendar.current.date(byAdding: .day, value: -7, to: Date()))
    @State private var settings = LogSettings(retentionDays: 3)
    @State private var initialSettings: LogSettings?
    @State private var manageShown = false
    @State private var levelsShown = false
    @State private var exportTask: Task<Void, Never>?
    @State private var clearShown = false
    @State private var exportDocument: ActivityFileDocument?
    @State private var exporting = false
    @Environment(\.administrativeCopy) private var copy
    @Environment(\.appTheme) private var theme

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: .space1) {
                PanelSearchField(prompt: Text(verbatim: copy[.searchLogs]), text: $filter.query, submit: load)
                Button { levelsShown = true } label: {
                    Label("settings.logs.levels", systemImage: "line.3.horizontal.decrease.circle")
                        .labelStyle(.iconOnly)
                        .font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                }
            }
            .padding(.horizontal, .space2).padding(.top, .space1)
            AdministrativeStateView(state: state, retry: load) { page in
                AppGroupedList {
                    Section {
                        SettingsValueRow(verbatim: copy[.logRetention], value: "\(page.retentionDays)", systemImage: "doc")
                        SettingsNavigationRow(verbatim: copy[.manageLogs], systemImage: "slider.horizontal.3") {
                            manageShown = true
                        }
                        .disabled(store.operationInFlight != nil)
                    }
                    if page.events.isEmpty {
                        AdministrativeEmptyView(title: copy[.noResults], systemImage: "doc.text.magnifyingglass")
                    } else {
                        ForEach(page.events) { event in
                            VStack(alignment: .leading, spacing: .spaceHalf) {
                                HStack {
                                    Text(event.timestamp.administrativeFormatted(locale: copy.locale)).foregroundStyle(theme.textSecondary)
                                    Text(level(event.level)).foregroundStyle(event.level == .error ? .red : event.level == .warning ? .orange : .blue)
                                    Text(event.source)
                                }
                                .appTextStyle(.caption)
                                Text(event.summary).appTextStyle(.callout)
                            }
                        }
                    }
                }
            }
        }
        .administrativeNotice(store: store)
        .environment(\.isCurrentSettingsLayer, !manageShown && !levelsShown)
        .sheet(isPresented: $levelsShown) {
            CompactActionSheet(title: Text("settings.logs.levels")) {
                PanelGroup {
                    ForEach(LogLevel.allCases, id: \.self) { value in
                        if value != LogLevel.allCases.first { Divider() }
                        AppSelectionRow(Text(verbatim: level(value)), multiple: true, selected: filter.levels.contains(value)) {
                            if !filter.levels.insert(value).inserted { filter.levels.remove(value) }
                            load()
                        }
                        .padding(.vertical, .spaceHalf)
                    }
                }
            }
        }
        .sheet(isPresented: $manageShown) { manageSheet }
        .appActionSheet(Text(verbatim: copy[.logsTitle]), parent: Text("tab.me"))
        .presentationDetents([.large])
        .task { if case .idle = state { await loadAll() } }
        .onDisappear { if !manageShown && !levelsShown { store.cancelPendingRequests() } }
    }

    private var manageSheet: some View {
        AppForm {
            Section(copy[.logRetention]) {
                SettingsFieldRow(verbatim: copy[.retentionDays]) {
                    Stepper("\(settings.retentionDays)", value: $settings.retentionDays,
                            in: AdministrativeInputValidation.logRetentionDaysRange, step: 1)
                        .appTextStyle(.label)
                }
                .disabled(store.operationInFlight != nil)
            }
            Section {
                SettingsActionRow(verbatim: copy[.exportFiltered], systemImage: "square.and.arrow.up") { export() }
                    .disabled(store.operationInFlight != nil)
                SettingsActionRow(verbatim: copy[.clearAllLogs], systemImage: "trash", role: .destructive) { clearShown = true }
                    .disabled(store.operationInFlight != nil)
            }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            AdministrativeBottomAction(title: copy[.saveRetention], working: store.operationInFlight == "save-log-settings",
                                       disabled: logSaveIsDisabled, action: saveSettings)
        }
        .administrativeNotice(store: store)
        .sheet(isPresented: $clearShown) {
            AppConfirmationSheet(title: Text(verbatim: copy[.clearLogsTitle]),
                                 message: Text(verbatim: copy[.clearLogsMessage]),
                                 confirm: Text(verbatim: copy[.clearAllLogs]), action: clear)
        }
        .fileExporter(isPresented: $exporting, document: exportDocument, contentType: .commaSeparatedText,
                      defaultFilename: "management-logs.csv") { result in
            exportDocument = nil
            switch result {
            case .success:
                store.replaceNotice(AdministrativeNotice(style: .success, message: copy[.saved]))
            case .failure(let error):
                let failure = error as NSError
                guard failure.domain != NSCocoaErrorDomain || failure.code != NSUserCancelledError else { return }
                store.replaceNotice(AdministrativeNotice(style: .error, message: String(localized: "settings.logs.exportFailed", locale: Locale(identifier: copy.locale.rawValue))))
            }
        }
        .appActionSheet(Text(verbatim: copy[.manageLogs]))
        .presentationDetents([.medium, .large])
        .onDisappear { if !exporting && !clearShown { exportTask?.cancel() } }
    }

    private var logSaveIsDisabled: Bool {
        guard let initialSettings else { return true }
        return store.operationInFlight != nil || settings == initialSettings
    }
    private func level(_ value: LogLevel) -> String { switch value { case .debug: copy[.debugLog]; case .information: copy[.information]; case .warning: copy[.warning]; case .error: copy[.failed] } }
    private func load() { Task { await loadAsync() } }

    private func loadAsync() async {
        let request = filter
        state = .loading
        let response = await store.load(scope: "logs") { try await store.client.loadLogs(filter: request) }
        if case .idle = response { return }
        state = response
    }

    private func loadAll() async {
        async let page: Void = loadAsync()
        if let loaded = await store.loadValue(scope: "log-settings", operation: { try await store.client.loadLogSettings() }) {
            settings = loaded
            initialSettings = loaded
        }
        _ = await page
    }

    private func saveSettings() {
        guard let originalSettings = initialSettings, settings != originalSettings, store.operationInFlight == nil else { return }
        let value = settings
        Task {
            let result = await store.performValue(id: "save-log-settings") { try await store.client.saveLogSettings(value) }
            if case let .success(updated) = result {
                settings = updated
                initialSettings = updated
                await loadAsync()
                manageShown = false
            }
        }
    }
    private func export() {
        guard store.operationInFlight == nil else { return }
        let request = filter
        exportTask = Task {
            defer { exportTask = nil }
            let result = await store.performValue(id: "export-logs", success: nil) { try await store.client.prepareLogExport(filter: request) }
            if case let .success(file) = result, !Task.isCancelled {
                exportDocument = ActivityFileDocument(data: file.data)
                exporting = true
            }
        }
    }
    private func clear() {
        guard store.operationInFlight == nil else { return }
        Task { if await store.perform(id: "clear-logs", operation: { try await store.client.clearLogs() }) { await loadAsync() } }
    }
}

struct AdministrativeAboutView: View {
    @ObservedObject var store: AdministrativeSettingsStore
    @State private var state: AdministrativeLoadState<AdministrativeAbout> = .idle
    @State private var releaseNotes: AdministrativeRelease?
    @Environment(\.locale) private var locale
    @Environment(\.administrativeCopy) private var copy
    @Environment(\.appTheme) private var theme

    var body: some View {
        AdministrativeStateView(state: state, retry: load) { about in
            AppGroupedList {
                Section {
                    VStack(spacing: .space1) {
                        AppBrandMark(size: 72)
                        Text(copy[.selfHosted]).appTextStyle(.label).multilineTextAlignment(.center).foregroundStyle(theme.textSecondary)
                    }.frame(maxWidth: .infinity).padding(.vertical, .space2)
                }
                Section {
                    SettingsValueRow(LocalizedStringKey(copy[.appVersion]), value: "\(about.appVersion) (\(about.appBuild))", systemImage: "app")
                    SettingsValueRow(LocalizedStringKey(copy[.serverVersion]), value: about.serverVersion, systemImage: "server.rack")
                }
                Section {
                    if !about.supportedFormats.isEmpty {
                        SettingsValueRow(verbatim: copy[.supportedFormats],
                                         value: about.supportedFormats.map(formatName).formatted(.list(type: .and).locale(locale)),
                                         systemImage: "doc.on.doc")
                    }
                    SettingsValueRow(LocalizedStringKey(copy[.openSourceLicense]), value: about.license, systemImage: "doc.text")
                }
                if !about.releases.isEmpty {
                    Section(copy[.releaseHistory]) {
                        ForEach(about.releases) { release in
                            SettingsNavigationRow(verbatim: release.version,
                                                  status: release.date?.formatted(.dateTime.year().month().day().locale(locale)),
                                                  systemImage: "doc.text") { releaseNotes = release }
                        }
                    }
                }
                if let url = about.repositoryURL {
                    Section(copy[.projectAddress]) {
                        Text(url.absoluteString).appTextStyle(.label).textSelection(.enabled)
                        HStack {
                            Button {
                                UIPasteboard.general.string = url.absoluteString
                                store.replaceNotice(AdministrativeNotice(style: .success, message: copy[.copied]))
                            } label: { Label(copy[.copy], systemImage: "doc.on.doc") }
                            ShareLink(item: url) { Label(copy[.share], systemImage: "square.and.arrow.up") }
                        }
                        .buttonStyle(PanelActionStyle())
                        .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
        }
        .sheet(item: $releaseNotes) { release in
            CompactActionSheet(title: Text(verbatim: release.version)) {
                Text(verbatim: release.notes).appTextStyle(.callout).textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .appActionSheet(Text(verbatim: copy[.aboutTitle]), parent: Text("tab.me"))
        .presentationDetents([.large])
        .task { await loadAsync() }
        .onDisappear { store.cancelPendingRequests() }
        .administrativeNotice(store: store)
    }
    private func load() { Task { await loadAsync() } }; private func loadAsync() async { state = .loading; state = await store.load(scope: "administrative-about") { try await store.client.loadAbout() } }
    private func formatName(_ value: String) -> String {
        switch value.lowercased() {
        case "comic": copy[.comic]
        case "audiobook": copy[.audiobook]
        default: value
        }
    }
}
