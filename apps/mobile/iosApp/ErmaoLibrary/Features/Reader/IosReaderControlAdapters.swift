import Foundation
import UIKit
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared

@MainActor
func makeIosReflowableNavigator(publication: Publication, preferences: EPUBPreferences, location: Locator?, fonts: [String: URL] = [:]) throws -> EPUBNavigatorViewController {
    let reflowable = publication.metadata.layout != .fixed
    var configuration = EPUBNavigatorViewController.Configuration(
        preferences: preferences, editingActions: reflowable ? EPUBNavigatorViewController.ermaoSelectionActions : [],
        preloadPreviousPositionCount: 1, preloadNextPositionCount: 1,
        fontFamilyDeclarations: try iosReaderFontDeclarations(local: fonts),
        // Readium CSS normally ignores the user column count below its tablet breakpoint.
        // Keep pagination in Readium and let the submitted preference set the column count.
        readiumCSSRSProperties: CSSRSProperties(overrides: [
            "--RS__colCount": "var(--USER__colCount, 1)",
            "--RS__colWidth": "50vw",
        ])
    )
    if reflowable { configuration.decorationTemplates = EPUBNavigatorViewController.ermaoTemplates() }
    return try EPUBNavigatorViewController(publication: publication, initialLocation: location, config: configuration)
}

extension IosReflowableReaderSession: IosReaderControlSession {
    var controlMorphology: ErmaoShared.ReaderMorphology { .reflowable }
    var controlReady: Bool { navigator != nil && (phase == .reading || phase == .background) }
    var controlNavigationReady: Bool { controlReady && navigator?.currentLocation != nil }
    var controlContents: [IosReaderTocEntry] { tableOfContents }
    var currentNavigationEntryID: String? {
        guard let location = navigator?.currentLocation else { return nil }
        return currentChapter(for: location)?.id
    }
    var controlAdjacentChapters: IosReaderAdjacentChapters {
        chapterIndex.adjacent(to: currentNavigationEntryID)
    }
    var controlPosition: String {
        navigator?.currentLocation?.locations.position.map { $0.formatted() }
            ?? progress.formatted(.percent.precision(.fractionLength(0)))
    }

    var nativeUnavailableControls: Set<ErmaoShared.ReaderControl> {
        guard let navigator else { return [] }
        var native = preferences.readium(
            for: navigator.traitCollection.userInterfaceStyle,
            appliesTextDirectionPreferences: supportsTextDirectionPreferences
        )
        // Null is the publisher-default value, not a reason to prevent choosing an alignment.
        if native.textAlign == nil { native.textAlign = .start }
        let editor = navigator.editor(of: native)
        let effective: [ErmaoShared.ReaderControl: Bool] = [
            .fontsize: editor.fontSize.isEffective, .fontfamily: editor.fontFamily.isEffective,
            .fontweight: editor.fontWeight.isEffective, .lineheight: editor.lineHeight.isEffective,
            .letterspacing: editor.letterSpacing.isEffective, .pagemargins: editor.pageMargins.isEffective,
            .paragraphindent: editor.paragraphIndent.isEffective, .paragraphspacing: editor.paragraphSpacing.isEffective,
            .textalignment: editor.textAlign.isEffective, .readingmode: editor.scroll.isEffective,
            .readingprogression: supportsTextDirectionPreferences && editor.readingProgression.isEffective,
            .writingmode: supportsTextDirectionPreferences && editor.verticalText.isEffective,
            .spread: editor.columnCount.isEffective, .publisherstyles: editor.publisherStyles.isEffective,
        ]
        return Set(effective.filter { !$0.value }.map(\.key))
    }

    func seekControlProgress(_ progress: Double) async -> Bool {
        await goToProgression(progress)
    }
}

extension IosComicReaderSession: IosReaderControlSession {
    var controlMorphology: ErmaoShared.ReaderMorphology { .comic }
    var controlCapabilities: ErmaoShared.ReaderCapabilities {
        let comic = ErmaoShared.ReaderComicCapabilities(
            supportsFlow: true,
            supportsSpread: true,
            supportsDirection: true,
            supportsCoverSingle: true,
            supportsPageGap: true,
            supportsZoom: true,
            supportsFit: true,
            supportsQuality: supportsComicQuality,
            supportsAnimation: true,
            supportsPageWidth: true
        )
        return ErmaoShared.PublicKt.readerPlatformCapabilities(
            morphology: .comic,
            volumeKeys: false,
            pdfZoom: false,
            pdfFit: false,
            comic: comic,
            swipeToggle: preferences.comicFlow == .paginated
        )
    }
    var controlReady: Bool { navigator != nil && (phase == .reading || phase == .background) }
    var currentNavigationEntryID: String? { pageIndex >= 0 && pageIndex < pages.count ? String(pageIndex) : nil }
    var controlPosition: String { pageLabel }
    var controlContents: [IosReaderTocEntry] {
        pages.map { page in
            IosReaderTocEntry(id: String(page.pageIndex), title: page.title ?? String(format: String(localized: "reader.comic.page.format"), locale: .current, page.pageIndex + 1), href: nil, depth: 0)
        }
    }
    func applyControlPreferences(_ updated: IosReaderPreferences) async -> Bool { await applyPreferences(updated) }
    var canSeekControlProgress: Bool {
        controlReady && (pageCount > 1 || (guide == nil && navigator?.canSeekInImage == true))
    }
    func seekControlProgress(_ progress: Double) async -> Bool {
        if pageCount == 1 { return guide == nil && navigator?.seekInImage(progress) == true }
        return await goToPage(Int((progress * Double(max(0, pageCount - 1))).rounded()))
    }
    func goToTOCEntry(_ entry: IosReaderTocEntry) async -> Bool {
        guard let index = Int(entry.id) else { return false }
        return await goToPage(index)
    }
}

extension IosPdfReaderSession: IosReaderControlSession {
    var controlMorphology: ErmaoShared.ReaderMorphology { .pdf }
    var controlReady: Bool { navigator != nil && (phase == .reading || phase == .background) }
    var currentNavigationEntryID: String? {
        tableOfContents.last { ($0.pdfPageIndex ?? Int.max) <= pageIndex }?.id
    }
    var controlPosition: String { pageLabel }
    var controlContents: [IosReaderTocEntry] { tableOfContents }
    func applyControlPreferences(_ updated: IosReaderPreferences) async -> Bool { await applyPreferences(updated) }
    var canSeekControlProgress: Bool { controlReady && canonicalPageCount > 1 }
    func seekControlProgress(_ progress: Double) async -> Bool {
        let page = ErmaoShared.PublicKt.pdfPageAtProgress(progress: progress, pageCount: Int32(canonicalPageCount))
        return await goToPage(Int(page), rememberOrigin: true)
    }
    func zoomControl(_ direction: Int) {
        if direction < 0 { zoomOut() } else if direction > 0 { zoomIn() }
    }
}

func iosReaderFontDeclarations(local: [String: URL] = [:]) throws -> [AnyHTMLFontFamilyDeclaration] {
        guard let resourcesURL = Bundle.main.resourceURL,
              let resources = FileURL(url: resourcesURL)
        else { throw IosReaderFailure(code: .resourceMissing) }
        let sans = resources.appendingPath("reader/sans.woff2", isDirectory: false)
        let songti = resources.appendingPath("reader/songti.woff2", isDirectory: false)
        let kaiti = resources.appendingPath("reader/kaiti.woff2", isDirectory: false)
        for path in ["reader/sans.woff2", "reader/songti.woff2", "reader/kaiti.woff2"] {
            guard FileManager.default.fileExists(atPath: resourcesURL.appendingPathComponent(path).path) else {
                throw IosReaderFailure(code: .resourceMissing)
            }
        }
        let imported = local.compactMap { (id, url) -> AnyHTMLFontFamilyDeclaration? in
            guard let file = FileURL(url: url) else { return nil }
            return CSSFontFamilyDeclaration(
                fontFamily: FontFamily(rawValue: "Shuku File \(id)"),
                fontFaces: [CSSFontFace(file: file, style: .normal, weight: .standard(.normal))]
            ).eraseToAnyHTMLFontFamilyDeclaration()
        }
        return imported + [
            CSSFontFamilyDeclaration(
                fontFamily: FontFamily(rawValue: "Shuku Sans"),
                fontFaces: [CSSFontFace(file: sans, style: .normal, weight: .variable(100 ... 900))]
            ).eraseToAnyHTMLFontFamilyDeclaration(),
            CSSFontFamilyDeclaration(
                fontFamily: FontFamily(rawValue: "Shuku Songti"),
                fontFaces: [CSSFontFace(file: songti, style: .normal, weight: .variable(100 ... 900))]
            ).eraseToAnyHTMLFontFamilyDeclaration(),
            CSSFontFamilyDeclaration(
                fontFamily: FontFamily(rawValue: "Shuku Kaiti"),
                fontFaces: [CSSFontFace(file: kaiti, style: .normal, weight: .standard(.normal))]
            ).eraseToAnyHTMLFontFamilyDeclaration(),
        ]
    }
