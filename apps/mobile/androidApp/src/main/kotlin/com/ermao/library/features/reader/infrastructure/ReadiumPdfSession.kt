package com.ermao.library.features.reader.infrastructure


import com.ermao.library.shared.modules.reader.PdfRangeLoader
import com.ermao.library.shared.modules.reader.pdfBookmarkId
import com.ermao.library.shared.modules.reader.pdfLocatorPage
import com.ermao.library.shared.modules.reader.pdfPageAtProgress
import com.ermao.library.shared.modules.reader.pdfPhysicalPages
import com.ermao.library.shared.modules.reader.pdfTableOfContents
import com.ermao.library.shared.modules.reader.PdfRangeFailure

import com.ermao.library.shared.modules.reader.PdfRangeMemory
import com.ermao.library.features.reader.application.ReaderBookmarkChange
import com.ermao.library.features.reader.application.PdfReturnPosition
import com.ermao.library.features.reader.application.pdfForDisplay
import com.ermao.library.shared.modules.reader.ReaderPdfFlow
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfTextPort
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.modules.reader.ReaderOpaqueLocator
import com.ermao.library.shared.modules.tts.TtsSession
import com.ermao.library.shared.modules.reader.ReaderNotebook
import com.ermao.library.shared.modules.reader.ReaderAnnotation
import com.ermao.library.shared.modules.reader.pdfRasterSize
import com.ermao.library.features.reader.application.ReaderPdfTextTools
import com.ermao.library.features.reader.application.ReaderPageAutoPlayback
import com.ermao.library.features.reader.application.AutoReading
import com.ermao.library.R
import com.ermao.library.features.reader.application.ReaderResumeNotice
import com.ermao.library.features.reader.application.ReaderStartupPositionSource
import com.ermao.library.shared.modules.reader.ReaderMorphology
import com.ermao.library.shared.modules.reader.ReaderAutoRead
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import org.readium.r2.shared.util.ThrowableError
import org.readium.r2.shared.util.data.ReadError
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.publication.services.positions

internal fun ReadError.pdfReaderError(): ReaderError {
    val failure = (cause as? ThrowableError<*>)?.throwable as? ReaderOpenFailure
    return failure?.readerError ?: ReaderError(ReaderErrorCode.RenderFailed)
}

@OptIn(ExperimentalReadiumApi::class)
internal class ReadiumPdfSession(
    private val source: ReaderSource,
    private var systemDark: Boolean,
    private val textPort: ReaderPdfTextPort?,
    private val playback: ReaderPlayback,
    private val playbackNamespace: ReaderSyncNamespace,
    private val author: String?,
    private val bookTitle: String,
    private val pdfStore: AndroidReaderPreferencesStore? = null,
    private val descriptor: com.ermao.library.shared.modules.downloads.DownloadDescriptor? = null,
    @Suppress("unused") private val expectedPageCount: Int?,
    private val canonicalPages: List<ReaderPdfPage>,
    private val onUnhandledTap: (Float, Float) -> Unit,
    private val publicationStore: AndroidReaderPublicationStore,
    private val progressStore: ReaderPositionSyncingStore,
    private val deviceIdentity: AndroidReaderDeviceIdentity,
    private val remotePdfium: AndroidRemotePdfiumSessionConfiguration? = null,
    private val remoteSnapshot: ReaderProgressSnapshotV5? = null,
    private val initialTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = null,
    private val startupPositionSource: ReaderStartupPositionSource = ReaderStartupPositionSource.Start,
    private val progressCoordinator: ReaderPositionSyncCoordinator? = null,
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
    override val inputs by lazy {
        com.ermao.library.features.reader.application.ReaderInputSession(
            bookmarkSyncPort?.preferences?.let { port ->
                com.ermao.library.shared.modules.reader.ReaderDeviceSync(
                    port, pdfStore?.styleAssets, deviceIdentity.stableDeviceId(), deviceIdentity.settingsName(), commonOnly = true,
                )
            },
        )
    }
    private val version = descriptor?.source
    override var capabilities = ReaderCapabilities(
        canGoPrevious = true, canGoNext = true, hasTableOfContents = true,
        supportsBookmarks = true, supportsAnnotations = false,
        supportsTheme = true,
        supportsSystemTheme = true, supportsFontSize = false, supportsFontFamily = false,
        supportsFontWeight = false, supportsLineHeight = false,
        supportsPositiveLetterSpacing = false, supportsNegativeLetterSpacing = false,
        supportsPageMargins = false, supportsPageWidth = true, supportsReadingMode = false,
        supportsSpreadMode = false, supportsParagraphLayout = false,
        supportsProgressStyles = true, supportsClock = true, supportsKeepAwake = true,
        supportsSwipeToggle = false, supportsPageTurnAnimation = false,
        supportsSmartOptimization = false,
        supportsVolumeKeyPageTurn = true,
        supportsPdfFit = true, supportsPdfZoomPreference = true,
        supportsPdfRotation = true, supportsPdfCropMargins = true,
    )
        private set
    private val _contentError = MutableStateFlow<ReaderError?>(null)
    override val contentError = _contentError.asStateFlow()
    private val _currentLocation = MutableStateFlow<ReaderLocation?>(null)
    override val currentLocation: StateFlow<ReaderLocation?> = _currentLocation.asStateFlow()
    private val _preferences = MutableStateFlow(ReaderPreferences())
    override val preferences: StateFlow<ReaderPreferences> = _preferences.asStateFlow()
    private val _resumeNotice = MutableStateFlow<ReaderResumeNotice?>(null)
    override val resumeNotice: StateFlow<ReaderResumeNotice?> = _resumeNotice.asStateFlow()
    private val _resumeActionFailed = MutableStateFlow(false)
    override val resumeActionFailed: StateFlow<Boolean> = _resumeActionFailed.asStateFlow()
    override var tableOfContents: List<ReaderTocEntry> = emptyList()
        private set

    private var publication: Publication? = null

    private var navigator: PdfNavigatorFragment<ShukuPdfiumSettings, ShukuPdfiumPreferences>? = null
    private var nativeDocument: ShukuPdfiumDocument? = null
    override var textTools: ReaderPdfTextTools? = null
        private set
    override val pdfAutomatic = ReaderPageAutoPlayback(::showAutomaticLayout)
    override var speech: PdfReadAloud? = null
        private set
    private var pdfView: ShukuPdfiumDocumentFragment? = null
    private val returnPoint = MutableStateFlow<PdfReturnPosition?>(null)
    override val pdfReturnPosition = returnPoint.asStateFlow()
    private var positions: List<Locator> = emptyList()
    private var pageCount: Int = 0
    override val pdfPageCount: Int get() = pageCount
    private var pages: List<ReaderPdfPage> = emptyList()
    private var navigatorJob: Job? = null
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
        resolvePdfPage = ::pageForPosition,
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
        pdfStore?.let { _preferences.value = it.load() }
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
        bookmarkCoordinator.load()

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
        val server = remoteSnapshot?.takeIf { startupPositionSource == ReaderStartupPositionSource.ServerSnapshot }
        val saved = localPosition?.position ?: server?.position
        val restorePage = explicitPage ?: saved?.let {
            pageForPosition(it) ?: throw ReaderOpenFailure(ReaderError(ReaderErrorCode.LocationRestoreFailed))
        }
        val initialLocator = restorePage?.let(positions::get)
        if (explicitPage == null && restorePage != null) {
            val location = restorePage.toLocation()
            _currentLocation.value = location
            lastPersistedLocation = location
        }
        tableOfContents = pdfTableOfContents(canonicalPages, pageCount).mapIndexed { ordinal, page ->
            ReaderTocEntry(
                title = page.title,
                location = page.pageIndex.toLocation(),
                id = "pdf-toc-$ordinal",
                index = page.pageIndex,
            )
        }
        val factory = navigatorFactory(opened, initialLocator)
        @Suppress("UNCHECKED_CAST")
        val created = factory.instantiate(classLoader, PdfNavigatorFragment::class.java.name)
            as PdfNavigatorFragment<ShukuPdfiumSettings, ShukuPdfiumPreferences>
        navigator = created
        created.addInputListener(object : org.readium.r2.navigator.input.InputListener {
            override fun onTap(event: org.readium.r2.navigator.input.TapEvent): Boolean {
                onUnhandledTap(
                    event.point.x / (created.view?.width ?: 1).coerceAtLeast(1),
                    event.point.y / (created.view?.height ?: 1).coerceAtLeast(1),
                )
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
            modifiedAtMillis = if (version != null) version.sourceModifiedAtMillis else file.lastModified(),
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
            modifiedAtMillis = version?.sourceModifiedAtMillis,
            identifier = remoteSource.resourceId,
            title = remoteSource.displayTitle,
        )
    }

    private suspend fun openPdfiumPublication(
        dataSource: AndroidPdfiumDataSource,
        modifiedAtMillis: Long?,
        identifier: String,
        title: String,
    ): Publication = try {
        val document = ShukuPdfiumDocument.open(dataSource, identifier)
        nativeDocument = document
        val editionKey = source.pdfEditionKey(dataSource.length, modifiedAtMillis)
        bookmarkCoordinator.bindPdfEdition(editionKey)
        pdfStore?.bindPdf(editionKey)
        pages = pdfPhysicalPages(canonicalPages, document.pageCount)
        val edition = source.pdfTextEdition(descriptor, dataSource.length)
        capabilities = capabilities.copy(supportsAnnotations = edition != null)
        val sync = bookmarkSyncPort?.notes
        textTools = ReaderPdfTextTools(
            ReaderNotebook(bookmarkStore.notes, sync, identifier, source.bookId.orEmpty(), bookTitle),
            sync != null, edition.orEmpty(), author, document.pageCount, ::currentPage,
            { page -> playback.app.getString(R.string.reader_pdf_page, page + 1) },
            load = { index ->
                check(nativeDocument === document)
                val port = checkNotNull(textPort)
                check(edition != null) { "ASSET_VERSION_CHANGED" }
                port.page(identifier, checkNotNull(source.assetId), dataSource.length, checkNotNull(modifiedAtMillis), index)
                    .also { check(it.pageIndex == index && nativeDocument === document) }
            },
            jump = ::visitPassage,
            redraw = { pdfView?.redrawMarks() },
        )
        createShukuPdfPublication(
            identifier = identifier,
            title = title,
            pages = pages,
        )
    } catch (cancelled: CancellationException) {
        closeNativeDocumentAndJoin()
        throw cancelled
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
            ShukuPdfiumEngineProvider(
                document, checkNotNull(textTools), ::interruptReading,
                onDocument = { pdfView = it },
                restoreFocus = { page -> if (initialTarget == null) pdfStore?.pdfFocus(page) else null },
                rememberViewport = { page, focus, gesture ->
                    if (gesture != null) {
                        val current = _preferences.value
                        updatePreferences(current.copy(pdf = current.pdf.copy(fit = gesture.fit, zoom = gesture.zoom)))
                    }
                    pdfStore?.rememberPdfFocus(page, focus)
                },
            ),
        ).createFragmentFactory(
            initialLocator = initialLocator,
            initialPreferences = ShukuPdfiumPreferences(displaySettings),
            listener = object : PdfNavigatorFragment.Listener {
                override fun onResourceLoadFailed(
                    href: org.readium.r2.shared.util.Url,
                    error: ReadError,
                ) {
                    failReading(document, error.pdfReaderError())
                }
            },
        )
    }

    override fun bind(scope: CoroutineScope) {
        val currentNavigator = checkNotNull(navigator) { "Reader navigator is not prepared" }
        check(navigatorJob == null) { "Reader navigator is already bound" }
        sessionScope = scope
        val tools = checkNotNull(textTools)
        tools.bind(scope)
        speech = PdfReadAloud(
            scope, playback, TtsSession(java.util.UUID.randomUUID().toString(), playbackNamespace,
                source.bookId?.takeIf { it.isNotBlank() } ?: "local-${source.resourceId}", source.resourceId),
            bookTitle, checkNotNull(publication), tools, pageCount, ::currentPage,
            locator = { page -> ReaderOpaqueLocator.parse(positions[page].toJSON().toString()) },
            preferences = { _preferences.value.speech },
            follow = { page, box -> pdfView?.followPassage(page, box) == true },
        )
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
        navigatorJob = scope.launch {
            // The native navigator owns playback even while the Compose controls are hidden.
            launch {
                pdfAutomatic.state.collectLatest { state ->
                    if (state == AutoReading.Running) {
                        speech?.yieldToReading()
                        pdfView?.runAutomatic(pdfAutomatic) ?: pdfAutomatic.pause()
                    }
                }
            }
            var restored = remoteSnapshot?.takeIf {
                initialTarget == null && startupPositionSource == ReaderStartupPositionSource.ServerSnapshot
            }
            currentNavigator.currentLocator.collect { locator ->
                lastObservedLocator = locator
                val page = locator.pageIndex()?.takeIf(::isValidPage) ?: return@collect
                val location = page.toLocation()
                _currentLocation.value = location
                restored?.let { snapshot ->
                    restored = null
                    if (lastPersistedLocation == location) {
                        try {
                            progressCoordinator?.rememberRestoredPosition(snapshot, deviceIdentity.stableDeviceId())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            java.util.logging.Logger.getLogger("MobileReader").log(
                                java.util.logging.Level.WARNING, "reader_pdf_restore_save_failed", failure,
                            )
                        }
                    }
                }
                persist(locator, location)
            }
        }
    }

    private fun currentPage() = (_currentLocation.value as? PdfReaderLocation)?.pageIndex ?: 0

    override fun playTts() {
        pdfAutomatic.stop()
        speech?.resume()
    }

    override fun speakPdfSelection(value: ReaderAnnotation) {
        pdfAutomatic.stop()
        speech?.start(value)
    }

    override fun stopTts() { speech?.stop() }

    private fun interruptReading() {
        pdfAutomatic.pause()
        speech?.yieldToReading()
    }

    private fun visitPassage(index: Int, focus: ReaderPdfPoint): Boolean {
        if (!isValidPage(index)) return false
        interruptReading()
        val current = currentPage()
        val settings = _preferences.value.pdf
        val origin = PdfReturnPosition(current, pdfView?.currentFocus, settings.fit, settings.zoom)
        if (pdfView?.openAt(index, focus) != true) return false
        returnPoint.value = origin
        dismissResumeNotice()
        return true
    }

    override fun goPrevious(): Boolean {
        interruptReading()
        dismissResumeNotice()
        if (displaySettings.flow == ReaderPdfFlow.Continuous) return pdfView?.turnStrip(false) == true
        return navigator?.goBackward(animated = navigationAnimationsEnabled()) ?: false
    }

    override fun goNext(): Boolean {
        interruptReading()
        dismissResumeNotice()
        if (displaySettings.flow == ReaderPdfFlow.Continuous) return pdfView?.turnStrip(true) == true
        return navigator?.goForward(animated = navigationAnimationsEnabled()) ?: false
    }

    override fun goTo(location: ReaderLocation): Boolean {
        val pdf = location as? PdfReaderLocation ?: return false
        if (!isValidPage(pdf.pageIndex)) return false
        interruptReading()
        dismissResumeNotice()
        requestedNavigationTarget = com.ermao.library.shared.modules.reader.ReaderNavigationTargetPdf(pdf.pageIndex)
        val previous = _currentLocation.value as? PdfReaderLocation
        val settings = _preferences.value.pdf
        val origin = previous?.takeUnless { it.pageIndex == pdf.pageIndex }?.let {
            PdfReturnPosition(it.pageIndex, pdfView?.currentFocus, settings.fit, settings.zoom)
        }
        if (navigator?.go(positions[pdf.pageIndex], animated = navigationAnimationsEnabled()) != true) return false
        if (origin != null) returnPoint.value = origin
        return true
    }

    override fun returnFromPdfJump(): Boolean {
        interruptReading()
        textTools?.endPreview()
        textTools?.dismiss()
        val saved = returnPoint.value ?: return false
        val view = pdfView ?: return false
        val current = _preferences.value
        val settings = current.pdf.copy(fit = saved.fit, zoom = saved.zoom)
        try {
            updatePreferences(current.copy(pdf = settings))
        } catch (_: com.ermao.library.features.reader.application.ReaderPreferenceSaveFailure) {
            return false
        }
        if (!view.openAt(saved.pageIndex, saved.focus, displaySettings)) return false
        requestedNavigationTarget = com.ermao.library.shared.modules.reader.ReaderNavigationTargetPdf(saved.pageIndex)
        returnPoint.value = null
        return true
    }

    override suspend fun pdfPreview(index: Int): android.graphics.Bitmap? {
        if (!isValidPage(index)) return null
        val document = nativeDocument ?: return null
        val requested = displaySettings
        return try {
            document.thumbnail(index, requested).takeIf { image ->
                val current = nativeDocument === document && requested == displaySettings
                if (!current) image.recycle()
                current
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val rejection = error.pdfPublicationFailure() ?: throw error
            withContext(Dispatchers.Main.immediate) {
                if (requested == displaySettings) failReading(document, rejection.readerError)
            }
            null
        }
    }

    override suspend fun pdfOcrSource(index: Int, width: Int, height: Int): android.graphics.Bitmap {
        val document = checkNotNull(nativeDocument)
        require(isValidPage(index))
        try {
            val page = document.pageSize(index)
            val w = page.widthPoints.toDouble()
            val h = page.heightPoints.toDouble()
            val raster = checkNotNull(pdfRasterSize(w, h, maxOf(width / w, height / h)))
            return document.renderPage(index, raster.width, raster.height)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val failure = error.pdfPublicationFailure() ?: throw error
            withContext(Dispatchers.Main.immediate) { failReading(document, failure.readerError) }
            throw failure
        }
    }

    private fun failReading(document: ShukuPdfiumDocument, error: ReaderError) {
        if (nativeDocument !== document || _contentError.value != null) return
        _contentError.value = error
        release()
    }

    override fun goToTotalProgression(totalProgression: Double): Boolean {
        require(totalProgression in 0.0..1.0) { "Total progression is outside 0..1" }
        val page = pdfPageAtProgress(totalProgression, pageCount)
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
        interruptReading()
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
    private val displaySettings get() = displaySettings(pdfAutomatic.scrolling)

    private fun displaySettings(scroll: Boolean?) = (scroll?.let {
        ReaderAutoRead.render(_preferences.value, morphology, it)
    } ?: _preferences.value).pdfForDisplay(systemDark)

    private fun showAutomaticLayout(scroll: Boolean?) {
        navigator?.submitPreferences(ShukuPdfiumPreferences(displaySettings(scroll)))
    }

    override fun updatePdfSystemTheme(systemDark: Boolean) {
        if (this.systemDark == systemDark) return
        updateDisplay { this.systemDark = systemDark }
    }

    override fun updatePreferences(updated: ReaderPreferences) {
        if (_preferences.value == updated) return
        persistPreferences(updated)
        if (updated.pdf.flow != _preferences.value.pdf.flow) pdfAutomatic.stop()
        updateDisplay { _preferences.value = updated }
    }

    private inline fun updateDisplay(change: () -> Unit) {
        val previous = displaySettings
        change()
        val next = displaySettings
        if (previous != next) navigator?.submitPreferences(ShukuPdfiumPreferences(next))
    }

    override fun refreshBookmarks() = bookmarkCoordinator.refresh()

    override fun toggleCurrentBookmark(): ReaderBookmarkChange? =
        bookmarkCoordinator.toggleCurrentBookmark()

    override fun undoBookmarkChange(change: ReaderBookmarkChange): Boolean =
        bookmarkCoordinator.undoBookmarkChange(change)

    override fun renameBookmark(id: String, label: String): Boolean = bookmarkCoordinator.renameBookmark(id, label)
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
        navigatorJob?.cancel()
        navigatorJob = null
        bookmarkCoordinator.release()
        sessionScope = null
        pdfAutomatic.stop()
        speech?.release()
        speech = null
        textTools?.release()
        textTools = null
        navigator = null
        pdfView?.stopReading()
        pdfView = null
        returnPoint.value = null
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
    private fun Int.toLocation() = PdfReaderLocation(
        pageIndex = this,
        pageProgression = 0.0,
    )
    private fun Locator.pageIndex(): Int? = locations.position?.minus(1)
    private suspend fun loadPositionSafely(): ReaderPositionLocalState? = try {
        progressStore.load(source.resourceId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        throw ReaderOpenFailure(ReaderError(ReaderErrorCode.LocationRestoreFailed), cause = failure)
    }

    private fun pageForPosition(position: ReaderPositionReport): Int? {
        val locator = runCatching {
            val json = org.json.JSONObject(position.locator.canonicalJson)
            // Readium 3.3 consumes the field via optInt, which would turn "1" or 1.5 into page one.
            val page = json.optJSONObject("locations")?.opt("position") as? Number ?: return null
            if (page.toDouble() != page.toInt().toDouble()) return null
            Locator.fromJSON(json)
        }.getOrNull() ?: return null
        if (locator.mediaType != org.readium.r2.shared.util.mediatype.MediaType.PDF) return null
        return pdfLocatorPage(locator.href.toString(), locator.locations.position, pageCount)
    }

    private fun currentBookmarkPosition(): ReaderPositionReport? {
        val location = _currentLocation.value as? PdfReaderLocation ?: return null
        val locator = lastObservedLocator ?: positions.getOrNull(location.pageIndex) ?: return null
        return positionReport(locator, location.pageIndex)
    }

    private fun currentBookmarkLabel(): String {
        val pageIndex = (_currentLocation.value as? PdfReaderLocation)?.pageIndex ?: return source.displayTitle
        return pages.getOrNull(pageIndex)?.title ?: (pageIndex + 1).toString()
    }

    override fun pdfBookmarkPage(bookmark: ReaderBookmark): Int? = pageForPosition(bookmark.position)

    private fun bookmarkId(position: ReaderPositionReport): String =
        pageForPosition(position)?.let(::pdfBookmarkId).orEmpty()

    private fun navigateToBookmarkPosition(position: ReaderPositionReport): Boolean =
        pageForPosition(position)?.let { goTo(it.toLocation()) } ?: false

    private fun positionReport(locator: Locator, page: Int): ReaderPositionReport {
        val progression = if (pageCount <= 1) 1.0 else page.toDouble() / (pageCount - 1)
        return ReaderPositionReport(
            locator = ReaderOpaqueLocator.parse(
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
}

internal data class AndroidRemotePdfiumSessionConfiguration(
    val cache: PdfRangeMemory,
    val server: PdfRangeServerPort,
    val materializeOriginal: suspend () -> File,
)
