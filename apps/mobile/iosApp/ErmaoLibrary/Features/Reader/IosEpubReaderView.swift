import Foundation
import ReadiumNavigator
@preconcurrency import ErmaoShared
import SwiftUI

struct IosReflowableReaderView: View {
    @Environment(\.systemColorScheme) private var systemColorScheme
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject var session: IosReflowableReaderSession
    var onRetry: () -> Void = {}
    @State private var paperPhoto: (id: String, image: CGImage)?

    var body: some View {
        let paper = IosReaderPagePaper(
            preferences: session.preferences, theme: effectiveTheme,
            enabled: session.supportsTextDirectionPreferences, photo: paperPhoto
        )
        GeometryReader { geometry in
            ZStack {
                paper.backdrop.ignoresSafeArea()
                IosReaderContentStatusLayout(session: session) {
                    content
                        .frame(width: measure(geometry.size.width))
                        .padding(insets)
                        .onGeometryChange(for: CGSize.self) { $0.size } action: { session.refreshViewport(wide: $0.width > 640) }
                }
                if session.phase == .reading || session.phase == .background {
                    IosReaderControls(session: session, onClose: close)
                    if let owner = session.comfort {
                        IosReaderComfortOverlay(owner: owner, session: session, palette: palette)
                    }
                }
                if let volumes = session.volumes {
                    IosReaderVolumeSwitchStatus(volumes: volumes, palette: palette)
                }
                if session.activeControlPanel == nil {
                    VStack(spacing: 0) {
                        if let tools = session.textTools {
                            IosReaderExcerptOverlay(tools: tools, palette: palette)
                        }
                        OperationFeedbackOverlay(presenter: session.quickActionFeedback, clearsOnDisappear: false)
                    }
                    .frame(maxHeight: .infinity, alignment: .bottom)
                    .padding(.bottom, session.controlsVisible ? 178 : (session.visit.consulting ? 138 : 16))
                    .zIndex(3)
                }
                if session.visit.consulting {
                    IosReaderVisitBar(session: session, palette: palette)
                        .frame(maxHeight: .infinity, alignment: .bottom)
                        .padding(.bottom, session.controlsVisible ? 178 : 8)
                        .zIndex(2)
                }
                if session.resumePrompt != nil && !session.visit.consulting {
                    resumeNotice
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                        .zIndex(2)
                }
            }
        }
        .environment(\.readerPagePaper, paper)
        .task(id: "\(session.assetRevision):\(paper.imageID)") {
            let id = paper.imageID
            paperPhoto = nil
            guard !id.isEmpty, let bytes = await session.styleFiles?.background(id),
                  let image = await ReaderPaperSample.thumbnail(bytes), !Task.isCancelled else { return }
            paperPhoto = (id, image)
        }
        .environment(\.colorScheme, effectiveTheme.preferredColorScheme)
        .preferredColorScheme(effectiveTheme.preferredColorScheme)
        .animation(session.controlsVisible || UIAccessibility.isReduceMotionEnabled ? nil : .easeOut(duration: 0.18), value: session.controlsVisible)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader.reflow.screen")
        .accessibilityAction(named: Text("reader.controls.show")) { session.showControls() }
        .statusBarHidden(true)
        .task {
            session.refreshSystemAppearance(systemColorScheme == .dark ? .dark : .light)
            await session.open()
            updateIdleTimer()
        }
        .sheet(item: $session.footnote) { note in
            IosReaderNoteSheet(session: session, note: note, palette: palette)
        }
        .onAppear { session.comfort?.restoreReadingBrightness() }
        .onDisappear {
            session.comfort?.suspend()
            UIApplication.shared.isIdleTimerDisabled = false
        }
        .onChange(of: systemColorScheme) { _, _ in
            session.refreshSystemAppearance(systemColorScheme == .dark ? .dark : .light)
        }
        .onChange(of: scenePhase) { _, phase in
            Task {
                switch phase {
                case .background: await session.enterBackground()
                case .active:
                    session.becomeActive()
                    updateIdleTimer()
                default: break
                }
            }
        }
        .alert("reader.error.title", isPresented: $session.speechUnavailable) {
            Button("common.ok", role: .cancel) {}
        } message: { Text("reader.speech.unavailable") }
        .alert(
            String(localized: "reader.error.title"),
            isPresented: Binding(
                get: { session.presentationError != nil },
                set: { _ in session.dismissPresentationError() }
            )
        ) {
            Button(String(localized: "common.ok"), role: .cancel) {}
        } message: { Text(session.presentationError.map(session.failureDescription(for:)) ?? "") }
    }

    private var resumeNotice: some View {
        VStack {
            Spacer()
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: "clock.arrow.circlepath")
                    .foregroundStyle(palette.accent)
                    .padding(.top, 2)
                VStack(alignment: .leading, spacing: 8) {
                    if let prompt = session.resumePrompt {
                        Text(resumePromptText(prompt))
                            .font(.subheadline)
                            .foregroundStyle(palette.foreground)
                        if session.resumeActionFailed {
                            Text("reader.resume.returnFailed")
                                .font(.caption)
                                .foregroundStyle(palette.secondary)
                        }
                        Button("reader.resume.return") {
                            Task { await session.returnToResumeAlternative() }
                        }
                        .font(.subheadline.weight(.semibold))
                    }
                }
                Spacer(minLength: 4)
                Button {
                    session.dismissResumePrompt()
                } label: {
                    Image(systemName: "xmark").frame(width: 32, height: 32)
                }
                .accessibilityLabel(Text("common.close"))
            }
            .padding(14)
            .background(palette.surface)
            .overlay(RoundedRectangle(cornerRadius: 16).stroke(palette.divider))
            .clipShape(RoundedRectangle(cornerRadius: 16))
            .padding(.horizontal, 16)
            .padding(.bottom, session.controlsVisible ? 178 : 20)
        }
        .animation(session.controlsVisible || UIAccessibility.isReduceMotionEnabled ? nil : .easeOut(duration: 0.18), value: session.controlsVisible)
    }

    private func resumePromptText(_ prompt: IosReaderResumePrompt) -> String {
        let date = Date(timeIntervalSince1970: TimeInterval(prompt.capturedAtEpochMillis) / 1_000)
        let time = date.formatted(date: .abbreviated, time: .shortened)
        let chapter = prompt.chapterLabel?.trimmingCharacters(in: .whitespacesAndNewlines)
        let position = chapter.flatMap { $0.isEmpty ? nil : $0 }
            ?? prompt.pageNumber.map(String.init)
            ?? String(format: "%d%%", Int(prompt.percent.rounded()))
        return String(
            format: String(localized: "reader.remote.notice.format"),
            locale: .current,
            position,
            time
        )
    }

    @ViewBuilder
    private var content: some View {
        switch session.phase {
        case .opening:
            ProgressView("reader.opening").tint(palette.accent).accessibilityIdentifier("reader.opening")
        case let .failed(code):
            VStack(spacing: 16) {
                Image(systemName: "exclamationmark.triangle").font(.largeTitle)
                Text("reader.error.title").font(.headline)
                Text(session.failureDescription(for: code))
                    .multilineTextAlignment(.center)
                    .accessibilityIdentifier("reader.open.failure.\(code.rawValue)")
                Button("reader.retry.open", action: onRetry)
                Button("common.close") { dismiss() }
            }
            .padding(24)
            .foregroundStyle(palette.foreground)
        default:
            if let navigator = session.navigator {
                ReadiumNavigatorHost(navigator: navigator, reflowable: session.supportsTextDirectionPreferences).ignoresSafeArea()
            }
        }
    }

    private var insets: EdgeInsets {
        let p = session.preferences
        guard session.supportsTextDirectionPreferences, p.customMargins else { return EdgeInsets() }
        return EdgeInsets(top: CGFloat(p.marginTop), leading: CGFloat(p.marginLeft), bottom: CGFloat(p.marginBottom), trailing: CGFloat(p.marginRight))
    }

    private func measure(_ available: CGFloat) -> CGFloat {
        let p = session.preferences
        let width = readerContentWidth(available: max(0, available - insets.leading - insets.trailing), preferred: p.pageWidth)
        guard session.supportsTextDirectionPreferences else { return width }
        return CGFloat(ReaderStyleLibrary.shared.lineMeasure(
            available: Double(width), fontSize: Int32(p.fontSize), characters: Int32(p.optimalLineLength),
            doubleColumn: !(session.comfort?.scrolling ?? (p.readingMode == .continuousScroll)) && (p.spreadMode == .double || p.spreadMode == .auto && available > 640),
            gap: Int32(p.columnGap)
        ))
    }

    private var palette: ReaderPalette {
        ReaderPalette(theme: effectiveTheme, custom: session.preferences.activeCustomTheme(for: effectiveTheme))
    }

    private var effectiveTheme: IosReaderTheme {
        session.preferences.textTheme(for: systemColorScheme == .dark ? .dark : .light)
    }

    private func updateIdleTimer() {
        UIApplication.shared.isIdleTimerDisabled = session.preferences.keepScreenAwake
    }

    private func close() {
        Task {
            try? await session.close()
            UIApplication.shared.isIdleTimerDisabled = false
            dismiss()
        }
    }
}

func readerContentWidth(available: CGFloat, preferred: Int) -> CGFloat {
    guard available > 640 else { return available }
    return min(available, CGFloat(preferred))
}

struct ReaderPalette {
    let theme: IosReaderTheme
    let background: SwiftUI.Color
    let surface: SwiftUI.Color
    let foreground: SwiftUI.Color
    let secondary: SwiftUI.Color
    let divider: SwiftUI.Color
    let accent: SwiftUI.Color

    init(theme: IosReaderTheme, custom: IosReaderPersonalization.Theme? = nil) {
        self.theme = theme
        let colors = theme.colors
        background = SwiftUI.Color(hex: custom?.background ?? colors.background)
        surface = SwiftUI.Color(hex: custom?.panelColor ?? colors.surface)
        let text = SwiftUI.Color(hex: custom?.labelColor ?? colors.foreground)
        foreground = text
        secondary = custom == nil ? SwiftUI.Color(hex: colors.secondary) : text.opacity(0.75)
        divider = custom == nil ? SwiftUI.Color(hex: colors.divider) : text.opacity(0.17)
        accent = SwiftUI.Color(hex: custom?.accentColor ?? colors.accent)
    }
}

private struct ReadiumNavigatorHost: UIViewControllerRepresentable {
    let navigator: EPUBNavigatorViewController
    let reflowable: Bool
    func makeUIViewController(context: Context) -> EPUBNavigatorViewController {
        if reflowable { navigator.view.backgroundColor = .clear }
        return navigator
    }
    func updateUIViewController(_ uiViewController: EPUBNavigatorViewController, context: Context) {
        if reflowable { uiViewController.viewIfLoaded?.backgroundColor = .clear }
    }
}
