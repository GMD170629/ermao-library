import Foundation
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumShared

/// The ebook owns the publication for both layouts. The comic viewer borrows
/// only the protected publication and a list of image links in spine order.
@MainActor
struct IosImageBook {
    let publication: Publication
    let pages: [IosCbzPage]
    let initialPage: Int
    let initialOffset: Double

    static func ebookLocator(_ locator: Locator) -> Locator {
        let chapter = ErmaoShared.ImageBookChapter.shared
        guard chapter.isImage(mediaType: locator.mediaType.string) else { return locator }
        let saved = locator.locations[chapter.progressionKey]?.double ?? 0
        return Locator(
            href: locator.href, mediaType: .xhtml,
            locations: .init(progression: chapter.savedProgression(value: saved))
        )
    }

    static func inspect(_ publication: Publication, current: Locator?) async throws -> IosImageBook? {
        var pages: [IosCbzPage] = []
        for chapter in publication.readingOrder {
            try Task.checkCancellation()
            guard let resource = publication.get(chapter) else { throw IosReaderFailure(code: .resourceMissing) }
            let data = try await IosComicResourceBox(resource).resource.read().get()
            let rules = ErmaoShared.ImageBookChapter.shared
            var ignored = 0
            var references: [String] = []
            var hasText = false
            try IosEpubChapterProjection.parseXML(data, onStart: { name, attributes in
                if rules.ignoreElement(name: name) { ignored += 1 }
                if ignored == 0 && (name == "img" || name == "image") {
                    references.append(attributes["src"] ?? attributes["href"] ?? "")
                }
            }, onText: { text in
                if ignored == 0, rules.hasText(text: text) { hasText = true }
            }, onEnd: { name in
                if rules.ignoreElement(name: name) { ignored -= 1 }
            })
            guard !hasText else { return nil }
            let directory = chapter.href.split(separator: "/").dropLast().joined(separator: "/")
            for raw in references {
                guard !raw.isEmpty,
                      let target = IosEpubChapterProjection.resolveURL(basePath: directory, raw: raw),
                      let link = publication.linkWithHREF(target.removingFragment().removingQuery()),
                      let type = link.mediaType?.string, rules.isImage(mediaType: type)
                else { return nil }
                pages.append(IosCbzPage(
                    pageIndex: pages.count, resourceHref: chapter.href, mediaType: type,
                    width: nil, height: nil, imageHref: link.href
                ))
            }
        }
        guard !pages.isEmpty else { return nil }
        let lookup = ErmaoShared.ComicPageIndex(readingOrder: pages.map(\.resourceHref))
        let initial = current.flatMap { lookup.pageReference(for: $0) }
        let savedLine = current.flatMap { locator in
            ErmaoShared.ImageBookChapter.shared.isImage(mediaType: locator.mediaType.string)
                ? locator.locations.progression : nil
        }
        return IosImageBook(
            publication: publication, pages: pages, initialPage: Int(initial?.pageIndex ?? 0),
            initialOffset: savedLine ?? 0
        )
    }
}
