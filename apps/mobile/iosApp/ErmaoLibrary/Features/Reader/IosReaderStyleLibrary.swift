import CoreText
import ImageIO
import Foundation
import SwiftUI
import UniformTypeIdentifiers
@preconcurrency import ErmaoShared

struct IosReaderStyleFiles: Sendable {
    let namespace: String
    private var root: URL {
        URL.applicationSupportDirectory.appending(path: "ReaderStyles", directoryHint: .isDirectory)
            .appending(path: namespace, directoryHint: .isDirectory)
    }

    func file(_ id: String) -> URL? {
        guard !id.isEmpty, id.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" }) else { return nil }
        let url = root.appending(path: id, directoryHint: .notDirectory)
        guard url.resolvingSymlinksInPath().deletingLastPathComponent().standardizedFileURL.path ==
                root.resolvingSymlinksInPath().standardizedFileURL.path else { return nil }
        return url
    }

    func clear() {
        if FileManager.default.fileExists(atPath: root.path) { try? FileManager.default.removeItem(at: root) }
    }

    func removeUnused(previous: IosReaderPersonalization, next: IosReaderPersonalization, keeping: (String) -> Bool = { _ in false }) {
        let keep = Set(next.fonts.map(\.id) + next.themes.map(\.backgroundId) + [next.paperImage ?? ""])
        for id in Set(previous.fonts.map(\.id) + previous.themes.map(\.backgroundId) + [previous.paperImage ?? ""]).subtracting(keep) {
            if !keeping(id), let url = file(id) { try? FileManager.default.removeItem(at: url) }
        }
    }

    func readImport(_ url: URL, font: Bool) async throws -> Data {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        let data = try Data(contentsOf: url)
        if font {
            guard let provider = CGDataProvider(data: data as CFData), CGFont(provider) != nil else { throw CocoaError(.fileReadCorruptFile) }
        } else if UIImage(data: data) == nil {
            throw CocoaError(.fileReadCorruptFile)
        }
        try Task.checkCancellation()
        return data
    }

    func background(_ id: String) async -> Data? {
        guard let url = file(id), !Task.isCancelled else { return nil }
        return try? Data(contentsOf: url)
    }

    func store(_ data: Data) async throws -> String {
        try Task.checkCancellation()
        let id = UUID().uuidString
        try storeOriginal(data, id: id)
        return id
    }

    func storeOriginal(_ data: Data, id: String) throws {
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        guard let target = file(id) else { throw CocoaError(.fileWriteInvalidFileName) }
        try data.write(to: target, options: .atomic)
    }

    func fontSources(_ personal: IosReaderPersonalization, declared: Set<String>) async -> [String: String] {
        func read(_ id: String) -> String? {
            guard let url = file(id), !Task.isCancelled else { return nil }
            return try? Data(contentsOf: url).base64EncodedString()
        }
        var fonts: [String: String] = [:]
        for id in Set([personal.latinFont, personal.chineseFont]) where !declared.contains(id) || id == personal.latinFont {
            if personal.fonts.contains(where: { $0.id == id }) { fonts[id] = read(id) }
        }
        return fonts
    }
}

struct IosReaderPagePaper: Equatable {
    let background: Color
    let ink: Color
    let accent: Color
    let texture: String
    let dark: Bool
    let imageID: String
    let image: CGImage?

    init(preferences: IosReaderPreferences, theme: IosReaderTheme, enabled: Bool, photo: (id: String, image: CGImage)?) {
        let personal = preferences.personal
        let custom = preferences.activeCustomTheme(for: theme)
        let follows = (personal.paper ?? "theme") == "theme"
        let pattern = follows ? custom?.texture ?? "none" : personal.paper ?? "none"
        let id = enabled ? (follows ? custom?.backgroundId ?? "" : (pattern == "image" ? personal.paperImage ?? "" : "")) : ""
        background = Color(hex: custom?.background ?? theme.colors.background)
        ink = Color(hex: custom?.color ?? theme.colors.foreground)
        accent = Color(hex: custom?.accentColor ?? theme.colors.accent)
        texture = enabled ? pattern : "none"
        dark = theme == .night || theme == .black
        imageID = id
        image = photo?.id == id ? photo?.image : nil
    }

    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.background == rhs.background && lhs.ink == rhs.ink && lhs.accent == rhs.accent &&
            lhs.texture == rhs.texture && lhs.dark == rhs.dark && lhs.imageID == rhs.imageID && lhs.image === rhs.image
    }

    @MainActor var backdrop: some View {
        ReaderPaperSample(texture: texture, dark: dark, prepared: image)
            .background(background).allowsHitTesting(false).accessibilityHidden(true)
    }
}

private struct ReaderPagePaperKey: EnvironmentKey {
    static var defaultValue: IosReaderPagePaper? { nil }
}

extension EnvironmentValues {
    var readerPagePaper: IosReaderPagePaper? {
        get { self[ReaderPagePaperKey.self] }
        set { self[ReaderPagePaperKey.self] = newValue }
    }
}

private struct ReaderPaperOptions: View {
    let palette: ReaderPalette
    let value: String
    let background: Color
    let foreground: Color
    let dark: Bool
    var themeImage = false
    var hasImage = false
    var chooseImage: (() -> Void)?
    var removeImage: (() -> Void)?
    let select: (String) -> Void
    @State private var open = false
    @State private var importAfterClosing = false

    private func label(_ id: String) -> LocalizedStringKey {
        switch id {
        case "theme": return themeImage ? "reader.style.themeimage" : "reader.style.follow"
        case "image": return "reader.style.image"
        case "none": return "reader.style.plain"
        case "paper": return "reader.style.paper"
        case "linen": return "reader.style.linen"
        default: return LocalizedStringKey("reader.paper." + id)
        }
    }

    private func options(_ ids: [String]) -> some View {
        let count = min(3, ids.count)
        return LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: count), spacing: 8) {
            ForEach(ids, id: \.self) { id in
                let active = id == value
                let shape = RoundedRectangle(cornerRadius: 10)
                Button {
                    select(id)
                    open = false
                } label: {
                    Text(label(id)).font(.subheadline).foregroundStyle(foreground).padding(.horizontal, .space1)
                        .frame(maxWidth: .infinity, minHeight: count < 3 ? 44 : 60)
                        .background { ReaderPaperSample(texture: id, dark: dark) }
                        .background(background).clipShape(shape)
                        .overlay { shape.strokeBorder(active ? palette.accent : foreground.opacity(0.16), lineWidth: active ? 2 : 1) }
                        .overlay(alignment: .topTrailing) {
                            if active {
                                Image(systemName: "checkmark")
                                    .font(.system(size: CGFloat(ReaderSettingMetrics.settingCheckSize), weight: .semibold))
                                    .padding(.spaceHalf).foregroundStyle(foreground).accessibilityHidden(true)
                            }
                        }
                }
                .accessibilityAddTraits(active ? .isSelected : [])
            }
        }
    }

    var body: some View {
        ReaderSettingLink(title: Text("reader.style.paper.background"), symbol: "square.3.layers.3d",
                          palette: palette, value: Text(label(value))) { open = true }
            .sheet(isPresented: $open, onDismiss: {
                if importAfterClosing {
                    importAfterClosing = false
                    chooseImage?()
                }
            }) {
                ScrollView {
                    VStack(alignment: .leading, spacing: .space1Half) {
                        if chooseImage != nil { options(hasImage ? ["theme", "image"] : ["theme"]) }
                        Text("reader.style.texture").font(.footnote).foregroundStyle(palette.secondary)
                        options(["none", "paper", "linen", "grid", "lines", "dots"])
                        Text("reader.style.background").font(.footnote).foregroundStyle(palette.secondary)
                        options(["mist", "dusk", "aurora"])
                        if chooseImage != nil {
                            ReaderActionRow(palette: palette) {
                                Button("reader.style.album", systemImage: "photo") {
                                    importAfterClosing = true
                                    open = false
                                }
                                if let removeImage {
                                    Button(role: .destructive) {
                                        removeImage()
                                        open = false
                                    } label: {
                                        Label("reader.style.removeimage", systemImage: "trash")
                                    }
                                }
                            }
                        }
                    }
                    .buttonStyle(.plain)
                    .padding(.space2)
                }
                .readerActionSheet("reader.style.paper.background",
                                   palette: palette)
                .presentationDetents([.medium, .large])
            }
    }
}

struct IosReaderPaperSettings: View {
    @ObservedObject var editor: IosReaderPreferenceEditor
    let files: IosReaderStyleFiles
    let palette: ReaderPalette
    @State private var importing = false
    @State private var failed = false
    @State private var job: Task<Void, Never>?

    private func setPaper(_ value: String, image: String) {
        editor.changeLibrary { ReaderStyleLibrary.shared.withPaper(preferences: $0, paper: value, image: image) }
    }

    var body: some View {
        let theme = palette.theme
        let personal = editor.draft.personal
        let image = personal.paperImage ?? ""
        let custom = editor.draft.activeCustomTheme(for: theme)
        ReaderPaperOptions(
            palette: palette, value: personal.paper ?? "theme", background: Color(hex: custom?.background ?? theme.colors.background),
            foreground: Color(hex: custom?.color ?? theme.colors.foreground), dark: theme == .night || theme == .black,
            themeImage: !(custom?.backgroundId ?? "").isEmpty, hasImage: !image.isEmpty,
            chooseImage: { importing = true },
            removeImage: image.isEmpty ? nil : {
                setPaper(personal.paper == "image" ? "theme" : personal.paper ?? "theme", image: "")
            },
            select: { setPaper($0, image: image) }
        )
        .fileImporter(isPresented: $importing, allowedContentTypes: [.image]) { result in
            guard case let .success(url) = result else { return }
            job?.cancel()
            job = Task { @MainActor in
                do {
                    let data = try await files.readImport(url, font: false)
                    let id = try await files.store(data)
                    try Task.checkCancellation()
                    setPaper("image", image: id)
                    failed = false
                } catch is CancellationError { return }
                catch { failed = true }
            }
        }
        .onDisappear { job?.cancel() }
        if failed { Text("reader.style.invalid").foregroundStyle(.red) }
    }
}

struct IosReaderThemeStrip: View {
    @ObservedObject var editor: IosReaderPreferenceEditor
    let files: IosReaderStyleFiles?
    let palette: ReaderPalette
    private var theme: IosReaderTheme { palette.theme }
    @State private var draft: IosReaderPersonalization.Theme?
    @State private var deleting: String?

    private func preset(_ base: IosReaderTheme) -> IosReaderPersonalization.Theme {
        let key = "reader.catalog.option.READER_THEME_OPTIONS.\(base.rawValue)"
        return IosReaderPersonalization.Theme(
            id: base.rawValue, name: NSLocalizedString(key, comment: ""), base: base,
            background: base.colors.background, color: base.colors.foreground,
            link: base.colors.accent, texture: "none", backgroundId: ""
        )
    }

    var body: some View {
        let selected = files == nil ? theme.rawValue : editor.draft.activeCustomTheme(for: theme)?.id ?? theme.rawValue
        HStack(spacing: 0) {
            ScrollViewReader { proxy in
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 0) {
                        ForEach(IosReaderTheme.allCases) { base in
                            swatch(preset(base), selected: selected, custom: false)
                        }
                        if files != nil {
                            ForEach(editor.draft.personal.themes) { item in
                                swatch(item, selected: selected, custom: true)
                            }
                        }
                    }
                }
                .frame(maxWidth: .iosMinimumTouchTarget * CGFloat(IosReaderTheme.allCases.count))
                .onChange(of: selected, initial: true) { _, id in proxy.scrollTo(id, anchor: .center) }
            }
            if files != nil {
                Button {
                    var item = preset(theme)
                    item.id = UUID().uuidString
                    item.name = ""
                    draft = item
                } label: {
                    Image(systemName: "plus")
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget).contentShape(Rectangle())
                }
                .accessibilityLabel(Text("reader.style.newtheme"))
                .accessibilityIdentifier("reader.setting.theme.add")
            }
        }
        .buttonStyle(.plain)
        .sheet(item: $draft) { item in
            if let files { IosReaderStyleEditor(editor: editor, files: files, palette: palette, initial: item) }
        }
        .sheet(isPresented: Binding(
            get: { deleting != nil }, set: { if !$0 { deleting = nil } }
        )) {
            ReaderConfirmation(title: "reader.style.delete", message: Text("reader.style.remove"),
                               palette: palette, cancel: { deleting = nil }) {
                guard let id = deleting else { return }
                deleting = nil
                editor.changeLibrary { ReaderStyleLibrary.shared.deleteTheme(preferences: $0, id: id) }
            }
        }
    }

    private func swatch(_ item: IosReaderPersonalization.Theme, selected: String, custom: Bool) -> some View {
        Button {
            editor.changeLibrary { ReaderStyleLibrary.shared.selectTheme(preferences: $0, id: item.id) }
        } label: {
            Circle().fill(Color(hex: item.background))
                .frame(width: CGFloat(ReaderSettingMetrics.themeSwatchSize),
                       height: CGFloat(ReaderSettingMetrics.themeSwatchSize))
                .overlay(Circle().stroke(item.id == selected ? palette.accent : palette.divider, lineWidth: 1))
                .overlay {
                    if item.id == selected {
                        Image(systemName: "checkmark")
                            .font(.system(size: CGFloat(ReaderSettingMetrics.settingCheckSize), weight: .semibold))
                            .foregroundStyle(Color(hex: item.color))
                    } else if custom {
                        Text(verbatim: String(item.name.prefix(1))).font(.caption)
                            .foregroundStyle(Color(hex: item.color))
                    }
                }
                .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                .contentShape(Rectangle())
        }
        .id(item.id)
        .accessibilityLabel(Text(verbatim: item.name))
        .accessibilityIdentifier("reader.setting.theme." + item.id)
        .accessibilityAddTraits(item.id == selected ? .isSelected : [])
        .contextMenu {
            if custom { Button("reader.style.edit") { draft = item } }
            if files != nil {
                Button("reader.style.duplicate") {
                    var copy = item
                    copy.id = UUID().uuidString
                    copy.name += " " + String(localized: "reader.style.copy")
                    draft = copy
                }
            }
            if custom { Button("reader.style.delete", role: .destructive) { deleting = item.id } }
        }
    }
}

struct IosReaderStyleEditor: View {
    @ObservedObject var editor: IosReaderPreferenceEditor
    let files: IosReaderStyleFiles
    @Environment(\.dismiss) private var dismiss
    private let fonts: Bool
    let palette: ReaderPalette

    init(editor: IosReaderPreferenceEditor, files: IosReaderStyleFiles, palette: ReaderPalette, initial: IosReaderPersonalization.Theme? = nil) {
        self.editor = editor
        self.files = files
        self.palette = palette
        self.fonts = initial == nil
        _draft = State(initialValue: initial)
    }
    @State private var importing = false
    @State private var restoring: String?
    @State private var latinFonts = false
    @State private var importLatin = false
    @State private var renaming: IosReaderPersonalization.Font?
    @State private var draft: IosReaderPersonalization.Theme?
    @State private var deleting: String?
    @State private var paper: Data?
    @State private var savedPaper: Data?
    @State private var saving = false
    @State private var failed = false
    @State private var importJob: Task<Void, Never>?
    private var personal: IosReaderPersonalization { editor.draft.personal }
    private var library: ReaderStyleLibrary { .shared }

    var body: some View {
        Group {
            if fonts {
                ReaderSettingList(palette: palette) {
                    if failed { Text("reader.style.invalid").foregroundStyle(.red) }
                    fontRows
                }
            } else {
                Form {
                    if failed { Text("reader.style.invalid").foregroundStyle(.red) }
                    themeRows
                }
            }
        }
        .disabled(saving)
        .scrollContentBackground(.hidden)
        .readerActionSheet(LocalizedStringKey(fonts ? "reader.catalog.fontFamily" : "reader.catalog.theme"),
                           palette: palette, onClose: { if !saving { dismiss() } })
        .interactiveDismissDisabled(saving)
        .fileImporter(isPresented: $importing, allowedContentTypes: fonts ? [.font, .data] : [.image]) { result in
            guard case let .success(url) = result else { failed = true; return }
            importJob?.cancel()
            importJob = Task { @MainActor in
                do {
                    let data = try await files.readImport(url, font: fonts)
                    try Task.checkCancellation()
                    failed = false
                    if fonts {
                        let id = try await files.store(data)
                        let old = personal.fonts.first { $0.id == restoring }
                        let name = old?.name ?? url.deletingPathExtension().lastPathComponent
                        let chinese = personal.chineseFont
                        let latin = personal.latinFont
                        editor.changeLibrary { p in
                            var next = library.saveFont(preferences: p, font: ReaderLocalFont(id: id, name: name.isEmpty ? url.lastPathComponent : name))
                            if let old { next = library.deleteFont(preferences: next, id: old.id) }
                            if old == nil { next = library.selectFont(preferences: next, id: id, latin: importLatin) }
                            else if chinese == old?.id { next = library.selectFont(preferences: next, id: id, latin: false) }
                            if latin == old?.id { next = library.selectFont(preferences: next, id: id, latin: true) }
                            return next
                        }
                    } else {
                        guard draft != nil else { return }
                        paper = data
                        draft?.backgroundId = ""
                        draft?.texture = "none"
                    }
                } catch is CancellationError {
                    return
                } catch { failed = true }
            }
        }
        .task(id: draft?.backgroundId) {
            savedPaper = nil
            guard let id = draft?.backgroundId, !id.isEmpty else { return }
            let data = await files.background(id)
            if !Task.isCancelled { savedPaper = data }
        }
        .onDisappear { importJob?.cancel() }
        .sheet(isPresented: Binding(
            get: { deleting != nil }, set: { if !$0 { deleting = nil } }
        )) {
            ReaderConfirmation(title: "reader.style.delete", message: Text("reader.style.remove"),
                               palette: palette, cancel: { deleting = nil }) {
                guard let id = deleting else { return }
                deleting = nil
                editor.changeLibrary { library.deleteFont(preferences: $0, id: id) }
            }
        }
    }

    private var fontSelection: String {
        if latinFonts { return personal.latinFont }
        return personal.chineseFont.isEmpty ? editor.draft.fontFamily.rawValue : personal.chineseFont
    }

    private func fontOption(_ id: String, _ title: Text) -> some View {
        ReaderSettingOptionButton(title: title, symbol: "textformat", palette: palette, selected: id == fontSelection) {
            if !latinFonts, let family = IosReaderFontFamily(rawValue: id) {
                editor.change { value in
                    value.fontFamily = family
                    value.personal.chineseFont = ""
                }
            } else {
                editor.changeLibrary { library.selectFont(preferences: $0, id: id, latin: latinFonts) }
            }
        }
        .accessibilityIdentifier("reader.font." + id)
    }

    @ViewBuilder private var fontRows: some View {
        Section {
            PanelSegments(palette: palette) {
                PanelSegment(selected: !latinFonts, palette: palette, choose: { latinFonts = false }) {
                    Text("reader.style.chinese")
                }
                PanelSegment(selected: latinFonts, palette: palette, choose: { latinFonts = true }) {
                    Text("reader.style.latin")
                }
            }
            if latinFonts {
                fontOption("", Text("reader.style.match"))
                fontOption("serif", Text("reader.style.serif"))
                fontOption("sans-serif", Text("reader.style.sans"))
                fontOption("monospace", Text("reader.style.mono"))
            } else {
                ForEach(IosReaderFontFamily.allCases) { family in
                    fontOption(family.rawValue, Text(LocalizedStringKey("reader.catalog.option.READER_FONT_FAMILY_OPTIONS.\(family.rawValue)")))
                }
            }
        }
        Section {
            ForEach(personal.fonts) { font in
                if renaming?.id == font.id {
                    TextField("reader.style.fontname", text: Binding(get: { renaming?.name ?? "" }, set: { renaming?.name = $0 }))
                    ReaderActionRow(palette: palette) {
                        Button("reader.style.cancel", systemImage: "xmark", role: .cancel) { renaming = nil }
                        Button("reader.style.save", systemImage: "checkmark") {
                            let name = renaming?.name.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                            guard !name.isEmpty else { return }
                            editor.changeLibrary { library.saveFont(preferences: $0, font: ReaderLocalFont(id: font.id, name: name)) }
                            renaming = nil
                        }
                        .buttonStyle(PanelActionStyle(palette: palette, prominent: true))
                        .disabled(renaming?.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty != false)
                    }
                } else {
                    HStack {
                        fontOption(font.id, Text(verbatim: font.name))
                        Menu {
                            Button("reader.style.rename") { renaming = font }
                            Button("reader.style.delete", role: .destructive) { deleting = font.id }
                        } label: {
                            Image(systemName: "ellipsis.circle")
                                .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                                .contentShape(Rectangle())
                        }
                        .accessibilityLabel(Text(verbatim: font.name))
                        .buttonStyle(.borderless)
                    }
                    if files.file(font.id).map({ FileManager.default.fileExists(atPath: $0.path) }) != true {
                        ReaderSettingLink(title: Text("reader.style.missing"), symbol: "arrow.clockwise", palette: palette) {
                            restoring = font.id
                            importing = true
                        }
                    }
                }
            }
            ReaderSettingLink(title: Text("reader.style.importfont"), symbol: "square.and.arrow.down", palette: palette) {
                restoring = nil
                importLatin = latinFonts
                importing = true
            }
        }
    }

    @ViewBuilder private var themeRows: some View {
        if let item = draft {
            let background = Color(hex: item.background)
            let rgb = background.resolve(in: EnvironmentValues())
            let luminance = 0.2126 * rgb.linearRed + 0.7152 * rgb.linearGreen + 0.0722 * rgb.linearBlue
            let outline = luminance > 0.18 ? Color.black : Color.white
            let shape = RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.control))
            Section {
                Text("reader.style.preview")
                    .foregroundStyle(Color(hex: item.color))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.space2)
                    .background {
                        ReaderPaperSample(texture: item.texture, dark: item.base == .night || item.base == .black,
                                          photo: paper ?? savedPaper)
                    }
                    .background(background)
                    .clipShape(shape)
                    .overlay { shape.strokeBorder(outline.opacity(0.6), lineWidth: 2) }
                    .padding(.vertical, .space1)
                    .listRowSeparator(.hidden)
                HStack {
                    Text("reader.toc")
                    Spacer()
                    Text("reader.style.accent").foregroundStyle(Color(hex: item.accentColor))
                    Spacer()
                    Text("reader.style.panel")
                }
                .font(.caption).foregroundStyle(Color(hex: item.labelColor))
                .listRowBackground(Color(hex: item.panelColor))
                TextField("reader.style.themename", text: value(\.name))
                ReaderColorWheel(title: "reader.style.background", hex: value(\.background))
                ReaderColorWheel(title: "reader.style.text", hex: value(\.color))
                ReaderColorWheel(title: "reader.style.link", hex: value(\.link))
                ReaderColorWheel(title: "reader.style.panel", hex: Binding(get: { item.panelColor }, set: { draft?.panel = $0 }))
                ReaderColorWheel(title: "reader.style.panelText", hex: Binding(get: { item.labelColor }, set: { draft?.panelText = $0 }))
                ReaderColorWheel(title: "reader.style.accent", hex: Binding(get: { item.accentColor }, set: { draft?.accent = $0 }))
                let night = item.base == .night || item.base == .black
                PanelSegments(palette: palette) {
                    PanelSegment(selected: !night, palette: palette, choose: { draft?.base = .day }) {
                        Text("reader.style.day")
                    }
                    PanelSegment(selected: night, palette: palette, choose: { draft?.base = .night }) {
                        Text("reader.style.night")
                    }
                }
                ReaderPaperOptions(
                    palette: palette, value: paper != nil || !item.backgroundId.isEmpty ? "image" : item.texture,
                    background: Color(hex: item.background), foreground: Color(hex: item.color),
                    dark: item.base == .night || item.base == .black,
                    select: { texture in
                        paper = nil
                        draft?.texture = texture
                        draft?.backgroundId = ""
                    }
                )
                ReaderActionRow(palette: palette) {
                    Button("reader.style.image", systemImage: "photo") { importing = true }
                    if paper != nil || !item.backgroundId.isEmpty {
                        Button(role: .destructive) {
                            paper = nil
                            draft?.backgroundId = ""
                        } label: {
                            Label("reader.style.removeimage", systemImage: "trash")
                        }
                    }
                }
            }
            Section {
                ReaderActionRow(palette: palette) {
                    Button("reader.style.cancel", systemImage: "xmark", role: .cancel) { dismiss() }
                    Button("reader.style.save", systemImage: "checkmark") { saveTheme(item) }
                        .buttonStyle(PanelActionStyle(palette: palette, prominent: true))
                        .disabled(item.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
    }

    private func value(_ path: WritableKeyPath<IosReaderPersonalization.Theme, String>) -> Binding<String> {
        Binding(get: { draft?[keyPath: path] ?? "" }, set: { draft?[keyPath: path] = $0 })
    }

    private func saveTheme(_ item: IosReaderPersonalization.Theme) {
        let name = item.name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return }
        let base: ErmaoShared.ReaderTheme = switch item.base {
        case .day: .day
        case .night: .night
        case .warm: .warm
        case .black: .black
        case .green: .green
        }
        saving = true
        importJob = Task { @MainActor in
            defer { saving = false }
            do {
                var backgroundID = item.backgroundId
                if let paper { backgroundID = try await files.store(paper) }
                let value = ReaderCustomTheme(
                    id: item.id, name: name, base: base, background: item.background, color: item.color,
                    link: item.link, texture: item.texture, backgroundId: backgroundID,
                    panel: item.panel ?? "", panelText: item.panelText ?? "", accent: item.accent ?? ""
                )
                editor.changeLibrary { library.saveTheme(preferences: $0, theme: value) }
                dismiss()
            } catch is CancellationError {
                return
            } catch { failed = true }
        }
    }
}

struct ReaderPaperSample: View {
    let texture: String
    let dark: Bool
    var photo: Data?
    var prepared: CGImage?
    @State private var softened: CGImage?

    static func thumbnail(_ data: Data) async -> CGImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = props[kCGImagePropertyPixelWidth] as? Int,
              let height = props[kCGImagePropertyPixelHeight] as? Int, min(width, height) > 0 else { return nil }
        let scale = min(1.0, 48.0 / Double(min(width, height)))
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: Int(Double(max(width, height)) * scale)
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }

    var body: some View {
        GeometryReader { geometry in
            if let source = prepared ?? (photo != nil ? softened : nil) {
                Image(decorative: source, scale: 1).resizable().interpolation(.low).scaledToFill()
                    .frame(width: geometry.size.width, height: geometry.size.height).opacity(0.24)
            } else if !["theme", "image", "none"].contains(texture) {
                pattern
            }
        }
        .clipped()
        .task(id: photo) {
            softened = nil
            guard let photo else { return }
            let result = await Self.thumbnail(photo)
            if !Task.isCancelled { softened = result }
        }
    }

    private var pattern: some View {
        Canvas { context, size in
            let ink = dark ? Color.white : Color(hex: "#38260C")
            if ["mist", "dusk", "aurora"].contains(texture) {
                let tint = Color(hex: texture == "mist" ? "#438C86" : texture == "dusk" ? "#E47B55" : "#5767E5")
                let rect = Path(CGRect(origin: .zero, size: size))
                context.fill(rect, with: .linearGradient(
                    Gradient(colors: [tint.opacity(0.23), .clear, tint.opacity(0.24)]), startPoint: .zero,
                    endPoint: CGPoint(x: size.width, y: size.height)))
                if texture == "mist" {
                    for x in [CGFloat(-0.42), 0.36] {
                        context.fill(Path(ellipseIn: CGRect(x: x * size.width, y: size.height * (0.7 - x / 4),
                            width: size.width * 1.2, height: size.height * 0.8)), with: .color(tint.opacity(0.18)))
                    }
                } else {
                    let dusk = texture == "dusk"
                    let glow = Color(hex: dusk ? "#FFB544" : "#1DCFAC")
                    context.fill(rect, with: .radialGradient(Gradient(colors: [glow.opacity(dusk ? 0.49 : 0.44), .clear]),
                        center: CGPoint(x: size.width * (dusk ? 0.78 : 0.18), y: size.height * 0.22),
                        startRadius: 0, endRadius: min(size.width, size.height) * (dusk ? 0.48 : 0.8)))
                }
            } else if ["linen", "grid", "lines"].contains(texture) {
                let spacing: CGFloat = texture == "linen" ? 5 : 24
                for x in stride(from: CGFloat.zero, to: size.width, by: spacing) where texture != "lines" {
                    context.fill(Path(CGRect(x: x, y: 0, width: 1, height: size.height)), with: .color(ink.opacity(0.13)))
                }
                for y in stride(from: CGFloat.zero, to: size.height, by: spacing) {
                    context.fill(Path(CGRect(x: 0, y: y, width: size.width, height: 1)), with: .color(ink.opacity(0.1)))
                }
            } else {
                for gap in (texture == "dots" ? [CGFloat(15)] : [CGFloat(7), 11, 17]) {
                    for x in stride(from: gap / 2, to: size.width, by: gap) {
                        for y in stride(from: gap / 3, to: size.height, by: texture == "dots" ? gap : gap + 2) {
                            context.fill(Path(ellipseIn: CGRect(x: x, y: y, width: 1.7, height: 1.7)), with: .color(ink.opacity(texture == "dots" ? 0.24 : 0.15)))
                        }
                    }
                }
            }
        }
    }
}

private struct ReaderColorWheel: View {
    let title: LocalizedStringKey
    @Binding var hex: String
    @State private var expanded = false
    @State private var hue: CGFloat = 0
    @State private var saturation: CGFloat = 0
    @State private var brightness: CGFloat = 1

    var body: some View {
        DisclosureGroup(isExpanded: $expanded) {
            VStack(spacing: 16) {
                Circle()
                    .fill(AngularGradient(colors: (0...6).map { Color(hue: Double($0) / 6, saturation: 1, brightness: 1) }, center: .center))
                    .overlay(Circle().fill(RadialGradient(colors: [.white, .clear], center: .center, startRadius: 0, endRadius: 100)))
                    .overlay {
                        Circle().stroke(.white, lineWidth: 2).frame(width: 15, height: 15).shadow(radius: 1)
                            .offset(x: cos(hue * 2 * .pi) * saturation * 100, y: sin(hue * 2 * .pi) * saturation * 100)
                    }
                    .frame(width: 200, height: 200)
                    .contentShape(Circle())
                    .gesture(DragGesture(minimumDistance: 0).onChanged { gesture in
                        let x = gesture.location.x - 100
                        let y = gesture.location.y - 100
                        hue = (atan2(y, x) / (2 * .pi) + 1).truncatingRemainder(dividingBy: 1)
                        saturation = min(1, hypot(x, y) / 100)
                        if brightness == 0 { brightness = 1 }
                        update()
                    })
                Slider(value: Binding(get: { Double(brightness) }, set: { brightness = CGFloat($0); update() }), in: 0...1)
                    .accessibilityLabel(Text("reader.style.brightness"))
            }
            .padding(.vertical)
        } label: {
            HStack { Circle().fill(Color(hex: hex)).frame(width: 24, height: 24); Text(title) }
        }
        .onChange(of: expanded) { _, open in
            if open {
                var h: CGFloat = 0, s: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
                UIColor(Color(hex: hex)).getHue(&h, saturation: &s, brightness: &b, alpha: &a)
                hue = h
                saturation = s
                brightness = b
            }
        }
    }

    private func update() {
        let color = UIColor(hue: hue, saturation: saturation, brightness: brightness, alpha: 1)
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        guard color.getRed(&r, green: &g, blue: &b, alpha: &a) else { return }
        hex = String(format: "#%02X%02X%02X", Int((r * 255).rounded()), Int((g * 255).rounded()), Int((b * 255).rounded()))
    }
}
