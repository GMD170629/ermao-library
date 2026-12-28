import Foundation
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumShared

struct IosCbzPage: Equatable, Sendable {
    let pageIndex: Int
    let resourceHref: String
    // An image-only ebook keeps the spine href as its cross-device locator.
    let imageHref: String?
    let mediaType: String
    let width: Int?
    let height: Int?
    let title: String?

    init(
        pageIndex: Int,
        resourceHref: String,
        mediaType: String,
        width: Int?,
        height: Int?,
        title: String? = nil,
        imageHref: String? = nil
    ) {
        self.pageIndex = pageIndex
        self.resourceHref = resourceHref
        self.imageHref = imageHref
        self.mediaType = mediaType
        self.width = width
        self.height = height
        self.title = title
    }
}

enum IosCbzError: Error, Equatable, Sendable {
    case invalidArchive
    case encrypted
    case unsafeEntry
    case limitExceeded
}

/// Metadata from the shared ZIP/RAR/7z archive core.
struct IosCbzArchiveIndex: Sendable {
    let pages: [IosCbzPage]
    let sourceIndices: [Int]
    let readingDirection: String?

    init(fileURL: URL, pageTitleHints: [IosCbzPage] = [], readDirection: Bool = true, password: String? = nil) throws {
        let core: IosArchiveCore
        do {
            core = try IosArchiveCore(fileURL: fileURL, password: password)
        } catch let failure as IosArchiveCoreFailure {
            throw iosArchiveReaderFailure(failure)
        }
        defer { core.close() }
        try self.init(core: core, pageTitleHints: pageTitleHints, readDirection: readDirection)
    }

    fileprivate init(core: IosArchiveCore, pageTitleHints: [IosCbzPage], readDirection: Bool) throws {
        let order = ErmaoShared.ComicArchiveOrder(paths: core.pages.map(\.path))
        let indices = order.pageIndices.map { Int($0.intValue) }
        guard !indices.isEmpty else { throw IosCbzError.invalidArchive }
        sourceIndices = indices
        pages = indices.enumerated().map { index, sourceIndex in
            let page = core.pages[sourceIndex]
            return IosCbzPage(
                pageIndex: index,
                resourceHref: "pages/\(index)",
                mediaType: Self.imageMediaType(page.path) ?? "image/*",
                width: nil,
                height: nil,
                title: ErmaoShared.ComicArchiveOrder.companion.pageTitle(
                    path: page.path, hint: pageTitleHints.indices.contains(index) ? pageTitleHints[index].title : nil
                )
            )
        }
        if readDirection, let source = order.comicInfoIndex, let data = try? core.readPage(at: Int(source.intValue)) {
            readingDirection = order.readingDirection(xml: String(decoding: data, as: UTF8.self))
        } else {
            readingDirection = nil
        }
    }

    func requireCanonicalPages(_ candidate: [IosCbzPage]) throws {
        guard candidate == pages,
              candidate.enumerated().allSatisfy({ offset, page in page.pageIndex == offset })
        else { throw IosCbzError.invalidArchive }
    }

    static func imageMediaType(_ name: String) -> String? {
        guard let fileExtension = name.split(separator: ".").last?.lowercased() else { return nil }
        return ErmaoShared.PublicKt.readerSafetyComicPageMimeType(extension: ".\(fileExtension)")
    }


}

@MainActor
struct IosCbzPublicationFactory {
    func open(_ managed: IosManagedPublication, pageTitleHints: [IosCbzPage], password: String? = nil) async throws -> IosOpenedReadiumPublication {
        guard [.cbz, .zip, .cbr, .rar, .cb7, .sevenz].contains(managed.sourceFormat) else {
            throw IosReaderFailure(code: .comicArchiveFormatUnsupported)
        }
        let core: IosArchiveCore
        do {
            core = try IosArchiveCore(fileURL: managed.fileURL, password: password)
        } catch let failure as IosArchiveCoreFailure {
            throw iosArchiveReaderFailure(failure)
        } catch {
            throw IosReaderFailure(code: .comicArchiveOpenFailed, underlyingError: error as NSError)
        }
        let localPages: [IosCbzPage]
        let container: IosArchiveComicContainer
        do {
            let index = try IosCbzArchiveIndex(core: core, pageTitleHints: pageTitleHints, readDirection: false)
            localPages = index.pages
            container = try IosArchiveComicContainer(core: core, index: index)
        } catch IosCbzError.invalidArchive {
            core.close()
            throw IosReaderFailure(code: .comicArchiveCorrupt)
        } catch {
            core.close()
            throw IosReaderFailure(code: .comicArchiveOpenFailed, underlyingError: error as NSError)
        }
        let links = localPages.compactMap { page -> Link? in
            guard let mediaType = MediaType(page.mediaType) else { return nil }
            return Link(
                href: page.resourceHref,
                mediaType: mediaType,
                title: page.title ?? String(page.pageIndex + 1)
            )
        }
        guard links.count == localPages.count else {
            container.close()
            throw IosReaderFailure(code: .corruptFile)
        }
        guard let fallbackMediaType = localPages.first.flatMap({ MediaType($0.mediaType) }) else {
            container.close()
            throw IosReaderFailure(code: .corruptFile)
        }
        let publication = Publication(
            manifest: Manifest(
                metadata: Metadata(
                    identifier: "urn:shuku:cbz:\(managed.resourceID)",
                    conformsTo: [.divina],
                    title: managed.displayTitle,
                    layout: .fixed,
                    readingProgression: .ltr,
                    numberOfPages: links.count
                ),
                readingOrder: links,
                tableOfContents: links
            ),
            container: container,
            servicesBuilder: PublicationServicesBuilder(
                positions: PerResourcePositionsService.makeFactory(fallbackMediaType: fallbackMediaType)
            )
        )
        return IosOpenedReadiumPublication(publication: publication) {
            publication.close()
            container.close()
        }
    }




}

private final class IosArchiveComicContainer: Container, @unchecked Sendable {
    let sourceURL: AbsoluteURL? = nil
    let entries: Set<AnyURL>
    private let core: IosArchiveCore
    private let sourceIndexByHref: [String: Int]

    init(core: IosArchiveCore, index: IosCbzArchiveIndex) throws {
        self.core = core
        sourceIndexByHref = Dictionary(uniqueKeysWithValues: index.pages.map {
            ($0.resourceHref, index.sourceIndices[$0.pageIndex])
        })
        entries = try Set(index.pages.map { page in
            guard let url = AnyURL(string: page.resourceHref) else {
                throw IosReaderFailure(code: .invalidResponse)
            }
            return url
        })
    }

    subscript(url: any URLConvertible) -> (any ReadiumShared.Resource)? {
        guard let sourceIndex = sourceIndexByHref[url.anyURL.string] else { return nil }
        return DataResource { [core] in
            do {
                let bytes = try core.readPage(at: sourceIndex)
                return .success(bytes)
            } catch let failure as IosArchiveCoreFailure {
                // Preserve archive-core's stable detector outcome through the Readium resource
                // boundary. In particular, a lazy page-size violation must use the generated
                // COMIC.PAGE_MAX_BYTES rule rather than becoming a generic decoding failure.
                return .failure(.decoding(iosArchiveReaderFailure(failure)))
            } catch {
                return .failure(.decoding(error))
            }
        }
    }

    func close() { core.close() }
}

private final class IosRemoteComicContainer: Container, @unchecked Sendable {
    let sourceURL: AbsoluteURL? = nil
    let entries: Set<AnyURL>

    private let onFailure: @MainActor @Sendable (IosReaderFailure) -> Void
    private let source: ErmaoShared.RemoteComicReaderSource
    private let server: any ErmaoShared.ComicPageServerPort
    private let imageVariant: ErmaoShared.ReaderComicImageVariant
    private let pageByHref: [String: Int]

    init(
        source: ErmaoShared.RemoteComicReaderSource,
        pages: [IosCbzPage],
        server: any ErmaoShared.ComicPageServerPort,
        imageVariant: ErmaoShared.ReaderComicImageVariant,
        onFailure: @escaping @MainActor @Sendable (IosReaderFailure) -> Void
    ) throws {
        self.onFailure = onFailure
        self.source = source
        self.server = server
        self.imageVariant = imageVariant
        pageByHref = Dictionary(uniqueKeysWithValues: pages.map { ($0.resourceHref, $0.pageIndex) })
        entries = try Set(pages.map {
            guard let url = AnyURL(string: $0.resourceHref) else {
                throw IosReaderFailure(code: .corruptFile)
            }
            return url
        })
    }

    subscript(url: any URLConvertible) -> (any ReadiumShared.Resource)? {
        let href = url.anyURL.string
        guard let pageIndex = pageByHref[href] else { return nil }
        return DataResource { [source, server, imageVariant, onFailure] in
            do {
                let result = try await server.read(
                    source: source,
                    pageIndex: Int32(pageIndex),
                    variant: imageVariant
                )
                guard let content = result as? ErmaoShared.ComicPageReadResultContent else {
                    let failure = result as? ErmaoShared.ComicPageReadResultFailure
                    let native = IosReaderFailure(
                        code: failure.map { IosReaderFailureCode(sharedCode: $0.readerError.code) } ?? .engineError
                    )
                    await onFailure(native)
                    return .failure(.decoding(native))
                }
                return .success(content.bytes.foundationData())
            } catch {
                await onFailure(IosReaderFailure(code: .engineError, underlyingError: error as NSError))
                return .failure(.decoding(error))
            }
        }
    }
}

@MainActor
struct IosRemoteComicPublicationFactory {
    func open(
        source: ErmaoShared.RemoteComicReaderSource,
        pages: [IosCbzPage],
        server: any ErmaoShared.ComicPageServerPort,
        imageVariant: ErmaoShared.ReaderComicImageVariant = .original,
        onFailure: @escaping @MainActor @Sendable (IosReaderFailure) -> Void
    ) throws -> IosOpenedReadiumPublication {
        let container = try IosRemoteComicContainer(
            source: source,
            pages: pages,
            server: server,
            imageVariant: imageVariant,
            onFailure: onFailure
        )
        let links = pages.compactMap { page -> Link? in
            guard let mediaType = MediaType(page.mediaType) else { return nil }
            return Link(href: page.resourceHref, mediaType: mediaType, title: String(page.pageIndex + 1))
        }
        guard links.count == pages.count,
              let fallbackMediaType = pages.first.flatMap({ MediaType($0.mediaType) })
        else {
            container.close()
            throw IosReaderFailure(code: .corruptFile)
        }
        let publication = Publication(
            manifest: Manifest(
                metadata: Metadata(
                    identifier: "urn:shuku:comic:\(source.resourceId)",
                    conformsTo: [.divina],
                    title: source.displayTitle,
                    layout: .fixed,
                    readingProgression: .ltr,
                    numberOfPages: links.count
                ),
                readingOrder: links,
                tableOfContents: links
            ),
            container: container,
            servicesBuilder: PublicationServicesBuilder(
                positions: PerResourcePositionsService.makeFactory(fallbackMediaType: fallbackMediaType)
            )
        )
        return IosOpenedReadiumPublication(publication: publication) { publication.close() }
    }
}

private func iosArchiveReaderFailure(_ failure: IosArchiveCoreFailure) -> IosReaderFailure {
    if let safetyFailure = ErmaoShared.PublicKt.readerSafetyComicArchiveDetectorFailure(
        stableCode: failure.stableCode
    ) {
        return IosReaderFailure.safety(safetyFailure, underlyingError: failure as NSError)
    }
    let code = ErmaoShared.PublicKt.readerErrorCodeForFailure(failureCode: failure.stableCode, recoverable: false)
    return IosReaderFailure(code: IosReaderFailureCode(sharedCode: code), underlyingError: failure as NSError)
}
