package com.ermao.library.features.reader.infrastructure

import com.ermao.library.features.reader.application.applyReaderPreferenceChange
import com.ermao.library.features.reader.application.ReaderBookmarkChange
import com.ermao.library.features.reader.application.ReaderResumeNotice
import com.ermao.library.features.reader.application.ReaderStartupPositionSource
import com.ermao.library.shared.modules.reader.ReaderMorphology
import com.ermao.library.shared.modules.reader.ComicReaderLocation
import com.ermao.library.shared.modules.reader.ComicPageIndex
import com.ermao.library.shared.modules.reader.ComicPageReference
import com.ermao.library.shared.modules.reader.LocalReaderSource
import com.ermao.library.features.reader.application.ComicOriginal
import com.ermao.library.features.reader.application.ReaderPageAutoPlayback
import com.ermao.library.features.reader.application.ComicPageActions
import com.ermao.library.features.reader.application.ComicPageTarget
import com.ermao.library.shared.modules.reader.ComicDoubleTapAction
import com.ermao.library.shared.modules.reader.ComicGuidedPage
import com.ermao.library.shared.modules.reader.ComicPageRegion
import com.ermao.library.shared.modules.reader.ReaderComicDirection
import com.ermao.library.shared.modules.reader.ReaderComicImageVariant
import com.ermao.library.shared.modules.reader.ComicPageDelivery
import com.ermao.library.shared.modules.reader.application.ComicPageReadResult
import com.ermao.library.shared.modules.reader.RemoteComicReaderSource
import com.ermao.library.shared.modules.reader.ReaderSource
import com.ermao.library.shared.modules.reader.ComicPageServerPort
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncPort
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncTarget
import com.ermao.library.shared.modules.reader.ReaderCapabilities
import com.ermao.library.shared.modules.reader.ReaderComicPage
import com.ermao.library.shared.modules.reader.ReaderError
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderLocation
import com.ermao.library.shared.modules.reader.ReaderSafetyException
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderProgressPresentationUpdate
import com.ermao.library.shared.modules.reader.ReaderProgressSnapshotV5
import com.ermao.library.shared.modules.reader.ReaderPositionLocalState
import com.ermao.library.shared.modules.reader.ReaderPositionPresentation
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.reader.ReaderPositionSyncCoordinator
import com.ermao.library.shared.modules.reader.ReaderPositionSyncingStore
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.shared.modules.reader.ReaderComicCapabilities
import com.ermao.library.shared.modules.reader.ReaderControl
import com.ermao.library.shared.modules.reader.changedReaderControls
import com.ermao.library.shared.modules.reader.createReaderProgressPresentationUpdate
import com.ermao.library.shared.modules.reader.readerErrorCodeForFailure
import java.io.FileNotFoundException
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.Locator

internal class ReadiumComicSession(
    private val bookTitle: String,
    private val source: ReaderSource,
    private val canonicalPages: List<ReaderComicPage>,
    private val archivePassword: String? = null,
    private val imageBook: AndroidImageBook? = null,
    private val onUnhandledTap: (Float, Float) -> Unit,
    private val onBoundary: (Boolean) -> Boolean = { false },
    private val bookPreferences: AndroidReaderPreferencesStore? = null,
    private val publicationStore: AndroidReaderPublicationStore,
    private val localPageSetDirectory: File? = null,
    private val progressStore: ReaderPositionSyncingStore,
    private val deviceIdentity: AndroidReaderDeviceIdentity,
    private val readium: AndroidReadiumRuntime,
    private val comicPageServer: ComicPageServerPort? = null,
    private val remoteSnapshot: ReaderProgressSnapshotV5? = null,
    private val initialTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = null,
    private val startupPositionSource: ReaderStartupPositionSource = ReaderStartupPositionSource.Start,
    private val progressCoordinator: ReaderPositionSyncCoordinator? = null,
    initialPreferences: ReaderPreferences = ReaderPreferences(),
    private val persistPreferences: (ReaderPreferences, Boolean) -> Unit,
    private val bookmarkStore: AndroidReaderBookmarkStore,
    private val bookmarkSyncPort: ReaderBookmarkSyncPort? = null,
    private val bookmarkSyncTarget: ReaderBookmarkSyncTarget? = null,
    private val nowEpochMillis: () -> Long = System::currentTimeMillis,
    private val presentationNamespaceKey: String? = null,
    private val publishProgressUpdate: (ReaderProgressPresentationUpdate) -> Unit = {},
) : AndroidReaderNavigatorSession, ComicPageActions {
    private val delivery = comicPageServer?.let(::ComicPageDelivery)
    private val target = MutableStateFlow<ComicPageTarget?>(null)
    override val automatic = ReaderPageAutoPlayback()
    private val guideState = MutableStateFlow<ComicGuidedPage?>(null)
    override val guide = guideState.asStateFlow()
    private val doubleTap = MutableStateFlow(bookPreferences?.doubleTapAction ?: ComicDoubleTapAction.Off)
    override val doubleTapAction = doubleTap.asStateFlow()
    override val canSetDefaultDirection get() = bookPreferences?.followsDeviceDirection == true

    override fun setGuided(enabled: Boolean) {
        navigator?.setGuided(enabled)
    }

    override fun setDoubleTapAction(action: ComicDoubleTapAction) {
        bookPreferences?.doubleTapAction = action
        doubleTap.value = action
    }

    override fun setDefaultDirection(direction: ReaderComicDirection): Boolean {
        val store = bookPreferences ?: return false
        if (!store.followsDeviceDirection) return false
        return try {
            val updated = store.saveDefaultComicDirection(direction)
            navigator?.updatePreferences(updated)
            _preferences.value = updated
            true
        } catch (error: RuntimeException) {
            Logger.getLogger("MobileReader").log(Level.WARNING, "comic_default_direction_failed", error)
            false
        }
    }

    override fun turnVolume(forward: Boolean): Boolean = onBoundary(forward)
    suspend fun awaitVisiblePages(): Boolean = navigator?.awaitVisiblePages() == true
    override val pageTarget = target.asStateFlow()
    override val pageCount get() = canonicalPages.size

    override fun openPageTools(index: Int?, jump: Boolean) {
        val page = index ?: (_currentLocation.value as? ComicReaderLocation)?.pageIndex ?: return
        if (page !in canonicalPages.indices) return
        automatic.stop()
        target.value = ComicPageTarget(page, jump = jump)
    }

    override fun closePageTools() { target.value = null }

    override fun jumpToPage(index: Int): Boolean {
        val page = canonicalPages.getOrNull(index) ?: return false
        return goTo(page.toLocation()) || (navigator?.currentLocation?.value as? ComicReaderLocation)?.pageIndex == index
    }

    override fun isOriginal(index: Int): Boolean =
        source !is RemoteComicReaderSource || _preferences.value.comic.imageVariant == ReaderComicImageVariant.Original ||
            navigator?.originalIndex == index || delivery?.wasFallback(index) == true

    override suspend fun original(index: Int): ComicOriginal {
        val page = canonicalPages[index]
        if (source !is RemoteComicReaderSource) {
            return ComicOriginal(requireNotNull(navigator).readBytes(page), page.mediaType)
        }
        return when (val result = requireNotNull(delivery).read(source, index, ReaderComicImageVariant.Original)) {
            is ComicPageReadResult.Content -> ComicOriginal(result.bytes, result.mediaType)
            is ComicPageReadResult.Failure -> {
                when (result.readerError.code) {
                    ReaderErrorCode.PublicationChanged, ReaderErrorCode.Unauthorized, ReaderErrorCode.Forbidden -> {
                        closePageTools()
                        _contentError.value = result.readerError
                    }
                    else -> Unit
                }
                throw ReaderOpenFailure(result.readerError)
            }
        }
    }

    override suspend fun renderOriginal(index: Int, width: Int, height: Int): android.graphics.Bitmap {
        val data = original(index)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            requireNotNull(navigator).decodeComicBitmap(data.bytes, width, height)
        }
    }

    override suspend fun showOriginal(index: Int): Boolean {
        if (isOriginal(index)) return true
        val image = original(index)
        return navigator?.showOriginal(index, image.bytes) == true
    }

    override fun renameBookmark(id: String, label: String): Boolean = bookmarkCoordinator.renameBookmark(id, label)

    override val morphology = ReaderMorphology.Comic
    override val inputs by lazy {
        com.ermao.library.features.reader.application.ReaderInputSession(
            bookmarkSyncPort?.preferences?.let { port ->
                com.ermao.library.shared.modules.reader.ReaderDeviceSync(
                    port, bookPreferences?.styleAssets, deviceIdentity.stableDeviceId(), deviceIdentity.settingsName(), commonOnly = true,
                )
            },
        )
    }
    override val capabilities = ReaderCapabilities(
        canGoPrevious = true,
        canGoNext = true,
        hasTableOfContents = true,
        supportsBookmarks = true,
        supportsAnnotations = false,
        supportsTheme = true,
        supportsSystemTheme = true,
        supportsFontSize = false,
        supportsFontFamily = false,
        supportsFontWeight = false,
        supportsLineHeight = false,
        supportsPositiveLetterSpacing = false,
        supportsNegativeLetterSpacing = false,
        supportsPageMargins = false,
        supportsPageWidth = true,
        supportsReadingMode = true,
        supportsSpreadMode = true,
        supportsParagraphLayout = false,
        supportsProgressStyles = true,
        supportsClock = true,
        supportsKeepAwake = true,
        supportsTapZones = true,
        supportsSwipeToggle = true,
        supportsPageTurnAnimation = true,
        supportsSmartOptimization = false,
        supportsKeyboardPageTurn = true,
        supportsVolumeKeyPageTurn = true,
        comic = ReaderComicCapabilities(
            supportsFlow = true,
            supportsSpread = true,
            supportsDirection = true,
            supportsCoverSingle = true,
            supportsPageGap = true,
            supportsZoom = true,
            supportsFit = true,
            supportsQuality = source is RemoteComicReaderSource,
            supportsAnimation = true,
            supportsPageWidth = true,
        ),
    )
    private val _contentError = MutableStateFlow<ReaderError?>(null)
    override val contentError: StateFlow<ReaderError?> = _contentError.asStateFlow()

    private val _currentLocation = MutableStateFlow<ReaderLocation?>(null)
    override val currentLocation: StateFlow<ReaderLocation?> = _currentLocation.asStateFlow()
    private val _presentationProgress = MutableStateFlow<Double?>(null)
    override val presentationProgress: StateFlow<Double?> = _presentationProgress.asStateFlow()
    private val singlePages = MutableStateFlow(bookPreferences?.singlePages().orEmpty())
    override val comicSingles = singlePages.asStateFlow()
    private val volumeStart = MutableStateFlow(true)
    override val atComicStart = volumeStart.asStateFlow()
    private val volumeEnd = MutableStateFlow(false)
    override val atComicEnd = volumeEnd.asStateFlow()

    override fun toggleComicSingle(pageIndex: Int): Boolean {
        val current = navigator ?: return false
        val store = bookPreferences ?: return false
        if (pageIndex !in canonicalPages.indices) return false
        return try {
            singlePages.value = store.toggleSingle(pageIndex)
            current.setSinglePages(singlePages.value)
            true
        } catch (error: RuntimeException) {
            Logger.getLogger("MobileReader").log(Level.WARNING, "comic_pairing_save_failed", error)
            false
        }
    }

    private val _preferences = MutableStateFlow(initialPreferences)
    override val preferences: StateFlow<ReaderPreferences> = _preferences.asStateFlow()
    private val _resumeNotice = MutableStateFlow<ReaderResumeNotice?>(null)
    override val resumeNotice: StateFlow<ReaderResumeNotice?> = _resumeNotice.asStateFlow()
    private val _resumeActionFailed = MutableStateFlow(false)
    override val resumeActionFailed: StateFlow<Boolean> = _resumeActionFailed.asStateFlow()
    override var tableOfContents: List<ReaderTocEntry> = emptyList()
        private set

    private var publication: Publication? = null
    private var navigator: ComicNavigatorFragment? = null
    private var locationJob: Job? = null
    private var presentationJob: Job? = null
    private var sessionScope: CoroutineScope? = null
    private var lastPersistedLocation: ComicReaderLocation? = null
    private val pageIndex = ComicPageIndex(canonicalPages.map { it.resourceHref })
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
        resolveComicPage = { position ->
            if (imageBook == null || com.ermao.library.shared.modules.reader.ImageBookChapter.isImage(locatorFrom(position)?.mediaType.toString())) {
                resolvePage(position)
            } else null
        },
        navigateToPosition = ::navigateToBookmarkPosition,
        nowEpochMillis = nowEpochMillis,
    )

    override val bookmarks: StateFlow<List<ReaderBookmark>> = bookmarkCoordinator.bookmarks
    override val bookmarkSyncPending: StateFlow<Boolean> = bookmarkCoordinator.bookmarkSyncPending


    override suspend fun prepare(@Suppress("UNUSED_PARAMETER") classLoader: ClassLoader): androidx.fragment.app.Fragment {
        check(!prepared) { "Reader session is already prepared" }
        prepared = true
        val opened = try {
            imageBook?.publication ?: when (source) {
                is LocalReaderSource -> {
                    if (source.sourceFormat == com.ermao.library.shared.modules.reader.ReaderSourceFormat.ImageDir) {
                        ImageDirectoryReadiumPublicationFactory().open(
                            requireNotNull(localPageSetDirectory) { "IMAGE_DIR bundle is missing" },
                            source.resourceId,
                            source.displayTitle,
                        )
                    } else {
                        if (source.sourceFormat !in setOf(
                            com.ermao.library.shared.modules.reader.ReaderSourceFormat.Cbz,
                            com.ermao.library.shared.modules.reader.ReaderSourceFormat.Zip,
                            com.ermao.library.shared.modules.reader.ReaderSourceFormat.Cbr,
                            com.ermao.library.shared.modules.reader.ReaderSourceFormat.Rar,
                            com.ermao.library.shared.modules.reader.ReaderSourceFormat.Cb7,
                            com.ermao.library.shared.modules.reader.ReaderSourceFormat.SevenZ,
                            )
                        ) {
                            throw ReaderOpenFailure(ReaderError(ReaderErrorCode.ComicArchiveFormatUnsupported))
                        }
                        val file = publicationStore.resolve(source)
                        CbzReadiumPublicationFactory().open(file, source.displayTitle, canonicalPages, archivePassword)
                    }
                }
                is RemoteComicReaderSource -> RemoteComicReadiumPublicationFactory(
                    requireNotNull(delivery) { "Comic page server is missing" },
                ).open(source, _preferences.value.comic.imageVariant)
                else -> throw IllegalArgumentException("Comic source is unsupported")
            }
        } catch (error: ReaderOpenFailure) {
            throw error
        } catch (error: FileNotFoundException) {
            throw ReaderOpenFailure(ReaderError(ReaderErrorCode.ResourceMissing), cause = error)
        } catch (error: ReaderSafetyException) {
            throw ReaderOpenFailure(
                ReaderError(
                    code = readerErrorCodeForFailure(error.failure.errorCode, recoverable = false),
                    safeContext = mapOf(
                        "ruleId" to error.failure.ruleId,
                        "errorCode" to error.failure.errorCode,
                    ),
                ),
                cause = error,
            )
        } catch (error: IllegalArgumentException) {
            val code = if (source is LocalReaderSource) {
                ReaderErrorCode.ComicArchiveCorrupt
            } else {
                ReaderErrorCode.ReaderEngineError
            }
            throw ReaderOpenFailure(ReaderError(code), cause = error)
        }
        publication = opened
        bookmarkCoordinator.load()
        val edge = initialTarget as? com.ermao.library.shared.modules.reader.ReaderNavigationTargetVolumeEdge
        val explicitPage = initialTarget?.let { target ->
            if (edge != null) return@let if (edge.atEnd) canonicalPages.last() else canonicalPages.first()
            val comic = target as? com.ermao.library.shared.modules.reader.ReaderNavigationTargetComic
            canonicalPages.firstOrNull { it.pageIndex == comic?.pageIndex && it.resourceHref == comic.resourceHref }
                ?: restoreFailure()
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
        val restoredSnapshot = remoteSnapshot?.takeIf {
            initialTarget == null && startupPositionSource == ReaderStartupPositionSource.ServerSnapshot
        }
        val restorePage = when {
            explicitPage != null -> explicitPage
            localPosition != null -> pageForPosition(localPosition.position) ?: restoreFailure()
            restoredSnapshot != null -> pageForPosition(restoredSnapshot.position) ?: restoreFailure()
            startupPositionSource == ReaderStartupPositionSource.LocalPending -> restoreFailure()
            else -> null
        }
        val resume = localPosition?.position ?: restoredSnapshot?.position
        val restoredOffset = if (edge?.atEnd == true && _preferences.value.comic.flow ==
            com.ermao.library.shared.modules.reader.ReaderReadingMode.ContinuousScroll
        ) 1.0 else imageBook?.let { readingOffset(it.initialOffset, opening = true) }
            ?: offsetForPosition(resume, opening = true)
        // An image-book layout switch uses an explicit page to mount the
        // navigator. It restores the existing position, just like a cold open.
        if (restorePage != null && (explicitPage == null || imageBook != null)) {
            lastPersistedLocation = restorePage.toLocation().copy(progression = restoredOffset)
            _currentLocation.value = lastPersistedLocation
        }
        tableOfContents = canonicalPages.map { page ->
            ReaderTocEntry(
                title = page.title ?: (page.pageIndex + 1).toString(),
                location = page.toLocation(),
                id = if (imageBook == null) page.resourceHref else "image-${page.pageIndex}",
                index = page.pageIndex,
            )
        }
        guideState.value = bookPreferences?.guidedPage(restorePage?.pageIndex ?: 0, edge?.atEnd == true)
        return ComicNavigatorFragment().also {
            it.configure(
                publication = opened,
                imageLinks = imageBook?.images,
                pages = canonicalPages,
                preferences = _preferences.value,
                initialPageIndex = restorePage?.pageIndex ?: 0,
                singlePages = singlePages.value,
                initialOffset = restoredOffset,
                startAtEnd = edge?.atEnd == true,
                onUnhandledTap = onUnhandledTap,
                actions = this,
                guideState = guideState,
                bookTitle = bookTitle,
                volumeTitle = source.displayTitle,
                onWindow = { indices -> delivery?.present(indices) },
                onError = { _contentError.value = it },
            )
            navigator = it
            if (restoredSnapshot != null) {
                try {
                    progressCoordinator?.rememberRestoredPosition(restoredSnapshot, deviceIdentity.stableDeviceId())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.getLogger("MobileReader").log(Level.WARNING, "comic_restore_cache_failed", error)
                }
            }
        }
    }

    override suspend fun comicPreview(pageIndex: Int): android.graphics.Bitmap? {
        val page = canonicalPages.getOrNull(pageIndex) ?: return null
        return if (source is RemoteComicReaderSource) {
            val bytes = comicPageServer?.preview(source, pageIndex) ?: return null
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                navigator?.decodeComicBitmap(bytes, 480, 480)
            }
        } else navigator?.preview(page)
    }

    override fun bind(scope: CoroutineScope) {
        val currentNavigator = checkNotNull(navigator) { "Reader navigator is not prepared" }
        check(locationJob == null) { "Reader navigator is already bound" }
        check(presentationJob == null) { "Reader presentation is already bound" }
        sessionScope = scope
        bookmarkCoordinator.bind(scope)
        presentationJob = scope.launch {
            // Bind only after the incoming volume has been accepted. A failed preview
            // must not replace the previous volume's saved stop.
            // The visible page can finish detection before bind() runs.
            var saved = guide.value?.pending()
            combine(currentNavigator.presentation, guide) { view, stop -> view to stop }.collect { (current, stop) ->
                _presentationProgress.value = current?.progress
                volumeStart.value = current?.atStart == true && (stop == null || stop.panel != null && stop.index == 0)
                volumeEnd.value = current?.atEnd == true && (stop == null || stop.panel != null && stop.index == stop.panels.lastIndex)
                if (stop != saved && (stop == null || stop.panel != null)) {
                    bookPreferences?.rememberGuide(stop)
                    saved = stop
                }
            }
        }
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
            currentNavigator.currentLocation.collect { locationValue ->
                val location = locationValue as? ComicReaderLocation ?: return@collect
                val locator = locatorForPage(location.pageIndex) ?: return@collect
                _currentLocation.value = location
                val presentationProgress = currentNavigator.currentProgress
                persist(locator, location, presentationProgress)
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
        val comic = location as? ComicReaderLocation ?: return false
        val page = canonicalPages.getOrNull(comic.pageIndex)
            ?.takeIf { it.resourceHref == comic.resourceHref }
        ?: return false
        dismissResumeNotice()
        return navigator?.goTo(page.pageIndex, animated = navigationAnimationsEnabled(), offset = comic.progression) ?: false
    }

    override fun goToTotalProgression(totalProgression: Double): Boolean {
        require(totalProgression in 0.0..1.0) { "Total progression is outside 0..1" }
        dismissResumeNotice()
        return navigator?.goToProgress(totalProgression, animated = navigationAnimationsEnabled()) ?: false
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
        val currentNavigator = navigator ?: return false
        val location = page.toLocation().copy(progression = offsetForPosition(snapshot.position))
        val previous = lastPersistedLocation
        lastPersistedLocation = location
        val moved = currentNavigator.currentLocation.value == location ||
            currentNavigator.goTo(page.pageIndex, animated = navigationAnimationsEnabled(), offset = location.progression)
        if (!moved) {
            lastPersistedLocation = previous
            _resumeActionFailed.value = true
            return false
        }
        sessionScope?.launch {
            try {
                saveMutex.withLock {
                    if (currentNavigator.currentLocation.value != location) return@withLock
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
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.getLogger("MobileReader").log(Level.WARNING, "comic_remote_position_failed", error)
                _resumeActionFailed.value = true
            }
        }
        remoteTarget = null
        _resumeNotice.value = null
        return true
    }

    override fun unavailableControls(preferences: ReaderPreferences): Set<ReaderControl> =
        if (source is RemoteComicReaderSource) emptySet() else setOf(ReaderControl.ComicQuality)

    override fun canApplyPreferences(updated: ReaderPreferences): Boolean {
        if (updated == com.ermao.library.shared.modules.reader.ReaderStyleLibrary.reset(preferences.value)) return true
        val unavailable = unavailableControls(_preferences.value)
        return changedReaderControls(_preferences.value, updated).all { control ->
            com.ermao.library.shared.modules.reader.ReaderSettingsCatalog.resolveReaderControl(
                control,
                morphology,
                capabilities,
                updated,
                true,
                unavailable,
            ) == com.ermao.library.shared.modules.reader.ReaderControlAvailability.Available
        }
    }

    override suspend fun resetPreferences() = applyReaderPreferenceChange {
        changePreferences(bookPreferences?.defaultPreferences() ?: ReaderPreferences(), reset = true)
    }

    override fun updatePreferences(updated: ReaderPreferences) = changePreferences(updated, reset = false)

    private fun changePreferences(updated: ReaderPreferences, reset: Boolean) {
        val previous = _preferences.value
        if (!reset && previous == updated) return
        val currentNavigator = navigator
        val currentPublication = publication
        val replacementPublication = if (
            source is RemoteComicReaderSource && previous.comic.imageVariant != updated.comic.imageVariant
        ) {
            RemoteComicReadiumPublicationFactory(
                requireNotNull(delivery) { "Comic page server is missing" },
            ).open(source, updated.comic.imageVariant)
        } else {
            null
        }
        if (replacementPublication != null) {
            currentNavigator?.replacePublication(replacementPublication, updated)
            publication = replacementPublication
        } else {
            currentNavigator?.updatePreferences(updated)
        }
        try {
            persistPreferences(updated, reset)
            if (reset) {
                doubleTap.value = ComicDoubleTapAction.Off
                currentNavigator?.setGuided(false)
                singlePages.value = emptyList()
                currentNavigator?.setSinglePages(emptyList())
            }
            _preferences.value = updated
            if (replacementPublication != null) currentPublication?.close()
        } catch (error: RuntimeException) {
            if (replacementPublication != null && currentPublication != null) {
                currentNavigator?.replacePublication(currentPublication, previous)
                publication = currentPublication
                replacementPublication.close()
            } else {
                currentNavigator?.updatePreferences(previous)
            }
            throw error
        }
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
        ((navigator?.currentLocation?.value ?: _currentLocation.value) as? ComicReaderLocation)?.let { location ->
            val locator = locatorForPage(location.pageIndex) ?: return@let
            persist(locator, location, navigator?.currentProgress)
        }
    }

    override suspend fun close() {
        try {
            flush()
        } finally {
            release()
        }
    }

    override fun release() {
        automatic.stop()
        closePageTools()
        delivery?.present(emptyList())
        locationJob?.cancel()
        locationJob = null
        presentationJob?.cancel()
        presentationJob = null
        bookmarkCoordinator.release()
        sessionScope = null
        navigator?.release()
        navigator = null
        if (imageBook != null) imageBook.release() else publication?.close()
        publication = null
        remoteTarget = null
    }

    private fun restoreFailure(): Nothing {
        release()
        throw ReaderOpenFailure(ReaderError(ReaderErrorCode.LocationRestoreFailed))
    }

    private fun ReaderComicPage.toLocation() = ComicReaderLocation(
        resourceHref = resourceHref,
        pageIndex = pageIndex,
    )

    private suspend fun loadPositionSafely(): ReaderPositionLocalState? = try {
        progressStore.load(source.resourceId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    fun imageLocator(): Locator? = currentBookmarkPosition()?.let(::locatorFrom)

    private fun locatorForPage(pageIndex: Int): Locator? {
        if (imageBook != null) return imageBook.locator(pageIndex, this.pageIndex)
        val opened = publication ?: return null
        val link = opened.readingOrder.getOrNull(pageIndex) ?: return null
        return opened.locatorFromLink(link)
    }

    private fun locatorFrom(position: ReaderPositionReport): Locator? = runCatching {
        Locator.fromJSON(org.json.JSONObject(position.locator.canonicalJson))
    }.getOrNull()

    private fun offsetForPosition(position: ReaderPositionReport?, opening: Boolean = false): Double {
        val locator = position?.let(::locatorFrom) ?: return 0.0
        if (imageBook != null && !com.ermao.library.shared.modules.reader.ImageBookChapter.isImage(locator.mediaType.toString())) return 0.0
        return readingOffset(locator.locations.progression ?: 0.0, opening)
    }

    private fun readingOffset(offset: Double, opening: Boolean): Double {
        if (!offset.isFinite() || offset <= 0.0 || offset > 1.0) return 0.0
        if (opening && bookPreferences != null) _preferences.value = bookPreferences.startAtLine(offset)
        return if (_preferences.value.comic.flow == com.ermao.library.shared.modules.reader.ReaderReadingMode.ContinuousScroll) offset else 0.0
    }

    private fun resolvePage(position: ReaderPositionReport): ComicPageReference? {
        val locator = locatorFrom(position) ?: return null
        if (imageBook != null && !com.ermao.library.shared.modules.reader.ImageBookChapter.isImage(locator.mediaType.toString())) {
            return pageIndex.resolveChapter(locator.href.toString(), locator.locations.progression ?: 0.0)
        }
        return pageIndex.resolve(locator.href.toString(), locator.locations.position ?: 0)
    }

    private fun pageForPosition(position: ReaderPositionReport): ReaderComicPage? =
        resolvePage(position)?.let { canonicalPages[it.pageIndex] }

    private fun currentBookmarkPosition(): ReaderPositionReport? {
        val location = _currentLocation.value as? ComicReaderLocation ?: return null
        val locator = locatorForPage(location.pageIndex) ?: return null
        return positionReport(locator, location, _presentationProgress.value)
    }

    private fun currentBookmarkLabel(): String {
        val location = _currentLocation.value as? ComicReaderLocation
        return tableOfContents.firstOrNull { entry ->
            (entry.location as? ComicReaderLocation)?.pageIndex == location?.pageIndex
        }?.title ?: source.displayTitle
    }

    private fun bookmarkId(position: ReaderPositionReport): String = resolvePage(position)?.bookmarkId.orEmpty()

    private fun navigateToBookmarkPosition(position: ReaderPositionReport): Boolean {
        val page = pageForPosition(position) ?: return false
        val target = page.toLocation().copy(progression = offsetForPosition(position))
        if (target != navigator?.currentLocation?.value && !goTo(target)) return false
        val region = ComicPageRegion.fromFragments(locatorFrom(position)?.locations?.fragments.orEmpty())
        if (region != null) this.target.value = ComicPageTarget(page.pageIndex, region)
        return true
    }

    private fun positionReport(
        locator: Locator,
        location: ComicReaderLocation,
        presentationProgress: Double?,
    ): ReaderPositionReport {
        val progression = (presentationProgress ?: if (canonicalPages.size <= 1) {
            1.0
        } else {
            location.pageIndex.toDouble() / canonicalPages.lastIndex
        }).coerceIn(0.0, 1.0)
        val exact = if (_preferences.value.comic.flow == com.ermao.library.shared.modules.reader.ReaderReadingMode.ContinuousScroll) {
            locator.copy(locations = locator.locations.copy(
                position = location.pageIndex + 1,
                progression = location.progression,
                totalProgression = progression,
            ))
        } else locator
        return ReaderPositionReport(
            locator = com.ermao.library.shared.modules.reader.ReaderOpaqueLocator.parse(exact.toJSON().toString()),
            presentation = ReaderPositionPresentation(
                displayPercent = progression * 100.0,
                totalProgression = progression,
                currentHref = location.resourceHref,
                chapter = null,
                page = com.ermao.library.shared.modules.reader.ReaderPagePresentation(
                    number = location.pageIndex + 1,
                    total = canonicalPages.size,
                ),
                playback = null,
            ),
        )
    }

    private suspend fun persist(
        locator: Locator,
        location: ComicReaderLocation,
        presentationProgress: Double?,
    ) = saveMutex.withLock {
        // Physical identity and the image-relative reading line survive viewport changes.
        if (lastPersistedLocation == location) return@withLock
        val capturedAt = nowEpochMillis()
        val report = positionReport(locator, location, presentationProgress)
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
        publishProgressUpdate(
            createReaderProgressPresentationUpdate(
                namespaceKey = namespace,
                bookId = bookId,
                resourceId = source.resourceId,
                position = report,
                capturedAtEpochMillis = capturedAt,
            ),
        )
    }

    private fun resumeNotice(snapshot: ReaderProgressSnapshotV5): ReaderResumeNotice = ReaderResumeNotice(
        capturedAtEpochMillis = snapshot.capturedAtEpochMillis,
        percent = snapshot.position.presentation.displayPercent,
        chapterLabel = snapshot.position.presentation.chapter?.title,
        pageNumber = snapshot.position.presentation.page?.number,
    )

}
