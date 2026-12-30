import UIKit
@preconcurrency import ErmaoShared

extension ReaderPdfPreferences {
    func rendering(zoom: Double? = nil, paper: ReaderPdfPaper? = nil, preserveColors: Bool? = nil) -> ReaderPdfPreferences {
        doCopy(zoom: zoom ?? self.zoom, pageWidth: pageWidth, fit: fit, flow: flow, rotation: rotation,
               cropMargins: cropMargins, cropLeft: cropLeft, cropTop: cropTop, cropRight: cropRight, cropBottom: cropBottom,
               lockHorizontal: lockHorizontal, paper: paper ?? self.paper, preserveColors: preserveColors ?? self.preserveColors,
               turnSeconds: turnSeconds, scrollSpeed: scrollSpeed)
    }
}

/// UIScrollView zooms the visible crop. Anchor points are stored in the unrotated
/// physical page, so changing crop, rotation or screen size can retain the subject.
struct IosPdfPageLayout {
    let viewport: CGSize
    let crop: CGRect
    let size: CGSize
    let rotation: Int32
    let scale: CGFloat

    init?(points: CGSize, viewport: CGSize, preferences: ReaderPdfPreferences, detected: ReaderPdfBox?) {
        self.viewport = viewport
        rotation = preferences.rotation
        let paper = rotation == 90 || rotation == 270 ? CGSize(width: points.height, height: points.width) : points
        let box = PublicKt.pdfCropBox(preferences: preferences, detected: detected)
        let factor = PublicKt.pdfPageScale(
            pageWidth: paper.width, pageHeight: paper.height, viewportWidth: viewport.width,
            viewportHeight: viewport.height, preferences: preferences, box: box
        ) / preferences.zoom
        guard factor.isFinite, factor > 0 else { return nil }
        scale = factor
        crop = CGRect(x: box.left, y: box.top, width: box.width, height: box.height)
        size = CGSize(width: paper.width * factor * box.width, height: paper.height * factor * box.height)
    }

    var imageFrame: CGRect {
        let w = size.width / crop.width
        let h = size.height / crop.height
        return CGRect(x: -crop.minX * w, y: -crop.minY * h, width: w, height: h)
    }

    var orientation: UIImage.Orientation {
        switch rotation {
        case 90: .right
        case 180: .down
        case 270: .left
        default: .up
        }
    }

    var center: CGPoint { CGPoint(x: viewport.width / 2, y: viewport.height / 2) }

    private func rotate(_ p: CGPoint, by degrees: Int32) -> CGPoint {
        let rotated = ReaderPdfPoint(x: p.x, y: p.y).rotate(degrees: degrees)
        return CGPoint(x: rotated.x, y: rotated.y)
    }

    func source(at point: CGPoint, offset: CGPoint, zoom: CGFloat) -> CGPoint {
        let x = max(0, min(1, (point.x + offset.x) / (size.width * zoom)))
        let y = max(0, min(1, (point.y + offset.y) / (size.height * zoom)))
        return rotate(CGPoint(x: crop.minX + x * crop.width, y: crop.minY + y * crop.height), by: 360 - rotation)
    }

    func offset(for source: CGPoint?, at point: CGPoint, zoom: CGFloat,
                origin: CGPoint = .zero, canvas: CGSize? = nil) -> CGPoint {
        let target = source.map { rotate($0, by: rotation) } ?? CGPoint(x: crop.midX, y: crop.minY)
        func axis(_ position: CGFloat, _ length: CGFloat, _ visible: CGFloat, _ anchor: CGFloat) -> CGFloat {
            if length <= visible { return (length - visible) / 2 }
            return max(0, min(length - visible, position * zoom - anchor))
        }
        let extent = canvas ?? size
        let x = origin.x + (target.x - crop.minX) * size.width / crop.width
        let y = origin.y + (target.y - crop.minY) * size.height / crop.height
        return CGPoint(x: axis(x, extent.width * zoom, viewport.width, point.x),
                       y: axis(y, extent.height * zoom, viewport.height, point.y))
    }
}

enum IosPdfiumKeyCommand: Equatable {
    case previous
    case next
    case escape
}

@MainActor
final class IosPdfiumNavigatorViewController: UIViewController, UIScrollViewDelegate {
    var onPageChanged: ((Int) -> Void)?
    var onZoom: ((ReaderPdfPreferences) -> Bool)?
    var onFocus: ((Int, CGPoint) -> Void)?
    var onFailure: ((IosReaderFailure) -> Void)?
    var onTapFraction: ((CGFloat, CGFloat) -> Void)?
    var onSwipe: ((IosPdfiumKeyCommand) -> Void)?
    var onKeyCommand: ((IosPdfiumKeyCommand) -> Void)?

    private(set) var pageIndex: Int
    private let document: IosPdfiumDocument
    private let scrollView = UIScrollView()
    private let canvas = UIView()
    private let imageView = IosPdfMarkedImageView()
    var onTextPress: ((UIGestureRecognizer.State, Int, ReaderPdfPoint) -> Void)?
    var onNote: ((String) -> Void)?
    var onInteraction: (() -> Void)?
    private var pressedPage: Int?
    var marks: [Int: [IosPdfMark]] = [:] {
        didSet { updateMarks() }
    }

    private func updateMarks() {
        if let strip { strip.marks = marks }
        else if let layout { imageView.drawMarks(marks[pageIndex] ?? [], layout: layout) }
    }

    func textPage(_ index: Int) async throws -> ReaderPdfTextPage {
        do { return try await document.textPage(index) }
        catch {
            if let failure = IosReaderFailure.pdfSafetyFailure(error, current: !closed) { onFailure?(failure) }
            throw error
        }
    }

    func recognitionImage(_ index: Int) async throws -> UIImage {
        do {
            let points = try await document.pageSize(index)
            let pixels = try IosPdfiumDocument.rasterSize(points: points, scale: 2, stripActive: true)
            let image = try await document.render(pageIndex: index, pixels: pixels)
            try Task.checkCancellation()
            return UIImage(cgImage: image, scale: 1, orientation: layout?.orientation ?? .up)
        } catch {
            if let failure = IosReaderFailure.pdfSafetyFailure(error, current: !closed) { onFailure?(failure) }
            throw error
        }
    }

    private var readerBackgroundColor: UIColor = .systemBackground
    private var layout: IosPdfPageLayout?
    private var settings: ReaderPdfPreferences
    // Layout may temporarily clamp one axis. Preserve the user's original page-space center.
    private(set) var selectedFocus: CGPoint?
    private var strip: IosPdfiumStrip?
    private var lockedOffset: CGFloat?
    private var renderedSettings: ReaderPdfPreferences?
    private var previousZoom: ReaderPdfPreferences?
    private var points = CGSize.zero
    private var detected: ReaderPdfBox?
    private var cropChecked = false
    private var isLayingOut = false
    private var pinchAnchor: CGPoint?
    private var closed = false
    private var refinement: Task<Void, Never>?
    private var renderedPageIndex: Int?
    private var renderingPageIndex: Int?
    private(set) var failedPage: Int?
    private var renderGeneration = 0
    private var renderTask: Task<Bool, Never>?

    init(document: IosPdfiumDocument, initialPageIndex: Int, preferences: ReaderPdfPreferences, focus: CGPoint? = nil) {
        self.document = document
        settings = preferences
        selectedFocus = focus
        if preferences.zoom != 1 { previousZoom = preferences }
        pageIndex = initialPageIndex
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is unavailable") }

    override var canBecomeFirstResponder: Bool { true }

    weak var inputOwner: IosReaderComfort?
    override var keyCommands: [UIKeyCommand]? {
        inputOwner?.commands(defaultCommands, selector: #selector(didPressKeyCommand(_:))) ?? defaultCommands
    }

    private var defaultCommands: [UIKeyCommand] {
        [
            UIKeyCommand(input: UIKeyCommand.inputLeftArrow, modifierFlags: [], action: #selector(didPressKeyCommand(_:))),
            UIKeyCommand(input: UIKeyCommand.inputPageUp, modifierFlags: [], action: #selector(didPressKeyCommand(_:))),
            UIKeyCommand(input: UIKeyCommand.inputRightArrow, modifierFlags: [], action: #selector(didPressKeyCommand(_:))),
            UIKeyCommand(input: UIKeyCommand.inputPageDown, modifierFlags: [], action: #selector(didPressKeyCommand(_:))),
            UIKeyCommand(input: " ", modifierFlags: [], action: #selector(didPressKeyCommand(_:))),
            UIKeyCommand(input: UIKeyCommand.inputEscape, modifierFlags: [], action: #selector(didPressKeyCommand(_:))),
        ]
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = readerBackgroundColor
        scrollView.translatesAutoresizingMaskIntoConstraints = false
        scrollView.backgroundColor = readerBackgroundColor
        scrollView.delegate = self
        if let zoom = ReaderSettingsCatalog.shared.settings.first(where: { $0.id == "pdfZoom" }) {
            scrollView.minimumZoomScale = zoom.minimum
            scrollView.maximumZoomScale = zoom.maximum
        }
        scrollView.bouncesZoom = true
        scrollView.contentInsetAdjustmentBehavior = .never
        imageView.contentMode = .scaleToFill
        canvas.isAccessibilityElement = true
        canvas.clipsToBounds = true
        canvas.addSubview(imageView)
        scrollView.addSubview(canvas)
        view.addSubview(scrollView)
        NSLayoutConstraint.activate([
            scrollView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            scrollView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            scrollView.topAnchor.constraint(equalTo: view.topAnchor),
            scrollView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        installGestures()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        becomeFirstResponder()
        renderCurrentPage()
    }

    override func viewDidDisappear(_ animated: Bool) {
        resignFirstResponder()
        super.viewDidDisappear(animated)
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        guard !closed, !isLayingOut, scrollView.bounds.width > 0, scrollView.bounds.height > 0 else { return }
        if imageView.image == nil {
            if renderingPageIndex == nil { renderCurrentPage() }
        } else if layout?.viewport != scrollView.bounds.size {
            fitPage(zoom: scrollView.zoomScale, focus: selectedFocus)
            refine()
        }
    }

    private func source(at point: CGPoint) -> CGPoint? {
        guard let layout else { return nil }
        let origin = strip?.origin(page: pageIndex, layout: layout) ?? .zero
        let offset = CGPoint(x: scrollView.contentOffset.x - origin.x * scrollView.zoomScale,
                             y: scrollView.contentOffset.y - origin.y * scrollView.zoomScale)
        return layout.source(at: point, offset: offset, zoom: scrollView.zoomScale)
    }

    private var visibleFocus: CGPoint? { layout.flatMap { source(at: $0.center) } }

    private func position(_ focus: CGPoint?, at anchor: CGPoint? = nil) {
        guard let layout else { return }
        let origin = strip?.origin(page: pageIndex, layout: layout) ?? .zero
        var point = anchor ?? layout.center
        if strip != nil, focus == nil {
            // Tall pages start at the top. Center short pages so the center line and the
            // saved focus refer to the requested page, even on the first or last sheet.
            point.y = max(0, (layout.viewport.height - layout.size.height * scrollView.zoomScale) / 2)
        }
        scrollView.contentOffset = layout.offset(for: focus, at: point, zoom: scrollView.zoomScale,
                                                 origin: origin, canvas: strip?.size)
    }

    func reveal(_ box: ReaderPdfBox) {
        guard let layout else { return }
        let start = layout.imagePoint(box.left, box.top)
        let end = layout.imagePoint(box.right, box.bottom)
        let origin = strip?.origin(page: pageIndex, layout: layout) ?? .zero
        let midpoint = CGPoint(x: (start.x + end.x) / 2 + origin.x + layout.imageFrame.minX,
                               y: (start.y + end.y) / 2 + origin.y + layout.imageFrame.minY)
        guard !view.bounds.contains(canvas.convert(midpoint, to: view)) else { return }
        restoreFocus(CGPoint(x: (box.left + box.right) / 2, y: (box.top + box.bottom) / 2))
    }

    func restoreFocus(_ focus: CGPoint?) {
        selectedFocus = focus
        position(focus)
        saveViewport(userMoved: focus == nil)
    }

    var currentPageFailed: Bool { failedPage != nil || strip?.currentFailed == true }
    var readyForAutomaticReading: Bool {
        !closed && !isLayingOut && renderingPageIndex == nil && renderedPageIndex == pageIndex &&
            !scrollView.isDragging && !scrollView.isZooming && !scrollView.isDecelerating && strip?.ready != false
    }

    func scrollAutomatically(distance: CGFloat) -> Bool {
        strip?.scrollAutomatically(distance: distance) == true
    }

    func turnScreen(forward: Bool) {
        guard let strip else { return }
        strip.turn(forward: forward)
        saveViewport(userMoved: true)
    }

    func preview(page: Int) async -> UIImage? {
        guard !closed, let layout else { return nil }
        let current = settings
        let generation = renderGeneration
        do {
            let preview = try await document.readPage(page, viewport: layout.viewport, preferences: current,
                                                      scale: 1, thumbnail: true)
            guard !closed, !Task.isCancelled, generation == renderGeneration, current == settings else { return nil }
            return preview.image
        } catch {
            if let failure = IosReaderFailure.pdfSafetyFailure(
                error, current: !closed && generation == renderGeneration && current == settings
            ) {
                onFailure?(failure)
            }
            return nil
        }
    }

    func saveViewport(userMoved: Bool = false) {
        guard !isLayingOut, !closed, renderedPageIndex == pageIndex else { return }
        if userMoved {
            // While the new center page is loading, its offset does not describe the old page.
            if let strip, strip.centeredPage != pageIndex { return }
            selectedFocus = visibleFocus
        }
        if let selectedFocus { onFocus?(pageIndex, selectedFocus) }
    }

    private func fitPage(zoom: CGFloat, focus: CGPoint?, at anchor: CGPoint? = nil) {
        guard let layout = IosPdfPageLayout(points: points, viewport: scrollView.bounds.size,
                                            preferences: settings, detected: detected) else { return }
        isLayingOut = true
        defer { isLayingOut = false }
        self.layout = layout
        lockedOffset = nil
        strip?.close()
        strip = nil
        scrollView.setZoomScale(1, animated: false)
        imageView.frame = layout.imageFrame
        if let image = imageView.image, let raw = image.cgImage, image.imageOrientation != layout.orientation {
            imageView.image = UIImage(cgImage: raw, scale: 1, orientation: layout.orientation)
        }
        if settings.flow == ReaderPdfFlow.continuous, let image = imageView.image {
            let initial = IosPdfRenderedPage(points: points, detected: detected, layout: layout, image: image)
            let redraw = renderedSettings != settings || (settings.cropMargins == ReaderPdfCropMargins.auto_ && !cropChecked)
            let window = IosPdfiumStrip(document: document, canvas: canvas, scroll: scrollView, page: pageIndex,
                                        initial: initial, preferences: settings, zoom: zoom, redraw: redraw)
            window.onActive = { [weak self] index, page in self?.activate(index, page) }
            window.onFailure = onFailure
            strip = window
        }
        canvas.isAccessibilityElement = strip == nil
        imageView.isHidden = strip != nil
        updateMarks()
        canvas.frame = CGRect(origin: .zero, size: strip?.size ?? layout.size)
        scrollView.contentSize = canvas.frame.size
        scrollView.setZoomScale(zoom, animated: false)
        centerPage()
        position(focus, at: anchor)
    }

    private func activate(_ index: Int, _ page: IosPdfRenderedPage) {
        guard !closed, renderingPageIndex == nil || renderingPageIndex == index else { return }
        points = page.points
        detected = page.detected
        cropChecked = settings.cropMargins == ReaderPdfCropMargins.auto_
        layout = page.layout
        imageView.image = page.image
        renderedSettings = settings
        renderedPageIndex = index
        guard index != pageIndex else { return }
        pageIndex = index
        saveViewport(userMoved: true)
        onPageChanged?(index)
    }

    private func centerPage() {
        let horizontal = max(0, (scrollView.bounds.width - canvas.frame.width) / 2)
        let vertical = max(0, (scrollView.bounds.height - canvas.frame.height) / 2)
        let insets = UIEdgeInsets(top: vertical, left: horizontal, bottom: vertical, right: horizontal)
        if scrollView.contentInset != insets { scrollView.contentInset = insets }
    }

    func scrollViewWillBeginDragging(_ scrollView: UIScrollView) {
        onInteraction?()
        strip?.beginScroll()
        lockedOffset = settings.lockHorizontal && scrollView.panGestureRecognizer.numberOfTouches < 2
            ? scrollView.contentOffset.x : nil
    }

    func scrollViewDidScroll(_ scrollView: UIScrollView) {
        guard !isLayingOut, !closed, pinchAnchor == nil, !scrollView.isZooming, strip?.isUpdating != true else { return }
        if scrollView.panGestureRecognizer.numberOfTouches >= 2 { lockedOffset = nil }
        if let lockedOffset, scrollView.contentOffset.x != lockedOffset {
            scrollView.contentOffset.x = lockedOffset
        }
        if renderingPageIndex == nil { strip?.refresh() }
    }

    func scrollViewWillEndDragging(_ scrollView: UIScrollView, withVelocity velocity: CGPoint,
                                   targetContentOffset: UnsafeMutablePointer<CGPoint>) {
        if let lockedOffset { targetContentOffset.pointee.x = lockedOffset }
    }

    func scrollViewWillBeginZooming(_ scrollView: UIScrollView, with view: UIView?) {
        guard !isLayingOut, let recognizer = scrollView.pinchGestureRecognizer, recognizer.numberOfTouches >= 2 else { return }
        onInteraction?()
        refinement?.cancel()
        strip?.cancelPending()
        lockedOffset = nil
        pinchAnchor = source(at: recognizer.location(in: self.view))
    }

    func scrollViewDidZoom(_ scrollView: UIScrollView) {
        guard !isLayingOut else { return }
        strip?.resizeViewport()
        centerPage()
        if let anchor = pinchAnchor, let gesture = scrollView.pinchGestureRecognizer, gesture.numberOfTouches >= 2 {
            position(anchor, at: gesture.location(in: view))
        }
    }

    func scrollViewDidEndZooming(_ scrollView: UIScrollView, with view: UIView?, atScale scale: CGFloat) {
        guard !isLayingOut, pinchAnchor != nil else { return }
        pinchAnchor = nil
        commitZoom()
    }

    func scrollViewDidEndDragging(_ scrollView: UIScrollView, willDecelerate decelerate: Bool) {
        if !decelerate {
            lockedOffset = nil
            saveViewport(userMoved: true)
        }
    }

    func scrollViewDidEndDecelerating(_ scrollView: UIScrollView) {
        lockedOffset = nil
        saveViewport(userMoved: true)
    }

    private func commitZoom() {
        guard !closed, !isLayingOut else { return }
        let value = min(scrollView.maximumZoomScale, max(scrollView.minimumZoomScale, scrollView.zoomScale))
        // Keep the effective scale in the same preferences passed to the next double tap.
        let next = settings.rendering(zoom: value)
        if onZoom?(next) == false {
            fitPage(zoom: settings.zoom, focus: selectedFocus)
            return
        }
        settings = next
        if value != 1 { previousZoom = next }
        saveViewport(userMoved: true)
        refine()
    }

    // Resolve the page geometry before accepting zoom and navigation against the new crop.
    func prepareAutoCrop() async -> Bool {
        guard !cropChecked, renderedPageIndex == pageIndex else { return true }
        let page = pageIndex
        let generation = renderGeneration
        do {
            let box = try await document.cropBox(pageIndex: page, points: points)
            guard !Task.isCancelled, !closed, generation == renderGeneration, page == pageIndex else { return false }
            detected = box
            cropChecked = true
            return true
        } catch is CancellationError {
            return false
        } catch {
            if !Task.isCancelled, !closed, generation == renderGeneration, page == pageIndex {
                onFailure?(error as? IosReaderFailure ?? IosReaderFailure(code: .pdfRenderFailed, underlyingError: error as NSError))
            }
            return false
        }
    }

    func apply(_ value: ReaderPdfPreferences, at anchor: CGPoint? = nil) {
        guard !closed, value != settings || anchor != nil else { return }
        if anchor == nil, value == settings.rendering(paper: value.paper, preserveColors: value.preserveColors) {
            settings = value
            if let strip { strip.recolor(value) } else { refine() }
            return
        }
        let zoomChanged = value.zoom != settings.zoom
        let target = anchor.flatMap { source(at: $0) } ?? selectedFocus
        if value.zoom != 1 { previousZoom = value }
        settings = value
        guard imageView.image != nil else { return }
        fitPage(zoom: value.zoom, focus: target, at: anchor)
        saveViewport(userMoved: anchor != nil || zoomChanged)
        refine()
    }

    func goPrevious() async -> Bool { await goToPage(pageIndex - 1) }
    func goNext() async -> Bool { await goToPage(pageIndex + 1) }

    @discardableResult
    func goToPage(_ index: Int) async -> Bool {
        guard index >= 0, index < document.pageCount else { return false }
        if index == pageIndex {
            return await ensureCurrentPageRendered()
        }
        let task = startRender(pageIndex: index, commitsNavigation: true)
        return await task.value
    }

    func cancelPageTurn() {
        if let requested = renderingPageIndex, requested != pageIndex { renderTask?.cancel() }
    }

    func ensureCurrentPageRendered() async -> Bool {
        if renderedPageIndex == pageIndex, imageView.image != nil { return true }
        let task = startRender(pageIndex: pageIndex, commitsNavigation: false)
        return await task.value
    }

    func setZoom(_ factor: Double) {
        guard layout != nil, factor.isFinite else { return }
        let subject = selectedFocus
        let zoom = min(scrollView.maximumZoomScale, max(scrollView.minimumZoomScale, CGFloat(factor)))
        isLayingOut = true
        scrollView.setZoomScale(zoom, animated: false)
        strip?.resizeViewport()
        centerPage()
        position(subject)
        isLayingOut = false
        commitZoom()
    }

    func setReaderBackgroundColor(_ color: UIColor) {
        readerBackgroundColor = color
        guard isViewLoaded else { return }
        view.backgroundColor = color
        scrollView.backgroundColor = color
    }

    func close() {
        closed = true
        strip?.close()
        strip = nil
        refinement?.cancel()
        renderTask?.cancel()
        renderGeneration += 1
        renderingPageIndex = nil
        document.close()
    }

    func viewForZooming(in scrollView: UIScrollView) -> UIView? { canvas }

    private func renderCurrentPage() {
        guard !closed, failedPage == nil, renderedPageIndex != pageIndex || imageView.image == nil else { return }
        _ = startRender(pageIndex: pageIndex, commitsNavigation: false)
    }

    private func startRender(
        pageIndex requestedPage: Int,
        commitsNavigation: Bool
    ) -> Task<Bool, Never> {
        loadViewIfNeeded()
        view.layoutIfNeeded()
        if renderingPageIndex == requestedPage, let renderTask { return renderTask }
        strip?.cancelPending()
        refinement?.cancel()
        renderTask?.cancel()
        renderGeneration += 1
        failedPage = nil
        let generation = renderGeneration
        renderingPageIndex = requestedPage
        let task = Task { [weak self] in
            guard let self else { return false }
            defer {
                if renderGeneration == generation {
                    renderingPageIndex = nil
                    renderTask = nil
                    strip?.refresh()
                }
            }
            guard !closed, view.bounds.width > 0, view.bounds.height > 0 else { return false }
            do {
                var request: ReaderPdfPreferences
                var page: IosPdfRenderedPage
                repeat {
                    request = settings
                    page = try await document.readPage(
                        requestedPage, viewport: scrollView.bounds.size, preferences: request,
                        scale: request.zoom * max(1, traitCollection.displayScale),
                        stripActive: request.flow == ReaderPdfFlow.continuous ? true : nil
                    )
                    guard !Task.isCancelled, generation == renderGeneration, !closed else { return false }
                } while request != settings || page.layout.viewport != scrollView.bounds.size
                points = page.points
                detected = page.detected
                cropChecked = request.cropMargins == ReaderPdfCropMargins.auto_
                imageView.image = page.image
                renderedSettings = request
                if commitsNavigation {
                    pageIndex = requestedPage
                    selectedFocus = nil
                }
                fitPage(zoom: settings.zoom, focus: selectedFocus)
                if selectedFocus == nil { selectedFocus = visibleFocus }
                renderedPageIndex = requestedPage
                canvas.accessibilityLabel = String(
                    format: String(localized: "reader.pdf.page.description"),
                    locale: .current,
                    requestedPage + 1,
                    document.pageCount
                )
                if commitsNavigation { onPageChanged?(requestedPage) }
                refine()
                return true
            } catch is CancellationError {
                return false
            } catch {
                guard !Task.isCancelled,
                      renderGeneration == generation,
                      renderingPageIndex == requestedPage,
                      commitsNavigation || requestedPage == pageIndex else {
                    return false
                }
                let failure = error as? IosReaderFailure ?? IosReaderFailure(code: .pdfRenderFailed, underlyingError: error as NSError)
                if failure.safeContext.isEmpty { failedPage = requestedPage }
                onFailure?(failure)
                return false
            }
        }
        renderTask = task
        return task
    }

    /// Keep the current page and its UIKit transform visible while PDFium supplies
    /// more pixels. A turn, another zoom, or close cancels the older request.
    private func refine() {
        refinement?.cancel()
        if let strip {
            strip.refresh()
            return
        }
        guard !closed, let current = imageView.image?.cgImage,
              renderingPageIndex == nil || renderingPageIndex == pageIndex else { return }
        let page = pageIndex
        let generation = renderGeneration
        refinement = Task { [weak self] in
            guard let self else { return }
            do {
                let recolor = renderedSettings?.paper != settings.paper || renderedSettings?.preserveColors != settings.preserveColors
                if !recolor { try await Task.sleep(for: .milliseconds(160)) }
                guard let layout, !closed, page == pageIndex, generation == renderGeneration else { return }
                let target = try IosPdfiumDocument.rasterSize(
                    points: points, scale: layout.scale * scrollView.zoomScale * max(1, traitCollection.displayScale)
                )
                guard recolor || target.width > CGFloat(current.width) || target.height > CGFloat(current.height) else { return }
                let sharp = try await document.render(pageIndex: page, pixels: target, preferences: settings)
                guard !Task.isCancelled, !closed, page == pageIndex, generation == renderGeneration else { return }
                imageView.image = UIImage(cgImage: sharp, scale: 1, orientation: layout.orientation)
                renderedSettings = settings
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled, !closed, page == pageIndex, generation == renderGeneration else { return }
                onFailure?(error as? IosReaderFailure ?? IosReaderFailure(code: .pdfRenderFailed, underlyingError: error as NSError))
            }
        }
    }

    private let menuTap = IosReaderMenuTap()

    private func installGestures() {
        let left = UISwipeGestureRecognizer(target: self, action: #selector(didSwipe(_:)))
        left.direction = .left
        let right = UISwipeGestureRecognizer(target: self, action: #selector(didSwipe(_:)))
        right.direction = .right
        let tap = UITapGestureRecognizer(target: self, action: #selector(didTap(_:)))
        let doubleTap = UITapGestureRecognizer(target: self, action: #selector(didDoubleTap(_:)))
        doubleTap.numberOfTapsRequired = 2
        let select = UILongPressGestureRecognizer(target: self, action: #selector(didPressText(_:)))
        view.addGestureRecognizer(select)
        view.addGestureRecognizer(doubleTap)
        view.addGestureRecognizer(left)
        view.addGestureRecognizer(right)
        view.addGestureRecognizer(tap)
        menuTap.install(in: view, single: tap, double: doubleTap, press: select) { [weak self] tap in
            guard let self, let session = inputOwner?.host, session.controlReady, session.activeControlPanel == nil,
                  noteID(at: tap) == nil else { return nil }
            let point = tap.location(in: view)
            let x = point.x / max(1, view.bounds.width)
            if let binding = inputOwner?.zoneAction(x: x, y: point.y / max(1, view.bounds.height)) {
                return binding == "menu" ? session : nil
            }
            return session.isControlTap(fraction: x) ? session : nil
        }
    }

    @objc private func didSwipe(_ gesture: UISwipeGestureRecognizer) {
        guard !settings.lockHorizontal, scrollView.zoomScale <= 1.01 else { return }
        onSwipe?(gesture.direction == .left ? .next : .previous)
    }

    @objc private func didDoubleTap(_ gesture: UITapGestureRecognizer) {
        onInteraction?()
        menuTap.restoreForDoubleTap()
        toggleZoom(at: gesture.location(in: view))
    }

    func toggleZoom(at point: CGPoint) {
        guard !closed, !isLayingOut, pinchAnchor == nil, let layout else { return }
        let next = ErmaoShared.PublicKt.pdfDoubleTapPreferences(
            preferences: settings, previous: previousZoom,
            contentWidth: layout.size.width * scrollView.zoomScale,
            contentHeight: layout.size.height * scrollView.zoomScale,
            viewportWidth: layout.viewport.width, viewportHeight: layout.viewport.height
        )
        guard onZoom?(next) != false else { return }
        if next.fit == ReaderPdfFit.width, next.zoom == 1 { previousZoom = settings }
        apply(next, at: point)
    }

    private func textHit(_ gesture: UIGestureRecognizer, pinned: Int? = nil) -> (Int, ReaderPdfPoint)? {
        guard !closed, renderingPageIndex == nil, let layout else { return nil }
        let point = gesture.location(in: canvas)
        let page: Int, source: CGPoint
        if let strip {
            guard let hit = strip.hit(point, pinned: pinned) else { return nil }
            (page, source) = hit
        } else {
            guard pinned == pageIndex || canvas.bounds.contains(point) else { return nil }
            page = pageIndex
            source = layout.source(at: point, offset: .zero, zoom: 1)
        }
        return (page, ReaderPdfPoint(x: source.x, y: source.y))
    }

    @objc private func didPressText(_ gesture: UILongPressGestureRecognizer) {
        if gesture.state == .began {
            onInteraction?()
            pressedPage = textHit(gesture)?.0
        }
        defer { if gesture.state != .began && gesture.state != .changed { pressedPage = nil } }
        guard let pressedPage, let (index, point) = textHit(gesture, pinned: pressedPage) else { return }
        onTextPress?(gesture.state, index, point)
    }

    private func noteID(at gesture: UITapGestureRecognizer) -> String? {
        guard let (index, point) = textHit(gesture) else { return nil }
        return marks[index]?.last(where: { $0.noteID != nil && $0.contains(point) })?.noteID
    }

    @objc private func didTap(_ gesture: UITapGestureRecognizer) {
        onInteraction?()
        if let id = noteID(at: gesture) {
            onNote?(id)
            return
        }
        let x = gesture.location(in: view).x / max(1, view.bounds.width)
        onTapFraction?(x, gesture.location(in: view).y / max(1, view.bounds.height))
    }

    @objc private func didPressKeyCommand(_ command: UIKeyCommand) {
        if inputOwner?.handleKey(command) == true { return }
        switch command.input {
        case UIKeyCommand.inputLeftArrow, UIKeyCommand.inputPageUp:
            onKeyCommand?(.previous)
        case UIKeyCommand.inputRightArrow, UIKeyCommand.inputPageDown, " ":
            onKeyCommand?(.next)
        case UIKeyCommand.inputEscape:
            onKeyCommand?(.escape)
        default:
            break
        }
    }
}
