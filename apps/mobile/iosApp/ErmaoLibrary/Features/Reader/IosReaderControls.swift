import SwiftUI
@preconcurrency import ErmaoShared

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
        if (session as? any IosReaderTextHost)?.textTools != nil,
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

    private func autoButton(open: @escaping () -> Void) -> some View {
        Button(action: open) { PanelIcon(symbol: "timer") }
            .accessibilityLabel(Text("reader.comfort.auto"))
            .accessibilityIdentifier("reader.auto.open")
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
            return comic.canTurn(forward: physicalTurn(side) == .next)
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
                if (session as? any IosReaderTextHost)?.textTools != nil {
                    panelButton(.bookmarks, title: "reader.notes.note", image: "square.and.pencil")
                } else {
                    panelButton(.bookmarks, title: "reader.bookmarks", image: "bookmark").disabled(!session.controlReady)
                }
            }
            panelButton(.appearance, title: "reader.appearance", image: "paintpalette")
            panelButton(.settings, title: "reader.settings", image: "gearshape")
        }
    }

    private func comicDirectionMenu(_ comic: IosComicReaderSession) -> some View {
        let direction = Binding(
            get: { editor.draft.comicDirection },
            set: { value in editor.replace { await comic.setDefaultDirection(value) } }
        )
        return Menu {
            Section("reader.comic.guide.defaultDirection") {
                Picker("reader.catalog.comicDirection", selection: direction) {
                    Text("reader.catalog.option.READER_COMIC_DIRECTION_OPTIONS.ltr").tag(IosComicDirection.ltr)
                    Text("reader.catalog.option.READER_COMIC_DIRECTION_OPTIONS.rtl").tag(IosComicDirection.rtl)
                }
            }
        } label: {
            PanelIcon(symbol: "arrow.left.arrow.right")
        }
        .accessibilityLabel(Text("reader.comic.guide.defaultDirection"))
        .accessibilityValue(direction.wrappedValue == .rtl
            ? Text("reader.catalog.option.READER_COMIC_DIRECTION_OPTIONS.rtl")
            : Text("reader.catalog.option.READER_COMIC_DIRECTION_OPTIONS.ltr"))
        .accessibilityIdentifier("reader.comic.guide.direction")
    }

    private func cancelPreview() {
        sliderIsEditing = false
        sliderValue = session.progress
    }

    private func editProgress(_ editing: Bool) {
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

    private var toolbar: some View {
        let guide = (session as? IosComicReaderSession)?.guide
        return VStack(spacing: 0) {
            HStack(spacing: .spaceHalf) {
                Button {
                    if let comic = session as? IosComicReaderSession, comic.guide != nil {
                        comic.endGuide()
                        return
                    }
                    Task {
                        await progressSeek?.value
                        await editor.flush()
                        onClose()
                    }
                } label: {
                    PanelIcon(symbol: "chevron.backward")
                }.accessibilityLabel(guide == nil ? Text("reader.close") : Text("reader.comic.guide.exit"))
                    .accessibilityIdentifier("reader.close")
                VStack(alignment: .leading, spacing: 2) {
                    Text(session.chapterTitle ?? session.displayTitle).font(.headline).lineLimit(1)
                    if let guide {
                        Text(verbatim: guide.label).font(.caption.monospacedDigit()).foregroundStyle(palette.secondary).lineLimit(1)
                    } else if session.chapterTitle != nil {
                        Text(session.displayTitle).font(.caption).foregroundStyle(palette.secondary).lineLimit(1)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                if let comic = session as? IosComicReaderSession,
                   guide == nil, comic.preferences.comicFlow == .paginated, comic.preferences.comicSpread == .double {
                    let format = comic.singlePageMarked ? String(localized: "reader.comic.pair.undo") : String(localized: "reader.comic.pair.single")
                    Button { comic.toggleSinglePage() } label: {
                        PanelIcon(symbol: comic.singlePageMarked ? "rectangle.portrait" : "book")
                            .foregroundStyle(comic.singlePageMarked ? palette.accent : palette.foreground)
                    }
                    .accessibilityLabel(Text(verbatim: String(format: format, locale: .current, comic.pageIndex + 1)))
                    .accessibilityAddTraits(comic.singlePageMarked ? .isSelected : [])
                    .accessibilityIdentifier("reader.comic.pairing")
                }
                if let comic = session as? IosComicReaderSession {
                    Button {
                        if guide == nil { comic.beginGuide() } else { comic.endGuide() }
                    } label: {
                        PanelIcon(symbol: "viewfinder")
                            .foregroundStyle(guide == nil ? palette.foreground : palette.accent)
                    }
                    .accessibilityLabel(guide == nil ? Text("reader.comic.guide") : Text("reader.comic.guide.exit"))
                    .accessibilityAddTraits(guide == nil ? [] : .isSelected)
                    .accessibilityIdentifier("reader.comic.guide")
                    if guide == nil {
                        autoButton { comic.autoPanel = true }
                    } else if comic.canSetDefaultDirection {
                        comicDirectionMenu(comic)
                    }
                    Button { comic.openTools() } label: {
                        PanelIcon(symbol: "ellipsis")
                    }.accessibilityLabel(Text("reader.comic.tools"))
                        .disabled(guide != nil && guide?.image == nil)
                }
                if let owner = (session as? IosReflowableReaderSession)?.comfort {
                    autoButton { owner.autoPanel = true }
                }
                if let tools = (session as? any IosReaderTextHost)?.textTools {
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
                if session.controlMorphology == .pdf {
                    Button { Task { await session.toggleCurrentBookmark() } } label: {
                        PanelIcon(symbol: session.currentBookmarkActive ? "bookmark.fill" : "bookmark")
                    }
                    .accessibilityLabel(Text(session.currentBookmarkActive ? "reader.bookmark.remove.current" : "reader.bookmark.add.current"))
                    .accessibilityIdentifier("reader.pdf.bookmark")
                    .accessibilityAddTraits(session.currentBookmarkActive ? .isSelected : [])
                    if let speech = (session as? IosPdfReaderSession)?.speech {
                        ReaderSpeechButton(speech: speech, palette: palette) { speech.play() }
                    }
                }
            }.padding(.horizontal, 8).background(palette.surface)
            Spacer(minLength: 0)
            if let pdf = session as? IosPdfReaderSession {
                if sliderIsEditing {
                    let index = Int(ErmaoShared.PublicKt.pdfPageAtProgress(
                        progress: sliderValue, pageCount: Int32(pdf.canonicalPageCount)
                    ))
                    IosPdfThumbnail(session: pdf, page: index, palette: palette)
                        .frame(width: 146, height: 190)
                        .shadow(color: .black.opacity(0.2), radius: .space1)
                        .allowsHitTesting(false)
                        .accessibilityIdentifier("reader.pdf.preview")
                } else {
                    IosPdfReturnButton(session: pdf, palette: palette) { navigationFailed = !$0 }
                }
            }
            if sliderIsEditing, let comic = session as? IosComicReaderSession, comic.pageCount > 0 {
                let index = Int((sliderValue * Double(comic.pageCount - 1)).rounded())
                ComicPagePreview(comic: comic, index: index, palette: palette)
                    .frame(width: 146, height: 190)
                    .allowsHitTesting(false)
            }
            VStack(spacing: 8) {
                if let pdf = session as? IosPdfReaderSession {
                    HStack(spacing: .space1) {
                        Button { session.zoomControl(-1) } label: { PanelIcon(symbol: "minus.magnifyingglass") }
                            .accessibilityLabel(Text("reader.pdf.zoom.out"))
                        Button {
                            editor.change {
                                $0.pdfFit = .page
                                $0.pdfZoom = 1
                            }
                        } label: { PanelIcon(symbol: "arrow.down.right.and.arrow.up.left") }
                            .accessibilityLabel(Text("reader.pdf.zoom.fit"))
                        Button { session.zoomControl(1) } label: { PanelIcon(symbol: "plus.magnifyingglass") }
                            .accessibilityLabel(Text("reader.pdf.zoom.in"))
                        Spacer(minLength: 0)
                        autoButton { pdf.autoPanel = true }
                        Button {
                            pdf.interruptReading()
                            pdf.textSheet = IosPdfTextSheet(page: pdf.pageIndex)
                        } label: { PanelIcon(symbol: "text.viewfinder") }
                        .accessibilityLabel(Text("reader.comic.text"))
                        .accessibilityIdentifier("reader.pdf.ocr")
                    }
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
                    Group {
                        if session.controlMorphology == .pdf {
                            IosPdfSeekSlider(value: $sliderValue, enabled: session.canSeekControlProgress,
                                             tint: palette.accent, edit: editProgress, cancel: cancelPreview)
                                .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                        } else {
                            Slider(value: $sliderValue, in: 0 ... 1, onEditingChanged: editProgress)
                                .tint(palette.accent)
                                .disabled(!session.canSeekControlProgress)
                                .accessibilityLabel(Text("reader.progress"))
                                .accessibilityIdentifier("reader.progress")
                        }
                    }
                    .overlay {
                        if sliderIsEditing, session.controlMorphology != .pdf {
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
            if session.controlMorphology == .pdf { cancelPreview() }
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
                    } else if let pdf = session as? IosPdfReaderSession, let tools = pdf.textTools {
                        IosReaderNotebookView(session: pdf, tools: tools, palette: palette)
                    } else {
                        ReaderNotesSheet(session: session, palette: palette)
                    }
                case .search:
                    if let tools = (session as? any IosReaderTextHost)?.textTools {
                        IosReaderSearchView(tools: tools, palette: palette)
                    }
                case .appearance: ReaderPreferenceSheet(session: session, editor: editor, palette: palette, panel: "appearance", wideViewport: wideViewport)
                case .settings: ReaderPreferenceSheet(session: session, editor: editor, palette: palette, panel: "settings", wideViewport: wideViewport)
                }
            }
            .overlay(alignment: .bottom) {
                if let reader = session as? IosReflowableReaderSession {
                    OperationFeedbackOverlay(presenter: reader.quickActionFeedback, clearsOnDisappear: false)
                } else if let pdf = session as? IosPdfReaderSession {
                    OperationFeedbackOverlay(presenter: pdf.quickActionFeedback, clearsOnDisappear: false)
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
        if let pdf = session as? IosPdfReaderSession { return pdf.auto != .off }
        if let comic = session as? IosComicReaderSession { return comic.auto != .off }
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
                .opacity(session.controlsVisible || (session as? IosComicReaderSession)?.guide != nil ? 0 : 1)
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
            if let pdf = session as? IosPdfReaderSession, pdf.auto != .off {
                IosReaderAutoBar(owner: pdf, palette: palette)
            } else if let comic = session as? IosComicReaderSession, comic.auto != .off {
                IosReaderAutoBar(owner: comic, palette: palette)
            } else if let owner = (session as? IosReflowableReaderSession)?.comfort, owner.auto != .off, !owner.speaking {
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
