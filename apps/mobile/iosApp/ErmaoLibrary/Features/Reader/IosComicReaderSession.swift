import Foundation
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import SwiftUI
import UIKit

extension ErmaoShared.ComicPageIndex {
    func chapterLocation(for page: IosCbzPage) -> [String: JSONValue] {
        guard page.imageHref != nil else { return [:] }
        return [
            ErmaoShared.ImageBookChapter.shared.progressionKey: .double(
                chapterProgression(pageIndex: Int32(page.pageIndex))
            )
        ]
    }

    func pageReference(for locator: Locator) -> ErmaoShared.ComicPageReference? {
        if !ErmaoShared.ImageBookChapter.shared.isImage(mediaType: locator.mediaType.string) {
            return resolveChapter(href: locator.href.string, progression: locator.locations.progression ?? 0)
        }
        return resolve(href: locator.href.string, position: Int32(exactly: locator.locations.position ?? 0) ?? 0)
    }
}

struct IosComicPageTarget: Identifiable {
    let id = UUID()
    let index: Int
    var region: ErmaoShared.ComicPageRegion? = nil
    var jump = false
}

struct IosComicOriginal: Sendable {
    let data: Data
    let mediaType: String
}

@MainActor
final class IosComicReaderSession: NSObject, ReaderAutoOwner {
    private let navigationQueue = IosReaderNavigationQueue()

    @Published private(set) var phase: IosReaderSessionPhase = .opening
    @Published private(set) var navigator: IosComicNavigatorViewController?
    @Published private(set) var pageIndex = 0
    @Published private(set) var presentationError: IosReaderFailureCode?
    @Published private(set) var remoteProgressSnapshot: ErmaoShared.ReaderProgressSnapshotV5?
    @Published private(set) var remoteProgressActionFailed = false
    @Published var controlsVisible = false {
        didSet { if controlsVisible { pause() } }
    }
    @Published var activeControlPanel: IosReaderPanel?
    private(set) var comfort: IosReaderComfort?
    @Published private(set) var preferences: IosReaderPreferences

    @Published private(set) var guide: IosComicGuide?
    @Published var pageTarget: IosComicPageTarget?
    private var pendingBookmarkPreview: IosComicPageTarget?
    @Published private(set) var auto: IosReaderComfort.Auto = .off
    @Published var autoPanel = false
    private let turnClock = ErmaoShared.ComicTurnClock()
    var scrolling: Bool { preferences.comicFlow == .scrolled }
    var speaking: Bool { false }
    var speed: Double { Double(preferences.comicScrollSpeed) }
    let speedRange: ClosedRange<Double> = {
        let setting = ErmaoShared.ReaderSettingsCatalog.shared.settings.first { $0.id == "comicScrollSpeed" }!
        return setting.minimum ... setting.maximum
    }()
    var seconds: Double { Double(preferences.comicTurnSeconds) }
    var remaining: TimeInterval {
        Double(turnClock.remainingMs(seconds: Int32(preferences.comicTurnSeconds))) / 1000
    }
    @Published private(set) var volumes: ErmaoShared.ComicVolumeNavigation?
    var openVolume: ((ErmaoShared.ComicVolume, Bool?) -> Bool)?
    var switchingVolume = false
    var prepareCover: ((String, ErmaoShared.ReaderComicImageVariant) -> (ErmaoShared.ComicVolumeOpening, Task<Void, Never>))?
    private(set) var nextCover: ErmaoShared.ComicVolumeOpening?
    private var coverTask: Task<Void, Never>?
    var bookTitle: String?
    var download: (@MainActor ([String]) async -> Bool)?
    var setCover: (@MainActor (IosComicOriginal) async throws -> Bool)?
    private var volumeOrigin: ErmaoShared.ComicVolumeNavigation?
    private var volumeClientID: String?
    private let delivery: ErmaoShared.ComicPageDelivery?
    let resourceID: String
    let displayTitle: String
    let pages: [IosCbzPage]
    let archiveSections: [ErmaoShared.ComicArchiveSection]
    let bookmarkOwner: IosReaderBookmarks?
    private let pageLookup: ErmaoShared.ComicPageIndex

    private let archivePassword: String?
    private let managedStore: IosManagedPublicationStore
    private let progressStore: any ErmaoShared.ReaderPositionSyncingStore
    private let progressCoordination: IosReaderProgressSessionCoordination?
    private let initialTarget: (any ErmaoShared.ReaderNavigationTarget)?
    private let remoteSnapshot: ErmaoShared.ReaderProgressSnapshotV5?
    private let namespaceKey: String
    private let bookID: String
    private let publishProgressUpdate: @MainActor (ErmaoShared.ReaderProgressPresentationUpdate) -> Void
    private let deviceIdentity: IosReaderDeviceIdentity
    private let remoteSource: ErmaoShared.RemoteComicReaderSource?
    private var comicPageServer: (any ErmaoShared.ComicPageServerPort)? { delivery }
    private let preferencesStore: IosReaderPreferencesStore
    private var landscape = false
    var isLandscape: Bool { landscape }
    private var openedPublication: IosOpenedReadiumPublication?
    private let progressCapture = IosReaderProgressCapture()
    private var didOpen = false
    var changeLayout: (() async throws -> Bool)?
    private let imageBook: IosImageBook?

    var imageLocator: Locator? {
        guard imageBook != nil, pages.indices.contains(pageIndex) else { return nil }
        return navigator?.currentLocation ?? locator(for: pages[pageIndex])
    }

    init(
        resourceID: String,
        displayTitle: String,
        pages: [IosCbzPage],
        archivePassword: String? = nil,
        imageBook: IosImageBook? = nil,
        preferences: IosReaderPreferences,
        preferencesStore: IosReaderPreferencesStore,
        managedStore: IosManagedPublicationStore,
        progressStore: any ErmaoShared.ReaderPositionSyncingStore,
        progressCoordination: IosReaderProgressSessionCoordination? = nil,
        bookmarkStore: IosReaderBookmarkStore? = nil,
        bookmarkSyncPort: ErmaoShared.ReaderBookmarkSyncPort? = nil,
        bookmarkSyncTarget: ErmaoShared.ReaderBookmarkSyncTarget? = nil,
        remoteSnapshot: ErmaoShared.ReaderProgressSnapshotV5?,
        initialTarget: (any ErmaoShared.ReaderNavigationTarget)? = nil,
        namespaceKey: String,
        bookID: String,
        publishProgressUpdate: @escaping @MainActor (ErmaoShared.ReaderProgressPresentationUpdate) -> Void,
        deviceIdentity: IosReaderDeviceIdentity,
        remoteSource: ErmaoShared.RemoteComicReaderSource? = nil,
        comicPageServer: (any ErmaoShared.ComicPageServerPort)? = nil
    ) {
        self.resourceID = resourceID
        self.displayTitle = displayTitle
        self.pages = pages
        archiveSections = ErmaoShared.ComicArchiveOrder.companion.sections(titles: pages.map { $0.title ?? "" })
        self.archivePassword = archivePassword
        self.imageBook = imageBook
        let lookup = ErmaoShared.ComicPageIndex(readingOrder: pages.map(\.resourceHref))
        self.pageLookup = lookup
        bookmarkOwner = IosReaderBookmarks(
            store: bookmarkStore, port: bookmarkSyncPort, target: bookmarkSyncTarget,
            resolveComicPage: { position in
                guard let locator = try? ReadiumSwiftLocatorMapper().locator(from: position.locator) else { return nil }
                if imageBook != nil, !ErmaoShared.ImageBookChapter.shared.isImage(mediaType: locator.mediaType.string) { return nil }
                return lookup.pageReference(for: locator)
            }
        )
        self.preferences = preferences
        self.preferencesStore = preferencesStore
        self.managedStore = managedStore
        self.progressStore = progressStore
        self.progressCoordination = progressCoordination
        self.remoteSnapshot = remoteSnapshot
        self.initialTarget = initialTarget
        self.namespaceKey = namespaceKey
        self.bookID = bookID
        self.publishProgressUpdate = publishProgressUpdate
        self.deviceIdentity = deviceIdentity
        self.remoteSource = remoteSource
        self.delivery = comicPageServer.map { ErmaoShared.ComicPageDelivery(upstream: $0) }
        super.init()
        if let initial = preferences.sharedPreferences {
            comfort = IosReaderComfort(reader: self, initial: initial, store: preferencesStore,
                                       port: bookmarkSyncPort?.preferences, clientId: deviceIdentity.stableDeviceId(), bookID: bookID)
        }
        bookmarkOwner?.changed = { [weak self] in self?.objectWillChange.send() }
        bookmarkOwner?.storageFailed = { [weak self] in self?.presentationError = .persistenceFailed }
    }

    var pageCount: Int { pages.count }
    var singlePageMarked: Bool { preferencesStore.singlePages.contains(pageIndex) }

    func bindVolumes(_ origin: ErmaoShared.ComicVolumeNavigation, clientID: String) async {
        volumeOrigin = origin
        volumeClientID = clientID
        await refreshVolumes()
    }

    private func refreshVolumes() async {
        guard let volumeOrigin, let volumeClientID else { return }
        let filtered = volumeOrigin.filtered(skipRead: preferences.comicSkipRead,
                                             skipDuplicates: preferences.comicSkipDuplicates)
        volumes = filtered
        while !Task.isCancelled, volumes === filtered,
              let identity = filtered.pendingProgressIdentity(clientId: volumeClientID),
              let database = try? IosReaderLocalDatabase(identity: identity) {
            do { try await filtered.readAdjacentProgress(store: database) }
            catch { await database.close(); break }
            await database.close()
        }
        if !Task.isCancelled, volumes === filtered { objectWillChange.send() }
    }

    private func keepPreferences(_ updated: IosReaderPreferences) async {
        let refresh = updated.comicSkipRead != preferences.comicSkipRead ||
            updated.comicSkipDuplicates != preferences.comicSkipDuplicates
        preferences = updated
        comfort?.publishDevice()
        if let guide { self.guide = IosComicGuide(page: guide.page, index: guide.index, point: guide.focus) }
        if refresh { await refreshVolumes() }
        if nextCover != nil { prepareNextCover() }
    }

    func openTools(index: Int? = nil, jump: Bool = false) {
        if let guide, guide.image == nil, !jump { return }
        pause()
        activeControlPanel = nil
        pageTarget = IosComicPageTarget(index: index ?? pageIndex, jump: jump)
    }

    // SwiftUI can present the next sheet once the bookmark list has actually dismissed.
    func presentPendingBookmarkPreview() {
        guard let preview = pendingBookmarkPreview else { return }
        pendingBookmarkPreview = nil
        guard phase == .reading, pageIndex == preview.index else { return }
        pageTarget = preview
    }

    func configureAuto(scroll: Bool, interval: Double, rate: Double) async -> Bool {
        guard controlReady else { return false }
        var next = preferences
        next.comicFlow = scroll ? .scrolled : .paginated
        next.comicTurnSeconds = Int(interval)
        next.comicScrollSpeed = Int(rate)
        let reset = scroll != scrolling || interval != seconds
        if next != preferences {
            guard await applyControlPreferences(next) else { return false }
        }
        guard !Task.isCancelled, controlReady else { return false }
        if reset { turnClock.reset() }
        start()
        return true
    }

    func start() {
        guard controlReady else { return }
        activeControlPanel = nil
        controlsVisible = false
        autoPanel = false
        if guide != nil { endGuide() }
        auto = .running
    }

    func pause() {
        guard auto == .running else { return }
        turnClock.pause()
        auto = .paused
    }

    func stop() {
        turnClock.reset()
        auto = .off
    }

    func runAutomatic() async {
        await runPageTimer(clock: turnClock) {
            guard phase == .reading, let navigator, !switchingVolume else { return nil }
            if navigator.currentPageFailed { stop(); return nil }
            return navigator.readyForAutomaticReading ? pageIndex : nil
        } advance: { distance in
            guard let navigator else { return false }
            if let distance { return navigator.scrollAutomatically(distance: distance) || turnVolume(forward: true) }
            return await navigator.goForward(animated: preferences.comicPageTurnAnimation == "slide")
        }
    }

    func isOriginal(_ index: Int) -> Bool {
        preferences.comicImageVariant == "original" || remoteSource == nil ||
            navigator?.originalIndex == index || delivery?.wasFallback(index: Int32(index)) == true
    }

    func original(_ index: Int) async throws -> IosComicOriginal {
        guard pages.indices.contains(index), let navigator else { throw IosReaderFailure(code: .resourceMissing) }
        if let remoteSource, let comicPageServer {
            let result = try await comicPageServer.read(source: remoteSource, pageIndex: Int32(index), variant: .original)
            guard let content = result as? ErmaoShared.ComicPageReadResultContent else {
                if let failure = result as? ErmaoShared.ComicPageReadResultFailure {
                    let code = IosReaderFailureCode(sharedCode: failure.readerError.code)
                    if code == .publicationChanged || code == .unauthorized || code == .forbidden {
                        navigator.stopPageRequests()
                        phase = .failed(code)
                        pageTarget = nil
                    }
                    throw IosReaderFailure(code: code)
                }
                throw IosReaderFailure(code: .engineError)
            }
            return IosComicOriginal(data: content.bytes.foundationData(), mediaType: content.mediaType)
        }
        return IosComicOriginal(data: try await navigator.readPageData(index), mediaType: pages[index].mediaType)
    }

    func showOriginal(_ index: Int) async throws -> Bool {
        if isOriginal(index) { return true }
        guard let navigator else { return false }
        let data = try await original(index)
        let shown = try await navigator.showOriginal(data: data.data, index: index)
        if shown, let guide, guide.page == index {
            self.guide = IosComicGuide(page: index, index: guide.index, point: guide.focus)
        }
        return shown
    }

    var doubleTapAction: ComicDoubleTapAction {
        get { preferencesStore.doubleTapAction }
        set {
            objectWillChange.send()
            preferencesStore.doubleTapAction = newValue
            navigator?.doubleTapAction = newValue
        }
    }

    func beginGuide(page: Int? = nil, point: CGPoint? = nil) {
        let target = page ?? pageIndex
        guard phase == .reading, pages.indices.contains(target) else { return }
        stop()
        pageTarget = nil
        controlsVisible = false
        guide = IosComicGuide(page: target, index: 0, point: point)
    }

    func endGuide() {
        guide = nil
        pageTarget = nil
        controlsVisible = false
        preferencesStore.rememberGuide(resource: resourceID, page: pageIndex, panel: nil)
    }

    // The reader view owns this task. A seek, new rendition or dismissal invalidates the request.
    func loadGuide(viewportSize: CGSize? = nil) async {
        guard var pending = guide, pending.image == nil, let navigator else { return }
        let arrived = pending.page == pageIndex ? true : await goToPage(pending.page, guideID: pending.id)
        guard !Task.isCancelled, guide?.id == pending.id else { return }
        guard arrived, pageIndex == pending.page,
              let (image, panels) = await navigator.guidedImage(at: pending.page, viewportSize: viewportSize) else {
            if !Task.isCancelled, guide?.id == pending.id { endGuide() }
            return
        }
        guard !Task.isCancelled, guide?.id == pending.id, self.navigator === navigator else { return }
        pending.resolve(image: image, panels: panels)
        showGuide(pending)
    }

    private func showGuide(_ current: IosComicGuide) {
        guide = current
        preferencesStore.rememberGuide(resource: resourceID, page: current.page, panel: current.index, point: current.focus)
    }

    func stepGuide(forward: Bool) {
        guard var current = guide, current.image != nil, phase == .reading, !switchingVolume else { return }
        let delta = forward ? 1 : -1
        if current.step(forward: forward) {
            showGuide(current)
        } else if pages.indices.contains(current.page + delta) {
            guide = IosComicGuide(page: current.page + delta, index: forward ? 0 : -1)
        } else if !turnVolume(forward: forward) {
            controlsVisible = true
        }
    }

    func atVolumeEdge(forward: Bool) -> Bool {
        guard let guide else { return navigator?.atVolumeEdge(forward: forward) == true }
        return guide.image != nil && (forward
            ? guide.page == pageCount - 1 && guide.index == guide.panels.count - 1
            : guide.page == 0 && guide.index == 0)
    }

    func canTurn(forward: Bool) -> Bool {
        guard let navigator else { return false }
        if switchingVolume { return false }
        if !atVolumeEdge(forward: forward) {
            if let guide { return guide.image != nil }
            return navigator.canTurn(forward: forward)
        }
        return volumes?.adjacent(forward: forward) != nil
    }

    private func turnVolume(forward: Bool) -> Bool {
        guard phase == .reading, !switchingVolume, let volume = volumes?.adjacent(forward: forward) else { return false }
        return openVolume?(volume, forward) == true
    }

    func recordVolumeArrival() {
        guard initialTarget is ErmaoShared.ReaderNavigationTargetVolumeEdge,
              let location = navigator?.currentLocation else { return }
        locationChanged(location, preload: false)
    }

    private func configure(_ navigator: IosComicNavigatorViewController) {
        navigator.inputOwner = comfort
        navigator.turnVolume = { [weak self] forward in self?.turnVolume(forward: forward) == true }
        navigator.delivery = delivery
        navigator.doubleTapAction = doubleTapAction
        navigator.bookTitle = bookTitle ?? displayTitle
        navigator.volumeTitle = displayTitle
        navigator.layoutChanged = { [weak self] in self?.objectWillChange.send() }
        navigator.delegate = self
    }

    func toggleSinglePage() {
        guard let navigator, preferencesStore.toggleSingle(pageIndex) else {
            presentationError = .persistenceFailed
            return
        }
        navigator.setSinglePages(preferencesStore.singlePages)
    }
    var supportsComicQuality: Bool { remoteSource != nil }
    var progress: Double { navigator?.currentProgress ?? (pages.count <= 1 ? 1 : Double(pageIndex) / Double(pages.count - 1)) }
    var pageLabel: String {
        if guide == nil, let label = navigator?.visiblePageLabel { return label }
        return "\(pageIndex + 1) / \(max(1, pages.count))"
    }

    func open() async {
        guard !didOpen else { return }
        didOpen = true
        do {
            let opened: IosOpenedReadiumPublication
            if let imageBook {
                opened = IosOpenedReadiumPublication(publication: imageBook.publication, close: {})
            } else if let remoteSource {
                guard let comicPageServer else { throw IosReaderFailure(code: .networkUnavailable) }
                opened = try openRemotePublication(source: remoteSource, server: comicPageServer, preferences: preferences)
            } else {
                let managed = try await managedStore.resolve(
                    resourceID: resourceID,
                    namespace: namespaceKey
                )
                guard [.cbz, .zip, .cbr, .rar, .cb7, .sevenz, .imagedir].contains(managed.sourceFormat) else {
                    throw IosReaderFailure(code: .comicArchiveFormatUnsupported)
                }
                if managed.sourceFormat == .imagedir {
                    opened = try IosImageDirectoryPublicationFactory().open(managed, pageTitleHints: pages)
                } else {
                    opened = try await IosCbzPublicationFactory().open(managed, pageTitleHints: pages, password: archivePassword)
                }
            }
            openedPublication = opened
            let (initialPage, restoredSnapshot, offset) = try await restorePage()
            if offset > 0, let resolved = preferencesStore.startAtLine(offset, landscape: landscape) {
                preferences = resolved
            }
            let initial = initialPage.map { locator(for: $0, offset: offset) }
            let navigator = try IosComicNavigatorViewController(
                publication: opened.publication,
                pages: pages,
                initialLocation: initial,
                preferences: preferences, singlePages: preferencesStore.singlePages,
                startAtEnd: (initialTarget as? ErmaoShared.ReaderNavigationTargetVolumeEdge)?.atEnd == true
            )
            if let restoredSnapshot {
                do {
                    try await progressCoordination?.rememberRestoredPosition(restoredSnapshot)
                } catch {
                    presentationError = .persistenceFailed
                }
            }
            configure(navigator)
            self.navigator = navigator
            comfort?.attachGestures(to: navigator)
            comfort?.publishDevice()
            progressCoordination?.noticeHandler = { [weak self] snapshot in
                self?.setRemoteProgress(snapshot)
            }
            pageIndex = initialPage?.pageIndex ?? 0
            phase = .reading
            if let saved = preferencesStore.guidedPanel(resource: resourceID, page: pageIndex) {
                let last = (initialTarget as? ErmaoShared.ReaderNavigationTargetVolumeEdge)?.atEnd == true
                guide = IosComicGuide(page: pageIndex, index: last ? -1 : saved.index, point: last ? nil : saved.point)
            }
            bookmarkOwner?.start()
            progressCoordination?.bookmarksRefresh = { [weak self] in self?.bookmarkOwner?.refresh() }
            if remoteSource == nil {
                progressCoordination?.beginDeferredSynchronization()
            } else {
                await progressCoordination?.checkForRemoteProgress()
            }
        } catch let failure as IosReaderFailure {
            await openedPublication?.close()
            openedPublication = nil
            phase = .failed(failure.code)
        } catch {
            await openedPublication?.close()
            openedPublication = nil
            phase = .failed(.engineError)
        }
    }

    func goPrevious() async {
        if guide != nil { stepGuide(forward: false); return }
        _ = await navigator?.goBackward(animated: preferences.comicPageTurnAnimation == "slide")
    }

    func goNext() async {
        if guide != nil { stepGuide(forward: true); return }
        _ = await navigator?.goForward(animated: preferences.comicPageTurnAnimation == "slide")
    }

    func setLandscape(_ value: Bool) async {
        guard value != landscape else { return }
        landscape = value
        let updated = preferencesStore.load(landscape: value)
        guard updated != preferences else {
            // The screen can now fit a different set of stops even with identical page settings.
            if let guide { self.guide = IosComicGuide(page: guide.page, index: guide.index, point: guide.focus) }
            return
        }
        if let navigator, !(await navigator.applyPreferences(updated)) { return }
        guard value == landscape else { return }
        await keepPreferences(updated)
    }

    func resetPreferences() async -> IosReaderPreferences? {
        let updated = preferencesStore.load(landscape: landscape, restoringDefaults: true)
        guard await applyPreferences(updated, restoringDefaults: true) else { return nil }
        if guide != nil { endGuide() }
        navigator?.doubleTapAction = doubleTapAction
        navigator?.setSinglePages([])
        return updated
    }

    func applyPreferences(_ updated: IosReaderPreferences, restoringDefaults: Bool = false) async -> Bool {
        guard restoringDefaults || canApplyControlPreferences(updated) else { return false }
        if supportsComicQuality && updated.comicImageVariant != preferences.comicImageVariant {
            return await replaceRemotePublication(for: updated, restoringDefaults: restoringDefaults)
        }
        return await applyLayout(updated) {
            preferencesStore.save(updated, landscape: landscape, restoringDefaults: restoringDefaults)
        }
    }

    var canSetDefaultDirection: Bool {
        preferencesStore.followsDeviceComicDirection && isEnabled(.comicdirection)
    }

    func setDefaultDirection(_ direction: IosComicDirection) async -> IosReaderPreferences? {
        guard canSetDefaultDirection else { return nil }
        var updated = preferences
        updated.comicDirection = direction
        let applied = await applyLayout(updated) { preferencesStore.saveDefaultComicDirection(direction) }
        return applied ? updated : nil
    }

    private func applyLayout(_ updated: IosReaderPreferences, save: () -> Bool) async -> Bool {
        if let navigator {
            guard await navigator.applyPreferences(updated) else { return false }
        }
        guard save() else {
            _ = await navigator?.applyPreferences(preferences)
            return false
        }
        await keepPreferences(updated)
        return true
    }

    /// A remote image variant changes the bytes returned by every Readium
    /// Resource. Reopen the publication as one transaction so no old request
    /// can populate the new renderer's cache or remain in flight.
    private func replaceRemotePublication(for updated: IosReaderPreferences, restoringDefaults: Bool) async -> Bool {
        guard let remoteSource,
              let comicPageServer,
              let oldNavigator = navigator,
              let oldPublication = openedPublication,
              let currentLocation = oldNavigator.currentLocation
        else { return false }

        var replacementPublication: IosOpenedReadiumPublication?
        let replacementNavigator: IosComicNavigatorViewController
        do {
            let opened = try openRemotePublication(
                source: remoteSource,
                server: comicPageServer,
                preferences: updated
            )
            replacementPublication = opened
            replacementNavigator = try IosComicNavigatorViewController(
                publication: opened.publication,
                pages: pages,
                initialLocation: currentLocation,
                preferences: updated, singlePages: restoringDefaults ? [] : preferencesStore.singlePages
            )
            replacementNavigator.delivery = delivery
            guard await replacementNavigator.prepareCurrentPresentation() else {
                throw IosReaderFailure(code: .comicArchiveOpenFailed)
            }
        } catch {
            await replacementPublication?.close()
            presentationError = presentationError ?? .comicArchiveOpenFailed
            return false
        }

        guard preferencesStore.save(updated, landscape: landscape, restoringDefaults: restoringDefaults) else {
            replacementNavigator.close()
            await replacementPublication?.close()
            return false
        }

        configure(replacementNavigator)
        openedPublication = replacementPublication
        navigator = replacementNavigator
        comfort?.attachGestures(to: replacementNavigator)
        comfort?.publishDevice()
        await keepPreferences(updated)
        pageIndex = replacementNavigator.currentPageIndex
        oldNavigator.delegate = nil
        oldNavigator.close()
        await oldPublication.close()
        return true
    }

    func preview(page index: Int) async -> UIImage? {
        guard let navigator, pages.indices.contains(index), !Task.isCancelled else { return nil }
        if let remoteSource {
            guard let data = try? await comicPageServer?.preview(source: remoteSource, pageIndex: Int32(index)),
                  !Task.isCancelled else { return nil }
            return try? await navigator.preview(index, remote: data.foundationData())
        }
        return try? await navigator.preview(index)
    }

    func goToPage(_ index: Int, guideID: UUID? = nil) async -> Bool {
        await navigationQueue.enqueue { [weak self] in
            guard let self, guideID == nil || self.guide?.id == guideID else { return false }
            return await self.executePageNavigation(index)
        }
    }

    private func executePageNavigation(_ index: Int) async -> Bool {
        guard pages.indices.contains(index), let navigator else { return false }
        let expected = pages[index]
        if pageIndex == expected.pageIndex { return true }
        guard await navigator.go(to: locator(for: expected), animated: guide == nil && preferences.comicPageTurnAnimation == "slide") else { return false }
        return true
    }

    var currentBookmarkActive: Bool {
        bookmarks.contains { $0.comicPageIndex == pageIndex }
    }

    func toggleCurrentBookmark() async {
        if guide == nil { navigator?.captureContinuousPosition() }
        guard let locator = navigator?.currentLocation,
              let match = pageLookup.pageReference(for: locator),
              Int(match.pageIndex) == pageIndex,
              let page = page(for: locator),
              let position = makePosition(page: page, locator: locator)?.position
        else {
            presentationError = .persistenceFailed
            return
        }
        bookmarkOwner?.toggle(
            id: match.bookmarkId, position: position,
            label: String(format: String(localized: "reader.comic.page.format"), locale: .current, pageIndex + 1)
        )
    }

    func goToBookmark(id: String) async -> Bool {
        guard let bookmark = bookmarkOwner?.bookmark(id: id),
              let exact = try? ReadiumSwiftLocatorMapper().locator(from: bookmark.position.locator),
              let page = page(for: exact),
              let navigator,
              await navigator.go(to: locator(for: page, offset: exact.locations.progression ?? 0),
                                 animated: preferences.comicPageTurnAnimation == "slide"),
              navigator.currentPageIndex == page.pageIndex
        else { return false }
        if let area = ErmaoShared.ComicPageRegion.companion.fromFragments(fragments: exact.locations.fragments) {
            let preview = IosComicPageTarget(index: page.pageIndex, region: area)
            if activeControlPanel == .bookmarks {
                pendingBookmarkPreview = preview
            } else {
                pageTarget = preview
            }
        }
        dismissRemoteProgressNotice()
        return true
    }

    func showControls() { controlsVisible = true }
    func dismissPresentationError() { presentationError = nil }
    func enterBackground() async {
        comfort?.suspend()
        pause()
        if guide == nil { navigator?.captureContinuousPosition() }
        phase = .background
        discardCover()
        await flushProgress()
        try? await progressStore.retryPendingUpload()
        try? await progressStore.awaitPendingUpload()
    }

    func becomeActive() {
        comfort?.restoreReadingBrightness()
        if phase == .background { phase = .reading }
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

    func close() async throws {
        comfort?.close()
        stop()
        pendingBookmarkPreview = nil
        pageTarget = nil
        delivery?.present(indices: [])
        guard phase != .closed else { return }
        if guide == nil { navigator?.captureContinuousPosition() }
        phase = .closing
        guide = nil
        discardCover()
        bookmarkOwner?.close()
        await progressCapture.flush(waitForSynchronization: false)
        try? await progressStore.retryPendingUpload()
        try? await progressStore.awaitPendingUpload()
        if imageBook == nil { progressCoordination?.close() }
        navigator?.delegate = nil
        navigator?.close()
        navigator = nil
        await openedPublication?.close()
        openedPublication = nil
        phase = .closed
    }

    func flushProgress(waitForSynchronization: Bool = true) async {
        await progressCapture.flush(waitForSynchronization: waitForSynchronization)
    }

    private func restorePage() async throws -> (IosCbzPage?, ErmaoShared.ReaderProgressSnapshotV5?, Double) {
        if let imageBook { return (pages[imageBook.initialPage], nil, imageBook.initialOffset) }
        if let edge = initialTarget as? ErmaoShared.ReaderNavigationTargetVolumeEdge {
            return (edge.atEnd ? pages.last : pages.first, nil, edge.atEnd && scrolling ? 1 : 0)
        }
        if let initialTarget {
            guard let target = initialTarget as? ErmaoShared.ReaderNavigationTargetComic,
                  let page = pages.first(where: { $0.pageIndex == Int(target.pageIndex) && $0.resourceHref == target.resourceHref })
            else { throw IosReaderFailure(code: .locationRestoreFailed) }
            return (page, nil, 0)
        }
        let pending = (try? await progressStore.syncState())?.pending
        let opaque: ErmaoShared.ReaderOpaqueLocator?
        var restoredSnapshot: ErmaoShared.ReaderProgressSnapshotV5?
        if let pending, pending.resourceId == resourceID {
            opaque = pending.position.locator
        } else if let remoteSnapshot {
            opaque = remoteSnapshot.position.locator
            restoredSnapshot = remoteSnapshot
        } else if progressCoordination == nil || progressCoordination?.allowsConfirmedLocalRestore == true {
            opaque = try? await progressStore.load(resourceId: resourceID)?.position.locator
        } else {
            opaque = nil
        }
        guard let opaque else { return (nil, nil, 0) }
        guard let locator = try? ReadiumSwiftLocatorMapper().locator(from: opaque),
              let page = page(for: locator)
        else { throw IosReaderFailure(code: .locationRestoreFailed) }
        return (page, restoredSnapshot, locator.locations.progression ?? 0)
    }

    private func locator(for page: IosCbzPage, offset: Double = 0) -> Locator {
        Locator(
            href: AnyURL(string: page.resourceHref)!,
            mediaType: MediaType(page.mediaType)!,
            title: String(page.pageIndex + 1),
            locations: Locator.Locations(
                progression: offset,
                totalProgression: pages.count <= 1 ? 1 : Double(page.pageIndex) / Double(pages.count - 1),
                position: page.pageIndex + 1,
                otherLocations: pageLookup.chapterLocation(for: page)
            )
        )
    }

    private func page(for locator: Locator) -> IosCbzPage? {
        guard let match = pageLookup.pageReference(for: locator) else { return nil }
        let index = Int(match.pageIndex)
        guard pages.indices.contains(index), pages[index].pageIndex == index else { return nil }
        return pages[index]
    }

    private func discardCover() {
        coverTask?.cancel()
        coverTask = nil
        nextCover = nil
    }

    private func prepareNextCover() {
        guard phase == .reading, !switchingVolume, let prepareCover,
              let next = volumes?.coverCandidate(pageIndex: Int32(pageIndex), pageCount: Int32(pages.count))
        else { discardCover(); return }
        let variant = ErmaoShared.ReaderComicImageVariant.entries.first {
            $0.wireValue == preferences.comicImageVariant
        } ?? .original
        if nextCover?.request.resourceId == next.resourceId, nextCover?.variant == variant { return }
        discardCover()
        let (cover, task) = prepareCover(next.resourceId, variant)
        nextCover = cover
        coverTask = task
    }

    private func locationChanged(_ locator: Locator, preload: Bool = true) {
        guard let page = page(for: locator) else {
            presentationError = .engineError
            return
        }
        pageIndex = page.pageIndex
        if let guide, guide.page != pageIndex {
            self.guide = IosComicGuide(page: pageIndex, index: 0)
        }
        if preload { prepareNextCover() }
        progressCapture.record { [weak self] synchronize in
            guard let self else { return true }
            do {
                try await self.persistPage(locator, waitForSynchronization: synchronize)
                return true
            } catch {
                self.presentationError = .persistenceFailed
                return false
            }
        }
    }

    private func persistPage(_ locator: Locator, waitForSynchronization: Bool) async throws {
        guard phase == .reading || phase == .background || phase == .closing,
              let page = page(for: locator)
        else { return }
        guard let position = makePosition(page: page, locator: locator) else { return }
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

    private func makePosition(
        page: IosCbzPage,
        locator: Locator
    ) -> ErmaoShared.ReaderPositionLocalState? {
        let timestamp = Int64(Date().timeIntervalSince1970 * 1_000)
        let totalProgression = min(1, max(0, locator.locations.totalProgression
            ?? (pages.count <= 1 ? 1 : Double(page.pageIndex) / Double(pages.count - 1))))
        guard let opaque = try? ReadiumSwiftLocatorMapper().opaqueLocator(from: locator) else { return nil }
        let presentation = ErmaoShared.ReaderPositionPresentation(
            displayPercent: totalProgression * 100,
            totalProgression: totalProgression,
            currentHref: locator.href.normalized.string,
            chapter: nil,
            page: ErmaoShared.ReaderPagePresentation(
                number: Int32(page.pageIndex + 1),
                total: KotlinInt(int: Int32(pages.count))
            ),
            playback: nil
        )
        return ErmaoShared.ReaderPositionLocalState(
            resourceId: resourceID,
            clientId: deviceIdentity.stableDeviceId(),
            capturedAtEpochMillis: timestamp,
            position: ErmaoShared.ReaderPositionReport(locator: opaque, presentation: presentation)
        )
    }

    func dismissRemoteProgressNotice() {
        progressCoordination?.dismissRemoteNotice()
        setRemoteProgress(nil)
    }

    func goToRemoteProgress() async {
        guard let snapshot = remoteProgressSnapshot,
              let exact = try? ReadiumSwiftLocatorMapper().locator(from: snapshot.position.locator),
              let target = page(for: exact),
              let navigator
        else {
            remoteProgressActionFailed = true
            return
        }
        remoteProgressActionFailed = false
        guard await navigator.go(
            to: locator(for: target, offset: exact.locations.progression ?? 0),
            animated: preferences.comicPageTurnAnimation == "slide"
        ) else {
            remoteProgressActionFailed = true
            return
        }
        pageIndex = target.pageIndex
        let local = ErmaoShared.ReaderPositionLocalState(
            resourceId: resourceID,
            clientId: deviceIdentity.stableDeviceId(),
            capturedAtEpochMillis: snapshot.capturedAtEpochMillis,
            position: snapshot.position
        )
        await progressCapture.discardPending()
        do {
            try await progressCoordination?.acceptRemote(position: local, snapshot: snapshot)
        } catch {
            remoteProgressActionFailed = true
            return
        }
        setRemoteProgress(nil)
    }

    private func setRemoteProgress(_ snapshot: ErmaoShared.ReaderProgressSnapshotV5?) {
        remoteProgressSnapshot = snapshot
        remoteProgressActionFailed = false
    }

    private func openRemotePublication(
        source: ErmaoShared.RemoteComicReaderSource,
        server: any ErmaoShared.ComicPageServerPort,
        preferences: IosReaderPreferences
    ) throws -> IosOpenedReadiumPublication {
        let variant = ErmaoShared.ReaderComicImageVariant.entries.first {
            $0.wireValue == preferences.comicImageVariant
        } ?? .original
        return try IosRemoteComicPublicationFactory().open(
            source: source,
            pages: pages,
            server: server,
            imageVariant: variant,
            onFailure: { [weak self] failure in
                guard let self, self.phase != .closing, self.phase != .closed else { return }
                if failure.code == .publicationChanged || failure.code == .unauthorized || failure.code == .forbidden {
                    self.navigator?.stopPageRequests()
                    self.phase = .failed(failure.code)
                }
            }
        )
    }
}

extension IosComicReaderSession: IosComicNavigatorDelegate {
    func comicNavigator(_ navigator: IosComicNavigatorViewController, locationDidChange locator: Locator) {
        locationChanged(locator)
    }

    func comicNavigator(_ navigator: IosComicNavigatorViewController, didFail error: Error) {
        presentationError = presentationError ?? .comicArchiveOpenFailed
    }

    func comicNavigator(_ navigator: IosComicNavigatorViewController, didTapAt point: CGPoint) {
        guard activeControlPanel == nil, pageTarget == nil else { return }
        if auto == .running { pause(); return }
        handleTap(point, in: navigator.view.bounds.size)
    }

    func handleTap(_ point: CGPoint, in size: CGSize) {
        if guide == nil, comfort?.handleZone(x: point.x / max(1, size.width), y: point.y / max(1, size.height)) == true { return }
        let action = tapAction(x: point.x / max(1, size.width), y: point.y / max(1, size.height))
        switch action {
        case "next" where guide != nil: stepGuide(forward: true)
        case "previous" where guide != nil: stepGuide(forward: false)
        case "next": Task { await goNext() }
        case "previous": Task { await goPrevious() }
        default: controlsVisible.toggle()
        }
    }

    func isMenuTap(x: CGFloat, y: CGFloat) -> Bool {
        guard controlReady, activeControlPanel == nil, pageTarget == nil, guide == nil, auto != .running else { return false }
        if let binding = comfort?.zoneAction(x: x, y: y) { return binding == "menu" }
        return tapAction(x: x, y: y) == "controls"
    }

    private func tapAction(x: CGFloat, y: CGFloat) -> String {
        ErmaoShared.ComicTapZones.shared.action(
            x: Double(x), y: Double(y),
            layout: preferences.comicTapLayout, zones: preferences.tapZones.rawValue, rtl: preferences.comicDirection == .rtl,
            vertical: preferences.comicFlow == .paginated && preferences.comicVerticalPaging
        )
    }

    func comicNavigator(_ navigator: IosComicNavigatorViewController, didRequest navigation: IosComicNavigationRequest) {
        pause()
        switch navigation {
        case .guide(let index, let point): beginGuide(page: index, point: point)
        case .tools(let index): openTools(index: index)
        case .jump:
            guard activeControlPanel == nil, pageTarget == nil else { return }
            openTools(jump: true)
        case .escape:
            if guide != nil, activeControlPanel == nil, pageTarget == nil { endGuide(); return }
            activeControlPanel = nil
            controlsVisible = true
        case .previous:
            guard activeControlPanel == nil, preferences.keyboardPageTurn else { return }
            Task { await goPrevious() }
        case .next:
            guard activeControlPanel == nil, preferences.keyboardPageTurn else { return }
            Task { await goNext() }
        }
    }
}
