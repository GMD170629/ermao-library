@preconcurrency import ErmaoShared
import SwiftUI

struct DownloadCenterView: View {
    var cover: (String?, String) -> AnyView = { _, _ in AnyView(Image(systemName: "book.closed").foregroundStyle(.secondary)) }
    @ObservedObject var store: DownloadCenterStore
    @State private var showDownloadMode = false
    let context: ContentRequestContext
    let cache: AuthenticatedCoverCache
    let openAudio: (ManagedDownloadRecord) -> Void
    let openReader: (ReaderHandoff) -> Void
    @Environment(\.appTheme) private var theme
    @Environment(\.locale) private var locale

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                NavigationLink {
                    OfflineStorageView(store: store, context: context, cache: cache)
                } label: {
                    Label("offline_storage_title", systemImage: "internaldrive")
                    Image(systemName: "chevron.forward").accessibilityHidden(true)
                }
                .accessibilityIdentifier("downloads.openStorage")
                Spacer()
                Button("download_settings") { showDownloadMode = true }
                    .foregroundStyle(theme.actionAccent)
            }
            .appTextStyle(.label).foregroundStyle(theme.textSecondary)
            .padding(.space2).accessibilityIdentifier("downloads.storage")
            List {
                if let code = store.storageErrorCode {
                    Text(downloadFailureMessage(code)).foregroundStyle(.red)
                    Button("common.retry") { store.reload() }
                }
                ForEach(store.bookGroups) { group in
                    NavigationLink {
                        DownloadedBookView(store: store, bookID: group.bookID, openAudio: openAudio, openReader: openReader)
                    } label: {
                        ContentListRow(title: group.title, cover: {
                            cover(group.resources.flatMap(\.records).compactMap(\.coverPath).first
                                ?? ErmaoShared.PublicKt.bookCoverRequestPath(bookId: group.bookID), group.title)
                        }, actions: { EmptyView() }, description: {
                            let author = AuthorDisplay.shared.label(author: group.author)
                            if !author.isEmpty { Text(author) }
                            Text(bookSummary(group))
                        })
                    }
                    .listRowBackground(theme.canvas)
                    .accessibilityIdentifier("downloads.book.\(group.bookID)")
                    .listRowSeparatorTint(theme.divider)
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .listStyle(.plain).scrollContentBackground(.hidden)
            .overlay {
                if store.bookGroups.isEmpty, store.storageErrorCode == nil {
                    ContentStatusView(systemImage: "arrow.down.circle",
                        title: store.search.isEmpty ? "downloads.empty.title" : "downloads.search.empty.title",
                        message: store.search.isEmpty ? "downloads.empty.message" : "downloads.search.empty.message")
                        .padding(.space3)
                }
            }
        }
        .appCanvas().navigationTitle("downloads.title").navigationBarTitleDisplayMode(.inline)
        .appSearch(text: $store.search, prompt: Text("downloads.search.prompt"))
        .accessibilityIdentifier("downloads.screen")
        .task { _ = await store.reloadAndAwait() }
        .sheet(isPresented: $showDownloadMode) {
            AutoDownloadSheet(store: store)
        }
    }

    private func bookSummary(_ book: ManagedDownloadBookGroup) -> String {
        if store.copies?.book(id: book.bookID)?.status == .outdated {
            return localizedAppString("offline_outdated", locale: locale)
        }
        let resources = book.resources.compactMap { $0.records.max { $0.updatedAt < $1.updatedAt } }
        let counts = Dictionary(grouping: resources) { record in
            downloadStatusText(status: store.managementResource(for: record).status, progress: nil,
                               locale: locale, reason: record.stableErrorCode)
        }
        let summary = counts.sorted { $0.key < $1.key }.map { label, records in
            "\(records.count.formatted(.number.locale(locale))) \(label)"
        }.joined(separator: " · ")
        return "\(String(format: localizedAppString("downloads.resourceCount", locale: locale), locale: locale, book.resources.count)) · \(summary)"
    }
}

private struct OfflineStorageView: View {
    private enum Grouping { case books, shelves, libraries }
    private enum Removal {
        case cache(ErmaoShared.OfflineCache, Int64)
        case downloads(ErmaoShared.OfflineStorageGroup)

        var isCache: Bool {
            if case .cache = self { return true }
            return false
        }
    }
    @ObservedObject var store: DownloadCenterStore
    let context: ContentRequestContext
    let cache: AuthenticatedCoverCache
    @Environment(\.locale) private var locale
    @Environment(\.appTheme) private var theme
    @State private var data: ErmaoShared.OfflineStorage?
    @State private var grouping = Grouping.books
    @State private var pending: Removal?
    @State private var busy = false
    @State private var incomplete = false
    @State private var failed = false
    @State private var revision = 0

    var body: some View {
        SettingsScreen("offline_storage_title") {
            if failed {
                SettingsErrorState(title: Text("downloads.error.storage"), message: nil, retryTitle: Text("common.retry")) {
                    revision += 1
                }
            } else if let data {
                SettingsSection {
                    SettingsValueRow("offline_storage_total", value: size(data.total))
                    SettingsValueRow("offline_storage_ebooks", value: size(data.ebooks))
                    SettingsValueRow("offline_storage_comics", value: size(data.comics))
                    SettingsValueRow("offline_storage_audio", value: size(data.audio))
                    if data.partial > 0 { SettingsValueRow("offline_storage_incomplete", value: size(data.partial)) }
                }
                SettingsSection("offline_storage_caches") {
                    cacheRow("offline_storage_covers", .covers, data.covers)
                    cacheRow("offline_storage_navigation", .navigation, data.navigation)
                }
                downloadSection(data)
            } else {
                SettingsLoadingState(title: "common.loading")
            }
        }
        .disabled(busy)
        .overlay { if busy { ProgressView() } }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { revision += 1 } label: { AppToolbarIcon(symbol: "arrow.clockwise") }
                    .accessibilityLabel(Text("common.refresh"))
                    .disabled(busy)
            }
        }
        .task(id: revision) { await reload() }
        .onChange(of: store.copies) { _, _ in if !busy { revision += 1 } }
        .confirmationDialog(pending?.isCache == true ? Text("offline_storage_clear") : Text("downloads.remove.confirm.title"),
                            isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } }),
                            titleVisibility: .visible, presenting: pending) { action in
            Button(role: .destructive) {
                busy = true
                Task { await perform(action) }
            } label: {
                if action.isCache { Text("offline_storage_clear") } else { Text("downloads.remove.action") }
            }
            Button("common.cancel", role: .cancel) {}
        } message: { action in Text(verbatim: message(action)) }
        .alert("offline_storage_incomplete_result", isPresented: $incomplete) { Button("common.ok") {} }
        .accessibilityIdentifier("offline.storage")
    }

    private func size(_ bytes: Int64) -> String {
        bytes.formatted(.byteCount(style: .file).locale(locale))
    }

    private func name(_ group: ErmaoShared.OfflineStorageGroup) -> String {
        group.name.isEmpty ? localizedAppString("offline_storage_unknown", locale: locale) : group.name
    }

    private func cacheRow(_ title: LocalizedStringKey, _ kind: ErmaoShared.OfflineCache, _ bytes: Int64) -> some View {
        Button {
            pending = .cache(kind, bytes)
        } label: {
            HStack {
                SettingsValueRow(title, value: size(bytes))
                Image(systemName: "trash").foregroundStyle(theme.actionAccent)
            }
        }
        .accessibilityHint(Text("offline_storage_clear"))
        .disabled(bytes == 0)
        .buttonStyle(.plain)
    }

    private func downloadSection(_ data: ErmaoShared.OfflineStorage) -> some View {
        let groups: [ErmaoShared.OfflineStorageGroup] = switch grouping {
        case .books: data.books
        case .shelves: data.shelves
        case .libraries: data.libraries
        }
        return SettingsSection("offline_storage_manage") {
            Picker("offline_storage_manage", selection: $grouping) {
                Text("offline_storage_books").tag(Grouping.books)
                Text("offline_storage_shelves").tag(Grouping.shelves)
                Text("offline_storage_libraries").tag(Grouping.libraries)
            }
            .pickerStyle(.segmented)
            Group {
                if groups.isEmpty { Text("offline_storage_empty") } else { Text("offline_storage_description") }
            }
            .appTextStyle(.caption).foregroundStyle(theme.textSecondary)
            ForEach(groups, id: \.key) { entry in
                Button {
                    pending = .downloads(entry)
                } label: {
                    HStack {
                        SettingsValueRow(verbatim: name(entry), value: size(entry.bytes))
                        Image(systemName: "trash").foregroundStyle(theme.actionAccent)
                    }
                }
                .buttonStyle(.plain)
                .accessibilityHint(Text("downloads.remove.action"))
            }
        }
    }

    private func message(_ action: Removal) -> String {
        switch action {
        case let .cache(kind, bytes):
            let key = kind == .covers ? "offline_storage_clear_covers" : "offline_storage_clear_navigation"
            return String(format: localizedAppString(key, locale: locale), locale: locale, size(bytes))
        case let .downloads(group):
            return String(format: localizedAppString("offline_storage_remove", locale: locale), locale: locale,
                          name(group), Int(group.count), size(group.bytes))
        }
    }

    private func reload() async {
        do {
            let updated = try await store.storage(context: context, cache: cache)
            guard !Task.isCancelled, store.isCurrent(context) else { return }
            data = updated
            failed = false
        } catch {
            if !Task.isCancelled { failed = true }
        }
    }

    private func perform(_ action: Removal) async {
        do {
            switch action {
            case let .cache(kind, _):
                try await store.clearCache(kind, context: context, cache: cache)
            case let .downloads(group):
                let complete = try await store.removeStored(group, context: context)
                incomplete = !complete
            }
        } catch { incomplete = true }
        busy = false
        revision += 1
    }
}

private struct AutoDownloadSheet: View {
    let store: DownloadCenterStore
    @EnvironmentObject private var offline: OfflineLibraryStore
    @Environment(\.appTheme) private var theme
    @Environment(\.locale) private var locale
    @ObservedObject private var updates = AppUpdateStore.shared
    @State private var saving = false
    @State private var failed = false
    @State private var custom = ""
    @State private var customRequested = false
    @State private var editing = false
    private let sizes = [0, 1, 5, 10, 20, 50, 100]

    private var limit: Int { updates.downloadLimitGB }

    private var sizeSelection: Binding<Int?> {
        Binding(get: { limit }, set: { size in
            if let size {
                updates.setDownloadLimit(size)
            } else {
                custom = sizes.contains(limit) ? "" : String(limit)
                customRequested = true
            }
        })
    }

    private func sizeLabel(_ size: Int?) -> String {
        guard let size else { return localizedAppString("download_custom", locale: locale) }
        return size == 0 ? localizedAppString("download_unlimited", locale: locale) : "\(size) GB"
    }

    private func modeLabel(_ mode: ErmaoShared.OfflineDownloadMode) -> String {
        let key: String
        switch mode {
        case .current: key = "offline_current"
        case .currentandnext: key = "offline_current_next"
        default: key = "offline_on_demand"
        }
        return localizedAppString(key, locale: locale)
    }

    var body: some View {
        CompactActionSheet(title: Text("download_settings")) {
            PanelGroup {
                SettingsToggleRow("download_wifi", systemImage: "wifi", isOn: Binding(
                    get: { updates.preferences.wifiOnly },
                    set: { updates.set(.wifiOnly, enabled: $0) }
                ))
                .frame(minHeight: SettingsMetrics.rowMinimumHeight)
                hint("download_wifi_hint")
                Divider()
                SettingsChoiceRow(
                    title: localizedAppString("download_limit", locale: locale),
                    systemImage: "internaldrive",
                    options: (sizes.contains(limit) ? sizes : sizes + [limit]).map { Optional($0) } + [nil],
                    selection: sizeSelection,
                    label: sizeLabel,
                    onReturn: {
                        if customRequested {
                            customRequested = false
                            editing = true
                        }
                    }
                )
                .frame(minHeight: SettingsMetrics.rowMinimumHeight)
                hint("download_limit_hint")
                Divider()
                SettingsChoiceRow(
                    title: localizedAppString("offline_downloads", locale: locale),
                    systemImage: "arrow.down.circle",
                    options: [.ondemand, .current, .currentandnext],
                    selection: Binding(get: { offline.downloadMode }, set: setMode),
                    label: modeLabel
                )
                .frame(minHeight: SettingsMetrics.rowMinimumHeight)
                .disabled(saving)
                hint(failed ? "offline_download_save_failed" : "offline_download_explanation")
            }
            .tint(theme.actionAccent)
        }
        .alert("download_custom", isPresented: $editing) {
            TextField("GB", text: $custom).keyboardType(.numberPad)
            Button("common.cancel", role: .cancel) {}
            Button("common.save") { if let size = Int(custom) { updates.setDownloadLimit(size) } }
                .disabled(!(1...(Int.max / 1_000_000_000)).contains(Int(custom) ?? 0))
        }
    }

    private func hint(_ key: LocalizedStringKey) -> some View {
        Text(key).appTextStyle(.caption).foregroundStyle(theme.textSecondary)
            .padding(.leading, SettingsMetrics.separatorLeading)
            .padding(.bottom, .space1)
    }

    private func setMode(_ value: ErmaoShared.OfflineDownloadMode) {
        failed = false
        guard value != offline.downloadMode else { return }
        saving = true
        Task { @MainActor in
            defer { saving = false }
            do {
                try await store.setDownloadMode(value)
            } catch {
                failed = true
            }
        }
    }
}

private struct DownloadedBookView: View {
    @ObservedObject var store: DownloadCenterStore
    let bookID: String
    let openAudio: (ManagedDownloadRecord) -> Void
    let openReader: (ReaderHandoff) -> Void
    @Environment(\.appTheme) private var theme
    @Environment(\.locale) private var locale
    @State private var pendingRemoval: ManagedDownloadRecord?
    @State private var operation: Task<Void, Never>?
    @State private var isActing = false
    @State private var failureCode: String?

    private var book: ManagedDownloadBookGroup? {
        ManagedDownloadGrouping.books(records: store.records.filter { $0.bookID == bookID }, query: "").first
    }

    var body: some View {
        List {
            if let code = failureCode ?? store.storageErrorCode {
                Text(downloadFailureMessage(code)).appTextStyle(.caption).foregroundStyle(.red)
                if store.storageErrorCode != nil { Button("common.retry") { store.reload() } }
            }
            if let book {
                Text([AuthorDisplay.shared.label(author: book.author),
                    String(format: localizedAppString("downloads.resourceCount", locale: locale), locale: locale, book.resources.count)]
                    .filter { !$0.isEmpty }.joined(separator: " · "))
                    .appTextStyle(.label).foregroundStyle(theme.textSecondary)
                    .listRowBackground(theme.canvas)
                ForEach(book.resources) { resource in
                    ForEach(resource.records) { record in resourceRow(record) }
                }
            } else if store.storageErrorCode == nil {
                ContentStatusView(systemImage: "arrow.down.circle", title: "downloads.empty.title", message: "downloads.empty.message")
            }
        }
        .listStyle(.plain).scrollContentBackground(.hidden).appCanvas()
        .navigationTitle(book?.title ?? String(localized: "downloads.title"))
        .navigationBarTitleDisplayMode(.inline).accessibilityIdentifier("downloads.book.screen")
        .task { _ = await store.reloadAndAwait() }
        .onDisappear { operation?.cancel(); operation = nil; isActing = false }
        .confirmationDialog("downloads.remove.confirm.title", isPresented: Binding(
            get: { pendingRemoval != nil }, set: { if !$0 { pendingRemoval = nil } }
        ), titleVisibility: .visible, presenting: pendingRemoval) { record in
            Button("downloads.remove.action", role: .destructive) { pendingRemoval = nil; perform(.remove, record) }
            Button("common.cancel", role: .cancel) { pendingRemoval = nil }
        } message: { _ in Text("downloads.remove.confirm.message") }
    }

    private func resourceRow(_ record: ManagedDownloadRecord) -> some View {
        let resource = DownloadManagementAdapter.catalogResource(record, available: true)
        let projected = store.managementResource(for: record)
        return HStack(spacing: .spaceHalf) {
            Button { perform(.open, record) } label: {
                DownloadResourceContent(title: DownloadManagementPolicy.shared.displayTitle(bookTitle: record.bookTitle, resourceTitle: record.resourceTitle),
                    metadata: [record.format, resource.sizeLabel].compactMap { $0 }.joined(separator: " · "),
                    status: projected.status, progress: record.progress, errorCode: store.catalogRecord(record).stableErrorCode,
                    statusIdentifier: "downloads.status.\(record.id)", accessibilityTitle: record.resourceTitle)
            }
            .buttonStyle(.plain).disabled(isActing || !projected.actions.contains(.open))
            .accessibilityIdentifier("downloads.open.\(record.resourceID)")
            if let action = projected.primaryAction, action != .open {
                Button { perform(action, record) } label: {
                    Image(systemName: downloadActionImage(action))
                        .font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                }
                .buttonStyle(.borderless).foregroundStyle(theme.actionAccent).disabled(isActing)
                .accessibilityLabel(Text(downloadActionLabel(action)))
            }
            if projected.primaryAction == .resume && projected.actions.contains(.pause) {
                Button { perform(.pause, record) } label: {
                    Image(systemName: downloadActionImage(.pause))
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                }
                .buttonStyle(.borderless).foregroundStyle(theme.actionAccent).disabled(isActing)
                .accessibilityLabel(Text(downloadActionLabel(.pause)))
            }
            if projected.actions.contains(.remove) {
                Button(role: .destructive) { pendingRemoval = record } label: {
                    Image(systemName: "trash")
                        .font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                }
                .buttonStyle(.borderless).disabled(isActing)
                .accessibilityLabel(Text("downloads.remove.action"))
            }
        }
        .foregroundStyle(theme.textSecondary)
        .listRowInsets(EdgeInsets(top: .space1, leading: .space2, bottom: .space1, trailing: .space2))
        .listRowBackground(theme.canvas)
    }

    private func perform(_ action: DownloadManagementAction, _ record: ManagedDownloadRecord) {
        guard !isActing else { return }
        isActing = true
        failureCode = nil
        operation = Task { @MainActor in
            defer { isActing = false; operation = nil }
            if action == .open {
                guard await store.reloadAndAwait(expectedNamespace: record.namespace),
                      let handoff = await store.verifiedReaderHandoff(resourceID: record.resourceID, assetID: record.assetID, expectedNamespace: record.namespace),
                      !Task.isCancelled else {
                    if !Task.isCancelled { failureCode = "DOWNLOAD_LOCAL_FILE_INVALID" }
                    return
                }
                if handoff.readerType == .audio, let latest = store.record(for: record.resourceID, assetID: handoff.assetID) {
                    openAudio(latest)
                } else { openReader(handoff) }
                return
            }
            let results: [DownloadManagementResult]
            if action == .remove {
                results = [await store.removeAndAwait(record)]
            } else {
                results = await store.executeManagement(action: action, selectedResourceIDs: [record.resourceID],
                    resources: [DownloadManagementAdapter.catalogResource(record, available: true)], expectedNamespace: record.namespace)
            }
            guard !Task.isCancelled else { return }
            failureCode = results.first(where: { $0.outcome == .failed })?.failureCode
        }
    }
}

/// Download row typography, metadata and progress shared with the detail download sheet.
struct DownloadResourceContent: View {
    let title: String
    let metadata: String
    let status: DownloadManagementStatus
    let progress: Double?
    let errorCode: String?
    let statusIdentifier: String
    var accessibilityTitle: String? = nil
    @Environment(\.appTheme) private var theme
    @Environment(\.locale) private var locale

    var body: some View {
        VStack(alignment: .leading, spacing: .spaceHalf) {
            Text(verbatim: title)
                .accessibilityLabel(Text(verbatim: accessibilityTitle ?? title))
                .appTextStyle(.callout)
                .foregroundStyle(theme.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline, spacing: .spaceHalf) {
                    Text(metadata).fixedSize()
                    Text("·")
                    statusLabel.fixedSize()
                }
                VStack(alignment: .leading, spacing: .spaceHalf) { Text(metadata); statusLabel }
            }
            .appTextStyle(.caption).foregroundStyle(theme.textSecondary)
            if (status == .downloading || status == .paused), let progress {
                ProgressView(value: progress).tint(theme.actionAccent)
            }
            if [.failedretryable, .failedterminal, .invalidlocal].contains(status), let errorCode {
                Text(downloadFailureMessage(errorCode)).appTextStyle(.caption).foregroundStyle(.red)
            }
        }
        .frame(maxWidth: .infinity, minHeight: CGFloat.iosMinimumTouchTarget + .spaceHalf, alignment: .leading)
    }

    private var statusLabel: some View {
        HStack(alignment: .firstTextBaseline, spacing: .spaceHalf) {
            Text(downloadStatusText(status: status, progress: progress, locale: locale, reason: errorCode))
            if status == .completed {
                Image(systemName: "checkmark")
                    .font(.system(size: CGFloat(PanelMetrics.settingCheckSize))).foregroundStyle(theme.actionAccent)
            }
        }.accessibilityIdentifier(statusIdentifier)
    }
}

func downloadStatusText(status: DownloadManagementStatus, progress: Double?, locale: Locale, reason: String? = nil) -> String {
    let key: String
    switch status {
    case .notdownloaded: key = "work.downloadManagement.status.notDownloaded"
    case .queued: key = "work.downloadManagement.status.queued"
    case .downloading: key = "work.downloadManagement.status.downloading"
    case .paused where reason == "DOWNLOAD_WAITING_WIFI": key = "download_wait_wifi"
    case .paused where reason == "DOWNLOAD_LIMIT_REACHED": key = "download_limit_reached"
    case .paused: key = "work.downloadManagement.status.paused"
    case .completed: key = "work.downloadManagement.status.completed"
    case .invalidlocal: key = "work.downloadManagement.status.invalidLocal"
    case .failedretryable: key = "work.downloadManagement.status.failedRetryable"
    case .failedterminal: key = "work.downloadManagement.status.failedTerminal"
    default: key = "work.downloadManagement.status.unavailable"
    }
    let label = localizedAppString(key, locale: locale)
    guard (status == .downloading || status == .paused), let progress else { return label }
    return "\(label) · \(progress.formatted(.percent.precision(.fractionLength(0)).locale(locale)))"
}

func downloadActionImage(_ action: DownloadManagementAction) -> String {
    switch action {
    case .download: "arrow.down.to.line"
    case .pause: "pause.circle"
    case .resume: "play.circle"
    case .retry: "arrow.clockwise"
    case .remove: "trash"
    case .open: "arrow.up.right.square"
    default: "ellipsis"
    }
}

func downloadActionLabel(_ action: DownloadManagementAction) -> LocalizedStringKey {
    switch action {
    case .pause: "work.downloadManagement.pause"
    case .resume: "work.downloadManagement.resume"
    case .retry: "work.downloadManagement.retry"
    case .remove: "work.downloadManagement.remove"
    case .download: "work.downloadManagement.download"
    default: "work.downloadManagement.open"
    }
}

func downloadFailureMessage(_ code: String?) -> LocalizedStringKey {
    switch code {
    case "DOWNLOAD_UNAUTHORIZED": "downloads.error.unauthorized"
    case "DOWNLOAD_CONTENT_UNAVAILABLE": "downloads.error.inaccessible"
    case "DOWNLOAD_INSUFFICIENT_SPACE": "downloads.error.space"
    case "ASSET_VERSION_CHANGED": "reader.error.PUBLICATION_CHANGED"
    case "OFFLINE_UPDATE_NEEDED": "offline_update_hint"
    case "DOWNLOAD_INVALID_RESPONSE", "DOWNLOAD_LOCAL_FILE_INVALID": "downloads.error.invalid"
    case "DOWNLOAD_TRANSPORT_UNAVAILABLE": "downloads.error.transportUnavailable"
    case "DOWNLOAD_USAGE_FAILED", "DOWNLOAD_MANIFEST_READ_FAILED", "DOWNLOAD_MANIFEST_WRITE_FAILED", "DOWNLOAD_REMOVE_FAILED": "downloads.error.storage"
    default: "downloads.error.generic"
    }
}
