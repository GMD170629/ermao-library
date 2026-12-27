import Foundation
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumShared

enum IosReaderDirectory: String, Identifiable, Hashable {
    case chapters, pages, illustrations, tables, audio, video, volumes
    var id: String { rawValue }
    var label: String { "reader.toc." + rawValue }

    static func authored(in publication: Publication) -> [Self: [IosReaderTocEntry]] {
        let groups: [(Self, [ReadiumShared.Link])] = [
            (.pages, publication.pageList),
            (.illustrations, publication.listOfIllustrations), (.tables, publication.listOfTables),
            (.audio, publication.listOfAudioClips), (.video, publication.listOfVideoClips),
        ]
        var result: [Self: [IosReaderTocEntry]] = [:]
        for (kind, links) in groups {
            var entries: [IosReaderTocEntry] = []
            func append(_ nodes: [ReadiumShared.Link], _ depth: Int) {
                for link in nodes {
                    let title = link.title?.trimmingCharacters(in: .whitespacesAndNewlines)
                    if let title, !title.isEmpty, let url = AnyURL(string: link.href),
                       publication.readingOrder.firstIndexWithHREF(url.removingFragment()) != nil {
                        entries.append(IosReaderTocEntry(
                            id: "\(kind.id)-\(entries.count)", title: title, href: link.href, depth: depth
                        ))
                    }
                    append(link.children, depth + 1)
                }
            }
            append(links, 0)
            if !entries.isEmpty { result[kind] = entries }
        }
        return result
    }
}

struct IosReaderFootnote: Identifiable {
    struct Reference: Identifiable {
        let id: Int
        let title: String
        let href: String
    }

    let id: String
    let text: String
    let references: [Reference]

    init(href: String, content: String) {
        id = href
        let parser = NoteText()
        parser.read(content)
        text = parser.output.trimmingCharacters(in: .whitespacesAndNewlines)
        references = parser.links.enumerated().compactMap { index, link in
            guard ErmaoShared.PublicKt.readerAllowsAuthoredUserNavigation(value: link.href) else { return nil }
            if URL(string: link.href)?.scheme != nil {
                return Reference(id: index, title: link.title, href: link.href)
            }
            guard let base = RelativeURL(string: href), let relative = RelativeURL(string: link.href),
                  let target = base.resolve(relative)?.normalized else { return nil }
            return Reference(id: index, title: link.title, href: target.string)
        }
    }

    // The SDK passes the note's inner HTML. Render text and explicit links only.
    private final class NoteText: NSObject, XMLParserDelegate {
        var output = ""
        var links: [(title: String, href: String)] = []
        private var activeLink: (href: String, title: String)?
        private var suppressed = 0

        func read(_ source: String) {
            let markup = source.replacingOccurrences(of: "&nbsp;", with: "\u{00a0}")
                .replacingOccurrences(of: "<br\\s*/?>", with: "\n", options: [.regularExpression, .caseInsensitive])
            let parser = XMLParser(data: Data(("<body>" + markup + "</body>").utf8))
            parser.shouldResolveExternalEntities = false
            parser.delegate = self
            if !parser.parse() {
                output = markup.replacingOccurrences(of: "<[^>]*>", with: "", options: .regularExpression)
            }
        }

        func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?,
                    attributes: [String: String] = [:]) {
            if suppressed > 0 || ["script", "style"].contains(name.lowercased()) { suppressed += 1; return }
            if name == "a", let href = attributes["href"] { activeLink = (href, "") }
            if name == "img", let alt = attributes["alt"] { output += alt }
        }

        func parser(_ parser: XMLParser, foundCharacters value: String) {
            guard suppressed == 0 else { return }
            output += value
            activeLink?.title += value
        }

        func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
            if suppressed > 0 { suppressed -= 1; return }
            if ["p", "div", "li"].contains(name) { output += "\n" }
            if name == "a", let link = activeLink {
                let title = link.title.trimmingCharacters(in: .whitespacesAndNewlines)
                if !title.isEmpty { links.append((title, link.href)) }
                activeLink = nil
            }
        }
    }
}
