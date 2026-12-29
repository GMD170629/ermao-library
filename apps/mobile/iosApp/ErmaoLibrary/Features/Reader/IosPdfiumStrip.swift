import UIKit
@preconcurrency import ErmaoShared

extension IosReaderFailure {
    /// Thumbnail and adjacent page reads share the document's authorization and safety checks.
    static func pdfSafetyFailure(_ error: Error, current: Bool) -> IosReaderFailure? {
        guard current, !Task.isCancelled, let failure = error as? IosReaderFailure,
              !failure.safeContext.isEmpty else { return nil }
        return failure
    }
}

struct IosPdfRenderedPage {
    let points: CGSize
    let detected: ReaderPdfBox?
    let layout: IosPdfPageLayout
    let image: UIImage
}

extension IosPdfiumDocument {
    /// One path through the authorized page loader for single pages, visible tiles and thumbnails.
    @MainActor
    func readPage(
        _ page: Int, viewport: CGSize, preferences: ReaderPdfPreferences,
        scale: CGFloat, stripActive: Bool? = nil, thumbnail: Bool = false
    ) async throws -> IosPdfRenderedPage {
        let points = try await pageSize(page)
        try Task.checkCancellation()
        let detected = preferences.cropMargins == ReaderPdfCropMargins.auto_
            ? try await cropBox(pageIndex: page, points: points) : nil
        guard let layout = IosPdfPageLayout(points: points, viewport: viewport,
                                           preferences: preferences, detected: detected) else {
            throw IosReaderFailure(code: .pdfRenderFailed)
        }
        let factor = thumbnail
            ? CGFloat(ReaderNavigationPolicy.shared.PDF_THUMBNAIL_LONG_EDGE) / max(points.width, points.height)
            : layout.scale * scale
        let pixels = try Self.rasterSize(points: points, scale: factor, stripActive: stripActive)
        var raw = try await render(pageIndex: page, pixels: pixels, preferences: preferences)
        try Task.checkCancellation()
        if thumbnail, layout.crop != CGRect(x: 0, y: 0, width: 1, height: 1) {
            let start = ReaderPdfPoint(x: layout.crop.minX, y: layout.crop.minY).rotate(degrees: -layout.rotation)
            let end = ReaderPdfPoint(x: layout.crop.maxX, y: layout.crop.maxY).rotate(degrees: -layout.rotation)
            let region = CGRect(x: min(start.x, end.x) * pixels.width, y: min(start.y, end.y) * pixels.height,
                                width: abs(start.x - end.x) * pixels.width, height: abs(start.y - end.y) * pixels.height)
            if let cropped = raw.cropping(to: region.integral) { raw = cropped }
        }
        let image = UIImage(cgImage: raw, scale: 1, orientation: layout.orientation)
        return IosPdfRenderedPage(points: points, detected: detected, layout: layout, image: image)
    }
}

/// Physical page geometry belongs to the shared strip. UIKit owns only the currently
/// visible views and the pixels retained within the shared raster budget.
@MainActor
final class IosPdfiumStrip {
    private final class Tile: UIView {
        let image = IosPdfMarkedImageView()
        var rendered: IosPdfRenderedPage?
        var active = false
        var zoom: CGFloat = 0
        var failed = false
        let retry = UIButton(type: .system)
        let spinner = UIActivityIndicatorView(style: .medium)

        init(page: Int, count: Int, onRetry: @escaping @MainActor () -> Void) {
            super.init(frame: .zero)
            clipsToBounds = true
            image.isAccessibilityElement = true
            image.accessibilityIdentifier = "reader.pdf.page.\(page)"
            image.accessibilityLabel = String(format: String(localized: "reader.pdf.page.description"),
                                              locale: .current, page + 1, count)
            addSubview(image)
            addSubview(spinner)
            addSubview(retry)
            spinner.startAnimating()
            retry.isHidden = true
            retry.setTitle(String(format: String(localized: "reader.pdf.retryPage"), locale: .current, page + 1), for: .normal)
            retry.addAction(UIAction { _ in onRetry() }, for: .touchUpInside)
            retry.accessibilityIdentifier = "reader.pdf.retry.\(page)"
        }

        @available(*, unavailable)
        required init?(coder: NSCoder) { fatalError("init(coder:) is unavailable") }

        override func layoutSubviews() {
            super.layoutSubviews()
            spinner.center = CGPoint(x: bounds.midX, y: bounds.midY)
            retry.frame = CGRect(x: 0, y: bounds.midY - 22, width: bounds.width, height: 44)
        }

        /// A formerly central page must not retain a second high-resolution allocation.
        func demote(scale: CGFloat) {
            guard active, let rendered else { return }
            active = false
            guard let raw = rendered.image.cgImage,
                  let target = try? IosPdfiumDocument.rasterSize(
                    points: rendered.points, scale: rendered.layout.scale * scale, stripActive: false
                  ), CGFloat(raw.width) > target.width || CGFloat(raw.height) > target.height else { return }
            self.rendered = nil
            image.image = nil
            image.drawMarks([], layout: rendered.layout)
            spinner.startAnimating()
        }

        func present(_ page: IosPdfRenderedPage, active: Bool, zoom: CGFloat) {
            rendered = page
            self.active = active
            self.zoom = zoom
            image.image = page.image
            image.frame = page.layout.imageFrame
            spinner.stopAnimating()
            retry.isHidden = true
            failed = false
        }
    }

    private let document: IosPdfiumDocument
    private let canvas: UIView
    private let scroll: UIScrollView
    private var preferences: ReaderPdfPreferences
    private let geometry: ReaderPdfStrip
    private let viewport: CGSize
    private var tiles: [Int: Tile] = [:]
    private var pinnedPage: Int?
    private var loading: Int?
    private var loadingActive = false
    private var loadingZoom: CGFloat = 0
    private var worker: Task<Void, Never>?
    private(set) var isUpdating = false
    private var activePage: Int
    var centeredPage: Int { pinnedPage ?? Int(geometry.anchor(scrollTop: top, viewportHeight: height).pageIndex) }
    private var closed = false
    var onActive: ((Int, IosPdfRenderedPage) -> Void)?
    var onFailure: ((IosReaderFailure) -> Void)?
    var size: CGSize { CGSize(width: viewport.width, height: geometry.totalHeight) }
    private var top: Double { scroll.contentOffset.y / scroll.zoomScale }
    private var height: Double { viewport.height / scroll.zoomScale }

    init(document: IosPdfiumDocument, canvas: UIView, scroll: UIScrollView,
         page: Int, initial: IosPdfRenderedPage, preferences: ReaderPdfPreferences, zoom: CGFloat, redraw: Bool) {
        self.document = document
        self.canvas = canvas
        self.scroll = scroll
        self.preferences = preferences
        viewport = initial.layout.viewport
        activePage = page
        pinnedPage = page
        geometry = ReaderPdfStrip(pageCount: Int32(document.pageCount), estimatedHeight: initial.layout.size.height,
                                  gap: Double(ReaderNavigationPolicy.shared.PDF_PAGE_GAP), viewportHeight: viewport.height / zoom)
        let tile = tile(at: page)
        tile.present(initial, active: true, zoom: redraw ? 0 : zoom)
        positionTiles()
    }

    func cancelPending() {
        worker?.cancel()
        worker = nil
        loading = nil
    }

    func recolor(_ value: ReaderPdfPreferences) {
        cancelPending()
        preferences = value
        // Keep the measured heights and scroll anchor while replacing the visible rasters.
        for tile in tiles.values { tile.zoom = 0 }
        refresh()
    }

    func close() {
        closed = true
        cancelPending()
        tiles.values.forEach { $0.removeFromSuperview() }
        tiles.removeAll()
    }

    func origin(page: Int, layout: IosPdfPageLayout) -> CGPoint {
        CGPoint(x: (viewport.width - layout.size.width) / 2, y: geometry.top(pageIndex: Int32(page)))
    }

    func turn(forward: Bool) {
        pinnedPage = nil
        let offset = geometry.turn(scrollTop: top, viewportHeight: height, forward: forward)
        scroll.contentOffset.y = offset * scroll.zoomScale
        refresh()
    }

    func beginScroll() { pinnedPage = nil }

    var currentFailed: Bool { tiles[centeredPage]?.failed == true }
    var ready: Bool { tiles[centeredPage]?.rendered != nil }

    func scrollAutomatically(distance: CGFloat) -> Bool {
        pinnedPage = nil
        let before = top
        let target = geometry.clamp(scrollTop: before + distance / scroll.zoomScale, viewportHeight: height)
        guard target > before else { return false }
        scroll.contentOffset.y = target * scroll.zoomScale
        refresh()
        return true
    }

    var marks: [Int: [IosPdfMark]] = [:] {
        didSet {
            for (index, tile) in tiles {
                if let layout = tile.rendered?.layout { tile.image.drawMarks(marks[index] ?? [], layout: layout) }
            }
        }
    }

    func hit(_ point: CGPoint, pinned: Int?) -> (Int, CGPoint)? {
        let index = pinned ?? Int(geometry.pageAt(offset: point.y))
        guard let tile = tiles[index], let layout = tile.rendered?.layout,
              pinned != nil || tile.frame.contains(point) else { return nil }
        return (index, layout.source(at: tile.convert(point, from: canvas), offset: .zero, zoom: 1))
    }

    private func tile(at index: Int) -> Tile {
        if let tile = tiles[index] { return tile }
        let tile = Tile(page: index, count: document.pageCount) { [weak self] in
            guard let self, let tile = self.tiles[index] else { return }
            tile.failed = false
            tile.retry.isHidden = true
            tile.spinner.startAnimating()
            self.refresh()
        }
        canvas.addSubview(tile)
        tiles[index] = tile
        return tile
    }

    private func positionTiles() {
        for (index, tile) in tiles {
            let w = tile.rendered?.layout.size.width ?? viewport.width
            let frame = CGRect(x: (viewport.width - w) / 2, y: geometry.top(pageIndex: Int32(index)),
                               width: w, height: geometry.height(pageIndex: Int32(index)))
            if tile.frame != frame { tile.frame = frame }
        }
    }

    /// Re-measure just this page. The same point on the center page stays under the
    /// center line when an estimated height above or below it becomes known.
    private func measure(_ index: Int, height newHeight: CGFloat) {
        let key = Int32(index)
        guard geometry.height(pageIndex: key) != newHeight else { return }
        let anchor = geometry.anchor(scrollTop: top, viewportHeight: height)
        let pinned = pinnedPage.map { top - geometry.top(pageIndex: Int32($0)) }
        geometry.setHeight(pageIndex: key, height: newHeight)
        let updated: Double
        if let pinnedPage, let pinned {
            updated = geometry.clamp(scrollTop: geometry.top(pageIndex: Int32(pinnedPage)) + pinned, viewportHeight: height)
        } else {
            updated = geometry.scrollTop(pageIndex: anchor.pageIndex, fraction: anchor.fraction, viewportHeight: height)
        }
        updateCanvas(top: updated)
    }

    /// Keep the measured page sizes across a pinch. The navigator reapplies its finger
    /// anchor after this change, using the new cover and colophon insets.
    func resizeViewport() {
        guard !closed, !isUpdating, height.isFinite, height > 0 else { return }
        let previousHeight = geometry.totalHeight
        geometry.resizeViewport(height: height)
        if previousHeight != geometry.totalHeight {
            updateCanvas(top: top)
            positionTiles()
        }
    }

    private func updateCanvas(top updated: Double) {
        isUpdating = true
        defer { isUpdating = false }
        let scaled = CGSize(width: size.width * scroll.zoomScale, height: size.height * scroll.zoomScale)
        canvas.bounds.size = size
        canvas.center = CGPoint(x: scaled.width / 2, y: scaled.height / 2)
        scroll.contentSize = scaled
        scroll.contentOffset.y = updated * scroll.zoomScale
    }

    func refresh() {
        guard !closed, !isUpdating, !scroll.isZooming else { return }
        var indices = geometry.window(scrollTop: top, viewportHeight: height).map(\.intValue)
        if let pinnedPage {
            indices.removeAll { $0 == pinnedPage }
            indices.insert(pinnedPage, at: 0)
            indices = Array(indices.prefix(Int(ReaderNavigationPolicy.shared.PDF_WINDOW_MAX_PAGES)))
        }
        guard let center = indices.first else { return }
        for page in tiles.keys where !indices.contains(page) {
            tiles.removeValue(forKey: page)?.removeFromSuperview()
        }
        for index in indices { _ = tile(at: index) }
        positionTiles()
        if center != activePage, let rendered = tiles[center]?.rendered {
            activePage = center
            onActive?(center, rendered)
        }
        let zoom = scroll.zoomScale
        let scale = zoom * max(1, scroll.traitCollection.displayScale)
        for (index, tile) in tiles where index != center { tile.demote(scale: scale) }
        let wanted = indices.first { index in
            guard let tile = tiles[index], !tile.failed else { return false }
            return tile.rendered == nil || tile.active != (index == center) || abs(tile.zoom - zoom) > 0.001
        }
        if loading == wanted && (wanted == nil || (loadingActive == (wanted == center) && zoom == loadingZoom)) { return }
        worker?.cancel()
        loading = wanted
        guard let index = wanted, let tile = tiles[index] else { return }
        let active = index == center
        loadingActive = active
        loadingZoom = zoom
        worker = Task { [weak self, weak tile] in
            guard let self, let tile else { return }
            do {
                try Task.checkCancellation()
                let page = try await document.readPage(index, viewport: viewport, preferences: preferences,
                                                       scale: scale, stripActive: active)
                guard !Task.isCancelled, !closed, tiles[index] === tile else { return }
                tile.present(page, active: active, zoom: zoom)
                tile.image.drawMarks(marks[index] ?? [], layout: page.layout)
                measure(index, height: page.layout.size.height)
                if active {
                    activePage = index
                    onActive?(index, page)
                }
            } catch {
                guard !Task.isCancelled, !closed, tiles[index] === tile else { return }
                tile.spinner.stopAnimating()
                tile.failed = true
                if let failure = IosReaderFailure.pdfSafetyFailure(error, current: true) {
                    onFailure?(failure)
                } else {
                    tile.retry.isHidden = false
                }
            }
            loading = nil
            refresh()
        }
    }
}
