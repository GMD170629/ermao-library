import Foundation
@preconcurrency import ReadiumShared
import XCTest
@testable import ErmaoLibrary

final class MobiPublicationFactoryTests: XCTestCase {
    override func setUp() {
        super.setUp()
#if targetEnvironment(simulator)
        XCTFail("MOBI Publication product tests require a connected physical iOS device")
#endif
    }

    func testFormalPublicationFactoryOpensMobiFamilyOnPhysicalDevice() async throws {
#if targetEnvironment(simulator)
        XCTFail("MOBI Publication product evidence must run on a physical iOS device")
#else
        let fixtures = [
            ("01-basic-mobi6", "mobi"),
            ("test", "azw3"),
            ("12-basic", "prc"),
            ("13-basic", "azw"),
        ]
        for fixture in fixtures {
            let url = try XCTUnwrap(
                Bundle(for: Self.self).url(
                    forResource: fixture.0,
                    withExtension: fixture.1
                )
            )
            let result = try await IosMobiPublicationFactory().open(
                fileURL: url,
                resourceID: "physical-\(fixture.0)",
                displayTitle: fixture.0
            )
            let firstLink = try XCTUnwrap(result.publication.readingOrder.first)
            let firstResource = try XCTUnwrap(result.publication.get(firstLink))
            let firstBytes = try await firstResource.read(range: 0 ..< 4096).get()
            XCTAssertFalse(firstBytes.isEmpty, fixture.0)
            await result.close()
        }
#endif
    }

    func testBuildsLazyPublicationFromAbiIndexesAndHierarchicalToc() async throws {
        let book = FixedMobiBook.fixture()
        let result = try await IosMobiPublicationFactory().build(
            book: book,
            resourceID: "parser-normalization"
        )

        XCTAssertEqual(result.format, .kf8)
        XCTAssertEqual(result.publication.readingOrder.map(\.href), ["text/chapter.xhtml"])
        XCTAssertEqual(result.publication.manifest.tableOfContents.count, 1)
        XCTAssertEqual(result.publication.manifest.tableOfContents.first?.href, "text/chapter.xhtml")
        XCTAssertEqual(
            result.publication.manifest.tableOfContents.first?.children.first?.href,
            "text/chapter.xhtml#section"
        )
        XCTAssertEqual(
            result.publication.resources.first { $0.rels.contains(.cover) }?.href,
            "images/cover.jpg"
        )
        let firstLink = try XCTUnwrap(
            result.publication.readingOrder.first { $0.href == "text/chapter.xhtml" }
        )
        let firstResource = try XCTUnwrap(result.publication.get(firstLink))
        let estimatedLength = try await firstResource.estimatedLength().get()
        XCTAssertNotNil(estimatedLength)
        let initialReadRequests = await book.readRequests()
        XCTAssertTrue(initialReadRequests.isEmpty)

        let search = try await result.publication.search(query: "Chapter").get()
        let matches = try await search.next().get()
        let match = try XCTUnwrap(matches?.locators.first)
        XCTAssertEqual(match.href.string, "text/chapter.xhtml")
        XCTAssertEqual(match.text.highlight, "Chapter")
        search.close()

        await result.close()
        await result.close()
        let closeCount = await book.closeCount()
        XCTAssertEqual(closeCount, 1)
    }

    func testBinaryResourceStreamsInChunksNoLargerThanCoreLimit() async throws {
        let book = FixedMobiBook.fixture(binarySize: IosMobiBook.maximumReadBytes * 2 + 31)
        let result = try await IosMobiPublicationFactory().build(
            book: book,
            resourceID: "streaming-fixture"
        )
        let resourceLink = try XCTUnwrap(
            result.publication.resources.first { $0.href == "assets/large.bin" }
        )
        let resource = try XCTUnwrap(result.publication.get(resourceLink))

        let data = try await resource.read().get()
        XCTAssertEqual(data.count, IosMobiBook.maximumReadBytes * 2 + 31)
        let requests = await book.readRequests().filter { $0.index == 3 }
        XCTAssertEqual(requests.map(\.length), [
            IosMobiBook.maximumReadBytes,
            IosMobiBook.maximumReadBytes,
            31,
        ])
        XCTAssertTrue(requests.allSatisfy { $0.length <= IosMobiBook.maximumReadBytes })

        await result.close()
    }

    func testStructuralTocNodeRetainsEmptyGroupTargetAndChildTarget() async throws {
        let book = FixedMobiBook.fixture(structuralTocRoot: true)
        let result = try await IosMobiPublicationFactory().build(
            book: book,
            resourceID: "structural-toc"
        )

        let root = try XCTUnwrap(result.publication.manifest.tableOfContents.first)
        XCTAssertEqual(root.href, "")
        XCTAssertEqual(root.properties["shuku:navigationKey"]?.string, "chapter-0")
        let child = try XCTUnwrap(root.children.first)
        XCTAssertEqual(child.href, "text/chapter.xhtml#section")
        XCTAssertEqual(child.properties["shuku:navigationKey"]?.string, "chapter-1")
        await result.close()
    }

    func testReadingOrderRetainsOnlyRenderedReadabilityAcrossLookups() async throws {
        for unreadable in [false, true] {
            let marker = unreadable ? #" data-shuku-resource-error="RESOURCE_UNREADABLE""# : ""
            let book = FixedMobiBook.fixture(
                markup: #"<html xmlns="http://www.w3.org/1999/xhtml"><head/><body\#(marker)>Text</body></html>"#
            )
            let result = try await IosMobiPublicationFactory().build(book: book, resourceID: "rendered-marker")
            let link = try XCTUnwrap(result.publication.readingOrder.first)
            let resource = try XCTUnwrap(result.publication.get(link) as? IosMobiLazyResource)
            let before = await resource.renderedUnreadable
            XCTAssertNil(before)
            _ = try await resource.read().get()
            let requestsAfterRead = await book.readRequests().count
            let secondLookup = try XCTUnwrap(result.publication.get(link) as? IosMobiLazyResource)
            let rendered = await secondLookup.renderedUnreadable
            XCTAssertEqual(rendered, unreadable)
            let requestsAfterLookup = await book.readRequests().count
            XCTAssertEqual(requestsAfterLookup, requestsAfterRead)
            await result.close()
        }
    }

    func testLegacyMarkupAndCssAreSanitizedBeforeReadiumDelivery() async throws {
        let book = FixedMobiBook.fixture(
            markup: """
            <html xmlns="http://www.w3.org/1999/xhtml"><head></head><body onload="steal()">
            <script src="https://evil.example/a.js">steal()</script>
            <img src="https://evil.example/cover.jpg"/><a href="chapter2.xhtml">Local</a>
            <p style="background:url(https://evil.example/tracker.png)">Text</p>
            </body></html>
            """,
            css: """
            @import url("https://evil.example/theme.css");
            body { background: url(//evil.example/pixel.png); }
            p { background: url('../images/local.png'); }
            """,
            markupMediaType: nil
        )
        let result = try await IosMobiPublicationFactory().build(
            book: book,
            resourceID: "sanitizer-fixture"
        )
        let markupLink = try XCTUnwrap(
            result.publication.readingOrder.first { $0.href == "text/chapter.xhtml" }
        )
        let cssLink = try XCTUnwrap(
            result.publication.resources.first { $0.href == "styles/book.css" }
        )
        let markupResource = try XCTUnwrap(result.publication.get(markupLink))
        let cssResource = try XCTUnwrap(result.publication.get(cssLink))

        let markupData = try await markupResource.read().get()
        let cssData = try await cssResource.read().get()
        let markup = try XCTUnwrap(String(data: markupData, encoding: .utf8))
        let css = try XCTUnwrap(String(data: cssData, encoding: .utf8))
        XCTAssertTrue(markup.contains("Content-Security-Policy"))
        XCTAssertFalse(markup.localizedCaseInsensitiveContains("<script"))
        XCTAssertFalse(markup.localizedCaseInsensitiveContains("onload="))
        XCTAssertFalse(markup.contains("https://evil.example"))
        XCTAssertTrue(markup.contains("href=\"chapter2.xhtml\""))
        XCTAssertFalse(css.contains("https://evil.example"))
        XCTAssertFalse(css.contains("//evil.example"))
        XCTAssertTrue(css.contains("../images/local.png"))

        await result.close()
    }

    func testUnknownAndMissingMobiMimeTypesReachTheDecoderAndSvgIsSanitized() async throws {
        let book = FixedMobiBook.fixture(
            markupMediaType: nil,
            includeSvg: true,
            unknownAssetMediaType: "application/x-reader-future"
        )
        let result = try await IosMobiPublicationFactory().build(
            book: book,
            resourceID: "unknown-mime-fixture"
        )
        XCTAssertEqual(result.normalizationIdentifier, IosMobiPublicationIdentity.normalizationIdentifier)

        let chapter = try XCTUnwrap(result.publication.readingOrder.first)
        let chapterResource = try XCTUnwrap(result.publication.get(chapter))
        let chapterData = try await chapterResource.read().get()
        XCTAssertTrue(String(decoding: chapterData, as: UTF8.self).contains("Content-Security-Policy"))

        let svgLink = try XCTUnwrap(result.publication.resources.first { $0.href == "images/figure.svg" })
        let svgResource = try XCTUnwrap(result.publication.get(svgLink))
        let svgData = try await svgResource.read().get()
        let svg = String(decoding: svgData, as: UTF8.self)
        XCTAssertTrue(svg.contains("<svg"))
        XCTAssertFalse(svg.localizedCaseInsensitiveContains("<script"))

        await result.close()
    }

    func testRejectsEscapingDuplicateAndInvalidTocResources() async {
        let invalidPath = FixedMobiBook.fixture(resourceNameOverride: "../../private.xhtml")
        do {
            _ = try await IosMobiPublicationFactory().build(
                book: invalidPath,
                resourceID: "invalid-path"
            )
            XCTFail("Expected invalid resource path")
        } catch {
            XCTAssertEqual(error as? IosMobiPublicationError, .invalidResourcePath("../../private.xhtml"))
        }

        let duplicatePath = FixedMobiBook.fixture(resourceNameOverride: "styles/book.css")
        do {
            _ = try await IosMobiPublicationFactory().build(
                book: duplicatePath,
                resourceID: "duplicate-path"
            )
            XCTFail("Expected duplicate resource path")
        } catch {
            XCTAssertEqual(error as? IosMobiPublicationError, .duplicateResourcePath("styles/book.css"))
        }

        let invalidToc = FixedMobiBook.fixture(invalidTocParent: true)
        do {
            _ = try await IosMobiPublicationFactory().build(
                book: invalidToc,
                resourceID: "invalid-toc"
            )
            XCTFail("Expected invalid table of contents")
        } catch {
            XCTAssertEqual(error as? IosMobiPublicationError, .invalidTableOfContents)
        }
    }

    func testPublicationPathRejectsEncodedTraversalAndSchemes() {
        XCTAssertNil(IosMobiPublicationPath.resourcePath("%2e%2e/private.xhtml"))
        XCTAssertNil(IosMobiPublicationPath.resourcePath("https%3A//evil.example/book.xhtml"))
        XCTAssertNil(IosMobiPublicationPath.resourcePath("OPS%5cprivate.xhtml"))
        XCTAssertEqual(
            IosMobiPublicationPath.resourcePath("/OPS/./text/../chapter.xhtml"),
            "OPS/chapter.xhtml"
        )
    }

    func testManagedStorePersistsValidatedOriginalAzw3BySourceIdentity() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("managed-mobi-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try IosManagedPublicationStore(root: root)
        let originalURL = try XCTUnwrap(
            Bundle(for: Self.self).url(forResource: "test", withExtension: "azw3")
        )
        let original = try Data(contentsOf: originalURL)
        let imported = try await store.importPublication(
            from: originalURL, resourceID: "volume-azw3", displayTitle: "AZW3 fixture",
            sourceFormat: .azw3, bookID: "work-azw3", assetID: "asset-azw3",
            parserVersion: IosMobiBook.parserIdentifier,
            normalizationVersion: IosMobiPublicationIdentity.normalizationIdentifier
        )
        XCTAssertEqual(imported.sourceFormat, .azw3)
        XCTAssertEqual(imported.fileURL.pathExtension, "azw3")
        XCTAssertEqual(try Data(contentsOf: imported.fileURL), original)
        let restored = try await store.resolve(resourceID: imported.resourceID)
        XCTAssertEqual(restored.sourceFormat, .azw3)
        XCTAssertEqual(restored.resourceID, "volume-azw3")
        XCTAssertEqual(restored.byteCount, Int64(original.count))
    }

}

private actor FixedMobiBook: IosMobiBookAccess {
    struct StoredResource: Sendable {
        let info: IosMobiResourceInfo
        let content: Data
    }

    struct ReadRequest: Equatable, Sendable {
        let index: Int
        let offset: UInt64
        let length: Int
    }

    private let bookInfo: IosMobiBookInfo
    private let metadataValues: [IosMobiMetadataField: String]
    private let resources: [StoredResource]
    private let readingOrder: [Int]
    private let tocEntries: [IosMobiTocInfo]
    private var requests: [ReadRequest] = []
    private var numberOfCloses = 0
    private var closed = false

    init(
        bookInfo: IosMobiBookInfo,
        metadata: [IosMobiMetadataField: String],
        resources: [StoredResource],
        readingOrder: [Int],
        toc: [IosMobiTocInfo]
    ) {
        self.bookInfo = bookInfo
        metadataValues = metadata
        self.resources = resources
        self.readingOrder = readingOrder
        tocEntries = toc
    }

    func info() throws -> IosMobiBookInfo { bookInfo }
    func metadata(_ field: IosMobiMetadataField) throws -> String? { metadataValues[field] }
    func resource(at index: Int) throws -> IosMobiResourceInfo { resources[index].info }

    func readResource(at index: Int, offset: UInt64, length: Int) throws -> Data {
        guard !closed else { throw IosMobiPublicationError.closed }
        requests.append(ReadRequest(index: index, offset: offset, length: length))
        let data = resources[index].content
        let lower = min(Int(offset), data.count)
        let upper = min(lower + length, data.count)
        return data[lower ..< upper]
    }

    func readingOrderResourceIndex(at position: Int) throws -> Int { readingOrder[position] }
    func toc(at index: Int) throws -> IosMobiTocInfo { tocEntries[index] }

    func close() {
        guard !closed else { return }
        closed = true
        numberOfCloses += 1
    }

    func readRequests() -> [ReadRequest] { requests }
    func closeCount() -> Int { numberOfCloses }

    static func fixture(
        binarySize: Int = 17,
        markup: String = "<html><head></head><body><h1 id=\"section\">Chapter</h1></body></html>",
        css: String = "body { color: black; }",
        markupMediaType: String? = "application/xhtml+xml",
        includeSvg: Bool = false,
        unknownAssetMediaType: String? = nil,
        resourceNameOverride: String? = nil,
        invalidTocParent: Bool = false,
        structuralTocRoot: Bool = false
    ) -> FixedMobiBook {
        var contents: [(String, String?, IosMobiResourceCategory, Data)] = [
            (
                resourceNameOverride ?? "text/chapter.xhtml",
                markupMediaType,
                .markup,
                Data(markup.utf8)
            ),
            ("styles/book.css", "text/css", .flow, Data(css.utf8)),
            ("images/cover.jpg", "image/jpeg", .asset, Data([0xFF, 0xD8, 0xFF, 0xD9])),
            ("assets/large.bin", unknownAssetMediaType ?? "application/octet-stream", .asset, Data(repeating: 0xA5, count: binarySize)),
        ]
        if includeSvg {
            contents.append(
                (
                    "images/figure.svg",
                    "image/svg+xml; charset=utf-8",
                    .asset,
                    Data(#"<svg xmlns="http://www.w3.org/2000/svg"><script>steal()</script><circle cx="1" cy="1" r="1"/></svg>"#.utf8)
                )
            )
        }
        let resources = contents.enumerated().map { index, value in
            StoredResource(
                info: IosMobiResourceInfo(
                    category: value.2,
                    sourceUID: UInt64(index + 100),
                    decodedLength: UInt64(value.3.count),
                    sourceName: value.0,
                    mediaType: value.1
                ),
                content: value.3
            )
        }
        let toc = [
            IosMobiTocInfo(
                parentIndex: invalidTocParent ? 1 : nil,
                targetResourceIndex: structuralTocRoot ? nil : 0,
                title: "Chapter",
                fragment: nil
            ),
            IosMobiTocInfo(
                parentIndex: 0,
                targetResourceIndex: 0,
                title: "Section",
                fragment: "section"
            ),
        ]
        return FixedMobiBook(
            bookInfo: IosMobiBookInfo(
                format: .kf8,
                readingDirection: .leftToRight,
                resourceCount: resources.count,
                readingOrderCount: 1,
                tocCount: toc.count,
                warningCount: 0,
                coverResourceIndex: 2
            ),
            metadata: [
                .title: "Fixture",
                .author: "Author",
                .language: "en",
            ],
            resources: resources,
            readingOrder: [0],
            toc: toc
        )
    }
}
