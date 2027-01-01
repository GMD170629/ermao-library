import SwiftUI

enum HomeCollectionKind: String, Hashable, Codable, Sendable {
    case recentReading
    case recentAdded
    case downloaded
}

struct HomeView: View {
    let context: ContentRequestContext
    let client: any ContentClient
    let cache: AuthenticatedCoverCache
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.locale) private var locale
    let resume: (ContinueReadingItem) -> Void
    let openWork: (String) -> Void
    let openCollection: (HomeCollectionKind) -> Void

    @Environment(\.offlineArtwork) private var artwork
    @Environment(\.catalogRevision) private var catalogRevision
    @StateObject private var store: HomeStore
    @Environment(\.managementRevision) private var managementRevision
    @Environment(\.appTheme) private var theme

    init(
        context: ContentRequestContext,
        client: any ContentClient,
        cache: AuthenticatedCoverCache,
        onUnauthorized: @escaping @MainActor () -> Void,
        resume: @escaping (ContinueReadingItem) -> Void,
        openWork: @escaping (String) -> Void,
        openCollection: @escaping (HomeCollectionKind) -> Void
    ) {
        self.context = context
        self.client = client
        self.cache = cache
        self.resume = resume
        self.openWork = openWork
        self.openCollection = openCollection
        _store = StateObject(
            wrappedValue: HomeStore(
                context: context,
                client: client,
                onUnauthorized: onUnauthorized
            )
        )
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: .space3) {
                HomeUpdateCard()
                if case .empty = store.continueReading {
                    if case .empty = store.recentReading, case .empty = store.recentAdded, case .empty = store.downloaded {
                        continueSection
                    }
                } else {
                    continueSection
                }
                horizontalSection(
                    title: "home.recentReading.title",
                    state: store.additionalRecent,
                    collection: .recentReading,
                    retry: store.retryRecentReading
                )
                horizontalSection(
                    title: "offline_downloaded",
                    state: store.downloaded,
                    collection: .downloaded,
                    retry: store.reloadDownloads
                )
                horizontalSection(
                    title: "home.recentAdded.title",
                    state: store.recentAdded,
                    collection: .recentAdded,
                    retry: store.retryRecentAdded
                )
            }
            .padding(.horizontal, .space2)
            .padding(.top, .space1)
            .padding(.bottom, .space4)
        }
        .refreshable { refresh() }
        .navigationTitle("tab.home")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button(action: refresh) {
                    AppToolbarIcon(symbol: artwork.offline ? "wifi.slash" : "arrow.clockwise")
                }
                .accessibilityLabel(artwork.offline ? Text("offline_banner") : Text("common.refresh"))
                .accessibilityHint(artwork.offline ? Text("offline_reconnect") : Text(""))
                .accessibilityIdentifier("home.refresh")
            }
        }
        .appCanvas()
        .onChange(of: managementRevision, initial: true) { _, _ in guard managementRevision > 0 else { return }; store.load() }
        .task(id: catalogRevision) { store.load() }
        .task(id: context) { AppUpdateStore.shared.home(context, locale: locale) }
    }

    private func refresh() {
        if !ContentUITestFixture.isEnabled { OfflineServices.shared.library.refresh() }
        store.load()
    }

    @ViewBuilder
    private var continueSection: some View {
        VStack(alignment: .leading, spacing: .space1Half) {
            switch store.continueReading {
            case .loading:
                HStack { Spacer(); ProgressView(); Spacer() }
                    .frame(minHeight: 180)
            case .empty:
                ContentStatusView(
                    systemImage: "book.closed",
                    title: "home.continue.empty.title",
                    message: "home.continue.empty.message"
                )
            case .failure:
                ContentStatusView(
                    systemImage: "wifi.exclamationmark",
                    title: "home.section.error.title",
                    message: "home.section.error.message",
                    actionTitle: "common.retry",
                    action: store.retryContinueReading
                )
            case .content(let item):
                let layout = dynamicTypeSize.isAccessibilitySize
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: .space2))
                    : AnyLayout(HStackLayout(spacing: .space2))
                layout {
                    Button { openWork(item.book.id) } label: {
                        BookCoverView(
                            reference: item.book.cover,
                            title: item.book.title,
                            context: context,
                            client: client,
                            cache: cache,
                            cornerRadius: CGFloat(GeneratedDesignTokens.Radii.coverHero),
                            managementTarget: .book(item.book.id, item.book.title, completed: item.book.completed),
                            isAudio: item.isAudio
                        )
                        .frame(width: BookCoverLayout.horizontalCardWidth)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Text(item.book.title))
                    VStack(alignment: .leading, spacing: .space1Half) {
                        Button { openWork(item.book.id) } label: {
                            continueInformation(item)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        PrimaryActionButton(
                            item.isAudio ? "work.listener.continue.action" : "home.continue.action",
                            systemImage: item.isAudio ? "headphones" : "book",
                            expands: false
                        ) { resume(item) }
                    }
                }
                .padding(.space2)
                .background(theme.surfaceRaised, in: RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.task)))
                .overlay {
                    RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.task))
                        .strokeBorder(theme.divider, lineWidth: 0.5)
                        .allowsHitTesting(false)
                }
            }
        }
    }

    private func continueInformation(_ item: ContinueReadingItem) -> some View {
        VStack(alignment: .leading, spacing: .spaceHalf) {
            BookIdentityTitle(title: item.book.title, role: .sectionTitle, lines: 3)
                .foregroundStyle(theme.textPrimary)
            if !item.book.displayAuthor.isEmpty {
                Text(verbatim: item.book.displayAuthor)
                    .appTextStyle(.label)
                    .lineLimit(2)
            }
            if let position = item.position {
                Text(verbatim: position)
                    .appTextStyle(.label)
                    .lineLimit(2)
            }
            HStack(spacing: .space1) {
                if let progress = item.book.progress {
                    let percent = (min(100, max(0, progress)) / 100)
                        .formatted(.percent.precision(.fractionLength(0)).locale(locale))
                    let label: LocalizedStringKey = item.isAudio
                        ? "home.audio.progress \(percent)" : "home.reading.progress \(percent)"
                    Text(label)
                        .foregroundStyle(theme.textPrimary)
                        .monospacedDigit()
                }
                if let date = item.lastReadAt {
                    Text(date, format: .dateTime.month().day().hour().minute())
                }
            }
            .appTextStyle(.caption)
        }
        .foregroundStyle(theme.textSecondary)
        .multilineTextAlignment(.leading)
    }

    @ViewBuilder
    private func horizontalSection(
        title: LocalizedStringKey,
        state: HomeSectionState<[BookCard]>,
        collection: HomeCollectionKind,
        retry: @escaping () -> Void
    ) -> some View {
        if case .empty = state {
            EmptyView()
        } else {
            sectionContent(title: title, state: state, collection: collection, retry: retry)
        }
    }

    private func sectionContent(
        title: LocalizedStringKey, state: HomeSectionState<[BookCard]>,
        collection: HomeCollectionKind, retry: @escaping () -> Void
    ) -> some View {
        VStack(alignment: .leading, spacing: .spaceHalf) {
            HStack {
                Text(title).appTextStyle(.headline)
                Spacer()
                Button { openCollection(collection) } label: {
                    HStack(spacing: .spaceHalf) {
                        Text("home.viewAll")
                            .appTextStyle(.label)
                        Image(systemName: "chevron.forward")
                            .font(.system(size: CGFloat(PanelMetrics.settingChevronSize), weight: .medium))
                            .accessibilityHidden(true)
                    }
                    .foregroundStyle(theme.textSecondary)
                    .frame(minHeight: .iosMinimumTouchTarget)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityHint(Text("home.viewAll.hint"))
            }
            switch state {
            case .loading:
                HStack { Spacer(); ProgressView(); Spacer() }.frame(minHeight: 176)
            case .empty: EmptyView()
            case .failure:
                ContentStatusView(
                    systemImage: "wifi.exclamationmark",
                    title: "home.section.error.title",
                    message: "home.section.error.message",
                    actionTitle: "common.retry",
                    action: retry
                )
            case .content(let works):
                if works.count == 1 {
                    WorkList(works: works, context: context, client: client, cache: cache, onSelect: openWork)
                } else {
                    ScrollView(.horizontal) {
                        LazyHStack(alignment: .top, spacing: .space2) {
                            ForEach(works) { work in
                                Button { openWork(work.id) } label: {
                                    BookGridTile(work: work, context: context, client: client, cache: cache, titleLines: 1)
                                        .fixedSize(horizontal: false, vertical: true)
                                        .containerRelativeFrame(.horizontal, count: dynamicTypeSize.isAccessibilitySize ? 2 : 3, spacing: .space2)
                                }
                                .buttonStyle(.plain)
                                .bookManagementMenu(.book(work.id, work.title, completed: work.completed))
                            }
                        }
                        .padding(.vertical, .spaceHalf)
                    }
                    .scrollIndicators(.hidden)
                }
            }
        }
    }
}
