import Foundation
import CoreFoundation
import SwiftSoup
@preconcurrency import ErmaoShared

enum IosPublicationSecurityError: Error, Sendable {
    case invalidEncoding
    case invalidMarkup
    case rejected(ruleId: String, errorCode: String)
}

/// Renderer-only actions for native reflowable readers.
///
/// Markup, declaration, URI, and CSS decisions belong to the generated KMP safety
/// policy. This type only adapts the sanitized result to Readium/WebKit and keeps
/// the parser projection in sync with the sanitized in-memory document.
enum IosPublicationSecurityPolicy {
    private static let contentSecurityPolicy =
        "default-src 'none'; base-uri 'none'; connect-src 'none'; form-action 'none'; " +
        "frame-src 'none'; child-src 'none'; object-src 'none'; script-src 'none'; " +
        "style-src 'self' readium://assets blob: 'unsafe-inline'; img-src 'self' blob: data:; " +
        "font-src 'self' readium://assets blob: data:; media-src 'self' blob: data:"
    private static let securityMeta = #"<meta http-equiv="Content-Security-Policy" content="\#(contentSecurityPolicy)"/>"#

    private static var rendererStyle: String {
        let selectors = ErmaoShared.PublicKt.readerSafetySanitizedElementSelectors()
            .joined(separator: ",")
        let style = selectors.isEmpty ? "" : "<style>\(selectors){display:none!important;}</style>"
        return style + readerThemeStyle
    }

    private static var readerThemeStyle: String {
        """
        <style data-shuku-reader-theme-adapter="v1">
        :root[style*="--USER__backgroundColor"] { background-image: none !important; }
        :root[style*="--USER__backgroundColor"] body,
        :root[style*="--USER__backgroundColor"] body *,
        :root[style*="--USER__backgroundColor"] body *::before,
        :root[style*="--USER__backgroundColor"] body *::after {
          background-color: transparent !important;
          background-image: none !important;
        }
        :root body pre {
          box-sizing: border-box;
          max-inline-size: 100%;
          white-space: pre-wrap !important;
          overflow-wrap: anywhere !important;
        }
        :root.readium-sepia-on {
          --RS__linkColor: \(GeneratedDesignTokens.Reader.Warm.link) !important;
          --RS__visitedColor: \(GeneratedDesignTokens.Reader.Warm.link) !important;
        }
        :root.readium-night-on {
          --RS__linkColor: \(GeneratedDesignTokens.Reader.Night.link) !important;
          --RS__visitedColor: \(GeneratedDesignTokens.Reader.Night.link) !important;
        }
        :root[style*="\(GeneratedDesignTokens.Reader.Day.canvas)" i] {
          --RS__linkColor: \(GeneratedDesignTokens.Reader.Day.link) !important;
          --RS__visitedColor: \(GeneratedDesignTokens.Reader.Day.link) !important;
        }
        :root[style*="\(GeneratedDesignTokens.Reader.Green.canvas)" i] {
          --RS__linkColor: \(GeneratedDesignTokens.Reader.Green.link) !important;
          --RS__visitedColor: \(GeneratedDesignTokens.Reader.Green.link) !important;
        }
        </style>
        """
    }

    /// Only for XHTML emitted by the owned TXT/FB2 templates, never original chapters.
    static func generatedChapter(_ markup: String) throws -> Data {
        try decorate(data: Data(markup.utf8))
    }

    static func decorate(data: Data) throws -> Data {
        guard !data.isEmpty else {
            throw IosPublicationSecurityError.invalidMarkup
        }
        let markup = try decode(data)
        let facade = ErmaoShared.ReaderSafetyFacade()
        let sanitized = try sanitizedMarkup(facade: facade, source: markup, sourceByteCount: Int64(data.count))
        return try decorateSanitized(facade: facade, sanitized: sanitized)
    }

    private static func decorateSanitized(
        facade: ErmaoShared.ReaderSafetyFacade,
        sanitized: ErmaoShared.ReaderSanitizedMarkup
    ) throws -> Data {
        // WebKit receives XHTML without its original DTD. Use the same numeric
        // character references as the locator parser, including authored &nbsp;.
        guard let decorated = facade.decorateSanitizedHead(
            markup: sanitized.parserMarkup, securityMeta: securityMeta, rendererStyle: rendererStyle
        ) else {
            throw IosPublicationSecurityError.invalidMarkup
        }
        return Data(normalizeXmlDeclaration(decorated).utf8)
    }

    /// Prepares a Readium resource before the EPUB parser sees it. Media type is only a
    /// capability hint; the content root is detected by the shared KMP lexical pass.
    static func prepareResource(data: Data, mediaType: String?) throws -> Data {
        guard !data.isEmpty else {
            if isTextualMediaType(mediaType) { throw IosPublicationSecurityError.invalidMarkup }
            return data
        }
        guard let markup = decodeOptional(data) else {
            if isTextualMediaType(mediaType) {
                throw IosPublicationSecurityError.invalidEncoding
            }
            return data
        }
        let leading = markup.trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "\u{FEFF}")))
        guard leading.hasPrefix("<") || isTextualMediaType(mediaType) else { return data }

        let facade = ErmaoShared.ReaderSafetyFacade()
        let root = facade.rootElementName(markup: markup)
        let normalizedMediaType = baseMediaType(mediaType)
        switch true {
        case normalizedMediaType == "text/css":
            return try sanitizedCss(facade: facade, source: markup, sourceByteCount: Int64(data.count))
        case root == "html" || normalizedMediaType == "application/xhtml+xml" || normalizedMediaType == "text/html":
            var parserFailure: Error?
            let result = facade.sanitizeEpubContent(markup: markup, sourceByteCount: Int64(data.count)) { source in
                do {
                    // Force HTML recovery even when the EPUB includes an XML declaration.
                    let document = try SwiftSoup.parseHTML(source)
                    _ = document.outputSettings().syntax(syntax: .xml).escapeMode(.xhtml).prettyPrint(pretty: false)
                    guard let html = try document.getElementsByTag("html").first() else { return nil }
                    try html.attr("xmlns", "http://www.w3.org/1999/xhtml")
                    return try html.outerHtml()
                } catch {
                    parserFailure = error
                    return nil
                }
            }
            if let parserFailure { throw parserFailure }
            return try decorateSanitized(facade: facade, sanitized: acceptedMarkup(result))
        case root == "svg" || normalizedMediaType == "image/svg+xml":
            let sanitized = try sanitizedMarkup(
                facade: facade,
                source: markup,
                sourceByteCount: Int64(data.count)
            )
            guard let encoded = sanitized.markup.data(using: .utf8) else {
                throw IosPublicationSecurityError.invalidEncoding
            }
            return encoded
        default:
            let prepared = try preparedXml(facade: facade, source: markup, sourceByteCount: Int64(data.count))
            return Data(prepared.parserMarkup.utf8)
        }
    }

    static func locatorBodyProjection(data: Data) throws -> [[String: String]] {
        let markup = try decode(data)
        let sanitized = try sanitizedMarkup(
            facade: ErmaoShared.ReaderSafetyFacade(), source: markup, sourceByteCount: Int64(data.count)
        )
        return try parse(sanitized.parserMarkup).map { element in
            var value = ["path": element.path, "localName": element.localName]
            if let id = element.id { value["id"] = id }
            if let text = element.text { value["text"] = text }
            return value
        }
    }

    private static func sanitizedMarkup(
        facade: ErmaoShared.ReaderSafetyFacade,
        source: String,
        sourceByteCount: Int64
    ) throws -> ErmaoShared.ReaderSanitizedMarkup {
        try acceptedMarkup(facade.sanitizeMarkup(markup: source, sourceByteCount: sourceByteCount))
    }

    private static func acceptedMarkup(
        _ result: ErmaoShared.ReaderSafetyMarkupResult
    ) throws -> ErmaoShared.ReaderSanitizedMarkup {
        if let accepted = result as? ErmaoShared.ReaderSafetyMarkupResultAccepted {
            return accepted.value
        }
        if let rejected = result as? ErmaoShared.ReaderSafetyMarkupResultRejected {
            throw IosPublicationSecurityError.rejected(
                ruleId: rejected.failure.ruleId,
                errorCode: rejected.failure.errorCode
            )
        }
        throw IosPublicationSecurityError.invalidMarkup
    }

    private static func sanitizedCss(
        facade: ErmaoShared.ReaderSafetyFacade,
        source: String,
        sourceByteCount: Int64
    ) throws -> Data {
        let result = facade.sanitizeCss(css: source, sourceByteCount: sourceByteCount)
        if let accepted = result as? ErmaoShared.ReaderSafetyMarkupResultAccepted {
            return Data(accepted.value.markup.utf8)
        }
        if let rejected = result as? ErmaoShared.ReaderSafetyMarkupResultRejected {
            throw IosPublicationSecurityError.rejected(
                ruleId: rejected.failure.ruleId,
                errorCode: rejected.failure.errorCode
            )
        }
        throw IosPublicationSecurityError.invalidMarkup
    }

    private static func preparedXml(
        facade: ErmaoShared.ReaderSafetyFacade,
        source: String,
        sourceByteCount: Int64
    ) throws -> ErmaoShared.ReaderSanitizedMarkup {
        let result = facade.prepareXmlControlDocument(markup: source, sourceByteCount: sourceByteCount)
        if let accepted = result as? ErmaoShared.ReaderSafetyMarkupResultAccepted {
            return accepted.value
        }
        if let rejected = result as? ErmaoShared.ReaderSafetyMarkupResultRejected {
            throw IosPublicationSecurityError.rejected(
                ruleId: rejected.failure.ruleId,
                errorCode: rejected.failure.errorCode
            )
        }
        throw IosPublicationSecurityError.invalidMarkup
    }

    private static func isTextualMediaType(_ mediaType: String?) -> Bool {
        switch baseMediaType(mediaType) {
        case "text/css", "text/html", "application/xhtml+xml", "application/xml", "text/xml", "image/svg+xml":
            true
        default:
            false
        }
    }

    private static func baseMediaType(_ mediaType: String?) -> String? {
        mediaType?
            .split(separator: ";", maxSplits: 1, omittingEmptySubsequences: true)
            .first?
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
    }

    private static func decodeOptional(_ data: Data) -> String? {
        if data.starts(with: [0xEF, 0xBB, 0xBF]) {
            return String(data: data.dropFirst(3), encoding: .utf8)
        }
        if data.starts(with: [0xFF, 0xFE]) {
            return String(data: data.dropFirst(2), encoding: .utf16LittleEndian)
        }
        if data.starts(with: [0xFE, 0xFF]) {
            return String(data: data.dropFirst(2), encoding: .utf16BigEndian)
        }
        if let utf8 = String(data: data, encoding: .utf8) {
            return utf8
        }
        let prefix = String(decoding: data.prefix(512), as: UTF8.self)
        guard prefix.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("<") else { return nil }
        guard let encoding = declaredEncoding(in: prefix) else { return nil }
        return String(data: data, encoding: encoding)
    }

    static func decode(_ data: Data) throws -> String {
        let decoded: String?
        if data.starts(with: [0xEF, 0xBB, 0xBF]) {
            decoded = String(data: data.dropFirst(3), encoding: .utf8)
        } else if data.starts(with: [0xFF, 0xFE]) {
            decoded = String(data: data.dropFirst(2), encoding: .utf16LittleEndian)
        } else if data.starts(with: [0xFE, 0xFF]) {
            decoded = String(data: data.dropFirst(2), encoding: .utf16BigEndian)
        } else {
            let signature = Array(data.prefix(4))
            if signature.count == 4 && signature[0] == 0x3C && signature[1] == 0 && signature[3] == 0 {
                decoded = String(data: data, encoding: .utf16LittleEndian)
            } else if signature.count == 4 && signature[0] == 0 && signature[1] == 0x3C && signature[2] == 0 {
                decoded = String(data: data, encoding: .utf16BigEndian)
            } else {
                let prefix = String(decoding: data.prefix(512), as: UTF8.self)
                guard let encoding = declaredEncoding(in: prefix) else {
                    throw IosPublicationSecurityError.invalidEncoding
                }
                decoded = String(data: data, encoding: encoding)
            }
        }
        guard let decoded else {
            throw IosPublicationSecurityError.invalidEncoding
        }
        return decoded
    }

    private static func declaredEncoding(in prefix: String) -> String.Encoding? {
        let declaration = prefix.range(
            of: #"(?i)<\?xml\b[^?]*\?>"#,
            options: .regularExpression
        ).map { String(prefix[$0]) }
        let name = declaration?.range(
            of: #"(?i)encoding\s*=\s*[\"']([^\"']+)[\"']"#,
            options: .regularExpression
        ).map { String(declaration![$0]) }
        let normalized = name?
            .replacingOccurrences(of: #"(?i).*encoding\s*=\s*[\"']"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"[\"'].*$"#, with: "", options: .regularExpression)
            .lowercased()
            .replacingOccurrences(of: "_", with: "-")
        guard let normalized else { return .utf8 }
        let encoding = CFStringConvertIANACharSetNameToEncoding(normalized as CFString)
        guard encoding != kCFStringEncodingInvalidId else { return nil }
        return String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(encoding))
    }

    private static func parse(_ parserMarkup: String) throws -> [LocatorElementProjection] {
        let delegate = StrictXhtmlDelegate()
        let parser = XMLParser(data: Data(parserMarkup.utf8))
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.delegate = delegate
        guard parser.parse(), delegate.isValid else {
            throw IosPublicationSecurityError.invalidMarkup
        }
        return delegate.bodyProjection
    }

    static func normalizeXmlDeclaration(_ markup: String) -> String {
        guard let declaration = markup.range(
            of: #"(?i)<\?xml\b[^?]*\?>"#,
            options: .regularExpression
        ) else {
            return markup
        }
        let replacement = String(markup[declaration]).replacingOccurrences(
            of: #"(?i)encoding\s*=\s*[\"'][^\"']+[\"']"#,
            with: "encoding=\"utf-8\"",
            options: .regularExpression
        )
        var result = markup
        result.replaceSubrange(declaration, with: replacement)
        return result
    }

}

private struct LocatorElementProjection: Equatable {
    let path: String
    let localName: String
    let id: String?
    let text: String?
}

private final class ProjectionNode {
    let localName: String
    let id: String?
    var locatorText = ""
    var children: [ProjectionNode] = []

    init(localName: String, id: String?) {
        self.localName = localName
        self.id = id
    }
}

private final class StrictXhtmlDelegate: NSObject, XMLParserDelegate {
    private var depth = 0
    private var rootName: String?
    private var headCount = 0
    private var bodyCount = 0
    private var body: ProjectionNode?
    private var stack: [ProjectionNode] = []

    var isValid: Bool { rootName == "html" && headCount == 1 && bodyCount == 1 }
    var bodyProjection: [LocatorElementProjection] {
        guard let body else { return [] }
        return project(body, path: "/body[1]")
    }

    func parser(
        _: XMLParser,
        didStartElement elementName: String,
        namespaceURI _: String?,
        qualifiedName qName: String?,
        attributes: [String: String] = [:]
    ) {
        depth += 1
        let name = (qName ?? elementName).split(separator: ":").last.map(String.init)?.lowercased()
        if depth == 1 { rootName = name }
        if depth == 2, name == "head" { headCount += 1 }
        if depth == 2, name == "body" { bodyCount += 1 }
        guard let name else { return }
        let node = ProjectionNode(localName: name, id: attributes["id"])
        stack.last?.children.append(node)
        stack.append(node)
        if depth == 2, name == "body" { body = node }
    }

    func parser(
        _: XMLParser,
        didEndElement _: String,
        namespaceURI _: String?,
        qualifiedName _: String?
    ) {
        _ = stack.popLast()
        depth -= 1
    }

    func parser(_: XMLParser, foundCharacters string: String) {
        for node in stack where Self.locatorBlocks.contains(node.localName) {
            node.locatorText += string
        }
    }

    func parser(
        _: XMLParser,
        resolveExternalEntityName _: String,
        systemID _: String?
    ) -> Data? {
        Data()
    }

    private func project(_ node: ProjectionNode, path: String) -> [LocatorElementProjection] {
        var records = [LocatorElementProjection(
            path: path,
            localName: node.localName,
            id: node.id,
            text: Self.locatorBlocks.contains(node.localName) ? Self.normalize(node.locatorText) : nil
        )]
        var siblingCounts: [String: Int] = [:]
        for child in node.children {
            let ordinal = siblingCounts[child.localName, default: 0] + 1
            siblingCounts[child.localName] = ordinal
            records += project(child, path: "\(path)/\(child.localName)[\(ordinal)]")
        }
        return records
    }

    private static func normalize(_ value: String) -> String {
        let canonical = value
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .precomposedStringWithCanonicalMapping
        return canonical
            .replacingOccurrences(of: #"[\s\p{Z}]+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static let locatorBlocks: Set<String> = [
        "h1", "h2", "h3", "h4", "h5", "h6", "p", "li", "pre", "blockquote",
        "figcaption", "td", "th",
    ]
}

struct IosPublicationSecurityAdapter: Sendable {
    func decorate(data: Data, mediaType: String) throws -> Data {
        let baseMediaType = mediaType
            .split(separator: ";", maxSplits: 1, omittingEmptySubsequences: true)
            .first?
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        if baseMediaType == "text/css" { return data }
        guard let markup = String(data: data, encoding: .utf8) else {
            throw IosPublicationSecurityError.invalidEncoding
        }
        let prepared = try MobiMarkupEnvelope().prepare(markup: markup)
        return try IosPublicationSecurityPolicy.decorate(data: Data(prepared.utf8))
    }

    func decorateMarkup(_ source: String) throws -> String {
        String(decoding: try IosPublicationSecurityPolicy.decorate(data: Data(source.utf8)), as: UTF8.self)
    }
}
