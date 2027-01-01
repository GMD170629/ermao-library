import UIKit
@preconcurrency import ErmaoShared

extension IosReaderPreferences {
    /// Resolve only the copy handed to the renderer. The saved setting remains "auto".
    func renderingPdf(systemDark: Bool) -> ReaderPdfPreferences? {
        guard let stored = sharedPreferences else { return nil }
        let theme = stored.appearance.resolvedTheme(systemDark: systemDark)
        let paper = ErmaoShared.PublicKt.effectivePdfPaper(paper: stored.pdf.paper, theme: theme)
        return paper == stored.pdf.paper ? stored.pdf : stored.pdf.rendering(paper: paper)
    }
}

@MainActor
final class IosPdfReaderSession: NSObject, ObservableObject {
    private let navigationQueue = IosReaderNavigationQueue()

    @Published private(set) var phase: IosReaderSessionPhase = .opening
    @Published private(set) var navigator: IosPdfiumNavigatorViewController?
    @Published private(set) var pageIndex = 0
    struct Visit {
        let page: Int
        let focus: CGPoint?
        let fit: IosPdfFit
        let zoom: Double
    }
    @Published private(set) var returnVisit: Visit?
    @Published private(set) var presentationError: IosReaderFailureCode?
    @Published private(set) var remoteProgressSnapshot: ErmaoShared.ReaderProgressSnapshotV5?
    @Published private(set) var remoteProgressActionFailed = false
    @Published private(set) var tableOfContents: [IosReaderTocEntry] = []
    @Published var controlsVisible = false {
        didSet { if controlsVisible { pause() } }
    }
    @Published private(set) var textTools: IosReaderTextTools?
    @Published var selectedText: IosPdfSelection?
    @Published var textSheet: IosPdfTextSheet?
    @Published var auto: IosReaderComfort.Auto = .off
    private var automaticScroll: Bool?
    @Published var autoPanel = false
    let turnClock = ErmaoShared.ComicTurnClock()
    let textEdition: String?
    let speech: IosPdfSpeech?
    private let noteAuthor: String?
    private let initialNoteID: String?
    private var noteLaunch: Task<Void, Never>?
    var textDrag: IosPdfTextDrag?
    var textTask: Task<Void, Never>?
    var noteMarks: [Int: [IosPdfMark]] = [:]
    var searchMarks: [Int: [IosPdfMark]] = [:]
    var focusMarks: [Int: [IosPdfMark]] = [:]
    @Published var activeControlPanel: IosReaderPanel?
    private(set) var comfort: IosReaderComfort?
    @Published private(set) var preferences: IosReaderPreferences
    @Published private(set) var systemDark = false

    let resourceID: String
    let displayTitle: String
    @Published private(set) var canonicalPageCount: Int
    private let pageHints: [ErmaoShared.ReaderPdfPage]
    private(set) var bookmarkOwner: IosReaderBookmarks?
    let quickActionFeedback = OperationFeedbackPresenter()
    private let bookmarkStore: IosReaderBookmarkStore
    private let bookmarkSyncPort: ErmaoShared.ReaderBookmarkSyncPort?
    private let bookmarkSyncTarget: ErmaoShared.ReaderBookmarkSyncTarget?
    private let remoteSource: ErmaoShared.RemoteByteRangeReaderSource?
    private let rangeCache: ErmaoShared.PdfRangeMemory?
    private let rangeServer: (any ErmaoShared.PdfRangeServerPort)?
    private let remoteDescriptor: ErmaoShared.DownloadDescriptor?
    private let pdfiumMaterializer: IosPdfiumDownloadMaterializer?
    private let preferencesStore: IosReaderPreferencesStore

    private let managedStore: IosManagedPublicationStore
    private let progressStore: any ErmaoShared.ReaderPositionSyncingStore
    private let progressCoordination: IosReaderProgressSessionCoordination?
    private let initialTarget: (any ErmaoShared.ReaderNavigationTarget)?
    private(set) var pendingLaunchTargetPayload: String?
    private let remoteSnapshot: ErmaoShared.ReaderProgressSnapshotV5?
    private let namespaceKey: String
    private let bookID: String
    private let publishProgressUpdate: @MainActor (ErmaoShared.ReaderProgressPresentationUpdate) -> Void
    private let deviceIdentity: IosReaderDeviceIdentity
    private let progressCapture = IosReaderProgressCapture()
    private var didOpen = false
    private var automaticGeneration = 0
    private var turningAutomatically = false

    func cancelAutomaticTurn() {
        automaticGeneration += 1
        guard turningAutomatically else { return }
        navigator?.cancelPageTurn()
        pendingLaunchTargetPayload = nil
    }

    init(
        resourceID: String,
        displayTitle: String,
        pageCountHint: Int?,
        pageHints: [ErmaoShared.ReaderPdfPage],
        textEdition: String? = nil,
        noteAuthor: String? = nil,
        initialNoteID: String? = nil,
        speechSession: TtsSession? = nil,
        bookmarkStore: IosReaderBookmarkStore,
        bookmarkSyncPort: ErmaoShared.ReaderBookmarkSyncPort?,
        bookmarkSyncTarget: ErmaoShared.ReaderBookmarkSyncTarget?,
        preferences: IosReaderPreferences,
        preferencesStore: IosReaderPreferencesStore,
        remoteSource: ErmaoShared.RemoteByteRangeReaderSource? = nil,
        rangeCache: ErmaoShared.PdfRangeMemory? = nil,
        rangeServer: (any ErmaoShared.PdfRangeServerPort)? = nil,
        remoteDescriptor: ErmaoShared.DownloadDescriptor? = nil,
        pdfiumMaterializer: IosPdfiumDownloadMaterializer? = nil,
        managedStore: IosManagedPublicationStore,
        progressStore: any ErmaoShared.ReaderPositionSyncingStore,
        progressCoordination: IosReaderProgressSessionCoordination? = nil,
        remoteSnapshot: ErmaoShared.ReaderProgressSnapshotV5?,
        initialTarget: (any ErmaoShared.ReaderNavigationTarget)? = nil,
        namespaceKey: String,
        bookID: String,
        publishProgressUpdate: @escaping @MainActor (ErmaoShared.ReaderProgressPresentationUpdate) -> Void,
        deviceIdentity: IosReaderDeviceIdentity
    ) {
        self.resourceID = resourceID
        self.displayTitle = displayTitle
        canonicalPageCount = max(1, pageCountHint ?? 1)
        self.pageHints = pageHints
        self.textEdition = textEdition
        self.noteAuthor = noteAuthor
        self.initialNoteID = initialNoteID
        self.speech = speechSession.map { IosPdfSpeech(session: $0) }
        self.bookmarkStore = bookmarkStore
        self.bookmarkSyncPort = bookmarkSyncPort
        self.bookmarkSyncTarget = bookmarkSyncTarget
        self.preferences = preferences
        self.preferencesStore = preferencesStore
        self.remoteSource = remoteSource
        self.rangeCache = rangeCache
        self.rangeServer = rangeServer
        self.remoteDescriptor = remoteDescriptor
        self.pdfiumMaterializer = pdfiumMaterializer
        self.managedStore = managedStore
        self.progressStore = progressStore
        self.progressCoordination = progressCoordination
        self.remoteSnapshot = remoteSnapshot
        self.initialTarget = initialTarget
        pendingLaunchTargetPayload = initialTarget.map { ErmaoShared.PublicKt.encodeReaderLaunchTarget(target: $0) }
        self.namespaceKey = namespaceKey
        self.bookID = bookID
        self.publishProgressUpdate = publishProgressUpdate
        self.deviceIdentity = deviceIdentity
        super.init()
        if let initial = preferences.sharedPreferences {
            comfort = IosReaderComfort(reader: self, initial: initial, store: preferencesStore,
                                       port: bookmarkSyncPort?.preferences, clientId: deviceIdentity.stableDeviceId(), bookID: bookID)
        }
    }

    var pageLabel: String { "\(pageIndex + 1) / \(canonicalPageCount)" }
    var progress: Double {
        canonicalPageCount <= 1 ? 1 : Double(pageIndex) / Double(canonicalPageCount - 1)
    }

    func open() async {
        guard !didOpen else { return }
        didOpen = true
        do {
            let document: IosPdfiumDocument
            if let remoteSource {
                guard let rangeCache, let rangeServer else {
                    throw IosReaderFailure(code: .engineError)
                }
                document = try await IosPdfiumDocument.open(
                    source: remoteSource,
                    cache: rangeCache,
                    server: rangeServer,
                    descriptor: remoteDescriptor,
                    materializer: pdfiumMaterializer
                )
            } else {
                let managed = try await managedStore.resolve(
                    resourceID: resourceID,
                    namespace: namespaceKey
                )
                guard managed.sourceFormat == .pdf else {
                    throw IosReaderFailure(code: .corruptFile)
                }
                document = try await IosPdfiumDocument.open(publication: managed)
            }
            try await finishOpening(document: document)
        } catch let failure as IosReaderFailure {
            releaseRuntime()
            phase = .failed(failure.code)
        } catch {
            releaseRuntime()
            phase = .failed(.engineError)
        }
    }

    func goPrevious() async {
        interruptReading()
        if scrolling { navigator?.turnScreen(forward: false) }
        else { _ = await goToPage(pageIndex - 1) }
    }

    func goNext() async {
        interruptReading()
        if scrolling { navigator?.turnScreen(forward: true) }
        else { _ = await goToPage(pageIndex + 1) }
    }

    func goToPage(_ index: Int, rememberOrigin: Bool = false, automatic: Bool = false) async -> Bool {
        if !automatic { interruptReading() }
        let generation = automaticGeneration
        return await navigationQueue.enqueue { [weak self] in
            guard let self, !automatic || (generation == automaticGeneration && phase == .reading &&
                (auto == .running || speech?.active == true)) else { return false }
            turningAutomatically = automatic
            defer { turningAutomatically = false }
            let origin = Visit(page: pageIndex, focus: navigator?.selectedFocus, fit: preferences.pdfFit, zoom: preferences.pdfZoom)
            guard await self.executePageNavigation(index) else { return false }
            if rememberOrigin, index != origin.page { returnVisit = origin }
            return true
        }
    }

    func returnToVisit() async -> Bool {
        interruptReading()
        return await navigationQueue.enqueue { [weak self] in
            guard let self, let target = returnVisit, await executePageNavigation(target.page) else { return false }
            var restored = preferences
            restored.pdfFit = target.fit
            restored.pdfZoom = target.zoom
            if restored != preferences, !(await applyPreferences(restored)) { return false }
            navigator?.restoreFocus(target.focus)
            returnVisit = nil
            return true
        }
    }

    var hasOutline: Bool {
        pageHints.contains { $0.pageIndex < canonicalPageCount && $0.title != String($0.pageIndex + 1) }
    }

    func preview(page: Int) async -> UIImage? {
        guard let navigator, (0..<canonicalPageCount).contains(page) else { return nil }
        return await navigator.preview(page: page)
    }

    private func executePageNavigation(_ index: Int) async -> Bool {
        guard index >= 0, index < canonicalPageCount else { return false }
        pendingLaunchTargetPayload = ErmaoShared.PublicKt.encodeReaderLaunchTarget(target: ErmaoShared.ReaderNavigationTargetPdf(pageIndex: Int32(index)))
        if pageIndex == index {
            guard let navigator, await navigator.ensureCurrentPageRendered() else { return false }
            pendingLaunchTargetPayload = nil
            return true
        }
        guard let navigator else { return false }
        guard await navigator.goToPage(index) else { return false }
        pendingLaunchTargetPayload = nil
        return true
    }

    func goToTOCEntry(_ entry: IosReaderTocEntry) async -> Bool {
        guard let index = entry.pdfPageIndex, (0..<canonicalPageCount).contains(index) else { return false }
        return await goToPage(index, rememberOrigin: true)
    }

    var currentBookmarkActive: Bool { bookmarks.contains { $0.pdfPageIndex == pageIndex } }

    static func pageNumber(_ index: Int) -> String {
        String(format: String(localized: "reader.page.number.format"), locale: .current, index + 1)
    }

    func pageTitle(_ index: Int) -> String? {
        pageHints.first { $0.pageIndex == index && $0.title != String(index + 1) }?.title
    }

    func entryLabel(_ entry: IosReaderTocEntry) -> String {
        guard let index = entry.pdfPageIndex else { return entry.title }
        let page = Self.pageNumber(index)
        return entry.title == String(index + 1) || entry.title == page ? page : "\(entry.title) · \(page)"
    }

    func filteredContents(_ query: String) -> [IosReaderTocEntry] {
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return tableOfContents }
        if let number = Int(text), (1...canonicalPageCount).contains(number) {
            let pages = tableOfContents.filter { $0.pdfPageIndex == number - 1 }
            if !pages.isEmpty { return pages }
            // An explicit page number can address a page between two outline entries.
            return [IosReaderTocEntry(id: "pdf:target:\(number)", title: Self.pageNumber(number - 1),
                                      href: nil, depth: 0, pdfPageIndex: number - 1)]
        }
        return tableOfContents.filter { $0.title.localizedCaseInsensitiveContains(text) }
    }

    func matches(_ mark: IosReaderBookmarkRecord, query: String) -> Bool {
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.isEmpty || mark.label.localizedCaseInsensitiveContains(text) { return true }
        guard let page = mark.pdfPageIndex else { return false }
        return Int(text) == page + 1 || pageHints.contains {
            $0.pageIndex == page && $0.title.localizedCaseInsensitiveContains(text)
        }
    }

    func toggleCurrentBookmark() async {
        guard controlReady, let owner = bookmarkOwner, let position = makePosition(index: pageIndex)?.position else { return }
        let current = owner.pdfBookmarkAt(position)
        let id = current?.id ?? ErmaoShared.PublicKt.pdfBookmarkId(pageIndex: Int32(pageIndex))
        owner.toggle(id: id, position: position, label: pageTitle(pageIndex) ?? Self.pageNumber(pageIndex),
                     feedback: quickActionFeedback)
    }

    func removeBookmark(id: String) {
        bookmarkOwner?.remove(id: id, feedback: quickActionFeedback)
    }

    func goToBookmark(id: String) async -> Bool {
        guard let position = bookmarkOwner?.bookmark(id: id)?.position,
              let index = pageIndex(from: position.locator) else { return false }
        return await goToPage(index, rememberOrigin: true)
    }

    func refreshSystemAppearance(_ style: UIUserInterfaceStyle) {
        let dark = style == .dark
        guard dark != systemDark else { return }
        systemDark = dark
        guard preferences.themeMode == .system, preferences.pdfPaper == .auto,
              let layout = preferences.renderedForAutoRead(.pdf, scrolling: automaticScroll).renderingPdf(systemDark: dark) else { return }
        navigator?.apply(layout)
    }

    func applyPreferences(_ updated: IosReaderPreferences) async -> Bool {
        let previous = preferences
        guard canApplyControlPreferences(updated) else { return false }
        if let navigator, updated.pdfCropMargins == .auto {
            guard await navigator.prepareAutoCrop(), self.navigator === navigator,
                  preferences == previous else { return false }
        }
        let manualChange = previous.pdfFlow != updated.pdfFlow
        guard let layout = updated.renderedForAutoRead(.pdf, scrolling: manualChange ? nil : automaticScroll).renderingPdf(systemDark: systemDark),
              preferencesStore.save(updated) else { return false }
        if manualChange { stop() }
        preferences = updated
        comfort?.publishDevice()
        navigator?.apply(layout)
        return true
    }

    private func zoomChanged(_ layout: ReaderPdfPreferences) -> Bool {
        var updated = preferences
        updated.pdfZoom = layout.zoom
        updated.pdfFit = layout.fit == ReaderPdfFit.width ? .width : .page
        guard updated != preferences else { return true }
        guard preferencesStore.save(updated) else {
            presentationError = .persistenceFailed
            return false
        }
        preferences = updated
        comfort?.publishDevice()
        return true
    }

    func showControls() { controlsVisible = true }
    func dismissPresentationError() { presentationError = nil }
    func enterBackground() async {
        comfort?.suspend()
        guard phase == .reading else { return }
        interruptReading()
        speech?.stop()
        textTools?.cancelSearch()
        navigator?.saveViewport()
        phase = .background
        await flushProgress()
        try? await progressStore.retryPendingUpload()
        try? await progressStore.awaitPendingUpload()
    }

    func becomeActive() {
        comfort?.restoreReadingBrightness()
        if phase == .background { phase = .reading }
        guard phase == .reading else { return }
        textTools?.retryIfNeeded()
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
        guard phase != .closed, phase != .closing else { return }
        let restoreFailed = phase == .failed(.locationRestoreFailed)
        phase = .closing
        quickActionFeedback.clear()
        bookmarkOwner?.close()
        navigator?.saveViewport()
        releaseRuntime()
        if !restoreFailed {
            await progressCapture.flush(waitForSynchronization: false)
            try? await progressStore.retryPendingUpload()
            try? await progressStore.awaitPendingUpload()
        }
        progressCoordination?.close()
        phase = .closed
    }

    func flushProgress() async {
        await progressCapture.flush()
    }

    private func restorePage() async throws -> Int? {
        if let initialTarget {
            guard let target = initialTarget as? ErmaoShared.ReaderNavigationTargetPdf,
                  (0 ..< canonicalPageCount).contains(Int(target.pageIndex))
            else { throw IosReaderFailure(code: .locationRestoreFailed) }
            return Int(target.pageIndex)
        }
        let locator: ErmaoShared.ReaderOpaqueLocator?
        do {
            if let pending = try await progressStore.syncState().pending, pending.resourceId == resourceID {
                locator = pending.position.locator
            } else if let remoteSnapshot {
                locator = remoteSnapshot.position.locator
            } else if progressCoordination == nil || progressCoordination?.allowsConfirmedLocalRestore == true {
                locator = try await progressStore.load(resourceId: resourceID)?.position.locator
            } else {
                locator = nil
            }
        } catch {
            throw IosReaderFailure(code: .persistenceFailed, underlyingError: error as NSError)
        }
        guard let locator else { return nil }
        guard let index = pageIndex(from: locator),
              (0 ..< canonicalPageCount).contains(index)
        else { throw IosReaderFailure(code: .locationRestoreFailed) }
        return index
    }

    private func persistPage(_ index: Int, waitForSynchronization: Bool) async throws {
        guard phase == .reading || phase == .background || phase == .closing
        else { return }
        guard let position = makePosition(index: index) else { return }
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

    func makePosition(index: Int) -> ErmaoShared.ReaderPositionLocalState? {
        guard (0 ..< canonicalPageCount).contains(index) else { return nil }
        let timestamp = Int64(Date().timeIntervalSince1970 * 1_000)
        let totalProgression = canonicalPageCount <= 1
            ? 1
            : Double(index) / Double(canonicalPageCount - 1)
        let locatorObject: [String: Any] = [
            "href": "document.pdf",
            "type": "application/pdf",
            "locations": [
                "position": index + 1,
                "progression": totalProgression,
                "totalProgression": totalProgression,
            ],
        ]
        guard JSONSerialization.isValidJSONObject(locatorObject),
              let data = try? JSONSerialization.data(withJSONObject: locatorObject, options: [.sortedKeys]),
              let locatorJSON = String(data: data, encoding: .utf8),
              let locator = try? ErmaoShared.PublicKt.createReaderOpaqueLocator(payloadJson: locatorJSON)
        else { return nil }
        let presentation = ErmaoShared.ReaderPositionPresentation(
            displayPercent: totalProgression * 100,
            totalProgression: totalProgression,
            currentHref: "document.pdf",
            chapter: nil,
            page: ErmaoShared.ReaderPagePresentation(
                number: Int32(index + 1),
                total: KotlinInt(int: Int32(canonicalPageCount))
            ),
            playback: nil
        )
        return ErmaoShared.ReaderPositionLocalState(
            resourceId: resourceID,
            clientId: deviceIdentity.stableDeviceId(),
            capturedAtEpochMillis: timestamp,
            position: ErmaoShared.ReaderPositionReport(locator: locator, presentation: presentation)
        )
    }

    private struct PdfLocator: Decodable {
        struct Locations: Decodable { let position: Int32 }
        let href: String
        let type: String
        let locations: Locations
    }

    // Only the PDF adapter decodes PDFium's Locator. The presentation is never a navigation target.
    static func physicalPage(_ locator: ErmaoShared.ReaderOpaqueLocator, count: Int) -> KotlinInt? {
        guard let decoded = try? JSONDecoder().decode(PdfLocator.self, from: Data(locator.canonicalJson.utf8)),
              decoded.type == "application/pdf" else { return nil }
        return ErmaoShared.PublicKt.pdfLocatorPage(
            locatorHref: decoded.href, locatorPage: KotlinInt(int: decoded.locations.position),
            pageCount: Int32(count)
        )
    }

    private func pageIndex(from locator: ErmaoShared.ReaderOpaqueLocator) -> Int? {
        Self.physicalPage(locator, count: canonicalPageCount)?.intValue
    }

    private func releaseRuntime() {
        defer { rangeCache?.clear() }
        stop()
        interruptReading()
        speech?.stop()
        textSheet = nil
        noteLaunch?.cancel()
        textTools?.close()
        textTools = nil
        navigator?.close()
        navigator = nil
        tableOfContents = []
    }

    private func finishOpening(
        document: IosPdfiumDocument
    ) async throws {
        guard document.pageCount > 0 else {
            document.close()
            throw IosReaderFailure(code: .pdfInvalid)
        }
        var navigatorOwnsDocument = false
        defer {
            if !navigatorOwnsDocument { document.close() }
        }
        canonicalPageCount = document.pageCount
        tableOfContents = Self.contents(entries: pageHints, count: document.pageCount)
        let initialPage = try await restorePage() ?? 0
        try Task.checkCancellation()
        guard phase == .opening, let layout = preferences.renderingPdf(systemDark: systemDark) else {
            throw IosReaderFailure(code: .persistenceFailed)
        }
        let navigator = IosPdfiumNavigatorViewController(
            document: document, initialPageIndex: initialPage, preferences: layout,
            focus: initialTarget == nil ? preferencesStore.pdfFocus(page: initialPage) : nil
        )
        navigator.onZoom = { [weak self] in self?.zoomChanged($0) == true }
        navigator.onFocus = { [weak self] page, focus in
            self?.preferencesStore.savePdfFocus(page: page, point: focus)
        }
        navigator.onPageChanged = { [weak self] index in self?.pdfiumLocationChanged(index) }
        navigator.onFailure = { [weak self, weak navigator] failure in
            guard let self, let navigator, self.navigator === navigator,
                  phase == .reading || phase == .background else {
                return
            }
            if !failure.safeContext.isEmpty {
                let action = failure.safeContext["ruleId"].flatMap { ErmaoShared.PublicKt.readerSafetyRuleActionOrNull(ruleId: $0) }
                if action != "BLOCK_RESOURCE" {
                    activeControlPanel = nil
                    presentationError = nil
                    releaseRuntime()
                    phase = .failed(failure.code)
                    return
                }
            }
            presentationError = failure.code
        }
        navigator.onInteraction = { [weak self] in self?.interruptReading() }
        navigator.onTextPress = { [weak self] state, page, point in self?.textPress(state, page: page, point: point) }
        navigator.onNote = { [weak self] id in self?.textTools?.edit(id) }
        navigator.onTapFraction = { [weak self] x, y in
            guard let self else { return }
            let action = self.inputBindings.tap(x: Double(x), y: Double(y))
            Task { await self.performTap(action) }
        }
        navigator.onSwipe = { [weak self] command in self?.handleSwipe(command) }
        navigator.onEscape = { [weak self] in
            self?.activeControlPanel = nil
            self?.controlsVisible = true
        }
        self.navigator = navigator
        navigatorOwnsDocument = true
        progressCoordination?.noticeHandler = { [weak self] snapshot in
            self?.setRemoteProgress(snapshot)
        }
        pageIndex = initialPage
        phase = .reading
        comfort?.attachGestures(to: navigator)
        navigator.inputOwner = comfort
        comfort?.publishDevice()
        pendingLaunchTargetPayload = nil
        let count = canonicalPageCount
        let owner = IosReaderBookmarks(
            store: bookmarkStore, port: bookmarkSyncPort, target: bookmarkSyncTarget,
            resolvePdfPage: { Self.physicalPage($0.locator, count: count) }
        )
        bookmarkOwner = owner
        owner.changed = { [weak self] in self?.objectWillChange.send() }
        owner.storageFailed = { [weak self] in self?.presentationError = .persistenceFailed }
        owner.start()
        speech?.reader = self
        let tools = IosReaderTextTools(reader: self, edition: textEdition ?? "", title: displayTitle, bookID: bookID,
                                       author: noteAuthor, storage: bookmarkStore.notes, port: bookmarkSyncPort?.notes)
        textTools = tools
        tools.bind()
        if let initialNoteID {
            noteLaunch = Task { [weak tools] in await tools?.openNote(initialNoteID) }
        }
        progressCoordination?.bookmarksRefresh = { [weak owner, weak tools] in
            owner?.refresh()
            tools?.retryIfNeeded()
        }
        await beginProgressSynchronization()
    }

    private func beginProgressSynchronization() async {
        if remoteSource == nil {
            progressCoordination?.beginDeferredSynchronization()
        } else {
            await progressCoordination?.checkForRemoteProgress()
        }
    }

    static func contents(entries: [ErmaoShared.ReaderPdfPage], count: Int) -> [IosReaderTocEntry] {
        ErmaoShared.PublicKt.pdfTableOfContents(entries: entries, pageCount: Int32(count)).enumerated().map { ordinal, page in
            IosReaderTocEntry(id: "pdf:\(page.pageIndex):\(ordinal)", title: page.title,
                              href: "pdf-page:\(page.pageIndex)", depth: 0, pdfPageIndex: Int(page.pageIndex))
        }
    }

    private func pdfiumLocationChanged(_ index: Int) {
        guard phase == .reading || phase == .background else { return }
        guard (0 ..< canonicalPageCount).contains(index) else {
            presentationError = .pdfPageLoadFailed
            return
        }
        guard index != pageIndex else { return }
        pageIndex = index
        progressCapture.record { [weak self] synchronize in
            guard let self else { return true }
            do {
                try await self.persistPage(index, waitForSynchronization: synchronize)
                return true
            } catch {
                self.presentationError = .persistenceFailed
                return false
            }
        }
    }

    func dismissRemoteProgressNotice() {
        progressCoordination?.dismissRemoteNotice()
        setRemoteProgress(nil)
    }

    func goToRemoteProgress() async {
        interruptReading()
        guard let snapshot = remoteProgressSnapshot,
              let target = pageIndex(from: snapshot.position.locator),
              (0 ..< canonicalPageCount).contains(target),
              let navigator
        else {
            remoteProgressActionFailed = true
            return
        }
        remoteProgressActionFailed = false
        guard await navigator.goToPage(target) else {
            remoteProgressActionFailed = true
            return
        }
        pageIndex = target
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

    private func handleSwipe(_ command: IosPdfSwipeDirection) {
        guard activeControlPanel == nil, preferences.swipePageTurn else { return }
        switch command {
        case .previous:
            Task { await goPrevious() }
        case .next:
            Task { await goNext() }
        }
    }
}

enum IosPdfPositionPolicy {
    static func accepts(pageProgression: Double) -> Bool {
        pageProgression == 0
    }
}

extension IosPdfReaderSession: ReaderAutoOwner {
    var scrolling: Bool { automaticScroll ?? (preferences.pdfFlow == .continuous) }
    var speaking: Bool { speech?.starting == true || speech?.state == .playing }
    var speed: Double { Double(preferences.pdfScrollSpeed) }
    var speedRange: ClosedRange<Double> {
        let setting = ReaderSettingsCatalog.shared.settings.first { $0.id == "pdfScrollSpeed" }!
        return setting.minimum ... setting.maximum
    }
    var seconds: Double { Double(preferences.pdfTurnSeconds) }
    var remaining: TimeInterval { Double(turnClock.remainingMs(seconds: Int32(preferences.pdfTurnSeconds))) / 1000 }

    func configureAuto(scroll: Bool, interval: Double, rate: Double) async -> Bool {
        guard phase == .reading, !speaking else { return false }
        guard let updated = preferences.automaticTiming(.pdf, seconds: interval, speed: rate) else { return false }
        let reset = scrolling != scroll || seconds != interval
        if updated != preferences, !(await applyControlPreferences(updated)) { return false }
        guard !Task.isCancelled, phase == .reading, !speaking else { return false }
        if reset { turnClock.reset() }
        showAutomaticLayout(scroll)
        start()
        return true
    }

    private func showAutomaticLayout(_ scroll: Bool?) {
        let previous = scrolling
        automaticScroll = scroll
        guard previous != scrolling, let layout = preferences.renderedForAutoRead(.pdf, scrolling: scroll)
            .renderingPdf(systemDark: systemDark) else { return }
        navigator?.apply(layout)
    }

    func start() {
        guard phase == .reading, !speaking else { return }
        if speech?.state == .paused { focusNote([], page: pageIndex) }
        activeControlPanel = nil
        controlsVisible = false
        autoPanel = false
        auto = .running
    }

    func pause() {
        guard auto == .running else { return }
        cancelAutomaticTurn()
        turnClock.pause()
        navigator?.saveViewport(userMoved: true)
        auto = .paused
    }

    func stop() {
        if auto == .running { cancelAutomaticTurn(); navigator?.saveViewport(userMoved: true) }
        turnClock.reset()
        auto = .off
        showAutomaticLayout(nil)
    }

    func runAutomatic() async {
        await runPageTimer(clock: turnClock) {
            guard phase == .reading, let navigator else { return nil }
            if navigator.currentPageFailed { stop(); return nil }
            return navigator.readyForAutomaticReading ? pageIndex : nil
        } advance: { distance in
            if let distance { return navigator?.scrollAutomatically(distance: distance) == true }
            return await goToPage(pageIndex + 1, automatic: true)
        }
    }
}
