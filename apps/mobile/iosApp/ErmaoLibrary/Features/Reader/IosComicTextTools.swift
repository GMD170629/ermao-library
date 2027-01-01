import SwiftUI
import Translation
import Vision
@preconcurrency import ErmaoShared

extension ErmaoShared.ComicPageRegion {
    func sourceRegion(rotation: Int32) -> ComicPageRegion? {
        guard rotation != 0 else { return self }
        let start = ReaderPdfPoint(x: left, y: top).rotate(degrees: -rotation)
        let end = ReaderPdfPoint(x: right, y: bottom).rotate(degrees: -rotation)
        return ComicPageRegion.companion.selection(startX: start.x, startY: start.y, endX: end.x, endY: end.y)
    }

    func pixelRect(in image: CGImage) -> CGRect {
        CGRect(x: left * Double(image.width), y: top * Double(image.height),
               width: (right - left) * Double(image.width),
               height: (bottom - top) * Double(image.height)).integral
    }
}

private enum ComicTextJob: Equatable {
    case read
    case translate
}

struct IosReaderImageTextTools: View {
    let image: UIImage?
    var quote: String? = nil
    var rotation: Int32 = 0
    @Binding var area: ErmaoShared.ComicPageRegion?
    let palette: ReaderPalette
    @Environment(\.locale) private var locale
    @Environment(\.openURL) private var openURL
    @State private var source = ""
    @State private var target = ""
    @State private var result: String?
    @State private var translation = ""
    @State private var job: ComicTextJob?
    @State private var fallback = false
    @State private var notice: LocalizedStringKey?

    private var languages: ErmaoShared.ComicTextLanguages { .shared }

    private func name(_ tag: String) -> LocalizedStringKey {
        switch tag {
        case "zh-CN": "reader.comic.text.chinese"
        case "zh-TW": "reader.comic.text.traditional"
        case "ja": "reader.comic.text.japanese"
        case "ko": "reader.comic.text.korean"
        default: "reader.comic.text.english"
        }
    }

    private func clearTranslation() {
        job = nil
        translation = ""
        fallback = false
        notice = nil
    }

    private func copy(_ text: String) {
        UIPasteboard.general.string = text
        notice = "reader.comic.text.copied"
    }

    private func languagePicker(_ title: LocalizedStringKey, _ value: Binding<String>) -> some View {
        VStack(spacing: 0) {
            Text(title).font(.caption).foregroundStyle(palette.secondary)
            Picker(title, selection: value) {
                ForEach(languages.supported, id: \.self) { tag in Text(name(tag)).tag(tag) }
            }
            .pickerStyle(.menu)
            .frame(minHeight: .iosMinimumTouchTarget)
            .tint(palette.accent)
        }
        .frame(maxWidth: .infinity)
    }

    private var readLabel: LocalizedStringKey {
        area == nil ? "reader.comic.text.page" : "reader.comic.text.area"
    }

    private var hasText: Bool {
        !(result ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private var actions: some View {
        VStack(spacing: .space1) {
            if result != nil {
                ReaderActionRow(palette: palette) {
                    if area != nil {
                        Button { area = nil } label: {
                            Label("reader.comic.text.clear", systemImage: "xmark")
                        }
                    }
                    if hasText, image != nil {
                        Button { job = .read } label: {
                            Label(readLabel, systemImage: "text.viewfinder")
                        }
                    }
                    if let result {
                        Button { copy(result) } label: {
                            Label("reader.comic.text.copy", systemImage: "doc.on.doc")
                        }.disabled(!hasText)
                    }
                }
            }
            ReaderActionRow(palette: palette, prominent: true) {
                Button {
                    guard hasText, let result else { job = .read; return }
                    clearTranslation()
                    if source == target { translation = result }
                    else { job = .translate }
                } label: {
                    Label(hasText ? "reader.comic.text.translate" : readLabel,
                          systemImage: hasText ? "character.bubble" : "text.viewfinder")
                }
                .disabled(image == nil && !hasText)
            }
        }
    }

    var body: some View {
        ScrollView {
            VStack(spacing: .space1) {
                if result == nil {
                    Group {
                        if area == nil {
                            Text("reader.comic.text.hint").font(.footnote).foregroundStyle(palette.secondary)
                        } else {
                            Button { area = nil } label: {
                                ReaderPanelToolLabel(title: "reader.comic.text.clear", symbol: "xmark")
                            }.tint(palette.accent)
                        }
                    }.frame(minHeight: .iosMinimumTouchTarget)
                }
                if !source.isEmpty && !target.isEmpty {
                    ReaderPanelGroup(palette: palette) {
                        HStack(spacing: .space1) {
                            languagePicker("reader.comic.text.source", $source)
                            Image(systemName: "arrow.right").foregroundStyle(palette.secondary).accessibilityHidden(true)
                            languagePicker("reader.comic.text.target", $target)
                        }.padding(.vertical, .space1)
                    }
                }
                if result != nil {
                    ReaderPanelGroup(palette: palette) {
                        VStack(alignment: .leading, spacing: .spaceHalf) {
                            Text(quote == nil ? "reader.comic.text.result" : "reader.pdf.text.selection").font(.caption).foregroundStyle(palette.secondary)
                            TextField("reader.comic.text.result", text: Binding(
                                get: { self.result ?? "" },
                                set: { self.result = $0; clearTranslation() }
                            ), axis: .vertical)
                            .lineLimit(2...4)
                            .textFieldStyle(.plain)
                        }.padding(.vertical, .space1)
                    }
                }
                actions
                if let result {
                    if !translation.isEmpty {
                        ReaderPanelGroup(palette: palette) {
                            Text(translation).textSelection(.enabled)
                                .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, .space1)
                            ReaderActionRow(palette: palette) {
                                Button { copy(translation) } label: {
                                    ReaderPanelToolLabel(title: "reader.comic.text.copy.translation", symbol: "doc.on.doc")
                                }
                            }
                        }
                    }
                    if fallback {
                        Text("reader.comic.text.external").font(.footnote)
                        ReaderActionRow(palette: palette) {
                            Button {
                                let value = ErmaoShared.ComicTextBrowser.shared.translationUrl(
                                    text: result, source: source, target: target
                                )
                                guard let url = URL(string: value) else { notice = "reader.comic.text.browser.failed"; return }
                                openURL(url) { accepted in
                                    if !accepted { notice = "reader.comic.text.browser.failed" }
                                }
                            } label: {
                                ReaderPanelToolLabel(title: "reader.comic.text.browser", symbol: "safari")
                            }
                        }
                    }
                }
                if let notice { Text(notice).font(.footnote) }
                if job == .read { ProgressView("reader.comic.text.reading") }
                if job == .translate {
                    ProgressView("reader.comic.text.translating")
                    if #available(iOS 18, *) {
                        LocalComicTranslation(text: result ?? "", source: source, target: target) { value in
                            translation = value ?? ""
                            fallback = translation.isEmpty
                            job = nil
                        }
                    } else {
                        Color.clear.frame(height: 0).onAppear { fallback = true; job = nil }
                    }
                }
            }
            .disabled(job != nil)
            .padding(.horizontal)
        }
        .scrollBounceBehavior(.basedOnSize)
        .scrollDismissesKeyboard(.interactively)
        .frame(maxHeight: result == nil ? 210 : 380)
        .onAppear {
            if source.isEmpty { result = quote; source = languages.source(locale: locale.identifier) }
        }
        .onChange(of: source) { _, value in
            clearTranslation()
            target = languages.target(source: value, locale: locale.identifier)
            if quote == nil { result = nil }
        }
        .onChange(of: area) { _, _ in clearTranslation(); result = nil }
        .onChange(of: target) { _, _ in clearTranslation() }
        .task(id: job) {
            guard job == .read else { return }
            do {
                guard let pixels = image?.cgImage else { throw CocoaError(.fileReadCorruptFile) }
                let rect = area?.sourceRegion(rotation: rotation)?.pixelRect(in: pixels)
                if area != nil && rect == nil { throw CocoaError(.fileReadCorruptFile) }
                let value = try await Self.recognize(pixels, rect: rect, rotation: rotation, language: source)
                try Task.checkCancellation()
                clearTranslation()
                result = value
                if value.isEmpty { notice = "reader.comic.text.empty" }
            } catch {
                if !Task.isCancelled { job = nil; notice = "reader.comic.text.failed" }
            }
        }
    }

    nonisolated private static func recognize(
        _ image: CGImage, rect: CGRect?, rotation: Int32, language: String
    ) async throws -> String {
        var pixels = image
        if let rect {
            guard let crop = pixels.cropping(to: rect) else { throw CocoaError(.fileReadCorruptFile) }
            pixels = crop
        }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        let tags = ["zh-CN": "zh-Hans", "zh-TW": "zh-Hant", "ja": "ja-JP", "en": "en-US", "ko": "ko-KR"]
        request.recognitionLanguages = [tags[language] ?? language]
        try Task.checkCancellation()
        let orientation: CGImagePropertyOrientation = switch rotation {
        case 90: .right
        case 180: .down
        case 270: .left
        default: .up
        }
        try VNImageRequestHandler(cgImage: pixels, orientation: orientation, options: [:]).perform([request])
        return (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }
            .joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

@available(iOS 18, *)
private struct LocalComicTranslation: View {
    let text: String
    let source: String
    let target: String
    let completion: @MainActor (String?) -> Void

    var body: some View {
        Color.clear.frame(height: 0)
            .translationTask(source: Locale.Language(identifier: source), target: Locale.Language(identifier: target)) { @Sendable [text, source, target, completion] session in
                do {
                    let status = await LanguageAvailability().status(
                        from: Locale.Language(identifier: source), to: Locale.Language(identifier: target))
                    if status == .supported {
                        let approved = await AppUpdateStore.shared.confirmMobileData()
                        guard !Task.isCancelled else { return }
                        guard approved else { await completion(nil); return }
                    }
                    let response = try await session.translate(text)
                    if !Task.isCancelled { await completion(response.targetText) }
                } catch {
                    if !Task.isCancelled { await completion(nil) }
                }
            }
    }
}

struct ReaderRecognitionPreview: View {
    let image: UIImage
    let label: String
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

    var body: some View {
        GeometryReader { geometry in
            ZStack {
                let width = min(geometry.size.width, geometry.size.height * image.size.width / image.size.height)
                let height = width * image.size.height / image.size.width
                Image(uiImage: image).resizable().frame(width: width, height: height)
                    .accessibilityLabel(Text(verbatim: label))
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
            }
            .frame(width: geometry.size.width, height: geometry.size.height)
        }
    }
}
