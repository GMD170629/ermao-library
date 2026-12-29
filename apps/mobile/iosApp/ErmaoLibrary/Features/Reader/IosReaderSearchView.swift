import SwiftUI
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumShared

struct IosReaderSearchView: View {
    @ObservedObject var tools: IosReaderTextTools
    let palette: ReaderPalette
    var parent: LocalizedStringKey? = nil
    @FocusState private var focused: Bool
    @State private var failed = false

    private var keyword: Binding<String> {
        Binding(get: { tools.query.keyword }, set: { word in
            var query = tools.query
            query.keyword = word
            tools.search(query)
            failed = false
        })
    }

    private func option(_ path: WritableKeyPath<IosReaderQuery, Bool>) -> Binding<Bool> {
        Binding(get: { tools.query[keyPath: path] }, set: { value in
            var query = tools.query
            query[keyPath: path] = value
            tools.search(query, immediate: true)
            failed = false
        })
    }

    private var status: String {
        if tools.limited {
            return String(format: String(localized: "reader.pdf.text.limited"),
                          locale: .current, ReaderNavigationPolicy.shared.PDF_TEXT_MAX_HITS)
        }
        if tools.noText {
            return tools.query.chapterOnly ? String(localized: "reader.pdf.text.empty") : String(localized: "reader.pdf.text.emptyBook")
        }
        let message: String
        switch tools.phase {
        case .idle: return ""
        case .searching: message = String(localized: "reader.notes.scanning")
        case .cancelled: message = String(localized: "reader.notes.stopped")
        case .failed: message = String(localized: "reader.notes.search_error")
        case .complete: message = tools.hits.isEmpty ? String(localized: "reader.notes.no_hits") : String(localized: "reader.notes.matches")
        }
        return message.replacingOccurrences(of: "{count}", with: tools.hits.count.formatted())
    }

    @ScaledMetric(relativeTo: .subheadline) private var labelSize = CGFloat(ReaderSettingMetrics.settingLabelSize)
    @ScaledMetric(relativeTo: .subheadline) private var valueSize = CGFloat(ReaderSettingMetrics.settingValueSize)

    private func check(_ title: LocalizedStringKey, _ path: WritableKeyPath<IosReaderQuery, Bool>) -> some View {
        let binding = option(path)
        return Button { binding.wrappedValue.toggle() } label: {
            HStack(spacing: .spaceHalf) {
                PanelSelectionMark(checked: binding.wrappedValue, palette: palette)
                Text(title).font(.system(size: valueSize)).fixedSize(horizontal: false, vertical: true)
                    .foregroundStyle(binding.wrappedValue ? palette.accent : palette.foreground)
            }
            .frame(minHeight: .iosMinimumTouchTarget)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityRepresentation { Toggle(title, isOn: binding) }
    }

    private var options: some View {
        VStack(spacing: 0) {
            let scope = option(\.chapterOnly)
            PanelSegments(palette: palette) {
                PanelTab(title: "reader.notes.whole", symbol: "book", selected: !tools.query.chapterOnly,
                               palette: palette) { if scope.wrappedValue { scope.wrappedValue = false } }
                    .accessibilityIdentifier("reader.search.whole")
                PanelTab(title: tools.pdf == nil ? "reader.notes.chapter" : "reader.pdf.text.current", symbol: "doc.text", selected: tools.query.chapterOnly,
                               palette: palette) { if !scope.wrappedValue { scope.wrappedValue = true } }
                    .accessibilityIdentifier("reader.search.chapter")
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: .space2) {
                    check("reader.notes.match_case", \.matchCase)
                    check("reader.notes.exact", \.exact)
                }.fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading, spacing: 0) {
                    check("reader.notes.match_case", \.matchCase)
                    check("reader.notes.exact", \.exact)
                }
            }
        }
        .padding(.top, .spaceHalf)
    }

    var body: some View {
        VStack(spacing: 0) {
            ReaderPanelSearch(hint: "reader.notes.query", palette: palette, query: keyword, focus: $focused,
                              identifier: "reader.search.field") { tools.search(tools.query, immediate: true) }
                .padding(.horizontal, .space2).padding(.top, .space1Half)
            if tools.pdf != nil, tools.phase == .idle, !tools.query.text.isEmpty {
                ReaderActionRow(palette: palette, prominent: true) {
                    Button { focused = false; tools.search(tools.query, immediate: true) } label: {
                        Label("reader.notes.search", systemImage: "magnifyingglass")
                    }
                }.padding(.horizontal, .space2)
            }
            if failed {
                Text("reader.notes.no_location").font(.footnote).foregroundStyle(palette.secondary)
                    .padding(.horizontal, .space2).padding(.top, .space1)
            }
            ScrollViewReader { proxy in
                ReaderSettingList(palette: palette) {
                    Section { options }
                    if tools.phase == .idle {
                        if !tools.state.history.isEmpty { history }
                    } else {
                        results
                    }
                }
                .scrollDismissesKeyboard(.interactively)
                .onAppear { if let selected = tools.selected { proxy.scrollTo(selected, anchor: .center) } }
            }
        }
        .background(palette.background.ignoresSafeArea())
        .onAppear { tools.showResults(true); focused = tools.query.text.isEmpty }
        .onDisappear { tools.showResults(false); if tools.pdf != nil { tools.cancelSearch() } }
        .readerActionSheet("reader.notes.search", parent: parent, palette: palette)
    }

    private var history: some View {
        Section {
            HStack {
                Text("reader.notes.history").font(.system(size: valueSize, weight: .medium)).foregroundStyle(palette.secondary)
                Spacer(minLength: .space1)
                Button { tools.clearHistory() } label: {
                    ReaderPanelToolLabel(title: "reader.notes.clear_history", symbol: "trash")
                }.buttonStyle(.plain).foregroundStyle(palette.accent)
            }
            ForEach(tools.state.history, id: \.self) { word in
                Button {
                    focused = false
                    tools.search(IosReaderQuery(keyword: word, chapterOnly: tools.query.chapterOnly,
                                                matchCase: tools.query.matchCase, exact: tools.query.exact), immediate: true)
                } label: {
                    ReaderSettingLabel(title: Text(verbatim: word), symbol: "clock", palette: palette)
                        .multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight), alignment: .leading)
                        .contentShape(Rectangle())
                }.buttonStyle(.plain)
            }
        }
    }

    private var results: some View {
        Section {
            HStack(spacing: .space1) {
                if tools.phase == .searching { ProgressView().controlSize(.small) }
                Text(verbatim: status).font(.system(size: valueSize)).foregroundStyle(palette.secondary)
                Spacer(minLength: 0)
                if tools.phase == .searching {
                    Button { tools.cancelSearch() } label: {
                        ReaderPanelToolLabel(title: "reader.notes.stop_search", symbol: "stop.circle")
                    }
                } else if tools.phase == .cancelled || tools.phase == .failed {
                    Button { tools.search(tools.query, immediate: true) } label: {
                        ReaderPanelToolLabel(title: "reader.notes.retry_search", symbol: "arrow.clockwise")
                    }
                }
            }.buttonStyle(.plain).foregroundStyle(palette.accent)
            ForEach(tools.hits) { hit in
                result(hit).id(hit.id)
            }
        }
    }

    private func result(_ hit: IosReaderHit) -> some View {
        let selected = tools.selected == hit.id
        return Button {
            focused = false
            Task { failed = !(await tools.previewResult(hit.id)) }
        } label: {
            HStack(alignment: .top, spacing: .space1Half) {
                ReaderSettingIcon(symbol: "doc.text.magnifyingglass", tint: selected ? palette.accent : palette.secondary)
                VStack(alignment: .leading, spacing: .spaceHalf) {
                    if hit.beginsChapter {
                        Text(verbatim: hit.chapter).font(.system(size: valueSize, weight: .medium))
                            .foregroundStyle(palette.secondary).lineLimit(2)
                    }
                    Text(snippet(hit.text)).font(.system(size: labelSize)).lineLimit(4)
                }
            }
            .multilineTextAlignment(.leading)
            .padding(.vertical, .space1)
            .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight), alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(selected ? palette.accent.opacity(0.08) : palette.surface)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func snippet(_ text: Locator.Text) -> AttributedString {
        var match = AttributedString(text.highlight ?? "")
        match.backgroundColor = palette.accent.opacity(0.24)
        match.font = Font.system(size: labelSize, weight: .semibold)
        return AttributedString(String((text.before ?? "").suffix(24))) + match + AttributedString(String((text.after ?? "").prefix(36)))
    }
}

struct IosReaderSearchStepper: View {
    @ObservedObject var tools: IosReaderTextTools
    @Binding var failed: Bool

    var body: some View {
        if let index = tools.selected {
            HStack(spacing: 8) {
                Button { Task { failed = !(await tools.previewResult(index - 1)) } } label: {
                    PanelIcon(symbol: "chevron.backward")
                }.disabled(index == 0).accessibilityLabel(Text("reader.notes.prev"))
                Button { tools.openSearch() } label: {
                    HStack {
                        Text("reader.notes.return_results")
                        Text(verbatim: "\(index + 1) / \(tools.hits.count)").monospacedDigit()
                    }.font(.caption.weight(.medium)).frame(minHeight: 44)
                }
                Button { Task { failed = !(await tools.previewResult(index + 1)) } } label: {
                    PanelIcon(symbol: "chevron.forward")
                }.disabled(index + 1 >= tools.hits.count).accessibilityLabel(Text("reader.notes.next"))
            }
        }
    }
}
