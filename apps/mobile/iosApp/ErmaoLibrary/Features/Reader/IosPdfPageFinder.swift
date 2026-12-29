import SwiftUI
@preconcurrency import ErmaoShared

struct IosPdfThumbnail: View {
    private struct Preview: Equatable {
        let page: Int
        let theme: IosReaderTheme
        let paper: IosPdfPaper
        let preserveColors: Bool
    }

    @ObservedObject var session: IosPdfReaderSession
    let page: Int
    let palette: ReaderPalette
    @State private var image: UIImage?
    @State private var failed = false

    var body: some View {
        let preferences = session.preferences
        let request = Preview(page: page, theme: preferences.resolvedTheme(for: session.systemDark ? .dark : .light),
                              paper: preferences.pdfPaper, preserveColors: preferences.pdfPreserveColors)
        VStack(spacing: .spaceHalf) {
            ZStack {
                if let image {
                    Image(uiImage: image).resizable().scaledToFit()
                } else if failed {
                    Text("reader.pdf.previewFailed").font(.caption).foregroundStyle(palette.secondary)
                } else {
                    ProgressView().controlSize(.small)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            Text(verbatim: IosPdfReaderSession.pageNumber(page)).font(.caption.monospacedDigit())
        }
        .padding(.space1)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: .space1))
        .task(id: request) {
            image = nil
            failed = false
            let result = await session.preview(page: page)
            guard !Task.isCancelled else { return }
            image = result
            failed = result == nil
        }
        .onDisappear { image = nil }
    }
}

struct IosPdfReturnButton: View {
    @ObservedObject var session: IosPdfReaderSession
    let palette: ReaderPalette
    let completed: (Bool) -> Void
    @State private var navigating = false

    var body: some View {
        if let target = session.returnVisit {
            Button {
                navigating = true
                Task {
                    let moved = await session.returnToVisit()
                    navigating = false
                    completed(moved)
                }
            } label: {
                Label {
                    Text(verbatim: String(format: String(localized: "reader.pdf.return"), locale: .current, target.page + 1))
                } icon: { Image(systemName: "arrow.uturn.backward") }
                .font(.subheadline.weight(.medium))
                .frame(minHeight: .iosMinimumTouchTarget)
                .padding(.horizontal, .space1Half)
                .background(palette.surface, in: Capsule())
            }
            .foregroundStyle(palette.accent)
            .buttonStyle(.plain)
            .disabled(navigating)
            .accessibilityIdentifier("reader.pdf.return")
        }
    }
}

/// The grid is always the physical page order, independent of a sparse document outline.
struct IosPdfPageFinder<Chapters: View>: View {
    @ObservedObject var session: IosPdfReaderSession
    let palette: ReaderPalette
    @ViewBuilder let chapters: Chapters
    @Environment(\.dismiss) private var dismiss
    @State private var page = ""
    @State private var showOutline = false
    @State private var invalid = false
    @State private var failed = false
    @State private var moving = false
    @FocusState private var editing: Bool

    private func submit() {
        let input = page.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let number = Int(input), (1...session.canonicalPageCount).contains(number) else {
            invalid = true
            return
        }
        jump(number - 1)
    }

    private func jump(_ index: Int) {
        guard !moving else { return }
        editing = false
        invalid = false
        failed = false
        moving = true
        Task {
            if await session.goToPage(index, rememberOrigin: true) { dismiss() }
            else { failed = true }
            moving = false
        }
    }

    var body: some View {
        VStack(spacing: .space1) {
            HStack(spacing: .space1) {
                TextField("reader.pdf.pageNumber", text: $page)
                    .textFieldStyle(.roundedBorder)
                    .keyboardType(.numberPad)
                    .focused($editing)
                    .onSubmit(submit)
                    .onChange(of: page) { _, _ in invalid = false }
                    .accessibilityIdentifier("reader.pdf.pageNumber")
                Text(verbatim: "/ " + session.canonicalPageCount.formatted())
                    .font(.subheadline.monospacedDigit()).foregroundStyle(palette.secondary)
                Button("reader.pdf.jump", action: submit)
                    .frame(minHeight: .iosMinimumTouchTarget)
                    .disabled(page.isEmpty || moving)
                    .accessibilityIdentifier("reader.pdf.jump")
            }
            .padding(.horizontal, .space2)
            if invalid {
                Text(verbatim: String(format: String(localized: "reader.pdf.invalidPage"),
                                      locale: .current, session.canonicalPageCount))
                    .font(.footnote).foregroundStyle(palette.danger)
            }
            if failed { Text("reader.navigation.failed").font(.footnote).foregroundStyle(palette.danger) }
            IosPdfReturnButton(session: session, palette: palette) { success in
                if success { dismiss() } else { failed = true }
            }
            if session.hasOutline {
                Picker("reader.toc", selection: $showOutline) {
                    Text("reader.pdf.thumbnails").tag(false)
                    Text("reader.pdf.chapters").tag(true)
                }.pickerStyle(.segmented).padding(.horizontal, .space2)
            }
            if showOutline, session.hasOutline { chapters }
            else { grid }
        }
        .background(palette.background.ignoresSafeArea())
        .readerActionSheet("reader.toc", palette: palette, closeIdentifier: "reader.panel.done")
    }

    private var grid: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 96), spacing: .space1Half)], spacing: .space1Half) {
                    ForEach(0..<session.canonicalPageCount, id: \.self) { index in
                        let active = index == session.pageIndex
                        Button { jump(index) } label: {
                            IosPdfThumbnail(session: session, page: index, palette: palette)
                                .frame(height: 152)
                                .overlay(RoundedRectangle(cornerRadius: .space1)
                                    .stroke(active ? palette.accent : palette.divider, lineWidth: active ? 2 : 1))
                        }
                        .buttonStyle(.plain)
                        .disabled(moving)
                        .accessibilityLabel(Text(verbatim: IosPdfReaderSession.pageNumber(index)))
                        .accessibilityAddTraits(active ? .isSelected : [])
                        .accessibilityIdentifier("reader.pdf.thumbnail.\(index)")
                        .id(index)
                    }
                }.padding(.space2)
            }
            .scrollDismissesKeyboard(.interactively)
            .onAppear { proxy.scrollTo(session.pageIndex, anchor: .center) }
        }
    }
}

/// UISlider distinguishes a deliberate release from an interrupted touch. Preview changes
/// stay local until touchUpInside, and VoiceOver increments still navigate immediately.
struct IosPdfSeekSlider: UIViewRepresentable {
    @Binding var value: Double
    let enabled: Bool
    let tint: Color
    let edit: (Bool) -> Void
    let cancel: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UISlider {
        let slider = UISlider()
        slider.minimumValue = 0
        slider.maximumValue = 1
        slider.addTarget(context.coordinator, action: #selector(Coordinator.begin), for: .touchDown)
        slider.addTarget(context.coordinator, action: #selector(Coordinator.change(_:)), for: .valueChanged)
        slider.addTarget(context.coordinator, action: #selector(Coordinator.end(_:)), for: .touchUpInside)
        slider.addTarget(context.coordinator, action: #selector(Coordinator.cancel), for: [.touchCancel, .touchUpOutside])
        slider.accessibilityIdentifier = "reader.progress"
        slider.accessibilityLabel = String(localized: "reader.progress")
        slider.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return slider
    }

    func updateUIView(_ slider: UISlider, context: Context) {
        context.coordinator.parent = self
        slider.isEnabled = enabled
        slider.tintColor = UIColor(tint)
        if !slider.isTracking { slider.value = Float(value) }
    }

    @MainActor final class Coordinator: NSObject {
        var parent: IosPdfSeekSlider
        private var tracking = false
        init(_ parent: IosPdfSeekSlider) { self.parent = parent }

        @objc func begin() { tracking = true; parent.edit(true) }
        @objc func change(_ slider: UISlider) {
            parent.value = Double(slider.value)
            if !tracking && !slider.isTracking { parent.edit(false) }
        }
        @objc func end(_ slider: UISlider) {
            guard tracking else { return }
            tracking = false
            parent.value = Double(slider.value)
            parent.edit(false)
        }
        @objc func cancel() {
            tracking = false
            parent.cancel()
        }
    }
}
