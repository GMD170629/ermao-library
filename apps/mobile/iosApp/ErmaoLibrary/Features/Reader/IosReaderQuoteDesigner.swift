import SwiftUI
import UIKit
import UniformTypeIdentifiers
@preconcurrency import ErmaoShared

private struct QuoteDesign: Equatable {
    var paper: Int? = nil
    var size = 1
    var centered = false
    var source = true
}

struct ReaderPNGDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.png] }
    let data: Data
    init(_ data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws {
        guard let content = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        data = content
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

struct ReaderActivityShare: UIViewControllerRepresentable {
    let image: UIImage
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [image], applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

@MainActor
private enum QuoteArtwork {
    static let cards = ReaderQuoteCards.shared
    static let width = CGFloat(cards.width)
    static let artHeight = CGFloat(cards.artHeight)

    static func load() -> [UIImage] {
        guard let sheet = UIImage(named: "reader-quote-art-v1.jpg")?.cgImage else { return [] }
        return cards.papers.indices.compactMap { index in
            let strip = CGRect(x: 0, y: CGFloat(index) * artHeight, width: width, height: artHeight)
            guard let crop = sheet.cropping(to: strip) else { return nil }
            return UIImage(cgImage: crop)
        }
    }

    static func render(
        _ text: IosReaderQuote, _ design: QuoteDesign, _ art: UIImage?, _ page: IosReaderPagePaper?, _ palette: ReaderPalette
    ) -> UIImage {
        let theme = design.paper.map { cards.papers[$0] }
        let ink = UIColor(theme.map { Color(hex: $0.ink) } ?? page?.ink ?? palette.foreground)
        let accent = UIColor(theme.map { Color(hex: $0.accent) } ?? page?.accent ?? palette.accent)
        let paper = UIColor(theme.map { Color(hex: $0.paper) } ?? page?.background ?? palette.background)
        let inset = CGFloat(cards.inset)
        let bodyWidth = width - 2 * inset
        let fontSize = CGFloat(cards.sizes[design.size].intValue)
        func block(_ string: String, _ size: CGFloat, _ color: UIColor, serif: Bool = true) -> NSAttributedString {
            let style = NSMutableParagraphStyle()
            style.alignment = design.centered ? .center : .natural
            style.lineSpacing = size * 0.42
            let system = UIFont.systemFont(ofSize: size)
            let font = serif ? system.fontDescriptor.withDesign(.serif).map { UIFont(descriptor: $0, size: size) } ?? system : system
            return NSAttributedString(string: string, attributes: [.font: font, .foregroundColor: color, .paragraphStyle: style])
        }
        let body = block(text.quote, fontSize, ink)
        let book = block(text.title, 38, ink)
        let byline = block(text.author, 30, accent, serif: false)
        func measure(_ block: NSAttributedString) -> CGFloat {
            ceil(block.boundingRect(with: CGSize(width: bodyWidth, height: .greatestFiniteMagnitude),
                                    options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil).height)
        }
        let bodyHeight = measure(body)
        let bookHeight = measure(book)
        let bylineHeight = text.author.isEmpty ? 0 : measure(byline) + 12
        let group = 118 + bodyHeight + (design.source ? 112 + bookHeight + bylineHeight : 0)
        let footer: CGFloat = art == nil ? 0 : artHeight
        let height = max(CGFloat(cards.minHeight), group + 176 + footer)
        let artTop = height - footer
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format).image { context in
            let cg = context.cgContext
            paper.setFill()
            cg.fill(CGRect(x: 0, y: 0, width: width, height: height))
            if let art {
                art.draw(in: CGRect(x: 0, y: artTop, width: width, height: artHeight))
                let stops = [paper.cgColor, paper.withAlphaComponent(0).cgColor] as CFArray
                if let fade = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: stops, locations: [0, 1]) {
                    cg.drawLinearGradient(fade, start: CGPoint(x: 0, y: artTop), end: CGPoint(x: 0, y: artTop + 56), options: [])
                }
            } else if let page {
                let scale = width / 360
                let layer = ImageRenderer(content: page.backdrop.frame(width: 360, height: height / scale))
                layer.scale = scale
                layer.uiImage?.draw(in: CGRect(x: 0, y: 0, width: width, height: height))
            }
            var y = (artTop - group) / 2
            let x = design.centered ? width / 2 : inset
            accent.setFill()
            cg.saveGState()
            cg.translateBy(x: design.centered ? x - 44 : x, y: y)
            let curl = UIBezierPath()
            curl.move(to: CGPoint(x: 38, y: 0))
            curl.addQuadCurve(to: CGPoint(x: 0, y: 45), controlPoint: CGPoint(x: 3, y: 13))
            curl.addCurve(to: CGPoint(x: 38, y: 53), controlPoint1: CGPoint(x: -2, y: 76), controlPoint2: CGPoint(x: 38, y: 79))
            curl.addQuadCurve(to: CGPoint(x: 20, y: 37), controlPoint: CGPoint(x: 37, y: 38))
            curl.addQuadCurve(to: CGPoint(x: 42, y: 8), controlPoint: CGPoint(x: 21, y: 20))
            curl.close()
            curl.fill()
            cg.translateBy(x: 46, y: 0)
            curl.fill()
            cg.restoreGState()
            y += 118
            body.draw(in: CGRect(x: inset, y: y, width: bodyWidth, height: bodyHeight))
            if design.source {
                y += bodyHeight + 50
                accent.setFill()
                cg.fill(CGRect(x: design.centered ? x - 36 : x, y: y, width: 72, height: 4))
                y += 62
                book.draw(in: CGRect(x: inset, y: y, width: bodyWidth, height: bookHeight))
                if bylineHeight > 0 {
                    byline.draw(in: CGRect(x: inset, y: y + bookHeight + 12, width: bodyWidth, height: bylineHeight))
                }
            }
        }
    }
}

struct IosReaderQuoteDesigner: View {
    let text: IosReaderQuote
    let palette: ReaderPalette
    var parent: LocalizedStringKey? = nil
    @Environment(\.readerPagePaper) private var page
    @State private var design = QuoteDesign()
    @State private var art: [UIImage] = []
    @State private var preview: UIImage?
    @State private var document: ReaderPNGDocument?
    @State private var exporting = false
    @State private var sharing = false
    @State private var notice: LocalizedStringKey?

    private func render() {
        notice = nil
        if art.isEmpty { art = QuoteArtwork.load() }
        guard design.paper == nil || art.count == QuoteArtwork.cards.papers.count else {
            preview = nil
            notice = "reader.notes.render_error"
            return
        }
        preview = QuoteArtwork.render(text, design, design.paper.map { art[$0] }, page, palette)
    }

    private var backgrounds: some View {
        HStack(spacing: 8) {
            ForEach(0...QuoteArtwork.cards.papers.count, id: \.self) { position in
                let index: Int? = position == 0 ? nil : position - 1
                let selected = index == design.paper
                let key = index.map { QuoteArtwork.cards.papers[$0].id } ?? "current"
                let title = LocalizedStringKey("reader.notes." + key)
                Button { design.paper = index } label: {
                    VStack(spacing: 6) {
                        ZStack {
                            if let index, art.indices.contains(index) {
                                Image(uiImage: art[index]).resizable().scaledToFit()
                            } else {
                                if let page { page.backdrop } else { palette.background }
                                Text(verbatim: "Aa").font(.system(size: 12, design: .serif))
                                    .foregroundStyle(page?.ink ?? palette.foreground)
                            }
                        }
                            .aspectRatio(1080.0 / 504.0, contentMode: .fit)
                            .clipShape(RoundedRectangle(cornerRadius: 7))
                            .overlay(alignment: .bottomTrailing) {
                                if selected {
                                    Image(systemName: "checkmark.circle.fill").symbolRenderingMode(.palette)
                                        .foregroundStyle(.white, .black.opacity(0.7)).padding(3)
                                }
                            }
                            .padding(2)
                            .overlay(RoundedRectangle(cornerRadius: 9).stroke(palette.foreground, lineWidth: selected ? 2 : 0))
                        Text(title).font(.caption).lineLimit(1)
                    }.frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(title))
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
    }

    private var controls: some View {
        VStack(spacing: 12) {
            backgrounds
            HStack(spacing: 10) {
                Picker("reader.notes.size", selection: $design.size) {
                    Text("reader.notes.small").tag(0)
                    Text("reader.notes.medium").tag(1)
                    Text("reader.notes.large").tag(2)
                }.pickerStyle(.segmented)
                Button { design.centered.toggle() } label: {
                    PanelIcon(symbol: design.centered ? "text.aligncenter" : "text.alignleft")
                        .foregroundStyle(design.centered ? palette.accent : palette.foreground)
                        .background(palette.accent.opacity(design.centered ? 0.12 : 0),
                                    in: RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.control)))
                }
                .accessibilityLabel(Text("reader.notes.center"))
                .accessibilityAddTraits(design.centered ? .isSelected : [])
                Toggle("reader.notes.source", isOn: $design.source).font(.footnote).fixedSize()
            }
            if let notice {
                Text(notice).font(.footnote).foregroundStyle(palette.secondary)
            }
            ReaderActionRow(palette: palette) {
                Button("reader.notes.save_image", systemImage: "arrow.down.to.line") {
                    guard let data = preview?.pngData() else { notice = "reader.notes.save_error"; return }
                    document = ReaderPNGDocument(data)
                    exporting = true
                }
                Button("reader.notes.share_quote", systemImage: "square.and.arrow.up") { sharing = true }
            }.disabled(preview == nil)
        }
    }

    private var card: some View {
        GeometryReader { frame in
            ScrollView {
                if let preview {
                    let width = min(frame.size.width - 24, max(184, (frame.size.height - 24) * 0.8))
                    Image(uiImage: preview).resizable().scaledToFit().frame(width: max(width, 0))
                        .accessibilityLabel(Text("reader.notes.preview")).accessibilityValue(Text(text.quote))
                        .shadow(color: .black.opacity(0.13), radius: 5, y: 3)
                        .padding(12).frame(maxWidth: .infinity)
                } else {
                    Button { render() } label: {
                        ReaderPanelToolLabel(title: "reader.notes.retry", symbol: "arrow.clockwise")
                    }.frame(maxWidth: .infinity)
                }
            }.background(palette.foreground.opacity(0.05), in: RoundedRectangle(cornerRadius: 12))
        }
    }

    var body: some View {
        GeometryReader { frame in
            if frame.size.width > frame.size.height && frame.size.width > 600 {
                HStack(spacing: 16) {
                    card
                    ScrollView { controls }.frame(width: min(390, frame.size.width * 0.56))
                }
            } else {
                VStack(spacing: 14) {
                    card
                    ViewThatFits(in: .vertical) {
                        controls.fixedSize(horizontal: false, vertical: true)
                        ScrollView { controls }.frame(maxHeight: frame.size.height * 0.55)
                    }
                }
            }
        }
        .padding().frame(maxWidth: 860, maxHeight: .infinity)
        .readerActionSheet("reader.notes.image", parent: parent, palette: palette)
        .onChange(of: design, initial: true) { _, _ in render() }
        .onChange(of: page) { _, _ in if design.paper == nil { render() } }
        .fileExporter(isPresented: $exporting, document: document, contentType: .png, defaultFilename: design.source ? text.title : String(localized: "reader.notes.image")) { result in
            document = nil
            switch result {
            case .success: notice = "reader.notes.saved"
            case .failure: notice = "reader.notes.save_error"
            }
        }
        .sheet(isPresented: $sharing) {
            if let preview { ReaderActivityShare(image: preview) }
        }
    }
}
