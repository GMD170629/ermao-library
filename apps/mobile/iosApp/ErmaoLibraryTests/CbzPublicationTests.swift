import Combine
import Foundation
import UIKit
import UIKit.UIGestureRecognizerSubclass
import XCTest
import zlib
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumShared
@testable import ErmaoLibrary

final class CbzPublicationTests: XCTestCase {
    func testEmptyBookmarkCollectionKeepsPendingDeletionUntilConfirmed() throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        func store() -> IosReaderBookmarkStore {
            IosReaderBookmarkStore(serverIdentity: "fixture", userID: "user", resourceID: suite, defaults: defaults)
        }
        let deleted = ["comic:position:pages/17:17"]
        XCTAssertTrue(store().save(snapshot: ErmaoShared.ReaderBookmarkSnapshot(bookmarks: [], pendingIds: deleted)))
        let reloaded = try XCTUnwrap(store().load())
        XCTAssertTrue(reloaded.hasPending)
        XCTAssertEqual(reloaded.pendingIds, deleted)
        XCTAssertTrue(store().save(snapshot: ErmaoShared.ReaderBookmarkSnapshot(bookmarks: [], pendingIds: nil)))
        let legacy = try XCTUnwrap(store().load())
        XCTAssertTrue(legacy.hasPending)
        XCTAssertNil(legacy.pendingIds)
        XCTAssertTrue(store().save(snapshot: ErmaoShared.ReaderBookmarkSnapshot(bookmarks: [], pendingIds: [])))
        XCTAssertFalse(try XCTUnwrap(store().load()).hasPending)
    }

    @MainActor
    func testComicLinksAndNumberedLocatorsResolveTheSamePhysicalPage() throws {
        let lookup = ErmaoShared.ComicPageIndex(readingOrder: (0 ..< 42).map { "pages/\($0)" })
        for json in [
            #"{"href":"pages/17","type":"image/png","locations":{"progression":0}}"#,
            #"{"href":"pages/17","type":"image/png","locations":{"position":18}}"#,
            #"{"href":"pages/17?variant=original#fragment","type":"image/png","locations":{"position":17}}"#,
            #"{"href":"archive/0018.png","type":"image/png","locations":{"position":18}}"#,
        ] {
            let opaque = try ErmaoShared.PublicKt.createReaderOpaqueLocator(payloadJson: json)
            let locator = try XCTUnwrap(ReadiumSwiftLocatorMapper().locator(from: opaque))
            let page = try XCTUnwrap(lookup.pageReference(for: locator))
            XCTAssertEqual(page.pageIndex, 17)
            XCTAssertEqual(page.bookmarkId, "comic:position:pages/17:17")
        }
    }

    @MainActor
    func testComicSessionRestoresAndroidLinkAndReopensBookmarksWithUndo() async throws {
        let resource = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: resource))
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(resource)
        defer {
            defaults.removePersistentDomain(forName: resource)
            try? FileManager.default.removeItem(at: root)
        }
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "reader-pages", withExtension: "cbr"))
        let pages = try IosCbzArchiveIndex(fileURL: url).pages
        let store = try IosManagedPublicationStore(root: root)
        _ = try await store.importPublication(
            from: url, resourceID: resource, displayTitle: "Comic", sourceFormat: .cbr, namespace: "fixture",
            parserVersion: IosManagedPublicationStore.parserVersion,
            normalizationVersion: IosManagedPublicationStore.normalizationVersion
        )
        let bookmarks = IosReaderBookmarkStore(
            serverIdentity: "fixture", userID: "user", resourceID: resource, defaults: defaults
        )
        func open(_ href: String, line: Double = 0, atEnd: Bool? = nil) async throws -> IosComicReaderSession {
            let opaque = try ErmaoShared.PublicKt.createReaderOpaqueLocator(
                payloadJson: #"{"href":"\#(href)","type":"image/png","locations":{"progression":\#(line)}}"#
            )
            let snapshot = ErmaoShared.ReaderProgressSnapshotV5(
                resourceId: resource, clientId: "android", revision: 1,
                mutationId: "58a3ac3c-52d0-41ed-9c85-0524b532f25b",
                capturedAtEpochMillis: 300, receivedAtEpochMillis: 500,
                position: ErmaoShared.ReaderPositionReport(
                    locator: opaque,
                    presentation: ErmaoShared.ReaderPositionPresentation(
                        displayPercent: 0, totalProgression: 0, currentHref: nil,
                        chapter: nil, page: nil, playback: nil
                    )
                )
            )
            let preferences = IosReaderPreferencesStore(serverIdentity: "fixture", userID: "user", defaults: defaults)
            preferences.bindComic(bookID: "book", resourceID: resource, access: nil)
            let session = IosComicReaderSession(
                resourceID: resource, displayTitle: "Comic", pages: pages, preferences: preferences.load(),
                preferencesStore: preferences,
                managedStore: store, progressStore: IosNonBlockingReaderProgressStore(),
                bookmarkStore: bookmarks, remoteSnapshot: snapshot,
                initialTarget: atEnd.map { ErmaoShared.ReaderNavigationTargetVolumeEdge(atEnd: $0) },
                namespaceKey: "fixture", bookID: "book",
                publishProgressUpdate: { _ in }, deviceIdentity: IosReaderDeviceIdentity(defaults: defaults)
            )
            await session.open()
            return session
        }
        let first = try await open("pages/1")
        XCTAssertEqual(first.phase, .reading)
        XCTAssertTrue(first.controlCapabilities.supportsBookmarks)
        let comicNavigator = try XCTUnwrap(first.navigator)
        let center = CGPoint(x: comicNavigator.view.bounds.midX, y: comicNavigator.view.bounds.midY)
        try assertReaderMenuGestures(in: comicNavigator.view, session: first)
        first.comicNavigator(comicNavigator, didTapAt: center)
        XCTAssertTrue(first.controlsVisible)
        first.comicNavigator(comicNavigator, didTapAt: center)
        XCTAssertFalse(first.controlsVisible)
        let press = try XCTUnwrap(comicNavigator.view.gestureRecognizers?.compactMap { $0 as? UILongPressGestureRecognizer }.first)
        let openedTools = expectation(description: "Holding a page opens its tools before release")
        let observation = first.$pageTarget.compactMap { $0 }.first().sink { _ in openedTools.fulfill() }
        press.state = .began
        await fulfillment(of: [openedTools], timeout: 1)
        observation.cancel()
        XCTAssertEqual(first.pageTarget?.index, 1)
        press.state = .ended
        first.pageTarget = nil
        XCTAssertEqual(first.pageIndex, 1)
        await first.toggleCurrentBookmark()
        XCTAssertTrue(first.currentBookmarkActive)
        let saved = try XCTUnwrap(first.bookmarks.first)
        XCTAssertEqual(saved.id, "comic:position:pages/1:1")
        let report = try XCTUnwrap(bookmarks.load()?.bookmarks.first?.position)
        XCTAssertEqual(report.presentation.page?.number, 2)
        let locator = try XCTUnwrap(ReadiumSwiftLocatorMapper().locator(from: report.locator))
        XCTAssertEqual(locator.locations.position, 2)

        let region = ErmaoShared.ComicPageRegion(left: 0.25, top: 0.5, right: 0.75, bottom: 0.875)
        XCTAssertTrue(first.bookmarkOwner?.rename(id: saved.id, name: "Map") == true)
        XCTAssertEqual(first.bookmarks.count, 1)
        XCTAssertEqual(first.bookmarks.first?.label, "Map")
        XCTAssertEqual(first.bookmarks.first?.id, saved.id)
        try await first.close()

        // Older readers saved a source rectangle in the locator of a normal page bookmark.
        let legacyLocator = try ErmaoShared.PublicKt.createReaderOpaqueLocator(
            payloadJson: #"{"href":"pages/1","type":"image/png","locations":{"position":2,"fragments":["xywh=percent:25,50,50,37.5"]}}"#
        )
        let legacy = ErmaoShared.ReaderBookmark(
            id: saved.id, position: ErmaoShared.ReaderPositionReport(locator: legacyLocator, presentation: report.presentation),
            label: "Map", createdAt: saved.createdAt, comicPage: nil
        )
        XCTAssertTrue(bookmarks.save(snapshot: ErmaoShared.ReaderBookmarkSnapshot(bookmarks: [legacy], pendingIds: [])))
        let second = try await open("pages/0")
        XCTAssertFalse(second.currentBookmarkActive)
        let jumped = await second.goToBookmark(id: saved.id)
        XCTAssertTrue(jumped)
        XCTAssertEqual(second.pageIndex, 1)
        XCTAssertEqual(second.pageTarget?.index, 1)
        XCTAssertEqual(second.pageTarget?.region, region)
        XCTAssertEqual(second.bookmarks.first?.label, "Map")
        second.pageTarget = nil
        second.activeControlPanel = .bookmarks
        let samePage = await second.goToBookmark(id: saved.id)
        XCTAssertTrue(samePage)
        XCTAssertNil(second.pageTarget)
        second.activeControlPanel = nil
        second.presentPendingBookmarkPreview()
        XCTAssertEqual(second.pageTarget?.region, region)
        second.pageTarget = nil
        second.presentPendingBookmarkPreview()
        XCTAssertNil(second.pageTarget)
        second.openTools(jump: true)
        XCTAssertTrue(second.pageTarget?.jump == true)
        second.pageTarget = nil
        second.removeBookmark(id: saved.id)
        XCTAssertTrue(second.bookmarks.isEmpty)
        XCTAssertTrue(second.canUndoControlBookmark)
        second.undoControlBookmark()
        XCTAssertTrue(second.currentBookmarkActive)
        await second.toggleCurrentBookmark()
        XCTAssertTrue(second.bookmarks.isEmpty)
        try await second.close()

        // An explicit volume turn supersedes a saved locator in the middle of this resource.
        for atEnd in [false, true] {
            let target = try await open("pages/1", atEnd: atEnd)
            XCTAssertEqual(target.pageIndex, atEnd ? pages.count - 1 : 0)
            let navigator = try XCTUnwrap(target.navigator)
            var turns: [Bool] = []
            navigator.turnVolume = { turns.append($0); return true }
            if atEnd { await target.goNext() } else { await target.goPrevious() }
            XCTAssertEqual(turns, [atEnd])
            XCTAssertEqual(target.pageIndex, atEnd ? pages.count - 1 : 0)
            try await target.close()
        }

        let fromWeb = try await open("pages/1", line: 0.42)
        XCTAssertEqual(fromWeb.pageIndex, 1)
        XCTAssertEqual(fromWeb.preferences.comicFlow, .scrolled)
        let offset = try XCTUnwrap(fromWeb.navigator?.currentLocation?.locations.progression)
        XCTAssertEqual(offset, 0.42, accuracy: 0.000001)
        await fromWeb.setLandscape(true)
        XCTAssertEqual(fromWeb.preferences.comicFlow, .scrolled)
        try await fromWeb.close()

        let invalid = try await open("pages/missing")
        XCTAssertEqual(invalid.phase, .failed(.locationRestoreFailed))
        XCTAssertNil(invalid.navigator)
        try await invalid.close()
    }

    private func container(_ name: String, _ fileExtension: String) throws -> URL {
        try XCTUnwrap(Bundle(for: Self.self).url(
            forResource: name, withExtension: fileExtension, subdirectory: "comic-containers"
        ))
    }

    @MainActor
    func testGuidedFocusSurvivesGroupedRowsAndPrefersAnInsetOverItsBackdrop() {
        let image = UIImage()
        let whole = CGRect(x: 0, y: 0, width: 1, height: 1)
        // The second stop's centre falls in the first stop's context padding.
        let rows = [CGRect(x: 0, y: 0, width: 1, height: 0.93), CGRect(x: 0, y: 0.84, width: 1, height: 0.16)]
        var landscape = IosComicGuide(page: 3, index: 1)
        landscape.resolve(image: image, panels: rows)
        var portrait = IosComicGuide(page: 3, index: 1, point: landscape.focus)
        portrait.resolve(image: image, panels: [whole])
        XCTAssertEqual(portrait.index, 0)
        XCTAssertEqual(portrait.focus, landscape.focus)
        var restored = IosComicGuide(page: 3, index: 0, point: portrait.focus)
        restored.resolve(image: image, panels: rows)
        XCTAssertEqual(restored.index, 1)

        var partial = IosComicGuide(page: 3, index: 1, point: landscape.focus)
        partial.resolve(image: image, panels: [
            CGRect(x: 0, y: 0, width: 1, height: 0.3),
            CGRect(x: 0, y: 0.3, width: 1, height: 0.7),
        ])
        var expanded = IosComicGuide(page: 3, index: partial.index, point: partial.focus)
        expanded.resolve(image: image, panels: rows)
        XCTAssertEqual(expanded.index, 1)
        var unselected = IosComicGuide(page: 3, index: 0)
        unselected.resolve(image: image, panels: [whole])
        XCTAssertNil(unselected.focus)

        let inset = CGRect(x: 0.65, y: 0.12, width: 0.25, height: 0.52)
        for panels in [[whole, inset], [inset, whole]] {
            var guide = IosComicGuide(page: 4, index: 0, point: CGPoint(x: 0.8, y: 0.3))
            guide.resolve(image: image, panels: panels)
            XCTAssertEqual(guide.panels[guide.index], inset)
            var outside = IosComicGuide(page: 4, index: 0, point: CGPoint(x: 0.2, y: 0.3))
            outside.resolve(image: image, panels: panels)
            XCTAssertEqual(outside.panels[outside.index], whole)
        }
    }

    @MainActor
    func testGuidedReadingFollowsPhysicalPagesAndKeepsThePanelLocal() async throws {
        let resource = UUID().uuidString
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(resource)
        let defaults = try XCTUnwrap(UserDefaults(suiteName: resource))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: 200, height: 320), format: format)
        func page(_ rects: [CGRect]) -> Data {
            renderer.pngData { context in
                UIColor.white.setFill()
                context.fill(CGRect(x: 0, y: 0, width: 200, height: 320))
                UIColor.darkGray.setFill()
                rects.forEach { context.fill($0) }
            }
        }
        let data = page([CGRect(x: 8, y: 8, width: 86, height: 150),
                         CGRect(x: 106, y: 8, width: 86, height: 150),
                         CGRect(x: 8, y: 170, width: 184, height: 142)])
        let url = try makeArchive([Entry(name: "1.png", bytes: data),
                                   Entry(name: "2.png", bytes: page([CGRect(x: 0, y: 0, width: 200, height: 320)]))])
        defer {
            defaults.removePersistentDomain(forName: resource)
            try? FileManager.default.removeItem(at: root)
            try? FileManager.default.removeItem(at: url)
        }
        let pages = try IosCbzArchiveIndex(fileURL: url).pages
        let store = try IosManagedPublicationStore(root: root)
        _ = try await store.importPublication(
            from: url, resourceID: resource, displayTitle: "Comic", sourceFormat: .cbz, namespace: "fixture",
            parserVersion: IosManagedPublicationStore.parserVersion,
            normalizationVersion: IosManagedPublicationStore.normalizationVersion
        )
        let prefs = IosReaderPreferencesStore(serverIdentity: "fixture", userID: "user", defaults: defaults)
        prefs.bindComic(bookID: "book", resourceID: resource, access: nil)
        var reports = 0
        func open() async -> IosComicReaderSession {
            let reader = IosComicReaderSession(
                resourceID: resource, displayTitle: "Comic", pages: pages, preferences: prefs.load(),
                preferencesStore: prefs, managedStore: store, progressStore: IosNonBlockingReaderProgressStore(),
                remoteSnapshot: nil, namespaceKey: "fixture", bookID: "book",
                publishProgressUpdate: { _ in reports += 1 }, deviceIdentity: IosReaderDeviceIdentity(defaults: defaults)
            )
            await reader.open()
            reader.navigator?.loadViewIfNeeded()
            return reader
        }
        let reader = await open()
        XCTAssertNil(reader.guide)
        XCTAssertEqual(reader.doubleTapAction, .off)
        let navigator = try XCTUnwrap(reader.navigator)
        let doubleTap = try XCTUnwrap(navigator.view.gestureRecognizers?.compactMap { $0 as? UITapGestureRecognizer }
            .first { $0.numberOfTapsRequired == 2 })
        XCTAssertFalse(doubleTap.isEnabled)
        reader.doubleTapAction = .zoom
        XCTAssertTrue(doubleTap.isEnabled)
        XCTAssertEqual(navigator.doubleTapAction, .zoom)
        XCTAssertEqual(prefs.doubleTapAction, .zoom)
        reader.doubleTapAction = .guide
        XCTAssertEqual(navigator.doubleTapAction, .guide)
        reader.start()
        reader.comicNavigator(navigator, didRequest: .guide(0, CGPoint(x: 0.75, y: 0.2)))
        await reader.loadGuide()
        XCTAssertEqual(reader.auto, .off)
        XCTAssertFalse(reader.controlsVisible)
        XCTAssertEqual(reader.guide?.panels.count, 3)
        XCTAssertEqual(reader.guide?.index, 1)
        let image = try XCTUnwrap(reader.guide?.image)
        let bounds = CGSize(width: 400, height: 800)
        reader.handleTap(CGPoint(x: 200, y: 400), in: bounds)
        XCTAssertTrue(reader.controlsVisible)
        reader.handleTap(CGPoint(x: 200, y: 400), in: bounds)
        reader.handleTap(CGPoint(x: 370, y: 400), in: bounds)
        XCTAssertEqual(reader.guide?.index, 2)
        XCTAssertTrue(reader.guide?.image === image)
        XCTAssertEqual(reader.pageIndex, 0)
        await reader.flushProgress()
        XCTAssertEqual(reports, 0)
        await reader.goNext()
        await reader.loadGuide()
        XCTAssertEqual(reader.pageIndex, 1)
        XCTAssertEqual(reader.guide?.panels, [CGRect(x: 0, y: 0, width: 1, height: 1)])
        XCTAssertFalse(reader.canTurn(forward: true))
        // A hidden horizontal pager must leave the focused page in place after a round trip through landscape.
        let pager = try XCTUnwrap(navigator.view.subviews.compactMap { $0 as? UICollectionView }.first)
        for size in [CGSize(width: 844, height: 380), CGSize(width: 390, height: 804)] {
            navigator.view.frame = CGRect(origin: .zero, size: size)
            navigator.view.setNeedsLayout()
            navigator.view.layoutIfNeeded()
            pager.layoutIfNeeded()
            let visible = try XCTUnwrap(pager.layoutAttributesForItem(at: IndexPath(item: 1, section: 0)))
            XCTAssertEqual(visible.size, size)
            XCTAssertEqual(visible.frame.midX, pager.bounds.midX, accuracy: 0.5)
        }
        await reader.goPrevious()
        await reader.loadGuide()
        XCTAssertEqual(reader.pageIndex, 0)
        XCTAssertEqual(reader.guide?.index, 2)
        await reader.goPrevious()
        let focus = try XCTUnwrap(reader.guide?.focus)
        try await reader.close()

        // Changing the fallback direction from another book reorders the panels.
        // The local anchor must still select the original artwork.
        let otherBook = IosReaderPreferencesStore(serverIdentity: "fixture", userID: "user", defaults: defaults)
        otherBook.bindComic(bookID: "other", resourceID: resource, access: nil)
        XCTAssertTrue(otherBook.saveDefaultComicDirection(.rtl))
        let reversed = await open()
        await reversed.loadGuide()
        XCTAssertEqual(reversed.guide?.index, 0)
        XCTAssertEqual(reversed.guide?.focus, focus)
        try await reversed.close()
        XCTAssertTrue(otherBook.saveDefaultComicDirection(.ltr))

        let reopened = await open()
        await reopened.loadGuide()
        XCTAssertEqual(reopened.guide?.index, 1)
        XCTAssertEqual(reopened.doubleTapAction, .guide)
        var rtl = reopened.preferences
        rtl.comicDirection = .rtl
        let applied = await reopened.applyPreferences(rtl)
        XCTAssertTrue(applied)
        await reopened.loadGuide()
        XCTAssertEqual(reopened.guide?.index, 0)
        reopened.handleTap(CGPoint(x: 20, y: 400), in: bounds)
        XCTAssertEqual(reopened.guide?.index, 1)
        XCTAssertNotEqual(reopened.guide?.focus, focus)
        XCTAssertEqual(otherBook.doubleTapAction, .guide)
        XCTAssertEqual(otherBook.load().comicDirection, .ltr)
        XCTAssertNil(otherBook.guidedPanel(resource: resource, page: 0))
        XCTAssertEqual(prefs.guidedPanel(resource: "next-volume", page: 0)?.index, 0)
        reopened.comicNavigator(try XCTUnwrap(reopened.navigator), didRequest: .escape)
        XCTAssertNil(reopened.guide)
        XCTAssertNil(prefs.guidedPanel(resource: resource, page: 0))
        XCTAssertEqual(reopened.pageIndex, 0)
        _ = await reopened.resetPreferences()
        XCTAssertEqual(reopened.doubleTapAction, .off)
        XCTAssertEqual(reopened.navigator?.doubleTapAction, .off)
        XCTAssertEqual(otherBook.doubleTapAction, .off)
        try await reopened.close()
    }

    @MainActor
    func testNestedSevenZipKeepsSubvolumeOrderAndDecodesModernPages() throws {
        let url = try container("nested", "cb7")
        let index = try IosCbzArchiveIndex(fileURL: url)
        XCTAssertEqual(index.pages.map(\.resourceHref), ["pages/0", "pages/1", "pages/2"])
        XCTAssertEqual(index.pages.map(\.title), ["2.cbz!/2.avif", "2.cbz!/10.heic", "10.png"])
        XCTAssertEqual(index.pages.map(\.mediaType), ["image/avif", "image/heic", "image/png"])
        XCTAssertEqual(index.readingDirection, "rtl")
        let core = try IosArchiveCore(fileURL: url)
        defer { core.close() }
        for sourceIndex in index.sourceIndices {
            XCTAssertNotNil(UIImage(data: try core.readPage(at: sourceIndex))?.cgImage)
        }
    }

    @MainActor
    func testProtectedZipAndRarRetryWithTheSameOriginal() throws {
        for fileExtension in ["cbz", "cbr"] {
            let url = try container("locked", fileExtension)
            XCTAssertThrowsError(try IosArchiveCore(fileURL: url)) { error in
                XCTAssertEqual((error as? IosArchiveCoreFailure)?.stableCode, "COMIC_PASSWORD_REQUIRED")
            }
            XCTAssertThrowsError(try IosArchiveCore(fileURL: url, password: "wrong")) { error in
                XCTAssertEqual((error as? IosArchiveCoreFailure)?.stableCode, "COMIC_PASSWORD_INVALID")
            }
            let core = try IosArchiveCore(fileURL: url, password: "reader-fixture")
            defer { core.close() }
            XCTAssertEqual(core.pages.count, 1)
            XCTAssertNotNil(UIImage(data: try core.readPage(at: 0))?.cgImage)
        }
    }

    @MainActor
    func testImageBooksReopenTheFourthPictureEvenWhenAllPicturesShareOneLink() async throws {
        let formats: [(String, ErmaoShared.ReaderSourceFormat)] = [("epub", .epub), ("mobi", .mobi)]
        for (fileExtension, format) in formats {
            let url = try container("pictures", fileExtension)
            let managed = IosManagedPublication(
                resourceID: "pictures-\(fileExtension)", displayTitle: "Pictures", fileURL: url,
                byteCount: Int64(try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0),
                bookID: nil, assetID: nil, namespace: nil, sourceFormat: format
            )
            let opened = try await IosReadiumRuntime().open(managed)
            do {
                let inspected = try await IosImageBook.inspect(opened.publication, current: nil)
                let book = try XCTUnwrap(inspected)
                XCTAssertEqual(book.pages.count, 4)
                let page = try XCTUnwrap(book.pages.last)
                let imageURL = try XCTUnwrap(page.imageHref.flatMap { AnyURL(string: $0) })
                let link = try XCTUnwrap(book.publication.linkWithHREF(imageURL))
                let resource = try XCTUnwrap(book.publication.get(link))
                let bytes = try await IosComicResourceBox(resource).resource.read().get()
                XCTAssertNotNil(UIImage(data: bytes)?.cgImage)
                let index = ErmaoShared.ComicPageIndex(readingOrder: book.pages.map(\.resourceHref))
                let image = Locator(
                    href: try XCTUnwrap(AnyURL(string: page.resourceHref)),
                    mediaType: try XCTUnwrap(MediaType(page.mediaType)),
                    locations: .init(progression: 0.42, position: 4, otherLocations: index.chapterLocation(for: page))
                )
                let mapper = ReadiumSwiftLocatorMapper()
                let saved = try XCTUnwrap(mapper.locator(from: mapper.opaqueLocator(from: image)))
                let restored = try await IosImageBook.inspect(opened.publication, current: saved)
                XCTAssertEqual(restored?.initialPage, 3)
                XCTAssertEqual(restored?.initialOffset, 0.42)
                let chapter = IosImageBook.ebookLocator(saved)
                XCTAssertEqual(chapter.locations.progression, fileExtension == "mobi" ? 0.75 : 0)
                XCTAssertEqual(index.pageReference(for: chapter)?.pageIndex, 3)
            } catch {
                await opened.close()
                throw error
            }
            await opened.close()
        }
    }

    func testBuildsCanonicalNaturalPageIndex() throws {
        let url = try makeArchive([
            Entry(name: "pages/10.png", bytes: Data([1])),
            Entry(name: "pages/2.jpg", bytes: Data([2])),
            Entry(name: "ComicInfo.xml", bytes: Data("<ComicInfo><Manga>YesAndRightToLeft</Manga></ComicInfo>".utf8)),
            Entry(name: "credits.txt", bytes: Data("Credits".utf8)),
        ])
        defer { try? FileManager.default.removeItem(at: url) }
        let index = try IosCbzArchiveIndex(fileURL: url)
        XCTAssertEqual(index.pages.map(\.resourceHref), ["pages/0", "pages/1"])
        XCTAssertEqual(index.pages.map(\.pageIndex), [0, 1])
        XCTAssertEqual(index.readingDirection, "rtl")
        let archive = try IosArchiveCore(fileURL: url)
        defer { archive.close() }
        XCTAssertEqual(try index.sourceIndices.map { try archive.readPage(at: $0) }, [Data([2]), Data([1])])
        XCTAssertNoThrow(try index.requireCanonicalPages(index.pages))
        XCTAssertThrowsError(try index.requireCanonicalPages(Array(index.pages.reversed())))
    }

    func testCaseDistinctArchivePagesKeepSeparateBytes() throws {
        let url = try makeArchive([
            Entry(name: "Page.jpg", bytes: Data([1])), Entry(name: "page.jpg", bytes: Data([2])),
        ])
        defer { try? FileManager.default.removeItem(at: url) }
        let index = try IosCbzArchiveIndex(fileURL: url)
        let archive = try IosArchiveCore(fileURL: url)
        defer { archive.close() }
        XCTAssertEqual(index.pages.count, 2)
        XCTAssertEqual(try Set(index.sourceIndices.map { try archive.readPage(at: $0) }), [Data([1]), Data([2])])
    }

    func testRejectsTraversalDuplicateEncryptedAndSymlinkEntries() throws {
        for entries in [
            [Entry(name: "../page.jpg", bytes: Data([1]))],
            [Entry(name: "./page.jpg", bytes: Data([1])), Entry(name: "page.jpg", bytes: Data([2]))],
            [Entry(name: "page.jpg", bytes: Data([1]), flags: 1)],
            [Entry(name: "page.jpg", bytes: Data([1]), unixMode: 0xA000)],
        ] {
            let url = try makeArchive(entries)
            defer { try? FileManager.default.removeItem(at: url) }
            XCTAssertThrowsError(try IosCbzArchiveIndex(fileURL: url), "\(entries)")
        }
    }

    func testRejectsArchiveWithoutSupportedImage() throws {
        let url = try makeArchive([Entry(name: "ComicInfo.xml", bytes: Data("<ComicInfo/>".utf8))])
        defer { try? FileManager.default.removeItem(at: url) }
        XCTAssertThrowsError(try IosCbzArchiveIndex(fileURL: url))
    }

    func testReadsOriginalRar5AndCbrPagesOnPhysicalDevice() throws {
        for extensionName in ["cbr", "rar"] {
            let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "reader-pages", withExtension: extensionName))
            let index = try IosCbzArchiveIndex(fileURL: url)
            XCTAssertEqual(index.pages.count, 2)
            XCTAssertEqual(index.pages.map(\.pageIndex), Array(index.pages.indices))
            XCTAssertEqual(index.pages.map(\.resourceHref), index.pages.indices.map { "pages/\($0)" })
            let core = try IosArchiveCore(fileURL: url)
            defer { core.close() }
            for page in index.pages.indices {
                let bytes = try core.readPage(at: page)
                XCTAssertGreaterThan(bytes.count, 16)
                XCTAssertEqual(detectImageMime(bytes), "image/png")
            }
            XCTAssertEqual(IosArchiveCore.version, "libarchive 3.8.9")
        }
    }

    private struct Entry {
        let name: String
        let bytes: Data
        var flags: UInt16 = 0x0800
        var unixMode: UInt16 = 0
    }

    private func detectImageMime(_ data: Data) -> String? {
        if data.count >= 3, data[0] == 0xFF, data[1] == 0xD8, data[2] == 0xFF { return "image/jpeg" }
        if data.starts(with: [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A]) { return "image/png" }
        if data.count >= 6, String(data: data.prefix(6), encoding: .ascii).map({ ["GIF87a", "GIF89a"].contains($0) }) == true {
            return "image/gif"
        }
        if data.count >= 12, String(data: data.prefix(4), encoding: .ascii) == "RIFF",
           String(data: data[8 ..< 12], encoding: .ascii) == "WEBP" { return "image/webp" }
        return nil
    }

    private func makeArchive(_ entries: [Entry]) throws -> URL {
        var local = Data()
        var central = Data()
        for entry in entries {
            let name = Data(entry.name.utf8)
            let offset = UInt32(local.count)
            let checksum = entry.bytes.withUnsafeBytes { buffer in
                UInt32(crc32(0, buffer.bindMemory(to: Bytef.self).baseAddress, uInt(buffer.count)))
            }
            local.appendLE(UInt32(0x0403_4B50)); local.appendLE(UInt16(20)); local.appendLE(entry.flags)
            local.appendLE(UInt16(0)); local.appendLE(UInt16(0)); local.appendLE(UInt16(0)); local.appendLE(checksum)
            local.appendLE(UInt32(entry.bytes.count)); local.appendLE(UInt32(entry.bytes.count))
            local.appendLE(UInt16(name.count)); local.appendLE(UInt16(0)); local.append(name); local.append(entry.bytes)

            central.appendLE(UInt32(0x0201_4B50)); central.appendLE(UInt16(0x0314)); central.appendLE(UInt16(20))
            central.appendLE(entry.flags); central.appendLE(UInt16(0)); central.appendLE(UInt16(0)); central.appendLE(UInt16(0))
            central.appendLE(checksum); central.appendLE(UInt32(entry.bytes.count)); central.appendLE(UInt32(entry.bytes.count))
            central.appendLE(UInt16(name.count)); central.appendLE(UInt16(0)); central.appendLE(UInt16(0))
            central.appendLE(UInt16(0)); central.appendLE(UInt16(0)); central.appendLE(UInt32(entry.unixMode) << 16)
            central.appendLE(offset); central.append(name)
        }
        var data = local
        let centralOffset = UInt32(data.count)
        data.append(central)
        data.appendLE(UInt32(0x0605_4B50)); data.appendLE(UInt16(0)); data.appendLE(UInt16(0))
        data.appendLE(UInt16(entries.count)); data.appendLE(UInt16(entries.count))
        data.appendLE(UInt32(central.count)); data.appendLE(centralOffset); data.appendLE(UInt16(0))
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString).appendingPathExtension("cbz")
        try data.write(to: url)
        return url
    }
}

private extension Data {
    mutating func appendLE<T: FixedWidthInteger>(_ value: T) {
        var little = value.littleEndian
        Swift.withUnsafeBytes(of: &little) { append(contentsOf: $0) }
    }
}

@MainActor
func assertReaderMenuGestures(in view: UIView, session: any IosReaderControlSession) throws {
    final class PageTap: UITapGestureRecognizer {
        var fraction: CGFloat = 0.5
        override func location(in view: UIView?) -> CGPoint {
            guard let view else { return .zero }
            return CGPoint(x: view.bounds.width * fraction, y: view.bounds.midY)
        }
    }

    let taps = try XCTUnwrap(view.gestureRecognizers?.compactMap { $0 as? UITapGestureRecognizer })
    let menu = try XCTUnwrap(taps.compactMap { $0 as? IosReaderMenuTap }.first)
    let double = try XCTUnwrap(taps.first { $0.numberOfTapsRequired == 2 })
    XCTAssertTrue(menu.gestureRecognizer(menu, shouldRecognizeSimultaneouslyWith: double))
    let tap = PageTap()
    XCTAssertTrue(menu.gestureRecognizerShouldBegin(tap))
    for visible in [false, true] {
        session.controlsVisible = visible
        menu.toggle(tap)
        XCTAssertEqual(session.controlsVisible, !visible)
        menu.restoreForDoubleTap()
        XCTAssertEqual(session.controlsVisible, visible)
    }
    session.controlsVisible = false
    tap.fraction = 0.95
    XCTAssertFalse(menu.gestureRecognizerShouldBegin(tap), "The early menu recognizer must not consume page turns")
}
