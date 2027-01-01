import SwiftUI

extension LibrarySort {
    var displayTitle: LocalizedStringKey {
        switch self {
        case .recentAdded: "library.sort.recentAdded"
        case .recentRead: "library.sort.recentRead"
        case .title: "library.sort.title"
        case .author: "library.sort.author"
        }
    }

    fileprivate var symbol: String {
        switch self {
        case .recentAdded: "calendar.badge.plus"
        case .recentRead: "clock"
        case .title: "book.closed"
        case .author: "person"
        }
    }
}

extension LibraryReadingStatus {
    fileprivate var displayTitle: LocalizedStringKey {
        switch self {
        case .unread: "library.reading.unread"
        case .reading: "library.reading.reading"
        case .finished: "library.reading.finished"
        }
    }

    fileprivate var symbol: String {
        switch self {
        case .unread: "eye.slash"
        case .reading: "book"
        case .finished: "checkmark.circle"
        }
    }
}

struct BookDisplayButton: View {
    let sort: LibrarySort?
    let mode: LibraryViewMode
    let status: LibraryReadingStatus?
    let chooseSort: (LibrarySort?) -> Void
    let chooseMode: (LibraryViewMode) -> Void
    let applyStatus: (LibraryReadingStatus?) -> Void
    var isShelf = false
    var downloadedOnly: Binding<Bool>? = nil
    @Environment(\.appTheme) private var theme
    @State private var presented = false
    @AccessibilityFocusState private var focused: Bool

    var body: some View {
        Button { presented = true } label: {
            Label {
                Text("books.display").appTextStyle(.callout)
            } icon: {
                Image(systemName: "slider.horizontal.3")
                    .font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
            }
            .labelStyle(.titleAndIcon)
            .foregroundStyle(theme.actionAccent)
            .padding(.horizontal, .space1Half)
            .frame(minHeight: CGFloat(PanelMetrics.settingSegmentHeight))
            .background(theme.accentSoft, in: RoundedRectangle(cornerRadius: .space1Half))
            .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
        }
        .accessibilityIdentifier(isShelf ? "shelves.display" : "library.more")
        .accessibilityFocused($focused)
        .sheet(isPresented: $presented, onDismiss: { focused = true }) {
            BookDisplayPanel(sort: sort, mode: mode, status: status, chooseSort: chooseSort,
                             chooseMode: chooseMode, applyStatus: applyStatus, isShelf: isShelf,
                             downloadedOnly: downloadedOnly)
        }
    }
}

private struct BookDisplayPanel: View {
    let sort: LibrarySort?
    let mode: LibraryViewMode
    let status: LibraryReadingStatus?
    let chooseSort: (LibrarySort?) -> Void
    let chooseMode: (LibraryViewMode) -> Void
    let applyStatus: (LibraryReadingStatus?) -> Void
    let isShelf: Bool
    let downloadedOnly: Binding<Bool>?
    private enum Row: Hashable { case sort, filter }
    @Environment(\.appTheme) private var theme
    @AccessibilityFocusState private var focusedRow: Row?
    @State private var sorting = false
    @State private var filtering = false

    var body: some View {
        CompactActionSheet(title: Text("books.display.title")) {
            PanelGroup {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: .space1Half) {
                        viewLabel.fixedSize()
                        Spacer(minLength: 0)
                        modePicker.fixedSize(horizontal: true, vertical: false)
                    }
                    VStack(alignment: .leading, spacing: .spaceHalf) {
                        viewLabel
                        modePicker
                    }
                    .padding(.vertical, .space1)
                }
                .frame(minHeight: CGFloat(PanelMetrics.settingRowHeight))
                Divider().padding(.leading, SettingsMetrics.separatorLeading)
                SettingsNavigationRow("library.sort.section", statusKey: sort?.displayTitle ?? "books.sort.default",
                                      systemImage: "arrow.up.arrow.down") { sorting = true }
                    .padding(.vertical, .spaceHalf)
                    .accessibilityIdentifier("books.sort")
                    .accessibilityFocused($focusedRow, equals: .sort)
                Divider().padding(.leading, SettingsMetrics.separatorLeading)
                SettingsNavigationRow("library.filter.action", statusKey: status?.displayTitle ?? "books.status.all",
                                      systemImage: "line.3.horizontal.decrease") { filtering = true }
                    .padding(.vertical, .spaceHalf)
                    .accessibilityIdentifier("library.filter.action")
                    .accessibilityFocused($focusedRow, equals: .filter)
                if let downloadedOnly {
                    Divider()
                    SettingsToggleRow("offline_filter", systemImage: "arrow.down.circle", isOn: downloadedOnly)
                        .padding(.vertical, .spaceHalf)
                        .accessibilityIdentifier("library.downloadedOnly")
                }
            }
        }
        .sheet(isPresented: $sorting, onDismiss: { focusedRow = .sort }) {
            CompactActionSheet(title: Text("library.sort.section"), parent: Text("books.display.title")) {
                PanelGroup {
                    if isShelf {
                        sortOption(nil)
                        Divider()
                    }
                    sortOption(.recentAdded)
                    Divider()
                    sortOption(.recentRead)
                    Divider()
                    sortOption(.title)
                    Divider()
                    sortOption(.author)
                }
            }
        }
        .sheet(isPresented: $filtering, onDismiss: { focusedRow = .filter }) {
            ReadingStatusPanel(status: status, apply: applyStatus)
        }
    }

    private var viewLabel: some View {
        HStack(spacing: SettingsMetrics.iconTitleSpacing) {
            AppRowIcon(systemImage: "square.grid.2x2")
            Text("library.view.section").appTextStyle(.callout)
        }
    }

    private var modePicker: some View {
        PanelSegments(palette: theme) {
            PanelTab(title: "library.view.grid", symbol: "square.grid.2x2", selected: mode == .grid,
                     palette: theme, labelInset: .space1Half) { chooseMode(.grid) }
                .accessibilityIdentifier("books.mode.grid")
            PanelTab(title: "library.view.list", symbol: "list.bullet", selected: mode == .list,
                     palette: theme, labelInset: .space1Half) { chooseMode(.list) }
                .accessibilityIdentifier("books.mode.list")
        }
    }

    private func sortOption(_ option: LibrarySort?) -> some View {
        AppSelectionRow(Text(option?.displayTitle ?? "books.sort.default"),
                        systemImage: option?.symbol ?? "list.number", selected: option == sort) {
            if option != sort { chooseSort(option) }
            sorting = false
        }
        .padding(.vertical, .spaceHalf)
        .accessibilityIdentifier("books.sort.\(option?.rawValue ?? "default")")
    }
}

private struct ReadingStatusPanel: View {
    let apply: (LibraryReadingStatus?) -> Void
    @State private var draft: LibraryReadingStatus?
    @Environment(\.dismiss) private var dismiss

    init(status: LibraryReadingStatus?, apply: @escaping (LibraryReadingStatus?) -> Void) {
        _draft = State(initialValue: status)
        self.apply = apply
    }

    var body: some View {
        CompactActionSheet(title: Text("library.filter.reading.section"), parent: Text("books.display.title")) {
            PanelGroup {
                option(nil)
                Divider()
                option(.unread)
                Divider()
                option(.reading)
                Divider()
                option(.finished)
            }
            PrimaryActionButton("library.filter.apply", systemImage: "checkmark") {
                apply(draft)
                dismiss()
            }
            .accessibilityIdentifier("books.status.apply")
        }
    }

    private func option(_ value: LibraryReadingStatus?) -> some View {
        AppSelectionRow(Text(value?.displayTitle ?? "books.status.all"),
                        systemImage: value?.symbol ?? "books.vertical", selected: value == draft) { draft = value }
            .padding(.vertical, .spaceHalf)
            .accessibilityIdentifier("books.status.\(value?.rawValue ?? "all")")
    }
}

struct ReadingStatusFilter: View {
    let status: LibraryReadingStatus?
    let remove: () -> Void
    private var label: LocalizedStringKey { status?.displayTitle ?? "offline_filter" }
    @Environment(\.appTheme) private var theme

    var body: some View {
        Button(action: remove) {
            HStack(spacing: .space1) {
                Text(label).appTextStyle(.label)
                Image(systemName: "xmark")
                    .font(.system(size: CGFloat(PanelMetrics.settingChevronSize), weight: .medium))
                    .accessibilityHidden(true)
            }
            .foregroundStyle(theme.actionAccent)
            .padding(.horizontal, .space1Half)
            .frame(minHeight: CGFloat(PanelMetrics.settingSegmentHeight))
            .background(theme.accentSoft, in: Capsule())
            .frame(minHeight: .iosMinimumTouchTarget)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(status == nil ? "library.downloaded.remove" : "books.status.remove")
        .accessibilityLabel(Text("library.filter.clearApplied") + Text(" ") + Text(label))
    }
}
