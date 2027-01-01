import Combine
import CryptoKit
import Foundation
import SwiftUI
@preconcurrency import ErmaoShared
@_spi(ExperimentalTargetElement) @preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import UIKit
import WebKit

enum IosReaderTheme: String, CaseIterable, Codable, Identifiable, Sendable {
    case day, warm, green, night, black
    var id: Self { self }
}

enum IosReaderThemeMode: String, CaseIterable, Codable, Identifiable, Sendable {
    case manual, system
    var id: Self { self }
}

enum IosReaderProgressStyle: String, CaseIterable, Codable, Identifiable, Sendable {
    case auto, percent, position, remaining, hidden
    var id: Self { self }
}

enum IosReaderTapZones: String, CaseIterable, Codable, Identifiable, Sendable {
    case standard, reversed, disabled, horizontal, vertical, left, right, grid
    var id: Self { self }
}

enum IosReaderFontFamily: String, CaseIterable, Codable, Identifiable, Sendable {
    case pingfang, songti, kaiti
    var id: Self { self }

    var readium: FontFamily {
        switch self {
        case .pingfang: FontFamily(rawValue: "Shuku Sans")
        case .songti: FontFamily(rawValue: "Shuku Songti")
        case .kaiti: FontFamily(rawValue: "Shuku Kaiti")
        }
    }
}

enum IosReaderPageMargin: String, CaseIterable, Codable, Identifiable, Sendable {
    case narrow, standard, wide
    var id: Self { self }
}

enum IosReaderSpreadMode: String, CaseIterable, Codable, Identifiable, Sendable {
    case auto, single, double
    var id: Self { self }
}

enum IosReaderReadingMode: String, CaseIterable, Codable, Identifiable, Sendable {
    case paged
    case continuousScroll
    var id: Self { self }
}

enum IosReaderWritingMode: String, CaseIterable, Codable, Identifiable, Sendable {
    case horizontal, vertical
    var id: Self { self }
}

enum IosReaderReadingProgression: String, CaseIterable, Codable, Identifiable, Sendable {
    case ltr, rtl
    var id: Self { self }

    var shared: ErmaoShared.ReaderReadingProgression {
        self == .rtl ? .righttoleft : .lefttoright
    }
}

enum IosReaderTextAlignment: String, CaseIterable, Codable, Identifiable, Sendable {
    case publisher, left, center, right, justify
    var id: Self { self }
}

enum IosComicDirection: String, CaseIterable, Codable, Identifiable, Sendable { case ltr, rtl; var id: Self { self } }
enum IosComicSpread: String, CaseIterable, Codable, Identifiable, Sendable { case single, double; var id: Self { self } }
enum IosComicFlow: String, CaseIterable, Codable, Identifiable, Sendable { case paginated, scrolled; var id: Self { self } }
enum IosPdfFit: String, CaseIterable, Codable, Identifiable, Sendable { case width, page; var id: Self { self } }
enum IosPdfFlow: String, Codable, Sendable { case paged, continuous }
enum IosPdfPaper: String, Codable, Sendable { case auto, original, warm, dark }
enum IosPdfCropMargins: String, CaseIterable, Codable, Identifiable, Sendable { case off, auto, manual; var id: Self { self } }

struct IosReaderPersonalization: Codable, Equatable, Sendable {
    struct Font: Codable, Equatable, Identifiable, Sendable {
        var id: String
        var name: String
    }
    struct Theme: Codable, Equatable, Identifiable, Sendable {
        var id: String
        var name: String
        var base: IosReaderTheme
        var background: String
        var color: String
        var link: String
        var texture: String
        var backgroundId: String
        var panel: String?
        var panelText: String?
        var accent: String?

        var panelColor: String { panel.flatMap { $0.isEmpty ? nil : $0 } ?? base.colors.surface }
        var labelColor: String { panelText.flatMap { $0.isEmpty ? nil : $0 } ?? base.colors.foreground }
        var accentColor: String { accent.flatMap { $0.isEmpty ? nil : $0 } ?? base.colors.accent }
    }
    var paper: String?
    var paperImage: String?
    var chineseFont = ""
    var latinFont = ""
    var fonts: [Font] = []
    var themes: [Theme] = []
    var day = "day"
    var night = "night"
}

struct IosReaderPreferences: Codable, Equatable, Sendable {
    var theme = IosReaderTheme.warm
    var themeMode = IosReaderThemeMode.manual
    var progressStyle = IosReaderProgressStyle.auto
    var showClock = false
    var tapZones = IosReaderTapZones.standard
    var swipePageTurn = true
    var keyboardPageTurn = true
    var volumeKeyPageTurn = false
    var keepScreenAwake = false
    var readingProgression = IosReaderReadingProgression.ltr
    var writingMode = IosReaderWritingMode.horizontal
    var fontSize = 18
    var lineHeight = 1.9
    var pageWidth = 1350
    var fontFamily = IosReaderFontFamily.pingfang
    var fontWeight = 400
    var letterSpacing = 0.0
    var pageMargin = IosReaderPageMargin.standard
    var spreadMode = IosReaderSpreadMode.single
    var pageTurnAnimation = "slide"
    var readingMode = IosReaderReadingMode.paged
    var wordSpacing = 0.0
    var hyphens = false
    var ligatures = true
    var headingScale = 1.2
    var ruby = true
    var customMargins = false
    var marginTop = 16
    var marginBottom = 16
    var marginLeft = 16
    var marginRight = 16
    var columnGap = 0
    var optimalLineLength = 0
    var imageFilter = "original"
    struct Comfort: Codable, Equatable, Sendable {
        var showTitle = false
        var showChapter = false
        var edgeLight = false
        var turnSeconds: Int?
        var scrollSpeed: Int?
        struct Profile: Codable, Equatable, Sendable {
            var preset: String
            var zones: [String]
            var keys: [String: String]
        }
        var profiles: [String: Profile]? = [:]
        var zones: [String] = []
        var keys: [String: String] = [:]
    }
    var comfort = Comfort()
    var personal = IosReaderPersonalization()
    var paragraphIndent = 2.0
    var paragraphSpacing = 0.0
    var textAlignment = IosReaderTextAlignment.publisher
    var preservePublisherStyles = false
    struct SpeechVoice: Codable, Equatable, Hashable, Sendable {
        let id: String
        let language: String
    }
    var speechSpeed = 1.0
    var speechVoice: SpeechVoice?
    var smartOptimization = true
    var deduplicateIndent = true
    var indentUnindented = true
    var comicDirection = IosComicDirection.ltr
    var comicSpread = IosComicSpread.single
    var comicFlow = IosComicFlow.paginated
    var comicWidePageMode = "whole"
    var comicTrimMargins = false
    var comicVerticalPaging = false
    var comicStripInset = 0
    var comicStripGap = 0
    var comicTapLayout = "edges"
    var comicTurnSeconds = 8
    var comicScrollSpeed = 36
    var comicBrightness = 100
    var comicContrast = 100
    var comicWhiteBalance = false
    var comicSharpen = false
    var comicDescreen = false
    var comicSkipRead = false
    var comicSkipDuplicates = false
    var comicCoverSingle = false
    var comicPageGap = 0
    var comicZoom = 1.0
    var comicPageWidth = 1350
    var comicImageFit = "width"
    var comicImageVariant = "original"
    var comicPageTurnAnimation = "slide"
    var pdfZoom = 1.0
    var pdfPageWidth = 1350
    var pdfFit = IosPdfFit.page
    var pdfFlow = IosPdfFlow.paged
    var pdfTurnSeconds = 8
    var pdfScrollSpeed = 36
    var pdfLockHorizontal = false
    var pdfPaper = IosPdfPaper.auto
    var pdfPreserveColors = true
    var pdfRotation = 0
    var pdfCropMargins = IosPdfCropMargins.off
    var pdfCropLeft = 5
    var pdfCropTop = 5
    var pdfCropRight = 5
    var pdfCropBottom = 5

    init() {}

    func readium(
        for colorScheme: UIUserInterfaceStyle,
        appliesTextDirectionPreferences: Bool = true
    ) -> EPUBPreferences {
        let effectiveTheme = appliesTextDirectionPreferences ? textTheme(for: colorScheme) : resolvedTheme(for: colorScheme)
        let custom = appliesTextDirectionPreferences ? activeCustomTheme(for: effectiveTheme) : nil
        let colors = effectiveTheme.colors
        let columnCount: ColumnCount = switch spreadMode {
        case .auto: .auto
        case .single: .one
        case .double: .two
        }
        let pageMargins: Double = switch pageMargin {
        case .narrow: 0.5
        case .standard: 1.0
        case .wide: 1.5
        }
        let textAlign: ReadiumNavigator.TextAlignment? = switch textAlignment {
        case .publisher: nil
        case .left: .start
        case .right: .right
        case .center: .center
        case .justify: .justify
        }
        let readiumTheme: Theme = switch effectiveTheme {
        case .warm: .sepia
        case .night, .black: .dark
        case .day, .green: .light
        }
        return EPUBPreferences(
            backgroundColor: ReadiumNavigator.Color(hex: custom?.background ?? colors.background),
            columnCount: columnCount,
            fontFamily: fontFamily.readium,
            fontSize: Double(fontSize) / 16.0,
            fontWeight: Double(fontWeight) / 400.0,
            hyphens: appliesTextDirectionPreferences ? hyphens : nil,
            imageFilter: appliesTextDirectionPreferences && (effectiveTheme == .night || effectiveTheme == .black)
                ? ImageFilter(rawValue: imageFilter) : nil,
            letterSpacing: max(0, letterSpacing),
            ligatures: appliesTextDirectionPreferences ? ligatures : nil,
            lineHeight: lineHeight,
            pageMargins: appliesTextDirectionPreferences && customMargins ? 0 : pageMargins,
            paragraphIndent: paragraphIndent,
            paragraphSpacing: paragraphSpacing,
            publisherStyles: preservePublisherStyles,
            readingProgression: appliesTextDirectionPreferences ? (readingProgression == .rtl ? .rtl : .ltr) : nil,
            scroll: appliesTextDirectionPreferences && writingMode == .vertical || readingMode == .continuousScroll,
            textAlign: textAlign,
            textColor: ReadiumNavigator.Color(hex: custom?.color ?? colors.foreground),
            theme: readiumTheme,
            typeScale: appliesTextDirectionPreferences && headingScale > 0 ? headingScale : nil,
            verticalText: appliesTextDirectionPreferences ? writingMode == .vertical : nil,
            wordSpacing: appliesTextDirectionPreferences ? wordSpacing : nil
        )
    }

    var sharedPreferences: ErmaoShared.ReaderPreferences? {
        try? ReaderPreferencesJson.shared.decode(payload: canonicalJSON())
    }

    func textTheme(for colorScheme: UIUserInterfaceStyle) -> IosReaderTheme {
        guard themeMode == .system, let p = sharedPreferences else { return theme }
        let selected = ReaderStyleLibrary.shared.theme(preferences: p, systemDark: colorScheme == .dark)
        return IosReaderTheme(rawValue: selected.wireValue) ?? resolvedTheme(for: colorScheme)
    }

    func activeCustomTheme(for theme: IosReaderTheme) -> IosReaderPersonalization.Theme? {
        let id = theme == .night || theme == .black ? personal.night : personal.day
        return personal.themes.first { $0.id == id && $0.base == theme }
    }

    func resolvedTheme(for colorScheme: UIUserInterfaceStyle) -> IosReaderTheme {
        guard themeMode == .system else { return theme }
        return colorScheme == .dark ? .night : .day
    }
}

extension IosReaderTheme {
    var colors: IosReaderThemeColors {
        switch self {
        case .day: IosReaderThemeColors(
            canvas: GeneratedDesignTokens.Reader.Day.canvas,
            surface: GeneratedDesignTokens.Reader.Day.surface,
            foreground: GeneratedDesignTokens.Reader.Day.textPrimary,
            secondary: GeneratedDesignTokens.Reader.Day.textSecondary,
            divider: GeneratedDesignTokens.Reader.Day.divider,
            accent: GeneratedDesignTokens.Reader.Day.accent
        )
        case .warm: IosReaderThemeColors(
            canvas: GeneratedDesignTokens.Reader.Warm.canvas,
            surface: GeneratedDesignTokens.Reader.Warm.surface,
            foreground: GeneratedDesignTokens.Reader.Warm.textPrimary,
            secondary: GeneratedDesignTokens.Reader.Warm.textSecondary,
            divider: GeneratedDesignTokens.Reader.Warm.divider,
            accent: GeneratedDesignTokens.Reader.Warm.accent
        )
        case .green: IosReaderThemeColors(
            canvas: GeneratedDesignTokens.Reader.Green.canvas,
            surface: GeneratedDesignTokens.Reader.Green.surface,
            foreground: GeneratedDesignTokens.Reader.Green.textPrimary,
            secondary: GeneratedDesignTokens.Reader.Green.textSecondary,
            divider: GeneratedDesignTokens.Reader.Green.divider,
            accent: GeneratedDesignTokens.Reader.Green.accent
        )
        case .night: IosReaderThemeColors(
            canvas: GeneratedDesignTokens.Reader.Night.canvas,
            surface: GeneratedDesignTokens.Reader.Night.surface,
            foreground: GeneratedDesignTokens.Reader.Night.textPrimary,
            secondary: GeneratedDesignTokens.Reader.Night.textSecondary,
            divider: GeneratedDesignTokens.Reader.Night.divider,
            accent: GeneratedDesignTokens.Reader.Night.accent
        )
        case .black: IosReaderThemeColors(
            canvas: GeneratedDesignTokens.Reader.Black.canvas,
            surface: GeneratedDesignTokens.Reader.Black.surface,
            foreground: GeneratedDesignTokens.Reader.Black.textPrimary,
            secondary: GeneratedDesignTokens.Reader.Black.textSecondary,
            divider: GeneratedDesignTokens.Reader.Black.divider,
            accent: GeneratedDesignTokens.Reader.Black.accent
        )
        }
    }

    var preferredColorScheme: ColorScheme {
        switch self {
        case .night, .black: .dark
        case .day, .warm, .green: .light
        }
    }
}

struct IosReaderThemeColors {
    let canvas: String
    let surface: String
    let foreground: String
    let secondary: String
    let divider: String
    let accent: String

    var background: String { canvas }
}

final class IosReaderPreferencesStore: @unchecked Sendable {
    private let defaults: UserDefaults
    private let key: String
    var styleFiles: IosReaderStyleFiles { IosReaderStyleFiles(namespace: key) }

    private let pdfKey: String?

    init(serverIdentity: String, userID: String, pdfEdition: String? = nil, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        let account = Self.key(serverIdentity: serverIdentity, userID: userID)
        key = account
        pdfKey = pdfEdition.map { "\(account).pdf.\($0)" }
    }

    /// Device-only focus in the original, unrotated page. Never becomes a v5 location.
    func pdfFocus(page: Int) -> CGPoint? {
        guard let pdfKey, let item = defaults.dictionary(forKey: pdfKey + ".focus"),
              item["page"] as? Int == page, let x = item["x"] as? Double, let y = item["y"] as? Double,
              (0...1).contains(x), (0...1).contains(y) else { return nil }
        return CGPoint(x: x, y: y)
    }

    func savePdfFocus(page: Int, point: CGPoint) {
        guard let pdfKey else { return }
        let item: [String: Any] = ["page": page, "x": Double(point.x), "y": Double(point.y)]
        defaults.set(item, forKey: pdfKey + ".focus")
    }

    private var comic: ErmaoShared.ComicBookPreferences?
    private var bookKey = ""

    func bindComic(bookID: String, resourceID: String, access: ReaderComicAccess?, localDirection: String? = nil) {
        let scope = ErmaoShared.ComicBookPreferences(
            resourceId: resourceID, declaredDirection: access?.readingDirection ?? localDirection,
            hasManifest: access != nil || localDirection != nil
        )
        comic = scope
        bookKey = "\(key).comic.\(bookID)"
        let payload = defaults.string(forKey: bookKey)
        let updated = scope.rememberDeclaration(payload: payload)
        if payload != updated { defaults.set(updated, forKey: bookKey) }
    }

    // Keep the iOS viewing position local. The synchronized locator is still a physical page.
    private var guideKey: String { bookKey + ".guided" }
    private var doubleTapKey: String { key + ".comic.doubleTap" }
    private var legacyGuideKey: String { key + ".comic.guide.doubleTap" }

    var doubleTapAction: ComicDoubleTapAction {
        get {
            ComicDoubleTapAction.companion.fromStored(
                value: defaults.string(forKey: doubleTapKey), legacyGuide: defaults.bool(forKey: legacyGuideKey)
            )
        }
        set {
            if newValue == .off { defaults.removeObject(forKey: doubleTapKey) }
            else { defaults.set(newValue.wireValue, forKey: doubleTapKey) }
            defaults.removeObject(forKey: legacyGuideKey)
        }
    }

    var followsDeviceComicDirection: Bool {
        comic?.followsDeviceDirection(payload: defaults.string(forKey: bookKey)) == true
    }

    func saveDefaultComicDirection(_ direction: IosComicDirection) -> Bool {
        guard followsDeviceComicDirection else { return false }
        var device = loadDefaults()
        device.comicDirection = direction
        guard let canonical = try? device.canonicalJSON() else { return false }
        return saveDefaults(canonical)
    }

    func guidedPanel(resource: String, page: Int) -> (index: Int, point: CGPoint?)? {
        guard !bookKey.isEmpty, let record = defaults.dictionary(forKey: guideKey) else { return nil }
        guard record["resource"] as? String == resource, record["page"] as? Int == page else { return (0, nil) }
        let index = max(0, record["panel"] as? Int ?? 0)
        guard let x = record["x"] as? Double, let y = record["y"] as? Double,
              (0...1).contains(x), (0...1).contains(y) else { return (index, nil) }
        return (index, CGPoint(x: x, y: y))
    }

    func rememberGuide(resource: String, page: Int, panel: Int?, point: CGPoint? = nil) {
        guard !bookKey.isEmpty else { return }
        if let panel {
            // The order can change while another book is open. A normalized point
            // survives both reordering and a change in the delivered image size.
            var record: [String: Any] = ["resource": resource, "page": page, "panel": panel]
            if let point {
                record["x"] = Double(point.x)
                record["y"] = Double(point.y)
            }
            defaults.set(record, forKey: guideKey)
        } else {
            defaults.removeObject(forKey: guideKey)
        }
    }

    func unbindComic() {
        comic = nil
        bookKey = ""
    }

    func startAtLine(_ offset: Double, landscape: Bool) -> IosReaderPreferences? {
        guard let comic else { return nil }
        comic.startAtLine(offset: offset)
        return load(landscape: landscape)
    }

    var singlePages: [Int] {
        comic?.singlePages(payload: defaults.string(forKey: bookKey)).map { Int($0.intValue) } ?? []
    }

    func toggleSingle(_ index: Int) -> Bool {
        guard let comic else { return false }
        let updated = comic.toggleSingle(payload: defaults.string(forKey: bookKey), pageIndex: Int32(index))
        defaults.set(updated, forKey: bookKey)
        return defaults.string(forKey: bookKey) == updated
    }

    func load(landscape: Bool = false, restoringDefaults: Bool = false) -> IosReaderPreferences {
        let device = restoringDefaults ? comicDefaults() : loadDefaults()
        if let pdfKey, !restoringDefaults,
           let stored = defaults.data(forKey: pdfKey),
           let pdf = try? JSONSerialization.jsonObject(with: stored) as? [String: Any],
           let restored = try? device.canonicalJSON(pdfOverride: pdf),
           let value = try? IosReaderPreferences(canonicalJSON: restored) {
            return value
        }
        guard let comic, let saved = try? ReaderPreferencesJson.shared.decode(payload: device.canonicalJSON()) else { return device }
        let current = defaults.string(forKey: bookKey)
        let payload = restoringDefaults ? comic.resetRecord(payload: current) : current
        let value = comic.read(defaults: saved, payload: payload, landscape: landscape)
        return (try? IosReaderPreferences(canonicalJSON: ReaderPreferencesJson.shared.encode(preferences: value))) ?? device
    }

    private func comicDefaults() -> IosReaderPreferences {
        let device = loadDefaults()
        guard let comic, let previous = device.sharedPreferences,
              let updated = device.resettingReadingSettings(.comic).sharedPreferences else { return IosReaderPreferences() }
        let value = comic.devicePreferences(defaults: previous, updated: updated)
        return (try? IosReaderPreferences(canonicalJSON: ReaderPreferencesJson.shared.encode(preferences: value))) ?? device
    }

    private func loadDefaults() -> IosReaderPreferences {
        guard let data = defaults.data(forKey: key),
              let source = String(data: data, encoding: .utf8),
              let canonical = ReaderPreferencesJson.shared.canonicalizeOrNull(payload: source),
              let decoded = try? IosReaderPreferences(canonicalJSON: canonical)
        else { return IosReaderPreferences() }
        // Do not overwrite an invalid record. Canonicalization succeeds before publication.
        let canonicalData = Data(canonical.utf8)
        if data != canonicalData { defaults.set(canonicalData, forKey: key) }
        return decoded
    }

    @discardableResult
    func save(_ preferences: IosReaderPreferences, landscape: Bool = false, restoringDefaults: Bool = false) -> Bool {
        guard var canonical = try? preferences.canonicalJSON() else { return false }
        if restoringDefaults {
            guard let reset = try? comicDefaults().canonicalJSON() else { return false }
            canonical = reset
            if let pdfKey {
                defaults.removeObject(forKey: pdfKey)
                defaults.removeObject(forKey: pdfKey + ".focus")
            }
            if let comic {
                doubleTapAction = .off
                defaults.removeObject(forKey: guideKey)
                let record = comic.resetRecord(payload: defaults.string(forKey: bookKey))
                defaults.set(record, forKey: bookKey)
                guard defaults.string(forKey: bookKey) == record else { return false }
            }
        } else if let pdfKey {
            // Keep local PDF overrides out of the device default used when opening another book.
            guard let root = try? JSONSerialization.jsonObject(with: Data(canonical.utf8)) as? [String: Any],
                  let pdf = root["pdf"] as? [String: Any],
                  let data = try? JSONSerialization.data(withJSONObject: pdf, options: [.sortedKeys]),
                  let raw = try? loadDefaults().canonicalJSON(),
                  let base = try? JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [String: Any],
                  let original = base["pdf"] as? [String: Any],
                  let value = try? preferences.canonicalJSON(pdfOverride: original) else { return false }
            defaults.set(data, forKey: pdfKey)
            guard defaults.data(forKey: pdfKey) == data else { return false }
            if value == raw { return true }
            canonical = value
        } else if let comic {
            guard let device = try? ReaderPreferencesJson.shared.decode(payload: loadDefaults().canonicalJSON()),
                  let updated = try? ReaderPreferencesJson.shared.decode(payload: canonical) else { return false }
            let payload = defaults.string(forKey: bookKey)
            let next = comic.update(defaults: device, payload: payload, landscape: landscape, updated: updated)
            if next != payload {
                defaults.set(next, forKey: bookKey)
                guard defaults.string(forKey: bookKey) == next else { return false }
            }
            canonical = ReaderPreferencesJson.shared.encode(preferences: comic.devicePreferences(defaults: device, updated: updated))
        }
        return saveDefaults(canonical)
    }

    private func saveDefaults(_ canonical: String) -> Bool {
        let data = Data(canonical.utf8)
        defaults.set(data, forKey: key)
        return defaults.data(forKey: key) == data
    }

    func loadLayers() -> String? { defaults.string(forKey: key + ".layers") }

    func saveLayers(_ layers: ReaderPreferenceLayers) -> Bool {
        guard let value = try? IosReaderPreferences(canonicalJSON: ReaderPreferencesJson.shared.encode(preferences: layers.defaults)),
              save(value) else { return false }
        let state = layers.encode()
        defaults.set(state, forKey: key + ".layers")
        guard loadLayers() == state else { return false }
        layers.saved(encoded: state)
        return true
    }

    func reset() -> IosReaderPreferences {
        save(IosReaderPreferences(), restoringDefaults: true)
        return load()
    }

    static func clearNamespace(
        serverIdentity: String,
        userID: String,
        defaults: UserDefaults = .standard
    ) {
        let key = key(serverIdentity: serverIdentity, userID: userID)
        defaults.removeObject(forKey: key)
        defaults.removeObject(forKey: key + ".layers")
        IosReaderStyleFiles(namespace: key).clear()
        for scoped in defaults.dictionaryRepresentation().keys where scoped.hasPrefix("\(key).comic.") || scoped.hasPrefix("\(key).pdf.") {
            defaults.removeObject(forKey: scoped)
        }
    }

    private static func key(serverIdentity: String, userID: String) -> String {
        let digest = SHA256.hash(data: Data("\(serverIdentity)\0\(userID)".utf8))
            .map { String(format: "%02x", $0) }.joined()
        return "reader.preferences.\(digest)"
    }
}

extension IosReaderBookmarkRecord {
    var position: ErmaoShared.ReaderPositionReport? {
        try? ErmaoShared.PublicKt.createReaderPositionReportJson().decode(payload: positionDocument)
    }
    var chapter: String? { position?.presentation.chapter?.title }
    var excerpt: String? {
        guard let raw = position?.locator.canonicalJson, let locator = try? Locator(jsonString: raw) else { return nil }
        return locator.text.highlight
    }

    var date: Date? {
        let format = ISO8601DateFormatter()
        if let value = format.date(from: createdAt) { return value }
        format.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return format.date(from: createdAt)
    }
}

struct IosReaderTocEntry: Identifiable, Equatable, Sendable {
    let id: String
    let navigationKey: String?
    let title: String
    let href: String?
    let depth: Int
    let pdfPageIndex: Int?

    init(
        id: String,
        navigationKey: String? = nil,
        title: String,
        href: String?,
        depth: Int,
        pdfPageIndex: Int? = nil
    ) {
        self.pdfPageIndex = pdfPageIndex
        self.id = id
        self.navigationKey = navigationKey
        self.title = title
        self.href = href
        self.depth = depth
    }
}

func iosReaderTableOfContents(_ links: [ReadiumShared.Link]) throws -> [IosReaderTocEntry] {
    var entries: [IosReaderTocEntry] = []
    var usedKeys: Set<String> = []
    func append(_ links: [ReadiumShared.Link], depth: Int) throws {
        for link in links {
            guard let navigationKey = link.properties["shuku:navigationKey"]?.string,
                  !navigationKey.isEmpty,
                  usedKeys.insert(navigationKey).inserted,
                  let title = link.title,
                  !title.isEmpty
            else {
                throw IosReaderFailure(code: .engineError)
            }
            entries.append(IosReaderTocEntry(
                id: navigationKey,
                navigationKey: navigationKey,
                title: title,
                href: link.href.isEmpty ? nil : link.href,
                depth: depth
            ))
            try append(link.children, depth: depth + 1)
        }
    }
    try append(links, depth: 0)
    return entries
}

enum IosReaderSessionPhase: Equatable, Sendable {
    case opening
    case reading
    case background
    case closing
    case closed
    case failed(IosReaderFailureCode)
}

@MainActor
final class IosReflowableReaderSession: NSObject, ObservableObject {
    @Published private(set) var phase: IosReaderSessionPhase = .opening
    @Published private(set) var navigator: EPUBNavigatorViewController?
    @Published private(set) var comfort: IosReaderComfort?
    @Published private(set) var assetRevision = 0
    @Published private(set) var textTools: IosReaderTextTools?
    private let noteSource: CompletedDownloadFile?
    private let preferencePort: ErmaoShared.ReaderPreferenceSyncPort?
    private let notePort: ErmaoShared.ReaderNoteSyncPort?
    private var initialNoteID: String?
    private var noteLaunch: Task<Void, Never>?
    @Published private(set) var progress = 0.0
    @Published private(set) var chapterTitle: String?
    @Published private(set) var resumePrompt: IosReaderResumePrompt?
    @Published private(set) var resumeActionFailed = false
    @Published private(set) var presentationError: IosReaderFailureCode?
    private(set) var chapterIndex = IosChapterIndex([])
    @Published private(set) var tableOfContents: [IosReaderTocEntry] = []
    @Published private(set) var directories: [IosReaderDirectory: [IosReaderTocEntry]] = [:]
    @Published private(set) var visited: Set<String> = []
    @Published private(set) var visit: ErmaoShared.ReaderVisitState
    @Published private(set) var selectedAnchorID: String?
    @Published var footnote: IosReaderFootnote?
    @Published var volumes: IosReaderVolumes?
    var turningVolume = false
    private var volumeDrag: (point: CGPoint, time: TimeInterval, previous: Bool, next: Bool)?

    func loadVolumes() async {
        guard let volumes, volumes.list == nil else { return }
        await volumes.load()
        objectWillChange.send()
    }
    private let journey: ErmaoShared.ReaderJourney
    private var edition = ""
    private var heldLocator: Locator?
    private var anchorVerification: Task<Void, Never>?
    private var initialAnchor: ErmaoShared.ReaderPositionReport?
    private let bookmarkStore: IosReaderBookmarkStore?
    let bookmarkOwner: IosReaderBookmarks?
    var bookmarks: [IosReaderBookmarkRecord] { bookmarkOwner?.records.filter(supportsBookmark) ?? [] }
    @Published var controlsVisible = false {
        didSet { if controlsVisible { comfort?.pause() } }
    }
    @Published var activeControlPanel: IosReaderPanel? {
        didSet { if activeControlPanel != nil { comfort?.pause() } }
    }
    @Published private(set) var preferences: IosReaderPreferences
    var styleFiles: IosReaderStyleFiles? { preferencesStore?.styleFiles }
    private var openedFile: IosManagedPublication?
    private var declaredFonts: [String: URL] = [:]
    private var documentScript: String?
    private var noteStyles = ""
    private let chapterViews = NSHashTable<WKWebView>.weakObjects()
    private var styleUpdate: Task<Void, Never>?
    private var chapterProbe: Task<Void, Never>?

    let resourceID: String
    let displayTitle: String
    let sourceFormat: ErmaoShared.ReaderSourceFormat

    private let managedStore: IosManagedPublicationStore
    private let progressStore: any ErmaoShared.ReaderPositionSyncingStore
    private let progressCoordination: IosReaderProgressSessionCoordination?
    private let runtime: IosReadiumRuntime
    private let mapper: ReadiumSwiftLocatorMapper
    private let deviceIdentity: IosReaderDeviceIdentity
    private let preferencesStore: IosReaderPreferencesStore?
    private let initialTarget: (any ErmaoShared.ReaderNavigationTarget)?
    private(set) var pendingLaunchTargetPayload: String?
    private let remoteSnapshot: ErmaoShared.ReaderProgressSnapshotV5?
    private let namespaceKey: String
    private let bookID: String
    private let publishProgressUpdate: @MainActor (ErmaoShared.ReaderProgressPresentationUpdate) -> Void
    private let speechSession: TtsSession?
    private var pendingSpeech = false
    private var browsedWhileSpeaking: Locator?
    private var speechNavigation: Task<Void, Never>?
    private(set) var detached = false
    private(set) var speech: IosReaderSpeech?
    var speechChanged: (() -> Void)?
    var speechPreferencesChanged: ((IosReaderPreferences) -> Void)?
    @Published var speechUnavailable = false
    private var publication: Publication?
    private(set) var supportsTextDirectionPreferences = true
    private var openedPublication: IosOpenedReadiumPublication?
    private let progressCapture = IosReaderProgressCapture()
    private var latestLocationChange: Locator?
    private var returningChapter: Locator?
    // A settled ebook viewport can cover several pictures in the same chapter.
    private var restoredImage: Locator?
    var imageBookFactory: ((IosImageBook) -> IosComicReaderSession)?
    var changeLayout: (() async throws -> Bool)?
    private var remoteProgressSnapshot: ErmaoShared.ReaderProgressSnapshotV5?
    private var unreadableResources: [String: Bool] = [:]
    private var didOpen = false
    private let navigationQueue = IosReaderNavigationQueue()
    private var lastHandledTapAt = TimeInterval.zero

    init(
        resourceID: String,
        displayTitle: String,
        sourceFormat: ErmaoShared.ReaderSourceFormat = .epub,
        preferences: IosReaderPreferences = IosReaderPreferences(),
        managedStore: IosManagedPublicationStore,
        progressStore: any ErmaoShared.ReaderPositionSyncingStore,
        progressCoordination: IosReaderProgressSessionCoordination? = nil,
        preferencesStore: IosReaderPreferencesStore? = nil,
        bookmarkStore: IosReaderBookmarkStore? = nil,
        bookmarkSyncPort: ErmaoShared.ReaderBookmarkSyncPort? = nil,
        bookmarkSyncTarget: ErmaoShared.ReaderBookmarkSyncTarget? = nil,
        remoteSnapshot: ErmaoShared.ReaderProgressSnapshotV5? = nil,
        initialTarget: (any ErmaoShared.ReaderNavigationTarget)? = nil,
        speechSession: TtsSession? = nil,
        startSpeech: Bool = false,
        noteSource: CompletedDownloadFile? = nil,
        initialNoteID: String? = nil,
        namespaceKey: String = "local",
        bookID: String = "local",
        publishProgressUpdate: @escaping @MainActor (ErmaoShared.ReaderProgressPresentationUpdate) -> Void = { _ in },
        runtime: IosReadiumRuntime = IosReadiumRuntime(),
        mapper: ReadiumSwiftLocatorMapper = ReadiumSwiftLocatorMapper(),
        deviceIdentity: IosReaderDeviceIdentity = IosReaderDeviceIdentity()
    ) {
        let journey = ErmaoShared.ReaderJourney()
        self.journey = journey
        visit = journey.state
        self.resourceID = resourceID
        self.displayTitle = displayTitle
        self.sourceFormat = sourceFormat
        self.preferences = preferences
        self.managedStore = managedStore
        self.progressStore = progressStore
        self.progressCoordination = progressCoordination
        self.preferencesStore = preferencesStore
        self.bookmarkStore = bookmarkStore
        self.preferencePort = bookmarkSyncPort?.preferences
        self.notePort = bookmarkSyncPort?.notes
        self.noteSource = noteSource
        self.initialNoteID = initialNoteID
        bookmarkOwner = IosReaderBookmarks(store: bookmarkStore, port: bookmarkSyncPort, target: bookmarkSyncTarget)
        self.remoteSnapshot = remoteSnapshot
        self.initialTarget = initialTarget
        pendingLaunchTargetPayload = initialTarget.map { ErmaoShared.PublicKt.encodeReaderLaunchTarget(target: $0) }
        self.speechSession = speechSession
        self.pendingSpeech = startSpeech
        self.namespaceKey = namespaceKey
        self.bookID = bookID
        self.publishProgressUpdate = publishProgressUpdate
        self.runtime = runtime
        self.mapper = mapper
        self.deviceIdentity = deviceIdentity
        super.init()
        bookmarkOwner?.changed = { [weak self] in self?.objectWillChange.send() }
        bookmarkOwner?.storageFailed = { [weak self] in self?.presentationError = .persistenceFailed }
    }

    func imageBookSession() async throws -> IosComicReaderSession? {
        guard let publication, let imageBookFactory,
              let book = try await IosImageBook.inspect(publication, current: restoredImage ?? navigator?.currentLocation)
        else { return nil }
        try openedPublication?.checkForSafetyFailure()
        try Task.checkCancellation()
        guard phase == .reading else { throw CancellationError() }
        speech?.stop()
        await progressCapture.flush(waitForSynchronization: false)
        try Task.checkCancellation()
        guard phase == .reading else { throw CancellationError() }
        phase = .background
        activeControlPanel = nil
        controlsVisible = false
        return imageBookFactory(book)
    }

    private func rememberImage(_ locator: Locator) {
        restoredImage = ErmaoShared.ImageBookChapter.shared.isImage(mediaType: locator.mediaType.string) ? locator : nil
        if restoredImage != nil { journey.stopTrackingMovement() }
    }

    func resumeEbook(at image: Locator?) {
        preferencesStore?.unbindComic()
        progressCoordination?.noticeHandler = { [weak self] snapshot in self?.setRemoteProgress(snapshot) }
        progressCoordination?.bookmarksRefresh = { [weak self] in self?.bookmarkOwner?.refresh() }
        bookmarkOwner?.refresh()
        if let image {
            rememberImage(image)
            returningChapter = IosImageBook.ebookLocator(image)
        }
        phase = .reading
        journey.stopTrackingMovement()
    }

    func open() async {
        if didOpen {
            if let target = returningChapter, let navigator {
                returningChapter = nil
                if await navigator.go(to: target, options: .none) == false { presentationError = .locationRestoreFailed }
            }
            return
        }
        didOpen = true
        phase = .opening
        do {
            let managed = try await managedStore.resolve(resourceID: resourceID, namespace: namespaceKey)
            openedFile = managed
            guard managed.sourceFormat == sourceFormat else { throw IosReaderFailure(code: .corruptFile) }
            let openedPublication = try await runtime.open(managed)
            let publication = openedPublication.publication
            supportsTextDirectionPreferences = publication.metadata.layout != .fixed
            prepareComfort()
            self.openedPublication = openedPublication
            let navigation = try mergedNavigation()
            try openedPublication.checkForSafetyFailure()
            let saved = try? await progressStore.load(resourceId: resourceID)
            let initial: Locator?
            if let initialTarget {
                if let edge = initialTarget as? ErmaoShared.ReaderNavigationTargetVolumeEdge {
                    guard let link = edge.atEnd ? publication.readingOrder.last : publication.readingOrder.first,
                          let base = await publication.locate(link) else { throw IosReaderFailure(code: .locationRestoreFailed) }
                    initial = Locator(href: base.href, mediaType: base.mediaType, title: base.title,
                                      locations: .init(progression: edge.atEnd ? 1 : 0))
                } else if let target = initialTarget as? ErmaoShared.ReaderNavigationTargetChapter {
                    let matches = navigation.filter {
                        $0.navigationKey == target.navigationKey &&
                            $0.href?.isEmpty == false
                    }
                    guard matches.count == 1, let href = matches.first?.href,
                          RelativeURL(string: href) != nil,
                          let locator = await publication.locate(ReadiumShared.Link(href: href))
                    else {
                        try openedPublication.checkForSafetyFailure()
                        throw IosReaderFailure(code: .locationRestoreFailed)
                    }
                    initial = locator
                } else {
                    guard let target = initialTarget as? ErmaoShared.ReaderNavigationTargetReflowable,
                          RelativeURL(string: target.href) != nil
                    else { throw IosReaderFailure(code: .locationRestoreFailed) }
                    guard let locator = await publication.locate(ReadiumShared.Link(href: target.href)) else {
                        try openedPublication.checkForSafetyFailure()
                        throw IosReaderFailure(code: .locationRestoreFailed)
                    }
                    initial = locator
                }
            } else {
                initial = await restore(local: saved, remote: remoteSnapshot, in: publication)
                if supportsTextDirectionPreferences { heldLocator = initial }
            }
            // Readium may have lazily consumed OPF, navigation, or the first reading-order
            // resource while locating the launch position. Recover the typed safety result before
            // an SDK error is flattened into a generic navigation failure.
            try openedPublication.checkForSafetyFailure()
            if supportsTextDirectionPreferences {
                if let file = styleFiles?.file(preferences.personal.chineseFont), FileManager.default.fileExists(atPath: file.path) {
                    declaredFonts = [preferences.personal.chineseFont: file]
                }
                documentScript = await makeDocumentStyle(preferences)
            }
            let native = nativePreferences(preferences)
            let navigator = try makeIosReflowableNavigator(
                publication: publication,
                preferences: native,
                location: initial,
                fonts: declaredFonts
            )
            // Navigator construction can perform the first content read on a background queue.
            try openedPublication.checkForSafetyFailure()
            self.publication = publication
            if supportsTextDirectionPreferences {
                let modified = try? managed.fileURL.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
                edition = [managed.assetID ?? resourceID, String(managed.byteCount),
                           String(modified?.timeIntervalSince1970 ?? 0)].joined(separator: "-")
                visited = bookmarkStore?.visited(edition: edition) ?? []
                directories = IosReaderDirectory.authored(in: publication)
                let identity = noteSource.flatMap { source in source.sourceModifiedAtMillis.map {
                    ReaderMarks.shared.edition(assetId: source.assetID, size: source.byteCount, modifiedMillis: $0)
                } } ?? edition
                textTools = IosReaderTextTools(
                    reader: self, edition: identity, title: noteSource?.bookTitle ?? publication.metadata.title ?? displayTitle,
                    bookID: bookID, author: noteSource?.bookAuthor ?? publication.metadata.authors.map(\.name).joined(separator: ", "),
                    storage: bookmarkStore?.notes ?? IosReaderNoteStorage(serverIdentity: namespaceKey, userID: "local", authorizationVersion: 0),
                    port: notePort
                )
            }
            if let speechSession, supportsTextDirectionPreferences, PublicationSpeechSynthesizer.canSpeak(publication: publication) {
                let speech = IosReaderSpeech(session: speechSession, publication: publication, fileURL: managed.fileURL, preferences: preferences)
                speech.onPlayback = { [weak self] in self?.playbackChanged() }
                speech.onPosition = { [weak self] locator in
                    self?.recordPosition(locator)
                    self?.follow(locator)
                }
                self.speech = speech
            } else if pendingSpeech {
                pendingSpeech = false
                speechUnavailable = true
            }
            installControlNavigator(navigator)
            submittedControlPreferences = native
            progressCoordination?.onConnection = { [weak self] in
                self?.comfort?.publishDevice()
                self?.textTools?.retryIfNeeded()
            }
            progressCoordination?.noticeHandler = { [weak self] snapshot in
                self?.setRemoteProgress(snapshot)
            }
            chapterIndex = IosChapterIndex(navigation)
            tableOfContents = navigation
            try openedPublication.checkForSafetyFailure()
            phase = .reading
            if initialTarget != nil { journey.trackMovement(from: nil) }
            pendingLaunchTargetPayload = nil
            bookmarkOwner?.start()
            progressCoordination?.bookmarksRefresh = { [weak self] in self?.bookmarkOwner?.refresh() }
            textTools?.bind()
            if let initial { reflectLocation(initial) }
            progressCoordination?.beginDeferredSynchronization()
        } catch let failure as IosReaderFailure {
            await failOpening(failure)
        } catch let error as IosPublicationSecurityError {
            await failOpening(IosReaderFailure.security(error))
        } catch {
            await failOpening(IosReaderFailure(code: .engineError, underlyingError: error as NSError))
        }
    }

    func failureDescription(for code: IosReaderFailureCode) -> String { code.localizedDescription }

    private func failOpening(_ failure: IosReaderFailure) async {
        await openedPublication?.close()
        openedPublication = nil
        publication = nil
        phase = .failed(failure.code)
    }

    /// Readium reports lazy resource failures through navigator callbacks. Recover the typed
    /// safety result kept by the publication session before exposing a generic SDK error.
    @discardableResult
    private func consumeSafetyFailure(defaultCode: IosReaderFailureCode) -> Bool {
        do {
            try openedPublication?.checkForSafetyFailure()
            return false
        } catch let error as IosPublicationSecurityError {
            let failure = IosReaderFailure.security(error)
            presentationError = failure.code
            phase = .failed(failure.code)
            speech?.stop()
            return true
        } catch {
            let failure = IosReaderFailure(code: defaultCode, underlyingError: error as NSError)
            presentationError = failure.code
            phase = .failed(failure.code)
            speech?.stop()
            return true
        }
    }

    func goPrevious() async {
        await turnPage(.previous)
    }

    func goNext() async {
        await turnPage(.next)
    }

    func goLeft() async {
        await turnPhysicalPage(.left)
    }

    func goRight() async {
        await turnPhysicalPage(.right)
    }

    private func turnPhysicalPage(_ side: ErmaoShared.ReaderPhysicalHorizontalSide) async {
        await turnPage(preferences.physicalPageTurn(side, for: controlMorphology))
    }

    @discardableResult
    func turnPage(_ direction: ErmaoShared.ReaderPageTurnDirection) async -> Bool {
        await navigationQueue.enqueue { [weak self] in
            guard let self, self.controlReady, let navigator = self.navigator else { return false }
            self.beginUserNavigation()
            if navigator.presentation.scroll {
                let result = await self.advanceScrollViewport(direction, navigator: navigator)
                if result == "moved" { return true }
                if result == "boundary", await self.navigateAdjacentScrollResource(direction, navigator: navigator) { return true }
                self.journey.stopTrackingMovement()
                return false
            }
            let moved: Bool
            switch direction {
            case .previous: moved = await navigator.goBackward(options: self.navigationOptions)
            case .next: moved = await navigator.goForward(options: self.navigationOptions)
            default:
                self.journey.stopTrackingMovement()
                return false
            }
            if moved { return true }
            self.journey.stopTrackingMovement()
            return await self.turnVolume(forward: direction == .next)
        }
    }

    func atVolumeEdge(forward: Bool) -> Bool {
        guard let navigator, let viewport = navigator.viewport,
              let resource = forward ? viewport.resources.last : viewport.resources.first,
              let index = navigator.publication.readingOrder.firstIndexWithHREF(resource.href) else { return false }
        return forward
            ? index == navigator.publication.readingOrder.count - 1 && resource.progression.upperBound >= 1
            : index == 0 && resource.progression.lowerBound <= 0
    }

    private func turnVolume(forward: Bool) async -> Bool {
        guard let volumes, !turningVolume, !visit.consulting, atVolumeEdge(forward: forward) else { return false }
        await loadVolumes()
        guard !Task.isCancelled, phase == .reading, !visit.consulting, atVolumeEdge(forward: forward),
              let volume = forward ? volumes.next : volumes.previous else { return false }
        volumes.choose(volume, target: ErmaoShared.ReaderNavigationTargetVolumeEdge(atEnd: !forward))
        return turningVolume
    }

    private func advanceScrollViewport(
        _ direction: ErmaoShared.ReaderPageTurnDirection,
        navigator: EPUBNavigatorViewController
    ) async -> String {
        let horizontal = preferences.writingMode == .vertical
        let rtl = horizontal && preferences.readingProgression == .rtl
        let logicalDelta = direction == .next ? 1 : -1
        let behavior = navigationOptions == .animated ? "smooth" : "auto"
        let epsilon = ErmaoShared.ReaderNavigationPolicy.shared.SCROLL_BOUNDARY_EPSILON_CSS_PIXELS
        let fraction = ErmaoShared.ReaderNavigationPolicy.shared.SCROLL_VIEWPORT_FRACTION
        let script = """
        (() => {
          const root = document.scrollingElement || document.documentElement;
          if (!root) return 'unavailable';
          \(scrollGeometryJavaScript(horizontal: horizontal, rtl: rtl))
          const current = Math.max(0, Math.min(maximum, horizontal ? normalize(root.scrollLeft) : root.scrollTop));
          const atBoundary = \(logicalDelta) < 0 ? current <= \(epsilon) : maximum - current <= \(epsilon);
          if (atBoundary) return 'boundary';
          const viewport = horizontal ? innerWidth : innerHeight;
          const target = Math.max(0, Math.min(maximum, current + (\(logicalDelta) * viewport * \(fraction))));
          if (horizontal) root.scrollTo({ left: denormalize(target), behavior: '\(behavior)' });
          else root.scrollTo({ top: target, behavior: '\(behavior)' });
          return 'moved';
        })()
        """
        guard case let .success(value) = await navigator.evaluateJavaScript(script),
              let result = value as? String else { return "unavailable" }
        if result == "moved", navigationOptions == .animated {
            await waitForScrollSettle(in: navigator, horizontal: horizontal, rtl: rtl)
        }
        return result
    }

    private func waitForScrollSettle(
        in navigator: EPUBNavigatorViewController,
        horizontal: Bool,
        rtl: Bool
    ) async {
        var previous: Double?
        var stableSamples = 0
        for sampleIndex in 0 ..< 38 {
            do { try await Task.sleep(for: .milliseconds(16)) } catch { return }
            let script = """
            (() => {
              const root = document.scrollingElement || document.documentElement;
              if (!root) return null;
              \(scrollGeometryJavaScript(horizontal: horizontal, rtl: rtl))
              const current = horizontal ? normalize(root.scrollLeft) : root.scrollTop;
              return Math.max(0, Math.min(maximum, current));
            })()
            """
            guard case let .success(value) = await navigator.evaluateJavaScript(script),
                  let current = (value as? NSNumber)?.doubleValue else { return }
            if let previous,
               abs(current - previous) <= ErmaoShared.ReaderNavigationPolicy.shared.SCROLL_BOUNDARY_EPSILON_CSS_PIXELS {
                stableSamples += 1
            } else {
                stableSamples = 0
            }
            if sampleIndex >= 7, stableSamples >= 3 { return }
            previous = current
        }
    }

    private func navigateAdjacentScrollResource(
        _ direction: ErmaoShared.ReaderPageTurnDirection,
        navigator: EPUBNavigatorViewController
    ) async -> Bool {
        let readingOrder = navigator.publication.readingOrder
        guard let href = navigator.currentLocation?.href,
              let currentIndex = readingOrder.firstIndexWithHREF(href) else { return false }
        let targetIndex = currentIndex + (direction == .next ? 1 : -1)
        guard readingOrder.indices.contains(targetIndex) else { return await turnVolume(forward: direction == .next) }
        guard let base = await navigator.publication.locate(readingOrder[targetIndex]) else { return false }
        let progression = ErmaoShared.ReaderNavigationPolicy.shared.adjacentResourceProgression(direction: direction)
        let target = Locator(
            href: base.href,
            mediaType: base.mediaType,
            title: base.title,
            locations: .init(progression: progression)
        )
        // Readium's cross-resource animation can finish after the next queued
        // command and overwrite its locator. The viewport movement itself still
        // follows the animation preference; resource changes must commit atomically.
        guard await navigator.go(to: target, options: .none) else { return false }
        guard await waitForLocation(of: target, in: navigator) else { return false }
        // Readium applies vertical scroll progression itself. Replaying it here undoes the first swipe.
        guard preferences.writingMode == .vertical else { return true }
        return await positionScrollResourceEdge(direction, navigator: navigator)
    }

    private func positionScrollResourceEdge(
        _ direction: ErmaoShared.ReaderPageTurnDirection,
        navigator: EPUBNavigatorViewController
    ) async -> Bool {
        let horizontal = preferences.writingMode == .vertical
        let rtl = horizontal && preferences.readingProgression == .rtl
        let atEnd = direction == .previous
        let epsilon = ErmaoShared.ReaderNavigationPolicy.shared.SCROLL_BOUNDARY_EPSILON_CSS_PIXELS
        let script = """
        (() => {
          const root = document.scrollingElement || document.documentElement;
          if (!root) return false;
          \(scrollGeometryJavaScript(horizontal: horizontal, rtl: rtl))
          const target = \(atEnd) ? maximum : 0;
          if (horizontal) root.scrollTo({ left: denormalize(target), behavior: 'auto' });
          else root.scrollTo({ top: target, behavior: 'auto' });
          const current = horizontal ? normalize(root.scrollLeft) : root.scrollTop;
          return Math.abs(current - target) <= \(epsilon);
        })()
        """
        var stableSamples = 0
        for _ in 0 ..< 38 {
            if case let .success(value) = await navigator.evaluateJavaScript(script),
               value as? Bool == true {
                stableSamples += 1
            } else {
                stableSamples = 0
            }
            if stableSamples >= 3 { return true }
            do { try await Task.sleep(for: .milliseconds(16)) } catch { return false }
        }
        return false
    }

    private func scrollGeometryJavaScript(horizontal: Bool, rtl: Bool) -> String {
        """
        const horizontal = \(horizontal);
        const rtl = \(rtl);
        const maximum = Math.max(0, horizontal ? root.scrollWidth - innerWidth : root.scrollHeight - innerHeight);
        let rtlModel = 'reverse';
        if (rtl) {
          const outer = document.createElement('div');
          const inner = document.createElement('div');
          outer.dir = 'rtl';
          outer.style.cssText = 'position:absolute;left:-10000px;top:-10000px;width:4px;height:1px;overflow:scroll;visibility:hidden';
          inner.style.cssText = 'width:8px;height:1px';
          outer.appendChild(inner);
          document.body.appendChild(outer);
          if (outer.scrollLeft > 0) rtlModel = 'default';
          else { outer.scrollLeft = 1; rtlModel = outer.scrollLeft === 0 ? 'negative' : 'reverse'; }
          outer.remove();
        }
        const normalize = raw => !rtl ? raw : rtlModel === 'negative' ? -raw : rtlModel === 'reverse' ? raw : maximum - raw;
        const denormalize = value => !rtl ? value : rtlModel === 'negative' ? -value : rtlModel === 'reverse' ? value : maximum - value;
        """
    }

    func goToTOCEntry(_ entry: IosReaderTocEntry) async -> Bool {
        await selectEntry(entry)
    }

    func selectEntry(_ entry: IosReaderTocEntry, jump: ErmaoShared.ReaderJump? = nil) async -> Bool {
        guard let href = entry.href else { return false }
        return await navigationQueue.enqueue { [weak self] in
            guard let self else { return false }
            let kind = jump ?? self.chapterIndex.navigation.chapterJump(currentId: self.currentNavigationEntryID, targetId: entry.id)
            return await self.performJump(kind) {
                let moved = await self.executeLinkNavigation(ReadiumShared.Link(href: href, title: entry.title))
                if moved && href.contains("#") && self.chapterIndex.entry(entry.id) != nil {
                    self.selectedAnchorID = entry.id
                    self.chapterTitle = entry.title
                }
                return moved
            }
        }
    }

    private func performJump(_ kind: ErmaoShared.ReaderJump, _ action: @MainActor () async -> Bool) async -> Bool {
        guard supportsTextDirectionPreferences else {
            beginUserNavigation()
            let moved = await action()
            if !moved { journey.stopTrackingMovement() }
            return moved
        }
        guard controlReady, let navigator, let from = heldLocator ?? navigator.currentLocation ?? latestLocationChange,
              let raw = try? mapper.opaqueLocator(from: from).canonicalJson,
              journey.begin(kind: kind, from: raw) else { return false }
        visit = journey.state
        if kind != .direct, speech?.active == true { speech?.stop() }
        beginUserNavigation()
        let moved = await action()
        let returnPosition = journey.finish(accepted: moved)
        visit = journey.state
        if let returnPosition {
            quickActionFeedback.presentQuickAction(
                message: String(localized: "reader.toc.restore"), id: "return",
                title: "reader.toc.restore", systemImage: "arrow.uturn.backward"
            ) { [weak self] in
                Task { @MainActor [weak self] in
                    guard let self, !self.visit.consulting else { return }
                    if !(await self.travel(.direct, returnPosition: returnPosition)) {
                        self.quickActionFeedback.present(message: String(localized: "reader.toc.failed"), kind: .failure)
                    }
                }
            }
        } else if quickActionFeedback.current?.actions.first?.id == "return" {
            quickActionFeedback.clear()
        }
        if moved, !visit.consulting { textTools?.endPreview() }
        if moved, let current = navigator.currentLocation {
            let changed = journey.movedTo(location: mapper.viewport(current))
            if changed {
                restoredImage = nil
                if heldLocator == from { heldLocator = nil }
                else if heldLocator != nil { journey.stopTrackingMovement() }
            }
            let visible = heldLocator ?? current
            latestLocationChange = current
            reflectLocation(visible)
            if changed, journey.writable { recordMovement(visible) }
        }
        return moved
    }

    func previewText(_ target: Locator) async -> Bool {
        await navigationQueue.enqueue { [weak self] in
            guard let self, let navigator = self.navigator,
                  navigator.publication.readingOrder.firstIndexWithHREF(target.href.removingFragment()) != nil else { return false }
            return await self.performJump(.consult) {
                guard await navigator.go(to: target, options: self.navigationOptions) else { return false }
                return navigator.currentLocation?.href.removingFragment().isEquivalentTo(target.href.removingFragment()) == true
            }
        }
    }

    func travel(_ kind: ErmaoShared.ReaderJump, returnPosition: String? = nil) async -> Bool {
        await navigationQueue.enqueue { [weak self] in
            guard let self, let navigator = self.navigator else { return false }
            if kind == .consult {
                return await self.performJump(kind) { true }
            }
            guard let raw = returnPosition ?? self.journey.destination(kind: kind),
                  let target = try? Locator(jsonString: raw) else { return false }
            return await self.performJump(kind) {
                guard navigator.publication.readingOrder.firstIndexWithHREF(target.href.removingFragment()) != nil,
                      await navigator.go(to: target, options: .none),
                      await self.verifyNavigation(to: target, in: navigator) else { return false }
                self.heldLocator = target
                return true
            }
        }
    }

    func continueHere() async -> Bool {
        await navigationQueue.enqueue { [weak self] in
            guard let self, let current = self.navigator?.currentLocation, !(await self.isUnreadablePage(current)),
                  self.journey.commit() else { return false }
            self.visit = self.journey.state
            self.textTools?.endPreview()
            self.journey.trackMovement(from: self.mapper.viewport(current))
            self.heldLocator = nil
            self.latestLocationChange = current
            self.recordPosition(current)
            await self.progressCapture.flush(waitForSynchronization: false)
            return true
        }
    }

    func followFootnote(_ href: String) async -> Bool {
        guard ErmaoShared.PublicKt.readerAllowsAuthoredUserNavigation(value: href) else { return false }
        if let url = URL(string: href), url.scheme != nil {
            return await UIApplication.shared.open(url)
        }
        guard let url = AnyURL(string: href), publication?.readingOrder.firstIndexWithHREF(url.removingFragment()) != nil,
              await selectEntry(IosReaderTocEntry(id: href, title: "", href: href, depth: 0), jump: .consult)
        else { return false }
        footnote = nil
        controlsVisible = false
        return true
    }

    private func executeLinkNavigation(_ link: ReadiumShared.Link) async -> Bool {
        let canonicalHref = link.href
        guard controlReady, RelativeURL(string: canonicalHref) != nil else { return false }
        // Selecting a TOC entry must reach its start or authored fragment,
        // even when the reader already displays the same resource.
        pendingLaunchTargetPayload = ErmaoShared.PublicKt.encodeReaderLaunchTarget(target: ErmaoShared.ReaderNavigationTargetReflowable(href: canonicalHref))
        guard await navigator?.go(to: link, options: navigationOptions) == true else {
            _ = consumeSafetyFailure(defaultCode: .readFailed)
            return false
        }
        for _ in 0 ..< 30 {
            if await navigationHrefMatches(canonicalHref) {
                pendingLaunchTargetPayload = nil
                return true
            }
            try? await Task.sleep(for: .milliseconds(50))
        }
        _ = consumeSafetyFailure(defaultCode: .readFailed)
        return false
    }

    var canSeekControlProgress: Bool {
        guard controlReady, let publication, let viewport = navigator?.viewport else { return false }
        // A complete publication can fit in one screen. Readium then accepts a
        // seek but has no different location to publish, even at a chapter link.
        return viewport.resources.count < publication.readingOrder.count ||
            viewport.resources.contains { $0.progression != (0.0 ... 1.0) }
    }

    func goToProgression(_ progression: Double) async -> Bool {
        await navigationQueue.enqueue { [weak self] in
            guard let self, let publication = self.publication, let navigator = self.navigator else { return false }
            guard (0 ... 1).contains(progression),
                  let locator = await publication.locate(progression: progression) else {
                _ = self.consumeSafetyFailure(defaultCode: .readFailed)
                return false
            }
            if self.consumeSafetyFailure(defaultCode: .readFailed) { return false }
            let previous = navigator.currentLocation
            let alreadyVisible = navigator.viewport?.resources.contains { resource in
                resource.href.isEquivalentTo(locator.href) &&
                    resource.progression.contains(locator.locations.progression ?? 0)
            } == true
            return await self.performJump(.seek) {
                guard await navigator.go(to: locator, options: self.navigationOptions) else {
                    _ = self.consumeSafetyFailure(defaultCode: .readFailed)
                    return false
                }
                return await self.waitForLocation(
                    of: locator, in: navigator, differentFrom: alreadyVisible ? nil : previous
                )
            }
        }
    }

    private func waitForLocation(
        of target: Locator, in navigator: EPUBNavigatorViewController, differentFrom previous: Locator? = nil
    ) async -> Bool {
        for _ in 0 ..< 40 {
            guard self.navigator === navigator, controlReady, !Task.isCancelled else { return false }
            if let current = navigator.currentLocation,
               current.href.isEquivalentTo(target.href), current != previous {
                return true
            }
            do { try await Task.sleep(for: .milliseconds(50)) } catch { return false }
        }
        return false
    }

    private func verifyNavigation(to target: Locator, in navigator: EPUBNavigatorViewController) async -> Bool {
        for _ in 0 ..< 40 {
            guard !Task.isCancelled else { return false }
            if let visible = await navigator.firstVisibleElementLocator(),
               visible.href.isEquivalentTo(target.href) {
                if let fragment = target.locations.fragments.first {
                    if await navigationHrefMatches(target.href.removingFragment().string + "#" + fragment) { return true }
                } else if let progression = target.locations.progression, let range = navigator.viewport?.resources
                    .first(where: { $0.href.isEquivalentTo(target.href) })?.progression {
                    if range.contains(progression) { return true }
                } else if let position = target.locations.position, let range = navigator.viewport?.positions {
                    if range.contains(position) { return true }
                } else { return true }
            }
            do { try await Task.sleep(for: .milliseconds(75)) } catch { return false }
        }
        return false
    }

    private var tapInputToken: InputObservableToken?
    private var controlInputToken: InputObservableToken?
    let quickActionFeedback = OperationFeedbackPresenter()

    private var navigationOptions: NavigatorGoOptions {
        preferences.pageTurnAnimation == "slide" && !UIAccessibility.isReduceMotionEnabled ? .animated : .none
    }

    private var systemAppearance: UIUserInterfaceStyle = .light
    private var submittedControlPreferences: EPUBPreferences?

    private var wideViewport = false

    private func nativePreferences(_ updated: IosReaderPreferences) -> EPUBPreferences {
        var native = updated.readium(
            for: systemAppearance,
            appliesTextDirectionPreferences: supportsTextDirectionPreferences
        )
        if updated.spreadMode == .auto {
            native.columnCount = wideViewport ? .two : .one
        }
        return native
    }

    func refreshViewport(wide: Bool) {
        if let current = latestLocationChange {
            heldLocator = heldLocator ?? current
            journey.stopTrackingMovement()
        }
        guard wide != wideViewport else { return }
        wideViewport = wide
        guard preferences.spreadMode == .auto, let navigator, controlReady else { return }
        submitPreferences(preferences, to: navigator)
    }

    func refreshSystemAppearance(_ style: UIUserInterfaceStyle) {
        systemAppearance = style
        guard preferences.themeMode == .system, let navigator, controlReady else { return }
        submitPreferences(preferences, to: navigator)
    }

    private func prepareComfort() {
        guard supportsTextDirectionPreferences, let initial = preferences.sharedPreferences else { return }
        let owner = IosReaderComfort(
            reader: self, initial: initial, store: preferencesStore, port: preferencePort, clientId: deviceIdentity.stableDeviceId(),
            bookID: bookID == "local" || bookID.isEmpty ? resourceID : bookID
        )
        comfort = owner
        if let effective = owner.effective { preferences = effective }
        owner.publishDevice()
    }

    private func installControlNavigator(_ navigator: EPUBNavigatorViewController) {
        navigator.delegate = self
        // Readium already hit-tests the document on pointer up. Only an image needs
        // a second trip to WebKit to retrieve pixels for the illustration viewer.
        tapInputToken = navigator.addObserver(.activate { [weak self, weak navigator] event in
            guard let self, let navigator, self.navigator === navigator else { return false }
            await self.handleTap(at: event.location, width: navigator.view.bounds.width,
                                 onIllustration: event.targetElement != nil)
            return false
        })
        controlInputToken = navigator.addObserver(.drag(onStart: { [weak self] event in
            guard let self, self.activeControlPanel == nil, self.navigator?.currentSelection == nil else { return false }
            self.comfort?.pause()
            self.beginUserNavigation()
            self.volumeDrag = (event.location, ProcessInfo.processInfo.systemUptime, self.atVolumeEdge(forward: false), self.atVolumeEdge(forward: true))
            return false
        }, onEnd: { [weak self] event in
            guard let self, let drag = self.volumeDrag else { return false }
            self.volumeDrag = nil
            guard let navigator = self.navigator, navigator.currentSelection == nil, self.activeControlPanel == nil else { return false }
            let vertical = navigator.presentation.scroll && self.preferences.writingMode != .vertical
            let dx = event.location.x - drag.point.x
            let dy = event.location.y - drag.point.y
            guard let direction = ErmaoShared.ReaderVolumeSwipe.shared.direction(
                along: Double(vertical ? dy : dx), across: Double(vertical ? dx : dy),
                elapsedMs: (ProcessInfo.processInfo.systemUptime - drag.time) * 1000,
                rtl: !vertical && self.preferences.readingProgression == .rtl
            ) else { return false }
            let forward = direction == .next
            guard forward ? drag.next : drag.previous else { return false }
            Task { [weak self] in _ = await self?.turnVolume(forward: forward) }
            return false
        }, onCancel: { [weak self] _ in
            self?.volumeDrag = nil
            return false
        }))
        self.navigator = navigator
        comfort?.attach(to: navigator)
    }

    func applyControlPreferences(_ updated: IosReaderPreferences) async -> Bool {
        executeControlPreferences(updated)
    }

    private func executeControlPreferences(_ updated: IosReaderPreferences) -> Bool {
        guard navigator != nil, controlReady, canApplyControlPreferences(updated) else { return false }
        if preferencesStore?.save(updated) == false { return false }
        if preferences.personal != updated.personal {
            styleFiles?.removeUnused(previous: preferences.personal, next: updated.personal)
        }
        presentComfort(updated)
        comfort?.publishDevice()
        return true
    }

    func presentComfort(_ updated: IosReaderPreferences, refreshFiles: Bool = false) {
        guard let navigator, preferences != updated || refreshFiles else { return }
        if refreshFiles { assetRevision += 1 }
        if preferences.readingMode != updated.readingMode { comfort?.stop() }
        else if comfort?.auto == .running { comfort?.pause() }
        submitPreferences(updated, to: navigator)
        preferences = updated
        speech?.configure(updated)
        speechPreferencesChanged?(updated)
    }

    func offlineReady() async -> Bool {
        guard let openedFile, let local = try? await managedStore.resolve(resourceID: resourceID, namespace: namespaceKey) else { return false }
        return local == openedFile
    }

    private func makeDocumentStyle(_ updated: IosReaderPreferences) async -> String? {
        guard supportsTextDirectionPreferences, let shared = updated.sharedPreferences else { return nil }
        let declared = Set(declaredFonts.keys)
        let fonts = await styleFiles?.fontSources(updated.personal, declared: declared)
        guard !Task.isCancelled else { return nil }
        return ReaderDocumentPresentation.shared.script(
            preferences: shared, systemDark: systemAppearance == .dark, fontSources: fonts ?? [:],
            declaredFonts: declared
        )
    }

    private func refreshDocumentStyle(_ updated: IosReaderPreferences, in navigator: EPUBNavigatorViewController) {
        guard supportsTextDirectionPreferences else { return }
        styleUpdate?.cancel()
        styleUpdate = Task { [weak self, weak navigator] in
            guard let self, let navigator, let script = await self.makeDocumentStyle(updated),
                  !Task.isCancelled, self.navigator === navigator, self.documentScript != script else { return }
            self.documentScript = script
            for page in self.chapterViews.allObjects {
                self.applyDocumentStyle(script, to: page)
            }
        }
    }

    private func applyDocumentStyle(_ script: String, to page: WKWebView) {
        page.evaluateJavaScript(script) { [weak self, weak page] result, error in
            guard let self, let page, chapterViews.contains(page), page.window != nil,
                  documentScript == script, error != nil || result as? Bool != true else { return }
            presentationError = .engineError
        }
    }

    func setNoteStyles(_ css: String) {
        guard css != noteStyles else { return }
        noteStyles = css
        for page in chapterViews.allObjects { applyNoteStyles(to: page) }
    }

    private func applyNoteStyles(to page: WKWebView) {
        let css = noteStyles
        page.callAsyncJavaScript("""
            let node = document.head.querySelector('style[data-ermao-note-styles]');
            if (!css) {
                node?.remove();
                return;
            }
            if (!node) {
                node = document.createElementNS(document.documentElement.namespaceURI, 'style');
                node.setAttribute('data-ermao-note-styles', '');
                document.head.appendChild(node);
            }
            node.textContent = css;
            """, arguments: ["css": css], in: nil, in: .defaultClient) { [weak self, weak page] result in
            guard case .failure = result, let self, let page, chapterViews.contains(page),
                  page.window != nil, noteStyles == css else { return }
            presentationError = .engineError
        }
    }

    private var automaticScroll: Bool?
    private var readingWhilePaused = false

    func showAutomaticLayout(_ scrolling: Bool?) {
        if scrolling != nil, speech?.state == .paused {
            readingWhilePaused = true
            speechNavigation?.cancel()
            navigator?.apply(decorations: [], in: "reader-speech")
        }
        guard automaticScroll != scrolling, let navigator else { return }
        automaticScroll = scrolling
        submitPreferences(preferences, to: navigator)
    }

    private func submitPreferences(_ manual: IosReaderPreferences, to navigator: EPUBNavigatorViewController) {
        let updated = manual.renderedForAutoRead(.reflowable, scrolling: automaticScroll)
        journey.stopTrackingMovement()
        if supportsTextDirectionPreferences {
            heldLocator = heldLocator ?? navigator.currentLocation ?? latestLocationChange
            refreshDocumentStyle(updated, in: navigator)
        }
        let native = nativePreferences(updated)
        if native != submittedControlPreferences {
            // Readium owns reflow and location retention. A changed first-visible
            // paragraph after pagination is not a failed settings submission.
            navigator.submitPreferences(native)
            if supportsTextDirectionPreferences { navigator.viewIfLoaded?.backgroundColor = .clear }
            submittedControlPreferences = native
        }
    }

    private func currentBookmarkID(_ locator: Locator) -> String? {
        let id = bookmarkID(locator)
        if bookmarks.contains(where: { $0.id == id }) { return id }
        guard textTools != nil else { return nil }
        let href = locator.href.normalized.string
        let value = resolvedTotalProgression(locator) ?? progress
        return bookmarks.first { $0.position?.presentation.isTextBookmarkAt(href: href, progression: value) == true }?.id
    }

    var currentBookmarkActive: Bool {
        guard let locator = heldLocator ?? latestLocationChange else { return false }
        return currentBookmarkID(locator) != nil
    }

    func toggleCurrentBookmark() async {
        guard let locator = heldLocator ?? latestLocationChange,
              !(await isUnreadablePage(locator))
        else { return }
        do {
            let captured = await textTools?.quoted(locator, selected: false)
            let position = try makePosition(from: captured?.0 ?? locator).position
            guard let id = currentBookmarkID(locator) ?? bookmarkID(locator) else { throw IosReaderFailure(code: .persistenceFailed) }
            let label = currentChapter(for: locator)?.title ?? chapterTitle ?? locator.title ?? displayTitle
            bookmarkOwner?.toggle(id: id, position: position, label: String(label.prefix(500)), feedback: quickActionFeedback)
        } catch {
            presentationError = .persistenceFailed
        }
    }

    func removeBookmark(id: String) {
        bookmarkOwner?.remove(id: id, feedback: quickActionFeedback)
    }

    @discardableResult
    func goToBookmark(id: String) async -> Bool {
        guard let position = bookmarkOwner?.bookmark(id: id)?.position,
              let publication, let navigator,
              let original = try? mapper.locator(from: position.locator),
              publication.linkWithHREF(original.href) != nil
        else { return false }
        let exact = IosImageBook.ebookLocator(original)
        if let textTools {
            guard await previewText(exact) else { return false }
            if exact.text.highlight != nil { textTools.focus(exact) }
            textTools.hideControls()
            rememberImage(original)
            return true
        }
        return await navigationQueue.enqueue { [weak self] in
            guard let self else { return false }
            return await self.performJump(.direct) {
                guard await navigator.go(to: exact, options: self.navigationOptions) else { return false }
                guard await self.verifyNavigation(to: exact, in: navigator) else { return false }
                self.rememberImage(original)
                return true
            }
        }
    }

    func dismissPresentationError() {
        presentationError = nil
    }

    func showControls() {
        controlsVisible = true
    }

    func handleTap(at point: CGPoint, width: CGFloat, onIllustration: Bool = false) async {
        guard activeControlPanel == nil, navigator?.currentSelection == nil else { return }
        let now = Date.timeIntervalSinceReferenceDate
        guard now - lastHandledTapAt >= 0.15 else { return }
        lastHandledTapAt = now
        if let comfort, comfort.auto == .running {
            comfort.pause()
            return
        }
        if let comfort, let navigator {
            let x = Double(point.x / max(1, width)), y = Double(point.y / max(1, navigator.view.bounds.height))
            if onIllustration {
                let script = ReaderDocumentPresentation.shared.illustration(x: x, y: y)
                let result = await navigator.evaluateJavaScript(script)
                guard self.navigator === navigator, activeControlPanel == nil, navigator.currentSelection == nil else { return }
                if case let .success(value) = result, let data = value as? String, comfort.showImage(data) { return }
            }
        }
        let x = Double(point.x / max(1, width))
        let y = Double(point.y / max(1, navigator?.view.bounds.height ?? 1))
        await performTap(inputBindings.tap(x: x, y: y))
    }

    func enterBackground() async {
        comfort?.suspend()
        journey.stopTrackingMovement()
        phase = .background
        await progressCapture.flush(waitForSynchronization: false)
        try? await progressStore.retryPendingUpload()
        try? await progressStore.awaitPendingUpload()
    }

    func becomeActive() {
        if phase == .background { phase = .reading }
        comfort?.restoreReadingBrightness()
        comfort?.publishDevice()
        textTools?.synchronize()
        if progressCoordination == nil { bookmarkOwner?.refresh() }
        Task {
            if let progressCoordination {
                await progressCoordination.recoverPendingAndCheckRemote()
            } else {
                try? await progressStore.retryPendingUpload()
                try? await progressStore.awaitPendingUpload()
            }
        }
    }

    func toggleSpeech() {
        pendingSpeech = false
        guard let navigator, let speech else { return }
        comfort?.stop()
        if !speech.active {
            journey.stopTrackingMovement()
            browsedWhileSpeaking = nil
        }
        speech.toggle(in: navigator)
    }

    private func playbackChanged() {
        if speech?.starting == true || speech?.state == .playing {
            comfort?.stop()
            if readingWhilePaused {
                readingWhilePaused = false
                browsedWhileSpeaking = nil
                if let spoken = speech?.spoken { follow(spoken) }
            }
        }
        if speech?.active != true {
            readingWhilePaused = false
            speechNavigation?.cancel()
            speechNavigation = nil
            navigator?.apply(decorations: [], in: "reader-speech")
            if let browsedWhileSpeaking, !detached, speech?.state == .stopped {
                self.browsedWhileSpeaking = nil
                recordPosition(browsedWhileSpeaking)
            }
        }
        speechChanged?()
    }

    private func follow(_ locator: Locator) {
        guard browsedWhileSpeaking == nil, !detached, let navigator else { return }
        navigator.apply(decorations: [
            Decoration(id: "spoken", locator: locator, style: .highlight(tint: .systemYellow))
        ], in: "reader-speech")
        speechNavigation?.cancel()
        speechNavigation = Task { [weak self, weak navigator] in
            guard !Task.isCancelled, let self, let navigator, self.browsedWhileSpeaking == nil else { return }
            _ = await navigator.go(to: locator)
        }
    }

    func reattach(startSpeech: Bool, noteID: String? = nil) {
        detached = false
        if let saved = preferencesStore?.load() { preferences = saved }
        prepareComfort()
        if let navigator {
            comfort?.attach(to: navigator)
            submitPreferences(preferences, to: navigator)
            speech?.configure(preferences)
        }
        browsedWhileSpeaking = nil
        if let spoken = speech?.spoken { follow(spoken) }
        if startSpeech, speech?.state == .paused { speech?.resume() }
        controlsVisible = true
        if let noteID, let textTools {
            noteLaunch?.cancel()
            noteLaunch = Task { [weak textTools] in await textTools?.openNote(noteID) }
        }
    }

    func close() async throws {
        guard phase != .closed, phase != .closing else { return }
        journey.stopTrackingMovement()
        comfort?.close()
        comfort = nil
        quickActionFeedback.clear()
        pendingSpeech = false
        anchorVerification?.cancel()
        anchorVerification = nil
        initialAnchor = nil
        chapterProbe?.cancel()
        chapterProbe = nil
        styleUpdate?.cancel()
        speechNavigation?.cancel()
        speechNavigation = nil
        if speech?.retained == true {
            detached = true
            await progressCapture.flush(waitForSynchronization: false)
            return
        }
        speech?.onPlayback = nil
        speech?.stop()
        phase = .closing
        chapterViews.removeAllObjects()
        documentScript = nil
        noteStyles = ""
        noteLaunch?.cancel()
        textTools?.close()
        textTools = nil
        bookmarkOwner?.close()
        await progressCapture.flush(waitForSynchronization: false)
        try? await progressStore.retryPendingUpload()
        try? await progressStore.awaitPendingUpload()
        progressCoordination?.close()
        navigator?.delegate = nil
        if let tapInputToken { navigator?.removeObserver(tapInputToken) }
        tapInputToken = nil
        if let controlInputToken { navigator?.removeObserver(controlInputToken) }
        controlInputToken = nil
        navigator = nil
        await openedPublication?.close()
        openedPublication = nil
        publication = nil
        phase = .closed
    }

    func flushProgress(waitForSynchronization: Bool = true) async {
        await progressCapture.flush(waitForSynchronization: waitForSynchronization)
    }

    private func mergedNavigation() throws -> [IosReaderTocEntry] {
        let navigationLinks = openedPublication?.canonicalTableOfContents ?? []
        return try iosReaderTableOfContents(navigationLinks)
    }

    private func restore(
        local: ErmaoShared.ReaderPositionLocalState?,
        remote: ErmaoShared.ReaderProgressSnapshotV5?,
        in publication: Publication
    ) async -> Locator? {
        let pending = (try? await progressStore.syncState())?.pending
        let selected: ErmaoShared.ReaderPositionReport?
        if let pending, pending.resourceId == resourceID {
            selected = pending.position
        } else if let remote {
            selected = remote.position
        } else if progressCoordination == nil || progressCoordination?.allowsConfirmedLocalRestore == true {
            // Use local state for local-only sessions or a recoverable query
            // failure; a successful empty server snapshot still starts fresh.
            selected = local?.position
        } else {
            selected = nil
        }
        guard let selected else { return nil }
        do {
            guard let locator = try mapper.locator(from: selected.locator),
                  publication.readingOrder.firstIndexWithHREF(locator.href.removingFragment()) != nil else {
                throw IosReaderFailure(code: .locationRestoreFailed)
            }
            if supportsTextDirectionPreferences,
               !locator.locations.fragments.isEmpty || locator.locations["cssSelector"]?.string != nil {
                initialAnchor = selected
            }
            rememberImage(locator)
            return IosImageBook.ebookLocator(locator)
        } catch {
            if supportsTextDirectionPreferences { failedRestore(selected, target: nil) }
            return nil
        }
    }

    private func failedRestore(_ saved: ErmaoShared.ReaderPositionReport, target: Locator?) {
        heldLocator = nil
        pendingSpeech = false
        let label = [
            saved.presentation.chapter?.title,
            saved.presentation.totalProgression.formatted(.percent.precision(.fractionLength(0))),
            target?.text.highlight,
        ].compactMap { $0 }.joined(separator: " · ")
        journey.restoreFailed(locator: saved.locator.canonicalJson, label: label)
        visit = journey.state
    }

    private func verifyInitialAnchor(_ locator: Locator) -> Bool {
        guard let saved = initialAnchor, let target = heldLocator, let navigator else { return false }
        guard anchorVerification == nil else { return true }
        guard locator.href.removingFragment().isEquivalentTo(target.href.removingFragment()) else { return true }
        guard let script = ReaderDocumentPresentation.shared.locatorProbe(
            fragments: target.locations.fragments, selector: target.locations["cssSelector"]?.string
        ) else {
            initialAnchor = nil
            return false
        }
        anchorVerification = Task { [weak self, weak navigator] in
            guard let navigator else { return }
            let result = await navigator.evaluateJavaScript(script)
            guard !Task.isCancelled, let self, self.navigator === navigator else { return }
            self.anchorVerification = nil
            self.initialAnchor = nil
            guard self.heldLocator == target else { return }
            guard case let .success(value) = result, value as? Bool == true else {
                self.failedRestore(saved, target: target)
                return
            }
            self.locationChanged(navigator.currentLocation ?? locator)
        }
        return true
    }

    private func navigationHrefMatches(_ expected: String) async -> Bool {
        guard let navigator else { return false }
        let locator: Locator?
        if expected.contains("#") {
            locator = await navigator.firstVisibleElementLocator()
        } else {
            locator = navigator.currentLocation
        }
        guard let locator else { return false }
        if ErmaoShared.PublicKt.matchesReaderNavigationHref(
            currentHref: locator.href.normalized.string, expectedHref: expected,
            fragments: Set(locator.locations.fragments), cssSelector: locator.locations["cssSelector"]?.string
        ) { return true }
        guard let url = AnyURL(string: expected), let anchor = url.fragment,
              url.removingFragment().isEquivalentTo(locator.href.removingFragment()),
              let encoded = try? JSONEncoder().encode(anchor.removingPercentEncoding ?? anchor),
              let id = String(data: encoded, encoding: .utf8) else { return false }
        let script = """
        (() => {
            const element = document.getElementById(\(id));
            if (!element) return false;
            const r = element.getBoundingClientRect();
            return r.left < innerWidth && r.right >= 0 && r.top < innerHeight && r.bottom >= 0;
        })()
        """
        guard case let .success(value) = await navigator.evaluateJavaScript(script) else { return false }
        return value as? Bool == true
    }

    private func supportsBookmark(_ value: IosReaderBookmarkRecord) -> Bool {
        guard !value.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              value.id.utf16.count <= 5000, value.date != nil,
              value.label.utf16.count <= 500, let position = value.position,
              let locator = try? mapper.locator(from: position.locator), let publication,
              let index = publication.readingOrder.firstIndexWithHREF(locator.href.removingFragment()) else { return false }
        guard let href = position.presentation.currentHref else { return true }
        guard let presented = AnyURL(string: href) else { return false }
        return publication.readingOrder.firstIndexWithHREF(presented.removingFragment()) == index
    }

    private func bookmarkID(_ locator: Locator) -> String? {
        guard let opaque = try? mapper.opaqueLocator(from: locator) else { return nil }
        let digest = SHA256.hash(data: Data(opaque.canonicalJson.utf8))
            .map { String(format: "%02x", $0) }
            .joined()
        return "reader-v5:\(digest)"
    }

    private func locationChanged(_ locator: Locator) {
        let changed = controlReady && journey.trackingMovement && journey.movedTo(location: mapper.viewport(locator))
        if changed { heldLocator = nil }
        latestLocationChange = locator
        reflectLocation(heldLocator ?? locator)
        if verifyInitialAnchor(locator) { return }
        if controlReady, let id = initialNoteID, let textTools {
            initialNoteID = nil
            noteLaunch = Task { [weak textTools] in await textTools?.openNote(id) }
            return
        }
        updateVisibleChapter(for: locator)
        if pendingSpeech, controlReady, !visit.consulting {
            controlsVisible = true
            toggleSpeech()
        }
        if controlReady && journey.writable && (changed || visited.isEmpty) { markRead(locator) }
        guard changed else { return }
        restoredImage = nil
        recordMovement(locator)
    }

    private func recordMovement(_ locator: Locator) {
        if speech?.active == true {
            browsedWhileSpeaking = locator
            speechNavigation?.cancel()
            if readingWhilePaused { recordPosition(locator) }
        } else {
            recordPosition(locator)
        }
    }

    private func markRead(_ locator: Locator) {
        guard supportsTextDirectionPreferences, journey.writable, let id = currentChapter(for: locator)?.id,
              !visited.contains(id) else { return }
        visited.insert(id)
        bookmarkStore?.saveVisited(visited, edition: edition)
    }

    private func recordPosition(_ locator: Locator) {
        guard restoredImage == nil else { return }
        guard journey.writable, footnote == nil else { return }
        markRead(locator)
        progressCapture.record { [weak self] synchronize in
            guard let self else { return true }
            do {
                try await self.persistLocation(locator, waitForSynchronization: synchronize)
                return true
            } catch {
                self.presentationError = .persistenceFailed
                return false
            }
        }
    }

    private func reflectLocation(_ locator: Locator) {
        progress = resolvedTotalProgression(locator)
            ?? progress
        chapterTitle = currentChapter(for: locator)?.title
    }

    private func resolvedTotalProgression(_ locator: Locator) -> Double? {
        ErmaoShared.PublicKt.resolveReflowableTotalProgressionFromNavigation(
            orderedResourceHrefs: publication?.readingOrder.map(\.href) ?? [],
            resourceHref: locator.href.normalized.string,
            resourceProgression: locator.locations.progression.map(KotlinDouble.init(double:)),
            totalProgression: locator.locations.totalProgression.map(KotlinDouble.init(double:))
        )?.doubleValue
    }

    func beginUserNavigation() {
        guard let current = navigator?.currentLocation ?? latestLocationChange else { return }
        anchorVerification?.cancel()
        anchorVerification = nil
        initialAnchor = nil
        chapterProbe?.cancel()
        selectedAnchorID = nil
        if speech?.active == true { speechNavigation?.cancel() }
        journey.trackMovement(from: mapper.viewport(current))
    }

    func dismissResumePrompt() {
        progressCoordination?.dismissRemoteNotice()
        setRemoteProgress(nil)
    }

    func returnToResumeAlternative() async {
        guard !visit.consulting, !visit.pending, let snapshot = remoteProgressSnapshot,
              let navigator,
              let original = try? mapper.locator(from: snapshot.position.locator)
        else {
            resumeActionFailed = true
            return
        }
        let locator = IosImageBook.ebookLocator(original)
        resumeActionFailed = false
        guard await performJump(.remote, { await navigator.go(to: locator, options: self.navigationOptions) }) else {
            resumeActionFailed = true
            return
        }
        let local = ErmaoShared.ReaderPositionLocalState(
            resourceId: resourceID,
            clientId: deviceIdentity.stableDeviceId(),
            capturedAtEpochMillis: snapshot.capturedAtEpochMillis,
            position: snapshot.position
        )
        rememberImage(original)
        journey.stopTrackingMovement()
        heldLocator = locator
        latestLocationChange = locator
        reflectLocation(locator)
        await progressCapture.discardPending()
        do {
            try await progressCoordination?.acceptRemote(position: local, snapshot: snapshot)
        } catch {
            resumeActionFailed = true
            return
        }
        setRemoteProgress(nil)
    }

    private func setRemoteProgress(_ snapshot: ErmaoShared.ReaderProgressSnapshotV5?) {
        remoteProgressSnapshot = snapshot
        resumeActionFailed = false
        guard let snapshot else {
            resumePrompt = nil
            return
        }
        let presentation = snapshot.position.presentation
        resumePrompt = IosReaderResumePrompt(
            capturedAtEpochMillis: snapshot.capturedAtEpochMillis,
            percent: presentation.displayPercent,
            chapterLabel: presentation.chapter?.title,
            pageNumber: presentation.page.map { Int($0.number) }
        )
    }

    private func persistLocation(_ locator: Locator, waitForSynchronization: Bool) async throws {
        guard !(await isUnreadablePage(locator)) else { return }
        let position = try makePosition(from: locator)
        try await progressStore.save(position: position)
        if waitForSynchronization {
            await progressCoordination?.refreshAfterSave()
        }
        publishProgressUpdate(ErmaoShared.PublicKt.createReaderProgressPresentationUpdate(
            namespaceKey: namespaceKey,
            bookId: bookID,
            resourceId: resourceID,
            position: position.position,
            capturedAtEpochMillis: position.capturedAtEpochMillis
        ))
    }

    private func updateVisibleChapter(for locator: Locator) {
        chapterProbe?.cancel()
        let preferred = selectedAnchorID
        guard supportsTextDirectionPreferences, let navigator,
              let probe = ReaderDocumentPresentation.shared.chapterProbe(
                index: chapterIndex.navigation, href: locator.href.normalized.string, preferredId: preferred
              ) else {
            selectedAnchorID = nil
            return
        }
        chapterProbe = Task { [weak self, weak navigator] in
            guard let navigator, !Task.isCancelled,
                  case let .success(result) = await navigator.evaluateJavaScript(probe.script),
                  let index = result as? NSNumber, !Task.isCancelled, let self,
                  self.navigator === navigator, self.latestLocationChange == locator,
                  self.selectedAnchorID == preferred else { return }
            self.selectedAnchorID = probe.entryId(index: index.int32Value)
            self.chapterTitle = self.currentChapter(for: locator)?.title
            if self.controlReady && (self.journey.trackingMovement || self.visited.isEmpty) { self.markRead(locator) }
        }
    }

    func currentChapter(for locator: Locator) -> IosReaderTocEntry? {
        if let selectedAnchorID, let selected = chapterIndex.entry(selectedAnchorID),
           let href = selected.href, let url = AnyURL(string: href),
           url.removingFragment().isEquivalentTo(locator.href.removingFragment()) { return selected }
        guard let key = chapterIndex.currentID(
            currentHref: locator.href.normalized.string,
            fragments: Set(locator.locations.fragments),
            cssSelector: locator.locations["cssSelector"]?.string
        ) else { return nil }
        return chapterIndex.entry(key)
    }

    private func makePosition(from locator: Locator) throws -> ErmaoShared.ReaderPositionLocalState {
        guard publication != nil else { throw IosReaderFailure(code: .persistenceFailed) }
        let totalProgression = min(1, max(0, resolvedTotalProgression(locator) ?? progress))
        let chapter = currentChapter(for: locator)
        let chapterIndex = chapter.flatMap { self.chapterIndex.ordinal($0.id) }
        let presentation = ErmaoShared.ReaderPositionPresentation(
            displayPercent: totalProgression * 100,
            totalProgression: totalProgression,
            currentHref: locator.href.normalized.string,
            chapter: chapter.map { current in ErmaoShared.ReaderChapterPresentation(
                href: current.href,
                title: current.title,
                index: chapterIndex.map { KotlinInt(int: Int32($0)) },
                navigationKey: current.navigationKey
            ) },
            page: nil,
            playback: nil
        )
        return ErmaoShared.ReaderPositionLocalState(
            resourceId: resourceID,
            clientId: deviceIdentity.stableDeviceId(),
            capturedAtEpochMillis: Int64(Date().timeIntervalSince1970 * 1_000),
            position: ErmaoShared.ReaderPositionReport(
                locator: try mapper.opaqueLocator(from: locator),
                presentation: presentation
            )
        )
    }

    private func isUnreadablePage(_ locator: Locator) async -> Bool {
        // Each resource is immutable for the lifetime of this open publication.
        let href = locator.href.normalized.string
        if let cached = unreadableResources[href] { return cached }
        guard let publication,
              let link = publication.linkWithHREF(locator.href),
              let resource = publication.get(link) else { return false }
        if let mobi = resource as? IosMobiLazyResource, let unreadable = await mobi.renderedUnreadable {
            return unreadable
        }
        guard case let .success(content) = await resource.read() else { return false }
        let unreadable = IosOpenedReadiumPublication.containsUnreadableMarker(content)
        unreadableResources[href] = unreadable
        return unreadable
    }
}

// Only the isolated client script can announce a loaded main frame. The
// publication cannot access this handler or supply a page or style to apply.
@MainActor
private final class ReaderChapterReady: NSObject, WKScriptMessageHandler {
    private let ready: (WKWebView) -> Void

    init(_ ready: @escaping (WKWebView) -> Void) { self.ready = ready }

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, let page = message.webView else { return }
        ready(page)
    }
}

extension IosReflowableReaderSession: EPUBNavigatorDelegate {
    func navigatorContentInset(_ navigator: VisualNavigator) -> UIEdgeInsets? {
        guard let navigator = navigator as? EPUBNavigatorViewController else { return nil }
        let safeArea = navigator.view.window?.safeAreaInsets ?? .zero
        return UIEdgeInsets(
            top: max(safeArea.top, navigator.traitCollection.verticalSizeClass == .compact ? 34 : 62),
            left: safeArea.left,
            bottom: 8,
            right: safeArea.right
        )
    }

    func navigator(_ navigator: EPUBNavigatorViewController, setupUserScripts controller: WKUserContentController) {
        guard let documentScript else { return }
        // Readium fills its root view during asynchronous initialization, after
        // SwiftUI mounts it. Each spread, including a preload, has its own WebView.
        navigator.viewIfLoaded?.backgroundColor = .clear
        controller.addUserScript(WKUserScript(source: documentScript, injectionTime: .atDocumentEnd, forMainFrameOnly: true))
        let ready = ReaderChapterReady { [weak self, weak navigator] page in
            guard let self, let navigator, self.navigator === navigator, let current = self.documentScript else { return }
            page.isOpaque = false
            page.backgroundColor = .clear
            page.scrollView.backgroundColor = .clear
            page.underPageBackgroundColor = .clear
            self.chapterViews.add(page)
            if !self.noteStyles.isEmpty { self.applyNoteStyles(to: page) }
            // The user may have changed the paper while this chapter was loading.
            if current != documentScript { self.applyDocumentStyle(current, to: page) }
        }
        controller.add(ready, contentWorld: .defaultClient, name: "readerChapterReady")
        controller.addUserScript(WKUserScript(
            source: "window.webkit.messageHandlers.readerChapterReady.postMessage(null)",
            injectionTime: .atDocumentEnd, forMainFrameOnly: true, in: .defaultClient
        ))
    }

    func navigator(_ navigator: Navigator, locationDidChange locator: Locator) {
        locationChanged(locator)
    }

    func navigator(_ navigator: Navigator, didFailToLoadResourceAt href: RelativeURL, withError error: ReadError) {
        guard !consumeSafetyFailure(defaultCode: .readFailed) else { return }
        presentationError = presentationError ?? .readFailed
    }

    func navigator(_ navigator: Navigator, presentError error: NavigatorError) {
        guard !consumeSafetyFailure(defaultCode: .engineError) else { return }
        presentationError = presentationError ?? .engineError
    }

    func navigator(_ navigator: Navigator, shouldNavigateToNoteAt link: ReadiumShared.Link,
                   content: String, referrer: String?) -> Bool {
        guard supportsTextDirectionPreferences else { return true }
        let note = IosReaderFootnote(href: link.href, content: content)
        guard !note.text.isEmpty else { return true }
        comfort?.pause()
        footnote = note
        return false
    }

    func navigator(_ navigator: VisualNavigator, shouldNavigateToLink link: ReadiumShared.Link) -> Bool {
        guard supportsTextDirectionPreferences else {
            beginUserNavigation()
            return true
        }
        comfort?.pause()
        Task { [weak self] in
            guard let self else { return }
            let moved = await self.goToTOCEntry(IosReaderTocEntry(id: link.href, title: link.title ?? "", href: link.href, depth: 0))
            if !moved { self.presentationError = .locationRestoreFailed }
        }
        return false
    }

    func navigator(_ navigator: Navigator, presentExternalURL url: URL) {
        guard ErmaoShared.PublicKt.readerAllowsAuthoredUserNavigation(value: url.absoluteString) else { return }
        UIApplication.shared.open(url)
    }

    func navigator(_ navigator: VisualNavigator, didPressKey event: KeyEvent) {
        Task { [weak self] in await self?.handleKeyEvent(event) }
    }

    func handleKeyEvent(_ event: KeyEvent) async {
        if event.key == .escape, activeControlPanel != nil { activeControlPanel = nil; return }
        guard activeControlPanel == nil, self.navigator?.currentSelection == nil else { return }
        if !event.key.isModifier {
            let name: String = switch event.key {
            case .arrowLeft: "ArrowLeft"
            case .arrowRight: "ArrowRight"
            case .pageUp: "PageUp"
            case .pageDown: "PageDown"
            case .space: "Space"
            default: event.key.description
            }
            let key = ReaderComfortPolicy.shared.key(
                name: name,
                ctrl: event.modifiers.contains(.control), alt: event.modifiers.contains(.option),
                shift: event.modifiers.contains(.shift), meta: event.modifiers.contains(.command)
            )
            if let action = inputBindings.shortcuts(enabled: preferences.keyboardPageTurn)[key] {
                await performTap(action)
                return
            }
            comfort?.pause()
        }
        if event.key == .escape { showControls() }
    }
}
