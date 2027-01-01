import AVFoundation
import SwiftUI
@preconcurrency import ErmaoShared

extension ReaderPalette: PanelPalette {
    var danger: Color { theme.preferredColorScheme == .dark ? .red : AppTheme.app.danger }
}

extension View {
    func readerActionSheet(_ title: LocalizedStringKey, palette: ReaderPalette,
                           closeLabel: LocalizedStringKey = "common.close", closeIdentifier: String = "reader.action.close",
                           showsBackButton: Bool = false,
                           onClose: (() -> Void)? = nil) -> some View {
        modifier(AppActionSheet(title: Text(title), palette: palette,
                                closeLabel: Text(closeLabel), closeIdentifier: closeIdentifier,
                                showsBackButton: showsBackButton, onClose: onClose))
    }
}

struct ReaderActionRow<Content: View>: View {
    let palette: ReaderPalette
    var prominent = false
    @Environment(\.dynamicTypeSize) private var typeSize
    @ViewBuilder let content: Content

    var body: some View {
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: .space1))
            : AnyLayout(HStackLayout(spacing: .space1))
        layout { content }
            .buttonStyle(PanelActionStyle(palette: palette, prominent: prominent))
            .fixedSize(horizontal: false, vertical: true)
    }
}

struct ReaderConfirmation: View {
    let title: LocalizedStringKey
    let message: Text
    let palette: ReaderPalette
    let cancel: () -> Void
    let confirm: () -> Void

    var body: some View {
        ScrollView {
            VStack(spacing: .space2) {
                message.frame(maxWidth: .infinity, alignment: .leading)
                ReaderActionRow(palette: palette) {
                    Button(role: .cancel, action: cancel) { Label("common.cancel", systemImage: "xmark") }
                    Button(role: .destructive, action: confirm) { Label(title, systemImage: "checkmark") }
                }
            }.padding()
        }
        .scrollBounceBehavior(.basedOnSize)
        .readerActionSheet(title, palette: palette, onClose: cancel)
        .presentationDetents([.height(244), .large])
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

struct ReaderChapterLabel: View {
    let title: String
    let palette: ReaderPalette
    var symbol = "doc.text"
    var branch = false
    var current = false
    var pending = false
    var visited = false
    var noteCount = 0
    @ScaledMetric(relativeTo: .subheadline) private var labelSize = CGFloat(ReaderSettingMetrics.settingLabelSize)

    var body: some View {
        HStack(spacing: .space1) {
            ReaderSettingIcon(symbol: symbol, tint: current ? palette.accent : palette.secondary)
            Text(verbatim: title).lineLimit(2).multilineTextAlignment(.leading)
                .font(.system(size: labelSize, weight: current || branch ? .medium : .regular))
            Spacer(minLength: 0)
            if noteCount > 0 {
                Label(noteCount.formatted(), systemImage: "pencil.line").font(.caption).foregroundStyle(palette.secondary)
                    .accessibilityLabel(Text(String(localized: "reader.notes.booknotes").replacingOccurrences(of: "{count}", with: noteCount.formatted())))
            }
            if pending { ProgressView().controlSize(.small) }
            else if current {
                Image(systemName: "checkmark")
                    .font(.system(size: CGFloat(ReaderSettingMetrics.settingCheckSize), weight: .medium))
                    .accessibilityHidden(true)
            } else if visited { Text("reader.toc.visited").font(.caption).foregroundStyle(palette.secondary) }
        }
        .foregroundStyle(current ? palette.accent : palette.foreground)
        .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight), alignment: .leading)
        .contentShape(Rectangle())
    }
}

struct ReaderChapterToggle: View {
    let expanded: Bool
    let palette: ReaderPalette
    let title: LocalizedStringKey
    let toggle: () -> Void

    var body: some View {
        Button(action: toggle) {
            Image(systemName: expanded ? "chevron.down" : "chevron.forward")
                .font(.system(size: CGFloat(ReaderSettingMetrics.settingChevronSize), weight: .medium))
                .foregroundStyle(palette.secondary)
                .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(title))
    }
}

private struct ComicThumbnail: View {
    let comic: IosComicReaderSession
    let index: Int
    @State private var image: UIImage?
    @State private var loaded = false

    var body: some View {
        ZStack {
            if let image { Image(uiImage: image).resizable().scaledToFit() }
            else if loaded { Text("reader.comic.no.preview").font(.caption) }
            else { ProgressView() }
        }
        .task(id: index) {
            image = nil
            loaded = false
            let value = await comic.preview(page: index)
            guard !Task.isCancelled else { return }
            image = value
            loaded = true
        }
    }
}

struct ComicPagePreview: View {
    let comic: IosComicReaderSession
    let index: Int
    let palette: ReaderPalette

    var body: some View {
        VStack(spacing: 4) {
            ComicThumbnail(comic: comic, index: index).frame(maxWidth: .infinity, maxHeight: .infinity)
            Text(String(format: String(localized: "reader.comic.preview"), locale: .current, index + 1))
                .font(.caption.monospacedDigit())
        }
        .padding(8)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 12))
        .shadow(color: .black.opacity(0.2), radius: 8)
        .accessibilityIdentifier("reader.comic.preview")
    }
}

private struct ComicPageGrid: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var comic: IosComicReaderSession
    let palette: ReaderPalette
    @GestureState private var peek: Int?
    @State private var pending: Int?
    @State private var failed = false

    private func jump(_ index: Int) {
        guard pending == nil else { return }
        pending = index
        failed = false
        Task {
            if await comic.goToPage(index) { dismiss() }
            else { failed = true }
            pending = nil
        }
    }

    var body: some View {
        VStack {
            if failed { Text("reader.navigation.failed").foregroundStyle(.red) }
            if let volumes = comic.volumes, volumes.ordered.count > 1 {
                Menu {
                    ForEach(volumes.ordered, id: \.resourceId) { volume in
                        if volume.resourceId == comic.resourceID {
                            Label(volume.title, systemImage: "checkmark")
                        } else {
                            Button {
                                if comic.openVolume?(volume, nil) == true { dismiss() }
                            } label: { Text(verbatim: volume.title) }
                            .disabled(volumes.offline && !volume.downloaded)
                        }
                    }
                } label: {
                    HStack {
                        ReaderSettingLabel(title: Text("reader.toc.volumes"), symbol: "books.vertical", palette: palette)
                        Spacer()
                        Text(verbatim: comic.displayTitle).lineLimit(1).foregroundStyle(palette.secondary)
                        Image(systemName: "chevron.up.chevron.down")
                    }.frame(minHeight: .iosMinimumTouchTarget)
                }.padding(.horizontal)
            }
            if !comic.archiveSections.isEmpty {
                ScrollView(.horizontal) {
                    HStack {
                        ForEach(comic.archiveSections, id: \.firstPage) { child in
                            Button {
                                jump(Int(child.firstPage))
                            } label: {
                                Label(child.name, systemImage: "folder")
                                    .font(.subheadline).frame(minHeight: .iosMinimumTouchTarget)
                            }
                            .buttonStyle(.borderless).tint(palette.accent)
                            .disabled(pending != nil)
                            .accessibilityHint(Text(String(format: String(localized: "reader.comic.page.format"),
                                locale: .current, Int(child.firstPage) + 1)))
                        }
                    }
                }
            }
            Text("reader.comic.peek.hint")
                .font(.footnote).foregroundStyle(palette.secondary)
                .multilineTextAlignment(.center)
            ScrollViewReader { proxy in
                thumbnails
                    .onAppear { proxy.scrollTo(comic.pageIndex, anchor: .top) }
            }
        }
        .padding(.top, .space1Half)
        .padding(.horizontal, .space2)
        .overlay {
            if let peek {
                ComicPagePreview(comic: comic, index: peek, palette: palette)
                    .padding(8).allowsHitTesting(false)
            }
        }
    }

    private var thumbnails: some View {
        let markedPages = Set(comic.bookmarks.compactMap(\.comicPageIndex))
        return ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 88), spacing: 8)], spacing: 8) {
                ForEach(comic.pages.indices, id: \.self) { index in
                    let active = index == comic.pageIndex
                    let marked = markedPages.contains(index)
                    VStack(spacing: 4) {
                        Color.clear.aspectRatio(0.75, contentMode: .fit)
                            .overlay { ComicThumbnail(comic: comic, index: index) }
                            .overlay(alignment: .topTrailing) {
                                if marked {
                                    Image(systemName: "bookmark.fill").padding(4).foregroundStyle(palette.accent)
                                        .background(palette.surface, in: RoundedRectangle(cornerRadius: 5))
                                }
                            }
                        Text((index + 1).formatted()).font(.caption.monospacedDigit()).fontWeight(active ? .semibold : .regular)
                            .foregroundStyle(active ? palette.accent : palette.foreground)
                    }
                    .padding(5)
                    .background(active ? palette.accent.opacity(0.15) : palette.surface,
                                in: RoundedRectangle(cornerRadius: 10))
                    .overlay {
                        if active { RoundedRectangle(cornerRadius: 10).stroke(palette.accent, lineWidth: 2) }
                    }
                    .contentShape(Rectangle())
                    .gesture(
                        LongPressGesture(minimumDuration: 0.35)
                            .sequenced(before: DragGesture(minimumDistance: 0))
                            .exclusively(before: TapGesture())
                            .updating($peek) { value, state, _ in
                                if case .first(.second(true, _)) = value { state = index }
                            }
                            .onEnded { value in
                                if case .second = value { jump(index) }
                            }
                    )
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Text(String(format: String(localized: "reader.comic.page.format"), locale: .current, index + 1)))
                    .accessibilityAddTraits(active ? [.isButton, .isSelected] : .isButton)
                    .accessibilityAction { jump(index) }
                    .accessibilityValue(marked
                        ? Text("reader.comic.bookmark.marked") : Text(""))
                    .accessibilityIdentifier("reader.comic.thumbnail.\(index)")
                    .id(index)
                }
            }
            .padding(2)
        }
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
    @State private var query = ""
    @FocusState private var editing: Bool

    var body: some View {
        if let comic = session as? IosComicReaderSession {
            ComicPageGrid(comic: comic, palette: palette)
                .background(palette.background.ignoresSafeArea())
                .readerActionSheet("reader.toc", palette: palette, closeIdentifier: "reader.panel.done")
        } else if let pdf = session as? IosPdfReaderSession {
            IosPdfPageFinder(session: pdf, palette: palette) { entriesList }
        } else {
            entriesList.readerActionSheet("reader.toc", palette: palette, closeIdentifier: "reader.panel.done")
        }
    }

    private var entriesList: some View {
        let entries = session.controlContents
        let pdf = session as? IosPdfReaderSession
        let visible = pdf?.filteredContents(query) ?? (query.isEmpty ? entries : entries.filter { $0.title.localizedCaseInsensitiveContains(query) })
        return ScrollViewReader { proxy in
            VStack(spacing: 0) {
                if !entries.isEmpty {
                    ReaderPanelSearch(hint: pdf == nil ? "reader.toc.search_item" : "reader.pdf.find",
                                      palette: palette, query: $query, focus: $editing,
                                      identifier: "reader.toc.search") {
                        if visible.count == 1, let entry = visible.first { select(entry) }
                        else { editing = false }
                    }
                    .padding(.horizontal, .space2).padding(.top, .space1Half)
                }
                if navigationFailed { Text("reader.navigation.failed").font(.footnote).foregroundStyle(.red) }
                if visible.isEmpty {
                    ReaderEmptyState(title: entries.isEmpty ? "reader.toc.empty" : "reader.toc.no_matches", systemImage: "list.bullet")
                } else {
                    let currentID = session.currentNavigationEntryID
                    ReaderSettingList(palette: palette) {
                        ForEach(visible) { entry in
                            let current = entry.id == currentID
                            let title = pdf?.entryLabel(entry) ?? entry.title
                            Button { select(entry) } label: {
                                ReaderChapterLabel(title: title, palette: palette, current: current, pending: pendingEntryID == entry.id)
                                    .padding(.leading, query.isEmpty ? min(CGFloat(entry.depth) * .space1Half, 72) : 0)
                            }
                            .buttonStyle(.plain)
                            .disabled(pendingEntryID != nil)
                            .accessibilityLabel(Text(verbatim: title))
                            .accessibilityAddTraits(current ? .isSelected : [])
                            .listRowBackground(current ? palette.accent.opacity(0.08) : palette.surface)
                            .id(entry.id)
                        }
                    }
                    .scrollDismissesKeyboard(.interactively)
                }
            }
            .onAppear { scrollToCurrentEntry() }
            .onChange(of: entries.map(\.id)) { _, _ in scrollToCurrentEntry() }
            .onChange(of: session.currentNavigationEntryID) { _, _ in scrollToCurrentEntry() }
            .onChange(of: session.controlNavigationReady) { _, _ in scrollToCurrentEntry() }
            .task(id: initialScrollTarget) {
                guard let target = initialScrollTarget else { return }
                await Task.yield()
                guard !Task.isCancelled else { return }
                proxy.scrollTo(target, anchor: .center)
            }
        }
        .background(palette.background.ignoresSafeArea())
    }

    private func select(_ entry: IosReaderTocEntry) {
        guard pendingEntryID == nil else { return }
        editing = false
        pendingEntryID = entry.id
        navigationFailed = false
        Task {
            if await session.goToTOCEntry(entry) { dismiss() }
            else { navigationFailed = true }
            pendingEntryID = nil
        }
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
}

struct ReaderBookmarkList: View {
    let bookmarks: [IosReaderBookmarkRecord]
    let pending: Bool
    let palette: ReaderPalette
    @Binding var query: String
    var current = false
    var comicPage: Int?
    var pdf: IosPdfReaderSession?
    var toggle: (() -> Void)?
    var rename: ((IosReaderBookmarkRecord) -> Void)?
    let goTo: (String) -> Void
    let remove: (String) -> Void
    @FocusState private var editing: Bool
    @ScaledMetric(relativeTo: .subheadline) private var labelSize = CGFloat(ReaderSettingMetrics.settingLabelSize)
    @ScaledMetric(relativeTo: .subheadline) private var valueSize = CGFloat(ReaderSettingMetrics.settingValueSize)

    var body: some View {
        let visible = bookmarks.filter { mark in
            if let pdf { return pdf.matches(mark, query: query) }
            return query.isEmpty || [mark.displayLabel, mark.chapter ?? "", mark.excerpt ?? ""].contains { $0.localizedCaseInsensitiveContains(query) }
        }
        VStack(spacing: 0) {
            if !bookmarks.isEmpty || toggle != nil || !query.isEmpty {
                ReaderPanelSearch(hint: pdf == nil ? "reader.notes.bookmark_filter" : "reader.pdf.find",
                                  palette: palette, query: $query, focus: $editing,
                                  identifier: "reader.bookmarks.search") { editing = false }
                    .padding(.horizontal, .space2)
            }
            ReaderSettingList(palette: palette) {
                if let toggle {
                    Section {
                        Button(action: toggle) {
                            ReaderSettingLabel(title: Text(current ? "reader.notes.remove_location" : "reader.notes.add_location"),
                                               symbol: current ? "bookmark.slash" : "bookmark", palette: palette)
                                .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight), alignment: .leading)
                                .contentShape(Rectangle())
                        }.buttonStyle(.plain)
                    }
                }
                if pending { Text("reader.bookmarks.pending").font(.footnote).foregroundStyle(palette.secondary) }
                Section {
                    if visible.isEmpty {
                        ReaderSettingLabel(title: Text(bookmarks.isEmpty ? "reader.bookmarks.empty" : "reader.notes.no_bookmarks"),
                                           symbol: "bookmark", palette: palette).foregroundStyle(palette.secondary)
                    }
                    ForEach(visible) { mark in row(mark) }
                }
            }
            .scrollDismissesKeyboard(.interactively)
        }
    }

    private func row(_ mark: IosReaderBookmarkRecord) -> some View {
        let excerpt = mark.excerpt?.trimmingCharacters(in: .whitespacesAndNewlines)
        let label = mark.displayLabel.trimmingCharacters(in: .whitespacesAndNewlines)
        let active = (comicPage != nil && comicPage == mark.comicPageIndex) || (pdf != nil && pdf?.pageIndex == mark.pdfPageIndex)
        return HStack(spacing: .spaceHalf) {
            Button { editing = false; goTo(mark.id) } label: {
                HStack(alignment: .top, spacing: .space1Half) {
                    ReaderSettingIcon(symbol: active ? "bookmark.fill" : "bookmark", tint: active ? palette.accent : palette.secondary)
                    VStack(alignment: .leading, spacing: .spaceHalf) {
                        Text(verbatim: mark.displayLabel).font(.system(size: labelSize)).lineLimit(2)
                            .foregroundStyle(active ? palette.accent : palette.foreground)
                        if let excerpt, !excerpt.isEmpty, excerpt != label {
                            Text(verbatim: excerpt).font(.system(size: valueSize)).lineLimit(3)
                        }
                        if let page = mark.pdfPageIndex, let title = pdf?.pageTitle(page), title != label {
                            Text(verbatim: title).font(.caption).foregroundStyle(palette.secondary).lineLimit(2)
                        }
                        if let chapter = mark.chapter, !chapter.isEmpty, chapter != label, chapter != excerpt {
                            Text(verbatim: chapter).font(.caption).foregroundStyle(palette.secondary).lineLimit(2)
                        }
                        HStack {
                            if let page = mark.pdfPageIndex, label != IosPdfReaderSession.pageNumber(page) {
                                Text(verbatim: IosPdfReaderSession.pageNumber(page))
                            }
                            if let page = mark.comicPageIndex, mark.comicName != nil {
                                Text(String(format: String(localized: "reader.comic.page.format"), locale: .current, page + 1))
                            }
                            Text(mark.percent / 100, format: .percent.precision(.fractionLength(0)))
                            if let date = mark.date { Text(date, format: .dateTime.year().month().day().hour().minute()) }
                        }.font(.caption).foregroundStyle(palette.secondary)
                    }
                }
                .padding(.vertical, .space1)
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight), alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(active ? .isSelected : [])
            if let rename {
                Menu {
                    Button("reader.notes.bookmark_rename", systemImage: "pencil") { rename(mark) }
                    Button("reader.bookmark.remove", systemImage: "trash", role: .destructive) { remove(mark.id) }
                } label: {
                    ReaderSettingIcon(symbol: "ellipsis", tint: palette.secondary)
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget).contentShape(Rectangle())
                }
                .accessibilityLabel(Text("reader.notes.more"))
                .buttonStyle(.borderless)
            } else {
                Button(role: .destructive) { remove(mark.id) } label: {
                    Image(systemName: "trash")
                        .font(.system(size: CGFloat(ReaderSettingMetrics.settingIconSize)))
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget).contentShape(Rectangle())
                }
                .accessibilityLabel(Text("reader.bookmark.remove"))
                .buttonStyle(.borderless)
            }
        }
    }
}

struct ReaderBookmarkNameSheet: View {
    let palette: ReaderPalette
    let comic: Bool
    let save: (String) -> Bool
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var failed = false

    init(mark: IosReaderBookmarkRecord, palette: ReaderPalette, comic: Bool, save: @escaping (String) -> Bool) {
        self.palette = palette
        self.comic = comic
        self.save = save
        _name = State(initialValue: comic ? mark.comicName ?? "" : mark.label)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: .space2) {
            let prompt: LocalizedStringKey = comic ? "reader.comic.bookmark.name" : "reader.notes.bookmark_label"
            TextField(prompt, text: $name).textFieldStyle(.roundedBorder)
            if failed {
                let error: LocalizedStringKey = comic ? "reader.comic.bookmark.error" : "reader.notes.invalid_name"
                Text(error).font(.footnote)
            }
            ReaderActionRow(palette: palette, prominent: true) {
                let label: LocalizedStringKey = comic ? "reader.comic.bookmark.save" : "reader.notes.save"
                Button(label, systemImage: "checkmark") {
                    if save(name) { dismiss() } else { failed = true }
                }
                .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .padding()
        .readerActionSheet(comic ? "reader.comic.bookmark.rename" : "reader.notes.bookmark_rename",
                           palette: palette)
        .presentationDetents([.height(260), .large])
    }
}

struct ReaderNotesSheet<Session: IosReaderControlSession>: View {
    @State private var renaming: IosReaderBookmarkRecord?
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var session: Session
    let palette: ReaderPalette
    @State private var navigationFailed = false
    @State private var query = ""

    var body: some View {
        VStack(spacing: .space1) {
            if navigationFailed { Text("reader.navigation.failed").font(.footnote).foregroundStyle(.red) }
            ReaderBookmarkList(bookmarks: session.bookmarks, pending: session.bookmarkSyncPending,
                               palette: palette, query: $query, current: session.currentBookmarkActive,
                               comicPage: (session as? IosComicReaderSession)?.pageIndex, pdf: session as? IosPdfReaderSession,
                               toggle: { Task { await session.toggleCurrentBookmark() } },
                               rename: { renaming = $0 }, goTo: { id in
                Task {
                    if await session.goToBookmark(id: id) { dismiss() }
                    else { navigationFailed = true }
                }
            }, remove: { session.removeBookmark(id: $0) })
        }
        .padding(.top, .space1Half)
        .background(palette.background.ignoresSafeArea())
        .sheet(item: $renaming) { bookmark in
            ReaderBookmarkNameSheet(mark: bookmark, palette: palette, comic: session is IosComicReaderSession) { name in
                guard let owner = session.bookmarkOwner else { return false }
                if let pdf = session as? IosPdfReaderSession {
                    pdf.quickActionFeedback.clear()
                    return owner.rename(id: bookmark.id, name: name)
                }
                if owner.rename(id: bookmark.id, name: name) { return true }
                owner.storageFailed?()
                return false
            }
        }
        .readerActionSheet("reader.bookmarks", palette: palette, closeIdentifier: "reader.panel.done")
    }
}

/// Resolve the whole panel from one snapshot so section headers and controls stay in sync.
struct IosReaderSettingRow {
    let definition: ReaderSettingDefinition
    let options: [ReaderSettingOption]
    let value: String
    var unavailableReason: String?
    var minimumOverride: Double?

    var minimum: Double { minimumOverride ?? definition.minimum }

    func sliderValue(_ proposed: Double) -> Double {
        let steps = ((proposed - definition.minimum) / definition.step).rounded()
        let value = definition.minimum + steps * definition.step
        return min(definition.maximum, max(minimum, (value * 100).rounded() / 100))
    }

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
            guard setting.inPanel(preferences: preferences) else { return nil }
            let state = catalog.resolveReaderSetting(
                setting: setting,
                morphology: morphology,
                capabilities: capabilities,
                preferences: preferences,
                ready: ready,
                nativeUnavailable: nativeUnavailable,
                wideViewport: wideViewport,
                wakeLockSupported: true,
                canZoom: true
            )
            let reason = state.reasonId.flatMap { key -> String? in
                guard ReaderPreferenceFields.shared.explainUnavailable.contains(key) else { return nil }
                return catalog.availabilityReasons[key]?.key
            }
            guard state.availability == .available || reason != nil else { return nil }
            var options = setting.options
            var value = state.reasonId == "fixedTextSwipe" ? "true" : setting.value(preferences: preferences)
            let nonnegative = setting.id == "letterSpacing" && !capabilities.supportsNegativeLetterSpacing
            if nonnegative {
                options.removeAll { (Double($0.value) ?? 0) < 0 }
                // Readium renders a saved negative spacing as zero. Keep the stored preference intact.
                if (Double(value) ?? 0) < 0 { value = "0" }
            }
            return Self(definition: setting, options: options, value: value, unavailableReason: reason,
                        minimumOverride: nonnegative ? 0 : nil)
        }
    }
}

struct IosReaderSettingGroup: Identifiable {
    let id: String
    let heading: String?
    var rows: [IosReaderSettingRow]

    /// Use the first available member as the link for a sheet. Inside the sheet keep every section.
    static func groups(sections: [ReaderSettingSection], rows: [IosReaderSettingRow], sheet: String) -> [Self] {
        let grouped = Dictionary(grouping: rows) { $0.definition.section }
        var links = Set<String>()
        var groups: [Self] = []
        var previousOnlyLinks = false
        for section in sections {
            let visible = (grouped[section.id] ?? []).filter { row in
                let destination = row.definition.sheet
                if !sheet.isEmpty { return destination == sheet }
                return destination.isEmpty || links.insert(destination).inserted
            }
            guard !visible.isEmpty else { continue }
            let onlyLinks = sheet.isEmpty && visible.allSatisfy { !$0.definition.sheet.isEmpty }
            if onlyLinks && previousOnlyLinks {
                groups[groups.count - 1].rows.append(contentsOf: visible)
            } else {
                groups.append(Self(id: section.id, heading: sheet == "advanced" ? section.key : nil, rows: visible))
            }
            previousOnlyLinks = onlyLinks
        }
        return groups
    }
}

private extension IosReaderSettingRow {
    var selected: String {
        options.first { option in
            option.value == value || Double(option.value).map { $0 == Double(value) } == true
        }?.value ?? value
    }

    func amount(_ number: Double) -> Text {
        let amount = Text(number, format: .number.precision(.fractionLength(0 ... 4)))
        let unit = definition.unit
        return unit.isEmpty ? amount : amount + Text(verbatim: unit == "×" ? unit : " " + unit)
    }

    var optionTitle: Text {
        if let option = options.first(where: { $0.value == selected }) {
            return Text(LocalizedStringKey(option.key))
        }
        if let number = Double(value) {
            if definition.id.hasSuffix("Zoom") {
                return Text(number, format: .percent.precision(.fractionLength(0)))
            }
            if definition.id.hasPrefix("pdfCrop") {
                return Text(number / 100, format: .percent.precision(.fractionLength(0)))
            }
            return amount(number)
        }
        return Text(verbatim: value)
    }

    var identifier: String {
        definition.id == "preservePublisherStyles" ? "reader.setting.publisherStyles" : "reader.setting.\(definition.id)"
    }
}

private struct ReaderPresetLink: View {
    let row: IosReaderSettingRow
    let palette: ReaderPalette
    let choose: (String) -> Void
    let adjust: (Double) -> Void
    @State private var showing = false
    @ScaledMetric(relativeTo: .subheadline) private var labelSize = CGFloat(ReaderSettingMetrics.settingLabelSize)
    @ScaledMetric(relativeTo: .subheadline) private var valueSize = CGFloat(ReaderSettingMetrics.settingValueSize)

    var body: some View {
        let setting = row.definition
        let title = LocalizedStringKey(setting.key)
        let adjustable = setting.step > 0
        let number = Double(row.value) ?? row.minimum
        let display = adjustable ? row.amount(number) : row.optionTitle
        ReaderSettingLink(title: Text(title), symbol: settingSymbol(setting.id), palette: palette, value: display) {
            showing = true
        }
        .accessibilityIdentifier(row.identifier)
        .sheet(isPresented: $showing) {
            ReaderSettingList(palette: palette) {
                ForEach(row.options, id: \.value) { option in
                    let selected = row.selected == option.value
                    Button {
                        if !selected { choose(option.value) }
                        showing = false
                    } label: {
                        presetLine(Text(LocalizedStringKey(option.key)), selected: selected,
                                   amount: adjustable ? Double(option.value).map(row.amount) : nil)
                    }
                    .buttonStyle(.plain)
                    .modifier(ReaderOptionFocus(palette: palette))
                    .accessibilityAddTraits(selected ? .isSelected : [])
                    .accessibilityIdentifier(row.identifier + ".option." + option.value)
                }
                if adjustable {
                    VStack(spacing: 0) {
                        presetLine(Text("reader.comfort.custom"), selected: !row.options.contains { $0.value == row.selected },
                                   amount: display)
                        HStack(spacing: .space1Half) {
                            Text(row.minimum, format: .number)
                            Slider(value: Binding(get: { number }, set: { proposed in
                                let next = row.sliderValue(proposed)
                                if next != number { adjust(next) }
                            }), in: row.minimum ... setting.maximum) { Text(title) }
                            .labelsHidden()
                            .frame(minHeight: .iosMinimumTouchTarget)
                            .accessibilityLabel(Text(title))
                            .accessibilityValue(display)
                            .accessibilityIdentifier(row.identifier + ".slider")
                            .accessibilityAdjustableAction { direction in
                                adjust(row.sliderValue(number + (direction == .increment ? setting.step : -setting.step)))
                            }
                            Text(setting.maximum, format: .number)
                        }
                        .font(.system(size: valueSize)).monospacedDigit().foregroundStyle(palette.secondary)
                        .padding(.bottom, .spaceHalf)
                    }
                }
            }
            .readerActionSheet(title, palette: palette, showsBackButton: true)
            .presentationDetents([.medium, .large])
        }
    }

    private func presetLine(_ label: Text, selected: Bool, amount: Text?) -> some View {
        HStack(spacing: .space1) {
            label.font(.system(size: labelSize))
            if selected {
                Image(systemName: "checkmark")
                    .font(.system(size: CGFloat(ReaderSettingMetrics.settingCheckSize), weight: .semibold))
                    .accessibilityHidden(true)
            }
            Spacer()
            if let amount {
                amount.font(.system(size: valueSize)).monospacedDigit()
                    .foregroundStyle(selected ? palette.accent : palette.secondary)
            }
        }
        .foregroundStyle(selected ? palette.accent : palette.foreground)
        .frame(minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight))
        .contentShape(Rectangle())
    }
}

// Keep symbols local to the native UI. Membership, labels and visibility belong to ReaderSettingsCatalog.
private func settingSymbol(_ id: String) -> String {
    switch id {
    case "fontSize", "textAppearance": "textformat.size"
    case "fontFamily": "textformat"
    case "fontWeight": "bold"
    case "theme": "paintpalette"
    case "themeMode": "circle.lefthalf.filled"
    case "imageFilter", "comicAppearance", "comicImage", "comicQuality": "photo"
    case "pdfAppearance": "doc"
    case "lineHeight": "line.3.horizontal"
    case "letterSpacing", "wordSpacing": "arrow.left.and.right"
    case "pageMargin", "measure": "rectangle.inset.filled"
    case "textPageWidth", "pdfPageWidth", "comicPageWidth", "optimalLineLength": "arrow.left.and.right.square"
    case "pdfZoom", "comicZoom": "plus.magnifyingglass"
    case "progressStyle": "chart.bar"
    case "showClock": "clock"
    case "keepScreenAwake": "lightbulb"
    case "turning", "epubAnimation", "comicAnimation": "book.pages"
    case "comicDoubleTap": "hand.tap"
    case "inputBindings": "square.grid.3x3"
    case "swipePageTurn": "hand.draw"
    case "layout", "textSpread", "comicSpread": "rectangle.split.2x1"
    case "textFlow", "comicFlow": "book"
    case "comicDirection", "textReadingProgression": "arrow.left.arrow.right"
    case "comicFit", "pdfFit": "arrow.up.left.and.arrow.down.right"
    case "comicCoverSingle": "rectangle.portrait"
    case "comicPageGap", "columnGap": "arrow.left.and.right"
    case "pdfRotation": "rotate.right"
    case "pdfFlow": "scroll"
    case "pdfLockHorizontal": "lock"
    case "pdfPaper": "doc"
    case "pdfPreserveColors": "paintpalette"
    case "pdfCrop", "pdfCropLeft", "pdfCropTop", "pdfCropRight", "pdfCropBottom": "crop"
    case "speech": "headphones"
    case "speechSpeed": "speedometer"
    case "optimization": "wand.and.stars"
    case "deduplicateIndent", "indentUnindented", "paragraphIndent": "increase.indent"
    case "textWritingMode": "textformat.abc"
    case "paragraphSpacing": "arrow.up.and.down"
    case "textAlign": "text.alignleft"
    case "headingScale": "textformat.size.larger"
    case "ruby": "character.phonetic"
    case "preservePublisherStyles": "doc.richtext"
    case "hyphens": "text.line.first.and.arrowtriangle.forward"
    case "ligatures": "textformat.abc"
    case "marginTop": "arrow.up.to.line"
    case "marginBottom": "arrow.down.to.line"
    case "marginLeft": "arrow.left.to.line"
    case "marginRight": "arrow.right.to.line"
    case "interface": "rectangle.topthird.inset.filled"
    case "showTitle": "book"
    case "showChapter": "list.bullet"
    case "operations": "books.vertical"
    case "reset": "arrow.counterclockwise"
    default: "slider.horizontal.3"
    }
}

private struct ReaderPreferenceDestination: Identifiable {
    let id: String
    var title: LocalizedStringKey {
        id == "advanced" ? "reader.settings.advanced" : LocalizedStringKey("reader.catalog.section." + id)
    }
}

struct ReaderPreferenceSheet<Session: IosReaderControlSession>: View {
    @ObservedObject var session: Session
    @ObservedObject var editor: IosReaderPreferenceEditor
    let palette: ReaderPalette
    let panel: String
    let wideViewport: Bool
    @State private var checkingImages = false
    @State private var layoutMessage: LocalizedStringKey?
    var sheet = ""
    @State private var destination: ReaderPreferenceDestination?
    @State private var showingDevices = false
    @State private var showingFonts = false
    @State private var offline: Bool?
    private var reader: IosReflowableReaderSession? { session as? IosReflowableReaderSession }
    private var rootTitle: LocalizedStringKey { panel == "appearance" ? "reader.appearance" : "reader.settings" }
    private var title: LocalizedStringKey { sheet.isEmpty ? rootTitle : ReaderPreferenceDestination(id: sheet).title }
    private var settingsRoot: Bool { sheet.isEmpty && panel == "settings" }

    private func applicable(_ setting: ReaderSettingDefinition) -> Bool {
        let text = reader?.supportsTextDirectionPreferences == true
        if IosReaderComfortRow.settings.contains(setting.id), session.comfort == nil { return false }
        switch setting.id {
        case "speechVoice", "speechSpeed": return reader?.speech != nil || (session as? IosPdfReaderSession)?.speech != nil
        case "autoRead", "inputBindings": return (session as? IosComicReaderSession)?.guide == nil
        case "customThemes": return text && reader?.styleFiles != nil
        case "imageFilter": return text && (palette.theme == .night || palette.theme == .black)
        default: return text || !setting.availabilityRules.contains("textLayout")
        }
    }

    var body: some View {
        let catalog = ReaderSettingsCatalog.shared
        let sections = catalog.sections.filter { $0.panel == panel && $0.id != "reset" }
        let sectionIDs = Set(sections.map(\.id))
        let preferences = editor.draft.sharedPreferences
        let rows = preferences.map {
            IosReaderSettingRow.visible(
                definitions: catalog.settings.filter { sectionIDs.contains($0.section) && applicable($0) },
                preferences: $0,
                morphology: session.controlMorphology,
                capabilities: session.controlCapabilities,
                nativeUnavailable: session.nativeUnavailableControls,
                wideViewport: wideViewport,
                ready: session.controlReady
            )
        } ?? []
        let groups = IosReaderSettingGroup.groups(sections: sections, rows: rows, sheet: sheet)
        ReaderSettingList(palette: palette) {
            if offline == false && settingsRoot {
                Text("reader.style.notready").font(.footnote).foregroundStyle(palette.secondary)
            }
            if editor.applyFailed || preferences == nil {
                Text("reader.preferences.apply.failed").foregroundStyle(.red).accessibilityIdentifier("reader.preferences.failure")
            }
            if settingsRoot, let change = session.changeLayout {
                Button {
                    checkingImages = true
                } label: {
                    if checkingImages {
                        ProgressView("reader.comic.checking.images")
                    } else if session.controlMorphology == .comic {
                        ReaderSettingLabel(title: Text("reader.comic.switch.ebook"), symbol: "book", palette: palette)
                    } else {
                        ReaderSettingLabel(title: Text("reader.comic.switch.comic"), symbol: "rectangle.split.2x1", palette: palette)
                    }
                }
                .disabled(checkingImages || !session.controlReady)
                .accessibilityIdentifier("reader.image.book.layout")
                .task(id: checkingImages) {
                    guard checkingImages else { return }
                    defer { checkingImages = false }
                    layoutMessage = nil
                    do {
                        if try await change() == false { layoutMessage = "reader.comic.not.image.book" }
                    } catch is CancellationError {
                        return
                    } catch {
                        layoutMessage = "reader.comic.image.book.failed"
                    }
                }
                if let layoutMessage { Text(layoutMessage).foregroundStyle(palette.secondary) }
            }
            if settingsRoot, session.controlMorphology == .comic {
                Text("reader.comic.layout.note").font(.footnote).foregroundStyle(palette.secondary)
            }
            if sheet == "speech", let pdf = session as? IosPdfReaderSession, let speech = pdf.speech, !speech.active {
                Section {
                    Button {
                        speech.play()
                    } label: {
                        ReaderSettingLabel(title: Text("reader.speech.start"), symbol: "headphones", palette: palette)
                    }
                    .accessibilityIdentifier("reader.pdf.speech.start")
                }
            }
            ForEach(groups) { group in
                Section {
                    ForEach(group.rows, id: \.definition.id) { row in
                        if sheet.isEmpty && !row.definition.sheet.isEmpty {
                            detailLink(row, visible: rows)
                        } else {
                            settingRow(row)
                                .disabled(row.unavailableReason != nil)
                            if let reason = row.unavailableReason {
                                Text(LocalizedStringKey(reason)).font(.footnote).foregroundStyle(palette.secondary)
                            }
                        }
                    }
                } header: {
                    if let key = group.heading {
                        Text(LocalizedStringKey(key)).font(.footnote.weight(.medium))
                            .foregroundStyle(palette.secondary).textCase(nil)
                    }
                }
            }
            if sheet.isEmpty, rows.contains(where: { $0.definition.id == "brightness" }), let owner = session.comfort {
                IosReaderBrightnessOptions(owner: owner, editor: editor, palette: palette)
            }
            if settingsRoot { deviceAndReset }
        }
        .accessibilityIdentifier(sheet.isEmpty ? "reader.panel.\(panel)" : "reader.detail.\(sheet)")
        .task {
            if settingsRoot { offline = await reader?.offlineReady() }
        }
        .readerActionSheet(title, palette: palette,
                           closeIdentifier: sheet.isEmpty ? "reader.panel.done" : "reader.action.close")
        .sheet(item: $destination) { detail in
            ReaderPreferenceSheet(session: session, editor: editor, palette: palette, panel: panel,
                                  wideViewport: wideViewport, sheet: detail.id)
                .presentationDetents([.medium, .large])
        }
    }

    private var deviceAndReset: some View {
        Section {
            if let owner = session.comfort, let service = owner.devices {
                ReaderSettingLink(title: Text("reader.comfort.sync"), symbol: "arrow.triangle.2.circlepath",
                                  palette: palette) { showingDevices = true }
                    .accessibilityIdentifier("reader.setting.sync")
                    .sheet(isPresented: $showingDevices) {
                        ReaderDeviceForm(service: service, editor: editor, owner: owner, palette: palette)
                    }
            }
            if let reset = ReaderSettingsCatalog.shared.settings.first(where: { $0.id == "reset" }) {
                Button(role: .destructive) {
                    if let comic = session as? IosComicReaderSession {
                        editor.replace { await comic.resetPreferences() }
                    } else {
                        editor.reset(session.controlMorphology)
                    }
                } label: {
                    ReaderSettingLabel(title: Text(LocalizedStringKey(reset.key)), symbol: settingSymbol(reset.id), palette: palette)
                        .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight), alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(palette.danger)
                .accessibilityIdentifier("reader.setting.reset")
            }
        }
    }

    private func detailLink(_ row: IosReaderSettingRow, visible: [IosReaderSettingRow]) -> some View {
        let detail = ReaderPreferenceDestination(id: row.definition.sheet)
        return ReaderSettingLink(title: Text(detail.title), symbol: settingSymbol(detail.id),
                                 palette: palette, value: summary(row, visible: visible)) { destination = detail }
            .accessibilityIdentifier("reader.group." + detail.id)
    }

    private func summary(_ row: IosReaderSettingRow, visible: [IosReaderSettingRow]) -> Text? {
        switch row.definition.sheet {
        case "advanced", "turning", "operations": return nil
        case "interface":
            let active = visible.filter {
                $0.definition.sheet == "interface" && ($0.definition.id == "progressStyle" ? $0.value != "hidden" : $0.value == "true")
            }
            if active.isEmpty { return Text("reader.catalog.option.READER_PROGRESS_STYLE_OPTIONS.hidden") }
            return active.map { Text(LocalizedStringKey($0.definition.key)) }
                .reduce(nil as Text?) { result, next in result.map { $0 + Text(verbatim: " · ") + next } ?? next }
        case "speech": return Text(verbatim: speechSpeed)
        case "optimization": return Text(editor.draft.smartOptimization ? "reader.setting.enabled" : "reader.setting.disabled")
        case "textAppearance":
            guard let line = visible.first(where: { $0.definition.id == "lineHeight" }) else { return nil }
            return Text(LocalizedStringKey(line.definition.key)) + Text(verbatim: " · ") + line.amount(Double(line.value) ?? line.minimum)
        case "comicAppearance", "pdfAppearance":
            return visible.first { $0.definition.sheet == row.definition.sheet && $0.definition.id.hasSuffix("Zoom") }?.optionTitle
        default:
            return row.options.isEmpty ? nil : row.optionTitle
        }
    }

    private var speechSpeed: String {
        editor.draft.speechSpeed.formatted(.number.precision(.fractionLength(1))) + "×"
    }

    @ViewBuilder private func settingRow(_ row: IosReaderSettingRow) -> some View {
        let setting = row.definition
        let label = Text(LocalizedStringKey(setting.key))
        let symbol = settingSymbol(setting.id)
        if setting.id == "comicDoubleTap", let comic = session as? IosComicReaderSession {
            ReaderSettingPicker(title: LocalizedStringKey(setting.key), symbol: symbol, palette: palette,
                                selected: comic.doubleTapAction.wireValue, options: row.options.map {
                ReaderSettingChoice(id: $0.value, title: Text(LocalizedStringKey($0.key)))
            }, compact: true) { value in
                comic.doubleTapAction = ComicDoubleTapAction.companion.fromStored(value: value, legacyGuide: false)
            }
            .accessibilityIdentifier(row.identifier)
        } else if setting.id == "autoRead", let comic = session as? IosComicReaderSession {
            ReaderAutoLink(owner: comic, title: label, palette: palette)
        } else if setting.id == "autoRead", let pdf = session as? IosPdfReaderSession {
            ReaderAutoLink(owner: pdf, title: label, palette: palette)
        } else if let owner = session.comfort, IosReaderComfortRow.settings.contains(setting.id) {
            IosReaderComfortRow(owner: owner, editor: editor, id: setting.id, title: label, palette: palette)
                .accessibilityIdentifier(row.identifier)
        } else if setting.id == "theme" {
            ReaderSettingLine(title: label, symbol: symbol, palette: palette, stacksControls: true) {
                IosReaderThemeStrip(editor: editor, files: reader?.supportsTextDirectionPreferences == true ? reader?.styleFiles : nil,
                                    palette: palette)
            }
        } else if setting.id == "customThemes", let files = reader?.styleFiles {
            IosReaderPaperSettings(editor: editor, files: files, palette: palette)
                .accessibilityIdentifier(row.identifier)
        } else if setting.id == "fontFamily", let files = reader?.styleFiles {
            let font = editor.draft.personal.fonts.first { $0.id == editor.draft.personal.chineseFont }
            ReaderSettingLink(title: label, symbol: symbol, palette: palette,
                              value: font.map { Text(verbatim: $0.name) } ?? row.optionTitle) { showingFonts = true }
                .accessibilityIdentifier(row.identifier)
                .sheet(isPresented: $showingFonts) {
                    IosReaderStyleEditor(editor: editor, files: files, palette: palette)
                        .presentationDetents([.medium, .large])
                }
        } else if setting.id == "speechVoice" {
            ReaderSpeechVoicePicker(selected: editor.binding(\.speechVoice), palette: palette)
                .accessibilityIdentifier(row.identifier)
        } else if setting.id == "speechSpeed" {
            let rate = editor.draft.speechSpeed
            let maximum = Double(AVSpeechUtteranceMaximumSpeechRate / AVSpeechUtteranceDefaultSpeechRate)
            ReaderSettingAmount(title: label, symbol: symbol, palette: palette, value: speechSpeed,
                                identifier: row.identifier, canDecrease: rate > 0.1, canIncrease: rate < maximum) { delta in
                editor.change { $0.speechSpeed = min(maximum, max(0.1, ((rate * 10).rounded() + Double(delta)) / 10)) }
            }
        } else if setting.kind == "toggle" {
            Toggle(isOn: Binding(
                get: { row.value == "true" || row.value == "system" },
                set: { editor.changeSetting(setting, value: setting.id == "themeMode" ? ($0 ? "system" : "manual") : String($0)) }
            )) {
                ReaderSettingLabel(title: label, symbol: symbol, palette: palette)
            }
            .toggleStyle(PanelToggleStyle(palette: palette))
            .modifier(ReaderOptionFocus(palette: palette))
            .accessibilityIdentifier(row.identifier)
        } else if !row.options.isEmpty && (setting.step > 0 || setting.id == "fontWeight") {
            ReaderPresetLink(row: row, palette: palette, choose: { editor.changeSetting(setting, value: $0) },
                             adjust: { stepSetting(setting, value: $0) })
        } else if setting.kind == "number" {
            numberRow(row, label: label, symbol: symbol)
        } else {
            picker(row, symbol: symbol)
                .accessibilityIdentifier(row.identifier)
        }
    }

    @ViewBuilder private func numberRow(_ row: IosReaderSettingRow, label: Text, symbol: String) -> some View {
        let setting = row.definition
        let number = Double(row.value) ?? setting.minimum
        if !setting.maximum.isFinite {
            let automatic = number == 0 && ["optimalLineLength", "columnGap", "headingScale"].contains(setting.id)
            let initial = setting.id == "optimalLineLength" ? 32.0 : setting.id == "columnGap" ? 24.0 : 1.2
            let suffix = setting.unit.isEmpty ? "" : " " + setting.unit
            let amount = number.formatted() + suffix
            let display = automatic ? String(localized: "reader.style.auto") : amount
            ReaderSettingAmount(title: label, symbol: symbol, palette: palette, value: display,
                                identifier: row.identifier, canDecrease: number > setting.minimum,
                                canIncrease: number < setting.maximum) { delta in
                let next = automatic && delta > 0 ? initial : number + Double(delta) * setting.step
                stepSetting(setting, value: min(setting.maximum, max(setting.minimum, next)))
            }
        } else {
            ReaderSettingLine(title: label, symbol: symbol, palette: palette, stacksControls: true) {
                HStack(spacing: .space1) {
                    // A native stepped slider adds a second row of ticks. Snap the binding instead.
                    Slider(value: Binding(get: { number }, set: { value in
                        let snapped = row.sliderValue(value)
                        if snapped != number { stepSetting(setting, value: snapped) }
                    }), in: setting.minimum ... setting.maximum) { label }
                        .labelsHidden()
                        .controlSize(.small)
                        .frame(maxWidth: 136, minHeight: .iosMinimumTouchTarget)
                        .accessibilityLabel(label)
                        .accessibilityValue(row.optionTitle)
                        .accessibilityIdentifier(row.identifier)
                        .accessibilityAdjustableAction { direction in
                            let delta = direction == .increment ? setting.step : -setting.step
                            stepSetting(setting, value: row.sliderValue(number + delta))
                        }
                    ZStack(alignment: .trailing) {
                        Text(1.0, format: .percent.precision(.fractionLength(0))).hidden()
                        row.optionTitle
                    }
                    .monospacedDigit().foregroundStyle(palette.secondary).fixedSize()
                }
            }
        }
    }

    private func picker(_ row: IosReaderSettingRow, symbol: String) -> some View {
        let setting = row.definition
        var options = row.options.map { ReaderSettingChoice(id: $0.value, title: Text(LocalizedStringKey($0.key))) }
        if !options.contains(where: { $0.id == row.selected }) {
            options.append(ReaderSettingChoice(id: row.selected, title: row.optionTitle))
        }
        return ReaderSettingPicker(title: LocalizedStringKey(setting.key), symbol: symbol, palette: palette,
                                   selected: row.selected, options: options, compact: !sheet.isEmpty) { value in
            editor.changeSetting(setting, value: value)
        }
    }

    private func stepSetting(_ setting: ReaderSettingDefinition, value: Double) {
        let next = setting.step >= 1 ? String(Int(value.rounded())) : String((value * 100).rounded() / 100)
        editor.changeSetting(setting, value: next)
    }
}

struct ReaderEmptyState: View {
    let title: LocalizedStringKey
    let systemImage: String

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: systemImage).font(.title3).accessibilityHidden(true)
            Text(title).font(.subheadline).multilineTextAlignment(.center)
        }
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(24)
    }
}
