import AVFoundation
import Foundation
import os
import SwiftUI
@preconcurrency import ErmaoShared
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared

// Readium creates utterances on its engine queue, outside the main actor.
final class SpeechRate: AVTTSEngineDelegate, Sendable {
    private let speed = OSAllocatedUnfairLock(initialState: 1.0)

    func update(_ value: Double) {
        speed.withLock { $0 = value }
    }

    func avTTSEngine(_ engine: AVTTSEngine, didCreateUtterance utterance: AVSpeechUtterance) {
        Self.apply(speed.withLock { $0 }, to: utterance)
    }

    static func apply(_ speed: Double, to utterance: AVSpeechUtterance) {
        let requested = AVSpeechUtteranceDefaultSpeechRate * Float(speed)
        utterance.rate = min(AVSpeechUtteranceMaximumSpeechRate, max(AVSpeechUtteranceMinimumSpeechRate, requested))
    }
}

@MainActor
protocol IosReaderSpeechPlayback: ObservableObject {
    var state: TtsPlaybackState { get }
    var problem: LocalizedStringKey? { get set }
    var starting: Bool { get }
    var active: Bool { get }
    func pause()
    func resume()
    func stop()
}

@MainActor
final class IosReaderSpeech: IosReaderSpeechPlayback {
    typealias Synth = PublicationSpeechSynthesizer
    @Published private(set) var state: TtsPlaybackState = .idle
    @Published var problem: LocalizedStringKey?
    private let controller = TtsSessionController()
    private let session: TtsSession
    private let publication: Publication
    private let fileURL: URL
    private let mapper = ReadiumSwiftLocatorMapper()
    private let rate = SpeechRate()
    private var selected: IosReaderPreferences.SpeechVoice?
    private var synthesizer: Synth?
    private var callback: Callback?
    private var setup: Task<Void, Never>?
    private(set) var spoken: ReadiumShared.Locator?
    var onPosition: ((ReadiumShared.Locator) -> Void)?
    var onPlayback: (() -> Void)?

    var starting: Bool { setup != nil || state == .starting }
    var active: Bool { starting || state == .playing || state == .paused }
    var retained: Bool { state == .playing || state == .paused }

    init(session: TtsSession, publication: Publication, fileURL: URL, preferences: IosReaderPreferences) {
        self.session = session
        self.publication = publication
        self.fileURL = fileURL
        configure(preferences)
    }

    func configure(_ preferences: IosReaderPreferences) {
        rate.update(preferences.speechSpeed)
        selected = preferences.speechVoice
        if let synthesizer, let callback, !configureVoice(synthesizer) {
            failed(callback.token, code: "TTS_VOICE")
        }
    }

    private func configureVoice(_ engine: Synth) -> Bool {
        if let selected {
            guard let voice = engine.voiceWithIdentifier(selected.id),
                  voice.language.code.bcp47 == selected.language else { return false }
        }
        engine.config.voiceIdentifier = selected?.id
        return true
    }

    func toggle(in navigator: EPUBNavigatorViewController) {
        if state == .paused { resume(); return }
        if active { stop(); return }
        problem = nil
        setup = Task { [weak self, weak navigator] in
            let locator = await navigator?.firstVisibleElementLocator()
            guard let self, !Task.isCancelled else { return }
            setup = nil
            guard let locator, let opaque = try? mapper.opaqueLocator(from: locator) else {
                problem = "reader.speech.content"
                return
            }
            apply(controller.open(session: session, locator: opaque))
            resume()
        }
        objectWillChange.send()
    }

    func pause() { apply(controller.pause()) }
    func resume() { apply(controller.play()) }

    func stop() {
        setup?.cancel()
        setup = nil
        apply(controller.stop())
    }

    private func apply(_ transition: TtsTransition) {
        state = transition.state.playbackState
        for effect in transition.effects {
            switch effect {
            case let start as TtsEffectStart:
                let handler = Callback(self, token: start.token)
                guard let locator = try? mapper.locator(from: start.locator),
                      // Readium lazily calls the factory from its playback task.
                      let engine = Synth(publication: publication, engineFactory: { @Sendable [rate] in
                          AVTTSEngine(delegate: rate)
                      }, delegate: handler) else {
                    failed(start.token, code: "TTS_CONTENT")
                    return
                }
                guard configureVoice(engine) else {
                    failed(start.token, code: "TTS_VOICE")
                    return
                }
                callback = handler
                synthesizer = engine
                engine.start(from: locator)
            case let pause as TtsEffectPause:
                guard callback?.token === pause.token else { continue }
                synthesizer?.pause()
            case let resume as TtsEffectResume:
                guard callback?.token === resume.pausedToken, let synthesizer else {
                    failed(resume.token, code: "TTS_ENGINE")
                    return
                }
                let handler = Callback(self, token: resume.token)
                callback = handler
                synthesizer.delegate = handler
                synthesizer.resume()
            case is TtsEffectStop:
                callback = nil
                synthesizer?.delegate = nil
                synthesizer?.stop()
                synthesizer = nil
                spoken = nil
            default: break
            }
        }
        onPlayback?()
    }

    private func failed(_ token: TtsPlaybackToken, code: String) {
        let failure = TtsFailure(code: code)
        let transition = state == .paused
            ? controller.pauseFailed(token: token, failure: failure)
            : controller.engineFailed(token: token, failure: failure)
        guard transition.state.playbackState == .failed else { return }
        problem = code == "TTS_VOICE" ? "reader.speech.voiceUnavailable"
            : code == "TTS_CONTENT" ? "reader.speech.content" : "reader.speech.failed"
        apply(transition)
    }

    private func receive(_ change: Synth.State, token: TtsPlaybackToken) {
        guard callback?.token === token, state == .playing || state == .starting else { return }
        switch change {
        case .playing(let utterance, _):
            let locator = utterance.locator
            guard state == .starting || locator != spoken else { return }
            guard FileManager.default.fileExists(atPath: fileURL.path) else {
                failed(token, code: "TTS_CONTENT")
                return
            }
            if state == .starting { apply(controller.engineStarted(token: token)) }
            guard callback?.token === token, state == .playing, locator != spoken else { return }
            guard let opaque = try? mapper.opaqueLocator(from: locator) else {
                failed(token, code: "TTS_CONTENT")
                return
            }
            _ = controller.enginePositionChanged(token: token, locator: opaque)
            spoken = locator
            onPosition?(locator)
        case .stopped:
            if state == .starting { failed(token, code: "TTS_CONTENT") }
            else { apply(controller.engineCompleted(token: token)) }
        case .paused: break // A command or the error delegate owns this transition.
        }
    }

    @MainActor
    private final class Callback: PublicationSpeechSynthesizerDelegate {
        weak var owner: IosReaderSpeech?
        let token: TtsPlaybackToken

        init(_ owner: IosReaderSpeech, token: TtsPlaybackToken) {
            self.owner = owner
            self.token = token
        }

        func publicationSpeechSynthesizer(_ synthesizer: Synth, stateDidChange state: Synth.State) {
            guard owner?.callback === self else { return }
            owner?.receive(state, token: token)
        }

        func publicationSpeechSynthesizer(_ synthesizer: Synth, utterance: Synth.Utterance, didFailWithError error: Synth.Error) {
            guard owner?.callback === self, owner?.state != .paused else { return }
            owner?.failed(token, code: "TTS_ENGINE")
        }
    }
}

struct ReaderSpeechButton<Speech: IosReaderSpeechPlayback>: View {
    @ObservedObject var speech: Speech
    let palette: ReaderPalette
    let toggle: () -> Void

    private var action: (symbol: String, title: LocalizedStringKey) {
        if speech.starting { return ("xmark", "reader.speech.cancel") }
        if speech.state == .playing { return ("stop.fill", "reader.speech.stop") }
        if speech.state == .paused { return ("play.fill", "reader.speech.resume") }
        return ("headphones", "reader.speech.start")
    }

    var body: some View {
        Button(action: toggle) {
            PanelIcon(symbol: action.symbol)
                .foregroundStyle(speech.active ? palette.accent : palette.foreground)
                .background {
                    if speech.active {
                        Circle().fill(palette.accent.opacity(0.12)).padding(.spaceHalf)
                    }
                }
        }
        .accessibilityLabel(Text(action.title))
        .accessibilityIdentifier("reader.speech.toggle")
        .alert("reader.error.title", isPresented: Binding(
            get: { speech.problem != nil }, set: { if !$0 { speech.problem = nil } }
        )) {
            Button("common.ok", role: .cancel) {}
        } message: { if let problem = speech.problem { Text(problem) } }
    }
}

struct ReaderSpeechVoicePicker: View {
    @Binding var selected: IosReaderPreferences.SpeechVoice?
    let palette: ReaderPalette
    let parent: LocalizedStringKey
    @State private var voices: [TTSVoice] = []
    @State private var showing = false

    private var voiceName: Text {
        guard let selected else { return Text("reader.speech.defaultVoice") }
        return Text(verbatim: voices.first { $0.identifier == selected.id }?.name ?? selected.id)
    }

    var body: some View {
        ReaderSettingLink(title: Text("reader.catalog.speechVoice"), symbol: "waveform", palette: palette,
                          value: voiceName) { showing = true }
            .sheet(isPresented: $showing) {
                ReaderSettingList(palette: palette) {
                    voiceOption(nil, name: Text("reader.speech.defaultVoice"))
                    if let selected, !voices.contains(where: { $0.identifier == selected.id && $0.language.code.bcp47 == selected.language }) {
                        voiceOption(selected, name: Text(verbatim: selected.id))
                    }
                    ForEach(voices, id: \.identifier) { voice in
                        let code = voice.language.code.bcp47
                        voiceOption(IosReaderPreferences.SpeechVoice(id: voice.identifier, language: code),
                                    name: Text(verbatim: "\(voice.name) · \(code)"))
                    }
                }
                .readerActionSheet("reader.catalog.speechVoice", parent: parent, palette: palette)
                .presentationDetents([.medium, .large])
            }
            .onAppear { voices = AVTTSEngine().availableVoices }
    }

    private func voiceOption(_ voice: IosReaderPreferences.SpeechVoice?, name: Text) -> some View {
        ReaderSettingOptionButton(title: name, symbol: "waveform", palette: palette, selected: voice == selected) {
            selected = voice
            showing = false
        }
    }
}

struct ReaderPlaybackBar<Audiobook: View>: View {
    @ObservedObject var composition: IosReaderComposition
    let open: (IosReaderLaunchRequest) -> Void
    @ViewBuilder let audiobook: () -> Audiobook
    @Environment(\.appTheme) private var theme

    var body: some View {
        if let request = composition.listeningRequest, let reader = composition.listening, let speech = reader.speech {
            HStack(spacing: .space1) {
                Button { open(request) } label: {
                    Label {
                        Text(reader.displayTitle).font(.subheadline.weight(.semibold)).lineLimit(1)
                    } icon: { Image(systemName: "headphones") }
                    .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget, alignment: .leading)
                }
                Button {
                    if speech.state == .paused { speech.resume() } else { speech.pause() }
                } label: {
                    PanelIcon(symbol: speech.state == .paused ? "play.fill" : "pause.fill")
                        .foregroundStyle(theme.actionAccent)
                }
                .accessibilityLabel(Text(LocalizedStringKey(speech.state == .paused ? "reader.speech.resume" : "reader.speech.pause")))
                Button(action: speech.stop) {
                    PanelIcon(symbol: "xmark")
                }.accessibilityLabel(Text("reader.speech.stop"))
            }
            .padding(.horizontal, .space1Half)
            .padding(.vertical, .space1)
            .foregroundStyle(theme.textPrimary)
            .background(theme.surfaceRaised)
        } else { audiobook() }
    }
}
