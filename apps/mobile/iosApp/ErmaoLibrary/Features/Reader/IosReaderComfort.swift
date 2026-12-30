import Combine
import Foundation
import UIKit
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumNavigator

private final class IosReaderPreferenceFiles: ErmaoShared.ReaderPreferenceFiles, @unchecked Sendable {
    private let storage: IosReaderStyleFiles
    init(_ storage: IosReaderStyleFiles) { self.storage = storage }

    func hasOriginal(id: String) -> Bool {
        guard let url = storage.file(id) else { return false }
        return FileManager.default.fileExists(atPath: url.path)
    }

    func readOriginal(id: String) -> KotlinByteArray? {
        guard let url = storage.file(id) else { return nil }
        return try? IosBinaryData.shared.bytes(data: Data(contentsOf: url))
    }

    func storeOriginal(id: String, bytes: KotlinByteArray) -> Bool {
        do {
            try storage.storeOriginal(bytes.foundationData(), id: id)
            return true
        } catch { return false }
    }
}

struct IosReaderIllustration: Identifiable {
    let id = UUID()
    let image: UIImage
    let png: Data
}

@MainActor
final class IosReaderComfort: NSObject, ObservableObject {
    enum Auto { case off, running, paused }
    private(set) weak var host: (any IosReaderControlSession)?
    var reader: IosReflowableReaderSession? { host as? IosReflowableReaderSession }
    private var automatic: any ReaderAutoOwner { (host as? any ReaderAutoOwner) ?? self }
    let layers: ReaderPreferenceLayers
    private let store: IosReaderPreferencesStore?
    let devices: ReaderDeviceSync?
    private var deviceUpload: Task<Void, Never>?
    private let service: ReaderPreferenceSync?
    private var sync: Task<Void, Never>?
    private var motion: Task<Void, Never>?
    private var wheelAction: Task<Void, Never>?
    private var gestures: [UIGestureRecognizer] = []
    private var mouse: [InputObservableToken] = []
    private weak var windowScreen: UIScreen?
    private var prior: CGFloat?
    private var dragStart: CGFloat = 0
    @Published private(set) var brightness: Double?
    @Published private(set) var busy = false
    @Published private(set) var waiting = false
    @Published private(set) var failed = false
    @Published private(set) var auto: Auto = .off {
        didSet { if oldValue != auto { reader?.objectWillChange.send() } }
    }
    @Published var speed = 32.0
    @Published var seconds = 15.0
    private var activeScroll = false
    private var startedAt: TimeInterval?
    private var elapsed: TimeInterval = 0
    var remaining: TimeInterval {
        let current = startedAt.map { ProcessInfo.processInfo.systemUptime - $0 } ?? 0
        return max(0, seconds - elapsed - current)
    }
    @Published var autoPanel = false
    @Published var illustration: IosReaderIllustration?

    init(reader: any IosReaderControlSession, initial: ReaderPreferences, store: IosReaderPreferencesStore?,
         port: ReaderPreferenceSyncPort?, clientId: String, bookID: String) {
        self.host = reader
        self.store = store
        let layers = ReaderPreferenceLayers(
            initial: initial, saved: nil, bookId: bookID,
            screen: ReaderComfortPolicy.shared.screen(width: Double(UIScreen.main.bounds.width))
        )
        self.layers = layers
        devices = port.map {
            ReaderDeviceSync(port: $0, files: store.map { IosReaderPreferenceFiles($0.styleFiles) },
                             clientId: clientId, name: "Apple " + UIDevice.current.model, commonOnly: reader.controlMorphology != .reflowable)
        }
        service = port.flatMap { port -> ReaderPreferenceSync? in
            guard let reader = reader as? IosReflowableReaderSession else { return nil }
            return ReaderPreferenceSync(layers: layers, port: port, files: store.map { IosReaderPreferenceFiles($0.styleFiles) },
                                        resourceId: reader.resourceID)
        }
        seconds = Double(reader.preferences.comfort.turnSeconds ?? 15)
        speed = Double(reader.preferences.comfort.scrollSpeed ?? 32)
        super.init()
    }

    func publishDevice() {
        guard let devices, let value = host?.preferences.sharedPreferences else { return }
        deviceUpload?.cancel()
        deviceUpload = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(350))
            guard !Task.isCancelled else { return }
            let result = try? await devices.upload(value: value)
            guard !Task.isCancelled else { return }
            self?.waiting = result?.boolValue != true
        }
    }

    var canSync: Bool { service != nil }
    var effective: IosReaderPreferences? {
        try? IosReaderPreferences(canonicalJSON: ReaderPreferencesJson.shared.encode(preferences: layers.effective))
    }

    func resize(_ width: CGFloat) {
        let next = ReaderComfortPolicy.shared.screen(width: Double(width))
        guard next != layers.screen else { return }
        layers.screen = next
        objectWillChange.send()
        if let value = effective { reader?.presentComfort(value) }
    }

    private func save() -> Bool {
        failed = store?.saveLayers(layers) == false
        if failed { layers.discardFailedWrite() }
        return !failed
    }

    func edit(_ value: IosReaderPreferences) -> Bool {
        guard let next = value.sharedPreferences else { return false }
        layers.edit(next: next)
        guard save() else { return false }
        if layers.dirty { synchronize(debounce: true) }
        return true
    }

    func select(_ scope: String) {
        objectWillChange.send()
        layers.select(value: scope)
    }

    func change(_ edit: (ReaderPreferenceLayers) -> Void) {
        edit(layers)
        guard save(), let value = effective else { return }
        reader?.presentComfort(value)
        if layers.dirty { synchronize(debounce: true) }
    }

    func setSync(_ enabled: Bool, files: Bool) {
        service?.cancel()
        sync?.cancel()
        sync = nil
        busy = false
        waiting = false
        change { $0.setSync(enabled: enabled, files: files) }
        synchronize()
    }

    func synchronize(debounce: Bool = false) {
        guard layers.enabled, sync == nil, let service else { return }
        sync = Task { [weak self] in
            if debounce { try? await Task.sleep(for: .milliseconds(300)) }
            guard let self, !Task.isCancelled else { return }
            busy = true
            waiting = false
            repeat {
                let result = try? await service.synchronize()
                guard !Task.isCancelled else { return }
                waiting = result?.boolValue != true
                guard !waiting, save(), let value = effective else { break }
                reader?.presentComfort(value)
                if layers.files {
                    let revision = service.assetRevision
                    let files = try? await service.synchronizeFiles()
                    guard !Task.isCancelled else { return }
                    waiting = files?.boolValue != true
                    guard save() else { break }
                    if revision != service.assetRevision, let current = effective {
                        reader?.presentComfort(current, refreshFiles: true)
                    }
                }
            } while layers.dirty && !waiting
            busy = false
            sync = nil
        }
    }

    var scrolling: Bool {
        if auto != .off { return activeScroll }
        return reader?.preferences.readingMode == .continuousScroll || reader?.preferences.writingMode == .vertical
    }

    var speaking: Bool { reader?.speech?.starting == true || reader?.speech?.state == .playing }

    func perform(_ action: String) async {
        guard let host, host.controlReady, host.activeControlPanel == nil, illustration == nil else { return }
        let owner = automatic
        if action == "auto" {
            if owner.speaking { owner.autoPanel = true }
            else if owner.auto == .running { owner.pause() }
            else { owner.start() }
            return
        }
        owner.pause()
        switch action {
        case "next": await host.goNext()
        case "previous": await host.goPrevious()
        case "menu": host.controlsVisible.toggle()
        case "bookmark": await host.toggleCurrentBookmark()
        case "search":
            if let tools = (host as? any IosReaderTextHost)?.textTools { tools.openSearch() }
            else { host.controlsVisible = true }
        case "contents", "notes", "appearance", "settings":
            host.controlsVisible = true
            host.activeControlPanel = action == "notes" ? .bookmarks : IosReaderPanel(rawValue: action)
        default: break
        }
    }

    private static let keyNames = [
        "ArrowLeft": UIKeyCommand.inputLeftArrow, "ArrowRight": UIKeyCommand.inputRightArrow,
        "ArrowUp": UIKeyCommand.inputUpArrow, "ArrowDown": UIKeyCommand.inputDownArrow,
        "PageUp": UIKeyCommand.inputPageUp, "PageDown": UIKeyCommand.inputPageDown,
        "Home": UIKeyCommand.inputHome, "End": UIKeyCommand.inputEnd,
        "Enter": "\r", "Space": " ", "Backspace": "\u{8}", "Tab": "\t"
    ]

    func commands(_ defaults: [UIKeyCommand], selector: Selector) -> [UIKeyCommand] {
        guard let host, host.activeControlPanel == nil else { return defaults }
        var commands = defaults
        for key in host.preferences.comfort.keys.keys {
            var input = key
            var flags = UIKeyModifierFlags()
            for (prefix, modifier): (String, UIKeyModifierFlags) in [
                ("Ctrl+", .control), ("Alt+", .alternate), ("Shift+", .shift), ("Meta+", .command)
            ] where input.hasPrefix(prefix) {
                input.removeFirst(prefix.count)
                flags.insert(modifier)
            }
            input = Self.keyNames[input] ?? input
            guard input.count == 1 else { continue }
            commands.removeAll { $0.input == input && $0.modifierFlags == flags }
            commands.append(UIKeyCommand(input: input, modifierFlags: flags, action: selector))
        }
        return commands
    }

    func handleKey(_ command: UIKeyCommand) -> Bool {
        guard let input = command.input, host?.activeControlPanel == nil else { return false }
        let flags = command.modifierFlags
        let key = ReaderComfortPolicy.shared.key(
            name: Self.keyNames.first(where: { $0.value == input })?.key ?? input,
            ctrl: flags.contains(.control), alt: flags.contains(.alternate),
            shift: flags.contains(.shift), meta: flags.contains(.command)
        )
        guard let action = host?.preferences.comfort.keys[key] else { return false }
        Task { await perform(action) }
        return true
    }

    func zoneAction(x: CGFloat, y: CGFloat) -> String? {
        let index = Int(ReaderComfortPolicy.shared.zone(x: Double(x), y: Double(y)))
        guard let zones = host?.preferences.comfort.zones, zones.indices.contains(index) else { return nil }
        return zones[index]
    }

    func handleZone(x: CGFloat, y: CGFloat) -> Bool {
        guard let action = zoneAction(x: x, y: y) else { return false }
        Task { await perform(action) }
        return true
    }

    func configureAuto(scroll: Bool, interval: Double, rate: Double) async -> Bool {
        guard let reader, reader.controlReady, !speaking else { return false }
        var next = reader.preferences
        next.comfort.turnSeconds = Int(interval)
        next.comfort.scrollSpeed = Int(rate)
        next.readingMode = scroll ? .continuousScroll : .paged
        if next != reader.preferences {
            guard await reader.applyControlPreferences(next) else { return false }
        }
        guard !Task.isCancelled, !speaking, reader.controlReady else { return false }
        if interval != seconds || scroll != activeScroll { elapsed = 0 }
        seconds = interval
        speed = rate
        begin(scrolling: scroll)
        return true
    }

    func start() { begin(scrolling: scrolling) }

    private func begin(scrolling: Bool) {
        guard let reader, reader.controlReady, !speaking, auto != .running else { return }
        reader.activeControlPanel = nil
        reader.controlsVisible = false
        autoPanel = false
        if auto == .off { elapsed = 0 }
        activeScroll = scrolling
        auto = .running
        let previous = motion
        motion = Task { [weak self, weak reader] in
            await previous?.value
            guard let self, let reader, !Task.isCancelled else { return }
            var first = true
            while !Task.isCancelled, let navigator = reader.navigator {
                guard reader.controlReady, !speaking, navigator.currentSelection == nil else { pause(); return }
                if reader.turningVolume {
                    try? await Task.sleep(for: .milliseconds(50))
                    continue
                }
                if !scrolling {
                    let wait = remaining
                    startedAt = ProcessInfo.processInfo.systemUptime
                    try? await Task.sleep(for: .seconds(wait))
                    guard !Task.isCancelled else { return }
                    startedAt = nil
                    elapsed = 0
                    guard await reader.turnPage(.next) else { break }
                    continue
                }
                if first { reader.beginUserNavigation() }
                let script = ReaderDocumentPresentation.shared.autoScroll(
                    command: first ? "start" : "status", speed: speed,
                    horizontal: reader.preferences.writingMode == .vertical, rtl: reader.preferences.readingProgression == .rtl
                )
                let result = await navigator.evaluateJavaScript(script)
                guard !Task.isCancelled else { return }
                if case let .success(value) = result, let status = value as? String {
                    switch status {
                    case "paused": pause(); return
                    case "boundary":
                        guard await reader.turnPage(.next) else { stop(); return }
                        first = true
                    default: first = status != "running"
                    }
                }
                try? await Task.sleep(for: .milliseconds(180))
            }
            if !Task.isCancelled { stop() }
        }
    }

    func pause() {
        guard auto == .running else { return }
        elapsed = seconds - remaining
        startedAt = nil
        auto = .paused
        motion?.cancel()
        motion = Task { [weak navigator = reader?.navigator] in
            let script = ReaderDocumentPresentation.shared.autoScroll(command: "stop", speed: 0, horizontal: false, rtl: false)
            _ = await navigator?.evaluateJavaScript(script)
        }
    }

    func stop() {
        pause()
        auto = .off
    }

    func showImage(_ data: String) -> Bool {
        let prefix = "data:image/png;base64,"
        guard data.hasPrefix(prefix), let png = Data(base64Encoded: String(data.dropFirst(prefix.count))),
              let image = UIImage(data: png) else { return false }
        pause()
        illustration = IosReaderIllustration(image: image, png: png)
        return true
    }

    private var screen: UIScreen { reader?.navigator?.viewIfLoaded?.window?.windowScene?.screen ?? UIScreen.main }
    var currentBrightness: Double { brightness ?? Double(screen.brightness) }

    func light(_ value: Double?) {
        brightness = value.map { min(1, max(0.01, $0)) }
        if brightness == nil { restoreSystemBrightness() } else { restoreReadingBrightness() }
    }

    func restoreReadingBrightness() {
        guard let brightness, host?.controlReady == true else { return }
        let target = screen
        if windowScreen !== target { restoreSystemBrightness() }
        windowScreen = target
        if prior == nil { prior = target.brightness }
        target.brightness = CGFloat(brightness)
    }

    private func restoreSystemBrightness() {
        if let prior { windowScreen?.brightness = prior }
        prior = nil
        windowScreen = nil
    }

    func suspend() {
        pause()
        restoreSystemBrightness()
    }

    func close() {
        deviceUpload?.cancel()
        stop()
        restoreSystemBrightness()
        service?.cancel()
        sync?.cancel()
        wheelAction?.cancel()
        for gesture in gestures { gesture.view?.removeGestureRecognizer(gesture) }
        for token in mouse { reader?.navigator?.removeObserver(token) }
        gestures.removeAll()
        mouse.removeAll()
    }
}

extension IosReaderComfort: UIGestureRecognizerDelegate {
    func attachGestures(to navigator: UIViewController) {
        for gesture in gestures { gesture.view?.removeGestureRecognizer(gesture) }
        let edge = UIPanGestureRecognizer(target: self, action: #selector(edgePan(_:)))
        edge.maximumNumberOfTouches = 1
        edge.delegate = self
        let wheel = UIPanGestureRecognizer(target: self, action: #selector(scrolled(_:)))
        wheel.allowedScrollTypesMask = [.continuous, .discrete]
        wheel.allowedTouchTypes = []
        wheel.delegate = self
        gestures = [edge, wheel]
        if reader == nil {
            for index in [3, 4] {
                let click = UITapGestureRecognizer(target: self, action: #selector(sideButton(_:)))
                click.buttonMaskRequired = .init(rawValue: 1 << index)
                click.allowedTouchTypes = [NSNumber(value: UITouch.TouchType.indirectPointer.rawValue)]
                click.delegate = self
                gestures.append(click)
            }
        }
        for gesture in gestures { navigator.view.addGestureRecognizer(gesture) }
    }

    private func mouseKey(_ click: UITapGestureRecognizer) -> String {
        click.buttonMaskRequired.rawValue == 8 ? "mouseBack" : "mouseForward"
    }

    @objc private func sideButton(_ click: UITapGestureRecognizer) {
        guard let action = host?.preferences.comfort.keys[mouseKey(click)] else { return }
        Task { await perform(action) }
    }

    func attach(to navigator: EPUBNavigatorViewController) {
        attachGestures(to: navigator)
        let buttons: [(MouseButtons, String)] = [(.fourth, "mouseBack"), (.fifth, "mouseForward")]
        for (button, key) in buttons {
            mouse.append(navigator.addObserver(.click(buttons: button) { [weak self] _ in
                guard let self, let action = self.reader?.preferences.comfort.keys[key] else { return false }
                await self.perform(action)
                return true
            }))
        }
    }

    func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
        guard let host, host.activeControlPanel == nil, reader?.navigator?.currentSelection == nil else { return false }
        if let click = recognizer as? UITapGestureRecognizer {
            return host.preferences.comfort.keys[mouseKey(click)] != nil
        }
        guard let pan = recognizer as? UIPanGestureRecognizer, let view = pan.view else { return false }
        let delta = pan.translation(in: view)
        let movement = delta == .zero ? pan.velocity(in: view) : delta
        guard abs(movement.y) > abs(movement.x) else { return false }
        if !pan.allowedScrollTypesMask.isEmpty {
            let action = host.preferences.comfort.keys[movement.y > 0 ? "wheelUp" : "wheelDown"]
            if action != "auto" { automatic.pause() }
            return action != nil
        }
        let x = pan.location(in: view).x - delta.x
        return host.preferences.comfort.edgeLight && x <= 24
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                           shouldBeRequiredToFailBy otherGestureRecognizer: UIGestureRecognizer) -> Bool {
        otherGestureRecognizer is UIPanGestureRecognizer && !gestures.contains(otherGestureRecognizer)
    }

    @objc private func edgePan(_ pan: UIPanGestureRecognizer) {
        guard let view = pan.view else { return }
        if pan.state == .began {
            automatic.pause()
            dragStart = CGFloat(currentBrightness)
        }
        if pan.state == .began || pan.state == .changed {
            light(Double(dragStart - pan.translation(in: view).y / max(1, view.bounds.height)))
        }
    }

    @objc private func scrolled(_ pan: UIPanGestureRecognizer) {
        guard pan.state == .began else { return }
        let delta = pan.translation(in: pan.view).y
        let key = (delta == 0 ? pan.velocity(in: pan.view).y : delta) > 0 ? "wheelUp" : "wheelDown"
        guard let action = host?.preferences.comfort.keys[key] else { return }
        wheelAction?.cancel()
        wheelAction = Task { [weak self] in await self?.perform(action) }
    }
}

/// Only a reversible toolbar toggle can run before UIKit rules out a double tap.
/// Page turns, notes and other bindings still use the confirmed single tap.
@MainActor
final class IosReaderMenuTap: UITapGestureRecognizer, UIGestureRecognizerDelegate {
    private weak var doubleTap: UITapGestureRecognizer?
    private weak var toggled: (any IosReaderControlSession)?
    private var previousVisibility = false
    private var menuTarget: ((UITapGestureRecognizer) -> (any IosReaderControlSession)?)?

    func install(in view: UIView, single: UITapGestureRecognizer, double: UITapGestureRecognizer,
                 press: UILongPressGestureRecognizer,
                 target: @escaping (UITapGestureRecognizer) -> (any IosReaderControlSession)?) {
        doubleTap = double
        menuTarget = target
        delegate = self
        cancelsTouchesInView = false
        addTarget(self, action: #selector(toggle))
        require(toFail: press)
        single.require(toFail: self)
        single.require(toFail: double)
        view.addGestureRecognizer(self)
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        guard touch.tapCount <= 1 else { return false }
        toggled = nil
        return true
    }

    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard let tap = gestureRecognizer as? UITapGestureRecognizer else { return false }
        return menuTarget?(tap) != nil
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                           shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
        other === doubleTap
    }

    @objc func toggle(_ tap: UITapGestureRecognizer) {
        guard let session = menuTarget?(tap) else { return }
        previousVisibility = session.controlsVisible
        toggled = session
        (session as? IosPdfReaderSession)?.interruptReading()
        session.controlsVisible.toggle()
    }

    func restoreForDoubleTap() {
        guard let session = toggled else { return }
        toggled = nil
        if session.activeControlPanel == nil { session.controlsVisible = previousVisibility }
    }
}
