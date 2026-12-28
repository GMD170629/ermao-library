package com.ermao.library.features.reader.infrastructure


import com.ermao.library.shared.modules.reader.PdfRangeLoader
import com.ermao.library.shared.modules.reader.PdfRangeFailure

import com.ermao.library.shared.modules.reader.PdfRangeMemory
import com.ermao.library.features.reader.application.ReaderBookmarkChange
import com.ermao.library.features.reader.application.ReaderResumeNotice
import com.ermao.library.features.reader.application.ReaderStartupPositionSource
import com.ermao.library.shared.modules.reader.ReaderMorphology
import com.ermao.library.shared.modules.reader.LocalReaderSource
import com.ermao.library.shared.modules.reader.PdfRangeServerPort
import com.ermao.library.shared.modules.reader.PdfReaderLocation
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncPort
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncTarget
import com.ermao.library.shared.modules.reader.ReaderCapabilities
import com.ermao.library.shared.modules.reader.ReaderError
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderLocation
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderPdfPage
import com.ermao.library.shared.modules.reader.ReaderSource
import com.ermao.library.shared.modules.reader.RemoteByteRangeReaderSource
import com.ermao.library.shared.modules.reader.RemoteComicReaderSource
import com.ermao.library.shared.modules.reader.domain.PdfRangeCacheIdentity
import java.io.File
import com.ermao.library.shared.modules.reader.ReaderProgressPresentationUpdate
import com.ermao.library.shared.modules.reader.ReaderProgressSnapshotV5
import com.ermao.library.shared.modules.reader.ReaderPositionLocalState
import com.ermao.library.shared.modules.reader.ReaderPositionPresentation
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.reader.ReaderPositionSyncCoordinator
import com.ermao.library.shared.modules.reader.ReaderPositionSyncingStore
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.shared.modules.reader.readerErrorCodeForFailure
import com.ermao.library.shared.modules.reader.readerSafetyDrmFailure
import com.ermao.library.shared.modules.reader.createReaderProgressPresentationUpdate
import java.io.FileNotFoundException
import androidx.fragment.app.FragmentFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readium.r2.navigator.pdf.PdfNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.publication.services.positions

@OptIn(ExperimentalReadiumApi::class)
internal class ReadiumPdfSession(
    private val source: ReaderSource,
    @Suppress("unused") private val expectedPageCount: Int?,
    private val canonicalPages: List<ReaderPdfPage>,
    private val onUnhandledTap: (Float) -> Unit,
    private val publicationStore: AndroidReaderPublicationStore,
    private val progressStore: ReaderPositionSyncingStore,
    private val deviceIdentity: AndroidReaderDeviceIdentity,
    private val remotePdfium: AndroidRemotePdfiumSessionConfiguration? = null,
    private val remoteSnapshot: ReaderProgressSnapshotV5? = null,
    private val initialTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = null,
    private val startupPositionSource: ReaderStartupPositionSource = ReaderStartupPositionSource.Start,
    private val progressCoordinator: ReaderPositionSyncCoordinator? = null,
    initialPreferences: ReaderPreferences = ReaderPreferences(),
    private val persistPreferences: (ReaderPreferences) -> Unit = {},
    private val bookmarkStore: AndroidReaderBookmarkStore,
    private val bookmarkSyncPort: ReaderBookmarkSyncPort? = null,
    private val bookmarkSyncTarget: ReaderBookmarkSyncTarget? = null,
    private val nowEpochMillis: () -> Long = System::currentTimeMillis,
    private val presentationNamespaceKey: String? = null,
    private val publishProgressUpdate: (ReaderProgressPresentationUpdate) -> Unit = {},
) : AndroidReaderNavigatorSession {
    override var requestedNavigationTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = initialTarget
        private set
    override val morphology = ReaderMorphology.Pdf
    override val capabilities = ReaderCapabilities(
        canGoPrevious = true, canGoNext = true, hasTableOfContents = true,
        supportsBookmarks = true, supportsAnnotations = false, supportsTheme = true,
        supportsSystemTheme = true, supportsFontSize = false, supportsFontFamily = false,
        supportsFontWeight = false, supportsLineHeight = false,
        supportsPositiveLetterSpacing = false, supportsNegativeLetterSpacing = false,
        supportsPageMargins = false, supportsPageWidth = true, supportsReadingMode = false,
        supportsSpreadMode = false, supportsParagraphLayout = false,
        supportsProgressStyles = true, supportsClock = true, supportsKeepAwake = true, supportsTapZones = true,
        supportsSwipeToggle = false, supportsPageTurnAnimation = false,
        supportsSmartOptimization = false, supportsKeyboardPageTurn = true,
        supportsVolumeKeyPageTurn = true,
        supportsPdfFit = false,
    )
    private val _currentLocation = MutableStateFlow<ReaderLocation?>(null)
    override val currentLocation: StateFlow<ReaderLocation?> = _currentLocation.asStateFlow()
    private val _preferences = MutableStateFlow(initialPreferences)
    override val preferences: StateFlow<ReaderPreferences> = _preferences.asStateFlow()
    private val _resumeNotice = MutableStateFlow<ReaderResumeNotice?>(null)
    override val resumeNotice: StateFlow<ReaderResumeNotice?> = _resumeNotice.asStateFlow()
    private val _resumeActionFailed = MutableStateFlow(false)
    override val resumeActionFailed: StateFlow<Boolean> = _resumeActionFailed.asStateFlow()
    override var tableOfContents: List<ReaderTocEntry> = emptyList()
        private set

    private var publication: Publication? = null

    private var navigator: PdfNavigatorFragment<*, *>? = null
    private var nativeDocument: ShukuPdfiumDocument? = null
    private var positions: List<Locator> = emptyList()
    private var pageCount: Int = 0
    private var pages: List<ReaderPdfPage> = emptyList()
    private var locationJob: Job? = null
    private var sessionScope: CoroutineScope? = null
    private var lastObservedLocator: Locator? = null
    private var lastPersistedLocation: PdfReaderLocation? = null
    private var remoteTarget: ReaderProgressSnapshotV5? = null
    private var prepared = false
    private val saveMutex = Mutex()

    private val bookmarkCoordinator = AndroidReaderBookmarkCoordinator(
        bookmarkStore = bookmarkStore,
        bookmarkSyncPort = bookmarkSyncPort,
        bookmarkSyncTarget = bookmarkSyncTarget,
        currentPosition = ::currentBookmarkPosition,
        bookmarkLabel = ::currentBookmarkLabel,
        bookmarkId = ::bookmarkId,
        navigateToPosition = ::navigateToBookmarkPosition,
        nowEpochMillis = nowEpochMillis,
    )

    override val bookmarks: StateFlow<List<ReaderBookmark>> = bookmarkCoordinator.bookmarks
    override val bookmarkSyncPending: StateFlow<Boolean> = bookmarkCoordinator.bookmarkSyncPending

    override suspend fun prepare(classLoader: ClassLoader): PdfNavigatorFragment<*, *> {
        check(!prepared) { "Reader session is already prepared" }
        prepared = true
        val opened = openPublication()
        if (opened.isRestricted) {
            closeOpeningResources(opened)
            val failure = readerSafetyDrmFailure()
            throw ReaderOpenFailure(
                ReaderError(
                    code = readerErrorCodeForFailure(failure.errorCode, recoverable = false),
                    safeContext = mapOf(
                        "ruleId" to failure.ruleId,
                        "errorCode" to failure.errorCode,
                    ),
                ),
            )
        }
        if (!opened.conformsTo(Publication.Profile.PDF)) {
            closeOpeningResources(opened)
            throw ReaderOpenFailure(ReaderError(ReaderErrorCode.UnsupportedFormat))
        }
        publication = opened
        bookmarkCoordinator.load()
        positions = opened.positions()
        progressCoordinator?.beginSession(remoteSnapshot)
        val openedPageCount = opened.metadata.numberOfPages
            ?: nativeDocument?.pageCount
            ?: positions.size.takeIf { it > 0 }
        if (openedPageCount == null || openedPageCount <= 0 || positions.size != openedPageCount) {
            release()
            throw ReaderOpenFailure(ReaderError(ReaderErrorCode.CorruptFile))
        }
        pageCount = openedPageCount
        pages = pageHints(openedPageCount)

        val explicitPage = initialTarget?.let { target ->
            (target as? com.ermao.library.shared.modules.reader.ReaderNavigationTargetPdf)?.pageIndex?.takeIf(::isValidPage)
                ?: throw ReaderOpenFailure(ReaderError(ReaderErrorCode.LocationRestoreFailed))
        }
        val localPosition = if (
            initialTarget == null &&
            startupPositionSource in setOf(
                ReaderStartupPositionSource.LocalPending,
                ReaderStartupPositionSource.LocalOnly,
                ReaderStartupPositionSource.LocalFallback,
            )
        ) {
            loadPositionSafely()
        } else {
            null
        }
        val restorePage = when {
            explicitPage != null -> explicitPage
            localPosition != null -> pageForPosition(localPosition.position)
            startupPositionSource == ReaderStartupPositionSource.ServerSnapshot && remoteSnapshot != null ->
                pageForPosition(remoteSnapshot.position)
            else -> null
        }
        val initialLocator = restorePage?.let(positions::get)
        if (localPosition != null && restorePage != null) {
            val location = restorePage.toLocation()
            _currentLocation.value = location
            lastPersistedLocation = location
        }
        tableOfContents = pages.map { page ->
            ReaderTocEntry(
                title = page.title,
                location = page.pageIndex.toLocation(),
                id = "pdf-page-${page.pageIndex}",
                index = page.pageIndex,
            )
        }
        val factory = navigatorFactory(opened, initialLocator)
        @Suppress("UNCHECKED_CAST")
        val created = factory.instantiate(classLoader, PdfNavigatorFragment::class.java.name)
            as PdfNavigatorFragment<*, *>
        navigator = created
        created.addInputListener(object : org.readium.r2.navigator.input.InputListener {
            override fun onTap(event: org.readium.r2.navigator.input.TapEvent): Boolean {
                onUnhandledTap(event.point.x / (created.view?.width ?: 1).coerceAtLeast(1))
                return true
            }
        })
        return created
    }

    private suspend fun openPublication(): Publication = when (val currentSource = source) {
        is LocalReaderSource -> openLocalPublication(currentSource)
        is RemoteByteRangeReaderSource -> openRemotePublication(currentSource)
        is RemoteComicReaderSource -> throw ReaderOpenFailure(ReaderError(ReaderErrorCode.UnsupportedFormat))
    }

    private suspend fun openLocalPublication(localSource: LocalReaderSource): Publication {
        val file = try {
            publicationStore.resolve(localSource)
        } catch (error: IllegalArgumentException) {
            throw ReaderOpenFailure(ReaderError(ReaderErrorCode.ResourceMissing), cause = error)
        } catch (error: FileNotFoundException) {
            throw ReaderOpenFailure(ReaderError(ReaderErrorCode.ResourceMissing), cause = error)
        }
        return openPdfiumPublication(
            dataSource = AndroidLocalPdfiumDataSource(file),
            identifier = localSource.resourceId,
            title = localSource.displayTitle,
        )
    }

    private suspend fun openRemotePublication(remoteSource: RemoteByteRangeReaderSource): Publication {
        val configuration = remotePdfium
            ?: throw ReaderOpenFailure(ReaderError(ReaderErrorCode.ReaderEngineError))
        val identity = PdfRangeCacheIdentity(
            namespace = remoteSource.namespace,
            resourceId = remoteSource.resourceId,
        )
        val loader = PdfRangeLoader(
            source = remoteSource,
            identity = identity,
            cache = configuration.cache,
            server = configuration.server,
        )
        return openPdfiumPublication(
            dataSource = AndroidRemotePdfiumDataSource(
                length = remoteSource.expectedSizeBytes,
                loader = loader,
                resourceId = remoteSource.resourceId,
                materializeOriginal = configuration.materializeOriginal,
            ),
            identifier = remoteSource.resourceId,
            title = remoteSource.displayTitle,
        )
    }

    private suspend fun openPdfiumPublication(
        dataSource: AndroidPdfiumDataSource,
        identifier: String,
        title: String,
    ): Publication = try {
        val document = ShukuPdfiumDocument.open(dataSource, identifier)
        nativeDocument = document
        createShukuPdfPublication(
            identifier = identifier,
            title = title,
            pages = pageHints(document.pageCount),
        )
    } catch (failure: ReaderOpenFailure) {
        closeNativeDocumentAndJoin()
        throw failure
    } catch (failure: PdfRangeFailure) {
        closeNativeDocumentAndJoin()
        val safeContext = failure.safetyFailure?.let { safety ->
            mapOf("ruleId" to safety.ruleId, "errorCode" to safety.errorCode)
        }.orEmpty()
        throw ReaderOpenFailure(ReaderError(failure.code, safeContext), cause = failure)
    } catch (failure: ShukuPdfiumFailure) {
        closeNativeDocumentAndJoin()
        throw ReaderOpenFailure(ReaderError(failure.code, failure.safeContext), cause = failure)
    } catch (failure: OutOfMemoryError) {
        closeNativeDocumentAndJoin()
        throw ReaderOpenFailure(ReaderError(ReaderErrorCode.OutOfMemoryRisk), cause = failure)
    } catch (failure: RuntimeException) {
        closeNativeDocumentAndJoin()
        throw ReaderOpenFailure(ReaderError(ReaderErrorCode.ReaderEngineError), cause = failure)
    }

    private fun navigatorFactory(opened: Publication, initialLocator: Locator?): FragmentFactory {
        val document = checkNotNull(nativeDocument) { "PDFium document is not open" }
        return org.readium.r2.navigator.pdf.PdfNavigatorFactory(
            opened,
            ShukuPdfiumEngineProvider(document),
        ).createFragmentFactory(initialLocator = initialLocator)
    }

    override fun bind(scope: CoroutineScope) {
        val currentNavigator = checkNotNull(navigator) { "Reader navigator is not prepared" }
        check(locationJob == null) { "Reader navigator is already bound" }
        sessionScope = scope
        bookmarkCoordinator.bind(scope)
        progressCoordinator?.let { coordinator ->
            scope.launch {
                coordinator.remotePositionNotices.collectLatest { notice ->
                    remoteTarget = notice?.snapshot
                    _resumeActionFailed.value = false
                    _resumeNotice.value = notice?.snapshot?.let(::resumeNotice)
                }
            }
        }
        locationJob = scope.launch {
            currentNavigator.currentLocator.collect { locator ->
                lastObservedLocator = locator
                val page = locator.pageIndex()?.takeIf(::isValidPage) ?: return@collect
                val location = page.toLocation()
                _currentLocation.value = location
                persist(locator, location)
            }
        }
    }

    override fun goPrevious(): Boolean {
        dismissResumeNotice()
        return navigator?.goBackward(animated = navigationAnimationsEnabled()) ?: false
    }

    override fun goNext(): Boolean {
        dismissResumeNotice()
        return navigator?.goForward(animated = navigationAnimationsEnabled()) ?: false
    }

    override fun goTo(location: ReaderLocation): Boolean {
        val pdf = location as? PdfReaderLocation ?: return false
        if (!isValidPage(pdf.pageIndex)) return false
        dismissResumeNotice()
        requestedNavigationTarget = com.ermao.library.shared.modules.reader.ReaderNavigationTargetPdf(pdf.pageIndex)
        return navigator?.go(positions[pdf.pageIndex], animated = navigationAnimationsEnabled()) ?: false
    }

    override fun goToTotalProgression(totalProgression: Double): Boolean {
        require(totalProgression in 0.0..1.0) { "Total progression is outside 0..1" }
        val page = (positions.lastIndex * totalProgression).toInt().coerceIn(positions.indices)
        return goTo(page.toLocation())
    }

    private fun navigationAnimationsEnabled(): Boolean =
        shouldAnimateAndroidReaderNavigation(_preferences.value, morphology)

    override fun dismissResumeNotice() {
        remoteTarget = null
        _resumeNotice.value = null
        _resumeActionFailed.value = false
        progressCoordinator?.dismissRemotePositionNotice()
    }
    override fun returnToResumeNotice(): Boolean {
        val snapshot = remoteTarget ?: return false
        val page = pageForPosition(snapshot.position) ?: run {
            _resumeActionFailed.value = true
            return false
        }
        val moved = runCatching {
            navigator?.go(positions[page], animated = navigationAnimationsEnabled()) == true
        }.getOrDefault(false)
        if (!moved) {
            _resumeActionFailed.value = true
            return false
        }
        sessionScope?.launch {
            runCatching {
                progressCoordinator?.acceptRemotePosition(
                    ReaderPositionLocalState(
                        resourceId = source.resourceId,
                        clientId = deviceIdentity.stableDeviceId(),
                        capturedAtEpochMillis = snapshot.capturedAtEpochMillis,
                        position = snapshot.position,
                    ),
                    snapshot,
                )
            }
        }
        lastPersistedLocation = page.toLocation()
        remoteTarget = null
        _resumeNotice.value = null
        return true
    }
    override fun updatePreferences(updated: ReaderPreferences) {
        val supported = updated
        if (_preferences.value == supported) return
        persistPreferences(supported)
        _preferences.value = supported
    }
    override fun refreshBookmarks() = bookmarkCoordinator.refresh()

    override fun toggleCurrentBookmark(): ReaderBookmarkChange? =
        bookmarkCoordinator.toggleCurrentBookmark()

    override fun undoBookmarkChange(change: ReaderBookmarkChange): Boolean =
        bookmarkCoordinator.undoBookmarkChange(change)

    override fun removeBookmark(id: String) = bookmarkCoordinator.removeBookmark(id)

    override fun undoBookmarkRemoval(id: String): Boolean =
        bookmarkCoordinator.undoBookmarkRemoval(id)

    override fun goToBookmark(id: String): Boolean = bookmarkCoordinator.goToBookmark(id)
    override suspend fun flush() {
        (_currentLocation.value as? PdfReaderLocation)?.let { location ->
            val locator = positions.getOrNull(location.pageIndex) ?: return@let
            persist(locator, location)
        }
    }
    override suspend fun close() {
        val document = nativeDocument
        try {
            flush()
        } finally {
            release()
            document?.closeAndJoin()
        }
    }
    override fun release() {
        locationJob?.cancel()
        locationJob = null
        bookmarkCoordinator.release()
        sessionScope = null
        navigator = null
        positions = emptyList()
        lastObservedLocator = null
        remoteTarget = null
        publication?.close()
        publication = null
        closeNativeDocument()
    }

    private suspend fun closeOpeningResources(opened: Publication) {
        opened.close()
        closeNativeDocumentAndJoin()
    }

    private fun closeNativeDocument() {
        nativeDocument?.close()
        nativeDocument = null
        remotePdfium?.cache?.clear()
    }

    private suspend fun closeNativeDocumentAndJoin() {
        val document = nativeDocument
        closeNativeDocument()
        document?.closeAndJoin()
    }

    private fun isValidPage(pageIndex: Int): Boolean = pageIndex in 0 until pageCount
    private fun pageHints(count: Int): List<ReaderPdfPage> = List(count) { index ->
        ReaderPdfPage(index, canonicalPages.getOrNull(index)?.title ?: "${index + 1}")
    }
    private fun Int.toLocation() = PdfReaderLocation(
        pageIndex = this,
        pageProgression = 0.0,
    )
    private fun Locator.pageIndex(): Int? = locations.position?.minus(1)
    private suspend fun loadPositionSafely(): ReaderPositionLocalState? = try {
        progressStore.load(source.resourceId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    private fun pageForPosition(position: ReaderPositionReport): Int? = runCatching {
        Locator.fromJSON(org.json.JSONObject(position.locator.canonicalJson))?.pageIndex()
    }.getOrNull()?.takeIf(::isValidPage)

    private fun currentBookmarkPosition(): ReaderPositionReport? {
        val location = _currentLocation.value as? PdfReaderLocation ?: return null
        val locator = lastObservedLocator ?: positions.getOrNull(location.pageIndex) ?: return null
        return positionReport(locator, location.pageIndex)
    }

    private fun currentBookmarkLabel(): String {
        val pageIndex = (_currentLocation.value as? PdfReaderLocation)?.pageIndex ?: return source.displayTitle
        return pages.getOrNull(pageIndex)?.title ?: (pageIndex + 1).toString()
    }

    private fun bookmarkId(position: ReaderPositionReport): String {
        val pageIndex = position.presentation.page?.number?.minus(1)
            ?: pageForPosition(position)
        return pageIndex?.takeIf(::isValidPage)?.let { "pdf:position:$it" }.orEmpty()
    }

    private fun navigateToBookmarkPosition(position: ReaderPositionReport): Boolean {
        val locator = runCatching {
            Locator.fromJSON(org.json.JSONObject(position.locator.canonicalJson))
        }.getOrNull() ?: return false
        val locatorHref = locator.href.toString().substringBefore('#')
        if (locatorHref !in PDF_READER_HREFS) return false
        val presentedHref = position.presentation.currentHref?.substringBefore('#')
        if (presentedHref != null && presentedHref !in PDF_READER_HREFS) return false
        val presentationPage = position.presentation.page?.number?.minus(1)
            ?.takeIf { it >= 0 }
        val locatorPage = locator.pageIndex()
        if (presentationPage != null && locatorPage != null && presentationPage != locatorPage) {
            return false
        }
        val pageIndex = presentationPage ?: locatorPage ?: return false
        if (!isValidPage(pageIndex)) return false
        if (position.presentation.page?.total?.let { it != pageCount } == true) return false
        return goTo(pageIndex.toLocation())
    }

    private fun positionReport(locator: Locator, page: Int): ReaderPositionReport {
        val progression = if (pageCount <= 1) 1.0 else page.toDouble() / (pageCount - 1)
        return ReaderPositionReport(
            locator = com.ermao.library.shared.modules.reader.ReaderOpaqueLocator.parse(
                locator.toJSON().toString(),
            ),
            presentation = ReaderPositionPresentation(
                displayPercent = progression * 100.0,
                totalProgression = progression,
                currentHref = locator.href.toString(),
                chapter = null,
                page = com.ermao.library.shared.modules.reader.ReaderPagePresentation(page + 1, pageCount),
                playback = null,
            ),
        )
    }

    private suspend fun persist(locator: Locator, location: PdfReaderLocation) = saveMutex.withLock {
        if (lastPersistedLocation == location) return@withLock
        val capturedAt = nowEpochMillis()
        val report = positionReport(locator, location.pageIndex)
        val position = ReaderPositionLocalState(
            resourceId = source.resourceId,
            clientId = deviceIdentity.stableDeviceId(),
            capturedAtEpochMillis = capturedAt,
            position = report,
        )
        try {
            progressStore.save(position)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withLock
        }
        lastPersistedLocation = location
        val namespace = presentationNamespaceKey ?: return@withLock
        val bookId = source.bookId ?: return@withLock
        publishProgressUpdate(createReaderProgressPresentationUpdate(
            namespaceKey = namespace,
            bookId = bookId,
            resourceId = source.resourceId,
            position = report,
            capturedAtEpochMillis = capturedAt,
        ))
    }

    private fun resumeNotice(snapshot: ReaderProgressSnapshotV5): ReaderResumeNotice = ReaderResumeNotice(
        capturedAtEpochMillis = snapshot.capturedAtEpochMillis,
        percent = snapshot.position.presentation.displayPercent,
        chapterLabel = snapshot.position.presentation.chapter?.title,
        pageNumber = snapshot.position.presentation.page?.number,
    )

    private companion object {
        val PDF_READER_HREFS = setOf("publication.pdf", "document.pdf")
    }
}

internal data class AndroidRemotePdfiumSessionConfiguration(
    val cache: PdfRangeMemory,
    val server: PdfRangeServerPort,
    val materializeOriginal: suspend () -> File,
)
