import Foundation
@preconcurrency import ErmaoShared

extension LibrarySort {
    var shared: ErmaoShared.LibrarySort {
        switch self {
        case .recentAdded: .recentlyadded
        case .recentRead: .recentlyread
        case .title: .title
        case .author: .author
        }
    }

    init?(_ value: ErmaoShared.LibrarySort) {
        switch value {
        case .recentlyadded: self = .recentAdded
        case .recentlyread: self = .recentRead
        case .title: self = .title
        case .author: self = .author
        default: return nil
        }
    }
}

extension LibraryReadingStatus {
    var shared: ErmaoShared.ReadingStatus {
        switch self {
        case .unread: .unread
        case .reading: .reading
        case .finished: .finished
        }
    }
}

extension LibraryViewMode {
    var shared: ErmaoShared.LibraryViewMode { self == .grid ? .grid : .list }
}

/// UserDefaults owns device storage only. Scoping, defaults and encoding come from KMP.
@MainActor
struct BookDisplayPreferences {
    private let defaults: UserDefaults
    private let key: String
    private let isShelf: Bool

    init(context: ContentRequestContext, shelfID: String?, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        isShelf = shelfID != nil
        key = ErmaoShared.BookDisplayPreferences.shared.storageKey(
            serverIdentity: context.serverIdentity, userId: context.userID,
            authorizationVersion: context.authorizationVersion, shelfId: shelfID
        )
    }

    func read() -> (sort: LibrarySort?, viewMode: LibraryViewMode) {
        let preference = ErmaoShared.BookDisplayPreferences.shared.decode(
            value: defaults.string(forKey: key), shelf: isShelf
        )
        return (preference.sort.flatMap { LibrarySort($0) }, preference.viewMode == .list ? .list : .grid)
    }

    func save(sort: LibrarySort?, viewMode: LibraryViewMode) {
        let value = ErmaoShared.BookDisplayPreferences.shared.encode(sort: sort?.shared, viewMode: viewMode.shared)
        defaults.set(value, forKey: key)
    }
}
