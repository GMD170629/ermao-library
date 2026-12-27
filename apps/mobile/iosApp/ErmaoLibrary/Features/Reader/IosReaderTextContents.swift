import SwiftUI
@preconcurrency import ErmaoShared

struct IosReaderTextContents: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var session: IosReflowableReaderSession
    let palette: ReaderPalette
    @State private var section = IosReaderDirectory.chapters
    @State private var query = ""
    @State private var folded = Set<String>()
    @State private var visible: [IosReaderTocEntry] = []
    @State private var outline: ErmaoShared.ReaderOutline?
    @State private var branches = Set<String>()
    @State private var pending: String?
    @State private var failed = false
    @State private var positioned = false
    @State private var centering = false
    @State private var locateRequest = 0
    @FocusState private var editing: Bool

    private var entries: [IosReaderTocEntry] {
        section == .chapters ? session.tableOfContents : session.directories[section] ?? []
    }
    private var options: [IosReaderDirectory] {
        var choices: [IosReaderDirectory] = session.tableOfContents.isEmpty ? [] : [.chapters]
        if session.volumes?.multiple == true || session.volumes?.failed == true { choices.append(.volumes) }
        return choices + [.pages, .illustrations, .tables, .audio, .video].filter {
            session.directories[$0] != nil
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            if failed {
                Text("reader.toc.failed").font(.footnote).foregroundStyle(.red).padding(.horizontal)
            }
            if options.count > 1 || canFold || canLocate { toolbar }
            if section == .volumes, let volumes = session.volumes {
                IosReaderVolumesPanel(session: session, volumes: volumes, palette: palette, selectCurrent: { select($0) })
            } else {
                chapterList
            }
        }
        .padding(.top, .space1)
        .background(palette.background.ignoresSafeArea())
        .readerActionSheet("reader.toc", palette: palette, closeIdentifier: "reader.panel.done")
        .onAppear {
            guard outline == nil else { return }
            if entries.isEmpty { section = options.first ?? .chapters }
            resetSection()
        }
        .task { await session.loadVolumes() }
        .onChange(of: options) { _, choices in
            if !choices.contains(section) { section = choices.first ?? .chapters }
        }
        .onChange(of: section) { _, _ in resetSection() }
        .onChange(of: query) { _, _ in filter() }
        .onChange(of: session.currentNavigationEntryID) { _, _ in locateOnce() }
        .onChange(of: session.controlNavigationReady) { _, _ in locateOnce() }
    }

    private var canFold: Bool { section != .volumes && !branches.isEmpty && query.isEmpty }
    private var canLocate: Bool { section == .chapters && session.currentNavigationEntryID != nil }

    private func symbol(for section: IosReaderDirectory) -> String {
        switch section {
        case .chapters: "doc.text"
        case .volumes: "books.vertical"
        case .pages: "doc"
        case .illustrations: "photo"
        case .tables: "tablecells"
        case .audio: "headphones"
        case .video: "video"
        }
    }

    private var toolbar: some View {
        HStack(spacing: .space1Half) {
            if options.count > 1 {
                Menu {
                    Picker("reader.toc", selection: $section) {
                        ForEach(options) { option in
                            Label(LocalizedStringKey(option.label), systemImage: symbol(for: option)).tag(option)
                        }
                    }
                } label: {
                    HStack(spacing: .spaceHalf) {
                        ReaderPanelToolLabel(title: LocalizedStringKey(section.label), symbol: symbol(for: section))
                        Image(systemName: "chevron.down")
                            .font(.system(size: CGFloat(ReaderSettingMetrics.settingChevronSize))).accessibilityHidden(true)
                    }
                }.foregroundStyle(palette.foreground)
            }
            Spacer(minLength: 0)
            if canFold {
                let collapsed = folded == branches
                Button {
                    folded = collapsed ? [] : branches
                    filter()
                } label: {
                    ReaderPanelToolLabel(title: collapsed ? "reader.toc.expand_all" : "reader.toc.collapse_all",
                                         symbol: collapsed ? "arrow.up.and.down" : "arrow.down.and.up")
                }
            }
            if canLocate {
                Button { locate() } label: {
                    ReaderPanelToolLabel(title: "reader.toc.current", symbol: "scope")
                }.accessibilityIdentifier("reader.toc.current")
            }
        }
        .buttonStyle(.plain)
        .foregroundStyle(palette.accent)
        .padding(.horizontal, .space2)
    }

    @ViewBuilder private var chapterList: some View {
        if entries.isEmpty {
            ReaderEmptyState(title: "reader.toc.empty", systemImage: "list.bullet")
        } else {
            searchableList
        }
    }

    private var searchableList: some View {
        ScrollViewReader { proxy in
            VStack(spacing: 0) {
                ReaderPanelSearch(hint: section == .chapters ? "reader.toc.search" : "reader.toc.search_item",
                                  palette: palette, query: $query, focus: $editing, identifier: "reader.toc.search") {
                    if visible.count == 1, let first = visible.first, first.href != nil { select(first) }
                }
                .padding(.horizontal, .space2)
                if outline == nil {
                    Spacer()
                } else if visible.isEmpty {
                    ReaderEmptyState(title: query.isEmpty ? "reader.toc.empty" : "reader.toc.no_matches", systemImage: "list.bullet")
                } else {
                    ReaderSettingList(palette: palette) {
                        ForEach(visible) { entry in row(entry) }
                    }
                    .scrollDismissesKeyboard(.interactively)
                    .opacity(centering && query.isEmpty ? 0 : 1)
                    .task(id: locateRequest) {
                        defer { if !Task.isCancelled { centering = false } }
                        guard locateRequest > 0, section == .chapters, query.isEmpty,
                              let id = session.currentNavigationEntryID else { return }
                        await Task.yield()
                        if !Task.isCancelled { proxy.scrollTo(id, anchor: .center) }
                    }
                }
            }
        }
    }

    private func row(_ entry: IosReaderTocEntry) -> some View {
        let current = session.currentNavigationEntryID == entry.id
        let branch = branches.contains(entry.id)
        let count = section == .chapters ? session.textTools?.counts[entry.title] ?? 0 : 0
        return HStack(spacing: 0) {
            Button { if entry.href != nil { select(entry) } else { toggle(entry) } } label: {
                ReaderChapterLabel(title: entry.title, palette: palette, symbol: branch ? "folder" : symbol(for: section),
                                   branch: branch, current: current, pending: pending == entry.id,
                                   visited: session.visited.contains(entry.id), noteCount: count)
            }
            .buttonStyle(.plain)
            .disabled(pending != nil || entry.href == nil && !branch)
            .accessibilityAddTraits(current ? .isSelected : [])
            if branch && query.isEmpty {
                let expanded = !folded.contains(entry.id)
                ReaderChapterToggle(expanded: expanded, palette: palette,
                                    title: expanded ? "reader.toc.fold" : "reader.toc.expand") { toggle(entry) }
                    .accessibilityValue(Text(verbatim: entry.title))
            }
        }
        .padding(.leading, query.isEmpty ? min(CGFloat(entry.depth) * .space1Half, 72) : 0)
        .listRowBackground(current ? palette.accent.opacity(0.08) : palette.surface)
        .id(entry.id)
    }

    private func resetSection() {
        query = ""
        failed = false
        folded = []
        positioned = false
        centering = false
        let index = ErmaoShared.ReaderOutline(entries: entries.map { entry in
            ErmaoShared.ReaderOutlineEntry(id: entry.id, title: entry.title, depth: Int32(entry.depth), navigable: entry.href != nil)
        })
        outline = index
        branches = index.branches
        filter()
        locateOnce()
    }

    private func filter() {
        let source = entries
        visible = outline?.visible(query: query, folded: folded).compactMap { number in
            let index = number.intValue
            return source.indices.contains(index) ? source[index] : nil
        } ?? []
    }

    private func locateOnce() {
        guard !positioned, session.controlNavigationReady, section == .chapters, query.isEmpty else { return }
        locate()
    }

    private func locate() {
        guard let id = session.currentNavigationEntryID, let ordinal = session.chapterIndex.ordinal(id) else { return }
        centering = !positioned
        positioned = true
        editing = false
        query = ""
        folded.subtract(outline?.ancestors(index: Int32(ordinal)) ?? [])
        filter()
        locateRequest += 1
    }

    private func toggle(_ entry: IosReaderTocEntry) {
        if !folded.insert(entry.id).inserted { folded.remove(entry.id) }
        if !query.isEmpty {
            if let index = entries.firstIndex(where: { $0.id == entry.id }) {
                folded.subtract(outline?.ancestors(index: Int32(index)) ?? [])
            }
            folded.remove(entry.id)
            query = ""
        }
        filter()
    }

    private func select(_ entry: IosReaderTocEntry) {
        guard pending == nil else { return }
        editing = false
        pending = entry.id
        failed = false
        Task {
            finish(await session.selectEntry(entry, jump: section == .pages ? .seek : nil))
            pending = nil
        }
    }

    private func finish(_ moved: Bool) {
        if moved {
            if session.visit.consulting { session.controlsVisible = false }
            dismiss()
        } else { failed = true }
    }
}

struct IosReaderVisitBar: View {
    @ObservedObject var session: IosReflowableReaderSession
    let palette: ReaderPalette
    @State private var failed = false
    @State private var minimized = false

    var body: some View {
        if minimized && !session.visit.recovery {
            Button { minimized = false } label: {
                HStack(spacing: 4) {
                    Text("reader.toc.mini")
                    Image(systemName: "chevron.up")
                }
                .font(.caption.weight(.medium)).foregroundStyle(palette.foreground)
                .padding(.horizontal, 12).padding(.vertical, 6)
                .background(palette.surface, in: Capsule())
                .overlay(Capsule().stroke(palette.divider))
                .frame(minHeight: .iosMinimumTouchTarget)
            }.accessibilityLabel(Text("reader.toc.maximize"))
        } else {
            expandedBar
        }
    }

    private var expandedBar: some View {
        VStack(spacing: 6) {
            if session.visit.recovery {
                Text("reader.toc.recover").font(.subheadline.weight(.semibold))
                if let context = session.visit.context {
                    Text(context).font(.caption).lineLimit(2).foregroundStyle(palette.secondary)
                }
            } else if let tools = session.textTools, tools.selected != nil {
                IosReaderSearchStepper(tools: tools, failed: $failed)
            } else {
                Text("reader.toc.consulting").font(.caption).foregroundStyle(palette.secondary)
            }
            if failed { Text("reader.toc.failed").font(.footnote).foregroundStyle(.red) }
            HStack(spacing: 2) {
                if session.textTools?.selected == nil {
                    Button { Task { await session.goPrevious() } } label: {
                        Image(systemName: "chevron.backward").frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                    }.accessibilityLabel(Text("reader.toc.prev_page"))
                }
                if session.visit.recovery {
                    Button("reader.toc.manual") {
                        session.controlsVisible = true
                        session.activeControlPanel = .contents
                    }.frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                } else {
                    Button("reader.toc.restore") {
                        Task { failed = !(await session.travel(.restore)) }
                    }.frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                }
                Button("reader.toc.commit") {
                    Task { failed = !(await session.continueHere()) }
                }.frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                if session.textTools?.selected == nil {
                    Button { Task { await session.goNext() } } label: {
                        Image(systemName: "chevron.forward").frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                    }.accessibilityLabel(Text("reader.toc.next_page"))
                }
                if !session.visit.recovery {
                    Button { minimized = true } label: {
                        Image(systemName: "chevron.down").frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                    }.accessibilityLabel(Text("reader.toc.minimize"))
                }
            }.disabled(session.visit.pending).font(.subheadline)
        }
        .padding(.horizontal, 8).padding(.top, 10)
        .tint(palette.accent).foregroundStyle(palette.foreground)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(palette.divider))
        .padding(.horizontal, 12)
    }
}

struct IosReaderNoteSheet: View {
    @ObservedObject var session: IosReflowableReaderSession
    let note: IosReaderFootnote
    let palette: ReaderPalette
    @State private var detent = PresentationDetent.medium
    @State private var failed = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text(note.text)
                    .font(.body).lineSpacing(4).textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                ForEach(note.references) { reference in
                    Button { follow(reference.href) } label: {
                        Label(reference.title, systemImage: "link").frame(minHeight: .iosMinimumTouchTarget)
                    }
                }
                if failed { Text("reader.toc.failed").foregroundStyle(.red).font(.footnote) }
            }.padding()
        }
        .safeAreaInset(edge: .bottom) {
            HStack {
                Button { detent = detent == .medium ? .large : .medium } label: {
                    Image(systemName: detent == .medium ? "arrow.up.left.and.arrow.down.right" : "arrow.down.right.and.arrow.up.left")
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                }.accessibilityLabel(Text(LocalizedStringKey(detent == .medium ? "reader.toc.expand_note" : "reader.toc.collapse_note")))
                Spacer()
                Button("reader.toc.original") { follow(note.id) }.frame(minHeight: .iosMinimumTouchTarget)
            }.padding(.horizontal, .space2).background(palette.surface)
        }
        .readerActionSheet("reader.toc.note", palette: palette, closeLabel: "reader.toc.close_note")
        .disabled(session.visit.pending)
        .presentationDetents([.medium, .large], selection: $detent)
        .presentationContentInteraction(.scrolls)
    }

    private func follow(_ href: String) {
        Task { failed = !(await session.followFootnote(href)) }
    }
}
