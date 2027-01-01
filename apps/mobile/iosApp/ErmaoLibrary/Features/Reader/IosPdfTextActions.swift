import SwiftUI
@preconcurrency import ErmaoShared

struct IosPdfTextActions: View {
    @ObservedObject var session: IosPdfReaderSession
    @ObservedObject var tools: IosReaderTextTools
    let palette: ReaderPalette
    @State private var failed = false
    @State private var lookup: IosPdfTextSheet?

    var body: some View {
        VStack(spacing: .space1) {
            IosReaderExcerptOverlay(tools: tools, palette: palette)
            if !session.controlsVisible {
                if let selection = session.selectedText {
                    selectionActions(selection)
                } else if tools.selected != nil {
                    VStack(spacing: 0) {
                        if failed { Text("reader.notes.no_location").font(.footnote) }
                        HStack(spacing: .spaceHalf) {
                            IosReaderSearchStepper(tools: tools, failed: $failed)
                            Button { tools.endPreview() } label: { PanelIcon(symbol: "xmark") }
                                .accessibilityLabel(Text("common.close"))
                        }
                    }
                    .background(palette.surface, in: RoundedRectangle(cornerRadius: .space1Half))
                }
                if session.auto == .off, let speech = session.speech { PdfSpeechActions(speech: speech, palette: palette) }
            }
        }
        .padding(.horizontal, .space1)
        .foregroundStyle(palette.foreground)
        .tint(palette.accent)
        .frame(maxHeight: .infinity, alignment: .bottom)
        .padding(.bottom, session.controlsVisible ? 200 : (session.auto == .off ? 32 : 76))
        .sheet(item: $lookup) { item in PdfDictionaryLookup(word: item.quote ?? "") }
    }

    private func selectionActions(_ selection: IosPdfSelection) -> some View {
        let quote = selection.passage.quote
        return ScrollView {
            VStack(spacing: .space1) {
                Text(verbatim: quote).lineLimit(3).frame(maxWidth: .infinity, alignment: .leading)
                if session.textEdition == nil {
                    Text("reader.pdf.text.version").font(.footnote).foregroundStyle(palette.secondary)
                }
                ReaderActionRow(palette: palette) {
                    Button {
                        UIPasteboard.general.string = quote
                        session.interruptReading()
                        tools.feedback(String(localized: "reader.notes.copy_done"))
                    } label: { Label("reader.notes.copy", systemImage: "doc.on.doc") }
                    Button { lookup = IosPdfTextSheet(page: selection.page, quote: quote) } label: {
                        Label("reader.pdf.text.lookup", systemImage: "book.closed")
                    }
                    Button { session.textSheet = IosPdfTextSheet(page: selection.page, quote: quote) } label: {
                        Label("reader.comic.text.translate", systemImage: "character.bubble")
                    }
                }
                ReaderActionRow(palette: palette) {
                    Button { session.annotate(selection, edit: false) } label: {
                        Label("reader.notes.mark", systemImage: "highlighter")
                    }.disabled(session.textEdition == nil)
                    Button { session.annotate(selection, edit: true) } label: {
                        Label("reader.notes.write", systemImage: "square.and.pencil")
                    }.disabled(session.textEdition == nil)
                }
                ReaderActionRow(palette: palette) {
                    Button {
                        session.interruptReading()
                        tools.openSearch(quote)
                    } label: { Label("reader.notes.search", systemImage: "magnifyingglass") }
                    if let speech = session.speech {
                        Button { speech.play(selection) } label: { Label("reader.speech.start", systemImage: "headphones") }
                    }
                    Button { session.interruptReading() } label: { Label("common.close", systemImage: "xmark") }
                }
            }
            .padding(.space1Half)
        }
        .scrollBounceBehavior(.basedOnSize)
        .frame(maxHeight: 270)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: .space1Half))
        .accessibilityIdentifier("reader.pdf.selection")
    }
}

private struct PdfSpeechActions: View {
    @ObservedObject var speech: IosPdfSpeech
    let palette: ReaderPalette

    var body: some View {
        Group {
            if speech.active {
                ReaderActionRow(palette: palette) {
                    if speech.state == .playing {
                        Button(action: speech.pause) { Label("reader.speech.pause", systemImage: "pause") }
                            .accessibilityIdentifier("reader.pdf.speech.pause")
                    } else if speech.state == .paused {
                        Button(action: speech.resume) { Label("reader.speech.resume", systemImage: "play") }
                            .accessibilityIdentifier("reader.pdf.speech.resume")
                    }
                    Button(action: speech.stop) { Label("reader.speech.stop", systemImage: "stop") }
                        .accessibilityIdentifier("reader.pdf.speech.stop")
                }
                .padding(.space1)
                .background(palette.surface, in: RoundedRectangle(cornerRadius: .space1Half))
            } else {
                Color.clear.frame(height: 0)
            }
        }
        .alert("reader.error.title", isPresented: Binding(
            get: { speech.problem != nil }, set: { if !$0 { speech.problem = nil } }
        )) {
            Button("common.ok", role: .cancel) {}
        } message: { if let problem = speech.problem { Text(problem) } }
    }
}

private struct PdfDictionaryLookup: UIViewControllerRepresentable {
    let word: String
    func makeUIViewController(context: Context) -> UIReferenceLibraryViewController {
        UIReferenceLibraryViewController(term: word)
    }
    func updateUIViewController(_ uiViewController: UIReferenceLibraryViewController, context: Context) {}
}

struct IosPdfTextReview: View {
    @ObservedObject var session: IosPdfReaderSession
    let item: IosPdfTextSheet
    let palette: ReaderPalette
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @State private var image: UIImage?
    @State private var area: ComicPageRegion?
    @State private var failed = false

    var body: some View {
        let layout = verticalSizeClass == .compact
            ? AnyLayout(HStackLayout(spacing: .space1))
            : AnyLayout(VStackLayout(spacing: .space1))
        layout {
            if let quote = item.quote {
                IosReaderImageTextTools(image: nil, quote: quote, area: $area, palette: palette)
            } else if let image {
                ReaderRecognitionPreview(
                    image: image, label: IosPdfReaderSession.pageNumber(item.page), selecting: true, selection: $area
                )
                .environment(\.layoutDirection, .leftToRight)
                IosReaderImageTextTools(image: image, rotation: Int32(session.preferences.pdfRotation), area: $area, palette: palette)
            } else if failed {
                Text("reader.pdf.text.failed")
            } else {
                ProgressView()
            }
        }
        .padding(.space1)
        .background(palette.background.ignoresSafeArea())
        .foregroundStyle(palette.foreground)
        .tint(palette.accent)
        .readerActionSheet(item.quote == nil ? "reader.comic.text" : "reader.comic.text.translate", palette: palette)
        .presentationDetents([.large])
        .task(id: item.id) {
            guard item.quote == nil, let navigator = session.navigator else { return }
            do {
                let raw = try await navigator.recognitionImage(item.page)
                guard !Task.isCancelled, session.navigator === navigator else { return }
                image = raw
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }
}
