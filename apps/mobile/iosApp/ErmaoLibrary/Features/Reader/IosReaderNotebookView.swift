import SwiftUI
import UIKit
import UniformTypeIdentifiers
@preconcurrency import ErmaoShared

private struct ReaderNoteDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.plainText, UTType(filenameExtension: "md") ?? .plainText] }
    var content: String
    var filename = ""
    var markdown = false
    init(_ value: String, title: String, markdown: Bool) {
        content = value
        self.markdown = markdown
        filename = title + (markdown ? ".md" : ".txt")
    }
    init(configuration: ReadConfiguration) throws {
        content = String(decoding: configuration.file.regularFileContents ?? Data(), as: UTF8.self)
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(content.utf8))
    }
}

struct IosReaderNotebookView: View {
    private enum Tab: String { case bookmarks, notes }
    @ObservedObject var session: IosReflowableReaderSession
    @ObservedObject var tools: IosReaderTextTools
    let palette: ReaderPalette
    @State private var filtering = false
    @FocusState private var editing: Bool
    @State private var tab = Tab.bookmarks
    @State private var query = ""
    @State private var color = ""
    @State private var style = ""
    @State private var rename: IosReaderBookmarkRecord?
    @State private var name = ""
    @State private var renameFailed = false
    @State private var failed = false
    @State private var managing = false
    @State private var selected: Set<String> = []
    @State private var deleting = false
    @State private var document: ReaderNoteDocument?
    @StateObject private var feedback = OperationFeedbackPresenter()

    private var marks: [ReaderNote] {
        tools.state.notes.filter { ReaderMarks.shared.matches(note: $0.value, query: query, color: color, style: style) }
    }

    private var selection: [ReaderNote] { managing ? marks.filter { selected.contains($0.id) } : marks }

    var body: some View {
        VStack(spacing: .space1) {
            PanelSegments(palette: palette) {
                PanelTab(title: "reader.bookmarks", symbol: "bookmark", selected: tab == .bookmarks,
                               palette: palette) { tab = .bookmarks }
                    .accessibilityIdentifier("reader.notes.bookmarks")
                PanelTab(title: "reader.notes.marks", symbol: "highlighter", selected: tab == .notes,
                               palette: palette) { tab = .notes }
                    .accessibilityIdentifier("reader.notes.marks")
            }
            .padding(.horizontal, .space2)
            if failed { Text("reader.navigation.failed").font(.footnote) }
            if let message = tools.message { Text(message).font(.footnote).foregroundStyle(palette.secondary) }
            switch tab {
            case .bookmarks:
                ReaderBookmarkList(bookmarks: session.bookmarks, pending: session.bookmarkSyncPending,
                                   palette: palette, query: $query, current: session.currentBookmarkActive,
                                   toggle: { Task { await session.toggleCurrentBookmark() } }, rename: { mark in
                    name = mark.label
                    renameFailed = false
                    rename = mark
                }, goTo: { id in
                    Task { failed = !(await session.goToBookmark(id: id)) }
                }, remove: { session.removeBookmark(id: $0) })
            case .notes: notes
            }
        }
        .padding(.top, .space1)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(palette.background.ignoresSafeArea())
        .readerActionSheet("reader.notes.title", palette: palette, closeIdentifier: "reader.panel.done")
        .onChange(of: tab) { _, _ in
            query = ""
            failed = false
            managing = false
            selected = []
            editing = false
        }
        .sheet(item: $tools.editor) { draft in
            IosReaderAnnotationEditor(tools: tools, draft: draft, palette: palette, parent: "reader.notes.title")
        }
        .sheet(isPresented: Binding(
            get: { rename != nil }, set: { if !$0 { rename = nil } }
        )) {
            VStack(alignment: .leading, spacing: .space2) {
                TextField("reader.notes.bookmark_label", text: $name)
                    .textFieldStyle(.roundedBorder)
                if renameFailed { Text("reader.notes.invalid_name").font(.footnote) }
                ReaderActionRow(palette: palette) {
                    Button("reader.notes.save", systemImage: "checkmark") {
                        if let mark = rename, session.renameBookmark(id: mark.id, label: name) {
                            rename = nil
                        } else { renameFailed = true }
                    }
                    .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .padding()
            .readerActionSheet("reader.notes.bookmark_rename", parent: "reader.notes.title", palette: palette)
            .presentationDetents([.height(260), .large])
        }
    }

    private var search: some View {
        let count = [color, style].filter { !$0.isEmpty }.count
        let label = count == 0 ? String(localized: "reader.notes.filters")
            : String(localized: "reader.notes.active_filters").replacingOccurrences(of: "{count}", with: count.formatted())
        return HStack(spacing: .space1) {
            ReaderPanelSearch(hint: "reader.notes.filter", palette: palette, query: $query, focus: $editing,
                              identifier: "reader.notes.search.field") { editing = false }
            Button {
                editing = false
                filtering.toggle()
            } label: {
                ReaderPanelToolLabel(title: "reader.notes.filters", symbol: "slider.horizontal.3")
                    .overlay(alignment: .topTrailing) {
                        if count > 0 { Circle().fill(palette.accent).frame(width: 6, height: 6).padding(.top, 5) }
                    }
            }
            .buttonStyle(.plain)
            .foregroundStyle(filtering || count > 0 ? palette.accent : palette.secondary)
            .accessibilityLabel(Text(verbatim: label))
            .accessibilityIdentifier("reader.notes.filters")
            .accessibilityAddTraits(filtering ? .isSelected : [])
        }.padding(.horizontal, .space2)
    }

    private var syncStatus: NoteSyncStatus? {
        if tools.syncFailed {
            return NoteSyncStatus(label: "reader.notes.sync_retry", detail: "reader.notes.failed", retry: { tools.synchronize() })
        }
        if tools.canSync && tools.state.needsSync {
            return NoteSyncStatus(label: "reader.notes.sync_wait", detail: "reader.notes.pending")
        }
        return nil
    }

    private var actions: some View {
        HStack {
            let all = !marks.isEmpty && marks.count == selection.count
            Button {
                selected = all ? [] : Set(marks.map(\.id))
            } label: {
                ReaderPanelToolLabel(title: all ? "reader.notes.deselect" : "reader.notes.select_all",
                                     symbol: all ? "square" : "checkmark.square")
            }
            Spacer()
            Text(String(localized: "reader.notes.picked").replacingOccurrences(of: "{count}", with: selection.count.formatted()))
                .monospacedDigit().foregroundStyle(palette.foreground)
            Spacer()
            Button { managing = false; selected = [] } label: {
                ReaderPanelToolLabel(title: "reader.notes.done", symbol: "checkmark")
            }
        }
        .font(.footnote).tint(palette.accent).frame(minHeight: .iosMinimumTouchTarget).padding(.horizontal)
    }

    private var batchBar: some View {
        ReaderActionRow(palette: palette) {
            Button { export(markdown: true) } label: {
                Label { Text(verbatim: "Markdown") } icon: { Image(systemName: "arrow.down.to.line") }
            }.accessibilityLabel(Text("reader.notes.export_md"))
            Button { export(markdown: false) } label: {
                Label { Text(verbatim: "TXT") } icon: { Image(systemName: "arrow.down.to.line") }
            }.accessibilityLabel(Text("reader.notes.export_txt"))
            Button(role: .destructive) { deleting = true } label: { Label("reader.notes.delete", systemImage: "trash") }
                .accessibilityLabel(Text("reader.notes.remove_selected"))
                .disabled(tools.state.conflicts.contains { selected.contains($0.id) })
        }
        .disabled(selection.isEmpty).padding(.horizontal).padding(.vertical, .spaceHalf).background(palette.surface)
    }

    private var notes: some View {
        let visible = marks
        return VStack(spacing: 0) {
            if managing { actions }
            else {
                search
                if filtering {
                    IosMarkChoices(color: $color, style: $style, palette: palette, filtering: true, compact: true)
                        .padding(.horizontal, .space2).padding(.top, .spaceHalf)
                }
                if !tools.state.notes.isEmpty || syncStatus != nil {
                    NoteToolbar(palette: palette, count: visible.count, status: syncStatus, export: export(markdown:), inReader: true) {
                        Button { editing = false; managing = true; selected = [] } label: {
                            ReaderPanelToolLabel(title: "reader.notes.manage", symbol: "checklist")
                        }.disabled(visible.isEmpty)
                    }
                }
            }
            ReaderSettingList(palette: palette) {
                if tools.storageFailed { Text("reader.notes.not_saved").font(.footnote) }
                ForEach(tools.state.conflicts, id: \.id) { conflict in
                    ReaderConflictView(tools: tools, conflict: conflict, palette: palette)
                }
                if visible.isEmpty && tools.state.conflicts.isEmpty {
                    ReaderSettingLabel(title: Text(tools.state.notes.isEmpty ? "reader.notes.empty" : "reader.notes.no_marks"),
                                       symbol: "highlighter", palette: palette).foregroundStyle(palette.secondary)
                }
                ForEach(Array(visible.enumerated()), id: \.element.id) { index, note in
                    VStack(alignment: .leading, spacing: .space1) {
                        if index == 0 || visible[index - 1].value.chapter != note.value.chapter {
                            Text(verbatim: note.value.chapter).font(.footnote.weight(.medium))
                                .foregroundStyle(palette.secondary).lineLimit(2)
                        }
                        noteRow(note)
                    }
                    .padding(.vertical, .space1)
                    .listRowBackground(managing && selected.contains(note.id) ? palette.accent.opacity(0.08) : palette.surface)
                }
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) { if managing { batchBar } }
        .sheet(isPresented: $deleting) {
            let message = String(localized: "reader.notes.confirm_batch").replacingOccurrences(of: "{count}", with: selection.count.formatted())
            ReaderConfirmation(title: "reader.notes.delete", message: Text(verbatim: message),
                               parent: "reader.notes.title", palette: palette, cancel: { deleting = false }) {
                deleting = false
                if tools.remove(selection.map(\.id)) { selected = []; managing = false }
            }
        }
        .modifier(NoteFileExporter(document: $document, feedback: feedback))
    }

    private func activate(_ note: ReaderNote) {
        if managing {
            if !selected.insert(note.id).inserted { selected.remove(note.id) }
        } else { Task { await tools.openNote(note.id) } }
    }

    private func noteRow(_ note: ReaderNote) -> some View {
        Button { activate(note) } label: {
            HStack(alignment: .top, spacing: .space1) {
                if managing { PanelSelectionMark(checked: selected.contains(note.id), palette: palette) }
                else { ReaderSettingIcon(symbol: note.value.body.isEmpty ? "highlighter" : "square.and.pencil", tint: palette.secondary) }
                ReaderAnnotationSummary(quote: note.value.quote, bodyText: note.value.body, tags: note.value.tags,
                    color: note.value.color, style: note.value.style, time: note.value.updatedAt,
                    previous: note.value.anchor.edition != tools.edition, palette: palette, inReader: true)
            }
            .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(managing && selected.contains(note.id) ? .isSelected : [])
        .contextMenu {
            if !managing {
                Button("reader.notes.edit", systemImage: "pencil") { tools.edit(note.id) }
                Button("reader.notes.go", systemImage: "book") { activate(note) }
                Button("reader.notes.copy_quote", systemImage: "doc.on.doc") { tools.copy(note.value) }
                Button("reader.notes.select_many", systemImage: "checkmark.square") { managing = true; selected = [note.id] }
            }
        }
    }

    private func export(markdown: Bool) {
        let title = tools.state.title
        document = ReaderNoteDocument(ReaderMarks.shared.export(notes: selection, title: title, markdown: markdown),
                                      title: title, markdown: markdown)
    }
}

private struct ReaderConflictView: View {
    @ObservedObject var tools: IosReaderTextTools
    let conflict: ReaderNoteEntry
    let palette: ReaderPalette

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Label("reader.notes.conflict", systemImage: "arrow.triangle.branch").font(.headline)
            version("reader.notes.local", value: conflict.pending?.value)
            version("reader.notes.synced", value: conflict.remote?.value)
            ReaderActionRow(palette: palette) {
                if conflict.pending?.value == nil {
                    Button(role: .destructive) { tools.resolve(conflict.id, keep: true) } label: {
                        Label("reader.notes.delete_anyway", systemImage: "trash")
                    }
                } else {
                    Button("reader.notes.keep_copy", systemImage: "doc.on.doc") { tools.resolve(conflict.id, keep: true) }
                }
                Button("reader.notes.keep_remote", systemImage: "checkmark.icloud") { tools.resolve(conflict.id, keep: false) }
            }
        }.padding(.vertical, 6)
    }

    private func version(_ label: LocalizedStringKey, value: ReaderAnnotation?) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
            if let value {
                IosReaderMarkedQuote(quote: value.quote, color: value.color, style: value.style)
                if !value.body.isEmpty { Text(value.body) }
                if !value.tags.isEmpty { Text(value.tags.map { "#" + $0 }.joined(separator: "  ")).font(.caption) }
            } else { Text("reader.notes.deleted") }
        }.font(.subheadline)
    }
}

private struct ReaderAnnotationSummary: View {
    let quote: String
    let bodyText: String
    let tags: [String]
    let color: String
    let style: String
    let time: Int64
    let previous: Bool
    let palette: ReaderPalette
    var source = ""
    var inReader = false
    @ScaledMetric(relativeTo: .subheadline) private var labelSize = CGFloat(ReaderSettingMetrics.settingLabelSize)
    @ScaledMetric(relativeTo: .subheadline) private var valueSize = CGFloat(ReaderSettingMetrics.settingValueSize)

    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            if !source.isEmpty { Text(source).font(.caption).foregroundStyle(palette.secondary).lineLimit(2) }
            Text(quote).font(inReader ? .system(size: labelSize) : .body).foregroundStyle(palette.foreground).lineLimit(4)
            if !bodyText.isEmpty { Text(bodyText).font(inReader ? .system(size: valueSize) : .subheadline).lineLimit(4) }
            if !tags.isEmpty {
                Text(tags.map { "#" + $0 }.joined(separator: "  ")).font(.caption).foregroundStyle(palette.secondary).lineLimit(2)
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 4) { kind; Text("·"); date }
                VStack(alignment: .leading) { kind; date }
            }.font(.caption).foregroundStyle(palette.secondary)
            if previous { Label("reader.notes.previous_version", systemImage: "book.closed").font(.footnote) }
        }
        .padding(.leading, 12)
        .overlay(alignment: .leading) {
            Capsule().fill(Color(hex: ReaderMarks.shared.tint(color: color))).frame(width: 3)
        }
        .multilineTextAlignment(.leading)
    }

    private var kind: some View {
        HStack(spacing: 4) {
            Text(LocalizedStringKey("reader.notes." + color))
            Text("·")
            Text(LocalizedStringKey("reader.notes." + style))
        }
    }

    private var date: some View {
        let date = Date(timeIntervalSince1970: Double(time) / 1000)
        return Text(date.formatted(date: Calendar.current.isDateInToday(date) ? .omitted : .abbreviated, time: .shortened))
    }
}

private struct NoteFileExporter: ViewModifier {
    @Binding var document: ReaderNoteDocument?
    let feedback: OperationFeedbackPresenter

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottom) {
                OperationFeedbackOverlay(presenter: feedback, clearsOnDisappear: false)
            }
            .fileExporter(isPresented: Binding(
                get: { document != nil }, set: { if !$0 { document = nil } }
            ), document: document,
            contentType: document?.markdown == true ? UTType(filenameExtension: "md") ?? .plainText : .plainText,
            defaultFilename: document?.filename) { result in
                switch result {
                case .success: feedback.present(message: String(localized: "reader.notes.exported"), kind: .success)
                case .failure: feedback.present(message: String(localized: "reader.notes.not_saved"), kind: .failure)
                }
            }
    }
}

private struct NoteSearchBar: View {
    let palette: ReaderPalette
    let hint: LocalizedStringKey
    @Binding var query: String
    @Binding var color: String
    @Binding var style: String
    var allowsFilters = true
    @State private var expanded = false
    @FocusState private var focused: Bool

    var body: some View {
        let count = [color, style].filter { !$0.isEmpty }.count
        let label = count == 0 ? String(localized: "reader.notes.filters")
            : String(localized: "reader.notes.active_filters").replacingOccurrences(of: "{count}", with: count.formatted())
        VStack(spacing: 4) {
            HStack(spacing: 0) {
                Image(systemName: "magnifyingglass").foregroundStyle(palette.secondary).padding(.trailing, 10)
                TextField(hint, text: $query).focused($focused)
                    .autocorrectionDisabled().textInputAutocapitalization(.never).submitLabel(.search)
                    .onSubmit { focused = false }
                if !query.isEmpty {
                    Button { query = "" } label: {
                        Image(systemName: "xmark").frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                    }.foregroundStyle(palette.secondary).accessibilityLabel(Text("reader.notes.clear"))
                }
                if allowsFilters {
                    Divider().frame(height: 20)
                    Button {
                        focused = false
                        expanded.toggle()
                    } label: {
                        Image(systemName: "slider.horizontal.3")
                            .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                            .overlay(alignment: .topTrailing) {
                                if count > 0 { Circle().fill(palette.accent).frame(width: 6, height: 6).padding(6) }
                            }
                    }
                    .foregroundStyle(expanded || count > 0 ? palette.accent : palette.secondary)
                    .accessibilityLabel(Text(label)).accessibilityAddTraits(expanded ? .isSelected : [])
                }
            }
            .buttonStyle(.plain).padding(.leading, 12).padding(.trailing, allowsFilters ? 0 : 8)
            .frame(minHeight: .iosMinimumTouchTarget)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(palette.divider).allowsHitTesting(false))
            if allowsFilters && expanded {
                IosMarkChoices(color: $color, style: $style, palette: palette, filtering: true)
            }
        }.padding(.horizontal)
    }
}

private struct NoteSyncStatus {
    let label: LocalizedStringKey
    let detail: LocalizedStringKey
    var retry: (() -> Void)?
}

private struct NoteToolbar<Action: View>: View {
    let palette: ReaderPalette
    let count: Int
    let status: NoteSyncStatus?
    let export: (Bool) -> Void
    var inReader = false
    @ViewBuilder var action: () -> Action

    var body: some View {
        HStack(spacing: 4) {
            HStack(spacing: 4) {
                if inReader && count == 1 {
                    Text("reader.notes.one_mark").monospacedDigit()
                } else {
                    Text(String(localized: "reader.notes.marks_count").replacingOccurrences(of: "{count}", with: count.formatted()))
                        .monospacedDigit()
                }
                if let status {
                    Text("·").accessibilityHidden(true)
                    Text(status.label).accessibilityLabel(Text(status.detail))
                    if let retry = status.retry {
                        Button(action: retry) {
                            if inReader { ReaderPanelToolLabel(title: "reader.notes.retry", symbol: "arrow.clockwise") }
                            else { Text("reader.notes.retry").frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget) }
                        }.foregroundStyle(palette.accent)
                    }
                }
            }.font(.caption)
            Spacer(minLength: 0)
            action()
            Menu {
                Button("reader.notes.export_md") { export(true) }
                Button("reader.notes.export_txt") { export(false) }
            } label: {
                if inReader { ReaderPanelToolLabel(title: "reader.notes.export_file", symbol: "square.and.arrow.up") }
                else { Text("reader.notes.export_file").frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget) }
            }
            .disabled(count == 0)
        }
        .font(.subheadline).buttonStyle(.plain).foregroundStyle(palette.secondary).tint(palette.secondary)
        .frame(minHeight: .iosMinimumTouchTarget).padding(.horizontal)
    }
}

private struct IosReaderLibraryList: View {
    let palette: ReaderPalette
    let load: @MainActor () async throws -> ReaderNoteLibrary
    let open: (ReaderLibraryNote) -> Void
    @State private var shelf: ReaderNoteLibrary?
    @State private var refresh = 0
    @State private var failed = false
    @State private var mode = "timeline"
    @State private var query = ""
    @State private var color = ""
    @State private var style = ""
    @State private var document: ReaderNoteDocument?
    @StateObject private var feedback = OperationFeedbackPresenter()

    private var grouping: some View {
        Menu {
            Picker("reader.notes.group", selection: $mode) {
                Text("reader.notes.timeline").tag("timeline")
                Text("reader.notes.books").tag("books")
                Text("reader.notes.topics").tag("topics")
            }
        } label: {
            HStack(spacing: 4) {
                Text(LocalizedStringKey("reader.notes." + mode))
                Image(systemName: "chevron.down").font(.caption)
            }.frame(minHeight: .iosMinimumTouchTarget)
        }
    }

    private func toolbar(_ visible: ReaderNoteLibrary) -> some View {
        let offline = visible.offline && !failed
        let status = offline ? NoteSyncStatus(label: "reader.notes.device_only", detail: "reader.notes.local_only",
                                               retry: { refresh += 1 }) : nil
        return NoteToolbar(palette: palette, count: visible.notes.count, status: status, export: { markdown in
            let title = String(localized: "reader.notes.title")
            let text = ReaderMarks.shared.exportLibrary(notes: visible.notes, title: title, markdown: markdown)
            document = ReaderNoteDocument(text, title: title, markdown: markdown)
        }) { grouping }
    }

    var body: some View {
        let visible = shelf?.filtered(query: query, color: color, style: style)
        let sections = visible?.sections(grouping: mode) { timestamp in
            Date(timeIntervalSince1970: Double(timestamp.int64Value) / 1000).formatted(date: .abbreviated, time: .omitted)
        } ?? []
        VStack(spacing: 0) {
            NoteSearchBar(palette: palette, hint: "reader.notes.library_filter", query: $query, color: $color, style: $style)
            if let visible { toolbar(visible) }
            entries(sections)
        }
        .modifier(NoteFileExporter(document: $document, feedback: feedback))
    }

    private func libraryRow(_ row: ReaderLibraryNote) -> some View {
        let source = (mode == "books" ? [row.chapter] : [row.title, row.chapter])
            .filter { !$0.isEmpty }.joined(separator: " · ")
        return Button { open(row) } label: {
            ReaderAnnotationSummary(quote: row.quote, bodyText: row.body, tags: row.tags, color: row.color,
                style: row.style, time: row.updatedAt, previous: false, palette: palette, source: source)
                .frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .contextMenu {
            Button("reader.notes.go") { open(row) }
            Button("reader.notes.copy_quote") {
                UIPasteboard.general.string = row.quote
                feedback.present(message: String(localized: "reader.notes.copy_done"), kind: .success)
            }
        }
        .padding(.vertical, 4).listRowBackground(palette.background)
    }

    private func entries(_ groups: [ErmaoShared.ReaderNoteGroup]) -> some View {
        List {
            if failed {
                HStack {
                    Text("reader.notes.failure").font(.footnote)
                    Spacer()
                    Button("reader.notes.retry") { refresh += 1 }
                }.listRowBackground(palette.background)
            }
            if let shelf {
                if groups.isEmpty {
                    Text(LocalizedStringKey(shelf.notes.isEmpty ? "reader.notes.empty" : "reader.notes.no_marks"))
                        .foregroundStyle(palette.secondary).listRowBackground(palette.background)
                }
                ForEach(groups, id: \.key) { group in
                    HStack {
                        if mode == "topics" && group.title.isEmpty { Text("reader.notes.untagged") }
                        else { Text((mode == "topics" ? "#" : "") + group.title).lineLimit(2) }
                        Spacer()
                        if groups.count > 1 { Text(group.notes.count.formatted()).font(.caption).monospacedDigit().foregroundStyle(palette.secondary) }
                    }.font(.subheadline.weight(.semibold)).foregroundStyle(palette.foreground)
                        .listRowBackground(palette.background)
                    ForEach(group.notes, id: \.self) { row in libraryRow(row) }
                }
            } else if !failed {
                ProgressView().frame(maxWidth: .infinity).listRowBackground(palette.background)
            }
        }
        .listStyle(.plain).scrollContentBackground(.hidden).scrollDismissesKeyboard(.interactively)
        .task(id: refresh) {
            failed = false
            do {
                let result = try await load()
                try Task.checkCancellation()
                shelf = result
            } catch { if !Task.isCancelled { failed = true } }
        }
    }
}

struct IosReaderLibraryCenter: View {
    let load: @MainActor () async throws -> ReaderNoteLibrary
    let open: (ReaderLibraryNote) -> Void
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        let palette = ReaderPalette(theme: colorScheme == .dark ? .night : .day)
        IosReaderLibraryList(palette: palette, load: load, open: open)
            .padding(.top, 8)
            .background(palette.background)
            .navigationTitle("reader.notes.title").navigationBarTitleDisplayMode(.inline)
    }
}
