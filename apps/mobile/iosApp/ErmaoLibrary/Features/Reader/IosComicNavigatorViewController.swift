import Foundation
@preconcurrency import ErmaoShared
import ImageIO
import CoreImage
import ReadiumShared
import UIKit

enum IosComicNavigatorError: Error {
    case emptyPublication
    case resourceMissing(String)
    case imageDecodeFailed(String)
}

enum IosComicNavigationRequest {
    case tools(Int)
    case guide(Int, CGPoint)
    case jump
    case previous
    case next
    case escape
}

@MainActor
protocol IosComicNavigatorDelegate: AnyObject {
    func comicNavigator(_ navigator: IosComicNavigatorViewController, locationDidChange locator: Locator)
    func comicNavigator(_ navigator: IosComicNavigatorViewController, didTapAt point: CGPoint)
    func comicNavigator(_ navigator: IosComicNavigatorViewController, didRequest navigation: IosComicNavigationRequest)
    func comicNavigator(_ navigator: IosComicNavigatorViewController, didFail error: Error)
}

/// Native comic presentation which keeps Readium Publication/Resource as its sole
/// byte source while owning the UI-only spread, flow and gesture behavior.
@MainActor
final class IosComicNavigatorViewController: UIViewController {
    weak var delegate: IosComicNavigatorDelegate?

    let publication: Publication
    let pages: [IosCbzPage]
    private let pageLookup: ErmaoShared.ComicPageIndex

    private(set) var currentPageIndex: Int
    private(set) var currentLocation: Locator?
    private var pageOffset: Double = 0
    private var scrollPosition: ErmaoShared.ComicScrollPosition? {
        guard plan.flow == .continuousscroll, continuousPageFrames.indices.contains(currentPageIndex) else { return nil }
        let frame = continuousPageFrames[currentPageIndex]
        return ErmaoShared.ComicScrollPosition(
            offset: pageOffset * Double(frame.height), height: Double(frame.height), viewport: Double(continuousVisibleRect().height)
        )
    }
    var currentProgress: Double {
        scrollPosition?.progress(pageIndex: Int32(currentPageIndex), pageCount: Int32(pages.count)) ?? plan.progress
    }
    func canTurn(forward: Bool) -> Bool {
        plan.canTurn(forward: forward, position: scrollPosition)
    }
    var doubleTapGuide = false
    var turnVolume: ((Bool) -> Bool)?
    private var dragEdges = (previous: false, next: false)
    private var dragStarted: CFTimeInterval = 0

    func atVolumeEdge(forward: Bool) -> Bool {
        if let scroll = continuousScrollView {
            let bottom = scroll.contentSize.height + scroll.contentInset.bottom - scroll.bounds.height
            return forward ? scroll.contentOffset.y >= bottom - 0.5 : scroll.contentOffset.y <= -scroll.contentInset.top + 0.5
        }
        return plan.flow == .paged && !canTurn(forward: forward)
    }

    var atEnd: Bool { atVolumeEdge(forward: true) }
    var canSeekInImage: Bool { (scrollPosition?.extent ?? 0) > 0 }
    var layoutChanged: (() -> Void)?
    private var slices: [String] = []
    private var regions: [Int: ErmaoShared.ComicPageRegion] = [:]
    var visiblePageLabel: String {
        let visiblePage = plan.logicalPageIndices.last.map { Int($0.intValue) } ?? Int(plan.currentPageIndex)
        return "\(visiblePage + 1) / \(max(1, pages.count))"
    }

    private var preferences: IosReaderPreferences
    private var viewport: ErmaoShared.ComicViewport
    private var runtime: ErmaoShared.ComicReaderRuntime
    private var plan: ErmaoShared.ComicPresentationPlan
    private var spreadAnchors: [Int] = []
    private var renderUnits: [[Int]] = []
    private var displayIndices: [Int] = []
    private var currentDisplayIndex = 0
    private var hasPresentedInitialLocation = false
    private var isApplyingPreferences = false
    private var loadTasks: [Int: Task<Void, Never>] = [:]
    private var loadGeneration = 0
    private var failedPages = Set<Int>()
    private var requestsStopped = false
    private var imageSizes: [Int: CGSize] = [:]
    private var imageCache: [Int: UIImage] = [:]
    private let reuseIdentifier = "IosComicImageCell"
    private var collectionView: UICollectionView?
    private var continuousScrollView: UIScrollView?
    private var continuousCanvasView: UIView?
    private var continuousPageViews: [Int: IosComicContinuousPageView] = [:]
    private var continuousPageFrames: [CGRect] = []
    private var lastLaidOutViewSize = CGSize.zero
    private let menuTap = IosReaderMenuTap()
    private var vertical: Bool { plan.flow == .paged && preferences.comicVerticalPaging }
    private var boundary: UIView?
    var delivery: ErmaoShared.ComicPageDelivery?
    var bookTitle = ""
    var volumeTitle = ""
    private var issueTypes: [Int: String] = [:]
    private var temporaryImage: UIImage?
    private(set) var originalIndex: Int?
    private var treatedImages: [Int: UIImage] = [:]
    private var priorityPages: Set<Int> { Set(plan.logicalPageIndices.map { Int($0.intValue) }) }
    private var priorityReady: Bool { priorityPages.allSatisfy { imageCache[$0] != nil || failedPages.contains($0) } }
    var readyForAutomaticReading: Bool { priorityPages.allSatisfy { imageCache[$0] != nil } }
    var currentPageFailed: Bool { !failedPages.isDisjoint(with: priorityPages) }

    init(
        publication: Publication,
        pages: [IosCbzPage],
        initialLocation: Locator?,
        preferences: IosReaderPreferences,
        singlePages: [Int] = [],
        startAtEnd: Bool = false
    ) throws {
        guard !pages.isEmpty else { throw IosComicNavigatorError.emptyPublication }
        self.publication = publication
        self.pages = pages
        self.preferences = preferences
        if preferences.comicFlow == .scrolled {
            pageOffset = min(1, max(0, initialLocation?.locations.progression ?? 0))
        }
        let lookup = ErmaoShared.ComicPageIndex(readingOrder: pages.map(\.resourceHref))
        self.pageLookup = lookup
        if let locator = initialLocation, let match = lookup.pageReference(for: locator) {
            currentPageIndex = Int(match.pageIndex)
        } else {
            currentPageIndex = 0
        }
        let initialViewport = Self.initialViewport()
        let sharedPreferences = Self.sharedComicPreferences(preferences)
        self.viewport = initialViewport
        self.runtime = ErmaoShared.ComicReaderRuntime(
            input: ErmaoShared.ComicPresentationInput(
                pageCount: Int32(pages.count),
                preferences: sharedPreferences,
                currentPageIndex: Int32(currentPageIndex),
                viewport: initialViewport,
                resourceHrefs: pages.map(\.resourceHref),
                reducedMotion: UIAccessibility.isReduceMotionEnabled
            )
        )
        let wide = pages.compactMap { page -> KotlinInt? in
            guard let width = page.width, let height = page.height, width > height else { return nil }
            return KotlinInt(int: Int32(page.pageIndex))
        }
        self.plan = runtime.setPageGroups(wide: wide, singles: singlePages.map { KotlinInt(int: Int32($0)) })
        super.init(nibName: nil, bundle: nil)
        if startAtEnd { self.plan = runtime.openAtVolumeEnd() }
        rebuildRenderUnits()
        updateCurrentLocation()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        nil
    }

    deinit {
        loadTasks.values.forEach { $0.cancel() }
    }

    override var canBecomeFirstResponder: Bool { true }

    weak var inputOwner: IosReaderComfort?
    override var keyCommands: [UIKeyCommand]? {
        inputOwner?.commands(defaultCommands, selector: #selector(handleKey(_:))) ?? defaultCommands
    }

    private var defaultCommands: [UIKeyCommand] {
        let tools = [
            UIKeyCommand(input: "g", modifierFlags: [], action: #selector(handleKey(_:))),
            UIKeyCommand(input: UIKeyCommand.inputEscape, modifierFlags: [], action: #selector(handleKey(_:))),
        ]
        guard preferences.keyboardPageTurn else { return tools }
        return tools + [
            UIKeyCommand(input: UIKeyCommand.inputLeftArrow, modifierFlags: [], action: #selector(handleKey(_:))),
            UIKeyCommand(input: UIKeyCommand.inputRightArrow, modifierFlags: [], action: #selector(handleKey(_:))),
            UIKeyCommand(input: UIKeyCommand.inputUpArrow, modifierFlags: [], action: #selector(handleKey(_:))),
            UIKeyCommand(input: UIKeyCommand.inputDownArrow, modifierFlags: [], action: #selector(handleKey(_:))),
            UIKeyCommand(input: " ", modifierFlags: [], action: #selector(handleKey(_:))),
        ]
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .clear
        configurePresentationSurface(resetZoom: true)
        configureGestures()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        becomeFirstResponder()
        presentInitialLocationIfNeeded()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        let nextViewport = Self.viewport(for: view.bounds.size)
        if nextViewport != viewport {
            let oldFlow = plan.flow
            viewport = nextViewport
            plan = runtime.update(
                preferences: Self.sharedComicPreferences(preferences),
                viewport: viewport,
                reducedMotion: UIAccessibility.isReduceMotionEnabled
            )
            rebuildRenderUnits()
            if oldFlow != plan.flow {
                configurePresentationSurface(resetZoom: true)
            } else if plan.flow != .continuousscroll {
                collectionView?.reloadData()
            }
            preloadPages()
        }
        if lastLaidOutViewSize != view.bounds.size {
            lastLaidOutViewSize = view.bounds.size
            if plan.flow == .continuousscroll {
                updateContinuousLayout()
            } else {
                // The collection fills the navigator. Use its new size directly: on rotation
                // flow layout can ask its delegate for metrics before the collection resizes.
                if let layout = collectionView?.collectionViewLayout as? UICollectionViewFlowLayout,
                   !view.bounds.isEmpty {
                    layout.itemSize = view.bounds.size
                }
                // The previous pixel offset is meaningless once a spread changes width.
                if hasPresentedInitialLocation, view.bounds.width > 0, view.bounds.height > 0 {
                    scrollToDisplayIndex(currentDisplayIndex, animated: false)
                }
            }
        }
        presentInitialLocationIfNeeded()
    }

    func close() {
        boundary?.removeFromSuperview()
        temporaryImage = nil
        treatedImages.removeAll()
        cancelLoads()
        collectionView?.delegate = nil
        collectionView?.dataSource = nil
        continuousScrollView?.delegate = nil
        continuousPageViews.removeAll()
        delegate = nil
    }

    func applyPreferences(_ updated: IosReaderPreferences) async -> Bool {
        guard !isApplyingPreferences else { return false }
        guard updated.comicImageVariant == preferences.comicImageVariant else {
            return false
        }
        isApplyingPreferences = true
        defer { isApplyingPreferences = false }

        treatedImages.removeAll()
        let previousPreferences = preferences
        let previousPlan = plan
        let previousFlow = plan.flow
        let baseZoomChanged = abs(updated.comicZoom - preferences.comicZoom) > 0.001
        preferences = updated
        plan = runtime.update(
            preferences: Self.sharedComicPreferences(updated),
            viewport: viewport,
            reducedMotion: UIAccessibility.isReduceMotionEnabled
        )
        rebuildRenderUnits()
        cancelLoads()
        trimImageCache()
        if updated.comicTrimMargins {
            for (index, image) in imageCache where regions[index] == nil {
                regions[index] = await Self.detectMargins(image)
            }
        }

        guard isViewLoaded else {
            updateCurrentLocation()
            return true
        }
        if previousFlow != plan.flow {
            pageOffset = 0
            configurePresentationSurface(resetZoom: true)
            scrollToDisplayIndex(currentDisplayIndex, animated: false)
        } else if plan.flow == .continuousscroll {
            if baseZoomChanged {
                resetContinuousZoomAndPosition()
            } else {
                updateContinuousLayout()
            }
        } else {
            collectionView?.semanticContentAttribute = .forceLeftToRight
            configureCollectionLayout()
            collectionView?.reloadData()
            collectionView?.layoutIfNeeded()
            scrollToDisplayIndex(currentDisplayIndex, animated: false)
        }
        guard await prepareCurrentPresentation() else {
            restorePreferences(previousPreferences, previousPlan: previousPlan)
            return false
        }
        preloadPages()
        if plan.flow == .continuousscroll { updateContinuousPageViews() }
        updateCurrentLocation()
        return true
    }

    private func restorePreferences(
        _ previousPreferences: IosReaderPreferences,
        previousPlan: ErmaoShared.ComicPresentationPlan
    ) {
        preferences = previousPreferences
        plan = runtime.update(
            preferences: Self.sharedComicPreferences(previousPreferences),
            viewport: viewport,
            reducedMotion: UIAccessibility.isReduceMotionEnabled
        )
        rebuildRenderUnits()
        if previousPlan.flow != plan.flow {
            configurePresentationSurface(resetZoom: true)
            scrollToDisplayIndex(currentDisplayIndex, animated: false)
        } else if plan.flow == .continuousscroll {
            updateContinuousLayout()
            updateContinuousPageViews()
        } else {
            collectionView?.semanticContentAttribute = .forceLeftToRight
            configureCollectionLayout()
            collectionView?.reloadData()
            collectionView?.layoutIfNeeded()
            scrollToDisplayIndex(currentDisplayIndex, animated: false)
        }
        updateCurrentLocation()
    }

    func prepareCurrentPresentation() async -> Bool {
        delivery?.present(indices: plan.cachePageIndices)
        for pageIndex in plan.logicalPageIndices.map({ Int($0.intValue) }) {
            if imageCache[pageIndex] != nil { continue }
            do {
                let image = try await readPageImage(pageIndex)
                guard !Task.isCancelled else { return false }
                if preferences.comicTrimMargins { regions[pageIndex] = await Self.detectMargins(image) }
                guard !Task.isCancelled else { return false }
                rememberImage(image, pageIndex: pageIndex)
                if isViewLoaded { apply(image: image, toPage: pageIndex) }
            } catch {
                delegate?.comicNavigator(self, didFail: error)
                return false
            }
        }
        trimImageCache()
        return true
    }

    private func scrollInsidePage(forward: Bool) -> Bool {
        guard let position = scrollPosition, position.canScroll(forward: forward) else { return false }
        let delta = (position.nextOffset(forward: forward) - position.withinPage) * position.height / position.viewport
        let line = UIView(frame: CGRect(x: 0, y: view.bounds.height * CGFloat(forward ? 1 - delta : -delta),
                                        width: view.bounds.width, height: 2))
        line.isUserInteractionEnabled = false
        line.backgroundColor = view.tintColor
        boundary?.removeFromSuperview()
        boundary = line
        view.addSubview(line)
        UIView.animate(withDuration: UIAccessibility.isReduceMotionEnabled ? 0 : 0.15, delay: 0.7, options: [],
                       animations: { line.alpha = 0 }, completion: { _ in line.removeFromSuperview() })
        return applyNavigationResult(
            runtime.navigateToUnit(unitIndex: plan.unitIndex), animated: false,
            offset: position.nextOffset(forward: forward)
        )
    }

    func goBackward(animated: Bool = true) async -> Bool {
        if atVolumeEdge(forward: false) { return turnVolume?(false) == true }
        if scrollInsidePage(forward: false) { return true }
        return applyNavigationResult(
            runtime.dispatch(command: ErmaoShared.PublicKt.comicNavigationPrevious()),
            animated: animated, offset: plan.flow == .continuousscroll && plan.previousAnchor != nil ? 1 : 0
        )
    }

    func goForward(animated: Bool = true) async -> Bool {
        if atEnd { return turnVolume?(true) == true }
        if scrollInsidePage(forward: true) { return true }
        return applyNavigationResult(
            runtime.dispatch(command: ErmaoShared.PublicKt.comicNavigationNext()),
            animated: animated
        )
    }

    func seekInImage(_ fraction: Double) -> Bool {
        guard let position = scrollPosition, position.extent > 0 else { return false }
        return applyNavigationResult(
            runtime.navigateToUnit(unitIndex: plan.unitIndex), animated: false,
            offset: min(1, max(0, fraction)) * position.extent
        )
    }

    func go(to locator: Locator, animated: Bool = true) async -> Bool {
        guard let match = pageLookup.pageReference(for: locator) else { return false }
        let index = Int(match.pageIndex)
        return applyNavigationResult(
            runtime.dispatch(command: ErmaoShared.PublicKt.comicNavigationGoToIndex(pageIndex: Int32(index))),
            animated: animated, offset: locator.locations.progression ?? 0
        )
    }

    private func configurePresentationSurface(resetZoom: Bool) {
        removePresentationSurface()
        if plan.flow == .continuousscroll {
            configureContinuousSurface(resetZoom: resetZoom)
        } else {
            configurePagedSurface()
        }
        lastLaidOutViewSize = .zero
    }

    private func removePresentationSurface() {
        collectionView?.dataSource = nil
        collectionView?.delegate = nil
        collectionView?.removeFromSuperview()
        collectionView = nil
        continuousScrollView?.delegate = nil
        continuousScrollView?.removeFromSuperview()
        continuousScrollView = nil
        continuousCanvasView?.removeFromSuperview()
        continuousCanvasView = nil
        continuousPageViews.removeAll()
        continuousPageFrames.removeAll()
    }

    private func configurePagedSurface() {
        let layout = UICollectionViewFlowLayout()
        if !view.bounds.isEmpty { layout.itemSize = view.bounds.size }
        layout.scrollDirection = vertical ? .vertical : .horizontal
        let collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)
        collectionView.translatesAutoresizingMaskIntoConstraints = false
        collectionView.backgroundColor = .clear
        collectionView.contentInsetAdjustmentBehavior = .never
        collectionView.showsVerticalScrollIndicator = false
        collectionView.showsHorizontalScrollIndicator = false
        collectionView.isPagingEnabled = true
        collectionView.panGestureRecognizer.maximumNumberOfTouches = 1
        collectionView.semanticContentAttribute = .forceLeftToRight
        collectionView.register(IosComicImageCell.self, forCellWithReuseIdentifier: reuseIdentifier)
        collectionView.dataSource = self
        collectionView.delegate = self
        self.collectionView = collectionView
        view.addSubview(collectionView)
        NSLayoutConstraint.activate([
            collectionView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            collectionView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            collectionView.topAnchor.constraint(equalTo: view.topAnchor),
            collectionView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        configureCollectionLayout()
    }

    private func configureContinuousSurface(resetZoom: Bool) {
        let scrollView = UIScrollView()
        scrollView.translatesAutoresizingMaskIntoConstraints = false
        scrollView.backgroundColor = .clear
        scrollView.contentInsetAdjustmentBehavior = .never
        scrollView.showsVerticalScrollIndicator = false
        scrollView.showsHorizontalScrollIndicator = false
        scrollView.alwaysBounceVertical = true
        scrollView.alwaysBounceHorizontal = false
        scrollView.isDirectionalLockEnabled = true
        scrollView.decelerationRate = .normal
        scrollView.minimumZoomScale = 0.6
        scrollView.maximumZoomScale = 2.4
        scrollView.bouncesZoom = true
        scrollView.delegate = self
        let canvas = UIView()
        canvas.backgroundColor = .clear
        scrollView.addSubview(canvas)
        self.continuousScrollView = scrollView
        self.continuousCanvasView = canvas
        view.addSubview(scrollView)
        NSLayoutConstraint.activate([
            scrollView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            scrollView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            scrollView.topAnchor.constraint(equalTo: view.topAnchor),
            scrollView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        if resetZoom {
            scrollView.zoomScale = Self.clampedZoom(plan.zoom)
        }
        updateContinuousLayout()
    }

    private func configureCollectionLayout() {
        guard let collectionView,
              let layout = collectionView.collectionViewLayout as? UICollectionViewFlowLayout else { return }
        layout.scrollDirection = vertical ? .vertical : .horizontal
        layout.minimumLineSpacing = 0
        layout.minimumInteritemSpacing = 0
        layout.sectionInset = .zero
        collectionView.isScrollEnabled = preferences.swipePageTurn
        collectionView.alwaysBounceVertical = vertical
        collectionView.alwaysBounceHorizontal = !vertical
    }

    private var restoringContinuousPosition = false

    // Image decoding must not turn a progress update into a page jump.
    nonisolated static func reflowShift(from old: [CGRect], to new: [CGRect], viewport: CGRect) -> CGFloat {
        let first = visiblePages(in: old, viewport: viewport).indices.lowerBound
        guard old.indices.contains(first), new.indices.contains(first) else { return 0 }
        return new[first].minY - old[first].minY
    }

    private func updateContinuousLayout(imageLoaded: Bool = false) {
        guard plan.flow == .continuousscroll,
              let scrollView = continuousScrollView,
              let canvas = continuousCanvasView,
              scrollView.bounds.width > 0,
              scrollView.bounds.height > 0 else { return }

        let width = min(
            max(1, CGFloat(plan.effectivePageWidth)),
            max(1, scrollView.bounds.width)
        )
        var nextFrames: [CGRect] = []
        nextFrames.reserveCapacity(pages.count)
        var offsetY: CGFloat = 0
        for pageIndex in pages.indices {
            let height = continuousPageHeight(for: pageIndex, width: width)
            nextFrames.append(CGRect(x: 0, y: offsetY, width: width, height: height))
            offsetY += height + (pageIndex + 1 < pages.count ? CGFloat(plan.pageGap) : 0)
        }
        let preserveViewport = imageLoaded && !restoringContinuousPosition
        let shift = preserveViewport ? Self.reflowShift(
            from: continuousPageFrames, to: nextFrames, viewport: continuousVisibleRect()
        ) : 0
        let previousY = scrollView.contentOffset.y
        continuousPageFrames = nextFrames
        canvas.frame = CGRect(x: 0, y: 0, width: width, height: max(1, offsetY))
        scrollView.contentSize = canvas.bounds.size
        updateContinuousContentInsets()
        if preserveViewport {
            if shift != 0 {
                scrollView.contentOffset.y = previousY + shift * scrollView.zoomScale
            }
        } else if hasPresentedInitialLocation && !scrollView.isDragging && !scrollView.isDecelerating && !scrollView.isZooming {
            scrollToContinuousDisplayIndex(currentDisplayIndex, animated: false)
        }
        updateContinuousPageViews()
        updateCurrentLocation()
        layoutChanged?()
    }

    private func resetContinuousZoomAndPosition() {
        guard let scrollView = continuousScrollView else { return }
        scrollView.setZoomScale(Self.clampedZoom(plan.zoom), animated: false)
        updateContinuousLayout()
        scrollToContinuousDisplayIndex(currentDisplayIndex, animated: false)
    }

    private func updateContinuousContentInsets() {
        guard let scrollView = continuousScrollView,
              let canvas = continuousCanvasView else { return }
        let scale = max(0.01, scrollView.zoomScale)
        let horizontal = max(0, (scrollView.bounds.width - canvas.bounds.width * scale) / 2)
        // A top-to-bottom document never vertically recenters itself when its
        // decoded content height changes. Pinching may change horizontal
        // centering, while the vertical viewport remains owned by UIScrollView.
        let nextInset = UIEdgeInsets(
            top: 0,
            left: horizontal,
            bottom: 0,
            right: horizontal
        )
        if scrollView.contentInset != nextInset {
            scrollView.contentInset = nextInset
        }
    }

    private func continuousPageHeight(for pageIndex: Int, width: CGFloat) -> CGFloat {
        let sourceSize = continuousLayoutSourceSize(for: pageIndex, width: width)
        let rendered = IosComicImageSizing.renderedSize(
            sourceSize: sourceSize,
            fit: plan.imageFit.wireValue,
            availableSize: CGSize(width: width, height: max(1, CGFloat(viewport.height)))
        )
        return max(1, rendered.height)
    }

    /// Unknown archive dimensions use a placeholder until the image decodes.
    private func continuousLayoutSourceSize(for pageIndex: Int, width: CGFloat) -> CGSize {
        if preferences.comicTrimMargins, let cropped = presentationImage(pageIndex) { return cropped.size }
        return pages[pageIndex].sourceSize
            ?? imageSizes[pageIndex]
            ?? CGSize(width: width, height: width / 0.707)
    }

    private func continuousVisibleRect() -> CGRect {
        guard let scrollView = continuousScrollView else { return .zero }
        let scale = max(0.01, scrollView.zoomScale)
        let inset = scrollView.contentInset
        return CGRect(
            x: max(0, (scrollView.contentOffset.x + inset.left) / scale),
            y: max(0, (scrollView.contentOffset.y + inset.top) / scale),
            width: scrollView.bounds.width / scale,
            height: scrollView.bounds.height / scale
        )
    }

    // Frames are contiguous in page order. Skip all pages above the viewport.
    nonisolated static func visiblePages(in frames: [CGRect], viewport: CGRect) -> (indices: Range<Int>, anchor: Int?) {
        var start = 0
        var end = frames.count
        while start < end {
            let middle = start + (end - start) / 2
            if frames[middle].maxY <= viewport.minY {
                start = middle + 1
            } else {
                end = middle
            }
        }
        var anchor: Int?
        var largest: CGFloat = 0
        while end < frames.count, frames[end].minY < viewport.maxY {
            let area = frames[end].intersection(viewport).area
            if area > largest {
                largest = area
                anchor = end
            }
            end += 1
        }
        return (start ..< end, anchor)
    }

    private func updateContinuousPageViews() {
        guard let canvas = continuousCanvasView,
              !continuousPageFrames.isEmpty else { return }
        let (visibleIndexes, anchor) = Self.visiblePages(in: continuousPageFrames, viewport: continuousVisibleRect())
        var keep = Set(visibleIndexes)
        if let anchor {
            keep.insert(anchor - 1)
            keep.insert(anchor + 1)
        }
        keep = keep.filter { continuousPageFrames.indices.contains($0) }

        for pageIndex in Array(continuousPageViews.keys) where !keep.contains(pageIndex) {
            continuousPageViews.removeValue(forKey: pageIndex)?.removeFromSuperview()
        }
        let ordered = keep.sorted()
        delivery?.present(indices: Array(keep.union(priorityPages)).map { KotlinInt(int: Int32($0)) })
        for pageIndex in [anchor].compactMap({ $0 }) + ordered.filter({ $0 != anchor }) {
            let frame = continuousPageFrames[pageIndex]
            let pageView = continuousPageViews[pageIndex] ?? {
                let pageView = IosComicContinuousPageView()
                continuousPageViews[pageIndex] = pageView
                canvas.addSubview(pageView)
                return pageView
            }()
            pageView.frame = frame
            pageView.configure(
                image: presentationImage(pageIndex),
                sourceSize: continuousLayoutSourceSize(for: pageIndex, width: frame.width),
                fit: plan.imageFit.wireValue,
                viewportHeight: max(1, CGFloat(viewport.height))
            )
            if imageCache[pageIndex] == nil, pageIndex == anchor || visibleIndexes.contains(pageIndex) || priorityReady {
                loadPage(pageIndex)
            }
        }
    }

    private func scrollToContinuousDisplayIndex(_ index: Int, animated: Bool) {
        guard let scrollView = continuousScrollView,
              let anchor = renderUnits.indices.contains(index) ? renderUnits[index].first : nil,
              continuousPageFrames.indices.contains(anchor) else { return }
        restoringContinuousPosition = pageOffset > 0 && imageCache[anchor] == nil
        let frame = continuousPageFrames[anchor]
        let extent = max(0, frame.height - continuousVisibleRect().height)
        let offset = min(extent, CGFloat(pageOffset) * frame.height)
        let y = (frame.minY + offset) * scrollView.zoomScale - scrollView.contentInset.top
        let maximum = max(-scrollView.contentInset.top, scrollView.contentSize.height - scrollView.bounds.height + scrollView.contentInset.bottom)
        scrollView.setContentOffset(
            CGPoint(x: scrollView.contentOffset.x, y: min(maximum, max(-scrollView.contentInset.top, y))),
            animated: animated
        )
    }

    private func configureGestures() {
        let press = UILongPressGestureRecognizer(target: self, action: #selector(handlePagePress(_:)))
        press.numberOfTouchesRequired = 1
        view.addGestureRecognizer(press)
        let singleTapGesture = UITapGestureRecognizer(target: self, action: #selector(handleSingleTap(_:)))
        singleTapGesture.require(toFail: press)
        let doubleTap = UITapGestureRecognizer(target: self, action: #selector(handleDoubleTap(_:)))
        doubleTap.numberOfTapsRequired = 2
        doubleTap.cancelsTouchesInView = false
        view.addGestureRecognizer(doubleTap)
        singleTapGesture.numberOfTapsRequired = 1
        singleTapGesture.cancelsTouchesInView = false
        view.addGestureRecognizer(singleTapGesture)
        menuTap.install(in: view, single: singleTapGesture, double: doubleTap, press: press) { [weak self] tap in
            guard let self, isPageTouch(tap), let session = inputOwner?.host as? IosComicReaderSession else { return nil }
            let point = tap.location(in: view)
            return session.isMenuTap(x: point.x / max(1, view.bounds.width), y: point.y / max(1, view.bounds.height)) ? session : nil
        }
    }

    @objc private func handlePagePress(_ gesture: UILongPressGestureRecognizer) {
        guard gesture.state == .began, isPageTouch(gesture) else { return }
        var selected = currentPageIndex
        if let canvas = continuousCanvasView {
            let point = gesture.location(in: canvas)
            selected = continuousPageFrames.firstIndex { $0.contains(point) } ?? selected
        } else if let collectionView,
                  let path = collectionView.indexPathForItem(at: gesture.location(in: collectionView)),
                  let cell = collectionView.cellForItem(at: path) as? IosComicImageCell {
            selected = cell.page(at: gesture) ?? selected
        }
        delegate?.comicNavigator(self, didRequest: .tools(selected))
    }

    private func isPageTouch(_ gesture: UIGestureRecognizer) -> Bool {
        var target = view.hitTest(gesture.location(in: view), with: nil)
        while let item = target {
            if item is UIControl { return false }
            target = item.superview
        }
        return true
    }

    private func guideTarget(_ gesture: UITapGestureRecognizer) -> (Int, CGPoint)? {
        if let canvas = continuousCanvasView {
            let point = gesture.location(in: canvas)
            guard let index = continuousPageFrames.firstIndex(where: { $0.contains(point) }),
                  let image = continuousPageViews[index]?.imageView else { return nil }
            return guideTarget(gesture, index: index, image: image, slice: "whole")
        }
        guard let collectionView,
              let path = collectionView.indexPathForItem(at: gesture.location(in: collectionView)),
              let cell = collectionView.cellForItem(at: path) as? IosComicImageCell,
              let index = cell.page(at: gesture), let image = cell.imageView(for: index) else { return nil }
        return guideTarget(gesture, index: index, image: image, slice: slices[path.item])
    }

    private func guideTarget(_ gesture: UITapGestureRecognizer, index: Int, image: UIImageView, slice: String) -> (Int, CGPoint)? {
        let point = gesture.location(in: image)
        guard image.bounds.contains(point) else { return nil }
        let region = sourceRegion(index, slice: slice)
        return (index, CGPoint(x: region.left + point.x / image.bounds.width * (region.right - region.left),
                               y: region.top + point.y / image.bounds.height * (region.bottom - region.top)))
    }

    @objc private func handleDoubleTap(_ gesture: UITapGestureRecognizer) {
        guard gesture.state == .ended, isPageTouch(gesture) else { return }
        menuTap.restoreForDoubleTap()
        if doubleTapGuide, let (index, point) = guideTarget(gesture) {
            delegate?.comicNavigator(self, didRequest: .guide(index, point))
        } else if let scroll = continuousScrollView, let canvas = continuousCanvasView {
            scroll.toggleComicZoom(at: gesture, in: canvas)
        } else if let collectionView,
                  let path = collectionView.indexPathForItem(at: gesture.location(in: collectionView)),
                  let cell = collectionView.cellForItem(at: path) as? IosComicImageCell {
            cell.toggleZoom(at: gesture)
        }
    }

    @objc private func handleSingleTap(_ gesture: UITapGestureRecognizer) {
        guard gesture.state == .ended, isPageTouch(gesture) else { return }
        delegate?.comicNavigator(self, didTapAt: gesture.location(in: view))
    }

    @objc private func handleKey(_ command: UIKeyCommand) {
        if inputOwner?.handleKey(command) == true { return }
        if command.input == "g" {
            delegate?.comicNavigator(self, didRequest: .jump)
            return
        }
        if command.input == UIKeyCommand.inputEscape {
            delegate?.comicNavigator(self, didRequest: .escape)
            return
        }
        guard preferences.keyboardPageTurn else { return }
        let next: Bool
        switch command.input {
        case UIKeyCommand.inputLeftArrow:
            next = preferences.physicalPageTurn(.left, for: .comic) == .next
        case UIKeyCommand.inputRightArrow:
            next = preferences.physicalPageTurn(.right, for: .comic) == .next
        case UIKeyCommand.inputUpArrow:
            next = false
        case UIKeyCommand.inputDownArrow, " ":
            next = true
        default:
            return
        }
        delegate?.comicNavigator(self, didRequest: next ? .next : .previous)
    }

    func setSinglePages(_ indices: [Int]) {
        regroup(runtime.setSinglePages(singles: indices.map { KotlinInt(int: Int32($0)) }))
    }

    private func regroup(_ updated: ErmaoShared.ComicPresentationPlan) {
        plan = updated
        rebuildRenderUnits()
        if plan.flow != .continuousscroll {
            collectionView?.reloadData()
            collectionView?.layoutIfNeeded()
            scrollToDisplayIndex(currentDisplayIndex, animated: false)
        }
        preloadPages()
        updateCurrentLocation()
        layoutChanged?()
    }

    private var reversedUnits: Bool { plan.flow == .paged && !vertical && plan.direction == .righttoleft }

    private func rebuildRenderUnits() {
        var units = plan.units
        if reversedUnits { units.reverse() }
        spreadAnchors = units.map { Int($0.anchor) }
        slices = units.map(\.slice)
        renderUnits = units.map { $0.visualPages.map { Int($0.intValue) } }
        displayIndices = Array(repeating: 0, count: pages.count)
        for (display, indices) in renderUnits.enumerated() {
            for index in indices { displayIndices[index] = display }
        }
        updateDisplayIndex()
    }

    private func updateDisplayIndex() {
        currentDisplayIndex = reversedUnits ? renderUnits.count - 1 - Int(plan.unitIndex) : Int(plan.unitIndex)
        trimImageCache()
    }

    private func displayIndex(containing pageIndex: Int) -> Int {
        displayIndices.indices.contains(pageIndex) ? displayIndices[pageIndex] : 0
    }

    private func displayPageIndices(at displayIndex: Int) -> [Int] {
        guard renderUnits.indices.contains(displayIndex) else { return [] }
        return renderUnits[displayIndex]
    }

    private func presentInitialLocationIfNeeded() {
        guard !hasPresentedInitialLocation, isViewLoaded, view.bounds.width > 0 else { return }
        hasPresentedInitialLocation = true
        scrollToDisplayIndex(currentDisplayIndex, animated: false)
        preloadPages()
    }

    @discardableResult
    private func applyNavigationResult(
        _ result: ErmaoShared.ComicNavigationResult,
        animated: Bool,
        followsViewport: Bool = false,
        offset: Double = 0
    ) -> Bool {
        let nextOffset = result.plan.flow == .continuousscroll ? min(1, max(0, offset)) : 0
        let offsetChanged = abs(nextOffset - pageOffset) > 0.000001
        pageOffset = nextOffset
        let layoutChanged = plan.spreadMode != result.plan.spreadMode
            || plan.pairingPolicy != result.plan.pairingPolicy || plan.direction != result.plan.direction
        let oldDisplayIndex = currentDisplayIndex
        plan = result.plan
        currentPageIndex = Int(plan.currentPageIndex)
        if let originalIndex, !priorityPages.contains(originalIndex) {
            self.originalIndex = nil
            temporaryImage = nil
            treatedImages[originalIndex] = nil
            if let image = imageCache[originalIndex] { apply(image: image, toPage: originalIndex) }
        }
        if layoutChanged { rebuildRenderUnits() } else { updateDisplayIndex() }
        if isViewLoaded {
            if plan.flow == .continuousscroll {
                if !followsViewport, currentDisplayIndex != oldDisplayIndex || offsetChanged {
                    scrollToDisplayIndex(currentDisplayIndex, animated: animated && plan.animatePageTurn)
                }
            } else if let collectionView {
                if layoutChanged { collectionView.reloadData() }
                collectionView.layoutIfNeeded()
                if !followsViewport, currentDisplayIndex != oldDisplayIndex {
                    scrollToDisplayIndex(currentDisplayIndex, animated: animated && plan.animatePageTurn)
                }
            }
            preloadPages()
        }
        updateCurrentLocation()
        if result.moved || offsetChanged, let currentLocation {
            delegate?.comicNavigator(self, locationDidChange: currentLocation)
        }
        return result.outcome == .moved || result.outcome == .noop
    }

    private func scrollToDisplayIndex(_ index: Int, animated: Bool) {
        guard isViewLoaded, renderUnits.indices.contains(index) else { return }
        if plan.flow == .continuousscroll {
            scrollToContinuousDisplayIndex(index, animated: animated)
            return
        }
        let path = IndexPath(item: index, section: 0)
        collectionView?.layoutIfNeeded()
        collectionView?.scrollToItem(at: path, at: vertical ? .centeredVertically : .centeredHorizontally, animated: animated)
    }

    private func updateCurrentLocation() {
        currentPageIndex = Int(plan.currentPageIndex)
        guard pages.indices.contains(currentPageIndex),
              let mediaType = MediaType(pages[currentPageIndex].mediaType),
              let href = AnyURL(string: pages[currentPageIndex].resourceHref)
        else {
            currentLocation = nil
            return
        }
        currentLocation = Locator(
            href: href,
            mediaType: mediaType,
            title: pages[currentPageIndex].title ?? String(currentPageIndex + 1),
            locations: Locator.Locations(
                progression: pageOffset,
                totalProgression: currentProgress,
                position: currentPageIndex + 1,
                otherLocations: pageLookup.chapterLocation(for: pages[currentPageIndex])
            )
        )
    }

    func stopPageRequests() {
        requestsStopped = true
        cancelLoads()
    }

    private func showRetry(_ index: Int) {
        if let page = continuousPageViews[index] { installRetry(in: page, index: index) }
        for case let cell as IosComicImageCell in collectionView?.visibleCells ?? [] {
            guard cell.pageIndices.contains(index) else { continue }
            installRetry(in: cell.contentView, index: index, slots: cell.pageIndices)
        }
    }

    private func installRetry(in host: UIView, index: Int, slots: [Int] = []) {
        guard !host.subviews.contains(where: { ($0 as? ComicRetryButton)?.pageIndex == index }) else { return }
        let button = ComicRetryButton(type: .system)
        button.pageIndex = index
        let title = String(format: String(localized: "reader.comic.retry"), locale: .current, index + 1)
        var style = UIButton.Configuration.tinted()
        style.title = title
        style.subtitle = String(localized: "reader.comic.load.failed")
        style.titleAlignment = .center
        button.configuration = style
        let copy = ComicRetryButton(type: .system)
        copy.pageIndex = index
        copy.setTitle(String(localized: "reader.comic.copy.issue"), for: .normal)
        copy.titleLabel?.adjustsFontSizeToFitWidth = true
        copy.translatesAutoresizingMaskIntoConstraints = false
        copy.addAction(UIAction { [weak self, weak copy] _ in
            guard let self else { return }
            UIPasteboard.general.string = String(format: String(localized: "reader.comic.issue.details"), locale: .current,
                bookTitle, volumeTitle, index + 1, issueTypes[index] ?? "COMIC_PAGE_DECODE_FAILED")
            copy?.setTitle(String(localized: "reader.comic.copy.issue.done"), for: .normal)
        }, for: .touchUpInside)
        host.addSubview(copy)
        button.accessibilityIdentifier = "reader.comic.retry.\(index)"
        button.addAction(UIAction { [weak self, weak button, weak copy] _ in
            copy?.removeFromSuperview()
            button?.removeFromSuperview()
            self?.failedPages.remove(index)
            self?.loadPage(index)
        }, for: .touchUpInside)
        button.translatesAutoresizingMaskIntoConstraints = false
        host.addSubview(button)
        let fraction = CGFloat((slots.firstIndex(of: index) ?? 0) * 2 + 1) / CGFloat(max(1, slots.count))
        NSLayoutConstraint.activate([
            NSLayoutConstraint(item: button, attribute: .centerX, relatedBy: .equal,
                               toItem: host, attribute: .centerX, multiplier: fraction, constant: 0),
            button.centerYAnchor.constraint(equalTo: host.centerYAnchor, constant: -22),
            copy.centerXAnchor.constraint(equalTo: button.centerXAnchor),
            copy.topAnchor.constraint(equalTo: button.bottomAnchor),
            copy.heightAnchor.constraint(greaterThanOrEqualToConstant: 44),
            copy.widthAnchor.constraint(lessThanOrEqualTo: host.widthAnchor, multiplier: 0.95 / CGFloat(max(1, slots.count))),
            button.heightAnchor.constraint(greaterThanOrEqualToConstant: 44),
            button.widthAnchor.constraint(lessThanOrEqualTo: host.widthAnchor, multiplier: 0.95 / CGFloat(max(1, slots.count)))
        ])
    }

    private func loadPage(_ pageIndex: Int) {
        guard !requestsStopped, pages.indices.contains(pageIndex), loadTasks[pageIndex] == nil else { return }
        guard imageCache[pageIndex] == nil else { return }
        if failedPages.contains(pageIndex) {
            showRetry(pageIndex)
            return
        }
        let visible = priorityPages.contains(pageIndex)
        if plan.flow == .paged, !visible && !priorityReady { return }
        let generation = loadGeneration
        loadTasks[pageIndex] = Task(priority: visible ? .userInitiated : .utility) { [weak self] in
            do {
                guard let self else { return }
                let image = try await self.readPageImage(pageIndex)
                guard !Task.isCancelled, self.loadGeneration == generation else { return }
                if self.preferences.comicTrimMargins {
                    let region = await Self.detectMargins(image)
                    guard !Task.isCancelled, self.loadGeneration == generation else { return }
                    self.regions[pageIndex] = region
                }
                self.rememberImage(image, pageIndex: pageIndex)
                if self.loadGeneration == generation { self.loadTasks[pageIndex] = nil }
                self.trimImageCache()
                self.apply(image: image, toPage: pageIndex)
                if self.priorityPages.contains(pageIndex) { self.preloadPages() }
            } catch {
                guard let self, !Task.isCancelled, self.loadGeneration == generation else { return }
                self.loadTasks[pageIndex] = nil
                self.failedPages.insert(pageIndex)
                self.issueTypes[pageIndex] = error is IosComicNavigatorError
                    ? "COMIC_PAGE_DECODE_FAILED" : ((error as? IosReaderFailure)?.code.rawValue ?? "COMIC_PAGE_LOAD_FAILED")
                self.showRetry(pageIndex)
                if self.priorityPages.contains(pageIndex) { self.preloadPages() }
            }
        }
    }

    func preview(_ pageIndex: Int, remote: Data? = nil) async throws -> UIImage {
        if let remote {
            return try await Self.decode(remote, maximumPixelSize: 480, href: pages[pageIndex].resourceHref)
        }
        return try await readPageImage(pageIndex, preview: true)
    }

    func readPageData(_ pageIndex: Int) async throws -> Data {
        guard pages.indices.contains(pageIndex) else {
            throw IosComicNavigatorError.resourceMissing("pages/\(pageIndex)")
        }
        let page = pages[pageIndex]
        guard let href = AnyURL(string: page.imageHref ?? page.resourceHref),
              let link = publication.linkWithHREF(href),
              let resource = publication.get(link)
        else { throw IosComicNavigatorError.resourceMissing(page.resourceHref) }
        return try await IosComicResourceBox(resource).resource.read().get()
    }

    private func readPageImage(_ pageIndex: Int, preview: Bool = false) async throws -> UIImage {
        try await decodePageData(readPageData(pageIndex), index: pageIndex, preview: preview)
    }

    func showOriginal(data: Data, index: Int) async throws -> Bool {
        let image = try await decodePageData(data, index: index)
        guard !Task.isCancelled, !requestsStopped, priorityPages.contains(index) || continuousPageViews[index] != nil else { return false }
        originalIndex = index
        temporaryImage = image
        treatedImages[index] = nil
        apply(image: image, toPage: index)
        return true
    }

    func decodePageData(_ data: Data, index: Int, preview: Bool = false) async throws -> UIImage {
        let page = pages[index]
        let logicalMaximum = max(plan.decodeMaxWidth, plan.decodeMaxHeight)
        let maximumPixelSize = min(8_192, max(1, Int(Double(logicalMaximum) * UIScreen.main.scale * 2.4)))
        return try await Self.decode(data, maximumPixelSize: preview ? 480 : maximumPixelSize, href: page.resourceHref)
    }

    nonisolated private static func decode(_ data: Data, maximumPixelSize: Int, href: String) async throws -> UIImage {
        try Task.checkCancellation()
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceShouldCacheImmediately: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: maximumPixelSize,
              ] as CFDictionary)
        else { throw IosComicNavigatorError.imageDecodeFailed(href) }
        return UIImage(cgImage: image)
    }

    private func rememberImage(_ image: UIImage, pageIndex: Int) {
        imageCache[pageIndex] = image
        treatedImages[pageIndex] = nil
        issueTypes[pageIndex] = nil
        imageSizes[pageIndex] = image.size
        guard image.size.width > image.size.height else { return }
        let grouped = runtime.recordWidePage(pageIndex: Int32(pageIndex))
        if grouped !== plan { regroup(grouped) }
    }

    nonisolated private static func detectMargins(_ image: UIImage) async -> ErmaoShared.ComicPageRegion? {
        guard let (bytes, width, height) = luminance(image) else { return nil }
        return ErmaoShared.ComicPageRegion.companion.detect(gray: bytes, width: width, height: height)
    }

    nonisolated private static func luminance(_ image: UIImage) -> (KotlinByteArray, Int32, Int32)? {
        guard let source = image.cgImage else { return nil }
        let edge = Int(ErmaoShared.ComicPageRegion.companion.SAMPLE_EDGE)
        let width = min(edge, source.width)
        let height = min(edge, source.height)
        guard let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8,
                                      bytesPerRow: width, space: CGColorSpaceCreateDeviceGray(),
                                      bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return nil }
        let rect = CGRect(x: 0, y: 0, width: width, height: height)
        context.setFillColor(gray: 1, alpha: 1)
        context.fill(rect)
        context.draw(source, in: rect)
        guard let pixels = context.data else { return nil }
        guard let bytes = try? IosBinaryData.shared.bytes(data: Data(bytes: pixels, count: width * height)) else { return nil }
        return (bytes, Int32(width), Int32(height))
    }

    nonisolated private static func detectPanels(
        _ image: UIImage, rtl: Bool, wideMode: String, viewportSize: CGSize
    ) async -> [CGRect] {
        guard let (bytes, width, height) = luminance(image) else { return [CGRect(x: 0, y: 0, width: 1, height: 1)] }
        // Luminance is sampled into a square. Preserve the source aspect and explicit spread order.
        let spreadRtl = image.size.width > image.size.height
            ? KotlinBoolean(bool: wideMode == "whole" ? rtl : wideMode == "rtl") : nil
        let ratio = viewportSize.width * image.size.height / max(1, viewportSize.height * image.size.width)
        return ErmaoShared.ComicPageRegion.companion.panels(
            gray: bytes, width: width, height: height, rtl: rtl, spreadRtl: spreadRtl, viewportToPage: ratio
        ).map {
            CGRect(x: $0.left, y: $0.top, width: $0.right - $0.left, height: $0.bottom - $0.top)
        }
    }

    func guidedImage(at index: Int, viewportSize: CGSize? = nil) async -> (UIImage, [CGRect])? {
        // Join the navigator's bounded page request, including its normal retry and authorization path.
        guard pages.indices.contains(index), !requestsStopped else { return nil }
        loadPage(index)
        await loadTasks[index]?.value
        guard !Task.isCancelled, let image = index == originalIndex ? temporaryImage : imageCache[index] else { return nil }
        let panels = await Self.detectPanels(image, rtl: preferences.comicDirection == .rtl,
                                             wideMode: preferences.comicWidePageMode,
                                             viewportSize: viewportSize ?? view.bounds.size)
        guard !Task.isCancelled, !requestsStopped else { return nil }
        return (treated(image, cacheKey: nil), panels)
    }

    private func sourceRegion(_ index: Int, slice: String) -> ErmaoShared.ComicPageRegion {
        let full = ErmaoShared.ComicPageRegion.companion.Full
        return (preferences.comicTrimMargins ? regions[index] ?? full : full).slice(side: slice)
    }

    private func presentationImage(_ index: Int, slice: String = "whole") -> UIImage? {
        guard let image = index == originalIndex ? temporaryImage : imageCache[index] else { return nil }
        if slice == "whole", let cached = treatedImages[index] { return cached }
        guard let source = image.cgImage else { return image }
        guard preferences.comicTrimMargins || slice != "whole" else { return treated(image, cacheKey: index) }
        let region = sourceRegion(index, slice: slice)
        let rect = region.pixelRect(in: source)
        guard let part = source.cropping(to: rect) else { return image }
        let content = UIImage(cgImage: part, scale: image.scale, orientation: image.imageOrientation)
        return treated(content, cacheKey: slice == "whole" ? index : nil)
    }

    private func treated(_ image: UIImage, cacheKey: Int?) -> UIImage {
        let treatment = ErmaoShared.ComicImageTreatment(preferences: Self.sharedComicPreferences(preferences))
        guard !treatment.identity, let source = image.cgImage else { return image }
        var output = CIImage(cgImage: source)
        let extent = output.extent
        // A lazy Core Image recipe keeps the unmodified Readium source available for sharing.
        for sharpen in [false, true] where sharpen ? treatment.sharpen : treatment.descreen {
            let weights = ErmaoShared.ComicImageTreatment.companion.kernel(sharpen: sharpen)
            let divisor = CGFloat(ErmaoShared.ComicImageTreatment.companion.divisor(sharpen: sharpen))
            let values = (0..<9).map { CGFloat(weights.get(index: Int32($0))) / divisor }
            output = output.clampedToExtent().applyingFilter("CIConvolutionRGB3X3",
                parameters: ["inputWeights": CIVector(values: values, count: 9), "inputBias": 0]).cropped(to: extent)
        }
        let bias = CGFloat(treatment.offset)
        output = output.applyingFilter("CIColorMatrix", parameters: [
            "inputRVector": CIVector(x: CGFloat(treatment.red), y: 0, z: 0, w: 0),
            "inputGVector": CIVector(x: 0, y: CGFloat(treatment.green), z: 0, w: 0),
            "inputBVector": CIVector(x: 0, y: 0, z: CGFloat(treatment.blue), w: 0),
            "inputBiasVector": CIVector(x: bias, y: bias, z: bias, w: 0)
        ])
        let result = UIImage(ciImage: output, scale: image.scale, orientation: image.imageOrientation)
        if let cacheKey { treatedImages[cacheKey] = result }
        return result
    }

    private func trimImageCache() {
        var allowed = Set(plan.cachePageIndices.map { Int($0.intValue) })
        if plan.flow == .continuousscroll {
            // During a fast fling the visible window can move ahead of the
            // last settled shared anchor. Keep only that mounted window in
            // addition to the shared cache plan so a just-decoded visible page
            // is not evicted before scrolling settles.
            allowed.formUnion(continuousPageViews.keys)
        }
        delivery?.present(indices: allowed.map { KotlinInt(int: Int32($0)) })
        issueTypes = issueTypes.filter { allowed.contains($0.key) }
        treatedImages = treatedImages.filter { allowed.contains($0.key) }
        failedPages.formIntersection(allowed)
        let staleTaskIndexes = loadTasks.keys.filter { !allowed.contains($0) }
        for pageIndex in staleTaskIndexes {
            loadTasks.removeValue(forKey: pageIndex)?.cancel()
        }
        imageCache = imageCache.filter { allowed.contains($0.key) }
        // Keep measured dimensions after bitmap eviction so earlier pages retain their height.
        regions = regions.filter { allowed.contains($0.key) }
    }

    private func cancelLoads() {
        loadGeneration &+= 1
        failedPages.removeAll()
        loadTasks.values.forEach { $0.cancel() }
        loadTasks.removeAll()
    }

    private func preloadPages() {
        guard isViewLoaded else { return }
        trimImageCache()
        for pageIndex in priorityPages { loadPage(pageIndex) }
        if plan.flow == .continuousscroll { updateContinuousPageViews() }
        guard priorityReady else { return }
        for pageIndex in plan.preloadPageIndices.map({ Int($0.intValue) }) {
            loadPage(pageIndex)
        }
    }

    private func apply(image: UIImage, toPage pageIndex: Int) {
        if plan.flow == .continuousscroll {
            if continuousPageFrames.indices.contains(pageIndex) {
                let frame = continuousPageFrames[pageIndex]
                if frame.height == continuousPageHeight(for: pageIndex, width: frame.width) {
                    continuousPageViews[pageIndex]?.configure(
                        image: presentationImage(pageIndex),
                        sourceSize: continuousLayoutSourceSize(for: pageIndex, width: frame.width),
                        fit: plan.imageFit.wireValue,
                        viewportHeight: max(1, CGFloat(viewport.height))
                    )
                    return
                }
            }
            // Only a newly discovered page height requires reflow of the document.
            updateContinuousLayout(imageLoaded: true)
            return
        }
        for case let cell as IosComicImageCell in collectionView?.visibleCells ?? [] {
            guard let offset = cell.pageIndices.firstIndex(of: pageIndex) else { continue }
            guard let display = collectionView?.indexPath(for: cell)?.item, slices.indices.contains(display) else { continue }
            cell.setImage(presentationImage(pageIndex, slice: slices[display]) ?? image, at: offset)
        }
    }

    func scrollAutomatically(distance: CGFloat) -> Bool {
        guard let scroll = continuousScrollView else { return false }
        let end = scroll.contentSize.height + scroll.contentInset.bottom - scroll.bounds.height
        guard end > scroll.contentOffset.y else { return false }
        restoringContinuousPosition = false
        scroll.setContentOffset(CGPoint(x: scroll.contentOffset.x, y: min(end, scroll.contentOffset.y + distance)), animated: false)
        updateCurrentPageFromVisibleItems()
        return true
    }

    func captureContinuousPosition() {
        guard let scroll = continuousScrollView, scroll.isDragging || scroll.isDecelerating else { return }
        updateCurrentPageFromVisibleItems()
    }

    private func updateCurrentPageFromVisibleItems() {
        // The initial layout can report the old viewport while a bookmark jump is in progress.
        guard hasPresentedInitialLocation, !isApplyingPreferences else { return }
        if plan.flow == .continuousscroll {
            guard let visiblePage = Self.visiblePages(in: continuousPageFrames, viewport: continuousVisibleRect()).anchor else { return }
            let displayIndex = displayIndex(containing: visiblePage)
            guard spreadAnchors.indices.contains(displayIndex) else { return }
            let rect = continuousVisibleRect()
            let frame = continuousPageFrames[visiblePage]
            let position = ErmaoShared.ComicScrollPosition(
                offset: Double(rect.minY - frame.minY), height: Double(frame.height), viewport: Double(rect.height)
            )
            guard displayIndex != currentDisplayIndex || abs(pageOffset - position.withinPage) > 0.000001 else { return }
            _ = applyNavigationResult(
                runtime.navigateToUnit(unitIndex: Int32(displayIndex)),
                animated: false, followsViewport: true, offset: position.withinPage
            )
            return
        }
        guard let collectionView,
              let indexPath = closestVisibleIndexPath(in: collectionView)
        else { return }
        let displayIndex = indexPath.item
        guard spreadAnchors.indices.contains(displayIndex) else { return }
        let unit = reversedUnits ? renderUnits.count - 1 - displayIndex : displayIndex
        guard unit != Int(plan.unitIndex) else { return }
        _ = applyNavigationResult(
            runtime.navigateToUnit(unitIndex: Int32(unit)),
            animated: false, followsViewport: true
        )
    }

    private func closestVisibleIndexPath(in collectionView: UICollectionView) -> IndexPath? {
        let visible = collectionView.indexPathsForVisibleItems
        guard !visible.isEmpty else { return nil }
        let viewportCenter = vertical ? collectionView.bounds.midY : collectionView.bounds.midX
        func center(_ path: IndexPath) -> CGFloat {
            guard let point = collectionView.layoutAttributesForItem(at: path)?.center else { return .greatestFiniteMagnitude }
            return vertical ? point.y : point.x
        }
        return visible.min { lhs, rhs in
            let l = center(lhs)
            let r = center(rhs)
            return abs(l - viewportCenter) < abs(r - viewportCenter)
        }
    }

    private static func initialViewport() -> ErmaoShared.ComicViewport {
        viewport(for: UIScreen.main.bounds.size)
    }

    private static func clampedZoom(_ value: Double) -> CGFloat {
        CGFloat(min(2.4, max(0.6, value)))
    }

    private static func viewport(for size: CGSize) -> ErmaoShared.ComicViewport {
        ErmaoShared.ComicViewport(
            width: Int32(max(1, Int(size.width.rounded()))),
            height: Int32(max(1, Int(size.height.rounded()))),
            wide: size.width > 640
        )
    }

    /// Converts the native persistence model at the platform boundary. The
    /// shared ReaderComicPreferences remains the only owner of comic rules.
    private static func sharedComicPreferences(
        _ preferences: IosReaderPreferences
    ) -> ErmaoShared.ReaderComicPreferences {
        let direction = ErmaoShared.ReaderComicDirection.entries.first {
            $0.wireValue == preferences.comicDirection.rawValue
        } ?? .lefttoright
        let spread = ErmaoShared.ReaderComicSpreadMode.entries.first {
            $0.wireValue == preferences.comicSpread.rawValue
        } ?? .single
        let flowWireValue = preferences.comicFlow == .scrolled ? "scrolled" : "paginated"
        let flow = ErmaoShared.ReaderReadingMode.entries.first {
            $0.wireValue == flowWireValue
        } ?? .paged
        let fit = ErmaoShared.ReaderComicImageFit.entries.first {
            $0.wireValue == preferences.comicImageFit
        } ?? .width
        let variant = ErmaoShared.ReaderComicImageVariant.entries.first {
            $0.wireValue == preferences.comicImageVariant
        } ?? .original
        let animation = ErmaoShared.ReaderPageTurnAnimation.entries.first {
            $0.wireValue == preferences.comicPageTurnAnimation
        } ?? .slide
        return ErmaoShared.ReaderComicPreferences(
            direction: direction,
            spreadMode: spread,
            pageTurnAnimation: animation,
            imageFit: fit,
            imageVariant: variant,
            zoom: preferences.comicZoom,
            pageWidth: Int32(preferences.comicPageWidth),
            flow: flow,
            coverSingle: preferences.comicCoverSingle,
            pageGap: Int32(preferences.comicPageGap),
            widePageMode: ErmaoShared.ReaderComicWidePageMode.entries.first { $0.wireValue == preferences.comicWidePageMode } ?? .whole,
            trimMargins: preferences.comicTrimMargins,
            verticalPaging: preferences.comicVerticalPaging,
            stripInset: Int32(preferences.comicStripInset),
            stripGap: Int32(preferences.comicStripGap),
            tapLayout: ErmaoShared.ReaderComicTapLayout.entries.first { $0.wireValue == preferences.comicTapLayout } ?? .edges,
            turnSeconds: Int32(preferences.comicTurnSeconds),
            scrollSpeed: Int32(preferences.comicScrollSpeed),
            brightness: Int32(preferences.comicBrightness),
            contrast: Int32(preferences.comicContrast),
            whiteBalance: preferences.comicWhiteBalance,
            sharpen: preferences.comicSharpen,
            descreen: preferences.comicDescreen,
            skipRead: preferences.comicSkipRead,
            skipDuplicates: preferences.comicSkipDuplicates,
            flashOnTurn: false
        )
    }
}

extension IosComicNavigatorViewController: UICollectionViewDataSource {
    func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        renderUnits.count
    }

    func collectionView(_ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath) -> UICollectionViewCell {
        let cell = collectionView.dequeueReusableCell(withReuseIdentifier: reuseIdentifier, for: indexPath)
        guard let comicCell = cell as? IosComicImageCell else { return cell }
        comicCell.prioritizePan(over: collectionView.panGestureRecognizer, vertical: vertical)
        let indices = displayPageIndices(at: indexPath.item)
        let images = indices.map { presentationImage($0, slice: slices[indexPath.item]) }
        comicCell.configure(
            pageIndices: indices,
            images: images,
            imageSizes: indices.map { pageIndex in
                imageSizes[pageIndex] ?? pages[pageIndex].width.flatMap { width in
                    pages[pageIndex].height.map { height in CGSize(width: CGFloat(width), height: CGFloat(height)) }
                }
            },
            fit: plan.imageFit.wireValue,
            zoom: CGFloat(plan.zoom),
            gap: CGFloat(plan.pageGap),
            effectivePageWidth: CGFloat(plan.effectivePageWidth)
        )
        return comicCell
    }
}

extension IosComicNavigatorViewController: UICollectionViewDelegate {
    func collectionView(_ collectionView: UICollectionView, willDisplay cell: UICollectionViewCell, forItemAt indexPath: IndexPath) {
        guard let comicCell = cell as? IosComicImageCell else { return }
        // UIKit may prepare a cell offscreen, then finish preloading its pages before
        // the cell joins visibleCells. Bind the latest images at the display boundary.
        for (offset, pageIndex) in comicCell.pageIndices.enumerated() {
            if let image = presentationImage(pageIndex, slice: slices[indexPath.item]) {
                comicCell.setImage(image, at: offset)
            } else if failedPages.contains(pageIndex) {
                installRetry(in: comicCell.contentView, index: pageIndex, slots: comicCell.pageIndices)
            } else {
                loadPage(pageIndex)
            }
        }
    }
}

extension IosComicNavigatorViewController: UIScrollViewDelegate {
    func viewForZooming(in scrollView: UIScrollView) -> UIView? {
        guard scrollView === continuousScrollView else { return nil }
        return continuousCanvasView
    }

    func scrollViewDidScroll(_ scrollView: UIScrollView) {
        guard scrollView === continuousScrollView else { return }
        updateContinuousPageViews()
    }

    func scrollViewDidZoom(_ scrollView: UIScrollView) {
        guard scrollView === continuousScrollView else { return }
        updateContinuousContentInsets()
        updateContinuousPageViews()
    }

    func scrollViewDidEndZooming(_ scrollView: UIScrollView, with view: UIView?, atScale scale: CGFloat) {
        if scrollView === continuousScrollView { updateCurrentPageFromVisibleItems() }
    }

    func scrollViewDidEndDecelerating(_ scrollView: UIScrollView) {
        updateCurrentPageFromVisibleItems()
    }

    func scrollViewDidEndScrollingAnimation(_ scrollView: UIScrollView) {
        updateCurrentPageFromVisibleItems()
    }

    func scrollViewWillBeginDragging(_ scrollView: UIScrollView) {
        if scrollView === continuousScrollView { restoringContinuousPosition = false }
        dragEdges = (false, false)
        guard scrollView === collectionView || scrollView === continuousScrollView,
              scrollView.panGestureRecognizer.numberOfTouches == 1, !scrollView.isZooming else { return }
        dragStarted = CACurrentMediaTime()
        dragEdges = (atVolumeEdge(forward: false), atVolumeEdge(forward: true))
    }

    func scrollViewWillBeginZooming(_ scrollView: UIScrollView, with view: UIView?) {
        dragEdges = (false, false)
    }

    func scrollViewDidEndDragging(_ scrollView: UIScrollView, willDecelerate decelerate: Bool) {
        defer { dragEdges = (false, false) }
        let delta = scrollView.panGestureRecognizer.translation(in: scrollView)
        let down = vertical || scrollView === continuousScrollView
        if let direction = ErmaoShared.ReaderVolumeSwipe.shared.direction(
            along: Double(down ? delta.y : delta.x), across: Double(down ? delta.x : delta.y),
            elapsedMs: (CACurrentMediaTime() - dragStarted) * 1000, rtl: reversedUnits
        ) {
            let forward = direction == .next
            if forward ? dragEdges.next : dragEdges.previous,
               atVolumeEdge(forward: forward), turnVolume?(forward) == true { return }
        }
        if !decelerate { updateCurrentPageFromVisibleItems() }
    }

}

/// Readium resources are safe to read concurrently, but the SDK's legacy
/// protocol is not annotated Sendable. This wrapper keeps that adapter detail
/// at the native byte-source boundary without copying or re-parsing content.
final class IosComicResourceBox: @unchecked Sendable {
    let resource: any ReadiumShared.Resource

    init(_ resource: any ReadiumShared.Resource) {
        self.resource = resource
    }
}

private extension CGRect {
    var area: CGFloat { guard !isNull else { return 0 }; return max(0, width) * max(0, height) }
}

private extension IosCbzPage {
    var sourceSize: CGSize? {
        guard let width, let height, width > 0, height > 0 else { return nil }
        return CGSize(width: width, height: height)
    }
}

/// Native image fitting is a renderer concern; all reader policy values still
/// come from the shared ComicPresentationPlan. This helper is used by both
/// paged cells and the continuous lazy page views so their geometry agrees.
private enum IosComicImageSizing {
    static func renderedSize(
        sourceSize: CGSize,
        fit: String,
        availableSize: CGSize
    ) -> CGSize {
        let sourceWidth = max(1, sourceSize.width)
        let sourceHeight = max(1, sourceSize.height)
        let availableWidth = max(1, availableSize.width)
        let availableHeight = max(1, availableSize.height)
        let ratio = sourceWidth / sourceHeight
        switch fit {
        case "height":
            return CGSize(width: availableHeight * ratio, height: availableHeight)
        case "contain":
            let scale = min(availableWidth / sourceWidth, availableHeight / sourceHeight)
            return CGSize(width: max(1, sourceWidth * scale), height: max(1, sourceHeight * scale))
        case "original":
            // Original is shrink-only: a small source must never be silently
            // upscaled merely because the viewport is larger.
            let scale = min(1, availableWidth / sourceWidth, availableHeight / sourceHeight)
            return CGSize(width: max(1, sourceWidth * scale), height: max(1, sourceHeight * scale))
        default:
            return CGSize(width: availableWidth, height: availableWidth / ratio)
        }
    }
}

/// A single page view used only while it is in the continuous ±1 window.
/// The UIScrollView/canvas above it owns all scrolling and zooming.
private final class IosComicContinuousPageView: UIView {
    fileprivate let imageView = UIImageView()
    private var image: UIImage?
    private var sourceSize: CGSize?
    private var fit = "width"
    private var viewportHeight: CGFloat = 1

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        clipsToBounds = false
        imageView.backgroundColor = .clear
        imageView.contentMode = .scaleAspectFit
        imageView.clipsToBounds = false
        addSubview(imageView)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    func configure(image: UIImage?, sourceSize: CGSize?, fit: String, viewportHeight: CGFloat) {
        self.image = image
        self.sourceSize = sourceSize
        self.fit = fit
        self.viewportHeight = max(1, viewportHeight)
        imageView.image = image
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let source = sourceSize ?? image?.size ?? CGSize(width: bounds.width, height: bounds.height)
        let size = IosComicImageSizing.renderedSize(
            sourceSize: source,
            fit: fit,
            availableSize: CGSize(width: bounds.width, height: viewportHeight)
        )
        imageView.frame = CGRect(
            x: (bounds.width - size.width) / 2,
            y: (bounds.height - size.height) / 2,
            width: size.width,
            height: size.height
        )
    }
}

private final class ComicRetryButton: UIButton {
    var pageIndex = 0
}

private extension UIScrollView {
    func toggleComicZoom(at gesture: UITapGestureRecognizer, in content: UIView) {
        let scale: CGFloat = zoomScale > 1 ? 1 : 2
        let focus = gesture.location(in: content)
        let touch = gesture.location(in: self)
        let area = CGRect(
            x: focus.x - (touch.x - bounds.minX) / scale,
            y: focus.y - (touch.y - bounds.minY) / scale,
            width: bounds.width / scale, height: bounds.height / scale
        )
        zoom(to: area, animated: !UIAccessibility.isReduceMotionEnabled)
    }
}

private final class ComicPageScrollView: UIScrollView {
    var verticalPaging = false
    override func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        if gestureRecognizer === panGestureRecognizer, panGestureRecognizer.numberOfTouches == 1, !isZooming {
            let velocity = panGestureRecognizer.velocity(in: self)
            let atLeft = verticalPaging ? contentOffset.y <= 1 - adjustedContentInset.top
                : contentOffset.x <= 1 - adjustedContentInset.left
            let atRight = verticalPaging ? contentOffset.y + bounds.height >= contentSize.height + adjustedContentInset.bottom - 1
                : contentOffset.x + bounds.width >= contentSize.width + adjustedContentInset.right - 1
            if ErmaoShared.ComicEdgePan.shared.outward(
                dx: Double(verticalPaging ? velocity.y : velocity.x), dy: Double(verticalPaging ? velocity.x : velocity.y),
                atLeft: atLeft, atRight: atRight
            ) { return false }
        }
        return super.gestureRecognizerShouldBegin(gestureRecognizer)
    }
}

private final class IosComicImageCell: UICollectionViewCell, UIScrollViewDelegate {
    private let scrollView = ComicPageScrollView()
    private weak var pager: UIPanGestureRecognizer?

    func imageView(for index: Int) -> UIImageView? {
        pageIndices.firstIndex(of: index).map { imageViews[$0] }
    }

    func page(at gesture: UIGestureRecognizer) -> Int? {
        guard let slot = imageViews.firstIndex(where: { $0.bounds.contains(gesture.location(in: $0)) }),
              pageIndices.indices.contains(slot) else { return nil }
        return pageIndices[slot]
    }

    func prioritizePan(over gesture: UIPanGestureRecognizer, vertical: Bool) {
        scrollView.verticalPaging = vertical
        guard gesture !== pager else { return }
        pager = gesture
        gesture.require(toFail: scrollView.panGestureRecognizer)
    }

    func toggleZoom(at gesture: UITapGestureRecognizer) {
        scrollView.toggleComicZoom(at: gesture, in: zoomContentView)
    }

    private let zoomContentView = UIView()
    private var imageViews: [UIImageView] = []
    private var images: [UIImage?] = []
    private var imageSizes: [CGSize?] = []
    private var fit = "width"
    private var configuredZoom: CGFloat = 1
    private var shouldApplyConfiguredZoom = true
    private var pageGap: CGFloat = 0
    private var effectivePageWidth: CGFloat = 600
    private(set) var pageIndices: [Int] = []

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        contentView.backgroundColor = .clear
        scrollView.delegate = self
        scrollView.contentInsetAdjustmentBehavior = .never
        scrollView.isDirectionalLockEnabled = true
        scrollView.bounces = false
        scrollView.minimumZoomScale = 0.6
        scrollView.maximumZoomScale = 2.4
        scrollView.showsVerticalScrollIndicator = false
        scrollView.showsHorizontalScrollIndicator = false
        scrollView.backgroundColor = .clear
        zoomContentView.backgroundColor = .clear
        scrollView.addSubview(zoomContentView)
        contentView.addSubview(scrollView)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    override func prepareForReuse() {
        super.prepareForReuse()
        contentView.subviews.compactMap { $0 as? ComicRetryButton }.forEach { $0.removeFromSuperview() }
        pageIndices = []
        images = []
        imageSizes = []
        imageViews.forEach { $0.removeFromSuperview() }
        imageViews.removeAll()
        scrollView.setZoomScale(1, animated: false)
        zoomContentView.frame = .zero
        scrollView.contentInset = .zero
        scrollView.contentOffset = .zero
        shouldApplyConfiguredZoom = true
    }

    func configure(
        pageIndices: [Int],
        images: [UIImage?],
        imageSizes: [CGSize?],
        fit: String,
        zoom: CGFloat,
        gap: CGFloat,
        effectivePageWidth: CGFloat
    ) {
        self.pageIndices = pageIndices
        self.images = images
        self.imageSizes = imageSizes
        self.fit = fit
        configuredZoom = min(2.4, max(0.6, zoom))
        shouldApplyConfiguredZoom = true
        pageGap = gap
        self.effectivePageWidth = effectivePageWidth
        imageViews.forEach { $0.removeFromSuperview() }
        imageViews = pageIndices.map { _ in
            let imageView = UIImageView()
            imageView.contentMode = .scaleAspectFit
            imageView.clipsToBounds = true
            imageView.backgroundColor = .clear
            zoomContentView.addSubview(imageView)
            return imageView
        }
        setNeedsLayout()
    }

    func setImage(_ image: UIImage, at offset: Int) {
        guard imageViews.indices.contains(offset), images.indices.contains(offset),
              imageViews[offset].image !== image else { return }
        images[offset] = image
        imageSizes[offset] = image.size
        imageViews[offset].image = image
        setNeedsLayout()
        layoutIfNeeded()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        // Size the zoom viewport before calculating image frames in this layout pass.
        scrollView.frame = contentView.bounds
        let viewport = scrollView.bounds.size
        guard viewport.width > 0, viewport.height > 0, !imageViews.isEmpty else { return }
        let layoutWidth = min(viewport.width, max(1, effectivePageWidth))
        let slotWidth = max(1, (layoutWidth - pageGap * CGFloat(max(0, imageViews.count - 1))) / CGFloat(imageViews.count))
        var x: CGFloat = 0
        var maxHeight: CGFloat = 0
        var sizes: [CGSize] = []
        for offset in imageViews.indices {
            let imageSize = images[offset]?.size ?? imageSizes[offset] ?? CGSize(width: slotWidth, height: slotWidth / 0.707)
            let size = IosComicImageSizing.renderedSize(
                sourceSize: imageSize,
                fit: fit,
                availableSize: CGSize(width: slotWidth, height: viewport.height)
            )
            sizes.append(size)
            maxHeight = max(maxHeight, size.height)
        }
        let totalWidth = sizes.reduce(0) { $0 + $1.width } + pageGap * CGFloat(max(0, sizes.count - 1))
        let contentWidth = max(viewport.width, totalWidth)
        let contentHeight = max(viewport.height, maxHeight)
        let contentSize = CGSize(width: contentWidth, height: contentHeight)
        if zoomContentView.bounds.size != contentSize {
            zoomContentView.bounds.size = contentSize
            zoomContentView.center = CGPoint(
                x: contentWidth * scrollView.zoomScale / 2,
                y: contentHeight * scrollView.zoomScale / 2
            )
        }
        let pageOriginX = max(0, (viewport.width - layoutWidth) / 2)
        x = pageOriginX + max(0, (layoutWidth - totalWidth) / 2)
        for (offset, size) in sizes.enumerated() {
            let y = max(0, (contentHeight - size.height) / 2)
            imageViews[offset].frame = CGRect(x: x, y: y, width: size.width, height: size.height)
            x += size.width + pageGap
            imageViews[offset].image = images[offset]
        }
        if scrollView.contentSize != zoomContentView.frame.size {
            scrollView.contentSize = zoomContentView.frame.size
        }
        if shouldApplyConfiguredZoom {
            shouldApplyConfiguredZoom = false
            scrollView.setZoomScale(configuredZoom, animated: false)
            scrollView.contentOffset = .zero
        }
        updatePanGestureAvailability()
        centerContent()
    }

    func viewForZooming(in scrollView: UIScrollView) -> UIView? { zoomContentView }

    func scrollViewDidZoom(_ scrollView: UIScrollView) {
        updatePanGestureAvailability()
        centerContent()
    }

    private func updatePanGestureAvailability() {
        let content = zoomContentView.frame.size
        let viewport = scrollView.bounds.size
        let canPan = content.width > viewport.width + 0.5 || content.height > viewport.height + 0.5
        if scrollView.panGestureRecognizer.isEnabled != canPan {
            scrollView.panGestureRecognizer.isEnabled = canPan
        }
    }

    private func centerContent() {
        let boundsSize = scrollView.bounds.size
        let contentSize = zoomContentView.bounds.size
        let scale = scrollView.zoomScale
        let horizontal = max(0, (boundsSize.width - contentSize.width * scale) / 2)
        let vertical = max(0, (boundsSize.height - contentSize.height * scale) / 2)
        let insets = UIEdgeInsets(top: vertical, left: horizontal, bottom: vertical, right: horizontal)
        if scrollView.contentInset != insets { scrollView.contentInset = insets }
    }
}
