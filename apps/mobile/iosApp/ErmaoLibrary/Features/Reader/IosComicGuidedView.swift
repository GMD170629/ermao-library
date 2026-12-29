import SwiftUI
import UIKit
@preconcurrency import ErmaoShared

struct IosComicGuide {
    let id = UUID()
    private var stop: ErmaoShared.ComicGuidedPage
    var page: Int { Int(stop.page) }
    var index: Int { Int(stop.index) }

    init(page: Int, index: Int, point: CGPoint? = nil) {
        stop = ErmaoShared.ComicGuidedPage(page: Int32(page), index: Int32(index),
                                         x: Double(point?.x ?? .nan), y: Double(point?.y ?? .nan), panels: [])
    }
    private(set) var image: UIImage?
    private(set) var panels: [CGRect] = []

    var focus: CGPoint? {
        guard stop.focusX.isFinite, stop.focusY.isFinite else { return nil }
        return CGPoint(x: stop.focusX, y: stop.focusY)
    }

    mutating func step(forward: Bool) -> Bool {
        guard let next = stop.step(forward: forward) else { return false }
        stop = next
        return true
    }

    var label: String {
        guard image != nil else { return String(localized: "reader.comic.guide") }
        let number = String(format: String(localized: "reader.comic.page.format"), locale: .current, page + 1)
        let panel = panels.count > 1
            ? String(format: String(localized: "reader.comic.guide.position"), locale: .current, index + 1, panels.count)
            : String(localized: "reader.comic.guide.whole")
        return number + " · " + panel
    }

    mutating func resolve(image: UIImage, panels: [CGRect]) {
        self.image = image
        self.panels = panels
        stop = stop.resolve(regions: panels.map {
            ErmaoShared.ComicPageRegion(left: $0.minX, top: $0.minY, right: $0.maxX, bottom: $0.maxY)
        })
    }
}

struct IosComicGuidedView: UIViewRepresentable {
    let session: IosComicReaderSession
    let guide: IosComicGuide
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeUIView(context: Context) -> IosComicGuideCanvas { IosComicGuideCanvas(session: session) }

    func updateUIView(_ view: IosComicGuideCanvas, context: Context) {
        view.present(guide, animated: !reduceMotion && session.preferences.comicPageTurnAnimation == "slide")
    }
}

/// Move a single, uncropped image behind a clipping frame. The frame and page
/// move together so a reader can follow adjacent panels across the original art.
final class IosComicGuideCanvas: UIView {
    private weak var session: IosComicReaderSession?
    private let viewport = UIView()
    private let pageView = UIImageView()
    private let highlight = UIView()
    private let loading = UIActivityIndicatorView(style: .large)
    private var region = CGRect.zero
    private var lastBounds = CGRect.zero
    private var animated = true
    private var peeking = false
    private var zoom: CGFloat = 1
    private var initialZoom: CGFloat = 1
    private var offset = CGPoint.zero
    private var initialOffset = CGPoint.zero
    private var anchor = CGPoint.zero

    init(session: IosComicReaderSession) {
        self.session = session
        super.init(frame: .zero)
        // Leave the normal reader visible until the first image is ready.
        backgroundColor = .clear
        viewport.clipsToBounds = true
        viewport.isUserInteractionEnabled = false
        addSubview(viewport)
        viewport.addSubview(pageView)
        highlight.layer.borderWidth = 2
        highlight.layer.borderColor = UIColor.white.cgColor
        highlight.layer.shadowColor = UIColor.black.cgColor
        highlight.layer.shadowRadius = 0
        highlight.layer.shadowOpacity = 0.48
        highlight.layer.shadowOffset = .zero
        highlight.alpha = 0
        pageView.addSubview(highlight)
        loading.color = .white
        loading.backgroundColor = UIColor.black.withAlphaComponent(0.65)
        loading.bounds.size = CGSize(width: 56, height: 56)
        loading.layer.cornerRadius = 28
        loading.isUserInteractionEnabled = false
        addSubview(loading)

        addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tap(_:))))
        let pan = UIPanGestureRecognizer(target: self, action: #selector(pan(_:)))
        pan.maximumNumberOfTouches = 1
        addGestureRecognizer(pan)
        addGestureRecognizer(UIPinchGestureRecognizer(target: self, action: #selector(pinch(_:))))
        let peek = UILongPressGestureRecognizer(target: self, action: #selector(overview(_:)))
        peek.numberOfTouchesRequired = 2
        peek.minimumPressDuration = 0.2
        addGestureRecognizer(peek)
        addGestureRecognizer(UILongPressGestureRecognizer(target: self, action: #selector(tools(_:))))
    }

    required init?(coder: NSCoder) { nil }

    func present(_ guide: IosComicGuide, animated: Bool) {
        self.animated = animated
        guard let image = guide.image, guide.panels.indices.contains(guide.index) else {
            if !loading.isAnimating {
                loading.alpha = 0
                loading.startAnimating()
                UIView.animate(withDuration: 0.1, delay: 0.3) { self.loading.alpha = 1 }
            }
            return
        }
        loading.stopAnimating()
        let next = guide.panels[guide.index]
        guard image !== pageView.image || region != next else { return }
        let wasEmpty = pageView.image == nil
        let samePage = pageView.image === image
        zoom = 1
        offset = .zero
        peeking = false
        backgroundColor = .black
        pageView.image = image
        region = next
        if wasEmpty { position(overview: true) }
        if animated && !wasEmpty && !samePage {
            layer.add(Self.pageFade(), forKey: "page")
        }
        move(animated: animated && (samePage || wasEmpty))
    }

    private static func pageFade() -> CATransition {
        let transition = CATransition()
        transition.type = .fade
        transition.duration = 0.16
        return transition
    }

    // The backdrop fills the screen. Keep lettering clear of the camera and rounded edges.
    private var readingFrame: CGRect {
        guard let window else { return bounds }
        let safe = bounds.intersection(convert(window.safeAreaLayoutGuide.layoutFrame, from: window))
        return safe.isEmpty ? bounds : safe
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard readingFrame != lastBounds else { return }
        lastBounds = readingFrame
        loading.center = CGPoint(x: lastBounds.midX, y: lastBounds.midY)
        position(overview: peeking)
    }

    private func move(animated: Bool) {
        guard animated else { position(overview: peeking); return }
        UIView.animate(withDuration: 0.24, delay: 0, options: [.beginFromCurrentState, .allowUserInteraction, .curveEaseInOut]) {
            self.position(overview: self.peeking)
        }
    }

    private func position(overview: Bool) {
        guard let image = pageView.image, !bounds.isEmpty, !region.isEmpty else { return }
        let pixels = region.applying(CGAffineTransform(scaleX: image.size.width, y: image.size.height))
        let target = overview ? CGRect(origin: .zero, size: image.size) : pixels
        let frame = readingFrame
        let fit = min(frame.width / target.width, frame.height / target.height)
        let scale = fit * (overview ? 1 : zoom)
        let width = target.width * scale
        let height = target.height * scale
        let dx = max(0, (width - frame.width) / 2)
        let dy = max(0, (height - frame.height) / 2)
        if !overview {
            offset = CGPoint(x: min(dx, max(-dx, offset.x)), y: min(dy, max(-dy, offset.y)))
        }
        let shift = overview ? CGPoint.zero : offset
        viewport.frame = CGRect(x: frame.midX - width / 2 + shift.x, y: frame.midY - height / 2 + shift.y,
                                width: width, height: height)
        pageView.frame = CGRect(x: -target.minX * scale, y: -target.minY * scale,
                                width: image.size.width * scale, height: image.size.height * scale)
        // Keep the shade in image coordinates throughout the zoom, including intermediate frames.
        highlight.bounds = CGRect(origin: .zero, size: pixels.size)
        highlight.center = CGPoint(x: pixels.midX * scale, y: pixels.midY * scale)
        highlight.transform = CGAffineTransform(scaleX: scale, y: scale)
        if peeking {
            highlight.layer.borderWidth = 2 / scale
            let surround = UIBezierPath(rect: CGRect(x: -pixels.minX, y: -pixels.minY,
                                                     width: image.size.width, height: image.size.height))
            surround.append(UIBezierPath(rect: highlight.bounds).reversing())
            highlight.layer.shadowPath = surround.cgPath
        }
        highlight.alpha = peeking ? 1 : 0
    }

    @objc private func tap(_ gesture: UITapGestureRecognizer) {
        guard gesture.state == .ended, let session, session.pageTarget == nil, session.activeControlPanel == nil else { return }
        session.handleTap(gesture.location(in: self), in: bounds.size)
    }

    @objc private func tools(_ gesture: UILongPressGestureRecognizer) {
        if gesture.state == .began { session?.openTools() }
    }

    @objc private func overview(_ gesture: UILongPressGestureRecognizer) {
        switch gesture.state {
        case .began: peeking = true
        case .ended, .cancelled, .failed: peeking = false
        default: return
        }
        move(animated: animated)
    }

    @objc private func pinch(_ gesture: UIPinchGestureRecognizer) {
        switch gesture.state {
        case .began:
            initialZoom = zoom
            initialOffset = offset
            anchor = gesture.location(in: self)
        case .changed:
            zoom = min(5, max(0.72, initialZoom * gesture.scale))
            let point = gesture.location(in: self)
            let frame = readingFrame
            offset = CGPoint(x: point.x - frame.midX - (anchor.x - frame.midX - initialOffset.x) * zoom / initialZoom,
                             y: point.y - frame.midY - (anchor.y - frame.midY - initialOffset.y) * zoom / initialZoom)
            position(overview: false)
        case .ended:
            if initialZoom == 1, gesture.scale < 0.78 { session?.endGuide(); return }
            zoom = max(1, zoom)
            move(animated: animated)
        case .cancelled, .failed:
            zoom = initialZoom
            offset = initialOffset
            move(animated: animated)
        default: break
        }
    }

    @objc private func pan(_ gesture: UIPanGestureRecognizer) {
        guard let session else { return }
        let delta = gesture.translation(in: self)
        if zoom > 1 {
            if gesture.state == .began { initialOffset = offset }
            offset = CGPoint(x: initialOffset.x + delta.x, y: initialOffset.y + delta.y)
            position(overview: false)
            return
        }
        guard gesture.state == .ended, session.preferences.swipePageTurn || session.scrolling else { return }
        let vertical = abs(delta.y) > abs(delta.x)
        let distance = vertical ? delta.y : delta.x
        let velocity = gesture.velocity(in: self)
        guard abs(distance) > 36 || abs(vertical ? velocity.y : velocity.x) > 380 else { return }
        let forward = vertical ? distance < 0 :
            session.preferences.physicalPageTurn(distance < 0 ? .right : .left, for: .comic) == .next
        session.stepGuide(forward: forward)
    }
}
