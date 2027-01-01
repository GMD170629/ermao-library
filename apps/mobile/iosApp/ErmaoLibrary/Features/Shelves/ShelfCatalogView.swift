@preconcurrency import ErmaoShared
import SwiftUI

struct ShelfCatalogView: View {
    let context: ContentRequestContext
    let contentClient: any ContentClient
    let cache: AuthenticatedCoverCache
    let shelfID: String?
    let membershipRevision: Int
    let onBookAdded: @MainActor () -> Void
    let onUnauthorized: @MainActor () -> Void
    @State private var pickingBook = false
    @State private var selectedBookID: String?
    private var addingBook: Bool { selectedBookID != nil }
    @State private var addFailed = false
    let openShelf: (String) -> Void
    let openBook: (String) -> Void
    @StateObject private var store: ShelfCatalogStore
    @State private var presentsCreate = false
    @State private var createdID: String?
    @State private var action: Task<Void, Never>?
    @Environment(\.managementRevision) private var managementRevision
    @Environment(\.appTheme) private var theme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    init(context: ContentRequestContext, client: any ShelfCatalogClient, contentClient: any ContentClient,
         cache: AuthenticatedCoverCache, shelfID: String? = nil, membershipRevision: Int,
         onBookAdded: @escaping @MainActor () -> Void,
         onUnauthorized: @escaping @MainActor () -> Void,
         openShelf: @escaping (String) -> Void, openBook: @escaping (String) -> Void) {
        self.context = context; self.contentClient = contentClient; self.cache = cache; self.shelfID = shelfID
        self.membershipRevision = membershipRevision
        self.onBookAdded = onBookAdded
        self.onUnauthorized = onUnauthorized
        self.openShelf = openShelf; self.openBook = openBook
        _store = StateObject(wrappedValue: ShelfCatalogStore(
            context: context, client: client, shelfID: shelfID,
            preferences: shelfID.map { BookDisplayPreferences(context: context, shelfID: $0) },
            onUnauthorized: onUnauthorized
        ))
    }

    private var showsShelves: Bool { shelfID == nil || store.detail?.shelf.kind == .collection }

    var body: some View {
        searchableContent
            .navigationTitle(store.detail.map { Text($0.shelf.name) } ?? Text("tab.shelves"))
            .navigationBarTitleDisplayMode(.inline)
            .accessibilityIdentifier(shelfID == nil ? "shelves.root" : "shelves.detail")
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    if shelfID == nil {
                        Button {
                            store.clearCreationError(); presentsCreate = true
                        } label: {
                            AppToolbarIcon(symbol: "plus")
                        }
                        .accessibilityLabel(Text("shelves.create"))
                        .accessibilityIdentifier("shelves.create")
                        .disabled(!isReady || store.refreshing)
                    } else {
                        HStack(spacing: 0) {
                            if store.detail?.shelf.kind == .standard {
                                Button {
                                    addFailed = false
                                    pickingBook = true
                                } label: {
                                    AppToolbarIcon(symbol: "plus")
                                }
                                .accessibilityLabel(Text("shelves.addBook"))
                                .accessibilityIdentifier("shelves.addBook")
                            }
                            if let detail = store.detail, detail.shelf.kind != .collection {
                                BookDisplayButton(sort: store.sort, mode: store.viewMode, status: store.status,
                                                  chooseSort: chooseSort, chooseMode: store.chooseViewMode,
                                                  applyStatus: applyStatus, isShelf: true)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .sheet(isPresented: $pickingBook) {
                VStack(spacing: .space1) {
                    if addFailed {
                        Text("work.shelf.saveFailed").appTextStyle(.label).foregroundStyle(theme.danger)
                    }
                    LibraryView(
                        context: context, client: contentClient, cache: cache, pickingBook: true,
                        onUnauthorized: onUnauthorized, openWork: { selectedBookID = $0 }, openFacet: { _, _ in }
                    )
                    .disabled(addingBook)
                    .overlay { if addingBook { ProgressView() } }
                }
                .appActionSheet(Text("shelves.addBook"), onClose: { if !addingBook { pickingBook = false } })
                .interactiveDismissDisabled(addingBook)
                .task(id: selectedBookID) {
                    guard let selectedBookID else { return }
                    await addBook(selectedBookID)
                }
            }
            .sheet(isPresented: $presentsCreate, onDismiss: {
                if let id = createdID {
                    createdID = nil
                    openShelf(id)
                }
            }) {
                ShelfCreateView(store: store) { id in
                    createdID = id
                    presentsCreate = false
                }
            }
            .appCanvas()
            .onChange(of: managementRevision) { _, _ in refresh() }
            .task(id: membershipRevision) { await store.loadIfNeeded(membershipRevision: membershipRevision) }
            .onDisappear { action?.cancel(); action = nil }
    }

    private var isReady: Bool { if case .ready = store.state { return true }; return false }

    @ViewBuilder private var searchableContent: some View {
        if showsShelves {
            scrollContent.appSearch(
                text: $store.query,
                prompt: Text(shelfID == nil ? "shelves.search" : "shelves.search.collection")
            )
        } else { scrollContent }
    }

    private var scrollContent: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                if shelfID == nil {
                    PanelSegments(palette: theme) {
                        shelfTab(.all, "shelves.all", "square.grid.2x2")
                        shelfTab(.shelves, "tab.shelves", "books.vertical")
                        shelfTab(.collections, "shelves.collections", "folder")
                    }
                    .padding(.vertical, .space1)
                } else if let detail = store.detail {
                    HStack(spacing: .space1) {
                        if !store.replacingBooks {
                            ShelfCountLabel(shelf: detail.shelf)
                                .appTextStyle(.label).foregroundStyle(theme.textSecondary)
                        }
                        Spacer(minLength: .spaceHalf)
                        ShelfOfflineAction(context: context, id: detail.shelf.id)
                        if let status = store.status, detail.shelf.kind != .collection {
                            ReadingStatusFilter(status: status) { applyStatus(nil) }
                        }
                    }
                    .padding(.vertical, .spaceHalf)
                    .frame(minHeight: CGFloat(PanelMetrics.settingRowHeight))
                }
                Divider().overlay(theme.divider)
                resultContent
            }
            .padding(.horizontal, .space2)
            .padding(.bottom, .space4)
        }
        .refreshable { await refreshCatalog() }
    }

    @ViewBuilder private var resultContent: some View {
        switch store.state {
        case .loading:
            ProgressView().frame(maxWidth: .infinity).padding(.vertical, .space4)
                .accessibilityLabel(Text("common.loading"))
        case .failed(let error):
            ContentStatusView(
                systemImage: error == .inaccessible ? "lock" : "wifi.exclamationmark",
                title: error == .inaccessible ? "shelves.inaccessible" : "shelves.error",
                message: "shelves.error.message", actionTitle: "common.retry", action: refresh
            )
        case .ready(let catalog, let detail):
            if showsShelves {
                let visible = store.visibleShelves
                if visible.isEmpty {
                    ContentStatusView(systemImage: "books.vertical",
                        title: store.query.isEmpty ? "shelves.empty" : "shelves.noResults",
                        message: store.query.isEmpty ? "shelves.empty.message" : "shelves.noResults.message")
                }
                ForEach(visible) { shelf in
                    Button { openShelf(shelf.id) } label: {
                        shelfRow(shelf, catalog: catalog)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("shelf.row.\(shelf.id)")
                    Divider().overlay(theme.divider)
                }
            } else if store.replacingBooks {
                ProgressView().frame(maxWidth: .infinity).padding(.vertical, .space4)
                    .accessibilityLabel(Text("common.loading"))
            } else if let detail {
                if detail.shelf.books.isEmpty {
                    if store.status != nil {
                        ContentStatusView(systemImage: "book.closed", title: "books.status.empty", message: "books.status.clearHint",
                                          actionTitle: "library.filter.clearApplied", action: { applyStatus(nil) })
                    } else {
                        ContentStatusView(systemImage: "book.closed", title: "shelves.empty.books", message: "shelves.empty.books.message")
                    }
                } else {
                    let books = detail.shelf.books.map(\.book)
                    if store.viewMode == .list || dynamicTypeSize.isAccessibilitySize {
                        WorkList(works: books, context: context, client: contentClient, cache: cache,
                                 onSelect: openBook, coverWidth: 64, titleLines: 3, rowSpacing: .space2)
                    } else {
                        WorkGrid(works: books, context: context, client: contentClient, cache: cache,
                                 columns: dynamicTypeSize >= .xxLarge ? 2 : 3, onSelect: openBook)
                            .padding(.top, .space2)
                    }
                }
                if detail.page < detail.totalPages {
                    PrimaryActionButton(store.paginationFailed ? "shelves.loadMore.retry" : "shelves.loadMore",
                                        systemImage: store.paginationFailed ? "arrow.clockwise" : "arrow.down",
                                        isWorking: store.refreshing || store.loadingMore) {
                        action?.cancel()
                        action = Task { await store.loadMore() }
                    }
                    .padding(.top, .space2)
                    .accessibilityIdentifier("shelves.loadMore")
                }
            }
        }
    }

    private func shelfRow(_ shelf: ShelfCatalogItem, catalog: [ShelfCatalogItem]) -> some View {
        HStack(spacing: .space1Half) {
            VStack(alignment: .leading, spacing: .space1) {
                Text(shelf.name).appTextStyle(.callout).foregroundStyle(theme.textPrimary).lineLimit(3)
                ShelfCountLabel(shelf: shelf).appTextStyle(.caption).foregroundStyle(theme.textSecondary)
                if shelf.kind == .smart {
                    if let description = shelf.description, !description.isEmpty {
                        Text(description).appTextStyle(.label).foregroundStyle(theme.textSecondary).lineLimit(2)
                    } else if shelf.rulesSupported {
                        Text("shelves.smart.hint")
                            .appTextStyle(.label).foregroundStyle(theme.textSecondary).lineLimit(2)
                    }
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
            HStack(spacing: .space1) {
                ForEach(Array(shelfPreview(shelf, catalog: catalog).prefix(dynamicTypeSize >= .xxLarge ? 1 : 3))) { book in
                    cover(book).frame(width: 52)
                }
            }.accessibilityHidden(true)
            chevron
        }
        .padding(.vertical, .space2)
        .frame(minHeight: .iosMinimumTouchTarget)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }

    private var chevron: some View {
        Image(systemName: "chevron.forward").font(.system(size: CGFloat(PanelMetrics.settingChevronSize))).foregroundStyle(theme.textSecondary).accessibilityHidden(true)
    }

    private func cover(_ book: ShelfPreview) -> some View {
        BookCoverView(reference: book.cover, title: book.title, context: context, client: contentClient, cache: cache, progress: book.progress)
            .id("\(context.namespaceKey)|\(book.id)|\(book.cover?.path ?? "")")
    }

    private func shelfTab(_ value: ShelfCatalogScope, _ title: LocalizedStringKey, _ image: String) -> some View {
        PanelTab(title: title, symbol: image, selected: store.scope == value, palette: theme) {
            store.scope = value
        }
        .accessibilityIdentifier("shelves.scope.\(value.rawValue)")
    }

    private func chooseSort(_ sort: LibrarySort?) {
        guard sort != store.sort else { return }
        action?.cancel()
        action = Task { await store.chooseSort(sort) }
    }

    private func applyStatus(_ status: LibraryReadingStatus?) {
        guard status != store.status else { return }
        action?.cancel()
        action = Task { await store.applyStatus(status) }
    }

    private func addBook(_ bookID: String) async {
        addFailed = false
        defer { selectedBookID = nil }
        do {
            try await store.addBook(bookID)
            guard !Task.isCancelled else { return }
            pickingBook = false
            onBookAdded()
        } catch {
            guard !Task.isCancelled else { return }
            if error as? ContentClientError == .unauthorized { onUnauthorized() }
            else { addFailed = true }
        }
    }

    private func refresh() {
        action?.cancel()
        action = Task { await refreshCatalog() }
    }

    private func refreshCatalog() async {
        if !ContentUITestFixture.isEnabled { OfflineServices.shared.library.refresh() }
        await store.refresh()
    }
}

private struct ShelfCountLabel: View {
    let shelf: ShelfCatalogItem
    @Environment(\.locale) private var locale
    var body: some View {
        Text(String(format: String(localized: String.LocalizationValue(key), locale: locale), locale: locale,
                    shelf.count.formatted(.number.locale(locale))))
    }
    private var key: String {
        switch shelf.kind {
        case .standard: "shelves.count.books"
        case .smart: "shelves.count.smart"
        case .collection: "shelves.count.collection"
        }
    }
}

private struct ShelfCreateView: View {
    private enum Field: Hashable { case name, description }
    @ObservedObject var store: ShelfCatalogStore
    let onCreated: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appTheme) private var theme
    @Environment(\.locale) private var locale
    @State private var draft = ShelfCreateDraft()
    @State private var submission: Task<Void, Never>?
    @State private var choosingMembers = false
    @AccessibilityFocusState private var membersFocused: Bool
    @State private var restoreField: Field?
    @FocusState private var focusedField: Field?

    private var creating: Bool { store.creation == .saving || submission != nil }
    private var title: LocalizedStringKey { draft.isCollection ? "shelves.new.collection" : "shelves.new.shelf" }

    var body: some View {
        CompactActionSheet(title: Text(title), onClose: { if !creating { dismiss() } }) {
            PanelSegments(palette: theme) {
                PanelTab(title: "shelves.kind.shelf", symbol: "books.vertical", selected: !draft.isCollection,
                         palette: theme) { draft.isCollection = false }
                    .accessibilityIdentifier("shelves.create.shelf")
                PanelTab(title: "shelves.kind.collection", symbol: "folder", selected: draft.isCollection,
                         palette: theme) { draft.isCollection = true }
                    .accessibilityIdentifier("shelves.create.collection")
            }
            .disabled(creating)
            PanelGroup {
                SettingsTextInputRow("shelves.name", systemImage: "textformat") {
                    TextField("shelves.name", text: $draft.name, prompt: Text("common.required"))
                        .accessibilityLabel(Text("shelves.name"))
                        .focused($focusedField, equals: .name).submitLabel(.next)
                        .onSubmit { focusedField = .description }
                        .accessibilityIdentifier("shelves.create.name")
                }
                .padding(.vertical, .spaceHalf)
                Divider().padding(.leading, SettingsMetrics.separatorLeading)
                SettingsTextInputRow("shelves.description", systemImage: "text.alignleft") {
                    TextField("shelves.description", text: $draft.description,
                              prompt: Text("settings.field.optional"), axis: .vertical)
                        .accessibilityLabel(Text("shelves.description"))
                        .focused($focusedField, equals: .description).lineLimit(1...6)
                        .accessibilityIdentifier("shelves.create.description")
                }
                .padding(.vertical, .spaceHalf)
            }
            .disabled(creating)
            if draft.isCollection {
                PanelGroup {
                    SettingsNavigationRow("shelves.chooseMembers", status: selectedCount, systemImage: "books.vertical") {
                        restoreField = focusedField
                        focusedField = nil
                        choosingMembers = true
                    }
                    .padding(.vertical, .spaceHalf)
                    .accessibilityFocused($membersFocused)
                    .accessibilityIdentifier("shelves.members.open")
                }
                .disabled(creating)
            }
            if store.creation == .failed {
                Text("shelves.create.failed").appTextStyle(.label).foregroundStyle(theme.danger)
            }
            PrimaryActionButton(draft.isCollection ? "shelves.create.collection" : "shelves.create.shelf",
                                systemImage: "plus", isWorking: creating, isDisabled: !draft.isValid) {
                guard !creating else { return }
                let input = draft
                submission = Task { @MainActor in
                    defer { submission = nil }
                    if let id = await store.create(input), !Task.isCancelled { onCreated(id) }
                }
            }
            .accessibilityIdentifier("shelves.create.submit")
        }
        .sheet(isPresented: $choosingMembers, onDismiss: {
            focusedField = restoreField
            if restoreField == nil { membersFocused = true }
            restoreField = nil
        }) {
            ShelfMembersView(catalog: store.catalog, selected: $draft.memberIDs)
        }
        .interactiveDismissDisabled(creating)
        .onDisappear { submission?.cancel(); submission = nil }
    }

    private var selectedCount: String {
        String(format: String(localized: "shelves.members.count", locale: locale), locale: locale,
               draft.memberIDs.count.formatted(.number.locale(locale)))
    }
}

private struct ShelfMembersView: View {
    let catalog: [ShelfCatalogItem]
    @Binding var selected: Set<String>
    @Environment(\.locale) private var locale
    @Environment(\.appTheme) private var theme
    @State private var query = ""
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 0) {
            PanelSearchField(prompt: Text("shelves.members.search"), text: $query)
                .padding(.horizontal, .space2).padding(.top, .space1)
            HStack(spacing: .space1) {
                Text("shelves.members.available")
                Spacer(minLength: 0)
                Text(String(format: String(localized: "shelves.members.count", locale: locale), locale: locale,
                            selected.count.formatted(.number.locale(locale))))
            }
            .appTextStyle(.label).foregroundStyle(theme.textSecondary)
            .padding(.horizontal, .space3).padding(.top, .space1)
            AppGroupedList {
                let choices = filteredShelves(catalog, scope: .shelves, query: query, collectionID: nil)
                if choices.isEmpty {
                    Text(query.isEmpty ? "shelves.empty" : "shelves.noResults").appTextStyle(.label)
                }
                ForEach(choices) { shelf in
                    AppSelectionRow(Text(verbatim: shelf.name), systemImage: shelf.kind == .smart ? "wand.and.stars" : "books.vertical",
                                    multiple: true, selected: selected.contains(shelf.id)) {
                        if !selected.insert(shelf.id).inserted { selected.remove(shelf.id) }
                    }
                    .listRowInsets(SettingsMetrics.rowInsets)
                    .accessibilityIdentifier("shelves.member.\(shelf.id)")
                }
            }
        }
        .safeAreaInset(edge: .bottom) {
            PrimaryActionButton("common.done", systemImage: "checkmark") { dismiss() }
                .padding(.horizontal, .space2).padding(.vertical, .space1)
        }
        .appActionSheet(Text("shelves.chooseMembers"))
        .presentationDetents([.medium, .large])
    }
}

private struct ShelfOfflineAction: View {
    let context: ContentRequestContext
    let id: String
    @Environment(\.offlineArtwork) private var artwork
    @Environment(\.locale) private var locale
    @Environment(\.appTheme) private var theme
    @State private var summary: ErmaoShared.OfflineShelfSummary?
    @State private var showing = false
    @State private var saving = false
    @State private var notice: LocalizedStringKey?

    var body: some View {
        HStack(spacing: .spaceHalf) {
            if let summary {
                Button {
                    notice = nil
                    showing = true
                } label: {
                    AppToolbarIcon(symbol: summary.enabled ? "arrow.triangle.2.circlepath" : "arrow.down.circle")
                }
                .accessibilityLabel(Text("offline_shelf_title"))
                .accessibilityIdentifier("shelf.offline")
                .sheet(isPresented: $showing) {
                    CompactActionSheet(title: Text("offline_shelf_title")) {
                        if let current = self.summary { sheet(current) }
                    }
                }
                if summary.enabled || summary.downloaded > 0 {
                    Text(verbatim: "\(summary.downloaded)/\(summary.total)")
                        .monospacedDigit().appTextStyle(.label).foregroundStyle(theme.textSecondary)
                }
            } else {
                Color.clear.frame(width: 0, height: 0)
            }
        }
        .task(id: artwork) {
            guard !ContentUITestFixture.isEnabled else { return }
            do {
                let current = try await OfflineServices.shared.library.shelfSummary(
                    namespace: context.sharedContentContext.namespace_, id: id
                )
                if !Task.isCancelled { summary = current }
            } catch {
                if !Task.isCancelled { notice = "offline_shelf_switch_error" }
            }
        }
    }

    @ViewBuilder private func sheet(_ info: ErmaoShared.OfflineShelfSummary) -> some View {
        Text(verbatim: String(
            format: localizedAppString("offline_shelf_progress", locale: locale), locale: locale,
            Int(info.downloaded), Int(info.total)
        )).appTextStyle(.headline)
        PanelGroup {
            SettingsToggleRow(
                verbatim: localizedAppString("offline_shelf_keep", locale: locale),
                subtitle: localizedAppString("offline_shelf_rules", locale: locale),
                systemImage: "arrow.triangle.2.circlepath", isOn: Binding(
                    get: { info.enabled }, set: { submit(keep: $0) }
                )
            ).accessibilityIdentifier("shelf.keep")
            Divider()
            SettingsActionRow("offline_shelf_once", systemImage: "arrow.down.circle") {
                submit(keep: nil)
            }.disabled(!info.canRequest).accessibilityIdentifier("shelf.once")
        }
        .disabled(saving)
        Text("offline_shelf_once_hint").appTextStyle(.label).foregroundStyle(theme.textSecondary)
        if info.excluded > 0 {
            Text(verbatim: String(format: localizedAppString("offline_shelf_removed", locale: locale),
                                  locale: locale, Int(info.excluded))).appTextStyle(.label)
        }
        if info.paused + info.failed > 0 {
            Text(verbatim: String(format: localizedAppString("offline_shelf_problems", locale: locale),
                                  locale: locale, Int(info.paused), Int(info.failed))).appTextStyle(.label)
        }
        if artwork.offline && info.awaitingDownload {
            Text("offline_shelf_wait").appTextStyle(.label)
        }
        if let notice { Text(notice).appTextStyle(.label) }
    }

    private func submit(keep: Bool?) {
        guard !saving else { return }
        saving = true
        notice = nil
        Task { @MainActor in
            defer { saving = false }
            do {
                let library = OfflineServices.shared.library
                let namespace = context.sharedContentContext.namespace_
                if let keep {
                    try await library.keepShelf(namespace: namespace, id: id, enabled: keep)
                } else {
                    try await library.downloadShelfOnce(namespace: namespace, id: id)
                    if !artwork.offline { notice = "offline_shelf_saved" }
                }
                summary = try await library.shelfSummary(namespace: namespace, id: id)
            } catch {
                notice = "offline_shelf_switch_error"
            }
        }
    }
}
