import Foundation
import SwiftUI
import CryptoKit
import OSLog
import Combine
@preconcurrency import ErmaoShared

struct IosReaderLaunchRequest: Identifiable, Equatable, Sendable {
    let context: ContentRequestContext
    let bookID: String
    let resourceID: String
    let displayTitle: String
    let managedDownloadRecordID: String?
    var initialTargetPayload: String?
    var startSpeech: Bool
    var noteID: String?

    init(
        context: ContentRequestContext,
        bookID: String,
        resourceID: String,
        displayTitle: String,
        managedDownloadRecordID: String? = nil,
        initialTargetPayload: String? = nil,
        startSpeech: Bool = false,
        noteID: String? = nil
    ) {
        self.context = context
        self.bookID = bookID
        self.resourceID = resourceID
        self.displayTitle = displayTitle
        self.managedDownloadRecordID = managedDownloadRecordID
        self.initialTargetPayload = initialTargetPayload
        self.startSpeech = startSpeech
        self.noteID = noteID
    }

    var id: String { "\(context.namespaceKey)|\(resourceID)" }
}

struct IosReaderNavigationSnapshot: Codable {
    struct Unit: Codable {
        let id: String
        let title: String
        let href: String?
    }

    struct ComicPage: Codable {
        let href: String
        let mediaType: String
        let width: Int?
        let height: Int?
        let title: String?
    }

    let units: [Unit]
    let comicPages: [ComicPage]
    struct PdfPage: Codable {
        let pageIndex: Int32
        let title: String
    }
    // Index-less titles from older caches cannot identify a physical page.
    let pdfPages: [PdfPage]?
    let pageCount: Int?
}

final class IosReaderNavigationCache {
    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    func save(
        serverIdentity: String,
        userID: String,
        resourceID: String,
        bootstrap: ErmaoShared.ReaderBootstrap
    ) {
        let previous = load(serverIdentity: serverIdentity, userID: userID, resourceID: resourceID)
        let comicPageLimit = Int(clamping: ErmaoShared.PublicKt.readerSafetyComicPageMaxCount())
        let pdfPageLimit = Int(clamping: ErmaoShared.PublicKt.readerSafetyPdfPageMaxCount())
        let units = bootstrap.units.isEmpty ? previous?.units ?? [] : bootstrap.units.prefix(20_000).map {
            IosReaderNavigationSnapshot.Unit(id: $0.id, title: $0.title, href: $0.href)
        }
        let comicPages = bootstrap.comicPages.isEmpty
            ? previous?.comicPages ?? []
            : bootstrap.comicPages.prefix(comicPageLimit).map {
                IosReaderNavigationSnapshot.ComicPage(
                    href: $0.resourceHref,
                    mediaType: $0.mediaType,
                    width: $0.width.map { Int($0.intValue) },
                    height: $0.height.map { Int($0.intValue) },
                    title: $0.title
                )
            }
        let pdfPages = bootstrap.pdfPages.prefix(pdfPageLimit).map {
            IosReaderNavigationSnapshot.PdfPage(pageIndex: $0.pageIndex, title: $0.title)
        }
        let snapshot = IosReaderNavigationSnapshot(
            units: units,
            comicPages: comicPages,
            pdfPages: pdfPages,
            pageCount: bootstrap.pageCount?.intValue ?? previous?.pageCount
        )
        guard let data = try? JSONEncoder().encode(snapshot) else { return }
        defaults.set(data, forKey: key(serverIdentity: serverIdentity, userID: userID, resourceID: resourceID))
    }

    func load(serverIdentity: String, userID: String, resourceID: String) -> IosReaderNavigationSnapshot? {
        guard let data = defaults.data(
            forKey: key(serverIdentity: serverIdentity, userID: userID, resourceID: resourceID)
        ) else { return nil }
        return try? JSONDecoder().decode(IosReaderNavigationSnapshot.self, from: data)
    }

    /// Navigation snapshots are private Reader state. Use the account prefix
    /// so clearing one namespace cannot remove another account's snapshots.
    func clear(serverIdentity: String, userID: String) {
        let prefix = "reader.navigation.v2.\(accountDigest(serverIdentity: serverIdentity, userID: userID))."
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix(prefix) {
            defaults.removeObject(forKey: key)
        }
    }

    func volumeSnapshot(_ context: ContentRequestContext, key id: String) -> String? {
        defaults.string(forKey: key(serverIdentity: context.serverIdentity, userID: context.userID,
                                    resourceID: context.namespaceKey + "\0volumes\0" + id))
    }

    func saveVolumeSnapshot(_ value: String?, context: ContentRequestContext, key id: String) {
        defaults.set(value, forKey: key(serverIdentity: context.serverIdentity, userID: context.userID,
                                       resourceID: context.namespaceKey + "\0volumes\0" + id))
    }

    private func key(serverIdentity: String, userID: String, resourceID: String) -> String {
        return "reader.navigation.v2.\(accountDigest(serverIdentity: serverIdentity, userID: userID)).\(resourceDigest(resourceID))"
    }

    private func accountDigest(serverIdentity: String, userID: String) -> String {
        SHA256.hash(data: Data("\(serverIdentity)\0\(userID)".utf8))
            .map { String(format: "%02x", $0) }.joined()
    }

    private func resourceDigest(_ resourceID: String) -> String {
        SHA256.hash(data: Data(resourceID.utf8))
            .map { String(format: "%02x", $0) }.joined()
    }
}

@MainActor
final class IosReaderComposition: ObservableObject {
    private static let logger = Logger(subsystem: "com.ermao.library", category: "MobileReader")
    private let cookieStore: KeychainCookiePayloadStore
    private let managedStore: IosManagedPublicationStore
    private let deviceIdentity: IosReaderDeviceIdentity
    private let completedDownloads: any CompletedDownloadProviding
    fileprivate let navigationCache = IosReaderNavigationCache()
    fileprivate let downloads: DownloadCenterStore?
    fileprivate let contentClient: (any ContentClient)?
    fileprivate let coverCache: AuthenticatedCoverCache?
    private let workManagement: (any ErmaoShared.WorkManagementRepository)?

    init(
        cookieStore: KeychainCookiePayloadStore,
        completedDownloads: any CompletedDownloadProviding,
        downloads: DownloadCenterStore? = nil,
        contentClient: (any ContentClient)? = nil,
        coverCache: AuthenticatedCoverCache? = nil,
        workManagement: (any ErmaoShared.WorkManagementRepository)? = nil
    ) throws {
        self.workManagement = workManagement
        self.cookieStore = cookieStore
        self.completedDownloads = completedDownloads
        self.downloads = downloads
        self.contentClient = contentClient
        self.coverCache = coverCache
        managedStore = try IosManagedPublicationStore()
        deviceIdentity = IosReaderDeviceIdentity()
    }

    func makeHost(request: IosReaderLaunchRequest) -> IosReaderBootstrapHost {
        IosReaderBootstrapHost(request: request, composition: self)
    }

    weak var audio: AudioPlaybackRuntime?
    @Published private(set) var listening: IosReflowableReaderSession?
    private(set) var listeningRequest: IosReaderLaunchRequest?
    private var releaseTask: Task<Void, Never>?

    private func playbackChanged(_ reader: IosReflowableReaderSession, request: IosReaderLaunchRequest) {
        guard let speech = reader.speech else { return }
        if speech.retained {
            if listening !== reader { listening?.speech?.stop() }
            var returnRequest = request
            returnRequest.startSpeech = false
            returnRequest.noteID = nil
            listeningRequest = returnRequest
            listening = reader
            audio?.presentSpeech(speech, title: reader.displayTitle)
        } else if listening === reader && !speech.active {
            audio?.dismissSpeech(speech)
            listening = nil
            listeningRequest = nil
            if reader.detached {
                let prior = releaseTask
                releaseTask = Task {
                    await prior?.value
                    do { try await reader.close() }
                    catch { Self.logger.error("Speech close failed: \(error, privacy: .private)") }
                }
            }
        }
    }

    fileprivate func reattach(_ request: IosReaderLaunchRequest) -> IosReflowableReaderSession? {
        guard let listening, listening.detached, listeningRequest?.id == request.id,
              listeningRequest?.context.connectionKey == request.context.connectionKey,
              request.initialTargetPayload == nil, downloads?.isCurrent(request.context) != false else { return nil }
        listening.reattach(startSpeech: request.startSpeech, noteID: request.noteID)
        return listening
    }

    private weak var activeHost: IosReaderBootstrapHost?

    fileprivate func didStart(_ host: IosReaderBootstrapHost) {
        activeHost = host
    }

    func closeActiveReader() async {
        listening?.speech?.stop()
        await activeHost?.shutdown()
        await releaseTask?.value
        releaseTask = nil
        activeHost = nil
    }

    fileprivate func didClose(_ host: IosReaderBootstrapHost) {
        if activeHost === host { activeHost = nil }
    }

    private func readerProfile(_ context: ContentRequestContext) -> ErmaoShared.ServerProfile {
        ErmaoShared.PublicKt.createReaderServerProfile(
            id: context.profileID,
            displayName: context.profileDisplayName,
            baseUrl: context.baseURL,
            serverIdentity: context.serverIdentity,
            isActive: true,
            acceptsInsecureTls: context.acceptsInsecureTLS
        )
    }

    func noteShelf(context: ContentRequestContext) -> ErmaoShared.ReaderNoteShelf {
        let storage = IosReaderNoteStorage(serverIdentity: context.serverIdentity, userID: context.userID,
                                           authorizationVersion: context.authorizationVersion)
        let sync = IosCompositionKt.createIosReaderBookmarkSyncPort(cookieStore: cookieStore, profile: readerProfile(context))
        return ErmaoShared.ReaderNoteShelf(storage: storage, port: sync.notes)
    }

    func flushNotes(context: ContentRequestContext) async {
        let retained = listeningRequest?.context.namespaceKey == context.namespaceKey ? listening : nil
        retained?.textTools?.retryIfNeeded()
        do {
            try await noteShelf(context: context).flush(excluding: retained?.resourceID)
        } catch {
            if !Task.isCancelled { Self.logger.error("Note sync failed: \(error, privacy: .private)") }
        }
    }

    fileprivate func bootstrap(
        _ request: IosReaderLaunchRequest,
        streamDescriptor: DownloadDescriptor? = nil,
        comicPassword: String? = nil,
        preparedCover: ErmaoShared.ComicVolumeOpening? = nil
    ) async throws -> IosReaderSession {
        let namespace = ErmaoShared.PublicKt.createReaderSyncNamespace(
            serverIdentity: request.context.serverIdentity,
            userId: request.context.userID,
            authorizationVersion: request.context.authorizationVersion
        )
        let profile = readerProfile(request.context)
        let upstream = IosCompositionKt.createIosReaderBootstrapGateway(cookieStore: cookieStore)
        let gateway = preparedCover?.bootstrapGateway(fallback: upstream) ?? upstream
        var launchArtifact: CompletedDownloadFile?
        if let recordID = request.managedDownloadRecordID {
            guard let artifact = try await completedDownloads.completedFile(
                recordID: recordID,
                namespace: request.context.namespaceKey
            ), artifact.resourceID == request.resourceID else {
                throw IosReaderFailure(code: .resourceMissing)
            }
            if let copy = downloads?.records.first(where: {
                $0.namespace == request.context.namespaceKey && $0.id == recordID
            })?.verifiedSharedArtifact {
                let accepted = try await OfflineServices.shared.library.accepts(artifact: copy)
                guard accepted.boolValue else { throw IosReaderFailure(code: .resourceMissing) }
            }
            if let failure = ReaderAdmission.shared.localFailure(format: artifact.sourceFormat, bytes: artifact.byteCount) {
                throw IosReaderFailure(code: IosReaderFailureCode(sharedCode: failure))
            }
            launchArtifact = artifact
            Self.logger.notice(
                "reader_start platform=ios format=\(artifact.sourceFormat, privacy: .public) entry=download_center stage=artifact_verified code=READER_LOCAL_ARTIFACT_VERIFIED"
            )
        } else {
            launchArtifact = nil
        }
        var launchArtifactFailure: IosReaderFailure?
        if let launchArtifact {
            let artifactFormat = Self.completedFileSourceFormat(
                launchArtifact.sourceFormat
            )
            if let artifactFormat, Self.hasCompleteReaderEngine(for: artifactFormat) {
                await managedStore.bindCompleted(IosManagedPublication(
                    resourceID: launchArtifact.resourceID, displayTitle: launchArtifact.displayTitle,
                    fileURL: launchArtifact.fileURL, byteCount: launchArtifact.byteCount,
                    bookID: launchArtifact.bookID, assetID: launchArtifact.assetID,
                    namespace: request.context.namespaceKey, sourceFormat: artifactFormat
                ))
            } else {
                launchArtifactFailure = IosReaderFailure(code: .unsupportedFormat)
            }
        }
        let opensVerifiedLocalArtifact = launchArtifact != nil
        let bootstrapRequest = ErmaoShared.ReaderBootstrapRequest(
            profile: profile,
            namespace: namespace,
            resourceId: request.resourceID,
            comicPassword: opensVerifiedLocalArtifact ? nil : comicPassword.map { ErmaoShared.ComicArchivePassword(value: $0) }
        )
        let result: ErmaoShared.ReaderBootstrapResult?
        let bootstrapFailure: IosReaderFailure?
        if opensVerifiedLocalArtifact {
            // Restore from the local v5 store. Remote position checks start after the first frame.
            result = nil
            bootstrapFailure = nil
            Self.logger.notice(
                "reader_start platform=ios format=local entry=download stage=bootstrap_optional code=READER_LOCAL_CONTENT"
            )
        } else {
            do {
                result = try await gateway.load(request: bootstrapRequest)
                if let failure = result as? ErmaoShared.ReaderBootstrapResultFailure {
                    bootstrapFailure = IosReaderFailure(
                        code: IosReaderFailureCode(sharedCode: failure.readerErrorCode)
                    )
                } else {
                    bootstrapFailure = nil
                }
            } catch {
                result = nil
                bootstrapFailure = IosReaderFailure(code: .engineError, underlyingError: error as NSError)
            }
        }
        let onlineBootstrap = (result as? ErmaoShared.ReaderBootstrapResultContent)?.value
        if let onlineBootstrap {
            if !opensVerifiedLocalArtifact, let assetID = onlineBootstrap.resource.assetId {
                try await managedStore.removeAutomaticReplica(resourceID: request.resourceID, assetID: assetID,
                                                              namespace: request.context.namespaceKey)
            }
            navigationCache.save(
                serverIdentity: request.context.serverIdentity,
                userID: request.context.userID,
                resourceID: request.resourceID,
                bootstrap: onlineBootstrap
            )
        }
        let cachedNavigation = navigationCache.load(
            serverIdentity: request.context.serverIdentity,
            userID: request.context.userID,
            resourceID: request.resourceID
        )
        let target: ErmaoShared.ReaderProgressSyncTarget
        let exactSourceFormat: ErmaoShared.ReaderSourceFormat
        let remoteSnapshot: ErmaoShared.ReaderProgressSnapshotV5?
        let source: ErmaoShared.ReaderSource
        if opensVerifiedLocalArtifact {
            if let launchArtifactFailure { throw launchArtifactFailure }
            let existing: IosManagedPublication
            do {
                Self.logger.notice(
                    "reader_start platform=ios format=local entry=download_center stage=managed_resolve_started code=READER_LOCAL_RESOLVE"
                )
                existing = try await managedStore.resolve(
                    resourceID: request.resourceID,
                    namespace: request.context.namespaceKey
                )
            } catch {
                if let launchArtifactFailure { throw launchArtifactFailure }
                if let bootstrapFailure { throw bootstrapFailure }
                if let readerFailure = error as? IosReaderFailure { throw readerFailure }
                throw IosReaderFailure.fileRead(error)
            }
            Self.logger.notice(
                "reader_start platform=ios format=\(existing.sourceFormat.wireValue, privacy: .public) entry=download_center stage=managed_resolve_completed code=READER_LOCAL_RESOLVE"
            )
            target = ErmaoShared.ReaderProgressSyncTarget(
                namespace: namespace,
                bookId: request.bookID,
                resourceId: request.resourceID,
                sourceFormat: existing.sourceFormat.readerFormat
            )
            exactSourceFormat = existing.sourceFormat
            guard Self.hasCompleteReaderEngine(for: exactSourceFormat) else {
                throw IosReaderFailure(code: .unsupportedFormat)
            }
            remoteSnapshot = onlineBootstrap?.remoteSnapshot
            source = Self.sharedSource(existing)
        } else {
            guard let onlineBootstrap else {
                throw bootstrapFailure ?? IosReaderFailure(code: .engineError)
            }
            remoteSnapshot = onlineBootstrap.remoteSnapshot
            target = onlineBootstrap.target
            exactSourceFormat = onlineBootstrap.resource.sourceFormat
            guard exactSourceFormat.readerFormat == .pdf || exactSourceFormat.readerFormat == .comic else {
                throw IosReaderFailure(code: .unsupportedFormat)
            }
            let resolved = ErmaoShared.BootstrapReaderPublication(bootstrapGateway: gateway)
                .resolve(request: bootstrapRequest, bootstrap: onlineBootstrap)
            guard let content = resolved as? ErmaoShared.ReaderPublicationBootstrapResultContent else {
                throw IosReaderFailure(code: .unsupportedFormat)
            }
            source = content.source
        }

        guard source.resourceId == target.resourceId,
              source.sourceFormat == exactSourceFormat,
              source.format == target.sourceFormat,
              exactSourceFormat.readerFormat == target.sourceFormat
        else {
            throw IosReaderFailure(code: .corruptFile)
        }
        let localIdentity = ErmaoShared.PublicKt.createReaderLocalProgressIdentity(
            namespace: namespace,
            clientId: deviceIdentity.stableDeviceId(),
            bookId: target.bookId,
            resourceId: target.resourceId
        )
        var progressStore: any ErmaoShared.ReaderPositionSyncingStore
        let progressCoordination: IosReaderProgressSessionCoordination?
        let sessionRemoteSnapshot = remoteSnapshot
        do {
            let database = try IosReaderLocalDatabase(identity: localIdentity)
            let serverPort = IosCompositionKt.createIosReaderPositionSyncPort(
                cookieStore: cookieStore,
                profile: profile
            )
            let progressRuntime = ErmaoShared.PublicKt.createReaderPositionSyncRuntime(
                stateStore: database,
                target: target,
                server: serverPort
            )
            progressStore = progressRuntime.store
            // The session resolves the fixed v5 priority: explicit target,
            // durable local pending, server snapshot, then confirmed local
            // only when the bootstrap query failed recoverably, otherwise start.
            // No conflict rebasing or Locator comparison is performed here.
            progressCoordination = IosReaderProgressSessionCoordination(
                runtime: progressRuntime,
                database: database,
                target: target,
                server: serverPort,
                clientID: localIdentity.clientId,
                bootstrapSnapshot: remoteSnapshot,
                bootstrapFailure: result as? ErmaoShared.ReaderBootstrapResultFailure,
                localArtifact: opensVerifiedLocalArtifact
            )
        } catch {
            progressStore = IosNonBlockingReaderProgressStore()
            progressCoordination = nil
        }
        let pdfEdition: String?
        var pdfTextEdition: String?
        if exactSourceFormat == .pdf {
            let remote = source as? ErmaoShared.RemoteByteRangeReaderSource
            guard let bytes = launchArtifact?.byteCount ?? remote?.expectedSizeBytes else {
                throw IosReaderFailure(code: .corruptFile)
            }
            let modified = launchArtifact != nil
                ? launchArtifact?.sourceModifiedAtMillis
                : streamDescriptor?.source.sourceModifiedAtMillis?.int64Value
            if let modified, let asset = launchArtifact?.assetID ?? source.assetId {
                pdfTextEdition = ReaderMarks.shared.edition(assetId: asset, size: bytes, modifiedMillis: modified)
            }
            pdfEdition = Self.pdfLocalEdition(
                bookID: request.bookID, resourceID: source.resourceId,
                assetID: launchArtifact?.assetID ?? source.assetId, byteCount: bytes, modified: modified
            )
        } else {
            pdfEdition = nil
        }
        let preferencesStore = IosReaderPreferencesStore(
            serverIdentity: request.context.serverIdentity,
            userID: request.context.userID,
            pdfEdition: pdfEdition
        )
        let bookmarkStore = IosReaderBookmarkStore(
            serverIdentity: request.context.serverIdentity,
            userID: request.context.userID,
            resourceID: source.resourceId,
            pdfEdition: pdfEdition,
            authorizationVersion: request.context.authorizationVersion
        )
        let bookmarkSyncPort = IosCompositionKt.createIosReaderBookmarkSyncPort(
            cookieStore: cookieStore,
            profile: profile
        )
        let bookmarkSyncTarget = ErmaoShared.ReaderBookmarkSyncTarget(
            serverIdentity: request.context.serverIdentity,
            resourceId: source.resourceId
        )
        func makeComic(pages: [IosCbzPage], localDirection: String?, imageBook: IosImageBook? = nil) -> IosComicReaderSession {
            preferencesStore.bindComic(
                bookID: request.bookID, resourceID: request.resourceID, access: onlineBootstrap?.comicAccess,
                localDirection: localDirection
            )
            let pageServer = source is ErmaoShared.RemoteComicReaderSource
                ? IosCompositionKt.createIosComicPageServerPort(cookieStore: cookieStore, profile: profile)
                : nil
            return IosComicReaderSession(
                resourceID: source.resourceId,
                displayTitle: source.displayTitle,
                pages: pages,
                archivePassword: opensVerifiedLocalArtifact ? comicPassword : nil,
                imageBook: imageBook,
                preferences: preferencesStore.load(),
                preferencesStore: preferencesStore,
                managedStore: managedStore,
                progressStore: progressStore,
                progressCoordination: progressCoordination,
                bookmarkStore: bookmarkStore,
                bookmarkSyncPort: bookmarkSyncPort,
                bookmarkSyncTarget: bookmarkSyncTarget,
                remoteSnapshot: sessionRemoteSnapshot,
                initialTarget: ErmaoShared.PublicKt.decodeReaderLaunchTarget(payload: request.initialTargetPayload),
                namespaceKey: request.context.namespaceKey,
                bookID: request.bookID,
                publishProgressUpdate: { ReaderProgressPresentationCenter.shared.publish($0) },
                deviceIdentity: deviceIdentity,
                remoteSource: source as? ErmaoShared.RemoteComicReaderSource,
                comicPageServer: pageServer.map { server in preparedCover?.pageServer(fallback: server) ?? server }
            )
        }
        if exactSourceFormat.readerFormat == .comic {
            let serverPages: [IosCbzPage] = if let onlineBootstrap, !onlineBootstrap.comicPages.isEmpty {
                onlineBootstrap.comicPages.map {
                    IosCbzPage(
                        pageIndex: Int($0.pageIndex),
                        resourceHref: $0.resourceHref,
                        mediaType: $0.mediaType,
                        width: $0.width.map { Int($0.intValue) },
                        height: $0.height.map { Int($0.intValue) },
                        title: $0.title
                    )
                }
            } else {
                cachedNavigation?.comicPages.enumerated().map { index, page in
                    IosCbzPage(
                        pageIndex: index,
                        resourceHref: page.href,
                        mediaType: page.mediaType,
                        width: page.width,
                        height: page.height,
                        title: page.title
                    )
                } ?? []
            }
            let pages: [IosCbzPage]
            let localDirection: String?
            if source is ErmaoShared.RemoteComicReaderSource {
                guard !serverPages.isEmpty else {
                    throw IosReaderFailure(code: .resourceMissing)
                }
                pages = serverPages
                localDirection = nil
            } else {
                (pages, localDirection) = try await localComicPages(
                    resourceID: source.resourceId,
                    namespace: request.context.namespaceKey,
                    serverHints: serverPages,
                    readDirection: onlineBootstrap?.comicAccess?.readingDirection == nil,
                    password: comicPassword
                )
            }
            let comic = makeComic(pages: pages, localDirection: localDirection)
            let denied = (result as? ErmaoShared.ReaderBootstrapResultFailure)?.recoverable == false
            let copies = downloads?.records.filter { $0.namespace == request.context.namespaceKey }
                .compactMap(\.verifiedSharedArtifact) ?? []
            var volumes = ErmaoShared.ComicVolumeNavigation(
                namespace: request.context.downloadRequestContext.namespace_, bookId: request.bookID,
                resourceId: request.resourceID, available: denied ? [] : onlineBootstrap?.availableResources,
                artifacts: copies
            )
            if volumes.offline, let directory = try? await OfflineServices.shared.library.comicDirectory(
                namespace: request.context.sharedContentContext.namespace_, bookId: request.bookID,
                resourceId: request.resourceID, artifacts: copies
            ) {
                volumes = directory
            } else if volumes.offline {
                volumes = volumes.withOfflineOrder(snapshot: navigationCache.volumeSnapshot(request.context, key: volumes.snapshotKey))
            } else {
                navigationCache.saveVolumeSnapshot(volumes.snapshot(), context: request.context, key: volumes.snapshotKey)
            }
            comic.prepareCover = { [cookieStore] resourceID, variant in
                let target = ErmaoShared.ReaderBootstrapRequest(
                    profile: profile, namespace: namespace, resourceId: resourceID, comicPassword: nil
                )
                let cover = ErmaoShared.ComicVolumeOpening(request: target, bookId: request.bookID, variant: variant)
                let task = Task {
                    do {
                        let server = IosCompositionKt.createIosComicPageServerPort(cookieStore: cookieStore, profile: profile)
                        try await cover.prepare(gateway: upstream, server: server)
                    } catch is CancellationError {
                        return
                    } catch {
                        Self.logger.debug("reader_volume_cover_unavailable \(String(describing: error))")
                    }
                }
                return (cover, task)
            }
            await comic.bindVolumes(volumes, clientID: localIdentity.clientId)
            try Task.checkCancellation()
            comic.bookTitle = onlineBootstrap?.book.title ??
                downloads?.records.first { $0.namespace == request.context.namespaceKey && $0.resourceID == request.resourceID }?.bookTitle
            if let downloads {
                comic.download = { [weak downloads] ids in
                    downloads?.enqueueVolumes(ids, context: request.context) == true
                }
            }
            if let workManagement {
                comic.setCover = { [weak self] image in
                    guard let self, self.downloads?.isCurrent(request.context) != false else { return false }
                    let upload = try await image.coverUpload()
                    try Task.checkCancellation()
                    guard self.downloads?.isCurrent(request.context) != false else { return false }
                    let result = try await workManagement.uploadCover(
                        context: request.context.bookManagementContext, bookId: request.bookID,
                        resourceId: request.resourceID, upload: upload
                    )
                    return !(result is ErmaoShared.WorkManagementResultFailure)
                }
            }
            return .comic(comic)
        }
        if exactSourceFormat == .pdf {
            let pageHints = onlineBootstrap?.pdfPages ?? (cachedNavigation?.pdfPages ?? []).compactMap { page in
                guard page.pageIndex >= 0, !page.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
                return ErmaoShared.ReaderPdfPage(pageIndex: page.pageIndex, title: page.title)
            }
            let pdf = IosPdfReaderSession(
                resourceID: source.resourceId,
                displayTitle: source.displayTitle,
                pageCountHint: onlineBootstrap?.pageCount?.intValue ?? cachedNavigation?.pageCount,
                pageHints: pageHints,
                textEdition: pdfTextEdition, noteAuthor: launchArtifact?.bookAuthor, initialNoteID: request.noteID,
                speechSession: TtsSession(readerSessionId: UUID().uuidString, namespace: namespace,
                                          bookId: request.bookID, resourceId: source.resourceId),
                bookmarkStore: bookmarkStore,
                bookmarkSyncPort: bookmarkSyncPort,
                bookmarkSyncTarget: bookmarkSyncTarget,
                preferences: preferencesStore.load(),
                preferencesStore: preferencesStore,
                remoteSource: source as? ErmaoShared.RemoteByteRangeReaderSource,
                rangeCache: source is ErmaoShared.RemoteByteRangeReaderSource
                    ? ErmaoShared.PdfRangeMemory()
                    : nil,
                rangeServer: source is ErmaoShared.RemoteByteRangeReaderSource
                    ? IosCompositionKt.createIosPdfRangeServerPort(
                        cookieStore: cookieStore,
                        profile: profile
                    )
                    : nil,
                remoteDescriptor: source is ErmaoShared.RemoteByteRangeReaderSource ? streamDescriptor : nil,
                pdfiumMaterializer: source is ErmaoShared.RemoteByteRangeReaderSource
                    ? downloads.map {
                        IosPdfiumDownloadMaterializer(
                            downloads: $0,
                            completedDownloads: completedDownloads,
                            managedStore: managedStore,
                            context: request.context
                        )
                    }
                    : nil,
                managedStore: managedStore,
                progressStore: progressStore,
                progressCoordination: progressCoordination,
                remoteSnapshot: sessionRemoteSnapshot,
                initialTarget: ErmaoShared.PublicKt.decodeReaderLaunchTarget(payload: request.initialTargetPayload),
                namespaceKey: request.context.namespaceKey,
                bookID: request.bookID,
                publishProgressUpdate: { ReaderProgressPresentationCenter.shared.publish($0) },
                deviceIdentity: deviceIdentity
            )
            pdf.speech?.onPlayback = { [weak self, weak pdf] in
                guard let self, let pdf, let speech = pdf.speech else { return }
                if speech.state == .playing || speech.state == .paused {
                    listening?.speech?.stop()
                    audio?.presentSpeech(speech, title: pdf.displayTitle)
                } else if !speech.active {
                    audio?.dismissSpeech(speech)
                }
            }
            return .pdf(pdf)
        }
        let reader = IosReflowableReaderSession(
            resourceID: source.resourceId,
            displayTitle: source.displayTitle,
            sourceFormat: exactSourceFormat,
            preferences: preferencesStore.load(),
            managedStore: managedStore,
            progressStore: progressStore,
            progressCoordination: progressCoordination,
            preferencesStore: preferencesStore,
            bookmarkStore: bookmarkStore,
            bookmarkSyncPort: bookmarkSyncPort,
            bookmarkSyncTarget: bookmarkSyncTarget,
            remoteSnapshot: sessionRemoteSnapshot,
            initialTarget: ErmaoShared.PublicKt.decodeReaderLaunchTarget(payload: request.initialTargetPayload),
            speechSession: TtsSession(readerSessionId: UUID().uuidString, namespace: namespace,
                                      bookId: request.bookID, resourceId: source.resourceId),
            startSpeech: request.startSpeech,
            noteSource: launchArtifact,
            initialNoteID: request.noteID,
            namespaceKey: request.context.namespaceKey,
            bookID: request.bookID,
            publishProgressUpdate: { ReaderProgressPresentationCenter.shared.publish($0) },
            deviceIdentity: deviceIdentity
        )
        if exactSourceFormat.supportsImageBook {
            reader.imageBookFactory = { book in makeComic(pages: book.pages, localDirection: nil, imageBook: book) }
        }
        reader.speechChanged = { [weak self, weak reader] in
            guard let reader else { return }
            self?.playbackChanged(reader, request: request)
        }
        reader.speechPreferencesChanged = { [weak self, weak reader] preferences in
            guard let self, listening !== reader,
                  listeningRequest?.context.namespaceKey == request.context.namespaceKey else { return }
            listening?.speech?.configure(preferences)
        }
        return .reflowable(reader)
    }

    /// One local key for the PDF viewport, bookmarks and pending edits. The wire target stays resource-scoped.
    nonisolated static func pdfLocalEdition(
        bookID: String?, resourceID: String, assetID: String?, byteCount: Int64, modified: Int64?
    ) -> String {
        let edition = ErmaoShared.PublicKt.pdfLocalEdition(
            bookId: bookID, resourceId: resourceID, assetId: assetID, byteCount: byteCount,
            modifiedAtMillis: modified.map { KotlinLong(longLong: $0) }
        )
        return SHA256.hash(data: Data(edition.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private static func sharedSource(_ existing: IosManagedPublication) -> ErmaoShared.ReaderSource {
        ErmaoShared.LocalReaderSource(
            resourceId: existing.resourceID,
            displayTitle: existing.displayTitle,
            format: existing.sourceFormat.readerFormat,
            bookId: existing.bookID,
            assetId: existing.assetID,
            sourceFormat: existing.sourceFormat
        )
    }

    private static func completedFileSourceFormat(
        _ storedFormat: String
    ) -> ErmaoShared.ReaderSourceFormat? {
        IosManagedPublicationStore.sourceFormat(storedFormat)
    }

    static var supportedFileKinds: [String] {
        ErmaoShared.ReaderSourceFormat.entries
            .filter { hasCompleteReaderEngine(for: $0) && !$0.isComic }
            .map(\.fileKind)
    }

    /// Keep download/validation capability separate from actual reader capability.
    private static func hasCompleteReaderEngine(for sourceFormat: ErmaoShared.ReaderSourceFormat) -> Bool {
        switch sourceFormat {
        case .epub, .mobi, .azw, .azw3, .prc, .txt, .fb2, .cbz, .zip, .cbr, .rar, .cb7, .sevenz, .imagedir, .pdf:
            true
        default:
            false
        }
    }

    private static func localParserVersion(for format: ErmaoShared.ReaderSourceFormat) -> String {
        switch format {
        case .epub: "epub-package:1"
        case .txt: "ermao-chapters:1"
        case .fb2: "shuku-fb2-parser-v1"
        case .cbz, .zip, .cbr, .rar, .cb7, .sevenz: "libarchive-3.8.9+7zip-26.06:read-only"
        case .imagedir: "original-page-set-v1"
        case .pdf: "pdf:source-v1"
        default: IosMobiBook.parserIdentifier
        }
    }

    private static func localNormalizationVersion(for format: ErmaoShared.ReaderSourceFormat) -> String {
        switch format {
        case .epub: "shuku-epub-locator-dom-v5"
        case .txt: "shuku-txt-publication-v3"
        case .fb2: "shuku-fb2-publication-v2"
        case .cbz, .zip, .cbr, .rar, .cb7, .sevenz: "shuku-comic-pages-v2"
        case .imagedir: "shuku-image-dir-pages-v1"
        case .pdf: "shuku-pdf-pages-v1"
        default: IosMobiPublicationIdentity.normalizationIdentifier
        }
    }

    private func localComicPages(
        resourceID: String,
        namespace: String,
        serverHints: [IosCbzPage],
        readDirection: Bool,
        password: String?
    ) async throws -> ([IosCbzPage], String?) {
        let publication = try await managedStore.resolve(
            resourceID: resourceID,
            namespace: namespace
        )
        if publication.sourceFormat == .imagedir {
            let localPages = try IosImageDirectoryBundle(
                directory: publication.fileURL,
                expectedResourceID: resourceID
            ).pages
            let pages = localPages.enumerated().map { index, page in
                IosCbzPage(
                    pageIndex: page.pageIndex,
                    resourceHref: page.resourceHref,
                    mediaType: page.mediaType,
                    width: page.width,
                    height: page.height,
                    title: serverHints.indices.contains(index) ? serverHints[index].title : page.title
                )
            }
            return (pages, nil)
        }
        do {
            let index = try IosCbzArchiveIndex(
                fileURL: publication.fileURL, pageTitleHints: serverHints, readDirection: readDirection, password: password
            )
            return (index.pages, index.readingDirection)
        } catch IosCbzError.limitExceeded {
            throw IosReaderFailure(code: .comicOutOfMemoryRisk)
        } catch IosCbzError.encrypted {
            throw IosReaderFailure(code: .comicArchiveEncrypted)
        } catch let failure as IosReaderFailure {
            throw failure
        } catch {
            throw IosReaderFailure(code: .comicArchiveOpenFailed, underlyingError: error as NSError)
        }
    }


}

@MainActor
enum IosReaderSession {
    case reflowable(IosReflowableReaderSession)
    case comic(IosComicReaderSession)
    case pdf(IosPdfReaderSession)
}

@MainActor
final class IosReaderBootstrapHost: ObservableObject {
    enum State {
        case loading
        case ready(IosReaderSession)
        case failure(IosReaderFailureCode)
    }

    @Published private(set) var state: State = .loading
    private var request: IosReaderLaunchRequest
    private var volumeTask: Task<Void, Never>?
    private var preparingVolume = false
    private var preparedCover: ErmaoShared.ComicVolumeOpening?
    private var comicPassword: String?
    private var layoutReader: IosReflowableReaderSession?
    var rejectedPassword: Bool { comicPassword != nil }
    private unowned let composition: IosReaderComposition
    private var started = false
    private static let logger = Logger(subsystem: "com.ermao.library", category: "MobileReader")

    init(request: IosReaderLaunchRequest, composition: IosReaderComposition) {
        self.request = request
        self.composition = composition
    }

    private var transitionTask: Task<Void, Never>?
    private var shutdownTask: Task<Void, Never>?
    private var ownsDownload = false
    private var closed = false
    private var localRequest: IosReaderLaunchRequest?
    private var streamDescriptor: DownloadDescriptor?
    private var missingArtifactRebuildAttempted = false
    @Published private(set) var downloadDescriptor: DownloadDescriptor?
    @Published private(set) var downloadRecord: ManagedDownloadRecord?
    @Published private(set) var downloadFailed = false
    @Published private(set) var downloadFailureCode: String?
    @Published private(set) var preparingDownload = false
    var coverClient: (any ContentClient)? { composition.contentClient }
    var coverCache: AuthenticatedCoverCache? { composition.coverCache }
    var contentContext: ContentRequestContext { request.context }

    func start() async {
        guard !started, !closed else { return }
        started = true
        composition.didStart(self)
        if let retained = composition.reattach(request) {
            attachVolumes(to: retained)
            bindImageBook(retained)
            state = .ready(.reflowable(retained))
            return
        }
        do {
            if request.managedDownloadRecordID == nil {
                try await prepareReaderLaunch()
            } else {
                try await open(request)
            }
        } catch is CancellationError {
            await shutdown()
        } catch let failure as IosReaderFailure {
            if failure.code == .resourceMissing, request.managedDownloadRecordID != nil {
                await rebuildMissingArtifact()
            } else {
                state = .failure(failure.code)
            }
        } catch {
            state = .failure(.engineError)
        }
    }

    private func prepareReaderLaunch() async throws {
        guard let downloads = composition.downloads else {
            throw IosReaderFailure(code: .engineError)
        }
        let coordinator = try await downloads.readerCoordinator(context: request.context)
        let launch = try await coordinator.prepare(
            context: request.context.downloadRequestContext,
            resourceId: request.resourceID
        )
        try Task.checkCancellation()
        guard !closed, downloads.isCurrent(request.context) else { throw CancellationError() }
        if let local = launch as? ReaderLaunchLocal {
            guard let record = try await downloads.completedReaderRecord(
                descriptor: local.artifact.descriptor,
                context: request.context
            ) else {
                throw IosReaderFailure(code: .resourceMissing)
            }
            localRequest = managedRequest(record)
            try await open(localRequest ?? request)
        } else if let download = launch as? ReaderLaunchDownload {
            beginDownload(download.descriptor, coordinator: coordinator)
        } else if let stream = launch as? ReaderLaunchStream {
            streamDescriptor = stream.descriptor
            try await open(request)
        } else if let unavailable = launch as? ReaderLaunchUnavailable {
            if let failure = unavailable.safetyFailure {
                throw IosReaderFailure.safety(failure)
            }
            throw IosReaderFailure(code: IosReaderFailureCode(sharedCode: unavailable.code))
        } else {
            throw IosReaderFailure(code: .engineError)
        }
    }

    private func open(_ request: IosReaderLaunchRequest) async throws {
        let session = try await composition.bootstrap(
            request, streamDescriptor: streamDescriptor, comicPassword: comicPassword, preparedCover: preparedCover
        )
        if Task.isCancelled {
            await close(session)
            throw CancellationError()
        }
        guard !closed, composition.downloads?.isCurrent(request.context) != false else {
            await close(session)
            throw CancellationError()
        }
        if preparingVolume || request.managedDownloadRecordID != nil {
            let phase: IosReaderSessionPhase
            switch session {
            case .reflowable(let value): await value.open(); phase = value.phase
            case .comic(let value): await value.open(); phase = value.phase
            case .pdf(let value): await value.open(); phase = value.phase
            }
            if Task.isCancelled {
                await close(session)
                throw CancellationError()
            }
            guard !closed, composition.downloads?.isCurrent(request.context) != false else {
                await close(session)
                throw CancellationError()
            }
            if case .failed(let code) = phase {
                if case .pdf = session, code == .locationRestoreFailed {
                    // Local files and online sessions share the same explicit recovery actions.
                    state = .ready(session)
                    return
                }
                await close(session)
                throw IosReaderFailure(code: code)
            }
        }
        if !preparingVolume {
            attachNavigation(to: session)
            composition.downloads?.prepareOffline(request.resourceID, context: request.context)
        }
        state = .ready(session)
    }

    private func bindImageBook(_ reader: IosReflowableReaderSession) {
        guard reader.imageBookFactory != nil else { return }
        reader.changeLayout = { [weak self, weak reader] in
            guard let self, let reader, !closed,
                  case .ready(.reflowable(let current)) = state, current === reader else { throw CancellationError() }
            guard let comic = try await reader.imageBookSession() else { return false }
            guard !closed else { try await comic.close(); throw CancellationError() }
            layoutReader = reader
            comic.changeLayout = { [weak self, weak comic] in
                guard let self, let comic, let reader = layoutReader, !closed,
                      case .ready(.comic(let visible)) = state, comic === visible else { throw CancellationError() }
                let image = comic.imageLocator
                try await comic.close()
                guard !closed else { throw CancellationError() }
                reader.resumeEbook(at: image)
                layoutReader = nil
                state = .ready(.reflowable(reader))
                return true
            }
            state = .ready(.comic(comic))
            return true
        }
    }

    private func attachNavigation(to session: IosReaderSession) {
        switch session {
        case .reflowable(let reader):
            attachVolumes(to: reader)
            bindImageBook(reader)
        case .comic(let reader):
            reader.openVolume = { [weak self, weak reader] volume, forward in
                guard let self, let reader, case .ready(.comic(let active)) = state, reader === active,
                      let volumes = reader.volumes, volumes.ordered.contains(where: { $0.resourceId == volume.resourceId }),
                      let downloads = composition.downloads, downloads.isCurrent(request.context) else { return false }
                let local = volume.artifact.flatMap { copy in
                    downloads.records.first {
                        $0.namespace == request.context.namespaceKey && $0.resourceID == volume.resourceId &&
                            $0.verifiedSharedArtifact?.localReference == copy.localReference
                    }
                }
                guard !volumes.offline || local != nil else { return false }
                let payload = forward.map {
                    ErmaoShared.PublicKt.encodeReaderLaunchTarget(target: ErmaoShared.ReaderNavigationTargetVolumeEdge(atEnd: !$0))
                }
                return changeVolume(to: IosReaderLaunchRequest(
                    context: request.context, bookID: request.bookID, resourceID: volume.resourceId,
                    displayTitle: volume.title, managedDownloadRecordID: local?.id, initialTargetPayload: payload
                ))
            }
        case .pdf: break
        }
    }

    private func attachVolumes(to reader: IosReflowableReaderSession) {
        guard reader.supportsTextDirectionPreferences, !request.bookID.isEmpty,
              let client = composition.contentClient as? any ReaderVolumeProviding,
              let downloads = composition.downloads else { return }
        reader.volumes = IosReaderVolumes(request: request, client: client, downloads: downloads,
            cache: composition.navigationCache, open: { [weak self] target in _ = self?.changeVolume(to: target) },
            cancel: { [weak self] in self?.volumeTask?.cancel() })
    }

    private func changeVolume(to target: IosReaderLaunchRequest) -> Bool {
        guard !closed, volumeTask == nil, target.context.namespaceKey == request.context.namespaceKey,
              target.bookID == request.bookID || target.noteID != nil, case .ready(let current) = state,
              target.resourceID != request.resourceID else { return false }
        let edge = ErmaoShared.PublicKt.decodeReaderLaunchTarget(payload: target.initialTargetPayload)
            as? ErmaoShared.ReaderNavigationTargetVolumeEdge
        let automatic: Bool
        switch current {
        case .reflowable(let reader):
            guard reader.volumes != nil || target.noteID != nil else { return false }
            if edge == nil { reader.volumes?.switching = target.resourceID }
            reader.volumes?.switchFailed = false
            reader.turningVolume = true
            automatic = reader.comfort?.auto == .running
        case .comic(let reader):
            reader.switchingVolume = true
            automatic = reader.auto == .running
        case .pdf: return false
        }
        let candidate = composition.makeHost(request: target)
        candidate.preparingVolume = true
        if case .comic(let reader) = current, edge?.atEnd == false, target.managedDownloadRecordID == nil,
           reader.nextCover?.request.resourceId == target.resourceID {
            candidate.preparedCover = reader.nextCover
        }
        volumeTask = Task { [weak self] in
            guard let self else { return }
            defer {
                if case .reflowable(let reader) = current {
                    reader.volumes?.switching = nil
                    reader.turningVolume = false
                }
                if case .comic(let reader) = current { reader.switchingVolume = false }
                volumeTask = nil
            }
            do {
                if target.managedDownloadRecordID == nil {
                    try await candidate.prepareReaderLaunch()
                } else {
                    try await candidate.open(target)
                }
                await withTaskCancellationHandler {
                    await candidate.transitionTask?.value
                } onCancel: {
                    Task { @MainActor in candidate.transitionTask?.cancel() }
                }
                try Task.checkCancellation()
                guard !closed, composition.downloads?.isCurrent(target.context) == true,
                      case .ready(let next) = candidate.state else { throw IosReaderFailure(code: .readFailed) }
                switch (current, next) {
                case (.reflowable(let old), .reflowable(let ready)) where ready.phase == .reading:
                    old.speech?.stop()
                    await old.flushProgress(waitForSynchronization: false)
                    guard old.phase == .reading, !automatic || old.comfort?.auto == .running else { throw CancellationError() }
                    if let edge, !old.atVolumeEdge(forward: !edge.atEnd) { throw CancellationError() }
                case (.comic(let old), .comic(let ready)) where ready.phase == .reading:
                    await ready.setLandscape(old.isLandscape)
                    guard await ready.navigator?.prepareCurrentPresentation() == true else { throw IosReaderFailure(code: .readFailed) }
                    await old.flushProgress(waitForSynchronization: false)
                    guard old.phase == .reading, !automatic || old.auto == .running else { throw CancellationError() }
                    if let edge, !old.atVolumeEdge(forward: !edge.atEnd) { throw CancellationError() }
                default: throw IosReaderFailure(code: .readFailed)
                }
                try Task.checkCancellation()
                guard !closed, composition.downloads?.isCurrent(target.context) == true else { throw CancellationError() }
                request = target
                localRequest = candidate.localRequest
                missingArtifactRebuildAttempted = candidate.missingArtifactRebuildAttempted
                streamDescriptor = candidate.streamDescriptor
                comicPassword = nil
                candidate.state = .loading
                candidate.closed = true
                attachNavigation(to: next)
                state = .ready(next)
                composition.downloads?.prepareOffline(target.resourceID, context: target.context)
                if case .comic(let ready) = next {
                    ready.recordVolumeArrival()
                    if automatic, case .comic(let old) = current { ready.begin(scrolling: old.scrolling) }
                } else if automatic, case .reflowable(let old) = current, case .reflowable(let ready) = next,
                          let comfort = old.comfort {
                    ready.comfort?.seconds = comfort.seconds
                    ready.comfort?.speed = comfort.speed
                    ready.comfort?.begin(scrolling: comfort.scrolling)
                }
                await close(current)
            } catch {
                await candidate.shutdown()
                if !Task.isCancelled, !closed {
                    if case .comic(let reader) = current, automatic, reader.auto == .running { reader.stop() }
                    if case .reflowable(let reader) = current {
                        if automatic, reader.comfort?.auto == .running { reader.comfort?.stop() }
                        if target.noteID != nil { reader.textTools?.feedback(String(localized: "reader.notes.unknown_note")) }
                        else if edge == nil { reader.volumes?.switchFailed = true }
                    }
                }
            }
        }
        return true
    }

    private func close(_ session: IosReaderSession) async {
        do {
            switch session {
            case .reflowable(let value): try await value.close()
            case .comic(let value):
                try await value.close()
                if let reader = layoutReader {
                    layoutReader = nil
                    try await reader.close()
                }
            case .pdf(let value): try await value.close()
            }
        } catch {
            record(.persistenceFailed, stage: "reader_close")
        }
    }

    private func beginDownload(_ descriptor: DownloadDescriptor, coordinator: ReaderLaunchCoordinator) {
        guard !closed, let downloads = composition.downloads else { return }
        downloadDescriptor = descriptor
        state = .loading
        transitionTask = Task { [weak self] in
            guard let self else { return }
            guard !closed, downloads.isCurrent(request.context) else { return }
            ownsDownload = downloads.beginReaderDownload(resourceID: request.resourceID, descriptor: descriptor)
            for await (records, failures) in downloads.$records.combineLatest(downloads.$readerFailures).values {
                guard !Task.isCancelled, !closed, downloads.isCurrent(request.context) else { return }
                let record = downloads.readerRecord(descriptor: descriptor, records: records)
                downloadRecord = record
                downloadFailureCode = failures[request.resourceID] ?? record?.stableErrorCode
                downloadFailed = failures[request.resourceID] != nil || record?.state == .failedRetryable || record?.state == .failedTerminal
                if preparingVolume && (downloadFailed || record?.state == .paused) {
                    state = .failure(.resourceMissing)
                    return
                }
                guard let record, record.isVerifiedOfflineCopy else { continue }
                ownsDownload = false
                preparingDownload = true
                localRequest = managedRequest(record)
                do {
                    let completed = try await coordinator.complete(descriptor: descriptor)
                    guard completed is ReaderLaunchLocal else {
                        if let failure = (completed as? ReaderLaunchUnavailable)?.safetyFailure {
                            throw IosReaderFailure.safety(failure)
                        }
                        let code = (completed as? ReaderLaunchUnavailable)?.code
                        throw IosReaderFailure(
                            code: code.map { IosReaderFailureCode(sharedCode: $0) } ?? .resourceMissing
                        )
                    }
                    try await open(localRequest ?? request)
                }
                catch is CancellationError { return }
                catch let failure as IosReaderFailure where failure.code == .resourceMissing && !missingArtifactRebuildAttempted {
                    missingArtifactRebuildAttempted = true
                    preparingDownload = false
                    localRequest = nil
                    ownsDownload = await downloads.rebuildReaderDownload(
                        resourceID: request.resourceID,
                        descriptor: descriptor
                    )
                    continue
                }
                catch let failure as IosReaderFailure { state = .failure(failure.code) }
                catch { state = .failure(.engineError) }
                downloadDescriptor = nil
                preparingDownload = false
                return
            }
        }
    }

    private func managedRequest(_ record: ManagedDownloadRecord) -> IosReaderLaunchRequest {
        IosReaderLaunchRequest(context: request.context, bookID: request.bookID, resourceID: request.resourceID,
                              displayTitle: request.displayTitle, managedDownloadRecordID: record.id,
                              initialTargetPayload: request.initialTargetPayload, startSpeech: request.startSpeech, noteID: request.noteID)
    }

    func retryDownload() {
        guard !closed, let downloads = composition.downloads, let descriptor = downloadDescriptor else { return }
        ownsDownload = downloads.beginReaderDownload(resourceID: request.resourceID, descriptor: descriptor) || ownsDownload
    }

    func stop() {
        Task { await shutdown() }
    }

    func shutdown() async {
        if let shutdownTask {
            await shutdownTask.value
            return
        }
        let task = Task<Void, Never> { @MainActor [weak self] in
            guard let self else { return }
            await self.performShutdown()
        }
        shutdownTask = task
        await task.value
    }

    private func performShutdown() async {
        guard !closed else { return }
        closed = true
        volumeTask?.cancel()
        await volumeTask?.value
        volumeTask = nil
        comicPassword = nil
        transitionTask?.cancel()
        await transitionTask?.value
        transitionTask = nil
        if ownsDownload { composition.downloads?.pauseReaderDownload(resourceID: request.resourceID) }
        ownsDownload = false
        if case .ready(let session) = state {
            await close(session)
        }
        composition.didClose(self)
    }

    func unlock(_ password: String) async {
        guard case .failure(.comicArchiveEncrypted) = state, !password.isEmpty else { return }
        comicPassword = password
        await retry()
    }

    func retry(fromFirstPage: Bool = false) async {
        guard !closed else { return }
        var next = localRequest ?? request
        if fromFirstPage {
            guard case .ready(.pdf(let pdf)) = state, pdf.phase == .failed(.locationRestoreFailed) else { return }
            next.initialTargetPayload = ErmaoShared.PublicKt.encodeReaderLaunchTarget(target: ErmaoShared.ReaderNavigationTargetPdf(pageIndex: 0))
        }
        switch state {
        case .ready(.comic(let comic)):
            state = .loading
            await close(.comic(comic))
        case .ready(.pdf(let pdf)):
            state = .loading
            await close(.pdf(pdf))
        default: state = .loading
        }
        guard !closed else { return }
        do { try await open(next) }
        catch is CancellationError { await shutdown() }
        catch let failure as IosReaderFailure {
            if failure.code == .resourceMissing { await rebuildMissingArtifact() }
            else { state = .failure(failure.code) }
        }
        catch { state = .failure(.engineError) }
    }

    private func rebuildMissingArtifact() async {
        guard !missingArtifactRebuildAttempted, !closed else {
            state = .failure(.resourceMissing)
            return
        }
        missingArtifactRebuildAttempted = true
        localRequest = nil
        do {
            try await prepareReaderLaunch()
        } catch is CancellationError {
            await shutdown()
        } catch let failure as IosReaderFailure {
            state = .failure(failure.code)
        } catch {
            state = .failure(.engineError)
        }
    }

    private func record(_ code: IosReaderFailureCode, stage: String) {
        let entry = request.managedDownloadRecordID == nil ? "work_detail" : "download_center"
        Self.logger.error(
            "reader_error platform=ios format=unknown entry=\(entry, privacy: .public) stage=\(stage, privacy: .public) code=\(code.rawValue, privacy: .public)"
        )
    }


}

struct IosReaderBootstrapView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.locale) private var locale
    @StateObject private var host: IosReaderBootstrapHost
    @Environment(\.colorScheme) private var colorScheme
    @State private var archivePassword = ""
    @FocusState private var passwordFocused: Bool

    init(request: IosReaderLaunchRequest, composition: IosReaderComposition) {
        _host = StateObject(wrappedValue: composition.makeHost(request: request))
    }

    var body: some View {
        Group {
            if let descriptor = host.downloadDescriptor {
                VStack(spacing: 16) {
                    if let client = host.coverClient, let cache = host.coverCache {
                        BookCoverView(reference: descriptor.coverApiPath.map { CoverReference(path: $0) },
                                      title: descriptor.bookTitle, context: host.contentContext, client: client, cache: cache)
                            .frame(width: 120, height: 180)
                    }
                    Text(descriptor.bookTitle).font(.title2)
                    if host.preparingDownload {
                        ProgressView("reader.download.preparing")
                    } else {
                        let received = host.downloadRecord?.receivedBytes ?? 0
                        let total = host.downloadRecord?.expectedBytes ?? descriptor.totalBytes
                        let declined = host.downloadFailureCode == "DOWNLOAD_CANCELLED"
                        Text(LocalizedStringKey(declined ? "reader.download.paused" : host.downloadFailed ? "reader.download.failed" : host.downloadRecord?.state == .downloading ? "reader.download.transferring" : host.downloadRecord?.state == .paused ? "reader.download.paused" : "reader.download.queued"))
                        if host.downloadFailed && !declined { Text(downloadFailureMessage(host.downloadFailureCode)) }
                        if total > 0, received >= 0, received <= total {
                            let progress = ReaderAdmission.shared.progress(received: received, total: total)
                            ProgressView(value: progress)
                            Text(verbatim: "\(received.formatted(.number.locale(locale))) / \(total.formatted(.number.locale(locale))) B · \(progress.formatted(.percent.locale(locale)))")
                        }
                        if host.downloadFailed || host.downloadRecord?.state == .paused {
                            Button("common.retry") { host.retryDownload() }
                        }
                    }
                    Button("reader.download.cancel") {
                        Task {
                            await host.shutdown()
                            dismiss()
                        }
                    }
                }.padding(24).accessibilityIdentifier("reader.download.transition")
            } else {
            switch host.state {
            case .loading:
                ProgressView("reader.loading.publication")
                    .accessibilityIdentifier("reader.bootstrap.loading")
            case .ready(let session):
                switch session {
                case .reflowable(let value):
                    IosReflowableReaderView(session: value, onRetry: { Task { await host.retry() } })
                        .id(value.resourceID)
                case .comic(let value):
                    IosComicReaderView(session: value, onRetry: { Task { await host.retry() } }).id(value.resourceID)
                case .pdf(let value):
                    IosPdfReaderView(session: value, onRetry: { Task { await host.retry() } },
                                     onStart: { Task { await host.retry(fromFirstPage: true) } })
                }
            case .failure(.comicArchiveEncrypted):
                archiveUnlock
            case .failure(let code):
                VStack(spacing: 16) {
                    Image(systemName: "exclamationmark.triangle").font(.largeTitle)
                    Text("reader.error.title").font(.headline)
                    Text(LocalizedStringKey(code.localizationKey)).multilineTextAlignment(.center)
                    Button("common.retry") { Task { await host.retry() } }
                    Button("common.close") { dismiss() }
                }
                .padding(24)
                .accessibilityIdentifier("reader.bootstrap.failure.\(code.rawValue)")
            }
            }
        }
        .task { await host.start() }
        .onDisappear { Task { await host.shutdown() } }
    }

    private var archiveUnlock: some View {
        let theme = IosReaderPreferences().resolvedTheme(for: colorScheme == .dark ? .dark : .light)
        let palette = ReaderPalette(theme: theme)
        return VStack(spacing: .space2) {
            SecureField("reader.comic.password", text: $archivePassword)
                .focused($passwordFocused).textFieldStyle(.roundedBorder)
                .accessibilityIdentifier("comic-password")
                .onSubmit { unlock() }
            Text(LocalizedStringKey(host.rejectedPassword ? "reader.comic.password.error" : "reader.comic.password.hint"))
                .font(.footnote).foregroundStyle(host.rejectedPassword ? palette.danger : palette.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
            ReaderActionRow(palette: palette) {
                Button("reader.comic.cancel", systemImage: "xmark") { dismiss() }
                Button("reader.comic.unlock", systemImage: "lock.open", action: unlock)
                    .disabled(archivePassword.isEmpty)
                    .accessibilityIdentifier("comic-unlock")
            }
        }
        .padding()
        .readerActionSheet("reader.comic.unlock", palette: palette, onClose: { dismiss() })
        .background(palette.surface)
        .clipShape(RoundedRectangle(cornerRadius: .space2))
        .frame(maxWidth: 480)
        .padding()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(palette.background.ignoresSafeArea())
        .onAppear { passwordFocused = true }
    }

    private func unlock() {
        let password = archivePassword
        archivePassword = ""
        Task { await host.unlock(password) }
    }
}
