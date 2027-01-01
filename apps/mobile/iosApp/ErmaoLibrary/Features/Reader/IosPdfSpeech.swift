import AVFoundation
import SwiftUI
@preconcurrency import ErmaoShared

/// PDFium supplies page text, not a Readium Publication. Bind the same TTS
/// controller, voice and audio session directly to the device speech engine.
@MainActor
final class IosPdfSpeech: NSObject, IosReaderSpeechPlayback {
    weak var reader: IosPdfReaderSession?
    var onPlayback: (() -> Void)?
    @Published private(set) var state: TtsPlaybackState = .idle
    @Published var problem: LocalizedStringKey?
    var starting: Bool { state == .starting || restoring != nil }
    var active: Bool { starting || state == .playing || state == .paused }
    private let session: TtsSession
    private let controller = TtsSessionController()
    private let engine = AVSpeechSynthesizer()
    private var callback: Callback?
    private var load: Task<Void, Never>?
    private var page = 0
    private var margins: [String] = []
    private var passages: ArraySlice<ReaderPdfPassage> = []
    private var selectedOnly = false
    private var currentPassage: ReaderPdfPassage?
    private var restoring: Task<Void, Never>?

    init(session: TtsSession) {
        self.session = session
        super.init()
    }

    func play(_ selection: IosPdfSelection? = nil) {
        guard let reader, reader.phase == .reading else { return }
        if selection == nil && active {
            if state == .paused { resume() } else { stop() }
            return
        }
        stop()
        reader.interruptReading()
        reader.stop()
        reader.controlsVisible = false
        reader.activeControlPanel = nil
        page = selection?.page ?? reader.pageIndex
        guard let locator = reader.makePosition(index: page)?.position.locator else { problem = "reader.speech.content"; return }
        problem = nil
        apply(controller.open(session: session, locator: locator))
        selectedOnly = selection != nil
        if let selection { passages = [selection.passage] }
        apply(controller.play())
    }

    func pause() {
        guard state == .playing else {
            if starting { stop() }
            return
        }
        apply(controller.pause())
    }

    func resume() {
        guard state == .paused, let reader, reader.phase == .reading, restoring == nil else { return }
        reader.stop()
        problem = nil
        restoring = Task { [weak self, weak reader] in
            guard let self, let reader, !Task.isCancelled else { return }
            if reader.pageIndex != page {
                let moved = await reader.goToPage(page, automatic: true)
                guard !Task.isCancelled else { return }
                guard moved else {
                    restoring = nil
                    problem = "reader.speech.content"
                    reader.objectWillChange.send()
                    return
                }
            }
            restoring = nil
            guard state == .paused, reader.phase == .reading else { return }
            if let currentPassage, callback?.utterance != nil {
                reader.focusNote(currentPassage.boxes, page: page)
                if let box = currentPassage.boxes.first { reader.navigator?.reveal(box) }
            }
            apply(controller.play())
        }
        reader.objectWillChange.send()
    }

    func stop() {
        restoring?.cancel()
        restoring = nil
        if active { apply(controller.stop()) }
    }

    private func apply(_ transition: TtsTransition) {
        state = transition.state.playbackState
        for effect in transition.effects {
            switch effect {
            case let start as TtsEffectStart:
                callback = Callback(self, token: start.token)
                engine.delegate = callback
                if selectedOnly { speakNext(start.token) }
                else { readPage(start.token) }
            case let pause as TtsEffectPause:
                guard callback?.token === pause.token else { continue }
                if callback?.utterance == nil {
                    // A page transition is still part of playback. Keep its target
                    // and previous margins while cancelling the pending range read.
                    load?.cancel()
                    load = nil
                    reader?.cancelAutomaticTurn()
                } else if !engine.pauseSpeaking(at: .immediate) {
                    problem = "reader.speech.failed"
                    apply(controller.pauseFailed(token: pause.token, failure: TtsFailure(code: "TTS_ENGINE")))
                    return
                }
            case let resume as TtsEffectResume:
                guard let paused = callback, paused.token === resume.pausedToken else { continue }
                callback = Callback(self, token: resume.token)
                engine.delegate = callback
                if let current = paused.utterance {
                    callback?.utterance = current
                    guard engine.continueSpeaking() else { fail(resume.token, "reader.speech.failed"); return }
                    apply(controller.engineStarted(token: resume.token))
                    return
                }
                readPage(resume.token)
            case is TtsEffectStop:
                reader?.cancelAutomaticTurn()
                engine.delegate = nil
                if callback?.utterance != nil || engine.isSpeaking || engine.isPaused {
                    _ = engine.stopSpeaking(at: .immediate)
                }
                callback = nil
                load?.cancel()
                load = nil
                passages = []
                currentPassage = nil
                margins = []
                reader?.focusNote([], page: page)
            default: break
            }
        }
        reader?.objectWillChange.send()
        onPlayback?()
    }

    private func fail(_ token: TtsPlaybackToken, _ message: LocalizedStringKey, code: String = "TTS_ENGINE") {
        guard callback?.token === token else { return }
        problem = message
        apply(controller.engineFailed(token: token, failure: TtsFailure(code: code)))
    }

    private func readPage(_ token: TtsPlaybackToken) {
        load = Task { [weak self] in
            guard let self, let reader, let navigator = reader.navigator else { return }
            if page != reader.pageIndex {
                let moved = await reader.goToPage(page, automatic: true)
                guard !Task.isCancelled, callback?.token === token else { return }
                guard moved else { fail(token, "reader.speech.content", code: "TTS_CONTENT"); return }
            }
            do {
                let text = try await navigator.textPage(page)
                guard !Task.isCancelled, callback?.token === token else { return }
                passages = text.speechAfter(previousMargins: margins)[...]
                margins = text.marginLines()
                guard !passages.isEmpty else {
                    fail(token, "reader.pdf.text.empty", code: "TTS_CONTENT")
                    return
                }
                speakNext(token)
            } catch {
                if !Task.isCancelled { fail(token, "reader.pdf.text.failed", code: "TTS_CONTENT") }
            }
        }
    }

    private func speakNext(_ token: TtsPlaybackToken) {
        guard callback?.token === token, let reader else { return }
        guard let next = passages.popFirst() else {
            if !selectedOnly, page + 1 < reader.canonicalPageCount {
                page += 1
                readPage(token)
            } else {
                apply(controller.engineCompleted(token: token))
            }
            return
        }
        let utterance = AVSpeechUtterance(string: next.quote)
        if let preferred = reader.preferences.speechVoice {
            guard let voice = AVSpeechSynthesisVoice(identifier: preferred.id),
                  voice.language.caseInsensitiveCompare(preferred.language) == .orderedSame else {
                fail(token, "reader.speech.voiceUnavailable", code: "TTS_VOICE")
                return
            }
            utterance.voice = voice
        }
        SpeechRate.apply(reader.preferences.speechSpeed, to: utterance)
        currentPassage = next
        reader.focusNote(next.boxes, page: page)
        if !selectedOnly, let box = next.boxes.first {
            reader.navigator?.reveal(box)
        }
        callback?.utterance = utterance
        engine.speak(utterance)
    }

    private func started(_ token: TtsPlaybackToken) {
        guard callback?.token === token, state != .paused else { return }
        if starting { apply(controller.engineStarted(token: token)) }
        if let locator = reader?.makePosition(index: page)?.position.locator {
            _ = controller.enginePositionChanged(token: token, locator: locator)
        }
    }

    @MainActor
    private final class Callback: NSObject, AVSpeechSynthesizerDelegate {
        weak var owner: IosPdfSpeech?
        let token: TtsPlaybackToken
        var utterance: AVSpeechUtterance?

        init(_ owner: IosPdfSpeech, token: TtsPlaybackToken) {
            self.owner = owner
            self.token = token
        }

        nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didStart utterance: AVSpeechUtterance) {
            let id = ObjectIdentifier(utterance)
            Task { @MainActor [weak self] in
                guard let self, let current = self.utterance, id == ObjectIdentifier(current) else { return }
                owner?.started(token)
            }
        }

        nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
            let id = ObjectIdentifier(utterance)
            Task { @MainActor [weak self] in
                guard let self, let current = self.utterance, id == ObjectIdentifier(current),
                      owner?.state == .playing else { return }
                self.utterance = nil
                owner?.speakNext(token)
            }
        }

        nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
            let id = ObjectIdentifier(utterance)
            Task { @MainActor [weak self] in
                guard let self, let current = self.utterance, id == ObjectIdentifier(current) else { return }
                owner?.fail(token, "reader.speech.failed")
            }
        }
    }
}
