import Foundation
@preconcurrency import ErmaoShared

actor SharedShelfClient: ShelfClient {
    private let repository: any ErmaoShared.ShelfRepository

    init(repository: any ErmaoShared.ShelfRepository) {
        self.repository = repository
    }

    func fetchShelves(context: ContentRequestContext, bookID: String) async throws -> BookShelfOptions {
        let result = try await repository.loadShelves(
            context: sharedContext(context),
            bookId: bookID
        )
        guard let content = result as? ErmaoShared.ShelfResultContent<ErmaoShared.BookShelfSelection>,
              let selection = content.value else {
            throw mapFailure(result)
        }
        return BookShelfOptions(
            context: context, bookID: selection.bookId,
            shelves: selection.shelves.map { ShelfOption(id: $0.id, name: $0.name) },
            initialIDs: selection.initialShelfIds,
            supportsAtomicChanges: selection.supportsAtomicChanges
        )
    }

    func saveShelves(context: ContentRequestContext, options: BookShelfOptions, selectedIDs: Set<String>) async throws {
        let selection = ErmaoShared.BookShelfSelection(
            context: sharedContext(options.context), bookId: options.bookID,
            shelves: options.shelves.map {
                ErmaoShared.ShelfSummary(id: $0.id, name: $0.name, containsBook: options.initialIDs.contains($0.id))
            },
            supportsAtomicChanges: options.supportsAtomicChanges
        )
        let result = try await repository.saveMemberships(
            context: sharedContext(context),
            selection: selection,
            selectedShelfIds: selectedIDs
        )
        if result is ErmaoShared.ShelfResultContent<AnyObject> { return }
        throw mapFailure(result)
    }

    private func sharedContext(_ value: ContentRequestContext) -> ErmaoShared.ShelfRequestContext {
        ErmaoShared.PublicKt.createShelfRequestContext(
            profileId: value.profileID,
            displayName: value.profileDisplayName,
            baseUrl: value.baseURL,
            serverIdentity: value.serverIdentity,
            acceptsInsecureTls: value.acceptsInsecureTLS,
            userId: value.userID,
            authorizationVersion: value.authorizationVersion
        )
    }

    private func mapFailure(_ result: Any) -> ContentClientError {
        guard let failure = result as? ErmaoShared.ShelfResultFailure else { return .invalidResponse }
        switch failure.error.kind {
        case .unauthorized: return .unauthorized
        case .offline: return .offline
        case .inaccessible: return .inaccessible
        default: return .transport
        }
    }
}
