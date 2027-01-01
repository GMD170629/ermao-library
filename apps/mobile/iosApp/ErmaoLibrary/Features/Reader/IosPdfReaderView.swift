import SwiftUI
@preconcurrency import ErmaoShared

struct IosPdfReaderView: View {
    @Environment(\.systemColorScheme) private var systemColorScheme
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject var session: IosPdfReaderSession
    let onRetry: () -> Void
    let onStart: () -> Void

    var body: some View {
        GeometryReader { geometry in
            ZStack {
                palette.background.ignoresSafeArea()
                IosReaderContentStatusLayout(session: session) {
                    content
                        .frame(width: readerContentWidth(available: geometry.size.width, preferred: session.preferences.pdfPageWidth))
                }
                if session.phase == .reading || session.phase == .background {
                    IosReaderControls(session: session, onClose: close)
                }
                if session.activeControlPanel == nil {
                    if let tools = session.textTools {
                        IosPdfTextActions(session: session, tools: tools, palette: palette)
                    }
                    OperationFeedbackOverlay(presenter: session.quickActionFeedback, clearsOnDisappear: false)
                }
                if let snapshot = session.remoteProgressSnapshot {
                    IosPageRemoteProgressNotice(
                        snapshot: snapshot,
                        position: snapshot.position.presentation.page.map {
                            String(format: String(localized: "reader.page.number.format"), Int($0.number))
                        } ?? String(format: "%d%%", Int(snapshot.position.presentation.displayPercent.rounded())),
                        actionFailed: session.remoteProgressActionFailed,
                        onOpen: { Task { await session.goToRemoteProgress() } },
                        onClose: session.dismissRemoteProgressNotice
                    )
                }
            }
        }
        .environment(\.colorScheme, effectiveTheme.preferredColorScheme)
        .preferredColorScheme(effectiveTheme.preferredColorScheme)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader.pdf.screen")
        .statusBarHidden(true)
        .accessibilityAction(named: Text("reader.controls.show")) { session.showControls() }
        .onChange(of: systemColorScheme) { _, scheme in
            session.refreshSystemAppearance(scheme == .dark ? .dark : .light)
        }
        .task {
            session.refreshSystemAppearance(systemColorScheme == .dark ? .dark : .light)
            await session.open()
            UIApplication.shared.isIdleTimerDisabled = session.preferences.keepScreenAwake
        }
        .task(id: session.auto) { await session.runAutomatic() }
        .sheet(isPresented: $session.autoPanel) { ReaderAutoForm(owner: session, palette: palette) }
        .sheet(item: $session.textSheet) { item in
            IosPdfTextReview(session: session, item: item, palette: palette)
        }
        .onDisappear {
            session.interruptReading()
            session.speech?.stop()
            UIApplication.shared.isIdleTimerDisabled = false
        }
        .onChange(of: scenePhase) { _, phase in
            Task {
                switch phase {
                case .background: await session.enterBackground()
                case .active: session.becomeActive()
                default: break
                }
            }
        }
        .alert(
            String(localized: "reader.error.title"),
            isPresented: Binding(
                get: { session.presentationError != nil },
                set: { _ in session.dismissPresentationError() }
            )
        ) {
            if let page = session.navigator?.failedPage {
                Button(String(format: String(localized: "reader.pdf.retryPage"), locale: .current, page + 1)) {
                    Task { _ = await session.goToPage(page) }
                }
            }
            Button(String(localized: "common.ok"), role: .cancel) {}
        } message: { Text(session.presentationError?.localizedDescription ?? "") }
    }

    @ViewBuilder private var content: some View {
        switch session.phase {
        case .opening:
            ProgressView("reader.opening").tint(palette.accent)
        case let .failed(code):
            VStack(spacing: 16) {
                Image(systemName: "exclamationmark.triangle").font(.largeTitle)
                Text("reader.error.title").font(.headline)
                Text(code.localizedDescription).multilineTextAlignment(.center)
                Button("reader.retry.open", action: onRetry)
                if code == .locationRestoreFailed {
                    Button("reader.pdf.start", action: onStart).accessibilityIdentifier("reader.pdf.start")
                }
                Button("common.close") { dismiss() }
            }
            .padding(24).foregroundStyle(palette.foreground)
        default:
            if let navigator = session.navigator {
                PdfiumNavigatorHost(
                    navigator: navigator,
                    backgroundColor: UIColor(palette.background)
                )
                .ignoresSafeArea()
            }
        }
    }

    private var palette: ReaderPalette {
        ReaderPalette(theme: effectiveTheme)
    }

    private var effectiveTheme: IosReaderTheme {
        session.preferences.resolvedTheme(for: systemColorScheme == .dark ? .dark : .light)
    }

    private func close() {
        Task {
            try? await session.close()
            dismiss()
        }
    }
}

struct IosPageRemoteProgressNotice: View {
    let snapshot: ErmaoShared.ReaderProgressSnapshotV5
    let position: String
    let actionFailed: Bool
    let onOpen: () -> Void
    let onClose: () -> Void

    var body: some View {
        VStack {
            Spacer()
            HStack(spacing: 12) {
                Button(action: onOpen) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(message).multilineTextAlignment(.leading)
                        if actionFailed {
                            Text("reader.resume.returnFailed").font(.caption)
                        }
                    }
                }
                .buttonStyle(.plain)
                Spacer(minLength: 4)
                Button("reader.resume.return", action: onOpen)
                Button(action: onClose) {
                    Image(systemName: "xmark").frame(width: 32, height: 32)
                }
                .accessibilityLabel(Text("common.close"))
            }
            .padding(14)
            .background(.regularMaterial)
            .clipShape(RoundedRectangle(cornerRadius: 14))
            .padding()
        }
    }

    private var message: String {
        let date = Date(timeIntervalSince1970: TimeInterval(snapshot.capturedAtEpochMillis) / 1_000)
        return String(
            format: String(localized: "reader.remote.notice.format"),
            locale: .current,
            position,
            date.formatted(date: .abbreviated, time: .shortened)
        )
    }
}

private struct PdfiumNavigatorHost: UIViewControllerRepresentable {
    let navigator: IosPdfiumNavigatorViewController
    let backgroundColor: UIColor

    func makeUIViewController(context: Context) -> IosPdfiumNavigatorViewController {
        navigator.setReaderBackgroundColor(backgroundColor)
        return navigator
    }

    func updateUIViewController(
        _ uiViewController: IosPdfiumNavigatorViewController,
        context: Context
    ) {
        uiViewController.setReaderBackgroundColor(backgroundColor)
    }
}
