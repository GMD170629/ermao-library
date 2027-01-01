import CryptoKit
import Foundation
import XCTest
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumShared
@testable import ErmaoLibrary

final class ReaderPersistenceTests: XCTestCase {
    private var temporaryRoot: URL!

    func testSearchOptionsMatchReaderExamples() async throws {
        struct Example: Decodable {
            let source: String
            let keyword: String
            let caseSensitive: Bool?
            let exact: Bool?
            let hits: [String]
        }
        let url = try XCTUnwrap(Bundle(for: ReaderPersistenceTests.self)
            .url(forResource: "reader-text-search-v1", withExtension: "json"))
        let examples = try JSONDecoder().decode([Example].self, from: Data(contentsOf: url))
        let search = IosReaderLiteralSearch()
        for example in examples {
            let options = SearchOptions(caseSensitive: example.caseSensitive ?? false, exact: example.exact ?? false)
            let matches = await search.findRanges(of: example.keyword, options: options, in: example.source, language: nil)
            XCTAssertEqual(matches.map { String(example.source[$0]) }, example.hits, example.source)
        }
    }

    func testSharedAnnotationKeepsItsReadiumLocatorAndCommentOnReopen() throws {
        let fixture = try XCTUnwrap(Bundle(for: ReaderPersistenceTests.self)
            .url(forResource: "reader-annotations-v1", withExtension: "json"))
        let sample = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: fixture)) as? [String: Any])
        let id = try XCTUnwrap(sample["id"] as? String)
        let value = try XCTUnwrap(sample["value"] as? [String: Any])
        let anchor = try XCTUnwrap(value["anchor"] as? [String: Any])
        let locatorData = try JSONSerialization.data(withJSONObject: XCTUnwrap(anchor["locator"]))
        let locator = try Locator(jsonString: String(decoding: locatorData, as: UTF8.self))
        let quote = try XCTUnwrap(value["quote"] as? String)
        XCTAssertEqual(locator.text.highlight, quote)
        let initial = try XCTUnwrap(ReaderMarks.shared.draft(
            edition: try XCTUnwrap(anchor["edition"] as? String),
            spine: try XCTUnwrap(anchor["spine"] as? NSNumber).int32Value,
            offset: try XCTUnwrap(anchor["offset"] as? NSNumber).int32Value,
            locatorJson: try locator.jsonString(), quote: quote,
            chapter: try XCTUnwrap(value["chapter"] as? String), now: 1
        ))
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        func notebook() -> ErmaoShared.ReaderNotebook {
            let storage = IosReaderNoteStorage(serverIdentity: "server", userID: "user", authorizationVersion: 1, defaults: defaults)
            return ErmaoShared.ReaderNotebook(storage: storage, port: nil, resourceId: "book-text", bookId: "book", title: "Book")
        }
        let comment = try XCTUnwrap(value["body"] as? String)
        let edited = initial.edited(color: "green", style: "underline", body: comment, tags: "夏天", now: 2)
        XCTAssertTrue(notebook().save(id: id, value: edited))
        let saved = try XCTUnwrap(notebook().state.notes.first)
        XCTAssertEqual(saved.value.body, comment)
        XCTAssertEqual(saved.value.color, "green")
        let next = notebook().styledDraft(value: initial)
        XCTAssertEqual(next.color, "green")
        XCTAssertEqual(next.style, "underline")
        XCTAssertEqual(next.body, initial.body)
        let storage = IosReaderNoteStorage(serverIdentity: "server", userID: "user", authorizationVersion: 1, defaults: defaults)
        XCTAssertEqual(storage.all().count, 1)
        let other = IosReaderNoteStorage(serverIdentity: "server", userID: "other", authorizationVersion: 1, defaults: defaults)
        XCTAssertNil(other.readMarkStyle())
        let renewed = IosReaderNoteStorage(serverIdentity: "server", userID: "user", authorizationVersion: 2, defaults: defaults)
        XCTAssertNil(renewed.readMarkStyle())
        let restored = try Locator(jsonString: saved.value.anchor.locatorJson)
        XCTAssertEqual(restored.locations.cssSelector, locator.locations.cssSelector)
        XCTAssertEqual(restored.text, locator.text)
    }

    func testComicReflowOnlyCompensatesChangesAboveTheViewport() {
        let frames = (0 ..< 3).map { CGRect(x: 0, y: $0 * 900, width: 600, height: 900) }
        var measured = frames
        measured[0].size.height += 100
        measured[1].origin.y += 100
        measured[2].origin.y += 100
        for (top, expected) in [(200, 0), (820, 0), (1100, 100)] {
            let viewport = CGRect(x: 0, y: top, width: 600, height: 600)
            XCTAssertEqual(IosComicNavigatorViewController.reflowShift(
                from: frames, to: measured, viewport: viewport
            ), CGFloat(expected))
        }
    }

    func testComicViewportChoosesLargestVisiblePageAndStableTie() {
        let frames = (0 ..< 1000).map { CGRect(x: 0, y: $0 * 100, width: 80, height: 100) }
        let tie = IosComicNavigatorViewController.visiblePages(in: frames, viewport: CGRect(x: 0, y: 9050, width: 80, height: 100))
        XCTAssertEqual(tie.indices, 90 ..< 92)
        XCTAssertEqual(tie.anchor, 90)
        let end = IosComicNavigatorViewController.visiblePages(in: frames, viewport: CGRect(x: 0, y: 99890, width: 80, height: 110))
        XCTAssertEqual(end.indices, 998 ..< 1000)
        XCTAssertEqual(end.anchor, 999)
        XCTAssertNil(IosComicNavigatorViewController.visiblePages(in: frames, viewport: .zero).anchor)
    }

    func testPublicationContentsPreserveNestedChaptersAndAnchors() throws {
        let links = [
            Link(
                href: "one.xhtml",
                title: "Volume",
                properties: Properties(["shuku:navigationKey": .string("chapter-0")]),
                children: [
                    Link(
                        href: "one.xhtml",
                        title: "First chapter",
                        properties: Properties(["shuku:navigationKey": .string("chapter-1")]),
                        children: [
                            Link(
                                href: "one.xhtml#section",
                                title: "Section",
                                properties: Properties(["shuku:navigationKey": .string("chapter-2")])
                            ),
                        ]
                    ),
                    Link(
                        href: "two.xhtml#chapter",
                        title: "Second chapter",
                        properties: Properties(["shuku:navigationKey": .string("chapter-3")])
                    ),
                ]
            ),
            Link(
                href: "appendix.xhtml",
                title: "Appendix",
                properties: Properties(["shuku:navigationKey": .string("chapter-4")])
            ),
        ]
        let entries = try iosReaderTableOfContents(links)
        XCTAssertEqual(entries.map(\.title), ["Volume", "First chapter", "Section", "Second chapter", "Appendix"])
        XCTAssertEqual(entries.map(\.depth), [0, 1, 2, 1, 0])
        XCTAssertEqual(entries.map(\.href), ["one.xhtml", "one.xhtml", "one.xhtml#section", "two.xhtml#chapter", "appendix.xhtml"])
        XCTAssertEqual(entries.map(\.id), ["chapter-0", "chapter-1", "chapter-2", "chapter-3", "chapter-4"])
        XCTAssertEqual(entries.map(\.navigationKey), ["chapter-0", "chapter-1", "chapter-2", "chapter-3", "chapter-4"])
        XCTAssertEqual(Set(entries.map(\.id)).count, entries.count)
    }

    func testPublicationContentsRejectMissingCoreNavigationKey() {
        XCTAssertThrowsError(
            try iosReaderTableOfContents([
                Link(href: "untitled.xhtml", title: "Untitled"),
            ])
        )
    }

    func testPublicationContentsRetainGroupWithoutNavigationTarget() throws {
        let entries = try iosReaderTableOfContents([
            Link(
                href: "",
                title: "Volume",
                properties: Properties(["shuku:navigationKey": .string("chapter-0")]),
                children: [
                    Link(
                        href: "one.xhtml",
                        title: "First chapter",
                        properties: Properties(["shuku:navigationKey": .string("chapter-1")])
                    ),
                ]
            ),
        ])

        XCTAssertEqual(entries.map(\.id), ["chapter-0", "chapter-1"])
        XCTAssertNil(entries[0].href)
        XCTAssertEqual(entries[1].href, "one.xhtml")
    }

    func testPublicationContentsUseCanonicalTitlesAndKeys() throws {
        let entries = try iosReaderTableOfContents([
            Link(
                href: "untitled.xhtml",
                title: "Canonical title",
                properties: Properties(["shuku:navigationKey": .string("chapter-7")])
            ),
        ])

        XCTAssertEqual(entries.map(\.title), ["Canonical title"])
        XCTAssertEqual(entries.map(\.id), ["chapter-7"])
    }

    override func setUpWithError() throws {
        #if targetEnvironment(simulator)
        XCTFail("iOS Reader tests must run on a connected physical device, never Simulator.")
        #endif
        temporaryRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("reader-v5-store-tests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: temporaryRoot, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        if let temporaryRoot { try? FileManager.default.removeItem(at: temporaryRoot) }
    }

    func testProgressArrowsResolveAdjacentReflowableChaptersWithoutLooping() {
        let chapters = [
            IosReaderTocEntry(id: "one", title: "One", href: "one.xhtml", depth: 0),
            IosReaderTocEntry(id: "two", title: "Two", href: "two.xhtml", depth: 0),
            IosReaderTocEntry(id: "three", title: "Three", href: "three.xhtml", depth: 0),
        ]
        let index = IosChapterIndex(chapters)
        let first = index.adjacent(to: index.currentID(currentHref: "one.xhtml"))
        XCTAssertNil(first.previous)
        XCTAssertEqual(first.next?.id, "two")
        let middle = index.adjacent(to: index.currentID(currentHref: "two.xhtml"))
        XCTAssertEqual(middle.previous?.id, "one")
        XCTAssertEqual(middle.next?.id, "three")
        let last = index.adjacent(to: index.currentID(currentHref: "three.xhtml"))
        XCTAssertEqual(last.previous?.id, "two")
        XCTAssertNil(last.next)

        let fragmentChapters = [
            IosReaderTocEntry(id: "one", title: "One", href: "book.xhtml#one", depth: 0),
            IosReaderTocEntry(id: "two", title: "Two", href: "book.xhtml#two", depth: 0),
            IosReaderTocEntry(id: "three", title: "Three", href: "book.xhtml#three", depth: 0),
        ]
        let fragments = IosChapterIndex(fragmentChapters)
        let adjacent = fragments.adjacent(to: fragments.currentID(currentHref: "book.xhtml", fragments: ["two"]))
        XCTAssertEqual(adjacent.previous?.id, "one")
        XCTAssertEqual(adjacent.next?.id, "three")
    }

    func testProgressArrowsUseLocatorWhenChapterTitlesRepeat() {
        let chapters = [
            IosReaderTocEntry(id: "one", title: "Repeated", href: "book.xhtml#one", depth: 0),
            IosReaderTocEntry(id: "two", title: "Repeated", href: "book.xhtml#two", depth: 0),
            IosReaderTocEntry(id: "three", title: "Next", href: "next.xhtml", depth: 0),
        ]

        let index = IosChapterIndex(chapters)
        let adjacent = index.adjacent(to: index.currentID(currentHref: "book.xhtml#two"))

        XCTAssertEqual(adjacent.previous?.id, "one")
        XCTAssertEqual(adjacent.next?.id, "three")
    }

    func testProgressArrowsSkipGroupsAndLeaveAmbiguousTargetsUnknown() {
        let chapters = [
            IosReaderTocEntry(id: "chapter-0", title: "Part", href: nil, depth: 0),
            IosReaderTocEntry(id: "chapter-1", title: "One", href: "one.xhtml", depth: 1),
            IosReaderTocEntry(id: "chapter-2", title: "Part II", href: nil, depth: 0),
            IosReaderTocEntry(id: "chapter-3", title: "Two", href: "two.xhtml#start", depth: 1),
            IosReaderTocEntry(id: "chapter-4", title: "Also Two", href: "two.xhtml#start", depth: 2),
        ]
        let index = IosChapterIndex(chapters)
        let first = index.adjacent(to: index.currentID(currentHref: "one.xhtml"))
        XCTAssertNil(first.previous)
        XCTAssertEqual(first.next?.id, "chapter-3")
        let ambiguous = index.adjacent(to: index.currentID(currentHref: "two.xhtml#start"))
        XCTAssertNil(ambiguous.previous)
        XCTAssertNil(ambiguous.next)
    }

    @MainActor
    func testReadingProgressOnlyFlushesNewMovementsAndRetainsFailedChanges() async {
        let capture = IosReaderProgressCapture()
        var records: [Int] = []
        await capture.flush()
        capture.record { _ in records.append(1); return true }
        capture.record { _ in records.append(2); return true }
        await capture.flush()
        await capture.flush(waitForSynchronization: false)
        XCTAssertEqual(records, [2])

        var didFail = false
        capture.record { _ in
            if !didFail { didFail = true; return false }
            records.append(3)
            return true
        }
        await capture.flush()
        await capture.flush()
        XCTAssertEqual(records, [2, 3])

        capture.record { _ in records.append(4); return true }
        await capture.discardPending()
        await capture.flush()
        XCTAssertEqual(records, [2, 3])
    }

    @MainActor
    func testSelectedRemotePositionDoesNotRetryAnOlderInFlightSave() async {
        let capture = IosReaderProgressCapture()
        var writes = 0
        var held: CheckedContinuation<Bool, Never>?
        capture.record { _ in
            writes += 1
            guard writes == 1 else { return true }
            return await withCheckedContinuation { held = $0 }
        }
        let flush = Task { await capture.flush() }
        while held == nil { await Task.yield() }
        let resume = Task { held?.resume(returning: false) }
        await capture.discardPending()
        await resume.value
        await flush.value
        await capture.flush()
        XCTAssertEqual(writes, 1)
    }

    @MainActor
    func testContinuousPageChangesStillCaptureWithinThePeriodicWindow() async throws {
        let capture = IosReaderProgressCapture()
        let interval = ReaderProgressTiming.shared.periodicCaptureIntervalMillis
        let end = ContinuousClock.now.advanced(by: .milliseconds(interval + 300))
        var changes = 0
        var records: [Int] = []
        while ContinuousClock.now < end {
            changes += 1
            capture.record { [changes] _ in records.append(changes); return true }
            try await Task.sleep(for: .milliseconds(150))
        }
        XCTAssertEqual(records.count, 1)
        XCTAssertGreaterThan(records.first ?? 0, 1)
        await capture.flush()
        XCTAssertEqual(records.last, changes)
        let count = records.count
        await capture.flush()
        XCTAssertEqual(records.count, count)
    }

    func testNativePageDataOwnsItsBytesAcrossKotlinBoundary() throws {
        let bridge = IosBinaryData.shared
        for input in [Data(), Data(UInt8.min ... UInt8.max), Data(repeating: 0xff, count: 1_048_576)] {
            let bytes = try bridge.bytes(data: input)
            let copied = bytes.foundationData()
            if !input.isEmpty {
                bytes.set(index: 0, value: 31)
                XCTAssertNotEqual(bytes.foundationData(), copied)
            }
            XCTAssertEqual(copied, input)
        }
    }

    func testReaderSliderUsesCatalogStepsAndBounds() throws {
        func row(_ id: String) throws -> IosReaderSettingRow {
            let setting = try XCTUnwrap(ReaderSettingsCatalog.shared.settings.first { $0.id == id })
            return IosReaderSettingRow(definition: setting, options: [], value: "")
        }
        XCTAssertEqual(try row("comicZoom").sliderValue(1.08), 1.1)
        XCTAssertEqual(try row("comicStripGap").sliderValue(-1), 0)
        XCTAssertEqual(try row("comicStripInset").sliderValue(9.8), 10)
        XCTAssertEqual(try row("comicBrightness").sliderValue(102), 100)
        XCTAssertEqual(try row("comicContrast").sliderValue(221), 220)
        XCTAssertEqual(try row("lineHeight").sliderValue(1.46), 1.45)
        XCTAssertEqual(try row("pdfZoom").sliderValue(5.1), 5)
    }

    func testReaderSettingsOnlyShowApplicableControlsAndOptions() throws {
        var draft = IosReaderPreferences()
        draft.letterSpacing = -0.02
        draft.swipePageTurn = false
        let capabilities = ErmaoShared.ReaderCapabilities.companion.Epub
        func rows(wide: Bool, unavailable: Set<ErmaoShared.ReaderControl> = []) throws -> [IosReaderSettingRow] {
            IosReaderSettingRow.visible(
                definitions: ReaderSettingsCatalog.shared.settings,
                preferences: try ReaderPreferencesJson.shared.decode(payload: draft.canonicalJSON()),
                morphology: .reflowable,
                capabilities: capabilities,
                nativeUnavailable: unavailable,
                wideViewport: wide,
                ready: true
            )
        }
        let compact = try rows(wide: false, unavailable: [.paragraphindent])
        let ids = Set(compact.map(\.definition.id))
        XCTAssertTrue(ids.isSuperset(of: ["textFlow", "textSpread", "fontSize", "lineHeight"]))
        XCTAssertTrue(ids.isSuperset(of: [
            "brightness", "autoRead", "inputBindings", "showTitle", "showChapter"
        ]))
        XCTAssertTrue(ids.isDisjoint(with: [
            "appearanceScope", "preferenceScope", "keyboardPageTurn", "tapZones",
            "volumeKeyPageTurn", "textPageWidth", "comicSpread", "pdfFit",
            "paragraphIndent", "optimization", "deduplicateIndent", "indentUnindented",
        ]))
        let swipe = try XCTUnwrap(compact.first { $0.definition.id == "swipePageTurn" })
        XCTAssertEqual(swipe.value, "true")
        XCTAssertNotNil(swipe.unavailableReason)
        XCTAssertFalse(draft.swipePageTurn)
        func panel(_ id: String, sheet: String = "") -> [IosReaderSettingRow] {
            let sections = ReaderSettingsCatalog.shared.sections.filter { $0.panel == id }
            let groups = IosReaderSettingGroup.groups(sections: sections, rows: compact, sheet: sheet)
            XCTAssertEqual(Set(groups.map(\.id)).count, groups.count)
            return groups.flatMap(\.rows)
        }
        let appearance = panel("appearance")
        XCTAssertEqual(appearance.prefix(3).map(\.definition.id), ["brightness", "fontSize", "theme"])
        XCTAssertEqual(appearance.filter { $0.definition.sheet == "textAppearance" }.count, 1)
        let font = try XCTUnwrap(compact.first { $0.definition.id == "fontSize" })
        XCTAssertFalse(font.options.isEmpty)
        XCTAssertGreaterThan(font.definition.step, 0)
        XCTAssertTrue(panel("appearance", sheet: "textAppearance").contains { $0.definition.id == "lineHeight" })
        let root = panel("settings")
        XCTAssertFalse(root.contains { $0.definition.sheet == "advanced" })
        XCTAssertEqual(root.filter { $0.definition.sheet == "layout" }.count, 1)
        XCTAssertTrue(panel("settings", sheet: "turning").contains { $0.definition.id == "inputBindings" })
        XCTAssertFalse(root.contains { $0.definition.sheet == "optimization" })
        XCTAssertEqual(panel("settings", sheet: "interface").map(\.definition.id), ["progressStyle", "showClock", "showTitle", "showChapter"])
        XCTAssertEqual(panel("settings", sheet: "layout").map(\.definition.id), ["textFlow", "textWritingMode", "textReadingProgression", "textSpread", "epubAnimation"])
        let spacing = try XCTUnwrap(compact.first { $0.definition.id == "letterSpacing" })
        XCTAssertTrue(spacing.options.allSatisfy { (Double($0.value) ?? -1) >= 0 })
        XCTAssertEqual(Double(spacing.value), 0)
        XCTAssertEqual(draft.letterSpacing, -0.02)
        draft.readingMode = .continuousScroll
        draft.preservePublisherStyles = true
        let scrolled = Set(try rows(wide: true).map(\.definition.id))
        XCTAssertTrue(scrolled.isSuperset(of: ["textPageWidth", "textFlow", "preservePublisherStyles"]))
        for id in ["textSpread", "letterSpacing", "fontFamily", "lineHeight"] {
            let row = try XCTUnwrap(try rows(wide: true).first { $0.definition.id == id })
            XCTAssertNotNil(row.unavailableReason)
        }
    }

    func testBindingsPreserveOldCellsAndKeepComicEditsOutOfPDF() throws {
        var original = IosReaderPreferences()
        original.tapZones = .reversed
        original.comfort.profiles = nil
        original.comfort.zones = ["none", "menu", "search", "next", "menu", "previous", "contents", "auto", "bookmark"]
        original.comfort.keys = ["Home": "search"]
        let saved = try IosReaderPreferences(canonicalJSON: original.canonicalJSON())
        let comic = saved.bindings(for: .comic)
        XCTAssertEqual(comic.tap(x: 0.9, y: 0.1), "menu")
        XCTAssertEqual(comic.shortcuts(enabled: false)["Home"], "menu")
        XCTAssertEqual(comic.defaultKeys(enabled: true)["Home"], "first")
        let edited = ReaderComfortPolicy.shared.update(
            preferences: try XCTUnwrap(saved.sharedPreferences), format: .comic, common: false,
            profile: comic.local.withZone(index: 1, action: "appearance")
        )
        let reopened = try IosReaderPreferences(canonicalJSON: ReaderPreferencesJson.shared.encode(preferences: edited))
        XCTAssertEqual(reopened.comfort.zones, original.comfort.zones)
        XCTAssertEqual(reopened.bindings(for: .pdf).grid(common: false), original.comfort.zones)
        XCTAssertEqual(reopened.bindings(for: .comic).tap(x: 0.5, y: 0.1), "appearance")
        XCTAssertEqual(reopened.comfort.profiles?["comic"]?.zones, ["", "appearance", "", "", "", "", "", "", ""])
    }

    func testAutomaticTimingSurvivesWithoutReplacingManualLayout() throws {
        var original = IosReaderPreferences()
        original.comicFlow = .paginated
        original.comicTapLayout = "left"
        let timed = try XCTUnwrap(original.automaticTiming(.comic, seconds: 6, speed: 47))
        XCTAssertEqual(timed.renderedForAutoRead(.comic, scrolling: true).comicFlow, .scrolled)
        let reopened = try IosReaderPreferences(canonicalJSON: timed.canonicalJSON())
        XCTAssertEqual(reopened.comicFlow, .paginated)
        XCTAssertEqual(reopened.comicScrollSpeed, 47)
        XCTAssertEqual(reopened.comicTurnSeconds, 6)
        XCTAssertEqual(reopened.comicTapLayout, "left")
        original.writingMode = .vertical
        XCTAssertEqual(original.renderedForAutoRead(.reflowable, scrolling: false).readingMode, .continuousScroll)
        XCTAssertEqual(original.readingMode, .paged)
    }

    func testReaderComfortKeepsBookOverridesAndDropsTemporaryEdits() throws {
        let suite = "reader-layers-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = IosReaderPreferencesStore(serverIdentity: "server", userID: "reader", defaults: defaults)
        func open() throws -> ReaderPreferenceLayers {
            ReaderPreferenceLayers(
                initial: try XCTUnwrap(store.load().sharedPreferences), saved: store.loadLayers(),
                bookId: "book", screen: "phone"
            )
        }
        let layers = try open()
        var next = IosReaderPreferences()
        next.comfort.showTitle = true
        next.comfort.keys = ["j": "next"]
        next.comfort.zones = ReaderComfortPolicy.shared.preset(name: "standard", bookLayout: "edges", vertical: false, rtl: false)
        next.fontSize = 21
        layers.select(value: "book")
        layers.edit(next: try XCTUnwrap(next.sharedPreferences))
        layers.select(value: "session")
        var temporary = next
        temporary.fontSize = 25
        layers.edit(next: try XCTUnwrap(temporary.sharedPreferences))
        XCTAssertTrue(store.saveLayers(layers))
        XCTAssertEqual(store.load().fontSize, 18)
        let reopened = try open()
        let encoded = ReaderPreferencesJson.shared.encode(preferences: reopened.effective)
        XCTAssertEqual(try IosReaderPreferences(canonicalJSON: encoded), next)
        IosReaderPreferencesStore.clearNamespace(serverIdentity: "server", userID: "reader", defaults: defaults)
        XCTAssertNil(store.loadLayers())
    }

    func testComicLayoutTracksBookOrientationAndDeclaredDirectionWithoutLosingOtherBooks() throws {
        let suite = "comic-profile-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        func store(book: String = "book", volume: String = "one", direction: String? = nil) -> IosReaderPreferencesStore {
            let result = IosReaderPreferencesStore(serverIdentity: "fixture", userID: "user", defaults: defaults)
            let access = direction.map {
                ErmaoShared.ReaderComicAccess(
                    manifestApiPath: "/api/reader/v5/resources/one/comic/manifest",
                    pageApiPathTemplate: "/api/reader/v5/resources/one/comic/pages/{pageIndex}",
                    imageVariants: ["original", "data-saver"], revision: "sha256:" + String(repeating: "a", count: 64),
                    readingDirection: $0
                )
            }
            result.bindComic(bookID: book, resourceID: volume, access: access)
            return result
        }
        let bound = store(direction: "rtl")
        var changed = bound.load(landscape: true)
        XCTAssertEqual(changed.comicDirection, .rtl)
        changed.comicTrimMargins = true
        changed.comicWidePageMode = "rtl"
        changed.comicVerticalPaging = true
        changed.comicStripInset = 16
        changed.comicStripGap = 8
        changed.comicTapLayout = "grid"
        changed.comicTurnSeconds = 12
        changed.comicScrollSpeed = 48
        changed.comicBrightness = 80
        changed.comicContrast = 115
        changed.comicWhiteBalance = true
        changed.comicSharpen = true
        changed.comicDescreen = true
        changed.comicSkipRead = true
        changed.comicSkipDuplicates = true
        changed.comicSpread = .double
        changed.comicImageFit = "contain"
        XCTAssertTrue(bound.save(changed, landscape: true))
        XCTAssertTrue(bound.toggleSingle(14))
        let offline = store()
        XCTAssertEqual(offline.load(landscape: true), changed)
        XCTAssertEqual(offline.singlePages, [14])
        XCTAssertEqual(offline.load().comicSpread, .single)
        XCTAssertEqual(offline.load().comicImageFit, "width")
        XCTAssertEqual(offline.load().comicWidePageMode, "rtl")
        XCTAssertTrue(offline.load().comicTrimMargins)
        XCTAssertTrue(store(volume: "two").singlePages.isEmpty)
        let other = store(book: "other")
        XCTAssertEqual(other.load(landscape: true), IosReaderPreferences())
        XCTAssertTrue(other.toggleSingle(5))
        changed.comicDirection = .ltr
        XCTAssertTrue(offline.save(changed, landscape: true))
        XCTAssertEqual(store(direction: "rtl").load().comicDirection, .ltr)
        XCTAssertFalse(offline.followsDeviceComicDirection)
        XCTAssertTrue(other.followsDeviceComicDirection)
        XCTAssertTrue(other.saveDefaultComicDirection(.rtl))
        XCTAssertEqual(store(book: "new").load().comicDirection, .rtl)
        XCTAssertEqual(store(book: "declared", direction: "ltr").load().comicDirection, .ltr)
        XCTAssertFalse(store(book: "declared").saveDefaultComicDirection(.ltr))
        XCTAssertEqual(store(volume: "two").load().comicDirection, .ltr)
        XCTAssertEqual(offline.load(landscape: true), changed)
        XCTAssertEqual(bound.reset().comicDirection, .rtl)
        XCTAssertEqual(other.load().comicDirection, .ltr)
        XCTAssertTrue(bound.singlePages.isEmpty)
        XCTAssertEqual(other.singlePages, [5])
    }

    func testReaderPreferencesMatchWebDefaultsAndPersistPerServerUser() {
        let suite = "reader-preferences-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let first = IosReaderPreferencesStore(serverIdentity: "server-a", userID: "user-a", defaults: defaults)
        let anotherUser = IosReaderPreferencesStore(serverIdentity: "server-a", userID: "user-b", defaults: defaults)
        let initial = first.load()
        XCTAssertEqual(initial.theme, .warm)
        XCTAssertEqual(initial.fontSize, 18)
        XCTAssertEqual(initial.lineHeight, 1.9)
        XCTAssertEqual(initial.spreadMode, .single)
        XCTAssertEqual(initial.readingMode, .paged)
        XCTAssertEqual(initial.readingProgression, .ltr)
        XCTAssertEqual(initial.writingMode, .horizontal)
        var changed = initial
        XCTAssertNil(initial.speechVoice)
        XCTAssertEqual(initial.speechSpeed, 1.0)
        changed.speechSpeed = 1.2
        changed.speechVoice = .init(id: "local:mei", language: "zh-CN")
        changed.theme = .green
        changed.fontSize = 24
        changed.comicDirection = .rtl
        changed.comicSpread = .double
        changed.comicCoverSingle = true
        changed.comicPageGap = 16
        changed.pdfZoom = 1.4
        changed.pdfFit = .width
        changed.pdfRotation = 90
        changed.pdfCropMargins = .auto
        XCTAssertTrue(first.save(changed))
        XCTAssertEqual(first.load(), changed)
        XCTAssertEqual(anotherUser.load(), IosReaderPreferences())
        XCTAssertEqual(first.reset(), IosReaderPreferences())
    }

    @MainActor
    func testPreferenceWriterCoalescesAndRollsBackFailure() async {
        var stored: [IosReaderPreferences] = []
        let failureState = PreferenceFailureState()
        let writer = IosReaderPreferenceEditor(preferences: IosReaderPreferences()) { requested in
            await Task.yield()
            if failureState.shouldFail { return false }
            stored.append(requested)
            return true
        }
        writer.change { $0.fontSize = 20 }
        writer.change { $0.fontSize = 24 }
        writer.change { $0.lineHeight = 2.2 }
        await writer.flush()
        XCTAssertEqual(stored.count, 1)
        XCTAssertEqual(stored.last?.fontSize, 24)
        XCTAssertEqual(stored.last?.lineHeight, 2.2)
        failureState.shouldFail = true
        writer.change { $0.fontSize = 30 }
        await writer.flush()
        XCTAssertTrue(writer.applyFailed)
        XCTAssertEqual(writer.draft.fontSize, 24)
        XCTAssertEqual(stored.count, 1)
    }

    func testCurrentPreferenceRecordIsCanonicalAndInvalidDataIsPreserved() throws {
        let suite = "reader-preference-record-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = IosReaderPreferencesStore(serverIdentity: "server-a", userID: "alice", defaults: defaults)
        let other = IosReaderPreferencesStore(serverIdentity: "server-a", userID: "bob", defaults: defaults)
        let digest = SHA256.hash(data: Data("server-a\0alice".utf8))
        let key = "reader.preferences." + digest.map { String(format: "%02x", $0) }.joined()
        var preferences = IosReaderPreferences()
        preferences.readingMode = .continuousScroll
        preferences.fontSize = 20
        preferences.lineHeight = 1.85
        preferences.letterSpacing = 0.03
        preferences.preservePublisherStyles = true
        preferences.comicZoom = 1.7
        preferences.pdfZoom = 1.3
        XCTAssertTrue(store.save(preferences))
        XCTAssertEqual(store.load(), preferences)
        let reopened = IosReaderPreferencesStore(serverIdentity: "server-a", userID: "alice", defaults: defaults)
        XCTAssertEqual(reopened.load().readium(for: .light).scroll, true)
        preferences.readingMode = .paged
        XCTAssertTrue(reopened.save(preferences))
        XCTAssertEqual(store.load(), preferences)
        XCTAssertEqual(store.load().readium(for: .light).scroll, false)
        let stored = try XCTUnwrap(defaults.data(forKey: key))
        XCTAssertEqual(other.load(), IosReaderPreferences())
        let document = try XCTUnwrap(JSONSerialization.jsonObject(with: stored) as? [String: Any])
        XCTAssertEqual(document["schemaVersion"] as? Int, Int(ErmaoShared.ReaderPreferences.companion.SCHEMA_VERSION))
        XCTAssertEqual((document["epub"] as? [String: Any])?["readingProgression"] as? String, "ltr")
        XCTAssertEqual((document["epub"] as? [String: Any])?["writingMode"] as? String, "horizontal")
        let invalid = Data("{invalid".utf8)
        defaults.set(invalid, forKey: key)
        XCTAssertEqual(store.load(), IosReaderPreferences())
        XCTAssertEqual(defaults.data(forKey: key), invalid)
    }

    func testPageTurnsUseTheDirectionOfTheOpenPublication() {
        var preferences = IosReaderPreferences()
        preferences.comicDirection = .rtl
        preferences.readingProgression = .ltr
        XCTAssertEqual(preferences.physicalPageTurn(.left, for: .comic), .next)
        XCTAssertEqual(preferences.physicalPageTurn(.right, for: .comic), .previous)
        XCTAssertEqual(preferences.physicalPageTurn(.left, for: .reflowable), .previous)

        preferences.readingProgression = .rtl
        preferences.comicDirection = .ltr
        XCTAssertEqual(preferences.physicalPageTurn(.left, for: .reflowable), .next)
        XCTAssertEqual(preferences.physicalPageTurn(.left, for: .comic), .previous)
        XCTAssertEqual(preferences.physicalPageTurn(.right, for: .pdf), .next)
    }

    func testReadingProgressionAndWritingModeIndependentlyControlReadium() {
        var preferences = IosReaderPreferences()
        preferences.readingMode = .paged
        preferences.spreadMode = .double
        let horizontal = preferences.readium(for: .light)
        XCTAssertEqual(horizontal.readingProgression, .ltr)
        XCTAssertEqual(horizontal.verticalText, false)
        XCTAssertEqual(horizontal.scroll, false)

        preferences.writingMode = .vertical
        let vertical = preferences.readium(for: .light)
        XCTAssertEqual(vertical.readingProgression, .ltr)
        XCTAssertEqual(vertical.verticalText, true)
        XCTAssertEqual(vertical.scroll, true)

        preferences.readingProgression = .rtl
        let verticalRTL = preferences.readium(for: .light)
        XCTAssertEqual(verticalRTL.readingProgression, .rtl)
        XCTAssertEqual(verticalRTL.verticalText, true)
        XCTAssertEqual(verticalRTL.scroll, true)

        preferences.writingMode = .horizontal
        let restored = preferences.readium(for: .light)
        XCTAssertEqual(restored.readingProgression, .rtl)
        XCTAssertEqual(restored.verticalText, false)
        XCTAssertEqual(restored.scroll, false)
        XCTAssertEqual(preferences.spreadMode, .double)

        preferences.writingMode = .vertical
        let fixed = preferences.readium(for: .light, appliesTextDirectionPreferences: false)
        XCTAssertNil(fixed.readingProgression)
        XCTAssertNil(fixed.verticalText)
        XCTAssertEqual(fixed.scroll, false)
    }

    @MainActor
    func testResetKeepsOtherReaderLayouts() async {
        var preferences = IosReaderPreferences()
        preferences.fontSize = 24
        preferences.comicPageGap = 16
        preferences.pdfRotation = 90
        preferences.theme = .night
        var saved: IosReaderPreferences?
        let editor = IosReaderPreferenceEditor(preferences: preferences) {
            saved = $0
            return true
        }

        editor.reset(.reflowable)
        await editor.flush()

        var expected = IosReaderPreferences()
        expected.comicPageGap = 16
        expected.pdfRotation = 90
        XCTAssertEqual(editor.draft, expected)
        XCTAssertEqual(saved, expected)
    }

    func testV5PositionRoundTripsWithoutCreatingPendingMutation() async throws {
        let databaseURL = temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        let database = try IosReaderLocalDatabase(
            identity: makeIdentity(authorizationVersion: 5, resourceID: "resource-a"),
            databaseURL: databaseURL
        )
        let position = try makePosition(resourceID: "resource-a", capturedAt: 1_786_500_000_000, percent: 99)

        try await database.savePosition(position: position)
        let restored = try await database.loadPosition(resourceId: "resource-a")
        let state = try await database.loadPositionSyncState()

        XCTAssertEqual(restored?.capturedAtEpochMillis, position.capturedAtEpochMillis)
        XCTAssertEqual(restored?.position.presentation.displayPercent, 99)
        XCTAssertEqual(restored?.position.locator.canonicalJson, position.position.locator.canonicalJson)
        XCTAssertNil(state.pending)
        await database.close()
    }

    func testV5PositionSurvivesAuthorizationVersionRollover() async throws {
        let databaseURL = temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        let first = try IosReaderLocalDatabase(
            identity: makeIdentity(authorizationVersion: 4, resourceID: "resource-a"),
            databaseURL: databaseURL
        )
        try await first.savePosition(position: makePosition(resourceID: "resource-a", capturedAt: 100, percent: 25))
        await first.close()
        let reauthenticated = try IosReaderLocalDatabase(
            identity: makeIdentity(authorizationVersion: 5, resourceID: "resource-a"),
            databaseURL: databaseURL
        )
        let restored = try await reauthenticated.loadPosition(resourceId: "resource-a")
        XCTAssertEqual(restored?.position.presentation.displayPercent, 25)
        await reauthenticated.close()
    }

    func testV5IdentityIncludesStableOwnerComponentsButNotAuthorizationVersion() {
        let baseline = makeIdentity(authorizationVersion: 4, resourceID: "resource-a")
        XCTAssertEqual(
            baseline.stableKey,
            makeIdentity(authorizationVersion: 5, resourceID: "resource-a").stableKey
        )
        XCTAssertNotEqual(
            baseline.stableKey,
            makeIdentity(
                authorizationVersion: 5,
                resourceID: "resource-a",
                clientID: "other-client"
            ).stableKey
        )
        XCTAssertNotEqual(
            baseline.stableKey,
            makeIdentity(authorizationVersion: 5, resourceID: "resource-b").stableKey
        )
        XCTAssertNotEqual(
            baseline.stableKey,
            makeIdentity(
                authorizationVersion: 5,
                bookID: "book-b",
                resourceID: "resource-a"
            ).stableKey
        )
        XCTAssertNotEqual(
            baseline.stableKey,
            makeIdentity(
                namespace: makeNamespace(
                    authorizationVersion: 5,
                    serverIdentity: "server-b"
                ),
                resourceID: "resource-a"
            ).stableKey
        )
        XCTAssertNotEqual(
            baseline.stableKey,
            makeIdentity(
                namespace: makeNamespace(
                    authorizationVersion: 5,
                    userID: "user-b"
                ),
                resourceID: "resource-a"
            ).stableKey
        )
    }

    func testV5IdentitySeparatesInstallationsButSharesOneInstallationVolume() async throws {
        let databaseURL = temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        let primary = try IosReaderLocalDatabase(
            identity: makeIdentity(authorizationVersion: 5, resourceID: "resource-a"),
            databaseURL: databaseURL
        )
        try await primary.savePosition(position: makePosition(
            resourceID: "resource-a", capturedAt: 100, percent: 10
        ))

        let anotherInstallation = try IosReaderLocalDatabase(
            identity: makeIdentity(
                authorizationVersion: 5,
                resourceID: "resource-a",
                clientID: "ios-installation-d"
            ),
            databaseURL: databaseURL
        )
        let sameInstallation = try IosReaderLocalDatabase(
            identity: makeIdentity(authorizationVersion: 5, resourceID: "resource-a"),
            databaseURL: databaseURL
        )

        let otherInstallationPosition = try await anotherInstallation.loadPosition(
            resourceId: "resource-a"
        )
        XCTAssertNil(otherInstallationPosition)
        let sameInstallationPosition = try await sameInstallation.loadPosition(
            resourceId: "resource-a"
        )
        XCTAssertEqual(
            sameInstallationPosition?.capturedAtEpochMillis,
            100
        )
        try await sameInstallation.savePosition(position: makePosition(
            resourceID: "resource-a", capturedAt: 200, percent: 20
        ))
        let primaryPosition = try await primary.loadPosition(resourceId: "resource-a")
        XCTAssertEqual(primaryPosition?.capturedAtEpochMillis, 200)

        await sameInstallation.close()
        await anotherInstallation.close()
        await primary.close()
    }

    func testLatestLocalSaveWinsEvenWhenClientClockMovesBackward() async throws {
        let database = try IosReaderLocalDatabase(
            identity: makeIdentity(authorizationVersion: 5, resourceID: "resource-a"),
            databaseURL: temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        )
        try await database.savePosition(position: makePosition(resourceID: "resource-a", capturedAt: 200, percent: 99))
        try await database.savePosition(position: makePosition(resourceID: "resource-a", capturedAt: 100, percent: 25))
        let restored = try await database.loadPosition(resourceId: "resource-a")
        XCTAssertEqual(restored?.capturedAtEpochMillis, 100)
        XCTAssertEqual(restored?.position.presentation.displayPercent, 25)
        await database.close()
    }

    func testFreshV5DatabaseDoesNotReadSiblingV4Files() async throws {
        let oldURL = temporaryRoot.appendingPathComponent("Reader.sqlite3")
        try Data("legacy-v4-do-not-read".utf8).write(to: oldURL)
        let database = try IosReaderLocalDatabase(
            identity: makeIdentity(authorizationVersion: 5, resourceID: "resource-a"),
            databaseURL: temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        )
        let position = try await database.loadPosition(resourceId: "resource-a")
        XCTAssertNil(position)
        XCTAssertEqual(try Data(contentsOf: oldURL), Data("legacy-v4-do-not-read".utf8))
        await database.close()
    }

    func testReaderV5DoesNotDeleteLegacyPdfRangeCache() async throws {
        let caches = temporaryRoot.appendingPathComponent("Caches", isDirectory: true)
        let legacyRanges = caches
            .appendingPathComponent("reader", isDirectory: true)
            .appendingPathComponent("pdf-range-v1", isDirectory: true)
        try FileManager.default.createDirectory(at: legacyRanges, withIntermediateDirectories: true)
        let marker = legacyRanges.appendingPathComponent("marker")
        try Data("legacy-range-cache".utf8).write(to: marker)

        let fileManager = ReaderPersistenceTestFileManager(cachesURL: caches)
        let store = try IosManagedPublicationStore(
            root: temporaryRoot.appendingPathComponent("Publications", isDirectory: true),
            fileManager: fileManager
        )
        try await store.removeAutomaticReplica(
            resourceID: "resource-without-replica",
            assetID: "asset",
            namespace: "server|user|5"
        )

        XCTAssertTrue(FileManager.default.fileExists(atPath: marker.path))
        XCTAssertEqual(try Data(contentsOf: marker), Data("legacy-range-cache".utf8))
    }

    @MainActor
    func testDetailPresentationLoaderReturnsLocalV5ValueAheadOfServerRefresh() async throws {
        let databaseURL = temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        let namespace = makeNamespace(authorizationVersion: 5)
        let database = try IosReaderLocalDatabase(
            identity: makeIdentity(namespace: namespace, resourceID: "resource-a"),
            databaseURL: databaseURL
        )
        try await database.savePosition(position: makePosition(
            resourceID: "resource-a",
            capturedAt: 1_786_500_000_000,
            percent: 99
        ))
        await database.close()

        let suite = "reader-v5-detail-overlay-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set("ios-installation-c", forKey: "reader.installation.device-id")
        let context = ContentRequestContext(
            profileID: "profile-a",
            profileDisplayName: "Server A",
            serverIdentity: "server-a",
            userID: "user-a",
            authorizationVersion: 5,
            baseURL: "https://library.example",
            acceptsInsecureTLS: false
        )

        let updates = await ReaderProgressPresentationCenter.shared.loadLocalUpdates(
            context: context,
            bookID: "book-a",
            resourceIDs: ["resource-a"],
            deviceIdentity: IosReaderDeviceIdentity(defaults: defaults),
            databaseURL: databaseURL
        )

        XCTAssertEqual(updates.count, 1)
        XCTAssertEqual(updates.first?.position.presentation.displayPercent, 99)
        XCTAssertEqual(updates.first?.position.presentation.totalProgression, 0.99)
    }

    @MainActor
    func testOtherDeviceNoticeDoesNotBlockAnEarlierPositionUpload() async throws {
        let namespace = makeNamespace(authorizationVersion: 5)
        let target = makeTarget(namespace: namespace, resourceID: "resource-a")
        let database = try IosReaderLocalDatabase(
            identity: makeIdentity(namespace: namespace, resourceID: "resource-a"),
            databaseURL: temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        )
        let local = try makePosition(resourceID: "resource-a", capturedAt: 100, percent: 12)
        let other = try makePosition(resourceID: "resource-a", capturedAt: 300, percent: 85)
        let remote = ErmaoShared.ReaderProgressSnapshotV5(
            resourceId: other.resourceId, clientId: "other-device", revision: 1,
            mutationId: "58a3ac3c-52d0-41ed-9c85-0524b532f25b",
            capturedAtEpochMillis: 300, receivedAtEpochMillis: 400, position: other.position
        )
        let port = RecordingReaderPositionPort(remote: remote)
        let runtime = ErmaoShared.PublicKt.createReaderPositionSyncRuntime(
            stateStore: database, target: target, server: port
        )
        let session = IosReaderProgressSessionCoordination(
            runtime: runtime, database: database, target: target, server: port,
            clientID: local.clientId, bootstrapSnapshot: nil
        )
        defer { session.close() }
        try await database.savePosition(position: local)
        await session.checkForRemoteProgress()
        XCTAssertEqual(session.remoteSnapshot?.position.presentation.displayPercent, 85)
        let retained = try await database.loadPosition(resourceId: local.resourceId)
        XCTAssertEqual(retained?.position.presentation.displayPercent, 12)
        XCTAssertEqual(port.uploadCount, 0)
        try await runtime.store.save(position: local)
        await session.refreshAfterSave()
        XCTAssertEqual(port.uploadCount, 1)
        XCTAssertEqual(port.lastPercent, 12)
        XCTAssertNil(session.remoteSnapshot)
        let state = try await runtime.store.syncState()
        XCTAssertNil(state.pending)
        await database.close()
    }

    func testPreviouslyBlockedProgressRetriesWithoutChoosingADevice() async throws {
        let namespace = makeNamespace(authorizationVersion: 5)
        let database = try IosReaderLocalDatabase(
            identity: makeIdentity(namespace: namespace, resourceID: "resource-a"),
            databaseURL: temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        )
        let port = RecordingReaderPositionPort(failure: TestUploadFailure.expected)
        let runtime = ErmaoShared.PublicKt.createReaderPositionSyncRuntime(
            stateStore: database,
            target: makeTarget(namespace: namespace, resourceID: "resource-a"),
            server: port
        )
        let position = try makePosition(resourceID: "resource-a", capturedAt: 300, percent: 99)
        try await runtime.store.save(position: position)
        try await runtime.store.awaitPendingUpload()
        let state = try await runtime.store.syncState()
        let mutation = try XCTUnwrap(state.pending)
        try await database.recordPositionTerminalFailure(
            mutationId: mutation.mutationId, failureCode: "READER_PROGRESS_CHANGED"
        )
        runtime.close()
        let recovered = RecordingReaderPositionPort()
        let retry = ErmaoShared.PublicKt.createReaderPositionSyncRuntime(
            stateStore: database,
            target: makeTarget(namespace: namespace, resourceID: "resource-a"),
            server: recovered
        )
        try await retry.store.retryPendingUpload()
        try await retry.store.awaitPendingUpload()
        let saved = try await retry.store.syncState()
        XCTAssertEqual(recovered.uploadCount, 1)
        XCTAssertNil(saved.pending)
        XCTAssertEqual(saved.confirmedMutationId, mutation.mutationId)
        retry.close()
        await database.close()
    }

    func testUploadFailureKeepsExactV5MutationBody() async throws {
        let namespace = makeNamespace(authorizationVersion: 5)
        let database = try IosReaderLocalDatabase(
            identity: makeIdentity(namespace: namespace, resourceID: "resource-a"),
            databaseURL: temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        )
        let port = RecordingReaderPositionPort(failure: TestUploadFailure.expected)
        let runtime = ErmaoShared.PublicKt.createReaderPositionSyncRuntime(
            stateStore: database,
            target: makeTarget(namespace: namespace, resourceID: "resource-a"),
            server: port
        )
        let position = try makePosition(resourceID: "resource-a", capturedAt: 300, percent: 99)
        try await runtime.store.save(position: position)
        try await runtime.store.awaitPendingUpload()
        let state = try await runtime.store.syncState()
        XCTAssertEqual(port.uploadCount, 1)
        XCTAssertEqual(state.pending?.position.locator.canonicalJson, position.position.locator.canonicalJson)
        XCTAssertEqual(state.pending?.position.presentation.displayPercent, 99)
        runtime.close()
        await database.close()
    }

    func testLocalOnlyStoreCreatesNoPendingUpload() async throws {
        let database = try IosReaderLocalDatabase(
            identity: makeIdentity(authorizationVersion: 5, resourceID: "resource-a"),
            databaseURL: temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        )
        let store = IosLocalOnlyReaderProgressStore(database: database)
        let position = try makePosition(resourceID: "resource-a", capturedAt: 400, percent: 99)
        try await store.save(position: position)
        let restored = try await store.load(resourceId: "resource-a")
        let state = try await store.syncState()
        XCTAssertEqual(restored?.position.presentation.displayPercent, 99)
        XCTAssertNil(state.pending)
        await database.close()
    }

    func testOlderAcknowledgementCannotClearNewerPendingMutation() async throws {
        let namespace = makeNamespace(authorizationVersion: 5)
        let database = try IosReaderLocalDatabase(
            identity: makeIdentity(namespace: namespace, resourceID: "resource-a"),
            databaseURL: temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        )
        let port = BlockingReaderPositionPort()
        let runtime = ErmaoShared.PublicKt.createReaderPositionSyncRuntime(
            stateStore: database,
            target: makeTarget(namespace: namespace, resourceID: "resource-a"),
            server: port
        )
        try await runtime.store.save(position: makePosition(resourceID: "resource-a", capturedAt: 100, percent: 10))
        await port.waitUntilFirstUploadStarts()
        try await runtime.store.save(position: makePosition(resourceID: "resource-a", capturedAt: 200, percent: 20))
        try await runtime.store.save(position: makePosition(resourceID: "resource-a", capturedAt: 300, percent: 99))
        port.releaseFirstUpload()
        try await runtime.store.awaitPendingUpload()

        XCTAssertEqual(port.uploadedTimestamps, [100, 300])
        let state = try await runtime.store.syncState()
        let restored = try await runtime.store.load(resourceId: "resource-a")
        XCTAssertNil(state.pending)
        XCTAssertEqual(restored?.position.presentation.displayPercent, 99)
        runtime.close()
        await database.close()
    }

    func testAcknowledgementTracksTheServerCurrentSnapshotRevision() async throws {
        let database = try IosReaderLocalDatabase(
            identity: makeIdentity(authorizationVersion: 5, resourceID: "resource-a"),
            databaseURL: temporaryRoot.appendingPathComponent("ReaderV5.sqlite3")
        )
        let position = try makePosition(resourceID: "resource-a", capturedAt: 400, percent: 99)
        let mutationID = "f4743f84-16dc-4202-ab50-729e4d036d16"
        let mutation = ErmaoShared.ReaderProgressMutationV5(
            resourceId: position.resourceId,
            clientId: position.clientId,
            mutationId: mutationID,
            capturedAtEpochMillis: position.capturedAtEpochMillis,
            position: position.position
        )
        try await database.commitPositionAndPending(position: position, pending: mutation)
        let currentSnapshot = ErmaoShared.ReaderProgressSnapshotV5(
            resourceId: position.resourceId,
            clientId: "android-other-installation",
            revision: 9,
            mutationId: "58a3ac3c-52d0-41ed-9c85-0524b532f25b",
            capturedAtEpochMillis: 300,
            receivedAtEpochMillis: 500,
            position: position.position
        )
        try await database.acknowledgePosition(
            mutationId: mutationID,
            response: ErmaoShared.ReaderPositionWriteResponse(
                acceptedMutationId: mutationID,
                acceptedRevision: 4,
                currentSnapshot: currentSnapshot
            )
        )

        let state = try await database.loadPositionSyncState()
        XCTAssertEqual(state.confirmedRevision, 9)
        XCTAssertNil(state.pending)
        await database.close()
    }

    private func makeNamespace(
        authorizationVersion: Int64,
        serverIdentity: String = "server-a",
        userID: String = "user-a"
    ) -> ErmaoShared.ReaderSyncNamespace {
        ErmaoShared.PublicKt.createReaderSyncNamespace(
            serverIdentity: serverIdentity,
            userId: userID,
            authorizationVersion: authorizationVersion
        )
    }

    func testManualStatusClearsLocationAndPendingWithoutTouchingOtherBook() async throws {
        let url = temporaryRoot.appendingPathComponent("manual-status.sqlite3")
        let identity = makeIdentity(authorizationVersion: 5, resourceID: "resource-a")
        let database = try IosReaderLocalDatabase(identity: identity, databaseURL: url)
        let other = try IosReaderLocalDatabase(identity: makeIdentity(authorizationVersion: 5, bookID: "book-b", resourceID: "resource-b"), databaseURL: url)
        let position = try makePosition(resourceID: "resource-a", capturedAt: 100, percent: 41)
        let pending = ErmaoShared.ReaderProgressMutationV5(
            resourceId: position.resourceId, clientId: position.clientId,
            mutationId: "f4743f84-16dc-4202-ab50-729e4d036d16",
            capturedAtEpochMillis: position.capturedAtEpochMillis, position: position.position
        )
        try await database.commitPositionAndPending(position: position, pending: pending)
        try await other.savePosition(position: makePosition(resourceID: "resource-b", capturedAt: 100, percent: 60))
        try IosReaderLocalDatabase.clearReadingPosition(identity: identity, wholeBook: true, databaseURL: url)
        let cleared = try await database.loadPosition(resourceId: "resource-a")
        let state = try await database.loadPositionSyncState()
        let retained = try await other.loadPosition(resourceId: "resource-b")
        XCTAssertNil(cleared)
        XCTAssertNil(state.pending)
        XCTAssertNotNil(retained)
        await database.close()
        await other.close()
    }

    private func makeIdentity(
        authorizationVersion: Int64,
        bookID: String = "book-a",
        resourceID: String,
        clientID: String = "ios-installation-c"
    ) -> ErmaoShared.ReaderLocalProgressIdentity {
        makeIdentity(
            namespace: makeNamespace(authorizationVersion: authorizationVersion),
            bookID: bookID,
            resourceID: resourceID,
            clientID: clientID
        )
    }

    private func makeIdentity(
        namespace: ErmaoShared.ReaderSyncNamespace,
        bookID: String = "book-a",
        resourceID: String,
        clientID: String = "ios-installation-c"
    ) -> ErmaoShared.ReaderLocalProgressIdentity {
        ErmaoShared.PublicKt.createReaderLocalProgressIdentity(
            namespace: namespace,
            clientId: clientID,
            bookId: bookID,
            resourceId: resourceID
        )
    }

    private func makeTarget(
        namespace: ErmaoShared.ReaderSyncNamespace,
        resourceID: String
    ) -> ErmaoShared.ReaderProgressSyncTarget {
        ErmaoShared.ReaderProgressSyncTarget(
            namespace: namespace,
            bookId: "book-a",
            resourceId: resourceID,
            sourceFormat: .epub
        )
    }

    private func makePosition(
        resourceID: String,
        capturedAt: Int64,
        percent: Double
    ) throws -> ErmaoShared.ReaderPositionLocalState {
        let locatorJSON = #"{"href":"OEBPS/Text/backcover.xhtml","type":"application/xhtml+xml","locations":{"cssSelector":".cover","totalProgression":0.25,"vendor":{"nullable":null}},"text":{"highlight":""}}"#
        let presentation = ErmaoShared.ReaderPositionPresentation(
            displayPercent: percent,
            totalProgression: percent / 100,
            currentHref: "OEBPS/Text/backcover.xhtml",
            chapter: ErmaoShared.ReaderChapterPresentation(
                href: "OEBPS/Text/backcover.xhtml",
                title: "封底",
                index: KotlinInt(int: 19),
                navigationKey: "chapter-backcover"
            ),
            page: nil,
            playback: nil
        )
        return ErmaoShared.ReaderPositionLocalState(
            resourceId: resourceID,
            clientId: "ios-installation-c",
            capturedAtEpochMillis: capturedAt,
            position: ErmaoShared.ReaderPositionReport(
                locator: try ErmaoShared.PublicKt.createReaderOpaqueLocator(payloadJson: locatorJSON),
                presentation: presentation
            )
        )
    }
}

private enum TestUploadFailure: Error {
    case expected
}

private final class RecordingReaderPositionPort: ErmaoShared.ReaderPositionServerPort, @unchecked Sendable {
    private let lock = NSLock()
    private let failure: Error?
    private var uploads: [ErmaoShared.ReaderPositionUpload] = []

    private let remote: ErmaoShared.ReaderProgressSnapshotV5?
    init(failure: Error? = nil, remote: ErmaoShared.ReaderProgressSnapshotV5? = nil) {
        self.failure = failure
        self.remote = remote
    }

    var lastPercent: Double? { withLock { uploads.last?.mutation.position.presentation.displayPercent } }

    var uploadCount: Int { withLock { uploads.count } }

    func push(upload: ErmaoShared.ReaderPositionUpload) async throws -> ErmaoShared.ReaderPositionPushResult {
        withLock { uploads.append(upload) }
        if let failure { throw failure }
        return accepted(upload: upload, revision: (remote?.revision ?? 0) + Int64(uploadCount))
    }

    func load(
        target: ErmaoShared.ReaderProgressSyncTarget,
        etag: String?
    ) async throws -> ErmaoShared.ReaderPositionQueryResult {
        ErmaoShared.ReaderPositionQueryResultCurrent(snapshot: remote, etag: etag)
    }

    private func withLock<T>(_ operation: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return operation()
    }
}

private final class BlockingReaderPositionPort: ErmaoShared.ReaderPositionServerPort, @unchecked Sendable {
    private let lock = NSLock()
    private var uploads: [ErmaoShared.ReaderPositionUpload] = []
    private var firstContinuation: CheckedContinuation<Void, Never>?

    var uploadedTimestamps: [Int64] { withLock { uploads.map(\.mutation.capturedAtEpochMillis) } }

    func push(upload: ErmaoShared.ReaderPositionUpload) async throws -> ErmaoShared.ReaderPositionPushResult {
        let shouldBlock = withLock {
            uploads.append(upload)
            return uploads.count == 1
        }
        if shouldBlock {
            await withCheckedContinuation { continuation in
                withLock { firstContinuation = continuation }
            }
        }
        return accepted(upload: upload, revision: Int64(withLock { uploads.count }))
    }

    func load(
        target: ErmaoShared.ReaderProgressSyncTarget,
        etag: String?
    ) async throws -> ErmaoShared.ReaderPositionQueryResult {
        ErmaoShared.ReaderPositionQueryResultCurrent(snapshot: nil, etag: etag)
    }

    func waitUntilFirstUploadStarts() async {
        while withLock({ uploads.isEmpty || firstContinuation == nil }) { await Task.yield() }
    }

    func releaseFirstUpload() {
        let continuation = withLock {
            let current = firstContinuation
            firstContinuation = nil
            return current
        }
        continuation?.resume()
    }

    private func withLock<T>(_ operation: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return operation()
    }
}

private final class ReaderPersistenceTestFileManager: FileManager {
    private let cachesURL: URL

    init(cachesURL: URL) {
        self.cachesURL = cachesURL
        super.init()
    }

    override func url(
        for directory: SearchPathDirectory,
        in domain: SearchPathDomainMask,
        appropriateFor url: URL?,
        create shouldCreate: Bool
    ) throws -> URL {
        if directory == .cachesDirectory { return cachesURL }
        return try super.url(for: directory, in: domain, appropriateFor: url, create: shouldCreate)
    }
}

private func accepted(
    upload: ErmaoShared.ReaderPositionUpload,
    revision: Int64
) -> ErmaoShared.ReaderPositionPushResult {
    let snapshot = ErmaoShared.ReaderProgressSnapshotV5(
        resourceId: upload.target.resourceId,
        clientId: upload.mutation.clientId,
        revision: revision,
        mutationId: upload.mutation.mutationId,
        capturedAtEpochMillis: upload.mutation.capturedAtEpochMillis,
        receivedAtEpochMillis: upload.mutation.capturedAtEpochMillis,
        position: upload.mutation.position
    )
    return ErmaoShared.ReaderPositionPushResultAccepted(
        response: ErmaoShared.ReaderPositionWriteResponse(
            acceptedMutationId: upload.mutation.mutationId,
            acceptedRevision: revision,
            currentSnapshot: snapshot
        )
    )
}

@MainActor
private final class PreferenceFailureState {
    var shouldFail = false
}
