import Combine
import CryptoKit
import Foundation
import SwiftUI
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import UIKit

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
    case standard, reversed, disabled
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
    case publisher, left, justify
    var id: Self { self }
}

enum IosComicDirection: String, CaseIterable, Codable, Identifiable, Sendable { case ltr, rtl; var id: Self { self } }
enum IosComicSpread: String, CaseIterable, Codable, Identifiable, Sendable { case single, double; var id: Self { self } }
enum IosComicFlow: String, CaseIterable, Codable, Identifiable, Sendable { case paginated, scrolled; var id: Self { self } }
enum IosPdfFit: String, CaseIterable, Codable, Identifiable, Sendable { case width, page; var id: Self { self } }
enum IosPdfCropMargins: String, CaseIterable, Codable, Identifiable, Sendable { case off, auto; var id: Self { self } }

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
    var pdfRotation = 0
    var pdfCropMargins = IosPdfCropMargins.off

    init() {}

    func readium(
        for colorScheme: UIUserInterfaceStyle,
        appliesTextDirectionPreferences: Bool = true
    ) -> EPUBPreferences {
        let effectiveTheme = resolvedTheme(for: colorScheme)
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
        case .justify: .justify
        }
        let readiumTheme: Theme = switch effectiveTheme {
        case .warm: .sepia
        case .night, .black: .dark
        case .day, .green: .light
        }
        return EPUBPreferences(
            backgroundColor: ReadiumNavigator.Color(hex: colors.background),
            columnCount: columnCount,
            fontFamily: fontFamily.readium,
            fontSize: Double(fontSize) / 16.0,
            fontWeight: Double(fontWeight) / 400.0,
            letterSpacing: max(0, letterSpacing),
            lineHeight: lineHeight,
            pageMargins: pageMargins,
            paragraphIndent: paragraphIndent,
            paragraphSpacing: paragraphSpacing,
            publisherStyles: preservePublisherStyles,
            readingProgression: appliesTextDirectionPreferences ? (readingProgression == .rtl ? .rtl : .ltr) : nil,
            scroll: appliesTextDirectionPreferences && writingMode == .vertical || readingMode == .continuousScroll,
            textAlign: textAlign,
            textColor: ReadiumNavigator.Color(hex: colors.foreground),
            theme: readiumTheme,
            verticalText: appliesTextDirectionPreferences ? writingMode == .vertical : nil
        )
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

    init(serverIdentity: String, userID: String, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        key = Self.key(serverIdentity: serverIdentity, userID: userID)
    }

    func load() -> IosReaderPreferences {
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
    func save(_ preferences: IosReaderPreferences) -> Bool {
        guard let canonical = try? preferences.canonicalJSON() else { return false }
        let data = Data(canonical.utf8)
        defaults.set(data, forKey: key)
        return defaults.data(forKey: key) == data
    }

    func reset() -> IosReaderPreferences {
        let preferences = IosReaderPreferences()
        save(preferences)
        return preferences
    }

    static func clearNamespace(
        serverIdentity: String,
        userID: String,
        defaults: UserDefaults = .standard
    ) {
        defaults.removeObject(forKey: key(serverIdentity: serverIdentity, userID: userID))
    }

    private static func key(serverIdentity: String, userID: String) -> String {
        let digest = SHA256.hash(data: Data("\(serverIdentity)\0\(userID)".utf8))
            .map { String(format: "%02x", $0) }.joined()
        return "reader.preferences.\(digest)"
    }
}

struct IosReaderBookmarkRecord: Codable, Equatable, Identifiable, Sendable {
    let id: String
    let positionDocument: String
    let label: String
    let createdAt: String

    var percent: Double {
        (try? ErmaoShared.PublicKt.createReaderPositionReportJson()
            .decode(payload: positionDocument))?.presentation.displayPercent ?? 0
    }
}

private struct IosReaderBookmarkState: Codable, Equatable {
    var bookmarks: [IosReaderBookmarkRecord] = []
    var pending: [IosReaderBookmarkRecord]?
}

final class IosReaderBookmarkStore: @unchecked Sendable {
    private let defaults: UserDefaults
    private let key: String

    init(
        serverIdentity: String,
        userID: String,
        resourceID: String,
        defaults: UserDefaults = .standard
    ) {
        self.defaults = defaults
        let accountDigest = SHA256.hash(data: Data("\(serverIdentity)\0\(userID)".utf8))
            .map { String(format: "%02x", $0) }.joined()
        let resourceDigest = SHA256.hash(data: Data(resourceID.utf8))
            .map { String(format: "%02x", $0) }.joined()
        key = "reader.bookmarks.v5.\(accountDigest).\(resourceDigest)"
    }

    fileprivate func load() -> IosReaderBookmarkState {
        guard let data = defaults.data(forKey: key),
              let state = try? JSONDecoder().decode(IosReaderBookmarkState.self, from: data)
        else { return IosReaderBookmarkState() }
        return state
    }

    @discardableResult
    fileprivate func save(_ state: IosReaderBookmarkState) -> Bool {
        guard let data = try? JSONEncoder().encode(state) else { return false }
        defaults.set(data, forKey: key)
        return defaults.data(forKey: key) == data
    }

    static func clearNamespace(
        serverIdentity: String,
        userID: String,
        defaults: UserDefaults = .standard
    ) {
        let accountDigest = SHA256.hash(data: Data("\(serverIdentity)\0\(userID)".utf8))
            .map { String(format: "%02x", $0) }.joined()
        let prefix = "reader.bookmarks.v5.\(accountDigest)."
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix(prefix) {
            defaults.removeObject(forKey: key)
        }
    }
}

private final class IosReaderBookmarkRemote: @unchecked Sendable {
    private let port: ErmaoShared.ReaderBookmarkSyncPort
    private let target: ErmaoShared.ReaderBookmarkSyncTarget

    init(port: ErmaoShared.ReaderBookmarkSyncPort, target: ErmaoShared.ReaderBookmarkSyncTarget) {
        self.port = port
        self.target = target
    }

    func load() async throws -> ErmaoShared.ReaderBookmarkSyncResponse {
        try await port.load(target: target)
    }

    func replace(_ bookmarks: [IosReaderBookmarkRecord]) async throws -> ErmaoShared.ReaderBookmarkSyncResponse {
        let outgoing = try bookmarks.map(IosReflowableReaderSession.sharedBookmark)
        return try await port.replace(target: target, bookmarks: outgoing)
    }
}

struct IosReaderTocEntry: Identifiable, Equatable, Sendable {
    let id: String
    let navigationKey: String?
    let title: String
    let href: String?
    let depth: Int

    init(
        id: String,
        navigationKey: String? = nil,
        title: String,
        href: String?,
        depth: Int
    ) {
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
    @Published private(set) var progress = 0.0
    @Published private(set) var chapterTitle: String?
    @Published private(set) var resumePrompt: IosReaderResumePrompt?
    @Published private(set) var resumeActionFailed = false
    @Published private(set) var presentationError: IosReaderFailureCode?
    private(set) var chapterIndex = IosChapterIndex([])
    @Published private(set) var tableOfContents: [IosReaderTocEntry] = []
    @Published private(set) var bookmarks: [IosReaderBookmarkRecord] = []
    @Published private(set) var bookmarkSyncPending = false
    @Published var controlsVisible = false
    @Published var activeControlPanel: IosReaderPanel?
    @Published private(set) var preferences: IosReaderPreferences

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
    private let bookmarkStore: IosReaderBookmarkStore?
    private let bookmarkRemote: IosReaderBookmarkRemote?
    private let initialTarget: (any ErmaoShared.ReaderNavigationTarget)?
    private(set) var pendingLaunchTargetPayload: String?
    private let remoteSnapshot: ErmaoShared.ReaderProgressSnapshotV5?
    private let namespaceKey: String
    private let bookID: String
    private let publishProgressUpdate: @MainActor (ErmaoShared.ReaderProgressPresentationUpdate) -> Void
    private let speechSession: TtsSession?
    private var pendingSpeech = false
    private var followsSpeech = true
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
    private var remoteProgressSnapshot: ErmaoShared.ReaderProgressSnapshotV5?
    private var bookmarkSyncTask: Task<Void, Never>?
    private var trackingUserMovement = false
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
        namespaceKey: String = "local",
        bookID: String = "local",
        publishProgressUpdate: @escaping @MainActor (ErmaoShared.ReaderProgressPresentationUpdate) -> Void = { _ in },
        runtime: IosReadiumRuntime = IosReadiumRuntime(),
        mapper: ReadiumSwiftLocatorMapper = ReadiumSwiftLocatorMapper(),
        deviceIdentity: IosReaderDeviceIdentity = IosReaderDeviceIdentity()
    ) {
        self.resourceID = resourceID
        self.displayTitle = displayTitle
        self.sourceFormat = sourceFormat
        self.preferences = preferences
        self.managedStore = managedStore
        self.progressStore = progressStore
        self.progressCoordination = progressCoordination
        self.preferencesStore = preferencesStore
        self.bookmarkStore = bookmarkStore
        bookmarkRemote = if let bookmarkSyncPort, let bookmarkSyncTarget {
            IosReaderBookmarkRemote(port: bookmarkSyncPort, target: bookmarkSyncTarget)
        } else {
            nil
        }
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
        let bookmarkState = bookmarkStore?.load() ?? IosReaderBookmarkState()
        bookmarks = bookmarkState.bookmarks
        bookmarkSyncPending = bookmarkState.pending != nil
    }

    deinit {
        bookmarkSyncTask?.cancel()
    }

    func open() async {
        guard !didOpen else { return }
        didOpen = true
        phase = .opening
        do {
            let managed = try await managedStore.resolve(resourceID: resourceID, namespace: namespaceKey)
            guard managed.sourceFormat == sourceFormat else { throw IosReaderFailure(code: .corruptFile) }
            let openedPublication = try await runtime.open(managed)
            let publication = openedPublication.publication
            supportsTextDirectionPreferences = publication.metadata.layout != .fixed
            self.openedPublication = openedPublication
            let navigation = try mergedNavigation()
            try openedPublication.checkForSafetyFailure()
            let saved = try? await progressStore.load(resourceId: resourceID)
            let initial: Locator?
            if let initialTarget {
                if let target = initialTarget as? ErmaoShared.ReaderNavigationTargetChapter {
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
                initial = await restore(local: saved, remote: remoteSnapshot)
            }
            // Readium may have lazily consumed OPF, navigation, or the first reading-order
            // resource while locating the launch position. Recover the typed safety result before
            // an SDK error is flattened into a generic navigation failure.
            try openedPublication.checkForSafetyFailure()
            let native = nativePreferences(preferences)
            let navigator = try makeIosReflowableNavigator(
                publication: publication,
                preferences: native,
                location: initial
            )
            // Navigator construction can perform the first content read on a background queue.
            try openedPublication.checkForSafetyFailure()
            self.publication = publication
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
            progressCoordination?.noticeHandler = { [weak self] snapshot in
                self?.setRemoteProgress(snapshot)
            }
            chapterIndex = IosChapterIndex(navigation)
            tableOfContents = navigation
            try openedPublication.checkForSafetyFailure()
            phase = .reading
            trackingUserMovement = initialTarget != nil
            pendingLaunchTargetPayload = nil
            startBookmarkSynchronization()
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

    private func turnPage(_ direction: ErmaoShared.ReaderPageTurnDirection) async {
        _ = await navigationQueue.enqueue { [weak self] in
            guard let self, self.controlReady, let navigator = self.navigator else { return false }
            self.beginUserNavigation()
            if navigator.presentation.scroll {
                let result = await self.advanceScrollViewport(direction, navigator: navigator)
                if result == "moved" { return true }
                if result == "boundary" { return await self.navigateAdjacentScrollResource(direction, navigator: navigator) }
                return false
            }
            switch direction {
            case .previous: return await navigator.goBackward(options: self.navigationOptions)
            case .next: return await navigator.goForward(options: self.navigationOptions)
            default: return false
            }
        }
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
        guard readingOrder.indices.contains(targetIndex),
              let base = await navigator.publication.locate(readingOrder[targetIndex]) else { return false }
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
        guard let href = entry.href else { return false }
        return await navigationQueue.enqueue { [weak self] in
            guard let self else { return false }
            return await self.executeLinkNavigation(ReadiumShared.Link(href: href, title: entry.title))
        }
    }

    private func executeLinkNavigation(_ link: ReadiumShared.Link) async -> Bool {
        let canonicalHref = link.href
        guard controlReady, RelativeURL(string: canonicalHref) != nil else { return false }
        // Selecting a TOC entry must reach its start or authored fragment,
        // even when the reader already displays the same resource.
        beginUserNavigation()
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
            guard let self, let publication = self.publication, let navigator = self.navigator else {
                return false
            }
            guard let locator = await publication.locate(progression: progression) else {
                _ = self.consumeSafetyFailure(defaultCode: .readFailed)
                return false
            }
            if self.consumeSafetyFailure(defaultCode: .readFailed) { return false }
            // Readium returns from go() before its idle-state location update.
            // A target already on this page may legitimately have no callback.
            let previous = navigator.currentLocation
            let alreadyVisible = navigator.viewport?.resources.contains { resource in
                resource.href.isEquivalentTo(locator.href) &&
                    resource.progression.contains(locator.locations.progression ?? 0)
            } == true
            self.beginUserNavigation()
            guard await navigator.go(to: locator, options: self.navigationOptions) else {
                _ = self.consumeSafetyFailure(defaultCode: .readFailed)
                return false
            }
            return await self.waitForLocation(
                of: locator, in: navigator, differentFrom: alreadyVisible ? nil : previous
            )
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
                if let position = target.locations.position, navigator.viewport?.positions?.contains(position) == true { return true }
                if let progression = target.locations.progression,
                   navigator.viewport?.resources.first(where: { $0.href.isEquivalentTo(target.href) })?.progression.contains(progression) == true { return true }
                return true
            }
            do { try await Task.sleep(for: .milliseconds(75)) } catch { return false }
        }
        return false
    }

    private var controlInputToken: InputObservableToken?
    private var undoBookmarks: [IosReaderBookmarkRecord]?

    var canUndoControlBookmark: Bool { undoBookmarks != nil }
    func undoControlBookmark() {
        guard let previous = undoBookmarks else { return }
        commitBookmarkMutation(previous)
        undoBookmarks = nil
    }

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

    private func installControlNavigator(_ navigator: EPUBNavigatorViewController) {
        navigator.delegate = self
        controlInputToken = navigator.addObserver(.drag(onStart: { [weak self] _ in
            guard let self, self.activeControlPanel == nil, self.navigator?.currentSelection == nil else { return false }
            self.beginUserNavigation()
            return false
        }))
        self.navigator = navigator
    }

    func applyControlPreferences(_ updated: IosReaderPreferences) async -> Bool {
        executeControlPreferences(updated)
    }

    private func executeControlPreferences(_ updated: IosReaderPreferences) -> Bool {
        guard let navigator, controlReady, canApplyControlPreferences(updated),
              preferencesStore?.save(updated) != false else { return false }
        submitPreferences(updated, to: navigator)
        preferences = updated
        speech?.configure(updated)
        speechPreferencesChanged?(updated)
        return true
    }

    private func submitPreferences(_ updated: IosReaderPreferences, to navigator: EPUBNavigatorViewController) {
        let native = nativePreferences(updated)
        if native != submittedControlPreferences {
            trackingUserMovement = false
            // Readium owns reflow and location retention. A changed first-visible
            // paragraph after pagination is not a failed settings submission.
            navigator.submitPreferences(native)
            submittedControlPreferences = native
        }
    }

    var currentBookmarkActive: Bool {
        guard let locator = latestLocationChange,
              let id = bookmarkID(locator)
        else { return false }
        return bookmarks.contains { $0.id == id }
    }

    func toggleCurrentBookmark() async {
        guard let locator = latestLocationChange,
              !(await isUnreadablePage(locator))
        else { return }
        let positionDocument: String
        do {
            let position = try makePosition(from: locator).position
            positionDocument = ErmaoShared.PublicKt.createReaderPositionReportJson()
                .encode(position: position)
        }
        catch {
            presentationError = .persistenceFailed
            return
        }
        guard let id = bookmarkID(locator) else {
            presentationError = .persistenceFailed
            return
        }
        let next: [IosReaderBookmarkRecord]
        if bookmarks.contains(where: { $0.id == id }) {
            next = bookmarks.filter { $0.id != id }
        } else {
            next = bookmarks + [IosReaderBookmarkRecord(
                id: id,
                positionDocument: positionDocument,
                label: locator.title ?? chapterTitle ?? displayTitle,
                createdAt: ISO8601DateFormatter().string(from: Date())
            )]
        }
        undoBookmarks = bookmarks
        commitBookmarkMutation(next)
    }

    func removeBookmark(id: String) {
        guard bookmarks.contains(where: { $0.id == id }) else { return }
        undoBookmarks = bookmarks
        commitBookmarkMutation(bookmarks.filter { $0.id != id })
    }

    @discardableResult
    func goToBookmark(id: String) async -> Bool {
        guard let record = bookmarks.first(where: { $0.id == id }),
              let publication, let navigator
        else { return false }
        guard let position = try? ErmaoShared.PublicKt.createReaderPositionReportJson()
            .decode(payload: record.positionDocument),
              let exact = try? mapper.locator(from: position.locator),
              publication.linkWithHREF(exact.href) != nil
        else { return false }
        beginUserNavigation()
        guard await navigator.go(to: exact, options: navigationOptions) else { return false }
        return await verifyNavigation(to: exact, in: navigator)
    }

    func dismissPresentationError() {
        presentationError = nil
    }

    func showControls() {
        controlsVisible = true
    }

    func handleTap(at point: CGPoint, width: CGFloat) async {
        guard activeControlPanel == nil, navigator?.currentSelection == nil else { return }
        let now = Date.timeIntervalSinceReferenceDate
        guard now - lastHandledTapAt >= 0.15 else { return }
        lastHandledTapAt = now
        if let direction = controlTapDirection(fraction: point.x / max(1, width)) {
            await turnPage(direction)
        }
    }

    func enterBackground() async {
        phase = .background
        await progressCapture.flush(waitForSynchronization: false)
        try? await progressStore.retryPendingUpload()
        try? await progressStore.awaitPendingUpload()
    }

    func becomeActive() {
        if phase == .background { phase = .reading }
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
        if !speech.active { followsSpeech = true }
        speech.toggle(in: navigator)
    }

    private func playbackChanged() {
        if speech?.active != true {
            speechNavigation?.cancel()
            speechNavigation = nil
            navigator?.apply(decorations: [], in: "reader-speech")
            if !detached, let locator = navigator?.currentLocation, speech?.state == .stopped {
                recordPosition(locator)
            }
        }
        speechChanged?()
    }

    private func follow(_ locator: Locator) {
        guard followsSpeech, !detached, let navigator else { return }
        navigator.apply(decorations: [
            Decoration(id: "spoken", locator: locator, style: .highlight(tint: .systemYellow))
        ], in: "reader-speech")
        speechNavigation?.cancel()
        speechNavigation = Task { [weak self, weak navigator] in
            guard !Task.isCancelled, let navigator, self?.followsSpeech == true else { return }
            _ = await navigator.go(to: locator)
        }
    }

    func reattach(startSpeech: Bool) {
        detached = false
        if let saved = preferencesStore?.load(), let navigator {
            submitPreferences(saved, to: navigator)
            preferences = saved
            speech?.configure(saved)
        }
        followsSpeech = true
        if let spoken = speech?.spoken { follow(spoken) }
        if startSpeech, speech?.state == .paused { speech?.resume() }
        controlsVisible = true
    }

    func close() async throws {
        guard phase != .closed, phase != .closing else { return }
        pendingSpeech = false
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
        bookmarkSyncTask?.cancel()
        await progressCapture.flush(waitForSynchronization: false)
        try? await progressStore.retryPendingUpload()
        try? await progressStore.awaitPendingUpload()
        progressCoordination?.close()
        navigator?.delegate = nil
        if let controlInputToken { navigator?.removeObserver(controlInputToken) }
        controlInputToken = nil
        navigator = nil
        await openedPublication?.close()
        openedPublication = nil
        publication = nil
        phase = .closed
    }

    func flushProgress() async {
        await progressCapture.flush()
    }

    private func mergedNavigation() throws -> [IosReaderTocEntry] {
        let navigationLinks = openedPublication?.canonicalTableOfContents ?? []
        return try iosReaderTableOfContents(navigationLinks)
    }

    private func restore(
        local: ErmaoShared.ReaderPositionLocalState?,
        remote: ErmaoShared.ReaderProgressSnapshotV5?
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
            guard let locator = try mapper.locator(from: selected.locator) else {
                throw IosReaderFailure(code: .locationRestoreFailed)
            }
            return locator
        } catch {
            return nil
        }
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
        return ErmaoShared.PublicKt.matchesReaderNavigationHref(
            currentHref: locator.href.normalized.string, expectedHref: expected,
            fragments: Set(locator.locations.fragments), cssSelector: locator.locations["cssSelector"]?.string
        )
    }

    private func commitBookmarkMutation(_ next: [IosReaderBookmarkRecord]) {
        guard let bookmarkStore else { return }
        let ordered = next.sorted(by: Self.bookmarkOrder)
        guard bookmarkStore.save(IosReaderBookmarkState(bookmarks: ordered, pending: ordered)) else {
            presentationError = .persistenceFailed
            return
        }
        bookmarks = ordered
        bookmarkSyncPending = true
        bookmarkSyncTask?.cancel()
        bookmarkSyncTask = Task { [weak self] in await self?.flushBookmarkOutbox() }
    }

    private func startBookmarkSynchronization() {
        guard bookmarkStore != nil, bookmarkRemote != nil else { return }
        bookmarkSyncTask?.cancel()
        bookmarkSyncTask = Task { [weak self] in
            await self?.refreshBookmarksFromServer()
            guard !Task.isCancelled else { return }
            await self?.flushBookmarkOutbox()
        }
    }

    private func refreshBookmarksFromServer() async {
        guard let bookmarkStore, let bookmarkRemote else { return }
        guard let response = try? await bookmarkRemote.load(),
              response.succeeded
        else { return }
        let local = bookmarkStore.load()
        guard local.pending == nil else { return }
        var byID = Dictionary(uniqueKeysWithValues: local.bookmarks.map { ($0.id, $0) })
        response.bookmarks.forEach { remote in
            if byID[remote.id] == nil { byID[remote.id] = Self.localBookmark(remote) }
        }
        let merged = byID.values.sorted(by: Self.bookmarkOrder)
        bookmarkStore.save(IosReaderBookmarkState(bookmarks: merged, pending: nil))
        bookmarks = merged
    }

    private func flushBookmarkOutbox() async {
        guard let bookmarkStore, let bookmarkRemote else { return }
        while !Task.isCancelled {
            let before = bookmarkStore.load()
            guard let pending = before.pending else { return }
            guard let response = try? await bookmarkRemote.replace(pending),
                  response.succeeded else { return }
            let latest = bookmarkStore.load()
            guard latest.pending == pending else { continue }
            let localByID = Dictionary(uniqueKeysWithValues: latest.bookmarks.map { ($0.id, $0) })
            let acknowledged = response.bookmarks.map { localByID[$0.id] ?? Self.localBookmark($0) }
                .sorted(by: Self.bookmarkOrder)
            bookmarkStore.save(IosReaderBookmarkState(bookmarks: acknowledged, pending: nil))
            bookmarks = acknowledged
            bookmarkSyncPending = false
            return
        }
    }

    private func bookmarkID(_ locator: Locator) -> String? {
        guard let opaque = try? mapper.opaqueLocator(from: locator) else { return nil }
        let digest = SHA256.hash(data: Data(opaque.canonicalJson.utf8))
            .map { String(format: "%02x", $0) }
            .joined()
        return "reader-v5:\(digest)"
    }

    nonisolated fileprivate static func sharedBookmark(
        _ value: IosReaderBookmarkRecord
    ) throws -> ErmaoShared.ReaderBookmark {
        ErmaoShared.ReaderBookmark(
            id: value.id,
            position: try ErmaoShared.PublicKt.createReaderPositionReportJson()
                .decode(payload: value.positionDocument),
            label: value.label,
            createdAt: value.createdAt
        )
    }

    private static func localBookmark(_ value: ErmaoShared.ReaderBookmark) -> IosReaderBookmarkRecord {
        IosReaderBookmarkRecord(
            id: value.id,
            positionDocument: ErmaoShared.PublicKt.createReaderPositionReportJson()
                .encode(position: value.position),
            label: value.label,
            createdAt: value.createdAt
        )
    }

    private static func bookmarkOrder(_ lhs: IosReaderBookmarkRecord, _ rhs: IosReaderBookmarkRecord) -> Bool {
        if lhs.percent != rhs.percent { return lhs.percent < rhs.percent }
        if lhs.createdAt != rhs.createdAt { return lhs.createdAt < rhs.createdAt }
        return lhs.id < rhs.id
    }

    private func locationChanged(_ locator: Locator) {
        let changed = latestLocationChange != locator
        latestLocationChange = locator
        reflectLocation(locator)
        if pendingSpeech, controlReady {
            controlsVisible = true
            toggleSpeech()
        }
        guard changed, trackingUserMovement, controlReady, speech?.active != true else { return }
        recordPosition(locator)
    }

    private func recordPosition(_ locator: Locator) {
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

    private func beginUserNavigation() {
        if speech?.active == true {
            followsSpeech = false
            speechNavigation?.cancel()
        }
        trackingUserMovement = true
    }

    func dismissResumePrompt() {
        progressCoordination?.dismissRemoteNotice()
        setRemoteProgress(nil)
    }

    func returnToResumeAlternative() async {
        guard let snapshot = remoteProgressSnapshot,
              let navigator,
              let locator = try? mapper.locator(from: snapshot.position.locator)
        else {
            resumeActionFailed = true
            return
        }
        resumeActionFailed = false
        guard await navigator.go(to: locator, options: navigationOptions) else {
            resumeActionFailed = true
            return
        }
        let local = ErmaoShared.ReaderPositionLocalState(
            resourceId: resourceID,
            clientId: deviceIdentity.stableDeviceId(),
            capturedAtEpochMillis: snapshot.capturedAtEpochMillis,
            position: snapshot.position
        )
        trackingUserMovement = false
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

    private func currentChapter(for locator: Locator) -> IosReaderTocEntry? {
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

    func navigator(_ navigator: Navigator, presentExternalURL url: URL) {
        guard ErmaoShared.PublicKt.readerAllowsAuthoredUserNavigation(value: url.absoluteString) else { return }
        UIApplication.shared.open(url)
    }

    func navigator(_ navigator: VisualNavigator, didTapAt point: CGPoint) {
        Task { [weak self] in
            guard let self else { return }
            await handleTap(
                at: point,
                width: self.navigator?.view.bounds.width ?? UIScreen.main.bounds.width
            )
        }
    }

    func navigator(_ navigator: VisualNavigator, didPressKey event: KeyEvent) {
        Task { [weak self] in await self?.handleKeyEvent(event) }
    }

    func handleKeyEvent(_ event: KeyEvent) async {
        if event.key == .escape, activeControlPanel != nil { activeControlPanel = nil; return }
        guard activeControlPanel == nil, self.navigator?.currentSelection == nil else { return }
        guard preferences.keyboardPageTurn else {
            if event.key == .escape { showControls() }
            return
        }
        switch event.key {
        case .arrowLeft: await goLeft()
        case .arrowRight: await goRight()
        case .pageUp: await goPrevious()
        case .pageDown, .space: await goNext()
        case .escape: showControls()
        default: break
        }
    }
}
