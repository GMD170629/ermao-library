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
                    content
                        .frame(width: readerContentWidth(available: geometry.size.width, preferred: session.preferences.comicPageWidth))
                }
                if session.phase == .reading || session.phase == .background {
                    IosReaderControls(session: session, onClose: close)
                }
                if session.automatic {
                    Color.clear.ignoresSafeArea().contentShape(Rectangle())
                        .gesture(DragGesture(minimumDistance: 0).onChanged { _ in session.pauseAutomatic() })
                        .accessibilityElement().accessibilityLabel(Text("reader.comic.turn.pause"))
                        .accessibilityAddTraits(.isButton)
                        .accessibilityAction { session.pauseAutomatic() }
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
        }
        .environment(\.colorScheme, effectiveTheme.preferredColorScheme)
        .preferredColorScheme(effectiveTheme.preferredColorScheme)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader.comic.screen")
        .statusBarHidden(true)
        .task(id: session.automatic) { await session.runAutomatic() }
        .sheet(item: $session.pageTarget) { target in
            IosComicPageTools(session: session, target: target)
        }
        .accessibilityAction(named: Text("reader.controls.show")) { session.showControls() }
        .task {
            await session.open()
            UIApplication.shared.isIdleTimerDisabled = session.preferences.keepScreenAwake
        }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
        .onChange(of: scenePhase) { _, phase in
            Task {
                switch phase {
                case .background: await session.enterBackground()
                case .active: session.becomeActive()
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
        case adjacentPage(Int)
    }
    enum Mode { case tools, pair, select, focus, panels, text }
    @ObservedObject var session: IosComicReaderSession
    let target: IosComicPageTarget
    @State private var number: String
    @State private var mode: Mode
    @State private var reversed: Bool
    @State private var panelPage: Int
    @State private var panel = 0
    @State private var panels: [ErmaoShared.ComicPageRegion] = []
    @State private var count: Int
    @State private var selection: ErmaoShared.ComicPageRegion?
    @State private var operation: Operation?
    @State private var notice: String?
    @State private var confirming = false
    @State private var original: IosComicOriginal?
    @State private var exporting = false
    @State private var shareImage: UIImage?
    @State private var textImage: UIImage?
    @State private var sharing = false
    @FocusState private var focused: Bool

    init(session: IosComicReaderSession, target: IosComicPageTarget) {
        self.session = session
        self.target = target
        _number = State(initialValue: String(target.index + 1))
        _panelPage = State(initialValue: target.index)
        _mode = State(initialValue: target.region == nil ? .tools : .focus)
        _reversed = State(initialValue: session.preferences.comicDirection == .rtl)
        _count = State(initialValue: min(3, session.volumes?.downloadable.count ?? 0))
    }

    private var pageLabel: String {
        String(format: String(localized: "reader.comic.page.format"), locale: .current, panelPage + 1)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 8) {
                if mode == .tools { menu } else { preview }
                if operation != nil { ProgressView("reader.comic.image.loading") }
                if let notice { Text(notice).font(.footnote).padding(.horizontal) }
            }
            .navigationTitle(pageLabel)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button { session.pageTarget = nil } label: {
                        if mode == .tools { Text("reader.comic.close") } else { Text("reader.comic.full") }
                    }
                }
            }
        }
        .task(id: operation) { if let operation { await perform(operation) } }
        .task { focused = target.jump }
        .alert(String(format: String(localized: "reader.comic.cover.confirm"), session.displayTitle),
               isPresented: $confirming) {
            Button("reader.comic.volume.cover") { operation = .cover }
            Button("reader.comic.cancel", role: .cancel) {}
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
        .presentationDetents([.large])
    }

    private var menu: some View {
        Form {
            Section {
                HStack {
                    TextField(String(format: String(localized: "reader.comic.jump.page"), session.pageCount), text: $number)
                        .keyboardType(.numberPad).focused($focused)
                        .onSubmit { operation = .jump }
                    Button("reader.comic.jump") { operation = .jump }.buttonStyle(.borderedProminent)
                }
            }
            Section {
                if session.supportsComicQuality && session.preferences.comicImageVariant != "original" {
                    let full = session.isOriginal(target.index)
                    Button { operation = .original } label: {
                        if full { Text("reader.comic.original.ready") } else { Text("reader.comic.original") }
                    }.disabled(full)
                }
                if session.pageCount > 1 {
                    Button { mode = .pair } label: { Label("reader.comic.pair", systemImage: "book.pages") }
                }
                Button { mode = .text } label: { Label("reader.comic.text", systemImage: "text.viewfinder") }
                Button { mode = .panels } label: { Label("reader.comic.panels", systemImage: "square.grid.2x2") }
                Button { mode = .select } label: { Label("reader.comic.select", systemImage: "viewfinder") }
            }
            Section {
                Button { operation = .save } label: { Label("reader.comic.save", systemImage: "square.and.arrow.down") }
                Button { operation = .copy } label: { Label("reader.comic.copy", systemImage: "doc.on.doc") }
                Button { operation = .share } label: { Label("reader.comic.share", systemImage: "square.and.arrow.up") }
                if session.setCover != nil {
                    Button { confirming = true } label: { Label("reader.comic.volume.cover", systemImage: "photo") }
                }
            }
            if let volumes = session.volumes?.downloadable, !volumes.isEmpty, session.download != nil {
                Section {
                    Stepper(value: $count, in: 1...volumes.count) {
                        Text(String(format: String(localized: "reader.comic.download.count"), locale: .current, count))
                    }
                    Button("reader.comic.download") { operation = .download }
                }
            }
        }
        .disabled(operation != nil)
    }

    private var shownPages: [Int] {
        guard mode == .pair else { return [panelPage] }
        guard let first = session.navigator?.temporarySpreadStart(target.index) else { return [target.index] }
        return reversed ? [first + 1, first] : [first, first + 1]
    }

    private var selectedPanel: Int { panel < 0 ? panels.count - 1 : panel }

    private func stepPanel(_ step: Int) {
        guard operation == nil else { return }
        let next = selectedPanel + step
        if panels.indices.contains(next) { panel = next }
        else if (0..<session.pageCount).contains(panelPage + step) { operation = .adjacentPage(step) }
    }

    private var panelControls: some View {
        VStack(spacing: 6) {
            if panels.count > 1 {
                Text(String(format: String(localized: "reader.comic.panel.count"), locale: .current,
                            selectedPanel + 1, panels.count)).monospacedDigit()
            } else if panels.count == 1 {
                Text("reader.comic.panel.whole").font(.footnote)
            }
            HStack {
                Button("reader.comic.panel.previous") { stepPanel(-1) }
                    .buttonStyle(.bordered).disabled(selectedPanel <= 0 && panelPage == 0)
                Button("reader.comic.panel.next") { stepPanel(1) }
                    .buttonStyle(.borderedProminent)
                    .disabled(selectedPanel + 1 >= panels.count && panelPage + 1 >= session.pageCount)
            }
            .disabled(operation != nil)
            .environment(\.layoutDirection, reversed ? .rightToLeft : .leftToRight)
        }
    }

    private var preview: some View {
        VStack {
            if mode == .text { Text("reader.comic.text.hint").font(.footnote).padding(.horizontal) }
            if mode == .select { Text("reader.comic.select.note").font(.footnote).padding(.horizontal) }
            HStack(spacing: 0) {
                ForEach(shownPages, id: \.self) { index in
                    ComicOriginalPreview(session: session, index: index, area: target.region,
                                         selecting: mode == .select || mode == .text, selection: $selection,
                                         guided: mode == .panels, panels: $panels, panel: selectedPanel) { full in
                        if mode == .text { textImage = full }
                    }
                }
            }
            .environment(\.layoutDirection, .leftToRight)
            .background(Color.black)
            .simultaneousGesture(DragGesture(minimumDistance: 30).onEnded { drag in
                guard mode == .panels, abs(drag.translation.width) > abs(drag.translation.height) else { return }
                stepPanel((drag.translation.width > 0) == reversed ? 1 : -1)
            })
            if mode == .panels { panelControls }
            if mode == .text, let textImage {
                IosComicTextTools(image: textImage, area: selection)
            }
            if mode == .pair {
                Button("reader.comic.pair.swap") { reversed.toggle() }.buttonStyle(.bordered)
            }
            if mode == .select {
                Button("reader.comic.select.save") {
                    guard let selection else { return }
                    if session.saveRegion(selection, index: target.index) { session.pageTarget = nil }
                    else { notice = String(localized: "reader.comic.bookmark.error") }
                }.buttonStyle(.borderedProminent).disabled(selection == nil)
            }
        }
    }

    private func perform(_ request: Operation) async {
        defer { if !Task.isCancelled { operation = nil } }
        focused = false
        notice = nil
        do {
            switch request {
            case .adjacentPage(let step):
                let moved = await session.goToPage(panelPage + step)
                try Task.checkCancellation()
                if moved {
                    panel = step > 0 ? 0 : -1
                    panels = []
                    panelPage += step
                } else { notice = String(localized: "reader.comic.tools.failed") }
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
    let guided: Bool
    @Binding var panels: [ErmaoShared.ComicPageRegion]
    let panel: Int
    let didLoad: (UIImage) -> Void
    @State private var original: UIImage?

    private var image: UIImage? {
        guard let original else { return nil }
        let region = guided && panels.indices.contains(panel) ? panels[panel] : area
        guard let region, let pixels = original.cgImage else { return original }
        let rect = CGRect(x: region.left * Double(pixels.width), y: region.top * Double(pixels.height),
                          width: (region.right - region.left) * Double(pixels.width),
                          height: (region.bottom - region.top) * Double(pixels.height)).integral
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
                            if selecting, let selection {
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
                        .gesture(DragGesture(minimumDistance: 0).onChanged { drag in
                            guard selecting, width > 0, height > 0 else { return }
                            selection = ErmaoShared.ComicPageRegion.companion.selection(
                                startX: Double(drag.startLocation.x / width), startY: Double(drag.startLocation.y / height),
                                endX: Double(drag.location.x / width), endY: Double(drag.location.y / height)
                            )
                        })
                } else if failed {
                    Text("reader.comic.tools.failed").foregroundStyle(.white)
                } else { ProgressView().tint(.white) }
            }
            .frame(width: geometry.size.width, height: geometry.size.height)
        }
        .task(id: index) {
            do {
                let source = try await session.original(index)
                guard let navigator = session.navigator else { return }
                let full = try await navigator.decodePageData(source.data, index: index)
                try Task.checkCancellation()
                if guided {
                    let detected = await IosComicNavigatorViewController.detectPanels(
                        full, rtl: session.preferences.comicDirection == .rtl
                    )
                    try Task.checkCancellation()
                    panels = detected
                }
                original = full
                didLoad(full)
            } catch { if !Task.isCancelled { failed = true } }
        }
    }
}
