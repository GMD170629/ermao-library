import Foundation
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumShared

struct IosReaderQuery: Equatable {
    var keyword = ""
    var chapterOnly = false
    var matchCase = false
    var exact = false
    var text: String { keyword.trimmingCharacters(in: .whitespacesAndNewlines) }
}

enum IosReaderSearchPhase { case idle, searching, complete, cancelled, failed }

struct IosReaderHit: Identifiable {
    let id: Int
    let beginsChapter: Bool
    let chapter: String
    enum Target: Equatable {
        case book(Locator)
        case pdf(Int, ReaderPdfPassage)
    }
    let target: Target

    var text: Locator.Text {
        switch target {
        case .book(let locator): return locator.text
        case .pdf(_, let passage):
            return .init(after: passage.after, before: passage.before, highlight: passage.quote)
        }
    }
}

/// Readium's built-in literal option also forces case sensitivity. Keep the two
/// switches independent and advance past the match, as in the shared examples.
struct IosReaderLiteralSearch: StringSearchAlgorithm {
    let options = SearchOptions(caseSensitive: false, diacriticSensitive: false, exact: false)

    func findRanges(
        of query: String, options: SearchOptions, in text: String, language: Language?
    ) async -> [Range<String.Index>] {
        guard !query.isEmpty else { return [] }
        var mode: String.CompareOptions = []
        if options.caseSensitive != true { mode.insert(.caseInsensitive) }
        if options.exact != true && options.diacriticSensitive != true { mode.insert(.diacriticInsensitive) }
        var found: [Range<String.Index>] = []
        var next = text.startIndex
        while !Task.isCancelled, next < text.endIndex,
              let range = text.range(of: query, options: mode, range: next..<text.endIndex),
              !range.isEmpty {
            found.append(range)
            next = range.upperBound
        }
        return found
    }

    static func factory() -> SearchServiceFactory {
        ContentSearchService.makeFactory(snippetLength: 48, searchAlgorithm: Self())
    }
}

@MainActor
struct IosReaderBookSearch {
    let publication: Publication
    let contents: [IosReaderTocEntry]
    let current: Locator?
    let chapterID: String?

    func scan(_ query: IosReaderQuery, append: ([IosReaderHit]) -> Void) async throws {
        let target: Publication
        if query.chapterOnly {
            guard let href = current?.href.removingFragment(),
                  let index = publication.readingOrder.firstIndexWithHREF(href) else { return }
            let link = publication.readingOrder[index]
            guard let resource = publication.get(link) else { throw IosReaderFailure(code: .readFailed) }
            // Use the same protected Resource. No other reading-order document is opened.
            var manifest = publication.manifest
            manifest.readingOrder = [link]
            target = Publication(
                manifest: manifest,
                container: SingleResourceContainer(resource: resource, at: link.url()),
                servicesBuilder: PublicationServicesBuilder(
                    content: DefaultContentService.makeFactory(resourceContentIteratorFactories: [HTMLResourceContentIterator.Factory()]),
                    search: IosReaderLiteralSearch.factory()
                )
            )
        } else {
            target = publication
        }
        defer { if target !== publication { target.close() } }
        let options = SearchOptions(caseSensitive: query.matchCase, diacriticSensitive: query.exact, exact: query.exact)
        let iterator = try await target.search(query: query.text, options: options).get()
        defer { iterator.close() }
        var count = 0
        var previousChapter: String?
        var sections: [String: [(Double, IosReaderTocEntry)]] = [:]
        while !Task.isCancelled, let batch = try await iterator.next().get() {
            try Task.checkCancellation()
            var hits: [IosReaderHit] = []
            for var locator in batch.locators {
                try Task.checkCancellation()
                let href = locator.href.removingFragment()
                guard let spine = publication.readingOrder.firstIndexWithHREF(href),
                      let quote = locator.text.highlight, !quote.isEmpty else { continue }
                if sections[href.string] == nil {
                    sections[href.string] = try await boundaries(for: href, in: target)
                }
                let candidates = sections[href.string] ?? []
                let position = locator.locations.progression ?? 0
                let entry = candidates.last(where: { $0.0 <= position })?.1 ?? candidates.first?.1
                if query.chapterOnly, let chapterID, candidates.count > 1, entry?.id != chapterID { continue }
                if query.chapterOnly { locator.locations.totalProgression = nil }
                let fallback = String(localized: "reader.notes.section").replacingOccurrences(of: "{index}", with: "\(spine + 1)")
                let currentChapter = entry?.id ?? href.string
                hits.append(IosReaderHit(
                    id: count, beginsChapter: currentChapter != previousChapter,
                    chapter: entry?.title ?? locator.title ?? fallback, target: .book(locator)
                ))
                previousChapter = currentChapter
                count += 1
            }
            try Task.checkCancellation()
            if !hits.isEmpty { append(hits) }
            await Task.yield()
        }
    }

    // ContentSearchService and ContentIterator use the same per-element progression.
    // Resolve fragment starts only for a chapter file with several labelled sections.
    private func boundaries(for href: AnyURL, in target: Publication) async throws -> [(Double, IosReaderTocEntry)] {
        let entries = contents.filter { entry in
            guard let value = entry.href, let url = AnyURL(string: value) else { return false }
            return url.removingFragment().isEquivalentTo(href)
        }
        guard entries.count > 1 else { return entries.map { (0, $0) } }
        var result: [(Double, IosReaderTocEntry)] = []
        for entry in entries {
            try Task.checkCancellation()
            guard let raw = entry.href, let separator = raw.firstIndex(of: "#") else {
                result.append((0, entry))
                continue
            }
            let fragment = String(raw[raw.index(after: separator)...])
            let id = (fragment.removingPercentEncoding ?? fragment)
                .replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"")
            var start = Locator(href: href, mediaType: .xhtml)
            start.locations.cssSelector = "[id=\"\(id)\"]"
            guard let content = target.content(from: start) else { continue }
            let iterator = content.iterator()
            if let element = try await iterator.next(), element.locator.href.removingFragment().isEquivalentTo(href),
               let progression = element.locator.locations.progression {
                result.append((progression, entry))
            }
        }
        return result.sorted { $0.0 < $1.0 }
    }
}
