import SwiftUI
@preconcurrency import ErmaoShared

@MainActor
final class IosReaderVolumes: ObservableObject {
    let request: IosReaderLaunchRequest
    private let client: any ReaderVolumeProviding
    let downloads: DownloadCenterStore
    private let cache: IosReaderNavigationCache
    private let open: (IosReaderLaunchRequest) -> Void
    let cancel: () -> Void
    @Published private(set) var list: ErmaoShared.ReaderVolumeList?
    @Published private(set) var failed = false
    @Published var switching: String?
    @Published var switchFailed = false
    private var loading = false

    init(request: IosReaderLaunchRequest, client: any ReaderVolumeProviding, downloads: DownloadCenterStore,
         cache: IosReaderNavigationCache, open: @escaping (IosReaderLaunchRequest) -> Void, cancel: @escaping () -> Void) {
        self.request = request
        self.client = client
        self.downloads = downloads
        self.cache = cache
        self.open = open
        self.cancel = cancel
    }

    var index: Int { Int(list?.currentIndex(resourceId: request.resourceID) ?? -1) }
    var previous: ErmaoShared.ReaderVolume? { index > 0 ? list?.entries[index - 1] : nil }
    var next: ErmaoShared.ReaderVolume? {
        guard let list, index >= 0, list.entries.indices.contains(index + 1) else { return nil }
        return list.entries[index + 1]
    }
    var multiple: Bool { previous != nil || next != nil }

    func load() async {
        guard !loading, list == nil, downloads.isCurrent(request.context) else { return }
        loading = true
        failed = false
        defer { loading = false }
        let key = request.bookID
        do {
            let values = try await client.readerVolumes(context: request.context, bookID: request.bookID,
                cached: cache.volumeSnapshot(request.context, key: key))
            guard !Task.isCancelled, downloads.isCurrent(request.context) else { return }
            cache.saveVolumeSnapshot(values?.serialize(), context: request.context, key: key)
            list = values
            failed = values == nil
        } catch {
            if !Task.isCancelled { failed = true }
        }
    }

    func chapters(for id: String, page: Int) async throws -> ErmaoShared.ReaderVolumeChapters? {
        let key = "\(request.bookID)\0\(id)\0\(page)"
        let result = try await client.readerVolumeChapters(context: request.context, bookID: request.bookID,
            resourceID: id, page: page, cached: cache.volumeSnapshot(request.context, key: key))
        guard !Task.isCancelled, downloads.isCurrent(request.context) else { throw CancellationError() }
        cache.saveVolumeSnapshot(result?.serialize(), context: request.context, key: key)
        return result
    }

    func choose(_ volume: ErmaoShared.ReaderVolume, target: (any ErmaoShared.ReaderNavigationTarget)? = nil) {
        guard switching == nil, volume.id != request.resourceID, downloads.isCurrent(request.context) else { return }
        open(IosReaderLaunchRequest(context: request.context, bookID: request.bookID, resourceID: volume.id,
            displayTitle: volume.title, initialTargetPayload: target.map { ErmaoShared.PublicKt.encodeReaderLaunchTarget(target: $0) }))
    }
}

struct IosReaderVolumesPanel: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var session: IosReflowableReaderSession
    @ObservedObject var volumes: IosReaderVolumes
    let palette: ReaderPalette
    let selectCurrent: (IosReaderTocEntry) -> Void
    @State private var expanded: String?
    @State private var page = 1
    @State private var preview: ErmaoShared.ReaderVolumeChapters?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        if let list = volumes.list {
            VStack(spacing: 8) {
                summary(list)
                ScrollViewReader { proxy in
                    ReaderSettingList(palette: palette) {
                        ForEach(list.entries, id: \.id) { volume in
                            let current = volume.id == session.resourceID
                            row(volume, current: current).id(volume.id)
                                .listRowBackground(current ? palette.accent.opacity(0.1) : palette.surface)
                            if expanded == volume.id {
                                chapters(volume, current: current).listRowBackground(palette.surface)
                            }
                        }
                    }
                    .onAppear { proxy.scrollTo(session.resourceID, anchor: .center) }
                }
            }.task(id: "\(expanded ?? ""):\(page):\(attempt)") { await loadPreview() }
        } else if volumes.failed {
            Button { Task { await volumes.load() } } label: {
                ReaderPanelToolLabel(title: "reader.toc.preview_failed", symbol: "arrow.clockwise")
            }
            Spacer()
        } else {
            ProgressView("reader.toc.loading")
        }
    }

    private func summary(_ list: ErmaoShared.ReaderVolumeList) -> some View {
        let saved = list.entries.first { $0.id == session.resourceID }?.progressPercent ?? 0
        let percent = list.percent(currentId: session.resourceID, currentPercent: session.visit.consulting ? saved : session.progress * 100)
        return HStack {
            Button { if let value = volumes.previous { choose(value) } } label: {
                ReaderPanelToolLabel(title: "reader.toc.previous", symbol: "arrow.backward")
            }.disabled(volumes.previous == nil)
            Spacer()
            VStack {
                Text("reader.toc.work")
                Text((percent / 100).formatted(.percent.precision(.fractionLength(1))))
            }.font(.caption).foregroundStyle(palette.secondary)
            Spacer()
            Button { if let value = volumes.next { choose(value) } } label: {
                ReaderPanelToolLabel(title: "reader.toc.next", symbol: "arrow.forward")
            }.disabled(volumes.next == nil)
        }.padding(.horizontal).frame(minHeight: .iosMinimumTouchTarget)
    }

    private func row(_ volume: ErmaoShared.ReaderVolume, current: Bool) -> some View {
        let shown = expanded == volume.id
        let progress = current && !session.visit.consulting ? session.progress : volume.progressPercent / 100
        return HStack(spacing: 0) {
            ReaderChapterToggle(expanded: shown, palette: palette,
                                title: shown ? "reader.toc.hide_contents" : "reader.toc.open_contents") { toggle(volume.id) }
                .accessibilityValue(Text(verbatim: volume.title))
            Button { if current { toggle(volume.id) } else { choose(volume) } } label: {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: .space1) {
                        ReaderSettingIcon(symbol: "book.closed", tint: current ? palette.accent : palette.secondary)
                        Text(verbatim: volume.title).lineLimit(2).font(.subheadline)
                            .multilineTextAlignment(.leading).foregroundStyle(current ? palette.accent : palette.foreground)
                    }
                    HStack {
                        if current { Text("reader.toc.current_volume") }
                        Text(progress.formatted(.percent.precision(.fractionLength(1))))
                    }.font(.caption).foregroundStyle(palette.secondary)
                        .padding(.leading, CGFloat(ReaderSettingMetrics.settingIconSize) + .space1)
                }
                .padding(.vertical, .space1)
                .frame(maxWidth: .infinity, minHeight: CGFloat(ReaderSettingMetrics.settingRowHeight), alignment: .leading)
                .contentShape(Rectangle())
            }.accessibilityAddTraits(current ? .isSelected : [])
            VolumePreparation(downloads: volumes.downloads, request: volumes.request, id: volume.id)
        }.buttonStyle(.plain)
    }

    @ViewBuilder
    private func chapters(_ volume: ErmaoShared.ReaderVolume, current: Bool) -> some View {
        if current {
            if session.tableOfContents.isEmpty { Text("reader.toc.empty") }
            ForEach(session.tableOfContents) { entry in
                let active = session.currentNavigationEntryID == entry.id
                Button { selectCurrent(entry) } label: {
                    chapterTitle(entry.title, depth: entry.depth, current: active)
                }.buttonStyle(.plain).disabled(entry.href == nil).accessibilityAddTraits(active ? .isSelected : [])
            }
        } else if let preview {
            if preview.entries.isEmpty { Text("reader.toc.empty") }
            ForEach(preview.entries, id: \.id) { entry in
                Button { choose(volume, target: entry.target()) } label: {
                    chapterTitle(entry.title, depth: Int(entry.depth))
                }.buttonStyle(.plain).disabled(entry.target() == nil)
            }
            if preview.totalPages > 1 {
                HStack {
                    Button { setPage(page - 1) } label: {
                        PanelIcon(symbol: "chevron.backward")
                    }
                        .disabled(page == 1).accessibilityLabel(Text("reader.toc.prev_page"))
                    Spacer()
                    Text(verbatim: page.formatted() + " / " + preview.totalPages.formatted())
                    Spacer()
                    Button { setPage(page + 1) } label: {
                        PanelIcon(symbol: "chevron.forward")
                    }
                        .disabled(page >= Int(preview.totalPages)).accessibilityLabel(Text("reader.toc.next_page"))
                }.buttonStyle(.borderless).frame(minHeight: .iosMinimumTouchTarget)
            }
        } else if failed {
            Button { attempt += 1 } label: {
                ReaderPanelToolLabel(title: "reader.toc.preview_failed", symbol: "arrow.clockwise")
            }
        } else {
            ProgressView("reader.toc.loading")
        }
    }

    private func chapterTitle(_ title: String, depth: Int, current: Bool = false) -> some View {
        ReaderChapterLabel(title: title, palette: palette, current: current)
            .padding(.leading, min(72, .iosMinimumTouchTarget + CGFloat(depth) * .space1Half))
    }

    private func choose(_ volume: ErmaoShared.ReaderVolume, target: (any ErmaoShared.ReaderNavigationTarget)? = nil) {
        dismiss()
        volumes.choose(volume, target: target)
    }

    private func toggle(_ id: String) {
        expanded = expanded == id ? nil : id
        setPage(1)
    }

    private func setPage(_ value: Int) {
        page = value
        failed = false
        preview = nil
    }

    private func loadPreview() async {
        guard let id = expanded, id != session.resourceID else { return }
        failed = false
        let result = try? await volumes.chapters(for: id, page: page)
        guard !Task.isCancelled, expanded == id else { return }
        preview = result
        failed = result == nil
    }
}

private struct VolumePreparation: View {
    @ObservedObject var downloads: DownloadCenterStore
    let request: IosReaderLaunchRequest
    let id: String

    var body: some View {
        let record = downloads.record(for: id)
        if record?.isVerifiedOfflineCopy == true {
            Text("reader.toc.offline").font(.caption).foregroundStyle(.secondary)
        } else if downloads.activeManagementResourceIDs.contains(id) {
            if let record, let total = record.expectedBytes, total > 0 {
                Text((Double(record.receivedBytes) / Double(total)).formatted(.percent)).font(.caption)
            } else { ProgressView() }
            Button { downloads.pauseReaderDownload(resourceID: id) } label: {
                PanelIcon(symbol: "xmark.circle")
            }.accessibilityLabel(Text("reader.toc.cancel"))
        } else if downloads.readerFailures[id] != nil || record?.state == .failedRetryable || record?.state == .failedTerminal {
            Button { downloads.prepareVolume(id, in: request.context) } label: {
                PanelIcon(symbol: "arrow.clockwise")
            }.accessibilityLabel(Text("reader.toc.retry"))
        } else {
            Button { downloads.prepareVolume(id, in: request.context) } label: {
                PanelIcon(symbol: "arrow.down.circle")
            }.accessibilityLabel(Text("reader.toc.download"))
        }
    }
}

struct IosReaderVolumePrompts: View {
    @ObservedObject var volumes: IosReaderVolumes
    let atEnd: Bool
    let palette: ReaderPalette
    @State private var prompt = false

    var body: some View {
        VStack {
            if volumes.switching != nil {
                HStack {
                    ProgressView("reader.toc.preparing")
                    Button { volumes.cancel() } label: {
                        ReaderPanelToolLabel(title: "reader.toc.cancel", symbol: "xmark")
                    }
                }.padding(.horizontal).background(palette.surface, in: Capsule())
            }
        }
        .task(id: atEnd) {
            guard atEnd else { prompt = false; return }
            await volumes.load()
            if !Task.isCancelled, volumes.next != nil { prompt = true }
        }
        .alert("reader.toc.volume_failed", isPresented: $volumes.switchFailed) { Button("common.ok") {} }
        .sheet(isPresented: $prompt) {
            if let next = volumes.next {
                VStack(spacing: 16) {
                    HStack {
                        Text(next.title).font(.headline)
                        VolumePreparation(downloads: volumes.downloads, request: volumes.request, id: next.id)
                    }
                    ReaderActionRow(palette: palette) {
                        Button("reader.toc.stay", systemImage: "xmark", role: .cancel) { prompt = false }
                        Button("reader.toc.read_next", systemImage: "book") { prompt = false; volumes.choose(next) }
                            .buttonStyle(PanelActionStyle(palette: palette, prominent: true))
                    }
                }.padding()
                    .readerActionSheet("reader.toc.read_next", palette: palette)
                    .presentationDetents([.medium])
            }
        }
    }
}
