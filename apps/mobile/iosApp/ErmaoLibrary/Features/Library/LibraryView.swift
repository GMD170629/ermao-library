import SwiftUI

struct LibraryView: View {
    let context: ContentRequestContext
    let client: any ContentClient
    let cache: AuthenticatedCoverCache
    let openWork: (String) -> Void
    let openFacet: (FacetKind, String) -> Void

    @StateObject private var store: LibraryStore
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.locale) private var locale
    @Environment(\.managementRevision) private var managementRevision
    @Environment(\.appTheme) private var theme
    @State private var presentsFilter = false
    @State private var pendingFilters: LibraryFilters?
    @AccessibilityFocusState private var moreButtonFocused: Bool

    init(
        context: ContentRequestContext,
        client: any ContentClient,
        cache: AuthenticatedCoverCache,
        onUnauthorized: @escaping @MainActor () -> Void,
        openWork: @escaping (String) -> Void,
        openFacet: @escaping (FacetKind, String) -> Void
    ) {
        self.context = context
        self.client = client
        self.cache = cache
        self.openWork = openWork
        self.openFacet = openFacet
        _store = StateObject(
            wrappedValue: LibraryStore(
                context: context,
                client: client,
                onUnauthorized: onUnauthorized
            )
        )
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: .space2) {
                if store.selectedScope == .books && !usesLibraryMenu { scopePicker }
                resultsHeader
                resultContent
            }
            .padding(.horizontal, .space2)
            .padding(.bottom, .space4)
        }
        .refreshable { await store.refresh() }
        .navigationTitle("tab.library")
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityIdentifier("library.screen")
        .appSearch(
            text: Binding(
                get: { store.current.query },
                set: { value in store.setQuery(value) }
            ),
            prompt: Text(searchPrompt)
        )
        .toolbar { libraryToolbar }
        .sheet(isPresented: $presentsFilter, onDismiss: {
            if let pendingFilters {
                self.pendingFilters = nil
                store.applyFilters(pendingFilters)
            }
            moreButtonFocused = true
        }) {
            LibraryFilterSheet(applied: store.current.filters) { pendingFilters = $0 }
                .presentationDetents(dynamicTypeSize.isAccessibilitySize ? [.large] : [.medium, .large])
        }
        .appCanvas()
        .onChange(of: managementRevision, initial: true) { _, _ in guard managementRevision > 0 else { return }; store.refreshAfterManagement() }
        .task {
            store.reloadIfNeeded()
            await store.loadLibraryOptionsIfNeeded()
        }
    }

    private var searchPrompt: LocalizedStringKey {
        switch store.selectedScope {
        case .books: "library.search.works"
        case .series: "library.search.series"
        case .authors: "library.search.authors"
        }
    }

    private var usesLibraryMenu: Bool {
        dynamicTypeSize.isAccessibilitySize || store.libraryOptions.count > 3
    }

    private var scopePicker: some View {
        libraryPicker.pickerStyle(.segmented)
    }

    private var libraryPicker: some View {
        Picker("library.scope.accessibility", selection: Binding(
            get: { store.selectedLibraryID },
            set: { store.selectLibrary($0) }
        )) {
            Text("library.scope.works").tag(String?.none)
            ForEach(store.libraryOptions) { option in
                Text(option.name).tag(Optional(option.id))
            }
        }
        .accessibilityIdentifier("library.sourcePicker")
    }

    @ViewBuilder
    private var resultsHeader: some View {
        VStack(alignment: .leading, spacing: .space1) {
            HStack(spacing: .space1) {
                if store.selectedScope == .books && usesLibraryMenu {
                    libraryPicker.pickerStyle(.menu).frame(minHeight: .iosMinimumTouchTarget)
                }
                if case .ready(_, let total) = store.current.results {
                    Text(
                        String(
                            format: String(localized: countFormat, locale: locale),
                            locale: locale,
                            total
                        )
                    )
                        .appTextStyle(.label)
                        .foregroundStyle(theme.textSecondary)
                }
                Spacer()
            }

            if store.selectedScope == .books, !store.current.filters.isEmpty {
                VStack(alignment: .leading, spacing: .spaceHalf) {
                    ForEach(activeReadingFilters, id: \.self) { readingStatus in
                        appliedFilterButton(readingStatus.localizedTitle) {
                            store.removeReadingFilter(readingStatus)
                        }
                    }
                }
            }

        }
    }

    private var countFormat: String.LocalizationValue {
        switch store.selectedScope {
        case .books: "library.results.works.format"
        case .series: "library.results.series.format"
        case .authors: "library.results.authors.format"
        }
    }

    private var activeReadingFilters: [LibraryReadingStatus] {
        [LibraryReadingStatus.unread, .reading, .finished].filter { store.current.filters.readingStatus == $0 }
    }

    private func appliedFilterButton(_ title: String, remove: @escaping () -> Void) -> some View {
        Button(action: remove) {
            HStack(spacing: .space1) {
                Text(title)
                    .appTextStyle(.label)
                    .fixedSize(horizontal: false, vertical: true)
                Image(systemName: "xmark")
                    .font(.caption.weight(.semibold))
                    .accessibilityHidden(true)
            }
            .foregroundStyle(theme.actionAccent)
            .frame(minHeight: .iosMinimumTouchTarget)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(
            Text(String(format: String(localized: "library.filter.remove.format"), locale: .current, title))
        )
    }

    @ViewBuilder
    private var resultContent: some View {
        switch store.current.results {
        case .idle, .loading:
            HStack { Spacer(); ProgressView(); Spacer() }.frame(minHeight: 360)
        case .failure:
            ContentStatusView(
                systemImage: "wifi.exclamationmark",
                title: "library.error.title",
                message: "library.error.message",
                actionTitle: "common.retry",
                action: store.reload
            )
            .frame(minHeight: 360)
        case .permissionRevalidating:
            ContentStatusView(
                systemImage: "lock.shield",
                title: "library.permission.revalidating.title",
                message: "library.permission.revalidating.message"
            )
            .overlay(alignment: .top) { ProgressView().padding(.top, .space2) }
            .frame(minHeight: 360)
        case .inaccessible:
            ContentStatusView(
                systemImage: "eye.slash",
                title: "content.inaccessible.title",
                message: "content.inaccessible.message"
            )
            .frame(minHeight: 360)
        case .empty:
            emptyResultsView
        case .ready(let items, _):
            if store.selectedScope == .books {
                worksContent(items.compactMap(\.book))
            } else {
                groupingContent(items.compactMap(\.grouping))
            }
            PaginationStatusView(
                isLoading: store.current.isLoadingNextPage,
                hasError: store.current.hasPaginationError,
                retry: store.retryNextPage
            )
        }
    }

    @ViewBuilder
    private var emptyResultsView: some View {
        if store.current.query.isEmpty {
            ContentStatusView(
                systemImage: "book.closed",
                title: emptyTitle,
                message: "library.empty.message"
            )
            .frame(minHeight: 360)
        } else {
            ContentStatusView(
                systemImage: "book.closed",
                title: emptyTitle,
                message: "library.empty.message",
                actionTitle: "library.search.clear",
                action: store.clearSearch
            )
            .frame(minHeight: 360)
        }
    }

    private var emptyTitle: LocalizedStringKey {
        switch store.selectedScope {
        case .books: "library.empty.works.title"
        case .series: "library.empty.series.title"
        case .authors: "library.empty.authors.title"
        }
    }

    @ViewBuilder
    private func worksContent(_ works: [BookCard]) -> some View {
        if store.current.viewMode == .list || dynamicTypeSize.isAccessibilitySize {
            WorkList(
                works: works,
                context: context,
                client: client,
                cache: cache,
                onSelect: openWork,
                onAppearWork: appeared
            )
        } else {
            WorkGrid(
                works: works,
                context: context,
                client: client,
                cache: cache,
                columns: dynamicTypeSize >= .xxLarge ? 2 : 3,
                onSelect: openWork,
                onAppearWork: { appeared("work:\($0)") }
            )
        }
    }

    private func groupingContent(_ groups: [LibraryGrouping]) -> some View {
        LazyVStack(spacing: 0) {
            ForEach(groups) { group in
                Button {
                    openFacet(group.kind, group.id)
                } label: {
                    HStack(spacing: .space2) {
                        GroupingCoverStackView(
                            works: group.representativeBooks,
                            context: context,
                            client: client,
                            cache: cache,
                            isCompact: dynamicTypeSize >= .xxLarge
                        )
                        VStack(alignment: .leading, spacing: .spaceHalf) {
                            Text(group.name)
                                .appTextStyle(.headline)
                                .foregroundStyle(theme.textPrimary)
                                .lineLimit(2)
                            Text(groupSummary(group))
                                .appTextStyle(.label)
                                .foregroundStyle(theme.textSecondary)
                                .lineLimit(2)
                        }
                        Spacer(minLength: 0)
                        Image(systemName: "chevron.forward")
                            .foregroundStyle(theme.textTertiary)
                            .accessibilityHidden(true)
                    }
                    .padding(.vertical, .space1Half)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityIdentifier("facet.\(group.kind.rawValue.lowercased()).\(group.id)")
                .id("group:\(group.id)")
                .onAppear { appeared("group:\(group.id)") }
                Divider()
            }
        }
    }

    private func groupSummary(_ group: LibraryGrouping) -> String {
        if group.kind == .author {
            return String(
                format: String(localized: "library.group.workCount.format"),
                locale: .current,
                group.bookCount
            )
        }
        let author = group.representativeBooks.first?.displayAuthor
        if let author, !author.isEmpty {
            return String(
                format: String(localized: "library.group.summary.format"),
                locale: .current,
                author,
                group.bookCount
            )
        }
        return String(
            format: String(localized: "library.group.workCount.format"),
            locale: .current,
            group.bookCount
        )
    }

    private func appeared(_ identifier: String) {
        store.rememberAnchor(identifier)
        store.loadNextPageIfNeeded(visibleItemID: identifier)
    }

    @ToolbarContentBuilder
    private var libraryToolbar: some ToolbarContent {
        ToolbarItem(placement: .topBarLeading) {
            Picker("library.scope.accessibility", selection: Binding(
                get: { store.selectedScope },
                set: store.selectScope
            )) {
                Text("library.scope.books").tag(LibraryScope.books)
                Text("library.scope.series").tag(LibraryScope.series)
                Text("library.scope.authors").tag(LibraryScope.authors)
            }
            .pickerStyle(.menu)
            .accessibilityIdentifier("library.browse")
        }
        if store.selectedScope == .books {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button {
                        presentsFilter = true
                    } label: {
                        Label("library.filter.reading.section", systemImage: "line.3.horizontal.decrease")
                    }
                    .accessibilityIdentifier("library.filter.action")
                    Section("library.sort.section") {
                        ForEach(
                            [LibrarySort.recentAdded, .recentRead, .title, .author],
                            id: \.self
                        ) { sort in
                            Button {
                                store.setSort(sort)
                            } label: {
                                if store.current.sort == sort {
                                    Label(sort.title, systemImage: "checkmark")
                                } else {
                                    Text(sort.title)
                                }
                            }
                        }
                    }
                    Section("library.view.section") {
                        Button {
                            store.setViewMode(.grid)
                        } label: {
                            Label("library.view.grid", systemImage: store.current.viewMode == .grid ? "checkmark" : "square.grid.3x2")
                        }
                        Button {
                            store.setViewMode(.list)
                        } label: {
                            Label("library.view.list", systemImage: store.current.viewMode == .list ? "checkmark" : "list.bullet")
                        }
                    }
                } label: {
                    Image(systemName: "ellipsis")
                }
                .accessibilityLabel(Text("common.more"))
                .accessibilityIdentifier("library.more")
                .accessibilityFocused($moreButtonFocused)
            }
        }
    }
}

struct WorkCollectionView: View {
    let context: ContentRequestContext
    let client: any ContentClient
    let cache: AuthenticatedCoverCache
    let kind: HomeCollectionKind
    let openWork: (String) -> Void

    @StateObject private var store: LibraryStore
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    init(
        context: ContentRequestContext,
        client: any ContentClient,
        cache: AuthenticatedCoverCache,
        kind: HomeCollectionKind,
        onUnauthorized: @escaping @MainActor () -> Void,
        openWork: @escaping (String) -> Void
    ) {
        self.context = context
        self.client = client
        self.cache = cache
        self.kind = kind
        self.openWork = openWork
        _store = StateObject(
            wrappedValue: LibraryStore(
                context: context,
                client: client,
                onUnauthorized: onUnauthorized
            )
        )
    }

    var body: some View {
        ScrollView {
            LazyVStack(spacing: .space2) {
                collectionContent
                PaginationStatusView(
                    isLoading: store.current.isLoadingNextPage,
                    hasError: store.current.hasPaginationError,
                    retry: store.retryNextPage
                )
            }
            .padding(.horizontal, .space2)
            .padding(.bottom, .space4)
        }
        .navigationTitle(kind == .recentReading ? "home.recentReading.title" : "home.recentAdded.title")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await store.refreshContent() }
        .appCanvas()
        .task {
            store.setSort(kind == .recentReading ? .recentRead : .recentAdded)
            store.reloadIfNeeded()
        }
    }

    @ViewBuilder
    private var collectionContent: some View {
        switch store.current.results {
        case .idle, .loading:
            HStack { Spacer(); ProgressView(); Spacer() }.frame(minHeight: 300)
        case .empty:
            ContentStatusView(
                systemImage: "books.vertical",
                title: "home.section.empty.title",
                message: "home.section.empty.message"
            )
        case .failure, .permissionRevalidating, .inaccessible:
            ContentStatusView(
                systemImage: "wifi.exclamationmark",
                title: "library.error.title",
                message: "library.error.message",
                actionTitle: "common.retry",
                action: store.reload
            )
        case .ready(let items, _):
            WorkGrid(
                works: items.compactMap(\.book),
                context: context,
                client: client,
                cache: cache,
                columns: dynamicTypeSize.isAccessibilitySize ? 2 : 3,
                onSelect: openWork,
                onAppearWork: { store.loadNextPageIfNeeded(visibleItemID: "work:\($0)") }
            )
        }
    }
}

private extension LibraryResultItem {
    var book: BookCard? {
        guard case .book(let value) = self else { return nil }
        return value
    }

    var grouping: LibraryGrouping? {
        guard case .grouping(let value) = self else { return nil }
        return value
    }
}

private extension LibrarySort {
    var title: LocalizedStringKey {
        switch self {
        case .recentAdded: "library.sort.recentAdded"
        case .recentRead: "library.sort.recentRead"
        case .title: "library.sort.title"
        case .author: "library.sort.author"
        }
    }
}

private struct GroupingCoverStackView: View {
    let works: [BookCard]
    let context: ContentRequestContext
    let client: any ContentClient
    let cache: AuthenticatedCoverCache
    let isCompact: Bool

    private var coverWidth: CGFloat { isCompact ? 44 : 56 }
    private var coverOffset: CGFloat { isCompact ? 20 : 26 }
    private var previewWidth: CGFloat { isCompact ? 88 : 112 }
    private var previewHeight: CGFloat { coverWidth * 1.5 }

    var body: some View {
        ZStack(alignment: .leading) {
            ForEach(Array(works.prefix(3).enumerated()), id: \.element.id) { index, work in
                BookCoverView(
                    reference: work.cover,
                    title: work.title,
                    context: context,
                    client: client,
                    cache: cache
                )
                .frame(width: coverWidth)
                .offset(x: CGFloat(index) * coverOffset)
                .zIndex(Double(3 - index))
            }
            if works.isEmpty {
                RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.coverCompact))
                    .fill(Color.secondary.opacity(0.12))
                    .aspectRatio(2 / 3, contentMode: .fit)
                    .frame(width: coverWidth)
                    .overlay(Image(systemName: "books.vertical").foregroundStyle(Color.secondary))
            }
        }
        .frame(width: previewWidth, height: previewHeight, alignment: .leading)
        .accessibilityHidden(true)
    }
}

private struct LibraryFilterSheet: View {
    let onApply: (LibraryFilters) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appTheme) private var theme
    @State private var draft: LibraryFilters

    init(
        applied: LibraryFilters,
        onApply: @escaping (LibraryFilters) -> Void
    ) {
        self.onApply = onApply
        _draft = State(initialValue: applied)
    }

    var body: some View {
        NavigationStack {
            AppGroupedList {
                Section("library.filter.reading.section") {
                    filterRow("library.reading.unread", value: .unread, selection: $draft.readingStatus)
                    filterRow("library.reading.reading", value: .reading, selection: $draft.readingStatus)
                    filterRow("library.reading.finished", value: .finished, selection: $draft.readingStatus)
                }
            }
            .safeAreaInset(edge: .bottom) {
                PrimaryActionButton("library.filter.apply") {
                    onApply(draft)
                    dismiss()
                }
                .padding(.horizontal, .space2)
                .padding(.vertical, .space1)
                .background(theme.navigation)
            }
            .navigationTitle("library.filter.title")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("common.cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("library.filter.clear") { draft = LibraryFilters() }
                        .disabled(draft.isEmpty)
                }
            }
            .tint(theme.actionAccent)
        }
    }

    private func filterRow<Value: Hashable>(
        _ title: LocalizedStringKey,
        value: Value,
        selection: Binding<Value?>
    ) -> some View {
        AppSelectionRow(Text(title), selected: selection.wrappedValue == value) {
            selection.wrappedValue = selection.wrappedValue == value ? nil : value
        }
    }
}

private extension LibraryReadingStatus {
    var localizedTitle: String {
        switch self {
        case .unread: String(localized: "library.reading.unread")
        case .reading: String(localized: "library.reading.reading")
        case .finished: String(localized: "library.reading.finished")
        }
    }
}
