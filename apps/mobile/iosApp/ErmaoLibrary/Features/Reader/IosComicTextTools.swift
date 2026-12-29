import SwiftUI
import Translation
import Vision
@preconcurrency import ErmaoShared

extension ErmaoShared.ComicPageRegion {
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

struct IosComicTextTools: View {
    let image: UIImage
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
                    if hasText {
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
                            Text("reader.comic.text.result").font(.caption).foregroundStyle(palette.secondary)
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
                guard let pixels = image.cgImage else { throw CocoaError(.fileReadCorruptFile) }
                let value = try await Self.recognize(pixels, rect: area?.pixelRect(in: pixels), language: source)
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
        _ image: CGImage, rect: CGRect?, language: String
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
    let completion: @MainActor (String?) -> Void

    var body: some View {
        Color.clear.frame(height: 0)
            .translationTask(source: Locale.Language(identifier: source), target: Locale.Language(identifier: target)) { @Sendable [text, completion] session in
                do {
                    let response = try await session.translate(text)
                    if !Task.isCancelled { await completion(response.targetText) }
                } catch {
                    if !Task.isCancelled { await completion(nil) }
                }
            }
    }
}
