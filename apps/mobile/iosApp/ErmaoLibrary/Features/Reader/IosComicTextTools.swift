import SwiftUI
import Translation
import Vision
@preconcurrency import ErmaoShared

private enum ComicTextJob: Equatable {
    case read
    case translate
}

struct IosComicTextTools: View {
    let image: UIImage
    let area: ErmaoShared.ComicPageRegion?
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

    var body: some View {
        ScrollView {
            VStack(spacing: 8) {
                HStack {
                    Picker("reader.comic.text.source", selection: $source) {
                        ForEach(languages.supported, id: \.self) { tag in Text(name(tag)).tag(tag) }
                    }
                    Button { job = .read } label: {
                        if area == nil { Text("reader.comic.text.page") }
                        else { Text("reader.comic.text.area") }
                    }.buttonStyle(.borderedProminent)
                }
                if let result {
                    TextField("reader.comic.text.result", text: Binding(
                        get: { self.result ?? "" },
                        set: { self.result = $0; clearTranslation() }
                    ), axis: .vertical)
                    .lineLimit(1...4)
                    .textFieldStyle(.roundedBorder)
                    HStack {
                        Button("reader.comic.text.copy") { copy(result) }.disabled(result.isEmpty)
                        Picker("reader.comic.text.target", selection: $target) {
                            ForEach(languages.supported, id: \.self) { tag in Text(name(tag)).tag(tag) }
                        }
                        Button("reader.comic.text.translate") {
                            clearTranslation()
                            if source == target { translation = result }
                            else { job = .translate }
                        }.buttonStyle(.borderedProminent).disabled(result.isEmpty)
                    }
                    if !translation.isEmpty {
                        Text(translation).textSelection(.enabled)
                        Button("reader.comic.text.copy.translation") { copy(translation) }
                    }
                    if fallback {
                        Text("reader.comic.text.external").font(.footnote)
                        Button("reader.comic.text.browser") {
                            let value = ErmaoShared.ComicTextBrowser.shared.translationUrl(
                                text: result, source: source, target: target
                            )
                            guard let url = URL(string: value) else { notice = "reader.comic.text.browser.failed"; return }
                            openURL(url) { accepted in
                                if !accepted { notice = "reader.comic.text.browser.failed" }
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
        .frame(maxHeight: result == nil ? 100 : 260)
        .onAppear {
            if source.isEmpty { source = languages.source(locale: locale.identifier) }
        }
        .onChange(of: source) { _, value in
            clearTranslation()
            target = languages.target(source: value, locale: locale.identifier)
            result = nil
        }
        .onChange(of: area) { _, _ in clearTranslation(); result = nil }
        .onChange(of: target) { _, _ in clearTranslation() }
        .task(id: job) {
            guard job == .read else { return }
            do {
                let value = try await Self.recognize(image, region: area, language: source)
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
        _ image: UIImage, region: ErmaoShared.ComicPageRegion?, language: String
    ) async throws -> String {
        guard var pixels = image.cgImage else { throw CocoaError(.fileReadCorruptFile) }
        if let region {
            let rect = CGRect(x: region.left * Double(pixels.width), y: region.top * Double(pixels.height),
                              width: (region.right - region.left) * Double(pixels.width),
                              height: (region.bottom - region.top) * Double(pixels.height)).integral
            guard let crop = pixels.cropping(to: rect) else { throw CocoaError(.fileReadCorruptFile) }
            pixels = crop
        }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        let tags = ["zh-CN": "zh-Hans", "zh-TW": "zh-Hant", "ja": "ja-JP", "en": "en-US", "ko": "ko-KR"]
        request.recognitionLanguages = [tags[language] ?? language]
        try Task.checkCancellation()
        try VNImageRequestHandler(cgImage: pixels, options: [:]).perform([request])
        return (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }
            .joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

@available(iOS 18, *)
private struct LocalComicTranslation: View {
    let text: String
    let source: String
    let target: String
    let completion: (String?) -> Void

    var body: some View {
        Color.clear.frame(height: 0)
            .translationTask(source: Locale.Language(identifier: source), target: Locale.Language(identifier: target)) { session in
                do {
                    let response = try await session.translate(text)
                    if !Task.isCancelled { completion(response.targetText) }
                } catch {
                    if !Task.isCancelled { completion(nil) }
                }
            }
    }
}
