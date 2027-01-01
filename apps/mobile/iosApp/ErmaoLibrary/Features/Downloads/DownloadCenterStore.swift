import Combine
import Foundation
import OSLog
@preconcurrency import ErmaoShared

@MainActor
final class DownloadCenterStore: ObservableObject {
    @Published private(set) var missingAudioNotice = 0
    private static let readerMaterializationLogger = Logger(
        subsystem: "com.ermao.library",
        category: "Downloads"
    )

    @Published private(set) var records: [ManagedDownloadRecord] = []
    @Published var copies: ErmaoShared.OfflineCopies?
    @Published private(set) var storageErrorCode: String?
    @Published private(set) var readerFailures: [String: String] = [:]
    @Published private(set) var activeManagementResourceIDs: Set<String> = []
    @Published var search = ""
    #if DEBUG
    @Published var uiTestResourceFilterID: String?
    #endif

    private let repository: ManagedDownloadStore
    private let transfer: any ManagedDownloadTransferring
    private var context: ContentRequestContext?
    private var audioLaunch: Task<Void, Never>?
    private var automaticResumeEnabled = false
    private var networkChanges: AnyCancellable?
    private var runningTasks: [String: Task<Void, Never>] = [:]
    /// Descriptors owned by Reader-started transfers. A resource key alone
    /// is not enough: a changed asset version must never be joined silently.
    private var runningReaderDescriptors: [String: DownloadDescriptor] = [:]

    init(repository: ManagedDownloadStore = ManagedDownloadStore(), transfer: any ManagedDownloadTransferring = UnavailableManagedDownloadTransfer()) {
        self.repository = repository
        self.transfer = transfer
        networkChanges = AppUpdateStore.shared.$automaticNetworkReady.sink { [weak self] ready in
            if ready { self?.resumeWaiting() }
        }
    }

    private func resumeWaiting() {
        guard automaticResumeEnabled else { return }
        let batch = DownloadBatch(automatic: true)
        for record in records where DownloadRules.shared.shouldResume(reason: record.stableErrorCode) {
            if runningTasks[record.resourceID] == nil { start(resourceID: record.resourceID, batch: batch) }
        }
    }

    var bookGroups: [ManagedDownloadBookGroup] {
        #if DEBUG
        let projectedRecords = uiTestResourceFilterID.map { resourceID in
            records.filter { $0.resourceID == resourceID }
        } ?? records
        #else
        let projectedRecords = records
        #endif
        return ManagedDownloadGrouping.books(records: projectedRecords, query: search)
    }
    var usedBytes: Int64 { records.filter(\.isVerifiedOfflineCopy).reduce(0) { $0 + $1.receivedBytes } }

    func play(
        _ intent: AudioLaunchIntent,
        context: ContentRequestContext,
        runtime: AudioPlaybackRuntime,
        localOnly: Bool = false,
        durationMillis: Int64 = 0
    ) {
        audioLaunch?.cancel()
        if !localOnly, intent.chapterID == nil, intent.positionMillis == nil,
           runtime.presentCurrentSession(resourceID: intent.resourceID, namespace: context.namespaceKey) { return }
        audioLaunch = Task { @MainActor [weak self] in
            guard let self else { return }
            let artifact = try? await OfflineServices.shared.library.localAudio(
                context: context.sharedContentContext, resourceId: intent.resourceID, assetId: intent.assetID
            )
            if let artifact,
               let item = record(for: intent.resourceID, assetID: artifact.identity.assetId),
               item.namespace == context.namespaceKey, item.verifiedSharedArtifact != nil,
               let file = await localFileURL(for: item) {
                guard !Task.isCancelled, isCurrent(context) else { return }
                runtime.launchVerifiedLocalArtifact(
                    namespace: context.namespaceKey, userID: context.userID,
                    bookID: item.bookID, bookTitle: item.bookTitle, author: item.bookAuthor,
                    resourceID: item.resourceID, resourceTitle: item.resourceTitle,
                    assetID: item.assetID, fileURL: file, sourceApiPath: artifact.descriptor.source.apiPath,
                    mimeType: artifact.descriptor.source.mimeType,
                    sizeBytes: artifact.verifiedBytes, positionMillis: intent.positionMillis,
                    durationMillis: durationMillis, autoplay: intent.autoplay
                )
            } else if !Task.isCancelled, isCurrent(context) {
                if localOnly || OfflineServices.shared.library.currentState.offline {
                    missingAudioNotice += 1
                    OfflineServices.shared.library.refresh()
                } else {
                    runtime.openForListening(intent, namespace: context.namespaceKey)
                }
            }
        }
    }

    func offlineCatalog(context: ContentRequestContext) -> IosDownloadCatalog {
        IosDownloadCatalog(context: context, repository: repository, changed: { _ in })
    }

    func storage(context: ContentRequestContext, cache: AuthenticatedCoverCache) async throws -> ErmaoShared.OfflineStorage {
        guard isCurrent(context) else { throw ManagedDownloadTransferError.unauthorized }
        let files = try await repository.offlineUsage(namespace: context.namespaceKey)
        let coverBytes = try await cache.storedBytes(namespace: context.namespaceKey)
        return try await OfflineServices.shared.library.storage(
            namespace: context.sharedContentContext.namespace_, files: files, nativeCoverBytes: coverBytes
        )
    }

    func clearCache(_ kind: ErmaoShared.OfflineCache, context: ContentRequestContext, cache: AuthenticatedCoverCache) async throws {
        guard isCurrent(context) else { throw ManagedDownloadTransferError.unauthorized }
        try await OfflineServices.shared.library.clearCache(namespace: context.sharedContentContext.namespace_, cache: kind)
        if kind == .covers { try await cache.removeNamespace(context.namespaceKey) }
    }

    func removeStored(_ group: ErmaoShared.OfflineStorageGroup, context: ContentRequestContext) async throws -> Bool {
        guard isCurrent(context) else { throw ManagedDownloadTransferError.unauthorized }
        let selected = Set(group.taskIds)
        let current = try await repository.records(namespace: context.namespaceKey)
        var complete = true
        for record in current where selected.contains(record.id) && record.localRelativePath != nil {
            try Task.checkCancellation()
            guard isCurrent(context) else { throw ManagedDownloadTransferError.unauthorized }
            if runningTasks[record.resourceID] != nil {
                complete = false
                continue
            }
            let result = await removeAndAwait(record)
            if result.outcome == .failed { complete = false }
        }
        return complete
    }

    func activate(context: ContentRequestContext) {
        if isCurrent(context) {
            if !automaticResumeEnabled {
                automaticResumeEnabled = true
                reload()
            }
            return
        }
        automaticResumeEnabled = true
        runningTasks.values.forEach { $0.cancel() }
        if self.context?.namespaceKey == context.namespaceKey {
            // Keep each resource reserved until cancellation has persisted its pause.
            self.context = context
            readerFailures = [:]
            return
        }
        runningTasks.removeAll()
        activeManagementResourceIDs.removeAll()
        runningReaderDescriptors.removeAll()
        self.context = context
        records = []
        readerFailures = [:]
        storageErrorCode = nil
        reload()
    }

    func cancelAllTransfers() async {
        automaticResumeEnabled = false
        let tasks = Array(runningTasks.values)
        runningTasks.removeAll()
        activeManagementResourceIDs.removeAll()
        runningReaderDescriptors.removeAll()
        tasks.forEach { $0.cancel() }
        for task in tasks { await task.value }
    }

    func reload() {
        guard let context else { records = []; return }
        Task {
            do {
                let loaded = try await repository.records(namespace: context.namespaceKey)
                guard self.context?.namespaceKey == context.namespaceKey else { return }
                records = loaded; storageErrorCode = nil
                resumeWaiting()
            }
            catch {
                guard self.context?.namespaceKey == context.namespaceKey else { return }
                storageErrorCode = "DOWNLOAD_MANIFEST_READ_FAILED"
            }
        }
    }

    func record(for resourceID: String, assetID: String? = nil) -> ManagedDownloadRecord? {
        records.first { $0.resourceID == resourceID && (assetID == nil || $0.assetID == assetID) }
    }

    func managementResource(for resource: BookResource) -> DownloadManagementResource {
        DownloadManagementAdapter.project(
            resource: resource,
            record: record(for: resource.id).map(catalogRecord),
            active: activeManagementResourceIDs.contains(resource.id)
        )
    }

    func managementResource(for record: ManagedDownloadRecord) -> DownloadManagementResource {
        DownloadManagementAdapter.project(
            resource: DownloadManagementAdapter.catalogResource(record, available: true),
            record: catalogRecord(record),
            active: !record.isVerifiedOfflineCopy && activeManagementResourceIDs.contains(record.resourceID)
        )
    }

    func catalogRecord(_ record: ManagedDownloadRecord) -> ManagedDownloadRecord {
        guard record.isVerifiedOfflineCopy, copies?.outdatedTask(id: record.id) == true else { return record }
        var presented = record
        presented.verification = .invalid
        presented.stableErrorCode = "OFFLINE_UPDATE_NEEDED"
        return presented
    }

    func managementResources(for resources: [BookResource]) -> [DownloadManagementResource] {
        var seen = Set<String>()
        return resources.compactMap { resource in
            guard seen.insert(resource.id).inserted else { return nil }
            return managementResource(for: resource)
        }
    }

    /// Reloads the current namespace before an action is evaluated. A failed
    /// read leaves the in-memory records visible so a network or manifest
    /// failure cannot erase known rows from the management sheet.
    @discardableResult
    func reloadAndAwait(expectedNamespace: String? = nil) async -> Bool {
        guard let currentContext = context else {
            records = []
            return false
        }
        guard expectedNamespace == nil || expectedNamespace == currentContext.namespaceKey else { return false }
        let namespace = expectedNamespace ?? currentContext.namespaceKey
        do {
            let loaded = try await repository.records(namespace: namespace)
            guard self.context?.namespaceKey == namespace else { return false }
            records = loaded
            storageErrorCode = nil
            return true
        } catch {
            guard self.context?.namespaceKey == namespace else { return false }
            storageErrorCode = "DOWNLOAD_MANIFEST_READ_FAILED"
            return false
        }
    }

    /// Executes one shared management action for each selected resource. The
    /// policy is re-evaluated immediately before every item so a batch cannot
    /// apply a stale action after an earlier item changes the catalog.
    func executeManagement(
        action: DownloadManagementAction,
        selectedResourceIDs: Set<String>,
        resources: [BookResource],
        expectedNamespace: String? = nil
    ) async -> [DownloadManagementResult] {
        guard !selectedResourceIDs.isEmpty else { return [] }
        guard let currentContext = context,
              expectedNamespace == nil || expectedNamespace == currentContext.namespaceKey else {
            let outcome: DownloadManagementOutcome = .skipped
            return selectedResourceIDs.sorted().map {
                managementResult(resourceID: $0, action: action, outcome: outcome)
            }
        }
        let namespace = expectedNamespace ?? currentContext.namespaceKey
        guard await reloadAndAwait(expectedNamespace: namespace) else {
            let outcome: DownloadManagementOutcome = context?.namespaceKey == namespace ? .failed : .skipped
            let code: String? = outcome == .failed ? "DOWNLOAD_MANIFEST_READ_FAILED" : nil
            return selectedResourceIDs.sorted().map {
                managementResult(resourceID: $0, action: action, outcome: outcome, failureCode: code)
            }
        }
        var resourceByID: [String: BookResource] = [:]
        for resource in resources { resourceByID[resource.id] = resource }
        var results: [DownloadManagementResult] = []
        let batch = DownloadBatch(automatic: false)
        for resourceID in selectedResourceIDs.sorted() {
            guard context?.namespaceKey == namespace else {
                results.append(managementResult(resourceID: resourceID, action: action, outcome: .skipped))
                continue
            }
            guard await reloadAndAwait(expectedNamespace: namespace) else {
                let outcome: DownloadManagementOutcome = context?.namespaceKey == namespace ? .failed : .skipped
                results.append(managementResult(
                    resourceID: resourceID,
                    action: action,
                    outcome: outcome,
                    failureCode: outcome == .failed ? "DOWNLOAD_MANIFEST_READ_FAILED" : nil
                ))
                continue
            }
            guard resourceByID[resourceID] != nil else {
                results.append(managementResult(resourceID: resourceID, action: action, outcome: .skipped))
                continue
            }
            let latestResources = managementResources(for: resources)
            let applicable = DownloadManagementPolicy.shared.applicable(
                action: action,
                selectedResourceIds: [resourceID],
                resources: latestResources
            )
            guard applicable.contains(resourceID) else {
                results.append(managementResult(resourceID: resourceID, action: action, outcome: .skipped))
                continue
            }
            results.append(await executeApplicableManagementAction(
                action: action,
                resourceID: resourceID,
                expectedNamespace: namespace,
                batch: batch
            ))
        }
        return results
    }

    func enqueue(book: BookCard, resource: BookResource) { start(resourceID: resource.id) }

    func setDownloadMode(_ mode: ErmaoShared.OfflineDownloadMode) async throws {
        guard let context else { throw ManagedDownloadTransferError.unauthorized }
        try await OfflineServices.shared.library.setDownloadMode(
            namespace: context.sharedContentContext.namespace_, mode: mode
        )
    }

    func prepareOffline(_ resourceID: String, context: ContentRequestContext) {
        guard isCurrent(context), !ContentUITestFixture.isEnabled else { return }
        Task { @MainActor [weak self] in
            guard let ids = try? await OfflineServices.shared.library.downloadPlan(
                namespace: context.sharedContentContext.namespace_, resourceId: resourceID
            ), let self, isCurrent(context) else { return }
            let new = ids.filter { runningTasks[$0] == nil && record(for: $0) == nil }
            if !new.isEmpty { _ = enqueueVolumes(new, context: context, automatic: true) }
        }
    }

    func prepareVolume(_ resourceID: String, in context: ContentRequestContext) {
        guard isCurrent(context) else { return }
        start(resourceID: resourceID)
    }

    func downloadMissing(_ resourceID: String, context: ContentRequestContext) async {
        guard isCurrent(context), runningTasks[resourceID] == nil, record(for: resourceID) == nil else { return }
        await start(resourceID: resourceID, batch: DownloadBatch(automatic: true))?.value
    }

    /// Reader bootstrap has already resolved accessible resources in reading order.
    func enqueueVolumes(_ resourceIDs: [String], context: ContentRequestContext, automatic: Bool = false) -> Bool {
        guard isCurrent(context), !resourceIDs.isEmpty else { return false }
        var queued = true
        let batch = DownloadBatch(automatic: automatic)
        for id in resourceIDs where runningTasks[id] == nil {
            if let record = record(for: id), record.namespace == context.namespaceKey {
                let current = managementResource(for: record)
                if current.queuedOrDownloaded { continue }
                guard current.enqueueAction != nil else { queued = false; continue }
            }
            if start(resourceID: id, batch: batch) == nil { queued = false }
        }
        return queued
    }

    func readerCoordinator(context: ContentRequestContext) async throws -> ReaderLaunchCoordinator {
        guard isCurrent(context) else { throw ManagedDownloadTransferError.unauthorized }
        return try await transfer.readerCoordinator(context: context, repository: repository) { [weak self] record in
            await self?.project(record)
        }
    }

    func isCurrent(_ context: ContentRequestContext) -> Bool { self.context?.connectionKey == context.connectionKey }

    /// Returns ownership of the transfer, not ownership of the persisted download.
    func beginReaderDownload(resourceID: String, descriptor: DownloadDescriptor) -> Bool {
        guard context != nil else { return false }
        if let activeDescriptor = runningReaderDescriptors[resourceID] {
            guard PublicKt.downloadDescriptorsMatch(expected: activeDescriptor, candidate: descriptor) else {
                return false
            }
            return false
        }
        guard runningTasks[resourceID] == nil else { return false }
        let owned = true
        runningReaderDescriptors[resourceID] = descriptor
        start(resourceID: resourceID, expectedDescriptor: descriptor)
        if runningTasks[resourceID] == nil {
            runningReaderDescriptors[resourceID] = nil
            return false
        }
        return owned
    }

    func readerRecord(
        descriptor: DownloadDescriptor,
        records candidates: [ManagedDownloadRecord]? = nil
    ) -> ManagedDownloadRecord? {
        (candidates ?? records).first { record in
            guard record.resourceID == descriptor.identity.resourceId,
                  record.assetID == descriptor.identity.assetId,
                  let encoded = record.sharedTaskJSON,
                  let task = try? DownloadCatalogCodec.shared.decode(serialized: encoded)
            else { return false }
            return task.matchesDescriptor(candidate: descriptor)
        }
    }

    func completedReaderRecord(
        descriptor: DownloadDescriptor,
        context: ContentRequestContext
    ) async throws -> ManagedDownloadRecord? {
        let candidates = try await repository.records(namespace: context.namespaceKey)
        return readerRecord(descriptor: descriptor, records: candidates).flatMap { record in
            record.isVerifiedOfflineCopy ? record : nil
        }
    }

    /// Starts or joins the canonical Reader download and waits for its exact,
    /// verified artifact. The Reader never owns a second transfer pipeline;
    /// this method is the small iOS facade used when PDFium must materialize
    /// its remote byte source.
    func awaitVerifiedReaderDownload(
        descriptor: DownloadDescriptor,
        context: ContentRequestContext
    ) async throws -> ManagedDownloadRecord {
        do {
            return try await awaitVerifiedReaderDownloadOperation(
                descriptor: descriptor,
                context: context
            )
        } catch is CancellationError {
            Self.readerMaterializationLogger.notice(
                "pdf_materialization platform=ios resource_id=\(descriptor.identity.resourceId, privacy: .public) stage=download_cancelled result=DOWNLOAD_CANCELLED bytes=\(descriptor.totalBytes, privacy: .public)"
            )
            throw CancellationError()
        } catch let error as ManagedDownloadTransferError {
            Self.readerMaterializationLogger.error(
                "pdf_materialization platform=ios resource_id=\(descriptor.identity.resourceId, privacy: .public) stage=download_failed result=\(error.stableCode, privacy: .public) bytes=\(descriptor.totalBytes, privacy: .public)"
            )
            throw error
        } catch {
            Self.readerMaterializationLogger.error(
                "pdf_materialization platform=ios resource_id=\(descriptor.identity.resourceId, privacy: .public) stage=download_failed result=DOWNLOAD_MANIFEST_READ_FAILED bytes=\(descriptor.totalBytes, privacy: .public)"
            )
            throw error
        }
    }

    private func awaitVerifiedReaderDownloadOperation(
        descriptor: DownloadDescriptor,
        context: ContentRequestContext
    ) async throws -> ManagedDownloadRecord {
        guard isCurrent(context) else { throw ManagedDownloadTransferError.unauthorized }

        if let completed = try await completedReaderRecord(descriptor: descriptor, context: context) {
            Self.readerMaterializationLogger.notice(
                "pdf_materialization platform=ios resource_id=\(descriptor.identity.resourceId, privacy: .public) stage=download_reuse result=verified_existing bytes=\(descriptor.totalBytes, privacy: .public)"
            )
            return completed
        }

        Self.readerMaterializationLogger.notice(
            "pdf_materialization platform=ios resource_id=\(descriptor.identity.resourceId, privacy: .public) stage=download_start result=join_or_start bytes=\(descriptor.totalBytes, privacy: .public)"
        )
        let joinedOrStarted = beginReaderDownload(resourceID: descriptor.identity.resourceId, descriptor: descriptor)
        if !joinedOrStarted,
           let activeDescriptor = runningReaderDescriptors[descriptor.identity.resourceId] {
            guard PublicKt.downloadDescriptorsMatch(expected: activeDescriptor, candidate: descriptor) else {
                throw ManagedDownloadTransferError.versionChanged
            }
        } else if !joinedOrStarted,
                  runningTasks[descriptor.identity.resourceId] != nil,
                  readerRecord(descriptor: descriptor) == nil {
            // A non-Reader transfer owns this resource and its descriptor is
            // not available for an exact join. Do not attach PDFium to it.
            throw ManagedDownloadTransferError.versionChanged
        }
        var joined = !joinedOrStarted
        for await (records, failures, active) in $records.combineLatest($readerFailures, $activeManagementResourceIDs).values {
            try Task.checkCancellation()
            guard isCurrent(context) else { throw CancellationError() }

            let record = readerRecord(descriptor: descriptor, records: records)
            if let record, record.isVerifiedOfflineCopy {
                // Re-read the persisted manifest so a projected Published
                // value can never be mistaken for an exact local artifact.
                if let completed = try await completedReaderRecord(descriptor: descriptor, context: context) {
                    Self.readerMaterializationLogger.notice(
                        "pdf_materialization platform=ios resource_id=\(descriptor.identity.resourceId, privacy: .public) stage=download_complete result=verified_artifact bytes=\(descriptor.totalBytes, privacy: .public)"
                    )
                    return completed
                }
                throw ManagedDownloadTransferError.invalidResponse
            }

            if let code = failures[descriptor.identity.resourceId] { throw Self.transferError(for: code) }
            if joined, DownloadRules.shared.needsReaderTransfer(
                active: active.contains(descriptor.identity.resourceId), reason: record?.stableErrorCode
            ) {
                joined = false
                _ = beginReaderDownload(resourceID: descriptor.identity.resourceId, descriptor: descriptor)
                continue
            }
            guard let record, record.state == .failedRetryable || record.state == .failedTerminal else { continue }
            throw Self.transferError(for: record.stableErrorCode)
        }
        throw ManagedDownloadTransferError.cancelled
    }

    func pauseReaderDownload(resourceID: String) { runningTasks[resourceID]?.cancel() }

    func rebuildReaderDownload(resourceID: String, descriptor: DownloadDescriptor) async -> Bool {
        if let active = runningTasks[resourceID] {
            active.cancel()
            await active.value
        }
        guard runningTasks[resourceID] == nil else { return false }
        return beginReaderDownload(resourceID: resourceID, descriptor: descriptor)
    }

    func pause(_ record: ManagedDownloadRecord) { runningTasks[record.resourceID]?.cancel() }
    func resume(_ record: ManagedDownloadRecord) { start(resourceID: record.resourceID) }
    func retry(_ record: ManagedDownloadRecord) { start(resourceID: record.resourceID) }

    func verifiedReaderHandoff(resourceID: String, assetID: String? = nil, expectedNamespace: String? = nil) async -> ReaderHandoff? {
        guard let record = record(for: resourceID, assetID: assetID),
              expectedNamespace == nil || record.namespace == expectedNamespace,
              record.isVerifiedOfflineCopy,
              await repository.fileURL(for: record) != nil
        else { return nil }
        guard expectedNamespace == nil || context?.namespaceKey == expectedNamespace else { return nil }
        return ManagedReaderAccessPolicy.verifiedLocalHandoff(record: record, resourceID: resourceID)
    }

    private func executeApplicableManagementAction(
        action: DownloadManagementAction,
        resourceID: String,
        expectedNamespace: String,
        batch: DownloadBatch
    ) async -> DownloadManagementResult {
        do {
            switch action {
            case .download, .resume, .retry:
                let accepted = start(resourceID: resourceID, batch: batch) != nil
                return managementResult(
                    resourceID: resourceID,
                    action: action,
                    outcome: accepted ? .accepted : .skipped
                )
            case .pause:
                let completed = try await pauseManagementDownload(resourceID: resourceID, expectedNamespace: expectedNamespace)
                return managementResult(
                    resourceID: resourceID,
                    action: action,
                    outcome: completed ? .completed : .skipped
                )
            case .remove:
                let result = try await removeManagementDownload(resourceID: resourceID, expectedNamespace: expectedNamespace)
                return managementResult(
                    resourceID: resourceID,
                    action: action,
                    outcome: result.outcome,
                    failureCode: result.failureCode
                )
            case .open:
                guard context?.namespaceKey == expectedNamespace else {
                    return managementResult(resourceID: resourceID, action: action, outcome: .skipped)
                }
                let canOpen = await verifiedReaderHandoff(resourceID: resourceID, expectedNamespace: expectedNamespace) != nil
                guard context?.namespaceKey == expectedNamespace else {
                    return managementResult(resourceID: resourceID, action: action, outcome: .skipped)
                }
                return managementResult(
                    resourceID: resourceID,
                    action: action,
                    outcome: canOpen ? .completed : .failed,
                    failureCode: canOpen ? nil : "DOWNLOAD_LOCAL_FILE_INVALID"
                )
            default:
                return managementResult(resourceID: resourceID, action: action, outcome: .skipped)
            }
        } catch is CancellationError {
            return managementResult(resourceID: resourceID, action: action, outcome: .skipped)
        } catch let error as ManagedDownloadTransferError {
            guard context?.namespaceKey == expectedNamespace else {
                return managementResult(resourceID: resourceID, action: action, outcome: .skipped)
            }
            storageErrorCode = error.stableCode
            return managementResult(
                resourceID: resourceID,
                action: action,
                outcome: .failed,
                failureCode: error.stableCode
            )
        } catch {
            guard context?.namespaceKey == expectedNamespace else {
                return managementResult(resourceID: resourceID, action: action, outcome: .skipped)
            }
            storageErrorCode = "DOWNLOAD_MANIFEST_WRITE_FAILED"
            return managementResult(
                resourceID: resourceID,
                action: action,
                outcome: .failed,
                failureCode: "DOWNLOAD_MANIFEST_WRITE_FAILED"
            )
        }
    }

    private func pauseManagementDownload(resourceID: String, expectedNamespace: String) async throws -> Bool {
        guard context?.namespaceKey == expectedNamespace else {
            throw ManagedDownloadTransferError.unauthorized
        }
        if let active = runningTasks[resourceID] {
            active.cancel()
            await active.value
        }
        guard let context, context.namespaceKey == expectedNamespace, isCurrent(context) else {
            throw ManagedDownloadTransferError.unauthorized
        }
        let loaded = try await repository.records(namespace: expectedNamespace)
        guard self.context?.namespaceKey == expectedNamespace else {
            throw ManagedDownloadTransferError.unauthorized
        }
        guard let record = loaded.first(where: { $0.resourceID == resourceID }) else { return false }
        guard let encoded = record.sharedTaskJSON,
              let task = try? DownloadCatalogCodec.shared.decode(serialized: encoded)
        else { return record.state == .paused }

        switch task.status {
        case .paused, .waitingforwifi, .queued, .downloading:
            let pausedTask = try PublicKt.pauseDownloadTask(task: task)
            let pausedRecord = try ManagedDownloadRecord.fromSharedTask(
                pausedTask,
                previous: record,
                namespace: expectedNamespace
            )
            try await repository.update(pausedRecord)
            guard self.context?.namespaceKey == expectedNamespace else {
                throw ManagedDownloadTransferError.unauthorized
            }
            project(pausedRecord)
            return true
        default:
            return false
        }
    }

    private func removeManagementDownload(
        resourceID: String,
        expectedNamespace: String,
        recordID: String? = nil
    ) async throws -> (outcome: DownloadManagementOutcome, failureCode: String?) {
        guard context?.namespaceKey == expectedNamespace else {
            throw ManagedDownloadTransferError.unauthorized
        }

        // Read before cancelling so an old Download Center row cannot cancel
        // a newer task for the same resource. Panel removal passes nil and
        // intentionally targets every current record for that resource.
        let beforeCancel = try await repository.records(namespace: expectedNamespace)
        guard self.context?.namespaceKey == expectedNamespace else {
            throw ManagedDownloadTransferError.unauthorized
        }
        let beforeTargets = beforeCancel.filter { record in
            record.resourceID == resourceID && (recordID == nil || record.id == recordID)
        }
        let hadActiveTask = runningTasks[resourceID] != nil
        guard !beforeTargets.isEmpty || (recordID == nil && hadActiveTask) else {
            return (.skipped, nil)
        }

        let shouldCancel = recordID == nil || beforeTargets.contains {
            $0.state == .queued || $0.state == .downloading
        }
        if shouldCancel, let active = runningTasks[resourceID] {
            active.cancel()
            await active.value
        }
        guard let context, context.namespaceKey == expectedNamespace, isCurrent(context) else {
            throw ManagedDownloadTransferError.unauthorized
        }
        let loaded = try await repository.records(namespace: expectedNamespace)
            .filter { record in
                record.resourceID == resourceID && (recordID == nil || record.id == recordID)
            }
        guard self.context?.namespaceKey == expectedNamespace else {
            throw ManagedDownloadTransferError.unauthorized
        }
        guard !loaded.isEmpty else {
            return hadActiveTask && recordID == nil ? (.completed, nil) : (.skipped, nil)
        }

        var removedIDs = Set<String>()
        var failureCode: String?
        for record in loaded {
            guard self.context?.namespaceKey == expectedNamespace else {
                throw ManagedDownloadTransferError.unauthorized
            }
            do {
                try await repository.remove(record)
                removedIDs.insert(record.id)
            } catch {
                failureCode = "DOWNLOAD_REMOVE_FAILED"
            }
        }
        guard self.context?.namespaceKey == expectedNamespace else {
            throw ManagedDownloadTransferError.unauthorized
        }
        records.removeAll { removedIDs.contains($0.id) }
        if !removedIDs.isEmpty, self.record(for: resourceID) == nil, !ContentUITestFixture.isEnabled,
           OfflineServices.shared.library.currentState.namespace_ == context.sharedContentContext.namespace_ {
            try await OfflineServices.shared.library.removedDownload(
                namespace: context.sharedContentContext.namespace_, resourceId: resourceID
            )
        }
        guard let failureCode else { return (.completed, nil) }
        storageErrorCode = failureCode
        return (.failed, failureCode)
    }

    private func managementResult(
        resourceID: String,
        action: DownloadManagementAction,
        outcome: DownloadManagementOutcome,
        failureCode: String? = nil
    ) -> DownloadManagementResult {
        DownloadManagementResult(
            resourceId: resourceID,
            action: action,
            outcome: outcome,
            failureCode: failureCode
        )
    }

    func remove(_ record: ManagedDownloadRecord) {
        Task { _ = await removeAndAwait(record) }
    }

    /// The catalog deletes the selected asset, while batch management deletes the resource.
    func removeAndAwait(_ record: ManagedDownloadRecord) async -> DownloadManagementResult {
        guard context?.namespaceKey == record.namespace else {
            return managementResult(resourceID: record.resourceID, action: .remove, outcome: .skipped)
        }
        do {
            let result = try await removeManagementDownload(
                resourceID: record.resourceID,
                expectedNamespace: record.namespace,
                recordID: record.id
            )
            if result.outcome == .failed,
               self.context?.namespaceKey == record.namespace {
                storageErrorCode = result.failureCode
            }
            return managementResult(resourceID: record.resourceID, action: .remove, outcome: result.outcome, failureCode: result.failureCode)
        } catch is CancellationError {
            return managementResult(resourceID: record.resourceID, action: .remove, outcome: .skipped)
        } catch let error as ManagedDownloadTransferError {
            if self.context?.namespaceKey == record.namespace { storageErrorCode = error.stableCode }
            return managementResult(resourceID: record.resourceID, action: .remove, outcome: .failed, failureCode: error.stableCode)
        } catch {
            if self.context?.namespaceKey == record.namespace { storageErrorCode = "DOWNLOAD_REMOVE_FAILED" }
            return managementResult(resourceID: record.resourceID, action: .remove, outcome: .failed, failureCode: "DOWNLOAD_REMOVE_FAILED")
        }
    }

    func remove(resourceID: String) { if let record = record(for: resourceID) { remove(record) } }
    func remove(bookID: String) { records.filter { $0.bookID == bookID }.forEach(remove) }
    func localFileURL(for record: ManagedDownloadRecord) async -> URL? { await repository.fileURL(for: record) }

    @discardableResult
    private func start(resourceID: String, expectedDescriptor: DownloadDescriptor? = nil, batch: DownloadBatch = DownloadBatch(automatic: false)) -> Task<Void, Never>? {
        guard let context, runningTasks[resourceID] == nil else { return nil }
        readerFailures[resourceID] = nil
        let task = Task { [weak self, repository, transfer] in
            guard let self else { return }
            defer {
                if self.context?.namespaceKey == context.namespaceKey {
                    self.runningTasks[resourceID] = nil
                    self.activeManagementResourceIDs.remove(resourceID)
                    if expectedDescriptor != nil { self.runningReaderDescriptors[resourceID] = nil }
                }
            }
            do {
                try await transfer.download(batch: batch, context: context, resourceID: resourceID, repository: repository, expectedDescriptor: expectedDescriptor) { [weak self] record in
                    await self?.project(record)
                }
                if !Task.isCancelled, self.isCurrent(context),
                   DownloadRules.shared.shouldResume(reason: self.record(for: resourceID)?.stableErrorCode) {
                    Task { @MainActor [weak self] in self?.resumeWaiting() }
                }
            } catch is CancellationError {
                // The shared use case persists pause before returning cancellation.
            } catch let error as ManagedDownloadTransferError {
                guard !Task.isCancelled, self.context?.namespaceKey == context.namespaceKey else { return }
                if error != .cancelled { self.storageErrorCode = error.stableCode }
                self.readerFailures[resourceID] = error.stableCode
            } catch {
                guard !Task.isCancelled, self.context?.namespaceKey == context.namespaceKey else { return }
                self.storageErrorCode = "DOWNLOAD_MANIFEST_WRITE_FAILED"
                self.readerFailures[resourceID] = "DOWNLOAD_MANIFEST_WRITE_FAILED"
            }
        }
        runningTasks[resourceID] = task
        activeManagementResourceIDs.insert(resourceID)
        return task
    }

    private func project(_ record: ManagedDownloadRecord) {
        guard context?.namespaceKey == record.namespace else { return }
        if let index = records.firstIndex(where: { $0.id == record.id }) { records[index] = record }
        else { records.append(record) }
        records.sort { $0.updatedAt > $1.updatedAt }
    }

    private static func transferError(for code: String?) -> ManagedDownloadTransferError {
        switch code {
        case "ASSET_VERSION_CHANGED": return .versionChanged
        case "DOWNLOAD_USAGE_FAILED": return .storageReadFailed
        case "DOWNLOAD_INSUFFICIENT_SPACE": return .insufficientSpace
        case "DOWNLOAD_UNAUTHORIZED": return .unauthorized
        case "DOWNLOAD_CONTENT_UNAVAILABLE": return .inaccessible
        case "DOWNLOAD_INVALID_RESPONSE", "DOWNLOAD_LOCAL_FILE_INVALID": return .invalidResponse
        case "DOWNLOAD_CANCELLED": return .cancelled
        default: return .transportUnavailable
        }
    }

}

extension ContentRequestContext {
    var downloadRequestContext: DownloadRequestContext {
        PublicKt.createDownloadRequestContext(
            profileId: profileID, displayName: profileDisplayName, baseUrl: baseURL,
            serverIdentity: serverIdentity, acceptsInsecureTls: acceptsInsecureTLS,
            userId: userID, authorizationVersion: authorizationVersion
        )
    }
}

struct CompositePrivateContentCache: PrivateContentCacheClearing {
    let coverCache: AuthenticatedCoverCache
    let downloads: ManagedDownloadStore
    let reader: (any PrivateContentCacheClearing)?

    init(
        coverCache: AuthenticatedCoverCache,
        downloads: ManagedDownloadStore,
        reader: (any PrivateContentCacheClearing)? = nil
    ) {
        self.coverCache = coverCache
        self.downloads = downloads
        self.reader = reader
    }

    func removeNamespace(_ namespace: String) async throws {
        try await coverCache.removeNamespace(namespace)
        try await downloads.removeNamespace(namespace)
        try await reader?.removeNamespace(namespace)
    }
}
