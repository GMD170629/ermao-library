import Foundation
import XCTest
import UIKit
import UIKit.UIGestureRecognizerSubclass
@preconcurrency import ErmaoShared
#if canImport(ShukuPdfium)
@preconcurrency import ShukuPdfium
#endif
@testable import ErmaoLibrary

final class PdfReaderTests: XCTestCase {
    override func setUp() {
        super.setUp()
        #if targetEnvironment(simulator)
        XCTFail("iOS Reader tests must run on a connected physical device, never Simulator.")
        #endif
    }

    @MainActor
    func testPdfPhysicalTargetsAndInvalidLocators() throws {
        func index(_ json: String) throws -> Int? {
            let locator = try ErmaoShared.PublicKt.createReaderOpaqueLocator(payloadJson: json)
            return IosPdfReaderSession.physicalPage(locator, count: 5)?.intValue
        }
        XCTAssertEqual(try index(#"{"href":"publication.pdf#page=2","type":"application/pdf","locations":{"position":3}}"#), 2)
        XCTAssertEqual(try index(#"{"href":"document.pdf","type":"application/pdf","locations":{"position":5}}"#), 4)
        for invalid in ["false", "0", "1.1", "6", #""2""#] {
            XCTAssertNil(try index(#"{"href":"document.pdf","type":"application/pdf","locations":{"position":\#(invalid)}}"#))
        }
        XCTAssertNil(try index(#"{"href":"document.pdf","type":"text/html","locations":{"position":1}}"#))
        XCTAssertNil(try index(#"{"href":"other.pdf","type":"application/pdf","locations":{"position":1}}"#))
        XCTAssertEqual(ErmaoShared.PublicKt.pdfPageAtProgress(progress: 0.625, pageCount: 5), 3)
        let entries = IosPdfReaderSession.contents(entries: [
            ReaderPdfPage(pageIndex: 2, title: "Title"),
            ReaderPdfPage(pageIndex: 2, title: "Subtitle"),
            ReaderPdfPage(pageIndex: 8, title: "Out of range")
        ], count: 5)
        XCTAssertEqual(entries.compactMap(\.pdfPageIndex), [2, 2])
        XCTAssertEqual(Set(entries.map(\.id)).count, 2)
        XCTAssertEqual(IosPdfReaderSession.contents(entries: [], count: 2).compactMap(\.pdfPageIndex), [0, 1])
    }

    func testAutoPaperFollowsTheEffectiveThemeWithoutChangingTheChoice() throws {
        var prefs = IosReaderPreferences()
        XCTAssertEqual(prefs.pdfPaper, .auto)
        for theme in IosReaderTheme.allCases {
            prefs.theme = theme
            let expected = theme == .night || theme == .black ? ReaderPdfPaper.dark : ReaderPdfPaper.original
            XCTAssertEqual(prefs.renderingPdf(systemDark: false)?.paper, expected)
            XCTAssertEqual(prefs.renderingPdf(systemDark: true)?.paper, expected)
        }
        prefs.themeMode = .system
        XCTAssertEqual(prefs.renderingPdf(systemDark: false)?.paper, ReaderPdfPaper.original)
        XCTAssertEqual(prefs.renderingPdf(systemDark: true)?.paper, ReaderPdfPaper.dark)
        XCTAssertEqual(try IosReaderPreferences(canonicalJSON: prefs.canonicalJSON()).pdfPaper, .auto)
        for color in [IosPdfPaper.original, .warm, .dark] {
            prefs.pdfPaper = color
            XCTAssertEqual(prefs.renderingPdf(systemDark: true)?.paper.wireValue, color.rawValue)
            XCTAssertEqual(prefs.renderingPdf(systemDark: false)?.paper.wireValue, color.rawValue)
        }
        let picker = try XCTUnwrap(ReaderSettingsCatalog.shared.settings.first { $0.id == "pdfPaper" })
        XCTAssertEqual(picker.options.map(\.value), ["auto", "original", "warm", "dark"])
    }

    func testPdfCropRotationAndViewportFocusAreLocalToTheSource() throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        func open(user: String = "reader", resource: String = "pdf", modified: Int64 = 202) -> IosReaderPreferencesStore {
            let edition = IosReaderComposition.pdfLocalEdition(
                bookID: "book", resourceID: resource, assetID: "paper", byteCount: 80, modified: modified
            )
            return IosReaderPreferencesStore(serverIdentity: "server", userID: user, pdfEdition: edition, defaults: defaults)
        }
        let store = open()
        let original = store.load()
        var prefs = original
        prefs.pdfFit = .width
        prefs.pdfFlow = .continuous
        prefs.pdfLockHorizontal = true
        prefs.pdfPaper = .dark
        prefs.pdfPreserveColors = false
        prefs.pdfRotation = 90
        prefs.pdfCropMargins = .manual
        prefs.pdfCropLeft = 20
        prefs.pdfCropTop = 10
        prefs.pdfCropRight = 4
        prefs.pdfCropBottom = 2
        prefs.pdfZoom = 3.25
        let focus = CGPoint(x: 0.35, y: 0.6)
        XCTAssertTrue(store.save(prefs))
        store.savePdfFocus(page: 3, point: focus)
        XCTAssertEqual(open().load(), prefs)
        XCTAssertEqual(open().pdfFocus(page: 3), focus)
        XCTAssertNil(open().pdfFocus(page: 1))
        for other in [open(user: "other"), open(resource: "other"), open(modified: 203)] {
            XCTAssertEqual(other.load(), original)
            XCTAssertNil(other.pdfFocus(page: 3))
        }
        IosReaderPreferencesStore.clearNamespace(serverIdentity: "server", userID: "reader", defaults: defaults)
        XCTAssertEqual(open().load(), original)
        XCTAssertNil(open().pdfFocus(page: 3))
    }

    @MainActor
    func testOfflinePdfBookmarkDeletionStaysWithItsOriginalEdition() throws {
        let resource = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: resource))
        defer { defaults.removePersistentDomain(forName: resource) }
        func store(modified: Int64) -> IosReaderBookmarkStore {
            let edition = IosReaderComposition.pdfLocalEdition(
                bookID: "book", resourceID: resource, assetID: "asset", byteCount: 80, modified: modified
            )
            return IosReaderBookmarkStore(serverIdentity: "server", userID: "reader", resourceID: resource,
                                          pdfEdition: edition, defaults: defaults)
        }
        let locator = try ErmaoShared.PublicKt.createReaderOpaqueLocator(
            payloadJson: #"{"href":"publication.pdf","type":"application/pdf","locations":{"position":2}}"#
        )
        let report = ReaderPositionReport(locator: locator, presentation: ReaderPositionPresentation(
            displayPercent: 50, totalProgression: 0.5, currentHref: nil, chapter: nil, page: nil, playback: nil
        ))
        let mark = ReaderBookmark(id: "remote-id", position: report, label: "Reference",
                                  createdAt: "2026-09-26T12:00:00Z", comicPage: nil)
        let snapshot = ReaderBookmarkSnapshot(bookmarks: [mark], pendingIds: [])
        XCTAssertTrue(store(modified: 202).save(snapshot: snapshot))
        let owner = IosReaderBookmarks(
            store: store(modified: 202), port: OfflinePdfBookmarkPort(),
            target: ReaderBookmarkSyncTarget(serverIdentity: "server", resourceId: resource),
            resolvePdfPage: { IosPdfReaderSession.physicalPage($0.locator, count: 3) }
        )
        owner.start()
        owner.remove(id: mark.id)
        XCTAssertTrue(owner.pending)
        owner.close()

        // Same resource, asset, file length and physical page. Only the source modification changed.
        let replacement = try XCTUnwrap(store(modified: 203).load())
        XCTAssertFalse(replacement.hasPending)
        XCTAssertTrue(replacement.bookmarks.isEmpty)
        XCTAssertTrue(store(modified: 203).save(snapshot: snapshot))
        XCTAssertEqual(store(modified: 203).load()?.bookmarks.first?.id, mark.id)
        let original = try XCTUnwrap(store(modified: 202).load())
        XCTAssertTrue(original.hasPending)
        XCTAssertTrue(original.bookmarks.isEmpty)
        IosReaderBookmarkStore.clearNamespace(serverIdentity: "server", userID: "reader", defaults: defaults)
        XCTAssertFalse(try XCTUnwrap(store(modified: 202).load()).hasPending)
        XCTAssertTrue(try XCTUnwrap(store(modified: 203).load()).bookmarks.isEmpty)
    }

    func testPdfPageLayoutRetainsThePinchAnchorAndBoundsTheRaster() throws {
        var prefs = IosReaderPreferences()
        prefs.pdfFit = .width
        prefs.pdfCropMargins = .manual
        prefs.pdfCropTop = 12
        prefs.pdfCropRight = 8
        prefs.pdfZoom = 2
        let points = CGSize(width: 450, height: 600)
        let viewport = CGSize(width: 350, height: 240)
        for rotation in [0, 90, 180, 270] {
            prefs.pdfRotation = rotation
            let layout = try XCTUnwrap(IosPdfPageLayout(points: points, viewport: viewport,
                                                        preferences: XCTUnwrap(prefs.sharedPreferences?.pdf), detected: nil))
            XCTAssertEqual(layout.size.width, viewport.width, accuracy: 0.001)
            let point = CGPoint(x: 145, y: 110)
            let source = CGPoint(x: 0.48, y: 0.51)
            let offset = layout.offset(for: source, at: point, zoom: 3)
            let back = layout.source(at: point, offset: offset, zoom: 3)
            XCTAssertEqual(back.x, source.x, accuracy: 0.0001)
            XCTAssertEqual(back.y, source.y, accuracy: 0.0001)
        }
        let raster = try IosPdfiumDocument.rasterSize(points: points, scale: 40)
        XCTAssertLessThanOrEqual(max(raster.width, raster.height), CGFloat(ErmaoShared.PublicKt.readerSafetyPdfCanvasMaxDimension()))
        XCTAssertLessThanOrEqual(raster.width * raster.height, CGFloat(ErmaoShared.PublicKt.readerSafetyPdfRenderMaxPixels()))
        XCTAssertThrowsError(try IosPdfiumDocument.rasterSize(points: .zero, scale: 1))
    }

    @MainActor
    func testPdfBookmarksAndPageLayoutSurviveReopenWithoutChangingTheOriginal() async throws {
        let resource = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: resource))
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(resource)
        let url = root.appendingPathExtension("pdf")
        defer {
            defaults.removePersistentDomain(forName: resource)
            try? FileManager.default.removeItem(at: root)
            try? FileManager.default.removeItem(at: url)
        }
        let bytes = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 200, height: 300)).pdfData { renderer in
            for _ in 0..<3 {
                renderer.beginPage()
                renderer.cgContext.setFillColor(UIColor.red.cgColor)
                renderer.cgContext.fill(CGRect(x: 20, y: 60, width: 150, height: 210))
            }
        }
        try bytes.write(to: url)
        let store = try IosManagedPublicationStore(root: root)
        _ = try await store.importPublication(from: url, resourceID: resource, displayTitle: "PDF", sourceFormat: .pdf,
                                              namespace: "fixture", parserVersion: "pdf:source-v1",
                                              normalizationVersion: "shuku-pdf-pages-v1")
        let edition = IosReaderComposition.pdfLocalEdition(
            bookID: "book", resourceID: resource, assetID: "paper", byteCount: Int64(bytes.count), modified: 202
        )
        let marks = IosReaderBookmarkStore(serverIdentity: "server", userID: "reader", resourceID: resource,
                                           pdfEdition: edition, defaults: defaults)
        func open(position: Int, initialPage: Int32? = nil, webBookmark: Bool = false) async throws -> IosPdfReaderSession {
            let opaque = try ErmaoShared.PublicKt.createReaderOpaqueLocator(
                payloadJson: #"{"href":"publication.pdf","type":"application/pdf","locations":{"position":\#(position)}}"#
            )
            let remote = ReaderProgressSnapshotV5(
                resourceId: resource, clientId: "web", revision: 1,
                mutationId: "58a3ac3c-52d0-41ed-9c85-0524b532f25b", capturedAtEpochMillis: 300, receivedAtEpochMillis: 500,
                position: ReaderPositionReport(locator: opaque, presentation: ReaderPositionPresentation(
                    displayPercent: 0, totalProgression: 0, currentHref: nil, chapter: nil, page: nil, playback: nil
                ))
            )
            if webBookmark {
                let bookmark = ReaderBookmark(id: "legacy-web-id", position: remote.position, label: "Web bookmark",
                                              createdAt: "2026-09-26T12:00:00Z", comicPage: nil)
                XCTAssertTrue(marks.save(snapshot: ReaderBookmarkSnapshot(bookmarks: [bookmark], pendingIds: [])))
            }
            let preferences = IosReaderPreferencesStore(serverIdentity: "server", userID: "reader",
                                                        pdfEdition: edition, defaults: defaults)
            let session = IosPdfReaderSession(
                resourceID: resource, displayTitle: "PDF", pageCountHint: 3,
                pageHints: [ReaderPdfPage(pageIndex: 1, title: "Second page")],
                bookmarkStore: marks, bookmarkSyncPort: nil, bookmarkSyncTarget: nil, preferences: preferences.load(),
                preferencesStore: preferences, managedStore: store, progressStore: IosNonBlockingReaderProgressStore(),
                remoteSnapshot: remote, initialTarget: initialPage.map { ReaderNavigationTargetPdf(pageIndex: $0) },
                namespaceKey: "fixture", bookID: "book",
                publishProgressUpdate: { _ in }, deviceIdentity: IosReaderDeviceIdentity(defaults: defaults)
            )
            await session.open()
            return session
        }
        func render(_ reader: IosPdfReaderSession) async throws -> UIScrollView {
            let navigator = try XCTUnwrap(reader.navigator)
            navigator.view.frame = CGRect(x: 0, y: 0, width: 400, height: 300)
            navigator.view.layoutIfNeeded()
            let rendered = await navigator.ensureCurrentPageRendered()
            XCTAssertTrue(rendered)
            return try XCTUnwrap(navigator.view.subviews.compactMap { $0 as? UIScrollView }.first)
        }
        let first = try await open(position: 2, webBookmark: true)
        XCTAssertEqual(first.phase, .reading)
        XCTAssertEqual(first.pageIndex, 1)
        XCTAssertTrue(first.controlCapabilities.supportsBookmarks)
        let navigator = try XCTUnwrap(first.navigator)
        let scroll = try await render(first)
        try assertReaderMenuGestures(in: navigator.view, session: first)
        let doubleTap = try XCTUnwrap(navigator.view.gestureRecognizers?.compactMap { $0 as? UITapGestureRecognizer }
            .first { $0.numberOfTapsRequired == 2 })
        for expected in [IosPdfFit.width, .page] {
            doubleTap.state = .ended
            for _ in 0..<50 where first.preferences.pdfFit != expected {
                try await Task.sleep(for: .milliseconds(10))
            }
            XCTAssertEqual(first.preferences.pdfFit, expected)
            XCTAssertFalse(first.controlsVisible)
        }
        // The full 200 × 300 page leaves horizontal margins in this 400 × 300 viewport.
        let tap = CGPoint(x: 200, y: 85)
        XCTAssertEqual(first.preferences.pdfFit, .page)
        let sourceY = (tap.y + scroll.contentOffset.y) / scroll.contentSize.height
        navigator.toggleZoom(at: tap)
        XCTAssertEqual(first.preferences.pdfFit, .width)
        XCTAssertEqual(scroll.zoomScale, 1, accuracy: 0.001)
        XCTAssertEqual(scroll.contentSize.width, 400, accuracy: 1)
        XCTAssertEqual((tap.y + scroll.contentOffset.y) / scroll.contentSize.height, sourceY, accuracy: 0.001)
        navigator.toggleZoom(at: tap)
        XCTAssertEqual(first.preferences.pdfFit, .page)
        XCTAssertEqual(scroll.contentSize.width, 200, accuracy: 1)
        XCTAssertEqual(scroll.contentOffset.y, 0, accuracy: 1)
        navigator.setZoom(1.5)
        navigator.toggleZoom(at: tap)
        XCTAssertEqual(first.preferences.pdfFit, .width)
        XCTAssertEqual(first.preferences.pdfZoom, 1, accuracy: 0.001)
        navigator.toggleZoom(at: tap)
        XCTAssertEqual(first.preferences.pdfFit, .page)
        XCTAssertEqual(first.preferences.pdfZoom, 1.5, accuracy: 0.001)
        XCTAssertEqual(scroll.zoomScale, 1.5, accuracy: 0.001)
        // A wide viewport forces the horizontal axis to the center. That temporary constraint
        // must not replace the center selected in portrait, even if the app saves in landscape.
        func resize(to size: CGSize) {
            navigator.view.frame = CGRect(origin: .zero, size: size)
            navigator.view.layoutIfNeeded()
        }
        let portrait = CGSize(width: 300, height: 540)
        resize(to: portrait)
        navigator.setZoom(2.03)
        scroll.contentOffset = CGPoint(x: scroll.contentSize.width * 0.596 - portrait.width / 2,
                                       y: scroll.contentSize.height * 0.565 - portrait.height / 2)
        navigator.scrollViewDidEndDragging(scroll, willDecelerate: false)
        let originalOffset = scroll.contentOffset
        let local = IosReaderPreferencesStore(serverIdentity: "server", userID: "reader",
                                               pdfEdition: edition, defaults: defaults)
        let selected = try XCTUnwrap(local.pdfFocus(page: 1))
        XCTAssertEqual(selected.x, 0.596, accuracy: 0.001)
        XCTAssertEqual(selected.y, 0.565, accuracy: 0.001)
        resize(to: CGSize(width: portrait.height, height: portrait.width))
        XCTAssertGreaterThan(scroll.contentInset.left, 0)
        XCTAssertEqual(scroll.contentOffset.x, -scroll.contentInset.left, accuracy: 0.5)
        navigator.saveViewport()
        XCTAssertEqual(local.pdfFocus(page: 1), selected)
        resize(to: portrait)
        XCTAssertEqual(scroll.contentOffset.x, originalOffset.x, accuracy: 0.5)
        XCTAssertEqual(scroll.contentOffset.y, originalOffset.y, accuracy: 0.5)
        XCTAssertEqual(scroll.zoomScale, 2.03, accuracy: 0.001)
        resize(to: CGSize(width: 400, height: 300))
        navigator.setZoom(1)
        let bitmap = try XCTUnwrap(scroll.subviews.flatMap(\.subviews).compactMap { ($0 as? UIImageView)?.image?.cgImage }.first)
        let sampled = try await IosPdfiumDocument.cropBox(bitmap)
        let crop = try XCTUnwrap(sampled)
        XCTAssertEqual(crop.top, 0.2, accuracy: 0.025)
        XCTAssertEqual(crop.left, 0.1, accuracy: 0.025)
        XCTAssertGreaterThan(crop.bottom, 0.9)
        XCTAssertGreaterThan(crop.right, 0.85)
        // Compare real PDFium pixels, not just the app background or the stored preferences.
        func blue(_ image: CGImage?) throws -> UInt8 {
            let data = try XCTUnwrap(image?.dataProvider?.data) as Data
            return data[0]
        }
        func assertPaper(dark: Bool) async throws {
            let thumbnail = await first.preview(page: 1)
            let expected = try blue(thumbnail?.cgImage)
            XCTAssertEqual(expected < 128, dark)
            let visible = try XCTUnwrap(scroll.subviews.flatMap(\.subviews).compactMap { $0 as? UIImageView }.first)
            let deadline = ContinuousClock.now.advanced(by: .seconds(4))
            while try blue(visible.image?.cgImage) != expected, ContinuousClock.now < deadline {
                try await Task.sleep(for: .milliseconds(10))
            }
            XCTAssertEqual(try blue(visible.image?.cgImage), expected)
        }
        var appearance = first.preferences
        appearance.theme = .night
        let manualNight = await first.applyPreferences(appearance)
        XCTAssertTrue(manualNight)
        try await assertPaper(dark: true)
        navigator.setZoom(1.2)
        XCTAssertEqual(local.load().pdfPaper, .auto)
        appearance.pdfPaper = .original
        let originalPaper = await first.applyPreferences(appearance)
        XCTAssertTrue(originalPaper)
        try await assertPaper(dark: false)
        appearance.pdfPaper = .auto
        appearance.themeMode = .system
        let followSystem = await first.applyPreferences(appearance)
        XCTAssertTrue(followSystem)
        first.refreshSystemAppearance(.dark)
        try await assertPaper(dark: true)
        first.refreshSystemAppearance(.light)
        try await assertPaper(dark: false)
        XCTAssertEqual(local.load().pdfPaper, .auto)
        XCTAssertTrue(first.currentBookmarkActive)
        await first.toggleCurrentBookmark()
        XCTAssertTrue(first.bookmarks.isEmpty)
        first.undoControlBookmark()
        XCTAssertEqual(first.bookmarks.first?.id, "legacy-web-id")
        await first.toggleCurrentBookmark()
        await first.toggleCurrentBookmark()
        let id = try XCTUnwrap(first.bookmarks.first?.id)
        XCTAssertEqual(id, ErmaoShared.PublicKt.pdfBookmarkId(pageIndex: 1))
        XCTAssertTrue(first.currentBookmarkActive)
        XCTAssertTrue(first.bookmarkOwner?.rename(id: id, name: "Reference") == true)
        first.removeBookmark(id: id)
        XCTAssertFalse(first.currentBookmarkActive)
        first.undoControlBookmark()
        XCTAssertEqual(first.bookmarks.first?.label, "Reference")
        var next = first.preferences
        next.pdfFit = .width
        next.pdfCropMargins = .auto
        next.pdfRotation = 90
        let applied = await first.applyPreferences(next)
        XCTAssertTrue(applied)
        let canvas = try XCTUnwrap(navigator.viewForZooming(in: scroll))
        let croppedImage = try XCTUnwrap(canvas.subviews.compactMap { $0 as? UIImageView }.first)
        XCTAssertGreaterThan(croppedImage.frame.width, canvas.bounds.width, "Auto crop must be resolved before zoom input")
        navigator.setZoom(2.5)
        navigator.toggleZoom(at: CGPoint(x: 200, y: 120))
        XCTAssertEqual(first.preferences.pdfZoom, 1, accuracy: 0.001)
        navigator.toggleZoom(at: CGPoint(x: 200, y: 120))
        XCTAssertEqual(first.preferences.pdfZoom, 2.5, accuracy: 0.001)
        let beforePreview = scroll.contentOffset
        let preview = await first.preview(page: 2)
        let previewImage = try XCTUnwrap(preview?.cgImage)
        XCTAssertLessThanOrEqual(max(previewImage.width, previewImage.height),
                                 Int(ReaderNavigationPolicy.shared.PDF_THUMBNAIL_LONG_EDGE))
        XCTAssertEqual(first.pageIndex, 1)
        XCTAssertEqual(scroll.contentOffset, beforePreview)
        XCTAssertNil(first.returnVisit)
        let advanced = await first.goToPage(2, rememberOrigin: true)
        XCTAssertTrue(advanced)
        XCTAssertEqual(first.returnVisit?.page, 1)
        navigator.setZoom(1.25)
        let returned = await first.returnToVisit()
        XCTAssertTrue(returned)
        XCTAssertEqual(first.pageIndex, 1)
        XCTAssertEqual(scroll.contentOffset.x, beforePreview.x, accuracy: 1)
        XCTAssertEqual(scroll.contentOffset.y, beforePreview.y, accuracy: 1)
        XCTAssertNil(first.returnVisit)
        let finalAdvance = await first.goToPage(2)
        XCTAssertTrue(finalAdvance)
        XCTAssertEqual(first.preferences.pdfZoom, 2.5, accuracy: 0.001)
        scroll.contentOffset = CGPoint(x: 120, y: 80)
        navigator.scrollViewDidEndDragging(scroll, willDecelerate: false)
        try await first.close()
        let restored = try await open(position: 3)
        let viewport = try await render(restored)
        XCTAssertEqual(viewport.zoomScale, 2.5, accuracy: 0.001)
        XCTAssertEqual(viewport.contentOffset.x, 120, accuracy: 1)
        XCTAssertEqual(viewport.contentOffset.y, 80, accuracy: 1)
        try await restored.close()
        let reopened = try await open(position: 1)
        _ = try await render(reopened)
        XCTAssertEqual(reopened.preferences.pdfRotation, 90)
        XCTAssertEqual(reopened.preferences.pdfPaper, .auto)
        XCTAssertEqual(reopened.preferences.themeMode, .system)
        let mark = try XCTUnwrap(reopened.bookmarks.first)
        XCTAssertTrue(reopened.matches(mark, query: "2"))
        XCTAssertTrue(reopened.matches(mark, query: "second"))
        XCTAssertTrue(reopened.matches(mark, query: "reference"))
        XCTAssertEqual(reopened.filteredContents("3").first?.pdfPageIndex, 2)
        let moved = await reopened.goToBookmark(id: id)
        XCTAssertTrue(moved)
        XCTAssertEqual(reopened.pageIndex, 1)
        let geometry = IosReaderFailure.safety(ErmaoShared.PublicKt.readerSafetyPdfPageGeometryFailure())
        let budget = IosReaderFailure.safety(ErmaoShared.PublicKt.readerSafetyPdfRenderBudgetFailure())
        XCTAssertNil(IosReaderFailure.pdfSafetyFailure(geometry, current: false))
        XCTAssertNil(IosReaderFailure.pdfSafetyFailure(IosReaderFailure(code: .pdfPageLoadFailed), current: true))
        let canceled = Task { @MainActor in
            IosReaderFailure.pdfSafetyFailure(geometry, current: true)
        }
        canceled.cancel()
        let stale = await canceled.value
        XCTAssertNil(stale)
        let active = try XCTUnwrap(reopened.navigator)
        active.onFailure?(try XCTUnwrap(IosReaderFailure.pdfSafetyFailure(budget, current: true)))
        XCTAssertEqual(reopened.phase, .reading)
        XCTAssertEqual(reopened.presentationError, budget.code)
        reopened.dismissPresentationError()
        reopened.activeControlPanel = .contents
        active.onFailure?(try XCTUnwrap(IosReaderFailure.pdfSafetyFailure(geometry, current: true)))
        XCTAssertEqual(reopened.phase, .failed(geometry.code))
        XCTAssertNil(reopened.activeControlPanel)
        XCTAssertNil(reopened.navigator)
        try await reopened.close()
        let invalid = try await open(position: 4)
        XCTAssertEqual(invalid.phase, .failed(.locationRestoreFailed))
        XCTAssertNil(invalid.navigator)
        try await invalid.close()
        let fromStart = try await open(position: 4, initialPage: 0)
        XCTAssertEqual(fromStart.phase, .reading)
        XCTAssertEqual(fromStart.pageIndex, 0)
        try await fromStart.close()
        XCTAssertEqual(try Data(contentsOf: url), bytes)
    }

    @MainActor
    func testPdfiumSelectionSearchNotebookAndExplicitRecognitionUseTheSamePage() async throws {
        let resource = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: resource))
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(resource)
        let url = root.appendingPathExtension("pdf")
        defer {
            defaults.removePersistentDomain(forName: resource)
            try? FileManager.default.removeItem(at: root)
            try? FileManager.default.removeItem(at: url)
        }
        let data = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 240, height: 360)).pdfData { renderer in
            let attributes: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 16)]
            renderer.beginPage()
            ("Alpha" as NSString).draw(at: CGPoint(x: 30, y: 75), withAttributes: attributes)
            ("Beta" as NSString).draw(at: CGPoint(x: 30, y: 115), withAttributes: attributes)
            renderer.beginPage()
            ("Alpha" as NSString).draw(at: CGPoint(x: 40, y: 125), withAttributes: attributes)
            renderer.beginPage()
        }
        try data.write(to: url)
        let store = try IosManagedPublicationStore(root: root)
        _ = try await store.importPublication(from: url, resourceID: resource, displayTitle: "Text", sourceFormat: .pdf,
                                              namespace: "fixture", parserVersion: "pdf:source-v1",
                                              normalizationVersion: "shuku-pdf-pages-v1")
        let marks = IosReaderBookmarkStore(serverIdentity: "server", userID: "reader", resourceID: resource,
                                           pdfEdition: resource, defaults: defaults)
        let preferences = IosReaderPreferencesStore(serverIdentity: "server", userID: "reader",
                                                    pdfEdition: resource, defaults: defaults)
        func open(_ modified: Int64?) async throws -> IosPdfReaderSession {
            let session = IosPdfReaderSession(
                resourceID: resource, displayTitle: "Text", pageCountHint: 3, pageHints: [],
                textEdition: modified.map { ReaderMarks.shared.edition(assetId: resource, size: Int64(data.count), modifiedMillis: $0) },
                speechSession: TtsSession(
                    readerSessionId: UUID().uuidString,
                    namespace: ErmaoShared.PublicKt.createReaderSyncNamespace(serverIdentity: "server", userId: "reader", authorizationVersion: 1),
                    bookId: "book", resourceId: resource
                ),
                bookmarkStore: marks, bookmarkSyncPort: nil, bookmarkSyncTarget: nil, preferences: preferences.load(),
                preferencesStore: preferences, managedStore: store, progressStore: IosNonBlockingReaderProgressStore(),
                remoteSnapshot: nil, namespaceKey: "fixture", bookID: "book",
                publishProgressUpdate: { _ in }, deviceIdentity: IosReaderDeviceIdentity(defaults: defaults)
            )
            await session.open()
            let navigator = try XCTUnwrap(session.navigator)
            navigator.view.frame = CGRect(x: 0, y: 0, width: 300, height: 450)
            navigator.view.layoutIfNeeded()
            let rendered = await navigator.ensureCurrentPageRendered()
            XCTAssertTrue(rendered)
            return session
        }
        let reader = try await open(1)
        let navigator = try XCTUnwrap(reader.navigator)
        let page = try await navigator.textPage(0)
        XCTAssertTrue(page.text.contains("Alpha"))
        let all = try XCTUnwrap(page.range(start: 0, end: Int32(page.text.utf16.count)))
        XCTAssertGreaterThanOrEqual(all.boxes.count, 2)
        let first = try XCTUnwrap(all.boxes.first)
        XCTAssertEqual(first.left, 30.0 / 240, accuracy: 0.02)
        XCTAssertEqual(first.top, 75.0 / 360, accuracy: 0.02)
        let last = try XCTUnwrap(all.boxes.last)
        reader.textPress(.began, page: 0, point: ReaderPdfPoint(x: first.left + 0.005, y: first.top + first.height / 2))
        reader.textPress(.ended, page: 0, point: ReaderPdfPoint(x: last.right - 0.005, y: last.top + last.height / 2))
        await reader.textTask?.value
        let selection = try XCTUnwrap(reader.selectedText)
        XCTAssertTrue(selection.passage.quote.contains("Alpha"))
        XCTAssertTrue(selection.passage.quote.contains("Beta"))
        reader.annotate(selection, edit: false)
        let tools = try XCTUnwrap(reader.textTools)
        let note = try XCTUnwrap(tools.state.notes.first)
        XCTAssertEqual(note.value.anchor.spine, 0)
        XCTAssertEqual(reader.boxes(for: note.value), selection.passage.boxes)
        XCTAssertEqual(navigator.marks[0]?.first?.noteID, note.id)
        XCTAssertEqual(tools.editor?.mode, .mark)
        XCTAssertEqual(tools.editor?.noteID, note.id)
        tools.restyle(note.id, color: "green")
        tools.restyle(note.id, style: "wavy")
        tools.edit(note.id, writing: true)
        XCTAssertEqual(tools.editor?.mode, .write)
        XCTAssertEqual(tools.editor?.noteID, note.id)
        let value = try XCTUnwrap(tools.editor?.value)
        XCTAssertEqual(value.color, "green")
        XCTAssertEqual(value.style, "wavy")
        XCTAssertEqual(tools.state.notes.count, 1)
        tools.editor = nil
        XCTAssertEqual(navigator.marks[0]?.first?.noteID, note.id)
        XCTAssertEqual(navigator.marks[0]?.first?.style, "wavy")
        XCTAssertEqual(navigator.marks[0]?.first?.boxes, selection.passage.boxes)
        let revised = value.doCopy(
            anchor: value.anchor, quote: "A different excerpt", chapter: value.chapter, color: value.color,
            style: value.style, body: value.body, tags: value.tags, createdAt: value.createdAt, updatedAt: value.updatedAt + 1
        )
        let validPreview = await tools.preview(value, id: note.id)
        XCTAssertTrue(validPreview)
        XCTAssertEqual(reader.focusMarks[0]?.first?.noteID, note.id)
        XCTAssertTrue(reader.boxes(for: revised).isEmpty)
        reader.renderNotes([ReaderNote(id: note.id, value: revised)])
        XCTAssertTrue(navigator.marks.isEmpty)
        XCTAssertTrue(reader.focusMarks.isEmpty)
        let stalePreview = await tools.preview(revised, id: note.id)
        XCTAssertFalse(stalePreview)
        XCTAssertTrue(navigator.marks.isEmpty)
        reader.focusNote(selection.passage.boxes, page: selection.page)
        reader.renderNotes([ReaderNote(id: note.id, value: revised)])
        XCTAssertEqual(reader.focusMarks[selection.page]?.first?.boxes, selection.passage.boxes)
        reader.interruptReading()
        reader.renderNotes(tools.state.notes)
        XCTAssertEqual(navigator.marks[0]?.first?.noteID, note.id)

        var layout = reader.preferences
        layout.pdfCropMargins = .manual
        layout.pdfZoom = 2
        for rotation in [0, 90, 180, 270] {
            layout.pdfRotation = rotation
            let pdf = try XCTUnwrap(layout.sharedPreferences?.pdf)
            let projected = try XCTUnwrap(IosPdfPageLayout(points: CGSize(width: 240, height: 360),
                                                           viewport: navigator.view.bounds.size, preferences: pdf, detected: nil))
            let p = projected.imagePoint(first.left, first.top)
            let zoom = CGFloat(pdf.zoom)
            let offset = CGPoint(x: 21, y: 33)
            let viewport = CGPoint(x: (p.x + projected.imageFrame.minX) * zoom - offset.x,
                                   y: (p.y + projected.imageFrame.minY) * zoom - offset.y)
            let source = projected.source(at: viewport, offset: offset, zoom: zoom)
            XCTAssertEqual(source.x, first.left, accuracy: 0.000001)
            XCTAssertEqual(source.y, first.top, accuracy: 0.000001)
        }

        tools.search(IosReaderQuery(keyword: "alpha"))
        XCTAssertEqual(tools.phase, .idle)
        tools.search(tools.query, immediate: true)
        tools.cancelSearch()
        XCTAssertEqual(tools.phase, .cancelled)
        tools.search(tools.query, immediate: true)
        for _ in 0..<250 where tools.phase == .searching { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertEqual(tools.phase, .complete)
        XCTAssertEqual(tools.hits.count, 2)
        let located = await tools.previewResult(1)
        XCTAssertTrue(located)
        XCTAssertEqual(reader.pageIndex, 1)
        XCTAssertEqual(tools.selected, 1)
        XCTAssertFalse(reader.searchMarks.isEmpty)
        let scan = try await navigator.textPage(2)
        XCTAssertTrue(scan.speech().isEmpty)
        XCTAssertNil(reader.textSheet)
        let image = try await navigator.recognitionImage(2)
        XCTAssertNotNil(image.cgImage)
        XCTAssertEqual(reader.pageIndex, 1)

        let region = ComicPageRegion(left: 0.1, top: 0.25, right: 0.4, bottom: 0.8)
        let raw = try XCTUnwrap(region.sourceRegion(rotation: 90))
        XCTAssertEqual(raw.left, 0.25, accuracy: 0.000001)
        XCTAssertEqual(raw.top, 0.6, accuracy: 0.000001)
        XCTAssertEqual(raw.right, 0.8, accuracy: 0.000001)
        XCTAssertEqual(raw.bottom, 0.9, accuracy: 0.000001)
        let returned = await reader.goToPage(selection.page)
        XCTAssertTrue(returned)
        let speech = try XCTUnwrap(reader.speech)
        reader.controlsVisible = true
        speech.play(selection)
        XCTAssertFalse(reader.controlsVisible)
        for _ in 0..<300 where speech.starting { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertEqual(speech.state, .playing)
        speech.pause()
        XCTAssertEqual(speech.state, .paused)
        XCTAssertEqual(reader.focusMarks[selection.page]?.first?.boxes, selection.passage.boxes)
        speech.resume()
        XCTAssertEqual(speech.state, .playing)
        XCTAssertEqual(reader.focusMarks[selection.page]?.first?.boxes, selection.passage.boxes)
        speech.stop()
        XCTAssertEqual(speech.state, .stopped)
        XCTAssertTrue(reader.focusMarks.isEmpty)
        speech.play(selection)
        let jumped = await reader.goToPage(1)
        XCTAssertTrue(jumped)
        XCTAssertEqual(speech.state, .stopped)

        // Pause as the sheet changes, after its last utterance but before
        // extracting the next page. Resume must read this same (blank) page.
        let changed = navigator.onPageChanged
        navigator.onPageChanged = { index in
            changed?(index)
            if index == 2 { speech.pause() }
        }
        speech.play()
        for _ in 0..<500 where speech.active && speech.state != .paused {
            try await Task.sleep(for: .milliseconds(20))
        }
        navigator.onPageChanged = changed
        XCTAssertEqual(speech.state, .paused)
        XCTAssertEqual(reader.pageIndex, 2)
        speech.resume()
        for _ in 0..<250 where speech.active { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertEqual(speech.state, .failed)
        XCTAssertNotNil(speech.problem)
        XCTAssertEqual(reader.pageIndex, 2)
        XCTAssertNil(reader.textSheet)

        let started = await reader.configureAuto(scroll: true, interval: 12, rate: 40)
        XCTAssertTrue(started)
        XCTAssertEqual(reader.auto, .running)
        let pending = Task { await reader.goToPage(1, automatic: true) }
        reader.interruptReading()
        let moved = await pending.value
        XCTAssertFalse(moved)
        XCTAssertEqual(reader.pageIndex, 2)
        XCTAssertEqual(reader.auto, .paused)
        reader.stop()
        XCTAssertEqual(reader.auto, .off)
        try await reader.close()
        let same = try await open(1)
        XCTAssertEqual(same.noteMarks[0]?.first?.noteID, note.id)
        XCTAssertEqual(same.noteMarks[0]?.first?.style, "wavy")
        XCTAssertEqual(same.preferences.pdfScrollSpeed, 40)
        XCTAssertEqual(same.preferences.pdfTurnSeconds, 12)
        try await same.close()
        for modified: Int64? in [2, nil] {
            let changed = try await open(modified)
            XCTAssertTrue(changed.noteMarks.isEmpty)
            XCTAssertEqual(changed.textTools?.state.notes.first?.id, note.id)
            if modified == nil {
                changed.annotate(selection, edit: false)
                XCTAssertEqual(changed.textTools?.state.notes.count, 1)
            }
            try await changed.close()
        }
        XCTAssertEqual(try Data(contentsOf: url), data)
    }

    @MainActor
    func testPdfContinuousMixedHeightsLockAndPaper() async throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString).appendingPathExtension("pdf")
        defer { try? FileManager.default.removeItem(at: url) }
        let data = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 200, height: 600)).pdfData { renderer in
            for h in [600, 500, 60, 320, 460, 310, 200, 150, 200, 500, 500, 500] {
                renderer.beginPage(withBounds: CGRect(x: 0, y: 0, width: 200, height: h), pageInfo: [:])
                renderer.cgContext.setFillColor(UIColor.red.cgColor)
                renderer.cgContext.fill(CGRect(x: 50, y: h / 2 - 20, width: 100, height: 40))
            }
        }
        try data.write(to: url)
        let source = IosManagedPublication(resourceID: "strip", displayTitle: "Strip", fileURL: url,
                                           byteCount: Int64(data.count), bookID: "book", assetID: "paper",
                                           namespace: "test", sourceFormat: .pdf)
        let document = try await IosPdfiumDocument.open(publication: source)
        var preferences = IosReaderPreferences()
        preferences.pdfFit = .width
        preferences.pdfFlow = .continuous
        preferences.pdfLockHorizontal = true
        let navigator = IosPdfiumNavigatorViewController(document: document, initialPageIndex: 0,
                                                         preferences: try XCTUnwrap(preferences.sharedPreferences?.pdf))
        defer { navigator.close() }
        navigator.view.frame = CGRect(x: 0, y: 0, width: 300, height: 360)
        navigator.view.layoutIfNeeded()
        let rendered = await navigator.ensureCurrentPageRendered()
        XCTAssertTrue(rendered)
        let scroll = try XCTUnwrap(navigator.view.subviews.compactMap { $0 as? UIScrollView }.first)
        XCTAssertGreaterThan(scroll.contentSize.height, 900)
        navigator.turnScreen(forward: true)
        XCTAssertEqual(scroll.contentOffset.y, 360 * 0.88, accuracy: 0.5)
        navigator.turnScreen(forward: false)
        XCTAssertEqual(scroll.contentOffset.y, 0, accuracy: 0.5)
        navigator.setZoom(2)
        let horizontal = scroll.contentOffset.x
        navigator.scrollViewWillBeginDragging(scroll)
        scroll.contentOffset = CGPoint(x: horizontal + 30, y: 125)
        navigator.scrollViewDidEndDragging(scroll, willDecelerate: false)
        XCTAssertEqual(scroll.contentOffset.x, horizontal, accuracy: 0.5)
        XCTAssertEqual(scroll.contentOffset.y, 125, accuracy: 0.5)
        navigator.setZoom(1)
        let jump = await navigator.goToPage(2)
        XCTAssertTrue(jump)
        XCTAssertEqual(navigator.pageIndex, 2)
        // The short target must stay selected even after the taller preceding page is measured.
        let deadline = ContinuousClock.now.advanced(by: .seconds(4))
        let known = 500.0 * 1.5 + 90 + 2 * Double(ReaderNavigationPolicy.shared.PDF_PAGE_GAP)
        while scroll.contentOffset.y < known - 1, ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(15))
        }
        XCTAssertEqual(navigator.pageIndex, 2)
        XCTAssertGreaterThanOrEqual(scroll.contentOffset.y, known - 1)
        let active = scroll.subviews.first { $0.subviews.contains { $0 is UIImageView } }
        let tiles = try XCTUnwrap(active).subviews.filter { !$0.isHidden }
        XCTAssertLessThanOrEqual(tiles.count, Int(ReaderNavigationPolicy.shared.PDF_WINDOW_MAX_PAGES))
        let size = try await document.pageSize(0)
        func sample(_ paper: IosPdfPaper, preserve: Bool) async throws -> Data {
            var current = preferences
            current.pdfPaper = paper
            current.pdfPreserveColors = preserve
            let page = try await document.render(pageIndex: 0, pixels: size, preferences: current.sharedPreferences?.pdf)
            return try XCTUnwrap(page.dataProvider?.data) as Data
        }
        let original = try await sample(.original, preserve: true)
        let dark = try await sample(.dark, preserve: true)
        let warm = try await sample(.warm, preserve: true)
        let monochrome = try await sample(.dark, preserve: false)
        let center = (300 * 200 + 100) * 4
        XCTAssertLessThan(dark[0], original[0])
        XCTAssertGreaterThan(warm[2], warm[0])
        XCTAssertEqual(dark[center..<(center + 4)], original[center..<(center + 4)])
        XCTAssertNotEqual(monochrome[center..<(center + 4)], original[center..<(center + 4)])
        XCTAssertEqual(try Data(contentsOf: url), data)
    }

    @MainActor
    func testPdfContinuousShortEndsAndFastLockedScrollKeepTheLatestPage() async throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString).appendingPathExtension("pdf")
        defer { try? FileManager.default.removeItem(at: url) }
        let last = 119
        let bytes = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 200, height: 60)).pdfData { renderer in
            for index in 0...last {
                let height = index == 0 || index == last ? 60 : (index.isMultiple(of: 2) ? 500 : 350)
                renderer.beginPage(withBounds: CGRect(x: 0, y: 0, width: 200, height: height), pageInfo: [:])
                renderer.cgContext.setFillColor((index == last ? UIColor.red : UIColor.blue).cgColor)
                renderer.cgContext.fill(CGRect(x: 50, y: height / 2 - 12, width: 100, height: 24))
            }
        }
        try bytes.write(to: url)
        let source = IosManagedPublication(resourceID: "edges", displayTitle: "Edges", fileURL: url,
                                          byteCount: Int64(bytes.count), bookID: "book", assetID: "paper",
                                          namespace: "test", sourceFormat: .pdf)
        let document = try await IosPdfiumDocument.open(publication: source)
        var prefs = IosReaderPreferences()
        prefs.pdfFlow = .continuous
        prefs.pdfFit = .width
        prefs.pdfLockHorizontal = true
        let navigator = IosPdfiumNavigatorViewController(document: document, initialPageIndex: 0,
                                                         preferences: try XCTUnwrap(prefs.sharedPreferences?.pdf))
        defer { navigator.close() }
        navigator.view.frame = CGRect(x: 0, y: 0, width: 300, height: 360)
        navigator.view.layoutIfNeeded()
        let rendered = await navigator.ensureCurrentPageRendered()
        XCTAssertTrue(rendered)
        let scroll = try XCTUnwrap(navigator.view.subviews.compactMap { $0 as? UIScrollView }.first)
        let canvas = try XCTUnwrap(navigator.viewForZooming(in: scroll))
        var saved: [Int: CGPoint] = [:]
        navigator.onFocus = { saved[$0] = $1 }
        func assertCentered(_ page: Int) throws {
            let image = try XCTUnwrap(canvas.subviews.flatMap(\.subviews).compactMap { $0 as? UIImageView }.first {
                $0.accessibilityIdentifier == "reader.pdf.page.\(page)" && $0.image != nil
            })
            let tile = try XCTUnwrap(image.superview)
            XCTAssertEqual(tile.convert(tile.bounds, to: navigator.view).midY, 180, accuracy: 1)
            XCTAssertEqual(try XCTUnwrap(navigator.selectedFocus).y, 0.5, accuracy: 0.01)
            XCTAssertLessThanOrEqual(canvas.subviews.filter { !$0.isHidden }.count,
                                     Int(ReaderNavigationPolicy.shared.PDF_WINDOW_MAX_PAGES))
        }
        try assertCentered(0)
        navigator.setZoom(2)
        try assertCentered(0)
        let x = scroll.contentOffset.x
        for target in [last, 0, last] {
            let previous = navigator.pageIndex
            let priorFocus = try XCTUnwrap(navigator.selectedFocus)
            let end = scroll.contentSize.height - scroll.bounds.height
            navigator.scrollViewWillBeginDragging(scroll)
            // Move through unloaded pages without letting earlier renders complete.
            for fraction in [0.33, 0.75, 0.42, target == 0 ? 0.0 : 1.0] {
                scroll.contentOffset = CGPoint(x: x + 40, y: end * fraction)
            }
            navigator.scrollViewDidEndDragging(scroll, willDecelerate: false)
            XCTAssertEqual(scroll.contentOffset.x, x, accuracy: 0.5)
            XCTAssertEqual(saved[previous], priorFocus)
            let deadline = ContinuousClock.now.advanced(by: .seconds(4))
            while navigator.pageIndex != target, ContinuousClock.now < deadline {
                try await Task.sleep(for: .milliseconds(15))
            }
            XCTAssertEqual(navigator.pageIndex, target)
            try assertCentered(target)
            XCTAssertEqual(try XCTUnwrap(saved[target]).y, 0.5, accuracy: 0.01)
        }
        navigator.setZoom(1)
        try assertCentered(last)
        XCTAssertEqual(scroll.contentOffset.y + scroll.bounds.height, scroll.contentSize.height, accuracy: 1)
    }

    @MainActor
    func testPdfPreviewCancellationDoesNotCommitASeek() {
        var value = 0.25
        var commits = 0
        let slider = IosPdfSeekSlider(value: .init(get: { value }, set: { value = $0 }), enabled: true, tint: .blue,
                                      edit: { if !$0 { commits += 1 } }, cancel: { value = 0.25 })
        let coordinator = slider.makeCoordinator()
        let control = UISlider()
        coordinator.begin()
        control.value = 0.75
        coordinator.change(control)
        XCTAssertEqual(value, 0.75)
        coordinator.cancel()
        XCTAssertEqual(value, 0.25)
        XCTAssertEqual(commits, 0)
        coordinator.begin()
        coordinator.end(control)
        XCTAssertEqual(commits, 1)
    }

    func testOnlyCanonicalPageTopProgressionIsAccepted() {
        XCTAssertTrue(IosPdfPositionPolicy.accepts(pageProgression: 0))
        XCTAssertFalse(IosPdfPositionPolicy.accepts(pageProgression: 0.0001))
        XCTAssertFalse(IosPdfPositionPolicy.accepts(pageProgression: 1))
    }

    func testLocalPdfiumByteSourceReadsExactRandomRangesWithoutChangingOriginal() throws {
        let file = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(UUID().uuidString).pdf")
        let original = Data((0 ..< 251).map { UInt8($0) })
        try original.write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }

        let reader = try IosPdfiumLocalFileReader(fileURL: file)
        defer { reader.close() }

        XCTAssertEqual(reader.length, UInt64(original.count))
        XCTAssertEqual(read(reader, offset: 17, size: 31), original.subdata(in: 17 ..< 48))
        XCTAssertEqual(read(reader, offset: 233, size: 18), original.subdata(in: 233 ..< 251))
        XCTAssertNil(read(reader, offset: 250, size: 2))
        XCTAssertNil(read(reader, offset: 0, size: 0))
        XCTAssertEqual(try Data(contentsOf: file), original)
    }

    func testClosedLocalPdfiumByteSourceCannotRead() throws {
        let file = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(UUID().uuidString).pdf")
        try Data([1, 2, 3, 4]).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let reader = try IosPdfiumLocalFileReader(fileURL: file)

        reader.close()

        XCTAssertNil(read(reader, offset: 0, size: 1))
    }

    @MainActor
    func testLocalPdfOpensThroughRepositoryPdfiumDocument() async throws {
        #if canImport(ShukuPdfium)
        XCTAssertTrue(IosPdfiumFeatureFlags.nativeLibraryMatchesLock)
        let file = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(UUID().uuidString).pdf")
        let original = minimalPdf()
        try original.write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let managed = IosManagedPublication(
            resourceID: "resource-pdfium-local",
            displayTitle: "Local PDFium",
            fileURL: file,
            byteCount: Int64(original.count),
            bookID: "book-pdfium-local",
            assetID: "asset-pdfium-local",
            namespace: "namespace-pdfium-local",
            sourceFormat: .pdf
        )

        let document = try await IosPdfiumDocument.open(publication: managed)
        defer { document.close() }

        XCTAssertEqual(document.pageCount, 1)
        let size = try await document.pageSize(0)
        XCTAssertEqual(size.width, 200, accuracy: 0.01)
        XCTAssertEqual(size.height, 300, accuracy: 0.01)
        let blank = try await document.textPage(0)
        XCTAssertTrue(blank.text.isEmpty)
        XCTAssertTrue(blank.speech().isEmpty)
        XCTAssertEqual(try Data(contentsOf: file), original)
        #else
        XCTFail("The locked repository-owned ShukuPdfium artifact is required on physical iOS.")
        #endif
    }

    @MainActor
    func testLockedPdfiumDecodesUnicodeAndNewlinesAcrossIntrinsicRotations() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false)
        defer { try? FileManager.default.removeItem(at: folder) }
        var unrotated: ReaderPdfBox?
        for rotation in [0, 90, 180, 270] {
            let file = folder.appendingPathComponent("\(rotation).pdf")
            let data = minimalPdf(textRotation: rotation)
            try data.write(to: file)
            let document = try await IosPdfiumDocument.open(publication: IosManagedPublication(
                resourceID: "rotate-\(rotation)", displayTitle: "Text", fileURL: file,
                byteCount: Int64(data.count), bookID: "book", assetID: "asset", namespace: "fixture", sourceFormat: .pdf
            ))
            defer { document.close() }
            let page = try await document.textPage(0)
            XCTAssertTrue(page.text.contains("Café"))
            XCTAssertTrue(page.text.contains("Alpha"))
            XCTAssertTrue(page.text.contains(where: \.isNewline))
            let first = try XCTUnwrap(page.search(keyword: "C", caseSensitive: true, exact: true).first?.boxes.first)
            if rotation == 0 { unrotated = first }
            let reference = try XCTUnwrap(unrotated)
            let a = ReaderPdfPoint(x: reference.left, y: reference.top).rotate(degrees: Int32(rotation))
            let b = ReaderPdfPoint(x: reference.right, y: reference.bottom).rotate(degrees: Int32(rotation))
            XCTAssertEqual(first.left, min(a.x, b.x), accuracy: 0.00001)
            XCTAssertEqual(first.top, min(a.y, b.y), accuracy: 0.00001)
            XCTAssertEqual(first.right, max(a.x, b.x), accuracy: 0.00001)
            XCTAssertEqual(first.bottom, max(a.y, b.y), accuracy: 0.00001)
            XCTAssertEqual(try Data(contentsOf: file), data)
        }
    }

    @MainActor
    func testPdfNavigatorAppliesReaderThemeBackgroundBeforeAndAfterLoading() async throws {
        #if canImport(ShukuPdfium)
        let file = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(UUID().uuidString).pdf")
        let original = minimalPdf()
        try original.write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let managed = IosManagedPublication(
            resourceID: "resource-pdfium-theme",
            displayTitle: "PDF theme",
            fileURL: file,
            byteCount: Int64(original.count),
            bookID: "book-pdfium-theme",
            assetID: "asset-pdfium-theme",
            namespace: "namespace-pdfium-theme",
            sourceFormat: .pdf
        )
        let document = try await IosPdfiumDocument.open(publication: managed)
        let navigator = IosPdfiumNavigatorViewController(document: document, initialPageIndex: 0,
                                                        preferences: try XCTUnwrap(IosReaderPreferences().sharedPreferences?.pdf))
        defer { navigator.close() }
        let warmBackground = UIColor(red: 0.992, green: 0.965, blue: 0.918, alpha: 1)
        navigator.setReaderBackgroundColor(warmBackground)

        navigator.loadViewIfNeeded()

        XCTAssertEqual(navigator.view.backgroundColor, warmBackground)
        let scrollView = try XCTUnwrap(navigator.view.subviews.compactMap { $0 as? UIScrollView }.first)
        XCTAssertEqual(scrollView.backgroundColor, warmBackground)

        let greenBackground = UIColor(red: 0.91, green: 0.94, blue: 0.89, alpha: 1)
        navigator.setReaderBackgroundColor(greenBackground)
        XCTAssertEqual(navigator.view.backgroundColor, greenBackground)
        XCTAssertEqual(scrollView.backgroundColor, greenBackground)

        navigator.view.frame = CGRect(x: 0, y: 0, width: 400, height: 300)
        navigator.view.layoutIfNeeded()
        let rendered = await navigator.ensureCurrentPageRendered()
        XCTAssertTrue(rendered)
        XCTAssertEqual(scrollView.contentSize.width, 200, accuracy: 1)
        XCTAssertEqual(scrollView.contentInset.left, 100, accuracy: 1)
        navigator.setZoom(1.5)
        XCTAssertEqual(scrollView.contentInset.left, 50, accuracy: 1)
        XCTAssertEqual(scrollView.contentInset.top, 0, accuracy: 1)
        XCTAssertEqual(scrollView.contentSize.height, 450, accuracy: 1)
        #else
        XCTFail("The locked repository-owned ShukuPdfium artifact is required on physical iOS.")
        #endif
    }

    func testPdfiumNeedDataWithoutANewRangeHintRetriesInsteadOfReportingEngineFailure() async throws {
        #if canImport(ShukuPdfium)
        let probe = PdfAvailabilityProbe()

        try await IosPdfiumDocument.driveAvailability(
            step: { await probe.nextStatus() },
            drainRequested: { await probe.drainWithoutRequest() }
        )

        let counts = await probe.counts()
        XCTAssertEqual(counts.steps, 2)
        XCTAssertEqual(counts.drains, 1)
        #else
        XCTFail("The locked repository-owned ShukuPdfium artifact is required on physical iOS.")
        #endif
    }

    @MainActor
    func testReadiumRuntimeHasNoPdfFallback() async throws {
        let managed = IosManagedPublication(
            resourceID: "resource-no-readium-pdf",
            displayTitle: "No Readium PDF",
            fileURL: URL(fileURLWithPath: "/not-opened-by-readium.pdf"),
            byteCount: 1,
            bookID: nil,
            assetID: nil,
            namespace: nil,
            sourceFormat: .pdf
        )

        do {
            _ = try await IosReadiumRuntime().open(managed)
            XCTFail("PDF must never enter the Readium/PDFKit runtime.")
        } catch let failure as IosReaderFailure {
            XCTAssertEqual(failure.code, .unsupportedFormat)
        }
    }

    func testPageCountBindingIsSourceScoped() throws {
        let suite = "PdfReaderTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = IosPdfPageCountStore(defaults: defaults)
        store.save(pageCount: 7, resourceID: "resource-pdf")

        XCTAssertEqual(store.load(resourceID: "resource-pdf"), 7)
        XCTAssertNil(store.load(resourceID: "another-resource"))
    }

    func testChangingReadingUnitRetainsDocumentBytesUntilClose() throws {
        let cache = ErmaoShared.PdfRangeMemory()
        let source = try remoteSource()
        let identity = ErmaoShared.PdfRangeCacheIdentity(namespace: source.namespace_, resourceId: source.resourceId)
        cache.activateUnit(pageIndex: 0)
        try cache.writeAlignedRange(identity: identity, begin: 0, bytes: KotlinByteArray(size: 32), expectedEpoch: nil)
        cache.activateUnit(pageIndex: 1)
        XCTAssertNotNil(cache.readCached(identity: identity, offset: 0, count: 1))
        cache.clear()
        XCTAssertNil(cache.readCached(identity: identity, offset: 0, count: 1))
    }

    func testRangeCacheReadsOnlyCompleteCachedBytes() throws {
        let cache = ErmaoShared.PdfRangeMemory()
        let source = try remoteSource()
        let identity = ErmaoShared.PdfRangeCacheIdentity(namespace: source.namespace_, resourceId: source.resourceId)
        let chunk = KotlinByteArray(size: Int32(Int64(256 * 1024)))
        for index in 0 ..< chunk.size { chunk.set(index: index, value: 7) }

        try cache.writeAlignedRange(identity: identity, begin: 0, bytes: chunk, expectedEpoch: nil)

        XCTAssertEqual(cache.readCached(identity: identity, offset: 11, count: 16)?.foundationData(), Data(repeating: 7, count: 16))
        XCTAssertNil(cache.readCached(
            identity: identity,
            offset: Int64(256 * 1024),
            count: 1
        ))
    }

    func testRangeCacheRemovesPreviousAuthorizationNamespace() throws {
        let cache = ErmaoShared.PdfRangeMemory()
        let previous = ErmaoShared.PdfRangeCacheIdentity(namespace: try remoteSource(authorizationVersion: 1).namespace_, resourceId: "resource-pdf")
        let current = ErmaoShared.PdfRangeCacheIdentity(namespace: try remoteSource(authorizationVersion: 2).namespace_, resourceId: "resource-pdf")
        try cache.writeAlignedRange(identity: previous, begin: 0, bytes: KotlinByteArray(size: 32), expectedEpoch: nil)

        cache.activateNamespace(namespace: current.namespace_)

        XCTAssertNil(cache.readCached(identity: previous, offset: 0, count: 1))
    }

    private func remoteSource(authorizationVersion: Int64 = 2) throws -> ErmaoShared.RemoteByteRangeReaderSource {
        let namespace = ErmaoShared.PublicKt.createReaderSyncNamespace(
            serverIdentity: "server",
            userId: "user",
            authorizationVersion: authorizationVersion
        )
        return ErmaoShared.RemoteByteRangeReaderSource(
            resourceId: "resource-pdf",
            displayTitle: "PDF",
            bookId: "work-pdf",
            assetId: "asset-pdf",
            namespace: namespace,
            apiPath: "/api/assets/asset-pdf",
            expectedSizeBytes: 2 * Int64(256 * 1024)
        )
    }

    private func minimalPdf(textRotation: Int? = nil) -> Data {
        let font = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >> >>"
        let resources = textRotation.map { "/Rotate \($0) /Resources << \(font) >>" } ?? "/Resources <<>>"
        let content = textRotation == nil ? "" : #"BT /F1 16 Tf 30 240 Td (Caf\351) Tj 0 -30 Td (Alpha) Tj ET"#

        var body = "%PDF-1.4\n"
        var offsets: [Int] = [0]
        let objects = [
            "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n",
            "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n",
            "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] \(resources) /Contents 4 0 R >>\nendobj\n",
            "4 0 obj\n<< /Length \(content.utf8.count) >>\nstream\n\(content)\nendstream\nendobj\n",
        ]
        for object in objects {
            offsets.append(body.utf8.count)
            body += object
        }
        let xrefOffset = body.utf8.count
        body += "xref\n0 5\n0000000000 65535 f \n"
        for offset in offsets.dropFirst() {
            body += String(format: "%010d 00000 n \n", offset)
        }
        body += "trailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n\(xrefOffset)\n%%EOF\n"
        return Data(body.utf8)
    }

    private func read(
        _ reader: IosPdfiumLocalFileReader,
        offset: UInt64,
        size: UInt64
    ) -> Data? {
        guard size > 0, size <= UInt64(Int.max) else { return nil }
        var data = Data(count: Int(size))
        let copied = data.withUnsafeMutableBytes { buffer in
            guard let destination = buffer.baseAddress else { return false }
            return reader.copy(offset: offset, size: size, destination: destination)
        }
        return copied ? data : nil
    }
}

private final class OfflinePdfBookmarkPort: ErmaoShared.ReaderBookmarkSyncPort {
    var notes: (any ErmaoShared.ReaderNoteSyncPort)? { nil }
    var preferences: (any ErmaoShared.ReaderPreferenceSyncPort)? { nil }

    func load(target: ReaderBookmarkSyncTarget) async throws -> ReaderBookmarkSyncResponse {
        ReaderBookmarkSyncResponse(succeeded: false, bookmarks: [], failureCode: "offline", etag: nil)
    }

    func replace(target: ReaderBookmarkSyncTarget, bookmarks: [ReaderBookmark], ifMatch: String?) async throws -> ReaderBookmarkSyncResponse {
        try await load(target: target)
    }
}

#if canImport(ShukuPdfium)
private actor PdfAvailabilityProbe {
    private var stepCount = 0
    private var drainCount = 0

    func nextStatus() -> ShukuPdfiumStatus {
        stepCount += 1
        return stepCount == 1 ? SHUKU_PDFIUM_NEED_DATA : SHUKU_PDFIUM_OK
    }

    func drainWithoutRequest() -> Bool {
        drainCount += 1
        return false
    }

    func counts() -> (steps: Int, drains: Int) {
        (stepCount, drainCount)
    }
}
#endif
