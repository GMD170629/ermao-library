import ReadiumNavigator
import SwiftUI
import UniformTypeIdentifiers
@preconcurrency import ErmaoShared

struct IosComicReaderView: View {
    @Environment(\.systemColorScheme) private var systemColorScheme
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject var session: IosComicReaderSession
    var onRetry: () -> Void = {}

    var body: some View {
        GeometryReader { geometry in
            ZStack {
                palette.background.ignoresSafeArea()
                IosReaderContentStatusLayout(session: session) {
                    ZStack {
                        content
                            .frame(width: readerContentWidth(available: geometry.size.width, preferred: session.preferences.comicPageWidth))
                        if session.auto == .running {
                            Color.clear.contentShape(Rectangle())
                                .gesture(DragGesture(minimumDistance: 0).onChanged { _ in session.pause() })
                                .accessibilityElement().accessibilityLabel(Text("reader.comfort.pause"))
                                .accessibilityAddTraits(.isButton)
                                .accessibilityAction { session.pause() }
                        }
                    }
                }
                .allowsHitTesting(session.guide == nil)
                .accessibilityHidden(session.guide != nil)
                if session.phase == .reading || session.phase == .background {
                    if let guide = session.guide {
                        IosComicGuidedView(session: session, guide: guide)
                            .ignoresSafeArea(.container)
                            .accessibilityElement()
                            .accessibilityIdentifier("reader.comic.guide.canvas")
                            .accessibilityLabel(Text("reader.comic.guide"))
                            .accessibilityValue(Text(verbatim: guide.label))
                            .accessibilityAdjustableAction { direction in
                                session.stepGuide(forward: direction == .increment)
                            }
                            .accessibilityAction { session.controlsVisible.toggle() }
                            .accessibilityAction(named: Text("reader.comic.tools")) { session.openTools() }
                            .accessibilityAction(named: Text("reader.comic.guide.exit")) { session.endGuide() }
                            .accessibilityAction(.escape) { session.endGuide() }
                    }
                    IosReaderControls(session: session, onClose: close)
                }
                if let snapshot = session.remoteProgressSnapshot {
                    IosPageRemoteProgressNotice(
                        snapshot: snapshot,
                        position: snapshot.position.presentation.page.map {
                            String(format: String(localized: "reader.page.number.format"), Int($0.number))
                        } ?? String(format: "%d%%", Int(snapshot.position.presentation.displayPercent.rounded())),
                        actionFailed: session.remoteProgressActionFailed,
                        onOpen: { Task { await session.goToRemoteProgress() } },
                        onClose: session.dismissRemoteProgressNotice
                    )
                }
            }
            .task(id: geometry.size.width > geometry.size.height) {
                await session.setLandscape(geometry.size.width > geometry.size.height)
            }
            .task(id: session.guide?.id) { await session.loadGuide(viewportSize: geometry.size) }
        }
        // A sheet's keyboard must not resize the underlying comic or change its spread.
        .ignoresSafeArea(.keyboard, edges: .bottom)
        .environment(\.colorScheme, effectiveTheme.preferredColorScheme)
        .preferredColorScheme(effectiveTheme.preferredColorScheme)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader.comic.screen")
        .statusBarHidden(true)
        .persistentSystemOverlays(session.guide != nil && !session.controlsVisible ? .hidden : .automatic)
        .task(id: session.auto == .running) { await session.runAutomatic() }
        .sheet(isPresented: $session.autoPanel) {
            ReaderAutoForm(owner: session, palette: palette)
        }
        .sheet(item: $session.pageTarget) { target in
            IosComicPageTools(session: session, target: target, palette: palette)
        }
        .accessibilityAction(named: Text("reader.controls.show")) { session.showControls() }
        .task {
            await session.open()
            UIApplication.shared.isIdleTimerDisabled = session.preferences.keepScreenAwake
        }
        .onDisappear { session.pause(); UIApplication.shared.isIdleTimerDisabled = false }
        .onChange(of: scenePhase) { _, phase in
            Task {
                switch phase {
                case .background: await session.enterBackground()
                case .active: session.becomeActive()
                case .inactive: session.pause()
                default: break
                }
            }
        }
        .alert(
            String(localized: "reader.error.title"),
            isPresented: Binding(
                get: { session.presentationError != nil },
                set: { _ in session.dismissPresentationError() }
            )
        ) {
            Button(String(localized: "common.ok"), role: .cancel) {}
        } message: { Text(session.presentationError?.localizedDescription ?? "") }
    }

    @ViewBuilder private var content: some View {
        switch session.phase {
        case .opening:
            ProgressView("reader.opening").tint(palette.accent)
        case let .failed(code):
            VStack(spacing: 16) {
                Image(systemName: "exclamationmark.triangle").font(.largeTitle)
                Text("reader.error.title").font(.headline)
                if code == .publicationChanged {
                    Text("reader.comic.changed").multilineTextAlignment(.center)
                    Button("reader.comic.reload", action: onRetry)
                } else {
                    Text(code.localizedDescription).multilineTextAlignment(.center)
                    Button("reader.retry.open", action: onRetry)
                }
                Button("common.close") { dismiss() }
            }
            .padding(24).foregroundStyle(palette.foreground)
        default:
            if let navigator = session.navigator {
                ComicNavigatorHost(navigator: navigator).ignoresSafeArea()
            }
        }
    }

    private var palette: ReaderPalette {
        ReaderPalette(theme: effectiveTheme)
    }

    private var effectiveTheme: IosReaderTheme {
        session.preferences.resolvedTheme(for: systemColorScheme == .dark ? .dark : .light)
    }

    private func close() {
        Task {
            try? await session.close()
            dismiss()
        }
    }
}

private struct ComicNavigatorHost: UIViewControllerRepresentable {
    let navigator: IosComicNavigatorViewController
    func makeUIViewController(context: Context) -> IosComicNavigatorViewController { navigator }
    func updateUIViewController(_ uiViewController: IosComicNavigatorViewController, context: Context) {}
}

extension IosComicOriginal {
    var contentType: UTType { UTType(mimeType: mediaType) ?? .image }

    func coverUpload() async throws -> ErmaoShared.CoverUpload {
        let limit = Int(ErmaoShared.CoverUpload.companion.MAXIMUM_COVER_BYTES)
        let payload: Data
        let mime: String
        if ["image/png", "image/jpeg", "image/webp"].contains(mediaType), data.count <= limit {
            payload = data
            mime = mediaType
        } else {
            guard let image = UIImage(data: data),
                  let jpeg = image.jpegData(compressionQuality: 0.9), jpeg.count <= limit
            else { throw IosReaderFailure(code: .engineError) }
            payload = jpeg
            mime = "image/jpeg"
        }
        guard !payload.isEmpty else { throw IosReaderFailure(code: .resourceMissing) }
        let bytes = try IosBinaryData.shared.bytes(data: payload)
        let suffix = UTType(mimeType: mime)?.preferredFilenameExtension ?? "jpg"
        return ErmaoShared.CoverUpload(fileName: "cover.\(suffix)", mimeType: mime, bytes: bytes)
    }
}

private struct ComicPageDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.image] }
    var data: Data

    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadUnknown) }
        self.data = data
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

private struct ComicPageShare: UIViewControllerRepresentable {
    let image: UIImage
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [image], applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

private struct IosComicPageTools: View {
    enum Operation: Equatable {
        case original, copy, save, share, cover, download, jump
    }
    enum Mode { case tools, focus, text }
    @ObservedObject var session: IosComicReaderSession
    let target: IosComicPageTarget
    let palette: ReaderPalette
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @State private var number: String
    @State private var mode: Mode
    @State private var count: Int
    @State private var selection: ErmaoShared.ComicPageRegion?
    @State private var operation: Operation?
    @State private var notice: String?
    @State private var confirming = false
    @State private var choosingDownloads = false
    @State private var original: IosComicOriginal?
    @State private var exporting = false
    @State private var shareImage: UIImage?
    @State private var textImage: UIImage?
    @State private var sharing = false
    @FocusState private var focused: Bool

    init(session: IosComicReaderSession, target: IosComicPageTarget, palette: ReaderPalette) {
        self.palette = palette
        self.session = session
        self.target = target
        _number = State(initialValue: String(target.index + 1))
        _mode = State(initialValue: target.region == nil ? .tools : .focus)
        _count = State(initialValue: min(3, session.volumes?.downloadable.count ?? 0))
    }

    private var pageLabel: String {
        String(format: String(localized: "reader.comic.page.format"), locale: .current, target.index + 1)
    }

    var body: some View {
        VStack(spacing: .space1) {
            if target.jump { jumpForm }
            else if mode == .tools { menu }
            else { preview }
            if operation != nil { ProgressView("reader.comic.image.loading") }
            if let notice { Text(notice).font(.footnote).padding(.horizontal) }
        }
        .modifier(AppActionSheet(title: mode == .text ? Text("reader.comic.text") : Text(verbatim: pageLabel),
                                 parent: nil, palette: palette,
                                 closeLabel: (mode == .tools || mode == .text) ? Text("reader.comic.close") : Text("reader.comic.full"),
                                 closeIdentifier: "reader.action.close", backIdentifier: "reader.action.back",
                                 onClose: { session.pageTarget = nil }))
        .task(id: operation) { if let operation { await perform(operation) } }
        .task { focused = target.jump }
        .sheet(isPresented: $confirming) {
            ReaderConfirmation(title: "reader.comic.volume.cover",
                               message: Text(String(format: String(localized: "reader.comic.cover.confirm"), session.displayTitle)),
                               parent: "reader.comic.tools", palette: palette, cancel: { confirming = false }) {
                confirming = false
                operation = .cover
            }
        }
        .sheet(isPresented: $choosingDownloads) {
            if let volumes = session.volumes?.downloadable, !volumes.isEmpty {
                VStack(spacing: .space2) {
                    Stepper(value: $count, in: 1...volumes.count) {
                        Text(String(format: String(localized: "reader.comic.download.count"), locale: .current, count))
                    }
                    ReaderActionRow(palette: palette, prominent: true) {
                        Button("reader.comic.download", systemImage: "arrow.down.to.line") {
                            choosingDownloads = false
                            operation = .download
                        }
                    }
                }
                .padding()
                .readerActionSheet("reader.comic.download", parent: "reader.comic.tools", palette: palette)
                .presentationDetents([.height(260), .large])
            }
        }
        .fileExporter(isPresented: $exporting, document: original.map { ComicPageDocument(data: $0.data) },
                      contentType: original?.contentType ?? .image, defaultFilename: String(target.index + 1)) { result in
            switch result {
            case .success: notice = String(localized: "reader.comic.saved")
            case .failure: notice = String(localized: "reader.comic.export.failed")
            }
        }
        .sheet(isPresented: $sharing) {
            if let shareImage { ComicPageShare(image: shareImage) }
        }
        .presentationDetents(detents)
    }

    private var detents: Set<PresentationDetent> {
        if target.jump { return [.height(260)] }
        return mode == .tools ? [.medium, .large] : [.large]
    }

    private var jumpForm: some View {
        let range = String(format: String(localized: "reader.comic.jump.page"), locale: .current, session.pageCount)
        return ScrollView {
            VStack(alignment: .leading, spacing: .space1Half) {
                ReaderPanelGroup(palette: palette) {
                    ReaderSettingLine(title: Text(verbatim: range), symbol: "number", palette: palette, stacksControls: true) {
                        TextField(range, text: $number)
                            .keyboardType(.numberPad).focused($focused)
                            .multilineTextAlignment(.trailing)
                            .monospacedDigit()
                            .frame(minHeight: .iosMinimumTouchTarget)
                            .accessibilityLabel(Text(verbatim: range))
                            .accessibilityIdentifier("reader.comic.jump.field")
                            .onChange(of: number) { _, _ in notice = nil }
                            .onSubmit { operation = .jump }
                    }
                }
                ReaderActionRow(palette: palette, prominent: true) {
                    Button("reader.comic.jump", systemImage: "arrow.right") { operation = .jump }
                        .accessibilityIdentifier("reader.comic.jump")
                }
            }
            .padding(.horizontal, .space2).padding(.vertical, .space1Half)
        }
        .scrollBounceBehavior(.basedOnSize)
        .scrollDismissesKeyboard(.interactively)
        .background(palette.background)
        .disabled(operation != nil)
    }

    private var menu: some View {
        ReaderSettingList(palette: palette) {
            Section {
                Button {
                    if session.guide == nil { session.beginGuide(page: target.index) }
                    else { session.endGuide() }
                } label: {
                    ReaderSettingLabel(title: session.guide == nil ? Text("reader.comic.guide") : Text("reader.comic.guide.exit"),
                                       symbol: "viewfinder", palette: palette)
                }
                .accessibilityIdentifier("reader.comic.guide.menu")
                if session.supportsComicQuality && session.preferences.comicImageVariant != "original" {
                    let full = session.isOriginal(target.index)
                    Button { operation = .original } label: {
                        ReaderSettingLabel(title: full ? Text("reader.comic.original.ready") : Text("reader.comic.original"),
                                           symbol: "photo", palette: palette)
                    }.disabled(full)
                }
                ReaderSettingLink(title: Text("reader.comic.text"), symbol: "text.viewfinder", palette: palette) {
                    notice = nil
                    mode = .text
                }
                .accessibilityIdentifier("reader.comic.text")
            }
            Section {
                Button { operation = .save } label: { ReaderSettingLabel(title: Text("reader.comic.save"), symbol: "square.and.arrow.down", palette: palette) }
                Button { operation = .copy } label: { ReaderSettingLabel(title: Text("reader.comic.copy"), symbol: "doc.on.doc", palette: palette) }
                Button { operation = .share } label: { ReaderSettingLabel(title: Text("reader.comic.share"), symbol: "square.and.arrow.up", palette: palette) }
                if session.setCover != nil {
                    ReaderSettingLink(title: Text("reader.comic.volume.cover"), symbol: "photo", palette: palette) { confirming = true }
                }
            }
            if let volumes = session.volumes?.downloadable, !volumes.isEmpty, session.download != nil {
                Section {
                    ReaderSettingLink(title: Text("reader.comic.download"), symbol: "arrow.down.to.line", palette: palette) {
                        choosingDownloads = true
                    }
                }
            }
        }
        .disabled(operation != nil)
    }

    private var preview: some View {
        let sideBySide = mode == .text && verticalSizeClass == .compact
        let layout = sideBySide ? AnyLayout(HStackLayout(spacing: 0)) : AnyLayout(VStackLayout(spacing: .space1))
        return layout {
            ComicOriginalPreview(session: session, index: target.index, area: target.region,
                                 selecting: mode == .text, selection: $selection) { full in
                if mode == .text { textImage = full }
            }
            .environment(\.layoutDirection, .leftToRight)
            .padding(mode == .text ? .space1 : 0)
            .foregroundStyle(mode == .text ? palette.foreground : Color.white)
            .tint(mode == .text ? palette.accent : Color.white)
            .background(mode == .text ? palette.surface : Color.black,
                        in: RoundedRectangle(cornerRadius: mode == .text ? .space1Half : 0))
            .padding(.leading, mode == .text ? .space2 : 0)
            .padding(.trailing, mode == .text && !sideBySide ? .space2 : 0)
            if mode == .text, let textImage {
                IosComicTextTools(image: textImage, area: $selection, palette: palette)
            }
            if mode == .focus {
                ReaderActionRow(palette: palette) {
                    Button { session.pageTarget = nil } label: {
                        ReaderPanelToolLabel(title: "reader.comic.full", symbol: "arrow.uturn.backward")
                    }
                }.padding(.horizontal)
            }
        }
        .padding(.vertical, mode == .text ? .space1 : 0)
        .background(palette.background.ignoresSafeArea())
    }

    private func perform(_ request: Operation) async {
        defer { if !Task.isCancelled { operation = nil } }
        focused = false
        notice = nil
        do {
            switch request {
            case .jump:
                guard let page = Int(number.trimmingCharacters(in: .whitespacesAndNewlines)),
                      page >= 1, page <= session.pageCount else {
                    notice = String(format: String(localized: "reader.comic.jump.error"), locale: .current, session.pageCount)
                    return
                }
                let moved = await session.goToPage(page - 1)
                try Task.checkCancellation()
                if moved { session.pageTarget = nil } else { notice = String(localized: "reader.comic.tools.failed") }
            case .original:
                let shown = try await session.showOriginal(target.index)
                try Task.checkCancellation()
                if shown { session.pageTarget = nil } else { notice = String(localized: "reader.comic.tools.failed") }
            case .download:
                guard let download = session.download,
                      let ids = session.volumes?.downloadable.prefix(count).map(\.resourceId) else { return }
                let accepted = await download(ids)
                notice = accepted ? String(localized: "reader.comic.download.done") : String(localized: "reader.comic.download.fail")
            case .cover, .share, .save, .copy:
                let file: IosComicOriginal
                if let original { file = original } else { file = try await session.original(target.index) }
                try Task.checkCancellation()
                original = file
                switch request {
                case .cover:
                    let saved = try await session.setCover?(file)
                    notice = saved == true ? String(localized: "reader.comic.cover.done") : String(localized: "reader.comic.cover.failed")
                case .copy:
                    UIPasteboard.general.setData(file.data, forPasteboardType: file.contentType.identifier)
                    notice = String(localized: "reader.comic.copy.done")
                case .share:
                    guard let image = UIImage(data: file.data) else { throw IosReaderFailure(code: .engineError) }
                    shareImage = image
                    sharing = true
                case .save: exporting = true
                default: break
                }
            }
        } catch is CancellationError {
            return
        } catch {
            notice = request == .cover ? String(localized: "reader.comic.cover.failed") : String(localized: "reader.comic.export.failed")
        }
    }
}

private struct ComicOriginalPreview: View {
    @ObservedObject var session: IosComicReaderSession
    let index: Int
    let area: ErmaoShared.ComicPageRegion?
    let selecting: Bool
    @Binding var selection: ErmaoShared.ComicPageRegion?
    @GestureState private var draft: ErmaoShared.ComicPageRegion? = nil

    private func region(for drag: DragGesture.Value, width: CGFloat, height: CGFloat) -> ErmaoShared.ComicPageRegion? {
        guard selecting, width > 0, height > 0 else { return nil }
        return ErmaoShared.ComicPageRegion.companion.selection(
            startX: Double(drag.startLocation.x / width), startY: Double(drag.startLocation.y / height),
            endX: Double(drag.location.x / width), endY: Double(drag.location.y / height)
        )
    }

    let didLoad: (UIImage) -> Void
    @State private var original: UIImage?

    private var image: UIImage? {
        guard let original else { return nil }
        guard let region = area, let pixels = original.cgImage else { return original }
        let rect = region.pixelRect(in: pixels)
        guard let crop = pixels.cropping(to: rect) else { return original }
        return UIImage(cgImage: crop)
    }
    @State private var failed = false

    var body: some View {
        GeometryReader { geometry in
            ZStack {
                if let image {
                    let width = min(geometry.size.width, geometry.size.height * image.size.width / image.size.height)
                    let height = width * image.size.height / image.size.width
                    Image(uiImage: image).resizable().frame(width: width, height: height)
                        .accessibilityLabel(Text(String(format: String(localized: "reader.comic.page.format"), index + 1)))
                        .overlay(alignment: .topLeading) {
                            if selecting, let selection = draft ?? self.selection {
                                Rectangle().fill(.white.opacity(0.2))
                                    .overlay(Rectangle().stroke(.black, lineWidth: 4))
                                    .overlay(Rectangle().stroke(.white, lineWidth: 2))
                                    .frame(width: width * CGFloat(selection.right - selection.left),
                                           height: height * CGFloat(selection.bottom - selection.top))
                                    .offset(x: width * CGFloat(selection.left), y: height * CGFloat(selection.top))
                                    .allowsHitTesting(false)
                            }
                        }
                        .contentShape(Rectangle())
                        .gesture(DragGesture(minimumDistance: 0)
                            .updating($draft) { drag, state, _ in
                                state = region(for: drag, width: width, height: height)
                            }
                            .onEnded { drag in
                                if let area = region(for: drag, width: width, height: height) { selection = area }
                            })
                } else if failed {
                    Text("reader.comic.tools.failed")
                } else { ProgressView() }
            }
            .frame(width: geometry.size.width, height: geometry.size.height)
        }
        .task(id: index) {
            do {
                let source = try await session.original(index)
                guard let navigator = session.navigator else { return }
                let full = try await navigator.decodePageData(source.data, index: index)
                try Task.checkCancellation()
                original = full
                didLoad(full)
            } catch { if !Task.isCancelled { failed = true } }
        }
    }
}
