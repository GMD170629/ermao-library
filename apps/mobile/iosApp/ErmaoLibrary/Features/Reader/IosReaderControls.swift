import SwiftUI
@preconcurrency import ErmaoShared

private struct ComicVolumeBar: View {
    @ObservedObject var comic: IosComicReaderSession
    let navigation: ErmaoShared.ComicVolumeNavigation
    @Environment(\.locale) private var locale

    private var atEnd: Bool { comic.atEnd }

    private func status(_ next: ErmaoShared.ComicVolume) -> String {
        let availability = next.downloaded ? String(localized: "reader.comic.volume.downloaded") : String(localized: "reader.comic.volume.online")
        guard let percent = next.percent else { return availability }
        let reading: String
        if next.completed {
            reading = String(localized: "reader.comic.volume.completed")
        } else if next.hasProgress {
            reading = String(format: String(localized: "reader.comic.volume.read"), locale: locale, percent.intValue)
        } else {
            reading = String(localized: "reader.comic.volume.unread")
        }
        return "\(reading) · \(availability)"
    }

    @ViewBuilder var body: some View {
        if atEnd || navigation.next != nil || navigation.previous != nil {
            VStack(spacing: 0) {
                if atEnd {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            if let next = navigation.next {
                                Text(verbatim: next.title).lineLimit(1)
                                Text(verbatim: status(next)).font(.caption).opacity(0.75)
                            } else {
                                Text(LocalizedStringKey(navigation.offline ? "reader.comic.volume.offline.last" : "reader.comic.volume.last"))
                            }
                        }
                        Spacer(minLength: 4)
                        Button("reader.comic.volume.contents") { comic.activeControlPanel = .contents }.frame(minHeight: 44)
                    }
                }
                HStack(spacing: 10) {
                    if let previous = navigation.previous {
                        Button(LocalizedStringKey(navigation.offline ? "reader.comic.volume.offline.previous" : "reader.comic.volume.previous")) {
                            Task { await comic.switchVolume?(previous, false) }
                        }.frame(minHeight: 44)
                    }
                    Spacer(minLength: 0)
                    if let next = navigation.next {
                        if atEnd && (next.hasProgress || next.percent == nil) {
                            Button("reader.comic.volume.start") { Task { await comic.switchVolume?(next, true) } }.frame(minHeight: 44)
                        }
                        let label = atEnd && next.hasProgress ? "reader.comic.volume.resume" :
                            (navigation.offline ? "reader.comic.volume.offline.next" : "reader.comic.volume.next")
                        Button(LocalizedStringKey(label)) { Task { await comic.switchVolume?(next, false) } }
                            .fontWeight(.semibold).frame(minHeight: 44)
                    }
                }
            }.font(.subheadline).accessibilityIdentifier("reader.comic.volumes")
        }
    }
}

private struct ComicBookmarkTicks: View {
    let bookmarks: [IosReaderBookmarkRecord]
    let total: Int
    let color: Color

    var body: some View {
        GeometryReader { geometry in
            ForEach(bookmarks) { bookmark in
                if let index = bookmark.comicPageIndex {
                    let fraction = total > 1 ? CGFloat(index) / CGFloat(total - 1) : CGFloat(bookmark.percent / 100)
                    Capsule().fill(color).frame(width: 3, height: 8)
                        .position(x: 14 + max(0, geometry.size.width - 28) * fraction, y: geometry.size.height / 2 - 7)
                }
            }
        }
    }
}

struct IosReaderControls<Session: IosReaderControlSession>: View {
    @Environment(\.systemColorScheme) private var systemColorScheme
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject var session: Session
    @StateObject private var editor: IosReaderPreferenceEditor
    let onClose: () -> Void
    @State private var sliderValue = 0.0
    @State private var sliderIsEditing = false
    @State private var progressSeek: Task<Void, Never>?
    @State private var wideViewport = false
    @State private var navigationFailed = false
    @State private var trigger: IosReaderPanel?
    @State private var panelHeight: PresentationDetent = .medium

    private func adjustHeight() {
        if let reader = session as? IosReflowableReaderSession, reader.textTools != nil,
           session.activeControlPanel == .search || session.activeControlPanel == .bookmarks {
            panelHeight = .large
        } else if session.activeControlPanel == nil { panelHeight = .medium }
    }
    @AccessibilityFocusState private var focusedPanel: IosReaderPanel?
    @FocusState private var keyboardPanel: IosReaderPanel?

    init(session: Session, onClose: @escaping () -> Void) {
        self.session = session
        self.onClose = onClose
        _editor = StateObject(wrappedValue: IosReaderPreferenceEditor(preferences: session.preferences, apply: { updated in
            await session.applyControlPreferences(updated)
        }))
    }

    private var activeTheme: IosReaderTheme {
        let style: UIUserInterfaceStyle = systemColorScheme == .dark ? .dark : .light
        return session.controlMorphology == .reflowable ? editor.draft.textTheme(for: style) : editor.draft.resolvedTheme(for: style)
    }

    private var palette: ReaderPalette {
        ReaderPalette(theme: activeTheme, custom: session.controlMorphology == .reflowable
            ? editor.draft.activeCustomTheme(for: activeTheme) : nil)
    }

    private func physicalTurn(
        _ side: ErmaoShared.ReaderPhysicalHorizontalSide
    ) -> ErmaoShared.ReaderPageTurnDirection {
        session.preferences.physicalPageTurn(side, for: session.controlMorphology)
    }

    private var leftChapter: IosReaderTocEntry? {
        physicalTurn(.left) == .previous
            ? session.controlAdjacentChapters.previous
            : session.controlAdjacentChapters.next
    }

    private var rightChapter: IosReaderTocEntry? {
        physicalTurn(.right) == .previous
            ? session.controlAdjacentChapters.previous
            : session.controlAdjacentChapters.next
    }

    private func canTurn(_ side: ErmaoShared.ReaderPhysicalHorizontalSide) -> Bool {
        if let comic = session as? IosComicReaderSession {
            return comic.navigator?.canTurn(forward: physicalTurn(side) == .next) == true
        }
        return session.controlMorphology != .reflowable || (side == .left ? leftChapter : rightChapter) != nil
    }

    private func activate(_ side: ErmaoShared.ReaderPhysicalHorizontalSide) async {
        if session.controlMorphology == .reflowable {
            guard let chapter = side == .left ? leftChapter : rightChapter else { return }
            navigationFailed = !(await session.goToTOCEntry(chapter))
        } else if physicalTurn(side) == .previous {
            await session.goPrevious()
        } else {
            await session.goNext()
        }
    }

    private func progressControlLabel(_ side: ErmaoShared.ReaderPhysicalHorizontalSide) -> String {
        guard session.controlMorphology == .reflowable else {
            return physicalTurn(side) == .previous ? "reader.previous" : "reader.next"
        }
        return physicalTurn(side) == .previous ? "reader.previous.chapter" : "reader.next.chapter"
    }

    private var panelTabs: some View {
        HStack(spacing: 0) {
            panelButton(.contents, title: "reader.toc", image: "list.bullet")
            if session.controlCapabilities.supportsBookmarks {
                if let reader = session as? IosReflowableReaderSession, reader.textTools != nil {
                    panelButton(.bookmarks, title: "reader.notes.note", image: "square.and.pencil")
                } else {
                    panelButton(.bookmarks, title: "reader.bookmarks", image: "bookmark").disabled(!session.controlReady)
                }
            }
            panelButton(.appearance, title: "reader.appearance", image: "paintpalette")
            panelButton(.settings, title: "reader.settings", image: "gearshape")
        }
    }

    private var toolbar: some View {
        return VStack(spacing: 0) {
            HStack(spacing: .spaceHalf) {
                Button {
                    Task {
                        await progressSeek?.value
                        await editor.flush()
                        onClose()
                    }
                } label: {
                    PanelIcon(symbol: "chevron.backward")
                }.accessibilityLabel(Text("reader.close")).accessibilityIdentifier("reader.close")
                VStack(alignment: .leading, spacing: 2) {
                    Text(session.chapterTitle ?? session.displayTitle).font(.headline).lineLimit(1)
                    if session.chapterTitle != nil { Text(session.displayTitle).font(.caption).foregroundStyle(palette.secondary).lineLimit(1) }
                }.frame(maxWidth: .infinity, alignment: .leading)
                if let comic = session as? IosComicReaderSession,
                   comic.preferences.comicFlow == .paginated, comic.preferences.comicSpread == .double {
                    let format = comic.singlePageMarked ? String(localized: "reader.comic.pair.undo") : String(localized: "reader.comic.pair.single")
                    Button { comic.toggleSinglePage() } label: {
                        Text(verbatim: String(format: format, locale: .current, comic.pageIndex + 1))
                            .font(.subheadline).frame(minHeight: 44)
                    }.accessibilityIdentifier("reader.comic.pairing")
                }
                if let comic = session as? IosComicReaderSession {
                    Button { comic.startAutomatic() } label: {
                        Image(systemName: "play.fill").frame(width: 44, height: 44)
                    }.accessibilityLabel(Text("reader.comic.turn.start"))
                    Button { comic.openTools() } label: {
                        Image(systemName: "ellipsis.circle").frame(width: 44, height: 44)
                    }.accessibilityLabel(Text("reader.comic.tools"))
                }
                if let owner = (session as? IosReflowableReaderSession)?.comfort {
                    Button { owner.autoPanel = true } label: {
                        PanelIcon(symbol: "timer")
                    }
                    .accessibilityLabel(Text("reader.comfort.auto"))
                    .accessibilityIdentifier("reader.auto.open")
                }
                if let reader = session as? IosReflowableReaderSession, let tools = reader.textTools {
                    Button {
                        trigger = .search
                        tools.openSearch()
                    } label: {
                        PanelIcon(symbol: "magnifyingglass")
                    }.accessibilityLabel(Text("reader.notes.search"))
                        .accessibilityIdentifier("reader.search")
                        .accessibilityFocused($focusedPanel, equals: .search)
                        .focused($keyboardPanel, equals: .search)
                        .keyboardShortcut("f", modifiers: .command)
                }
                if let reader = session as? IosReflowableReaderSession, let speech = reader.speech {
                    ReaderSpeechButton(speech: speech, palette: palette, toggle: reader.toggleSpeech)
                }
                if session.controlMorphology == .comic {
                    Button { Task { await session.toggleCurrentBookmark() } } label: {
                        PanelIcon(symbol: session.currentBookmarkActive ? "bookmark.fill" : "bookmark")
                    }
                    .accessibilityLabel(session.currentBookmarkActive ? Text("reader.bookmark.remove.current") : Text("reader.bookmark.add.current"))
                    .accessibilityIdentifier("reader.bookmark.quick")
                    .disabled(!session.controlReady)
                }
                if session.controlMorphology == .pdf {
                    Button { session.zoomControl(-1) } label: { PanelIcon(symbol: "minus.magnifyingglass") }
                        .accessibilityLabel(Text("reader.pdf.zoom.out"))
                    Button { session.zoomControl(0) } label: { PanelIcon(symbol: "arrow.down.right.and.arrow.up.left") }
                        .accessibilityLabel(Text("reader.pdf.zoom.fit"))
                    Button { session.zoomControl(1) } label: { PanelIcon(symbol: "plus.magnifyingglass") }
                        .accessibilityLabel(Text("reader.pdf.zoom.in"))
                }
            }.padding(.horizontal, 8).background(palette.surface)
            Spacer(minLength: 0)
            if sliderIsEditing, let comic = session as? IosComicReaderSession, comic.pageCount > 0 {
                let index = Int((sliderValue * Double(comic.pageCount - 1)).rounded())
                ComicPagePreview(comic: comic, index: index, palette: palette)
                    .frame(width: 146, height: 190)
                    .allowsHitTesting(false)
            }
            VStack(spacing: 8) {
                if !sliderIsEditing, let comic = session as? IosComicReaderSession, let navigation = comic.volumes {
                    ComicVolumeBar(comic: comic, navigation: navigation)
                }
                if navigationFailed {
                    Text("reader.navigation.failed")
                        .foregroundStyle(.red)
                        .accessibilityIdentifier("reader.navigation.failed")
                }
                HStack(spacing: 8) {
                    Button { Task { await activate(.left) } } label: {
                        PanelIcon(symbol: "chevron.left")
                    }.accessibilityLabel(Text(LocalizedStringKey(progressControlLabel(.left))))
                        .accessibilityIdentifier(progressControlLabel(.left))
                        .disabled(!canTurn(.left))
                    Slider(value: $sliderValue, in: 0 ... 1) { editing in
                        sliderIsEditing = editing
                        guard !editing else { return }
                        navigationFailed = false
                        let requested = sliderValue
                        progressSeek?.cancel()
                        progressSeek = Task {
                            let moved = await session.seekControlProgress(requested)
                            guard !Task.isCancelled else { return }
                            progressSeek = nil
                            guard !sliderIsEditing else { return }
                            // A jump within the same page has no location callback.
                            // Show the renderer’s actual position even on that path.
                            sliderValue = session.progress
                            navigationFailed = !moved
                        }
                    }
                    .tint(palette.accent)
                    .overlay {
                        if let comic = session as? IosComicReaderSession {
                            ComicBookmarkTicks(bookmarks: session.bookmarks, total: comic.pageCount, color: palette.foreground)
                                .allowsHitTesting(false).accessibilityHidden(true)
                        }
                    }
                    .disabled(!session.canSeekControlProgress)
                    .accessibilityLabel(Text("reader.progress"))
                    .accessibilityIdentifier("reader.progress")
                    .overlay {
                        if sliderIsEditing {
                            GeometryReader { bounds in
                                let travel = max(0, bounds.size.width - 28)
                                Text(sliderValue.formatted(.percent.precision(.fractionLength(0))))
                                    .font(.subheadline.weight(.semibold)).monospacedDigit()
                                    .foregroundStyle(palette.foreground)
                                    .padding(.horizontal, 10).padding(.vertical, 4)
                                    .background(palette.background, in: Capsule())
                                    .overlay(Capsule().stroke(palette.divider))
                                    .fixedSize()
                                    .position(x: 14 + CGFloat(sliderValue) * travel, y: -18)
                                    .transaction { $0.animation = nil }
                            }
                            .allowsHitTesting(false).accessibilityHidden(true)
                        }
                    }
                    Button { Task { await activate(.right) } } label: {
                        PanelIcon(symbol: "chevron.right")
                    }.accessibilityLabel(Text(LocalizedStringKey(progressControlLabel(.right))))
                        .accessibilityIdentifier(progressControlLabel(.right))
                        .disabled(!canTurn(.right))
                }
                panelTabs
            }.padding(.horizontal, 16).padding(.vertical, 8).background(palette.surface)
        }
        .foregroundStyle(palette.foreground)
        .tint(palette.accent)
    }

    var body: some View {
        ZStack {
            if session.controlsVisible { toolbar }
        }
        .onGeometryChange(for: Bool.self) { $0.size.width > 640 } action: { wideViewport = $0 }
        .onAppear { sliderValue = session.progress }
        .onChange(of: session.preferences) { _, value in editor.refresh(value) }
        .task(id: scenePhase) { if scenePhase == .background { await editor.flush() } }
        .onChange(of: session.progress) { _, value in
            if !sliderIsEditing && progressSeek == nil { sliderValue = value }
        }
        .onDisappear {
            progressSeek?.cancel()
            progressSeek = nil
        }
        .onChange(of: session.preferences) { _, value in
            if session is IosComicReaderSession { editor.syncLayout(value) }
        }
        .onChange(of: editor.draft.keepScreenAwake) { _, value in UIApplication.shared.isIdleTimerDisabled = value }
        .sheet(isPresented: Binding(
            get: { session.activeControlPanel != nil },
            set: { if !$0 { session.activeControlPanel = nil } }
        ), onDismiss: {
            if let comic = session as? IosComicReaderSession {
                comic.presentPendingBookmarkPreview()
                if comic.pageTarget != nil { return }
            }
            focusedPanel = trigger
            keyboardPanel = trigger
        }) {
            Group {
                switch session.activeControlPanel ?? trigger ?? .contents {
                case .contents:
                    if let text = session as? IosReflowableReaderSession, text.supportsTextDirectionPreferences {
                        IosReaderTextContents(session: text, palette: palette)
                    } else {
                        ReaderTOCSheet(session: session, palette: palette)
                    }
                case .bookmarks:
                    if let reader = session as? IosReflowableReaderSession, let tools = reader.textTools {
                        IosReaderNotebookView(session: reader, tools: tools, palette: palette)
                    } else {
                        ReaderNotesSheet(session: session, palette: palette)
                    }
                case .search:
                    if let tools = (session as? IosReflowableReaderSession)?.textTools {
                        IosReaderSearchView(tools: tools, palette: palette)
                    }
                case .appearance: ReaderPreferenceSheet(session: session, editor: editor, palette: palette, panel: "appearance", wideViewport: wideViewport)
                case .settings: ReaderPreferenceSheet(session: session, editor: editor, palette: palette, panel: "settings", wideViewport: wideViewport)
                }
            }
            .overlay(alignment: .bottom) {
                if let reader = session as? IosReflowableReaderSession {
                    OperationFeedbackOverlay(presenter: reader.quickActionFeedback, clearsOnDisappear: false)
                }
            }
            .id(session.activeControlPanel)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if session.activeControlPanel != .search {
                    VStack(spacing: 0) {
                        Divider()
                        panelTabs.padding(.horizontal, 16).padding(.vertical, 8)
                    }.background(palette.surface)
                }
            }
            .presentationDetents([.medium, .large], selection: $panelHeight)
            .onAppear { adjustHeight() }
            .onChange(of: session.activeControlPanel) { _, _ in adjustHeight() }
            .presentationDragIndicator(.visible)
            .presentationContentInteraction(.resizes)
            .foregroundStyle(palette.foreground, palette.secondary)
            .environment(\.colorScheme, activeTheme.preferredColorScheme)
            .preferredColorScheme(activeTheme.preferredColorScheme)
            .presentationBackground(palette.surface)
            .tint(palette.accent)
            .statusBarHidden(true)
        }
    }

    private func panelButton(_ panel: IosReaderPanel, title: LocalizedStringKey, image: String) -> some View {
        Button {
            trigger = panel
            session.activeControlPanel = session.activeControlPanel == panel ? nil : panel
        } label: {
            PanelShortcutLabel(title: title, symbol: image)
                .background(session.activeControlPanel == panel ? palette.accent.opacity(0.12) : .clear,
                            in: RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.control)))
        }
        .buttonStyle(.plain)
        .foregroundStyle(session.activeControlPanel == panel ? palette.accent : palette.foreground)
        .accessibilityAddTraits(session.activeControlPanel == panel ? .isSelected : [])
        .accessibilityIdentifier(panel == .contents ? "reader.toc" : "reader.\(panel.rawValue)")
        .accessibilityFocused($focusedPanel, equals: panel)
        .focused($keyboardPanel, equals: panel)
    }

}

struct IosReaderContentStatusLayout<Session: IosReaderControlSession, Content: View>: View {
    @ObservedObject var session: Session
    @ViewBuilder let content: () -> Content

    private var scrollsContinuously: Bool {
        switch session.controlMorphology {
        case .reflowable: session.preferences.readingMode == .continuousScroll
        case .comic: session.preferences.comicFlow == .scrolled
        default: false
        }
    }

    private var automatic: Bool {
        if let owner = (session as? IosReflowableReaderSession)?.comfort { return owner.auto != .off && !owner.speaking }
        return false
    }

    var body: some View {
        // Keep the navigator mounted when switching modes. Only paginated
        // content needs a reserved footer so the last line stays visible.
        VStack(spacing: 0) {
            content().frame(maxHeight: .infinity)
            if !scrollsContinuously || automatic { status }
        }
        // Extend the scroll surface only. Keep both labels above the rounded corners.
        .ignoresSafeArea(.container, edges: scrollsContinuously && !automatic ? .bottom : [])
        .overlay(alignment: .bottom) {
            if scrollsContinuously && !automatic { status }
        }
    }

    @ViewBuilder private var status: some View {
        if session.controlReady &&
            (automatic || session.preferences.progressStyle != .hidden || session.preferences.showClock ||
             ((session as? IosReflowableReaderSession)?.comfort != nil &&
              (session.preferences.comfort.showTitle || session.preferences.comfort.showChapter))) {
            IosReaderPassiveStatus(session: session, floating: scrollsContinuously)
                .opacity(session.controlsVisible ? 0 : 1)
                .accessibilityHidden(session.controlsVisible)
                .allowsHitTesting(automatic && !session.controlsVisible)
        }
    }
}

private struct IosReaderPassiveStatus<Session: IosReaderControlSession>: View {
    @Environment(\.systemColorScheme) private var systemColorScheme
    @ObservedObject var session: Session

    private var palette: ReaderPalette {
        let style: UIUserInterfaceStyle = systemColorScheme == .dark ? .dark : .light
        let preferences = session.preferences
        guard session.controlMorphology == .reflowable else { return ReaderPalette(theme: preferences.resolvedTheme(for: style)) }
        let theme = preferences.textTheme(for: style)
        return ReaderPalette(theme: theme, custom: preferences.activeCustomTheme(for: theme))
    }

    let floating: Bool

    private func label<Label: View>(_ label: Label) -> some View {
        label
            .padding(.horizontal, floating ? 6 : 0)
            .padding(.vertical, floating ? 2 : 0)
            .background(palette.background.opacity(floating ? 0.88 : 0), in: Capsule())
    }

    var body: some View {
        HStack(spacing: 12) {
            if let owner = (session as? IosReflowableReaderSession)?.comfort, owner.auto != .off, !owner.speaking {
                IosReaderAutoBar(owner: owner, palette: palette)
            } else {
                if session.preferences.progressStyle != .hidden { label(progressLabel).fixedSize() }
                if (session as? IosReflowableReaderSession)?.comfort != nil {
                    if session.preferences.comfort.showTitle { label(Text(verbatim: session.displayTitle).lineLimit(1)) }
                    if session.preferences.comfort.showChapter, let title = session.chapterTitle {
                        label(Text(verbatim: title).lineLimit(1))
                    }
                }
                Spacer(minLength: 0)
                if session.preferences.showClock { label(ReaderClockView()) }
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 20)
        .padding(.vertical, 6)
        .font(.caption.monospacedDigit())
        .foregroundStyle(palette.secondary)
        .background(floating || session.controlMorphology == .reflowable ? Color.clear : palette.background)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader.passive.status")
    }

    @ViewBuilder private var progressLabel: some View {
        switch session.preferences.progressStyle {
        case .hidden: EmptyView()
        case .position: Text(session.controlPosition)
        case .remaining:
            Text(String(
                format: String(localized: "reader.progress.remaining.format"),
                locale: .current,
                Int(((1 - session.progress) * 100).rounded())
            ))
        case .auto, .percent:
            Text(session.progress, format: .percent.precision(.fractionLength(0)))
        }
    }
}
