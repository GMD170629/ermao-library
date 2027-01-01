import SwiftUI
import UIKit
@preconcurrency import ErmaoShared

enum BookCoverLayout {
    static let horizontalCardWidth: CGFloat = 104
    static let aspectRatio = CGFloat(GeneratedDesignTokens.Cover.aspectWidth / GeneratedDesignTokens.Cover.aspectHeight)
    static let horizontalCardHeight = horizontalCardWidth / aspectRatio
}

struct BookCoverView: View {
    let reference: CoverReference?
    let title: String
    let context: ContentRequestContext
    let client: any ContentClient
    let cache: AuthenticatedCoverCache
    var cornerRadius: CGFloat = CGFloat(GeneratedDesignTokens.Radii.coverCompact)
    var managementTarget: NativeManagementTarget? = nil
    var progress: Double? = nil
    var aspectRatio = BookCoverLayout.aspectRatio
    var isAudio = false
    var offlineBookID: String?
    @Environment(\.offlineArtwork) private var offlineArtwork
    @Environment(\.managementRevision) private var managementRevision

    @Environment(\.appTheme) private var theme
    @State private var image: UIImage?
    @State private var imageIdentity: String?
    private var requestIdentity: String { "\(context.namespaceKey)|\(reference?.path ?? "")|\(managementRevision)" }
    @State private var coverLoadIssue: ContentClientError?

    private var fallbackCover: some View {
        GeometryReader { frame in
            let side = max(1, min(frame.size.width, frame.size.height))
            ZStack {
                LinearGradient(
                    colors: [theme.accentSoft, theme.surfaceRaised],
                    startPoint: .topLeading, endPoint: .bottomTrailing
                )
                if isAudio {
                    Circle().fill(theme.surface.opacity(0.7))
                        .frame(width: side * 0.65)
                    Image(systemName: "waveform")
                        .font(.system(size: side * 0.32, weight: .medium))
                        .foregroundStyle(theme.actionAccent)
                } else {
                    HStack(spacing: 0) {
                        Rectangle().fill(theme.brandAccent.opacity(0.14))
                            .frame(width: side * 0.06)
                        VStack(alignment: .leading, spacing: .spaceHalf) {
                            if side >= 80, !title.isEmpty {
                                Text(verbatim: title)
                                    .font(.system(size: min(22, side * 0.13), weight: .semibold, design: .serif))
                                    .foregroundStyle(theme.textPrimary)
                                    .lineLimit(3)
                                    .multilineTextAlignment(.leading)
                                Spacer(minLength: 0)
                            }
                            Image(systemName: "book")
                                .font(.system(size: side * (side >= 80 ? 0.22 : 0.38)))
                                .foregroundStyle(theme.actionAccent)
                        }
                        .frame(maxWidth: .infinity, alignment: side >= 80 ? .leading : .center)
                        .padding(side * 0.10)
                        .padding(.bottom, (progress ?? 0) > 0 ? .space1Half : 0)
                    }
                }
            }
        }
    }

    var body: some View {
        theme.surface
            .aspectRatio(aspectRatio, contentMode: .fit)
            .overlay {
                if imageIdentity == requestIdentity, let image {
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFit()
                } else {
                    fallbackCover.accessibilityHidden(true)
                }
            }
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        .shadow(color: theme.textPrimary.opacity(0.10), radius: 4, x: 0, y: 2)
        .overlay(alignment: .bottom) {
            if let progress, progress > 0 {
                CoverProgressView(progress: progress)
                    .padding(.horizontal, CGFloat(GeneratedDesignTokens.Progress.coverHorizontalInset))
                    .padding(.vertical, .spaceHalf)
                    .padding(.horizontal, .spaceHalf)
                    .padding(.bottom, .spaceHalf)
            }
        }
        .accessibilityLabel(Text(title))
        .overlay(alignment: .topTrailing) {
            if let id = offlineBookID ?? (managementTarget?.kind == .book ? managementTarget?.bookID : nil) {
                OfflineCoverMark(copy: offlineArtwork.copies?.book(id: id), offline: offlineArtwork.offline)
            }
        }
        .modifier(OptionalManagementCover(target: managementTarget))
        .task(id: requestIdentity) {
            image = nil
            imageIdentity = requestIdentity
            coverLoadIssue = nil
            guard let reference, !reference.path.isEmpty else { return }
            let cacheable = ErmaoShared.PublicKt.hasVersionedCover(apiPath: reference.path)
            let key = "cover|\(ErmaoShared.PublicKt.smallCoverRequestPath(apiPath: reference.path))"
            do {
                if cacheable, let cached = try await cache.load(namespace: context.namespaceKey, key: key),
                   let decoded = UIImage(data: cached) {
                    guard !Task.isCancelled else { return }
                    image = decoded
                    return
                }
            } catch {
                image = nil
            }
            let data: Data
            do {
                data = try await client.fetchCoverData(context: context, reference: reference)
            } catch let error as ContentClientError {
                coverLoadIssue = error
                return
            } catch {
                coverLoadIssue = .transport
                return
            }
            guard !Task.isCancelled, let decoded = UIImage(data: data) else { return }
            image = decoded
            if cacheable { try? await cache.save(data, namespace: context.namespaceKey, key: key) }
        }
    }
}

private struct OfflineCoverMark: View {
    let copy: ErmaoShared.OfflineBookCopies?
    let offline: Bool
    @Environment(\.appTheme) private var theme
    @Environment(\.locale) private var locale

    var body: some View {
        let status = copy?.status ?? .onlineonly
        if status != .onlineonly || offline {
            Group {
                if let copy, status == .partial {
                    Text(verbatim: "\(copy.downloaded)/\(copy.total)")
                        .monospacedDigit()
                        .accessibilityLabel(Text(verbatim: String(
                            format: localizedAppString("offline_count", locale: locale), locale: locale,
                            Int(copy.downloaded), Int(copy.total)
                        )))
                } else {
                    let icon = symbol(status)
                    Image(systemName: icon.0).accessibilityLabel(Text(icon.1))
                }
            }
            .font(.caption.weight(.semibold))
            .lineLimit(1)
            .minimumScaleFactor(0.7)
            .foregroundStyle(status == .partial ? theme.textPrimary : theme.actionAccent)
            .padding(.spaceHalf)
            .background(theme.surfaceRaised.opacity(0.96), in: Capsule())
            .padding(.spaceHalf)
            .allowsHitTesting(false)
        }
    }

    private func symbol(_ status: ErmaoShared.OfflineCopyStatus) -> (String, LocalizedStringKey) {
        switch status {
        case .ready: ("checkmark", "offline_ready")
        case .downloading: ("arrow.down", "offline_preparing")
        case .paused: ("pause.fill", "offline_paused")
        case .failed: ("exclamationmark.circle", "offline_failed")
        case .invalid: ("exclamationmark.circle", "offline_invalid")
        case .outdated: ("arrow.triangle.2.circlepath", "offline_outdated")
        default: ("icloud.slash", "offline_online_only")
        }
    }
}

struct CoverProgressView: View {
    let progress: Double
    @Environment(\.appTheme) private var theme

    var body: some View {
        if progress >= 100 {
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: CGFloat(PanelMetrics.settingCheckSize)))
                .foregroundStyle(theme.brandAccent)
                .accessibilityLabel(Text("library.progress.finished"))
        } else if progress > 0 {
            ProgressView(value: min(100, max(0, progress)), total: 100)
                .progressViewStyle(.linear)
                .tint(theme.brandAccent)
                .frame(height: CGFloat(GeneratedDesignTokens.Progress.coverHeight))
                .accessibilityValue(Text(progress / 100, format: .percent.precision(.fractionLength(0))))
        }
    }
}

/// Prefer the catalog subtitle boundary only if both lines fit the available width.
struct BookIdentityTitle: View {
    let title: String
    var role: AppTextRole = .callout
    var lines: Int? = nil

    var body: some View {
        let split = Int(ErmaoShared.PublicKt.bookSubtitleBreakOffset(title: title))
        ViewThatFits(in: .horizontal) {
            if split > 0 {
                Text(verbatim: title).fixedSize()
                let index = String.Index(utf16Offset: split, in: title)
                VStack(alignment: .leading, spacing: 0) {
                    Text(verbatim: String(title[..<index]).trimmingCharacters(in: .whitespaces))
                    Text(verbatim: String(title[index...]))
                }.fixedSize()
            }
            Text(verbatim: title).lineLimit(lines).fixedSize(horizontal: false, vertical: true)
        }
        .appTextStyle(role)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: title))
    }
}

struct BookGridTile: View {
    let work: BookCard
    let context: ContentRequestContext
    let client: any ContentClient
    let cache: AuthenticatedCoverCache
    var titleLines = 2
    @Environment(\.appTheme) private var theme

    var body: some View {
        VStack(alignment: .leading, spacing: .spaceHalf) {
            BookCoverView(reference: work.cover, title: work.title, context: context,
                          client: client, cache: cache,
                          managementTarget: .book(work.id, work.title, completed: work.completed),
                          progress: work.progress)
                .fixedSize(horizontal: false, vertical: true)
            Text(verbatim: work.title)
                .appTextStyle(.label)
                .lineLimit(titleLines)
                .fontWeight(.semibold)
                .foregroundStyle(theme.textPrimary)
            if !work.displayAuthor.isEmpty {
                Text(verbatim: work.displayAuthor)
                    .appTextStyle(.caption)
                    .lineLimit(1)
                    .foregroundStyle(theme.textSecondary)
            }
        }
        .contentShape(Rectangle())
    }
}

struct WorkGrid: View {
    let works: [BookCard]
    let context: ContentRequestContext
    let client: any ContentClient
    let cache: AuthenticatedCoverCache
    let columns: Int
    let onSelect: (String) -> Void
    var onAppearWork: ((String) -> Void)?

    @Environment(\.appTheme) private var theme

    private var gridColumns: [GridItem] {
        Array(repeating: GridItem(.flexible(), spacing: .space2, alignment: .top), count: columns)
    }

    var body: some View {
        LazyVGrid(columns: gridColumns, alignment: .leading, spacing: .space3) {
            ForEach(works) { work in
                Button {
                    onSelect(work.id)
                } label: {
                    BookGridTile(work: work, context: context, client: client, cache: cache)
                }
                .buttonStyle(.borderless)
                .bookManagementMenu(.book(work.id, work.title, completed: work.completed))
                .accessibilityIdentifier("work.\(work.id)")
                .accessibilityLabel(Text(accessibilityLabel(for: work)))
                .onAppear { onAppearWork?(work.id) }
            }
        }
    }

    private func accessibilityLabel(for work: BookCard) -> String {
        if let progress = work.progress, progress > 0 {
            return String(
                format: String(localized: "library.book.accessibility.progress"),
                locale: .current,
                work.title,
                work.displayAuthor,
                Int(progress)
            )
        }
        return "\(work.title), \(work.displayAuthor)"
    }
}

struct WorkList: View {
    let works: [BookCard]
    let context: ContentRequestContext
    let client: any ContentClient
    let cache: AuthenticatedCoverCache
    let onSelect: (String) -> Void
    var onAppearWork: ((String) -> Void)?
    var coverWidth: CGFloat = 56
    var titleLines = 2
    var rowSpacing: CGFloat = .space1

    @Environment(\.appTheme) private var theme

    var body: some View {
        LazyVStack(spacing: 0) {
            ForEach(works) { work in
                Button { onSelect(work.id) } label: {
                    HStack(spacing: .space2) {
                        BookCoverView(
                            reference: work.cover,
                            title: work.title,
                            context: context,
                            client: client,
                            cache: cache,
                            managementTarget: .book(work.id, work.title, completed: work.completed),
                            progress: work.progress
                        )
                        .frame(width: coverWidth)
                        VStack(alignment: .leading, spacing: .spaceHalf) {
                            BookIdentityTitle(title: work.title, lines: titleLines)
                            if !work.displayAuthor.isEmpty {
                                Text(work.displayAuthor)
                                    .appTextStyle(.label)
                                    .foregroundStyle(theme.textSecondary)
                                    .lineLimit(2)
                            }
                        }
                        Spacer(minLength: 0)
                        Image(systemName: "chevron.forward")
                            .font(.system(size: CGFloat(PanelMetrics.settingChevronSize)))
                            .foregroundStyle(theme.textTertiary)
                            .accessibilityHidden(true)
                    }
                    .padding(.vertical, rowSpacing)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .bookManagementMenu(.book(work.id, work.title, completed: work.completed))
                .accessibilityIdentifier("work.\(work.id)")
                .onAppear { onAppearWork?(work.id) }
                Divider()
            }
        }
    }
}

struct ContentStatusView: View {
    let systemImage: String
    let title: LocalizedStringKey
    let message: LocalizedStringKey
    var actionTitle: LocalizedStringKey?
    var action: (() -> Void)?

    @Environment(\.appTheme) private var theme

    var body: some View {
        VStack(spacing: .space1Half) {
            Image(systemName: systemImage)
                .font(.system(size: 40, weight: .light))
                .foregroundStyle(theme.textTertiary)
                .accessibilityHidden(true)
            Text(title).appTextStyle(.headline)
            Text(message)
                .appTextStyle(.callout)
                .foregroundStyle(theme.textSecondary)
                .multilineTextAlignment(.center)
            if let actionTitle, let action {
                Button(actionTitle, action: action)
                    .buttonStyle(.bordered)
                    .tint(theme.actionAccent)
            }
        }
        .padding(.space3)
        .frame(maxWidth: .infinity)
    }
}

struct PaginationStatusView: View {
    let isLoading: Bool
    let hasError: Bool
    let retry: () -> Void

    @Environment(\.appTheme) private var theme

    var body: some View {
        Group {
            if isLoading {
                ProgressView().accessibilityLabel(Text("common.loading"))
            } else if hasError {
                HStack(spacing: .space1Half) {
                    Image(systemName: "wifi.exclamationmark")
                        .font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
                        .foregroundStyle(theme.textTertiary)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: .spaceHalf) {
                        Text("library.pagination.error")
                            .appTextStyle(.label)
                        Text("library.pagination.error.message")
                            .appTextStyle(.caption)
                            .foregroundStyle(theme.textSecondary)
                    }
                    Spacer()
                    Button("common.retry", action: retry)
                        .appTextStyle(.label)
                        .foregroundStyle(theme.actionAccent)
                        .frame(minHeight: .iosMinimumTouchTarget)
                }
                .padding(.top, .space1)
                .overlay(alignment: .top) {
                    Divider()
                }
            }
        }
        .padding(.vertical, .space2)
    }
}

/// Shared, stateless layout for content identity, inline actions and supporting text.
struct ContentListRow<Cover: View, Actions: View, Description: View>: View {
    let title: String
    @ViewBuilder var cover: () -> Cover
    @ViewBuilder var actions: () -> Actions
    @ViewBuilder var description: () -> Description
    @Environment(\.appTheme) private var theme

    var body: some View {
        HStack(alignment: .center, spacing: .space1 + .spaceHalf) {
            cover()
                .frame(width: .iosMinimumTouchTarget)
                .background(theme.surface)
        .aspectRatio(BookCoverLayout.aspectRatio, contentMode: .fit)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: .spaceHalf) {
                Text(title).appTextStyle(.callout).foregroundStyle(theme.textPrimary)
                    .lineLimit(2).truncationMode(.tail)
                    .frame(maxWidth: .infinity, alignment: .leading)
                VStack(alignment: .leading, spacing: .spaceHalf) { description() }
                    .appTextStyle(.caption).foregroundStyle(theme.textSecondary)
            }
            HStack(spacing: 0) { actions() }
        }
        .padding(.vertical, .space1)
    }
}
