import Combine
import SwiftUI
@preconcurrency import ErmaoShared

/// Native presentation contract. No navigator or SDK object crosses this boundary.
@MainActor
protocol IosReaderControlSession: ObservableObject {
    var comfort: IosReaderComfort? { get }
    var controlMorphology: ErmaoShared.ReaderMorphology { get }
    var changeLayout: (() async throws -> Bool)? { get }
    /// Concrete renderer capabilities; morphology alone is not evidence that
    /// a control is implemented by the native reader.
    var controlCapabilities: ErmaoShared.ReaderCapabilities { get }
    var controlReady: Bool { get }
    /// True only when the native renderer has emitted a location usable for TOC positioning.
    var controlNavigationReady: Bool { get }
    var activeControlPanel: IosReaderPanel? { get set }
    var controlsVisible: Bool { get set }
    var displayTitle: String { get }
    var chapterTitle: String? { get }
    var progress: Double { get }
    var canSeekControlProgress: Bool { get }
    var controlPosition: String { get }
    var preferences: IosReaderPreferences { get }
    var controlContents: [IosReaderTocEntry] { get }
    /// The renderer's current navigation entry, when the format exposes one.
    /// This is read-only so the sheet cannot manufacture selection state.
    var currentNavigationEntryID: String? { get }
    var controlAdjacentChapters: IosReaderAdjacentChapters { get }
    var bookmarkOwner: IosReaderBookmarks? { get }
    var bookmarks: [IosReaderBookmarkRecord] { get }
    var bookmarkSyncPending: Bool { get }
    var currentBookmarkActive: Bool { get }
    var nativeUnavailableControls: Set<ErmaoShared.ReaderControl> { get }
    func applyControlPreferences(_ updated: IosReaderPreferences) async -> Bool
    func goPrevious() async
    func goNext() async
    func seekControlProgress(_ progress: Double) async -> Bool
    func goToTOCEntry(_ entry: IosReaderTocEntry) async -> Bool
    func toggleCurrentBookmark() async
    func removeBookmark(id: String)
    func goToBookmark(id: String) async -> Bool
}

enum IosReaderPanel: String, Identifiable {
    case contents, bookmarks, appearance, settings, search
    var id: String { rawValue }
    var shared: ErmaoShared.ReaderPanel {
        switch self {
        case .contents: .contents
        case .bookmarks: .bookmarks
        case .search: .search
        case .appearance: .appearance
        case .settings: .settings
        }
    }
}

extension IosReaderControlSession {
    var changeLayout: (() async throws -> Bool)? { nil }
    var chapterTitle: String? { nil }
    var controlNavigationReady: Bool { controlReady }
    var currentNavigationEntryID: String? { nil }
    var bookmarkOwner: IosReaderBookmarks? { nil }
    var bookmarks: [IosReaderBookmarkRecord] { bookmarkOwner?.records ?? [] }
    var controlAdjacentChapters: IosReaderAdjacentChapters { IosReaderAdjacentChapters() }
    var bookmarkSyncPending: Bool { bookmarkOwner?.pending ?? false }
    var currentBookmarkActive: Bool { false }
    var canUndoControlBookmark: Bool { bookmarkOwner?.canUndo ?? false }
    func undoControlBookmark() { bookmarkOwner?.undo() }
    func toggleCurrentBookmark() async {}
    func removeBookmark(id: String) { bookmarkOwner?.remove(id: id) }
    func goToBookmark(id: String) async -> Bool { false }

    var controlCapabilities: ErmaoShared.ReaderCapabilities {
        ErmaoShared.PublicKt.readerPlatformCapabilities(
            morphology: controlMorphology,
            volumeKeys: false,
            pdfZoom: controlMorphology == .pdf,
            pdfFit: controlMorphology == .pdf,
            comic: ErmaoShared.ReaderComicCapabilities(
                supportsFlow: false,
                supportsSpread: false,
                supportsDirection: false,
                supportsCoverSingle: false,
                supportsPageGap: false,
                supportsZoom: false,
                supportsFit: false,
                supportsQuality: false,
                supportsAnimation: false,
                supportsPageWidth: false
            ),
            swipeToggle: controlMorphology == .pdf
        )
    }

    var nativeUnavailableControls: Set<ErmaoShared.ReaderControl> { [] }

    func isEnabled(_ control: ErmaoShared.ReaderControl) -> Bool {
        guard let payload = try? preferences.canonicalJSON(),
              let sharedPreferences = try? ReaderPreferencesJson.shared.decode(payload: payload)
        else { return false }
        return ErmaoShared.ReaderSettingsCatalog.shared.resolveReaderControl(
            control: control, morphology: controlMorphology,
            capabilities: controlCapabilities,
            preferences: sharedPreferences, ready: controlReady,
            nativeUnavailable: nativeUnavailableControls
        ) == .available
    }

    func canApplyControlPreferences(_ updated: IosReaderPreferences) -> Bool {
        if updated == preferences.resettingReadingSettings(controlMorphology) { return true }
        return updated.changedControls(from: preferences).allSatisfy(isEnabled)
    }

    func isControlTap(fraction: CGFloat) -> Bool {
        preferences.tapZones == .disabled || (fraction >= 0.3 && fraction < 0.7)
    }

    func controlTapDirection(fraction: CGFloat) -> ErmaoShared.ReaderPageTurnDirection? {
        guard activeControlPanel == nil else { return nil }
        guard !isControlTap(fraction: fraction) else {
            controlsVisible.toggle()
            return nil
        }
        let left = (fraction < 0.3) != (preferences.tapZones == .reversed)
        return preferences.physicalPageTurn(left ? .left : .right, for: controlMorphology)
    }

    func routeControlTap(fraction: CGFloat) {
        guard let direction = controlTapDirection(fraction: fraction) else { return }
        Task { if direction == .previous { await goPrevious() } else { await goNext() } }
    }
}

extension IosReaderPreferences {
    func physicalPageTurn(
        _ side: ErmaoShared.ReaderPhysicalHorizontalSide,
        for morphology: ErmaoShared.ReaderMorphology
    ) -> ErmaoShared.ReaderPageTurnDirection {
        let progression: ErmaoShared.ReaderReadingProgression
        switch morphology {
        case .comic: progression = comicDirection == .rtl ? .righttoleft : .lefttoright
        case .reflowable: progression = readingProgression.shared
        default: progression = .lefttoright
        }
        return ErmaoShared.ReaderNavigationPolicy.shared.physicalHorizontalPageTurn(
            side: side, readingProgression: progression
        )
    }
}

struct IosReaderAdjacentChapters: Equatable, Sendable {
    let previous: IosReaderTocEntry?
    let next: IosReaderTocEntry?

    init(previous: IosReaderTocEntry? = nil, next: IosReaderTocEntry? = nil) {
        self.previous = previous
        self.next = next
    }
}

/// One immutable projection per publication. Group rows retain their original ordinal.
struct IosChapterIndex {
    private let entries: [IosReaderTocEntry]
    private let indices: [String: Int]
    private let targets: [IosReaderTocEntry]
    private let targetIndices: [String: Int]
    let navigation: ErmaoShared.ReaderNavigationIndex

    init(_ entries: [IosReaderTocEntry]) {
        self.entries = entries
        indices = Dictionary(uniqueKeysWithValues: entries.enumerated().map { ($1.id, $0) })
        targets = entries.filter { $0.href?.isEmpty == false }
        targetIndices = Dictionary(uniqueKeysWithValues: targets.enumerated().map { ($1.id, $0) })
        navigation = ErmaoShared.ReaderNavigationIndex(entries: targets.compactMap { entry in
            guard let href = entry.href else { return nil }
            return ErmaoShared.ReaderNavigationEntry(id: entry.id, href: href, depth: Int32(entry.depth))
        })
    }

    func currentID(currentHref: String?, fragments: Set<String> = [], cssSelector: String? = nil) -> String? {
        guard let currentHref else { return nil }
        return navigation.currentId(currentHref: currentHref, fragments: fragments, cssSelector: cssSelector)
    }

    func entry(_ id: String) -> IosReaderTocEntry? { indices[id].map { entries[$0] } }
    func ordinal(_ id: String) -> Int? { indices[id] }

    func adjacent(to id: String?) -> IosReaderAdjacentChapters {
        guard let id, let i = targetIndices[id] else { return IosReaderAdjacentChapters() }
        return IosReaderAdjacentChapters(
            previous: i > 0 ? targets[i - 1] : nil,
            next: i + 1 < targets.count ? targets[i + 1] : nil
        )
    }
}

/// One owned writer coalesces slider changes while retaining the final requested value.
@MainActor
final class IosReaderPreferenceEditor: ObservableObject {
    @Published private(set) var draft: IosReaderPreferences
    @Published private(set) var applyFailed = false
    func changeLibrary(_ edit: (ErmaoShared.ReaderPreferences) -> ErmaoShared.ReaderPreferences) {
        guard let p = draft.sharedPreferences,
              let updated = try? IosReaderPreferences(canonicalJSON: ReaderPreferencesJson.shared.encode(preferences: edit(p))) else {
            applyFailed = true
            return
        }
        change { $0 = updated }
    }
    private var committed: IosReaderPreferences
    private var pending: IosReaderPreferences?
    private var pendingReplacement: (@MainActor () async -> IosReaderPreferences?)?
    private var writer: Task<Void, Never>?
    private let apply: @MainActor (IosReaderPreferences) async -> Bool

    init(preferences: IosReaderPreferences, apply: @escaping @MainActor (IosReaderPreferences) async -> Bool) {
        draft = preferences
        committed = preferences
        self.apply = apply
    }

    func binding<Value>(_ key: WritableKeyPath<IosReaderPreferences, Value>) -> Binding<Value> {
        Binding(get: { self.draft[keyPath: key] }, set: { value in self.change { $0[keyPath: key] = value } })
    }

    func change(_ mutation: (inout IosReaderPreferences) -> Void) {
        mutation(&draft)
        pending = draft
        writePending()
    }

    private func writePending() {
        guard writer == nil else { return }
        writer = Task { [self] in
            while pendingReplacement != nil || pending != nil {
                if let replace = pendingReplacement {
                    pendingReplacement = nil
                    if let applied = await replace() {
                        committed = applied
                        if pending == nil { draft = applied }
                        applyFailed = false
                    } else {
                        pending = nil
                        draft = committed
                        applyFailed = true
                    }
                    continue
                }
                guard let requested = pending else { break }
                pending = nil
                if await apply(requested) {
                    committed = requested
                    applyFailed = false
                } else {
                    // Do not replay a later draft based on a failed setting transaction.
                    pending = nil
                    draft = committed
                    applyFailed = true
                }
            }
            writer = nil
        }
    }

    func refresh(_ preferences: IosReaderPreferences) {
        guard writer == nil, preferences != committed else { return }
        draft = preferences
        committed = preferences
    }

    func flush() async { await writer?.value }

    func syncLayout(_ value: IosReaderPreferences) {
        guard writer == nil else { return }
        draft = value
        committed = value
    }

    func changeSetting(_ setting: ReaderSettingDefinition, value: String) {
        do {
            let updated = try draft.changing(setting, value: value)
            change { $0 = updated }
        } catch { applyFailed = true }
    }

    func reset(_ format: ErmaoShared.ReaderMorphology) {
        change { $0 = $0.resettingReadingSettings(format) }
    }

    func replace(using operation: @escaping @MainActor () async -> IosReaderPreferences?) {
        pending = nil
        pendingReplacement = operation
        writePending()
    }
}

extension IosReaderPreferences {
    func changedControls(from previous: Self) -> Set<ErmaoShared.ReaderControl> {
        let changes: [(Bool, ErmaoShared.ReaderControl)] = [
            (theme != previous.theme, .theme),
            (themeMode != previous.themeMode, .systemtheme),
            (progressStyle != previous.progressStyle, .progressstyle),
            (showClock != previous.showClock, .clock),
            (tapZones != previous.tapZones, .tapzones),
            (swipePageTurn != previous.swipePageTurn, .swipe),
            (keyboardPageTurn != previous.keyboardPageTurn, .keyboard),
            (volumeKeyPageTurn != previous.volumeKeyPageTurn, .volumekeys),
            (keepScreenAwake != previous.keepScreenAwake, .keepawake),
            (readingProgression != previous.readingProgression, .readingprogression),
            (writingMode != previous.writingMode, .writingmode),
            (wordSpacing != previous.wordSpacing, .textdesign),
            (hyphens != previous.hyphens, .textdesign),
            (ligatures != previous.ligatures, .textdesign),
            (headingScale != previous.headingScale, .textdesign),
            (ruby != previous.ruby, .textdesign),
            (customMargins != previous.customMargins, .pagemargins),
            (marginTop != previous.marginTop, .pagemargins),
            (marginBottom != previous.marginBottom, .pagemargins),
            (marginLeft != previous.marginLeft, .pagemargins),
            (marginRight != previous.marginRight, .pagemargins),
            (columnGap != previous.columnGap, .pagemargins),
            (optimalLineLength != previous.optimalLineLength, .pagemargins),
            (imageFilter != previous.imageFilter, .theme),
            (personal.fonts != previous.personal.fonts || personal.chineseFont != previous.personal.chineseFont || personal.latinFont != previous.personal.latinFont, .fontfamily),
            (personal.paper != previous.personal.paper || personal.paperImage != previous.personal.paperImage ||
             personal.themes != previous.personal.themes || personal.day != previous.personal.day || personal.night != previous.personal.night, .theme),
            (fontSize != previous.fontSize, .fontsize),
            (lineHeight != previous.lineHeight, .lineheight),
            (pageWidth != previous.pageWidth, .pagewidth),
            (fontFamily != previous.fontFamily, .fontfamily),
            (fontWeight != previous.fontWeight, .fontweight),
            (pageMargin != previous.pageMargin, .pagemargins),
            (spreadMode != previous.spreadMode, .spread),
            (readingMode != previous.readingMode, .readingmode),
            (pageTurnAnimation != previous.pageTurnAnimation, .commandanimation),
            (paragraphIndent != previous.paragraphIndent, .paragraphindent),
            (paragraphSpacing != previous.paragraphSpacing, .paragraphspacing),
            (textAlignment != previous.textAlignment, .textalignment),
            (preservePublisherStyles != previous.preservePublisherStyles, .publisherstyles),
            (smartOptimization != previous.smartOptimization, .smartoptimization),
            (deduplicateIndent != previous.deduplicateIndent, .deduplicateindent),
            (indentUnindented != previous.indentUnindented, .indentunindented),
            (comicDirection != previous.comicDirection, .comicdirection),
            (comicZoom != previous.comicZoom, .comiczoom),
            (comicPageWidth != previous.comicPageWidth || pdfPageWidth != previous.pdfPageWidth, .pagewidth),
            (comicImageFit != previous.comicImageFit, .comicfit),
            (comicImageVariant != previous.comicImageVariant, .comicquality),
            (comicPageTurnAnimation != previous.comicPageTurnAnimation, .commandanimation),
            (comicFlow != previous.comicFlow, .readingmode),
            (comicSpread != previous.comicSpread, .spread),
            (comicPageGap != previous.comicPageGap, .comicpagegap),
            (comicWidePageMode != previous.comicWidePageMode, .comicwidepage),
            (comicVerticalPaging != previous.comicVerticalPaging, .comicverticalpaging),
            (comicStripInset != previous.comicStripInset, .comicstripinset),
            (comicStripGap != previous.comicStripGap, .comicstripgap),
            (comicTapLayout != previous.comicTapLayout, .comictaplayout),
            (comicTurnSeconds != previous.comicTurnSeconds, .comicturnseconds),
            (comicScrollSpeed != previous.comicScrollSpeed, .comicscrollspeed),
            (comicBrightness != previous.comicBrightness, .comicbrightness),
            (comicContrast != previous.comicContrast, .comiccontrast),
            (comicWhiteBalance != previous.comicWhiteBalance, .comicwhitebalance),
            (comicSharpen != previous.comicSharpen, .comicsharpen),
            (comicDescreen != previous.comicDescreen, .comicdescreen),
            (comicSkipRead != previous.comicSkipRead, .comicskipread),
            (comicSkipDuplicates != previous.comicSkipDuplicates, .comicskipduplicates),
            (comicTrimMargins != previous.comicTrimMargins, .comictrimmargins),
            (comicCoverSingle != previous.comicCoverSingle, .comiccoversingle),
            (pdfZoom != previous.pdfZoom, .pdfzoom),
            (pdfFit != previous.pdfFit, .pdffit),
            (pdfFlow != previous.pdfFlow, .pdfflow),
            (pdfTurnSeconds != previous.pdfTurnSeconds, .pdfturnseconds),
            (pdfScrollSpeed != previous.pdfScrollSpeed, .pdfscrollspeed),
            (pdfLockHorizontal != previous.pdfLockHorizontal, .pdflockhorizontal),
            (pdfPaper != previous.pdfPaper, .pdfpaper),
            (pdfPreserveColors != previous.pdfPreserveColors, .pdfpreservecolors),
            (pdfRotation != previous.pdfRotation, .pdfrotation),
            (pdfCropMargins != previous.pdfCropMargins || pdfCropLeft != previous.pdfCropLeft ||
             pdfCropTop != previous.pdfCropTop || pdfCropRight != previous.pdfCropRight ||
             pdfCropBottom != previous.pdfCropBottom, .pdfcrop),
            (letterSpacing != previous.letterSpacing, letterSpacing < 0 ? .negativeletterspacing : .letterspacing),
        ]
        return Set(changes.filter { $0.0 }.map { $0.1 })
    }
}

/// Native editable field names adapt to the shared, validated storage contract.
extension IosReaderPreferences {
    private static let wireFields: [String: String] = [
        "appearance.theme": "theme",
        "appearance.themeMode": "themeMode",
        "comic.widePageMode": "comicWidePageMode",
        "comic.verticalPaging": "comicVerticalPaging",
        "comic.stripInset": "comicStripInset",
        "comic.stripGap": "comicStripGap",
        "comic.tapLayout": "comicTapLayout",
        "comic.turnSeconds": "comicTurnSeconds",
        "comic.scrollSpeed": "comicScrollSpeed",
        "comic.brightness": "comicBrightness",
        "comic.contrast": "comicContrast",
        "comic.whiteBalance": "comicWhiteBalance",
        "comic.sharpen": "comicSharpen",
        "comic.descreen": "comicDescreen",
        "comic.skipRead": "comicSkipRead",
        "comic.skipDuplicates": "comicSkipDuplicates",
        "comic.trimMargins": "comicTrimMargins",
        "comic.coverSingle": "comicCoverSingle",
        "comic.direction": "comicDirection",
        "comic.flow": "comicFlow",
        "comic.imageFit": "comicImageFit",
        "comic.imageVariant": "comicImageVariant",
        "comic.pageGap": "comicPageGap",
        "comic.pageTurnAnimation": "comicPageTurnAnimation",
        "comic.pageWidth": "comicPageWidth",
        "comic.spreadMode": "comicSpread",
        "comic.zoom": "comicZoom",
        "display.progressStyle": "progressStyle",
        "display.showClock": "showClock",
        "epub.flow": "readingMode",
        "epub.readingProgression": "readingProgression",
        "epub.writingMode": "writingMode",
        "epub.fontFamily": "fontFamily",
        "epub.design.wordSpacing": "wordSpacing",
        "epub.design.hyphens": "hyphens",
        "epub.design.ligatures": "ligatures",
        "epub.design.headingScale": "headingScale",
        "epub.design.ruby": "ruby",
        "epub.design.customMargins": "customMargins",
        "epub.design.marginTop": "marginTop",
        "epub.design.marginBottom": "marginBottom",
        "epub.design.marginLeft": "marginLeft",
        "epub.design.marginRight": "marginRight",
        "epub.design.columnGap": "columnGap",
        "epub.design.optimalLineLength": "optimalLineLength",
        "epub.design.imageFilter": "imageFilter",
        "epub.personal": "personal",
        "epub.comfort": "comfort",
        "epub.fontSize": "fontSize",
        "epub.fontWeight": "fontWeight",
        "epub.letterSpacing": "letterSpacing",
        "epub.lineHeight": "lineHeight",
        "epub.optimization.deduplicateIndent": "deduplicateIndent",
        "speech.speed": "speechSpeed",
        "speech.voice": "speechVoice",
        "epub.optimization.enabled": "smartOptimization",
        "epub.optimization.indentUnindented": "indentUnindented",
        "epub.pageMargin": "pageMargin",
        "epub.pageTurnAnimation": "pageTurnAnimation",
        "epub.pageWidth": "pageWidth",
        "epub.spreadMode": "spreadMode",
        "epub.typography.paragraphIndent": "paragraphIndent",
        "epub.typography.paragraphSpacing": "paragraphSpacing",
        "epub.typography.preservePublisherStyles": "preservePublisherStyles",
        "epub.typography.textAlign": "textAlignment",
        "interaction.keepScreenAwake": "keepScreenAwake",
        "interaction.keyboardPageTurn": "keyboardPageTurn",
        "interaction.swipePageTurn": "swipePageTurn",
        "interaction.tapZones": "tapZones",
        "interaction.volumeKeyPageTurn": "volumeKeyPageTurn",
        "pdf.cropMargins": "pdfCropMargins",
        "pdf.cropLeft": "pdfCropLeft",
        "pdf.cropTop": "pdfCropTop",
        "pdf.cropRight": "pdfCropRight",
        "pdf.cropBottom": "pdfCropBottom",
        "pdf.fit": "pdfFit",
        "pdf.flow": "pdfFlow",
        "pdf.turnSeconds": "pdfTurnSeconds",
        "pdf.scrollSpeed": "pdfScrollSpeed",
        "pdf.lockHorizontal": "pdfLockHorizontal",
        "pdf.paper": "pdfPaper",
        "pdf.preserveColors": "pdfPreserveColors",
        "pdf.pageWidth": "pdfPageWidth",
        "pdf.rotation": "pdfRotation",
        "pdf.zoom": "pdfZoom"
    ]

    func canonicalJSON(pdfOverride: [String: Any]? = nil) throws -> String {
        let flat = try JSONSerialization.jsonObject(with: JSONEncoder().encode(self)) as? [String: Any] ?? [:]
        let currentVersion = Int(ErmaoShared.ReaderPreferences.companion.SCHEMA_VERSION)
        var root: [String: Any] = ["schemaVersion": currentVersion]
        for (path, field) in Self.wireFields {
            var value = flat[field]
            if field == "readingMode" { value = readingMode == .paged ? "paginated" : "scrolled" }
            Self.setWireValue(value, parts: path.split(separator: ".").map(String.init), in: &root)
        }
        if let pdfOverride { root["pdf"] = pdfOverride }
        let data = try JSONSerialization.data(withJSONObject: root)
        guard let input = String(data: data, encoding: .utf8),
              let canonical = ReaderPreferencesJson.shared.canonicalizeOrNull(payload: input)
        else { throw CocoaError(.coderInvalidValue) }
        return canonical
    }

    init(canonicalJSON: String) throws {
        let root = try JSONSerialization.jsonObject(with: Data(canonicalJSON.utf8)) as? [String: Any] ?? [:]
        var flat = try JSONSerialization.jsonObject(with: JSONEncoder().encode(Self())) as? [String: Any] ?? [:]
        for (path, field) in Self.wireFields {
            var value: Any? = root
            for part in path.split(separator: ".") { value = (value as? [String: Any])?[String(part)] }
            if field == "readingMode", let flow = value as? String { value = flow == "paginated" ? "paged" : "continuousScroll" }
            if let value { flat[field] = value }
        }
        self = try JSONDecoder().decode(Self.self, from: JSONSerialization.data(withJSONObject: flat))
    }

    private static func setWireValue(_ value: Any?, parts: [String], in root: inout [String: Any]) {
        guard let first = parts.first else { return }
        if parts.count == 1 { root[first] = value; return }
        var nested = root[first] as? [String: Any] ?? [:]
        setWireValue(value, parts: Array(parts.dropFirst()), in: &nested)
        root[first] = nested
    }

    func resettingReadingSettings(_ format: ErmaoShared.ReaderMorphology) -> Self {
        guard let sharedPreferences else { return self }
        let defaults = ReaderStyleLibrary.shared.resetForReader(preferences: sharedPreferences, morphology: format)
        return (try? Self(canonicalJSON: ReaderPreferencesJson.shared.encode(preferences: defaults))) ?? self
    }

    func changing(_ setting: ReaderSettingDefinition, value: String) throws -> Self {
        let preferences = try ReaderPreferencesJson.shared.decode(payload: canonicalJSON())
        let changed = try setting.change(preferences: preferences, value: value)
        var result = try Self(canonicalJSON: ReaderPreferencesJson.shared.encode(preferences: changed))
        if setting.id == "theme" {
            let selected = ReaderStyleLibrary.shared.selectTheme(preferences: changed, id: value)
            result = try Self(canonicalJSON: ReaderPreferencesJson.shared.encode(preferences: selected))
        }
        if setting.id == "fontFamily" { result.personal.chineseFont = "" }
        if setting.id == "pageMargin" { result.customMargins = false }
        return result
    }
}
