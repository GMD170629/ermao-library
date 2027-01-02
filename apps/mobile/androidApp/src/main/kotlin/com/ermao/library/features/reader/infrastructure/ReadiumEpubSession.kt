package com.ermao.library.features.reader.infrastructure

import com.ermao.library.features.reader.application.ReaderDirectory
import com.ermao.library.features.reader.application.ReaderFootnote
import com.ermao.library.features.reader.application.ReaderTextNavigation
import com.ermao.library.features.reader.application.ReaderTocNode
import com.ermao.library.shared.modules.reader.ReaderJourney
import com.ermao.library.shared.modules.reader.ReaderJump
import org.readium.r2.navigator.HyperlinkNavigator
import com.ermao.library.features.reader.application.ReaderResumeNotice
import com.ermao.library.features.reader.application.ReaderBookmarkChange
import com.ermao.library.features.reader.application.ReaderStartupPositionSource
import com.ermao.library.shared.modules.reader.ImageBookChapter
import com.ermao.library.shared.modules.reader.ReaderMorphology
import com.ermao.library.shared.modules.reader.ReaderAutoRead
import com.ermao.library.shared.modules.reader.LocalReaderSource
import com.ermao.library.shared.modules.reader.ReaderError
import com.ermao.library.shared.modules.reader.ReaderCapabilities
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncPort
import com.ermao.library.shared.modules.reader.ReaderBookmarkSyncTarget
import com.ermao.library.shared.modules.reader.ReaderBookmark
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderSafetyException
import com.ermao.library.shared.modules.reader.ReaderSafetyImplementationException
import com.ermao.library.shared.modules.reader.readerSafetyDrmFailure
import com.ermao.library.shared.modules.reader.readerSafetyEpubArchiveIntegrityFailure
import com.ermao.library.shared.modules.reader.readerErrorCodeForFailure
import com.ermao.library.shared.modules.reader.ReaderLocation
import com.ermao.library.shared.modules.reader.ReaderNavigationTarget
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetChapter
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetInvalid
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetReflowable
import com.ermao.library.shared.modules.reader.ReaderNavigationCompleted
import com.ermao.library.shared.modules.reader.ReaderNavigationRejected
import com.ermao.library.shared.modules.reader.ReaderNavigationResult
import com.ermao.library.features.reader.application.ReaderReadingComfort
import com.ermao.library.shared.modules.reader.ReaderComfortPolicy
import com.ermao.library.shared.modules.reader.ReaderPreferenceLayers
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.ReaderCommandResult
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import com.ermao.library.shared.modules.reader.ReaderWritingMode
import com.ermao.library.shared.modules.reader.ReaderDocumentPresentation
import com.ermao.library.shared.modules.reader.ReaderReadingProgression
import com.ermao.library.shared.modules.reader.ReaderPageTurnDirection
import com.ermao.library.shared.modules.reader.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.ReaderProgressPresentationUpdate
import com.ermao.library.shared.modules.reader.ReaderProgressSnapshotV5
import com.ermao.library.shared.modules.reader.ReaderSourceFormat
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.reader.ReaderPositionLocalState
import com.ermao.library.shared.modules.reader.ReaderPositionSyncingStore
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import com.ermao.library.shared.modules.reader.ReflowReaderLocation
import java.io.FileNotFoundException
import java.math.BigDecimal
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import org.readium.r2.navigator.Decoration
import com.ermao.library.shared.modules.tts.TtsPlaybackState
import com.ermao.library.shared.modules.tts.TtsSession
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.input.DragEvent
import org.readium.r2.navigator.extensions.normalizeLocator
import org.readium.r2.shared.DelicateReadiumApi
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.firstWithHref
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication
import androidx.core.view.allViews
import android.view.MotionEvent
import android.webkit.WebView
import com.ermao.library.shared.modules.reader.ReaderVolumeSwipe
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.ReadError
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.publication.services.search.searchServiceFactory
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.asset.ContainerAsset
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.streamer.PublicationOpener
import com.ermao.library.mobi.infrastructure.MobiPublicationErrorKind
import com.ermao.library.mobi.infrastructure.MobiPublicationOpenException
import com.ermao.library.mobi.infrastructure.MobiReadiumPublication
import com.ermao.library.mobi.infrastructure.MobiReadiumPublicationFactory
import com.ermao.library.shared.modules.reader.ReaderFormat

internal class ReaderOpenFailure(
    val readerError: ReaderError,
    val diagnostic: ReadiumOpeningDiagnostic? = null,
    cause: Throwable? = null,
) : IllegalStateException(readerError.code.wireValue, cause)

internal sealed interface ReadiumOpeningDiagnostic {
    data class AssetRetrieval(val error: AssetRetriever.RetrieveError) : ReadiumOpeningDiagnostic

    data class PublicationOpening(val error: PublicationOpener.OpenError) : ReadiumOpeningDiagnostic
}

@OptIn(ExperimentalReadiumApi::class)
internal class ReadiumEpubSession(
    private val source: LocalReaderSource,
    private val publicationStore: AndroidReaderPublicationStore,
    private val progressStore: ReaderPositionSyncingStore,
    private val deviceIdentity: AndroidReaderDeviceIdentity,
    private val readium: AndroidReadiumRuntime,
    private val locatorMapper: ReadiumLocatorMapper,
    private val preferencesMapper: ReadiumPreferencesMapper,
    override val styleAssets: com.ermao.library.features.reader.application.ReaderStyleAssets? = null,
    private val remoteSnapshot: ReaderProgressSnapshotV5? = null,
    private val initialTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = null,
    private val onBoundary: (Boolean) -> Boolean = { false },
    private val layoutPosition: Locator? = null,
    private val startupPositionSource: ReaderStartupPositionSource = ReaderStartupPositionSource.Start,
    private val progressCoordinator: com.ermao.library.shared.modules.reader.ReaderPositionSyncCoordinator? = null,
    initialPreferences: ReaderPreferences = ReaderPreferences(),
    private val persistPreferences: (ReaderPreferences, String?) -> Unit = { _, _ -> },
    private val bookmarkStore: AndroidReaderBookmarkStore? = null,
    private val bookmarkSyncPort: ReaderBookmarkSyncPort? = null,
    private val bookmarkSyncTarget: ReaderBookmarkSyncTarget? = null,
    private val externalLinkHandler: (String) -> Unit = {},
    private val onUnhandledTap: (Float, Float) -> Unit = { _, _ -> },
    private val nowEpochMillis: () -> Long = System::currentTimeMillis,
    private val presentationNamespaceKey: String? = null,
    private val publishProgressUpdate: (ReaderProgressPresentationUpdate) -> Unit = {},
    private val playbackNamespace: ReaderSyncNamespace = ReaderSyncNamespace("local-reader", "local-user", 0),
    private val returnIntent: android.content.Intent? = null,
    private val descriptor: com.ermao.library.shared.modules.downloads.DownloadDescriptor? = null,
) : AndroidReaderNavigatorSession, ReaderTextNavigation {
    override var requestedNavigationTarget: com.ermao.library.shared.modules.reader.ReaderNavigationTarget? = initialTarget
        private set
    override val morphology = ReaderMorphology.Reflowable
    override var capabilities: ReaderCapabilities = ReaderCapabilities.epub(
        supportsVolumeKeys = true,
        supportsCustomFonts = true,
    ).copy(supportsPageWidth = true, supportsNegativeLetterSpacing = true, supportsSmartOptimization = true)
        private set
    private val _currentLocation = MutableStateFlow<ReaderLocation?>(null)
    override val currentLocation: StateFlow<ReaderLocation?> = _currentLocation.asStateFlow()
    private val _currentNavigationEntryId = MutableStateFlow<String?>(null)
    override val currentNavigationEntryId: StateFlow<String?> = _currentNavigationEntryId.asStateFlow()
    private val _presentationProgress = MutableStateFlow<Double?>(null)
    override val presentationProgress: StateFlow<Double?> = _presentationProgress.asStateFlow()

    override var comfort: ReaderReadingComfort? = null
        private set
    private var layers: ReaderPreferenceLayers? = null
    private val _preferences = MutableStateFlow(initialPreferences)
    private var automaticScroll: Boolean? = null
    private val displayedPreferences: ReaderPreferences
        get() = automaticScroll?.let { ReaderAutoRead.render(_preferences.value, morphology, it) } ?: _preferences.value
    private var readingWhilePaused = false
    override val preferences: StateFlow<ReaderPreferences> = _preferences.asStateFlow()


    private val _resumeNotice = MutableStateFlow<ReaderResumeNotice?>(null)
    override val resumeNotice: StateFlow<ReaderResumeNotice?> = _resumeNotice.asStateFlow()

    private val _resumeActionFailed = MutableStateFlow(false)
    override val resumeActionFailed: StateFlow<Boolean> = _resumeActionFailed.asStateFlow()

    private val _contentError = MutableStateFlow<ReaderError?>(null)
    override val contentError: StateFlow<ReaderError?> = _contentError.asStateFlow()

    private var writer = ReadiumPositionWriter(source, progressStore, deviceIdentity, locatorMapper,
        nowEpochMillis, presentationNamespaceKey, publishProgressUpdate)
    private fun positionReport(locator: Locator) = writer.positionReport(locator)
    private suspend fun persist(locator: Locator, report: ReaderPositionReport = positionReport(locator)) {
        // Opening or closing on the publication's default page must not replace a failed restore.
        if (restoredImage != null || !journey.writable || _footnote.value != null || _contentError.value?.code == ReaderErrorCode.LocationRestoreFailed) return
        if (heldLocator != null && heldLocator !== locator) return
        if (writer.speechLocator == null) {
            writer.persist(locator, report)
            markRead(report.presentation.chapter?.navigationKey)
        }
    }
    private val locationMutex = Mutex()
    private val viewportNavigationMutex = Mutex()
    private val contentsMutex = Mutex()
    private var publication: Publication? = null
    private val playback get() = (readium.application as com.ermao.library.ErmaoLibraryApplication).readerPlayback
    override var speech: ReadiumSpeechBook? = null
        private set
    private val firstPageReady = kotlinx.coroutines.CompletableDeferred<Boolean>()
    override suspend fun awaitFirstPage(): Boolean = firstPageReady.await()
    private var speechJob: Job? = null
    private var followJob: Job? = null
    private lateinit var sourceFile: java.io.File
    private var openedSize: Long = 0
    private var openedModified: Long = 0

    override fun stopTts() {
        val owner = speech ?: return
        val browsedPage = (heldLocator ?: lastObservedLocator)?.takeIf { browsing.value && journey.writable }
        speechJob?.cancel()
        owner.stop()
        journey.stopTrackingMovement()
        browsing.value = false
        if (writer.speechLocator != null) clearRestoreWarning()
        writer.returnToPage()
        // Only a page the reader browsed independently can replace the spoken sentence.
        bookmarkScope?.launch(Dispatchers.Main.immediate) {
            if (browsedPage != null && !isUnreadablePage(locatorMapper.toDomain(browsedPage))) persist(browsedPage)
            else writer.flush()
        }
    }

    override fun playTts() {
        if (journey.state.consulting || journey.state.pending) return
        val owner = speech ?: return
        val active = navigator ?: return
        comfort?.stop()
        if (owner.display.value.state.playbackState == TtsPlaybackState.Paused) {
            if (readingWhilePaused) browsing.value = false
            owner.resume()
            return
        }
        if (speechJob?.isActive == true || owner.display.value.state.playbackState in
            setOf(TtsPlaybackState.Playing, TtsPlaybackState.Starting)) return
        browsing.value = false
        journey.stopTrackingMovement()
        owner.prepare(active.currentLocator.value)
        speechJob = bookmarkScope?.launch {
            firstPageReady.await()
            try {
                loadTableOfContents()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LOGGER.log(Level.WARNING, "reader_tts_contents_failed", error)
            }
            val current = active.currentLocator.value
            val visible = visibleSpeechTarget(active)
            if (navigator !== active) return@launch
            owner.start(visible ?: current, _preferences.value.speech)
        }
    }

    private suspend fun visibleSpeechTarget(active: EpubNavigatorFragment): Locator? = try {
        active.firstVisibleElementLocator()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        LOGGER.log(Level.WARNING, "reader_tts_locator_failed", error)
        null
    }

    private val browsing = MutableStateFlow(false)
    override val browsingWhileListening = browsing.asStateFlow()
    // An ebook screen can contain several illustrations. Its settled locator
    // cannot replace an exact image until the user actually moves in the text.
    private var restoredImage: Locator? = null

    // A gesture is only intent. Readium can consume it without turning a page.
    private fun manualNavigation() {
        val current = navigator?.currentLocator?.value ?: return
        lookupDispatched?.cancel()
        journey.trackMovement(locatorMapper.toDomain(current))
        writer.chapters?.selectedAnchor = null
    }

    private fun clearRestoreWarning() {
        if (journey.state.recovery) return
        if (_contentError.value?.code == ReaderErrorCode.LocationRestoreFailed) _contentError.value = null
    }

    private fun confirmManualMovement(location: ReflowReaderLocation): Boolean {
        if (!journey.movedTo(location)) return false
        heldLocator = null
        restoredImage = null
        clearRestoreWarning()
        if (speech?.display?.value?.active == true) {
            browsing.value = true
        } else {
            writer.returnToPage()
        }
        return true
    }

    private fun followSpeech(scope: CoroutineScope, active: EpubNavigatorFragment, book: ReadiumSpeechBook) {
        followJob = scope.launch {
            combine(book.display, preferences, browsing) { display, prefs, detached ->
                Triple(if (display.hasSpokenPosition) display.state.locator?.canonicalJson else null,
                    preferencesMapper.speechHighlight(prefs), Triple(display.active, detached, display.state.playbackState))
            }.flowWithLifecycle(active.lifecycle, Lifecycle.State.STARTED).distinctUntilChanged()
                .collectLatest { (json, color, mode) ->
                if (navigator !== active) return@collectLatest
                val (listening, detached) = mode
                if (readingWhilePaused && book.display.value.state.playbackState != TtsPlaybackState.Paused) {
                    readingWhilePaused = false
                    if (listening) {
                        comfort?.stop()
                        browsing.value = false
                    }
                }
                val locator = json?.let { Locator.fromJSON(org.json.JSONObject(it)) }
                if (locator != null && listening && !detached && !isLocatorVisible(active, locator)) {
                    // Readium reports the new locator after a drag. Following speech in
                    // that interval would cancel the user's move and jump back.
                    if (!book.display.value.active || browsing.value || journey.trackingMovement) return@collectLatest
                    val different = active.currentLocator.value.href != locator.href
                    if (active.go(locator, animated = false) && different) {
                        active.currentLocator.first { it.href == locator.href }
                        if (!journey.trackingMovement && book.display.value.active && !browsing.value) active.go(locator, animated = false)
                    }
                }
                val mark = locator?.takeIf { listening && !detached && it.locations["cssSelector"] is String }
                    ?.let { Decoration("current-paragraph", it.copy(text = Locator.Text()),
                        Decoration.Style.Highlight(color)) }
                if (active.supportsDecorationStyle(Decoration.Style.Highlight::class)) {
                    active.applyDecorations(listOfNotNull(mark), "reader-tts")
                }
            }
        }
    }
    private var protectedEpubAsset: ContainerAsset? = null
    private var mobiPublication: MobiReadiumPublication? = null
    override var textTools: ReadiumTextTools? = null
        private set
    private var navigator: EpubNavigatorFragment? = null
    private var locationJob: Job? = null
    private var contentsJob: Job? = null
    private var bookmarkScope: CoroutineScope? = null
    private var lastObservedLocator: Locator? = null
    private var remoteTarget: ReaderProgressSnapshotV5? = null
    private val documentStyle = AndroidReaderDocumentStyle(styleAssets)
    private val styleMutex = Mutex()
    private var styleJob: Job? = null
    private var styleScript: String? = null
    private val styledPages = java.util.WeakHashMap<WebView, String>()
    // Keep the actual saved Locator through SDK layout callbacks and temporary visits.
    private var heldLocator: Locator? = null
    private var initialAnchor: ReaderPositionReport? = null

    // Readium preloads adjacent chapters in separate WebViews. The current
    // locator still describes the old page when a neighbour finishes loading.
    private fun styleLoadedPages() {
        val script = styleScript ?: return
        val root = navigator?.view ?: return
        for (page in root.allViews.filterIsInstance<WebView>()) {
            val url = page.url ?: continue
            if (page.progress != 100 || styledPages[page] == url) continue
            page.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            styledPages[page] = url
            page.evaluateJavascript(script) { result ->
                if (result != "true" && script === styleScript && styledPages[page] == url) styledPages.remove(page)
            }
        }
    }

    private fun refreshDocumentStyle() {
        if (!capabilities.supportsWritingMode) return
        val scope = bookmarkScope ?: return
        val active = navigator ?: return
        val current = displayedPreferences
        styleJob?.cancel()
        styleJob = scope.launch {
            try {
                val script = styleMutex.withLock { documentStyle.script(current, preferencesMapper.systemDark) }
                if (navigator === active && styleScript != script) {
                    styleScript = script
                    styledPages.clear()
                    styleLoadedPages()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                LOGGER.log(Level.WARNING, "reader_document_style_failed", failure)
            }
        }
    }

    private var currentPageUnreadable = false
    private var openingSafetyFailureSink: ReaderSafetyFailureSink? = null
    private var prepared = false
    override val tableOfContents: List<ReaderTocEntry>
        get() = writer.chapters?.entries.orEmpty()

    private val bookmarkCoordinator = AndroidReaderBookmarkCoordinator(
        bookmarkStore = bookmarkStore,
        bookmarkSyncPort = bookmarkSyncPort,
        bookmarkSyncTarget = bookmarkSyncTarget,
        currentPosition = {
            if (currentPageUnreadable) {
                null
            } else {
                (textTools?.bookmarkLocator ?: heldLocator ?: lastObservedLocator)?.let(::positionReport)
            }
        },
        bookmarkLabel = {
            val location = _currentLocation.value as? ReflowReaderLocation
            writer.chapters?.byId?.get(_currentNavigationEntryId.value)?.title ?: tableOfContents.firstOrNull { entry ->
                (entry.location as? ReflowReaderLocation)?.resourceKey == location?.resourceKey
            }?.title ?: source.displayTitle
        },
        bookmarkId = { position ->
            val location = (heldLocator?.let(locatorMapper::toDomain) ?: _currentLocation.value) as? ReflowReaderLocation
            val resourceKey = location?.resourceKey ?: position.presentation.currentHref
            resourceKey?.let {
                bookmarkId(
                    it,
                    location?.totalProgression ?: location?.progression
                        ?: position.presentation.totalProgression,
                )
            }.orEmpty()
        },
        navigateToPosition = ::navigateToBookmarkPosition,
        supported = { positionForBookmark(it.position) != null },
        nowEpochMillis = nowEpochMillis,
    )

    override val bookmarks: StateFlow<List<ReaderBookmark>> = bookmarkCoordinator.bookmarks
    override val bookmarkSyncPending: StateFlow<Boolean> = bookmarkCoordinator.bookmarkSyncPending

    private suspend fun openLocalPublication(): Publication {
        val file = try {
            publicationStore.resolve(source)
        } catch (error: IllegalArgumentException) {
            throw ReaderOpenFailure(ReaderError(ReaderErrorCode.ResourceMissing), cause = error)
        } catch (error: FileNotFoundException) {
            throw ReaderOpenFailure(ReaderError(ReaderErrorCode.ResourceMissing), cause = error)
        }
        sourceFile = file
        openedSize = file.length()
        openedModified = file.lastModified()
        return if (source.sourceFormat == ReaderSourceFormat.Fb2) {
            try {
                Fb2ReadiumPublicationFactory().open(file, source.displayTitle)
            } catch (error: ReaderSafetyException) {
                throw readerOpenFailure(error)
            } catch (error: IllegalArgumentException) {
                throw ReaderOpenFailure(ReaderError(ReaderErrorCode.ParseFailed), cause = error)
            }
        } else if (source.format == ReaderFormat.Mobi) {
            val opened = try {
                MobiReadiumPublicationFactory(::ReadiumTextSearch).open(file, EpubContentSecurityPolicy::applyMobi)
            } catch (error: ReaderSafetyException) {
                throw readerOpenFailure(error)
            } catch (error: MobiPublicationOpenException) {
                throw ReaderOpenFailure(ReaderError(error.kind.toReaderErrorCode()), cause = error)
            }
            mobiPublication = opened
            opened.publication
        } else if (source.format == ReaderFormat.Text) {
            try {
                TxtReadiumPublicationFactory().open(file, source.displayTitle)
            } catch (error: ReaderSafetyException) {
                throw readerOpenFailure(error)
            } catch (error: com.ermao.library.shared.modules.reader.TxtPublicationEmptyException) {
                throw ReaderOpenFailure(ReaderError(ReaderErrorCode.TxtEmpty), cause = error)
            } catch (error: IllegalArgumentException) {
                val code = if (error.cause is java.nio.charset.CharacterCodingException) {
                    ReaderErrorCode.TxtEncodingUnsupported
                } else ReaderErrorCode.ParseFailed
                throw ReaderOpenFailure(ReaderError(code), cause = error)
            }
        } else {
            val archiveSafety = try {
                AndroidEpubArchiveSafetyPreflight.verify(file)
            } catch (error: ReaderSafetyException) {
                throw readerOpenFailure(error)
            } catch (error: ReaderSafetyImplementationException) {
                throw readerOpenFailure(error)
            }
            val asset = readium.assetRetriever.retrieve(file).getOrElse { error ->
                throw ReaderOpenFailure(
                    ReaderError(ReaderErrorCode.CorruptFile),
                    diagnostic = ReadiumOpeningDiagnostic.AssetRetrieval(error),
                )
            }
            val safetyFailureSink = ReaderSafetyFailureSink()
            openingSafetyFailureSink = safetyFailureSink
            val resourceRoles = EpubContentSecurityPolicy.ArchiveResourceRoleResolver()
            val protectedAsset = try {
                EpubContentSecurityPolicy.protectAsset(
                    asset = asset,
                    onFailure = { error, role -> safetyFailureSink.record(error, role) },
                    archiveSafety = archiveSafety,
                    resourceRoles = resourceRoles,
                )
            } catch (error: ReaderSafetyException) {
                throw readerOpenFailure(error)
            } catch (error: ReaderSafetyImplementationException) {
                throw readerOpenFailure(error)
            }
            protectedEpubAsset = protectedAsset as? ContainerAsset
            safetyFailureSink.throwIfPresent()
            val openedPublication = readium.publicationOpener.open(
                asset = protectedAsset,
                allowUserInteraction = false,
                onCreatePublication = {
                    servicesBuilder.searchServiceFactory = ::ReadiumTextSearch
                    val parsedManifest = this.manifest
                    resourceRoles.markReadingOrder(
                        parsedManifest.readingOrder.mapNotNull { link -> link.url().path },
                    )
                },
            ).getOrElse { error ->
                safetyFailureSink.throwIfPresent()
                // A protected resource that was actually touched before the SDK
                // failed to build a Publication is required by that opening path,
                // even when it was not yet present in the manifest reading order.
                // Optional NCX/nav/cover/font failures leave the SDK open and never
                // reach this boundary.
                if (archiveSafety.quarantinedResources.keys.any { path ->
                        resourceRoles.wasObserved(path) &&
                            resourceRoles.roleFor(path) !=
                            com.ermao.library.shared.modules.reader.domain.ReaderSafetyResourceRole.OPTIONAL_RESOURCE
                    }) {
                    throw readerOpenFailure(
                        ReaderSafetyException(readerSafetyEpubArchiveIntegrityFailure())
                    )
                }
                throw ReaderOpenFailure(
                    ReaderError(ReaderErrorCode.ParseFailed),
                    diagnostic = ReadiumOpeningDiagnostic.PublicationOpening(error),
                )
            }
            safetyFailureSink.throwIfPresent()
            openedPublication
        }
    }

    private fun readerOpenFailure(error: ReaderSafetyException): ReaderOpenFailure = ReaderOpenFailure(
        ReaderError(
            readerErrorCodeForFailure(error.failure.errorCode, recoverable = false),
            safeContext = mapOf(
                "ruleId" to error.failure.ruleId,
                "errorCode" to error.failure.errorCode,
            ),
            cause = error,
        ),
        cause = error,
    )

    private fun readerOpenFailure(error: ReaderSafetyImplementationException): ReaderOpenFailure = ReaderOpenFailure(
        ReaderError(
            readerErrorCodeForFailure(error.failure.errorCode, recoverable = false),
            safeContext = mapOf(
                "ruleId" to error.failure.ruleId,
                "errorCode" to error.failure.errorCode,
            ),
            cause = error,
        ),
        cause = error,
    )

    override suspend fun prepare(classLoader: ClassLoader): EpubNavigatorFragment {
        check(!prepared) { "Reader session is already prepared" }
        prepared = true
        val retained = playback.current.value?.takeIf {
            it.session.namespace == playbackNamespace && it.session.resourceId == source.resourceId &&
                it.session.bookId == (source.bookId ?: "local-${source.resourceId}") &&
                it.file == publicationStore.resolve(source) && it.validFile()
        }
        if (retained != null) {
            retained.retain()
            speech = retained
            sourceFile = retained.file
            openedSize = sourceFile.length()
            openedModified = sourceFile.lastModified()
            writer = retained.writer
            browsing.value = initialTarget != null
        }
        val openedPublication = retained?.publication ?: openLocalPublication()
        openingSafetyFailureSink?.throwIfPresent()
        if (openedPublication.isRestricted) {
            openedPublication.close()
            throw readerOpenFailure(ReaderSafetyException(readerSafetyDrmFailure()))
        }
        if (!openedPublication.conformsTo(Publication.Profile.EPUB)) {
            openedPublication.close()
            throw ReaderOpenFailure(ReaderError(ReaderErrorCode.UnsupportedFormat))
        }
        publication = openedPublication
        val supportsTextLayout = openedPublication.metadata.layout != org.readium.r2.shared.publication.Layout.FIXED
        if (supportsTextLayout) prepareComfort()
        if (supportsTextLayout && retained == null && returnIntent != null) {
            val mobi = mobiPublication
            val sink = openingSafetyFailureSink
            speech = ReadiumSpeechBook(
                playback, TtsSession(java.util.UUID.randomUUID().toString(), playbackNamespace,
                    source.bookId ?: "local-${source.resourceId}", source.resourceId),
                presentationNamespaceKey != null, source.displayTitle, sourceFile, openedPublication,
                writer, progressCoordinator, returnIntent, sink,
            ) {
                openedPublication.close()
                mobi?.close()
                sink?.clear()
            }
        }
        capabilities = capabilities.copy(
            supportsReadingProgression = supportsTextLayout,
            supportsWritingMode = supportsTextLayout,
            supportsSmartOptimization = supportsTextLayout,
            supportsNegativeLetterSpacing = supportsTextLayout,
        )
        progressCoordinator?.beginSession(remoteSnapshot)
        if (retained == null) writer.publicationPositionIndex = ReadiumPublicationPositionIndex.from(
            openedPublication.positions(),
            openedPublication.readingOrder.flatMap { link ->
                listOf(
                    link.href.toString().substringBefore('#'),
                    openedPublication.url(link).toString().substringBefore('#'),
                )
            }.distinct(),
        )
        if (supportsTextLayout) {
            val marks = com.ermao.library.shared.modules.reader.ReaderNotebook(
                bookmarkStore?.notes ?: AndroidReaderNoteStorage(readium.application, playbackNamespace),
                bookmarkSyncPort?.notes, source.resourceId, source.bookId.orEmpty(),
                descriptor?.bookTitle ?: source.displayTitle,
            )
            val assetEdition = descriptor?.let { record ->
                record.source.sourceModifiedAtMillis?.let { modified ->
                    com.ermao.library.shared.modules.reader.ReaderMarks.edition(
                        record.identity.assetId, record.source.totalBytes, modified,
                    )
                }
            }
            textTools = ReadiumTextTools(
                readium.application, openedPublication, marks, bookmarkSyncPort?.notes != null,
                assetEdition ?: edition, descriptor?.bookAuthor ?: openedPublication.metadata.authors
                    .joinToString { it.name }.ifBlank { null },
                currentChapter = { writer.chapters?.byId?.get(_currentNavigationEntryId.value) },
                chapters = { loadTableOfContents(); writer.chapters?.byId?.values.orEmpty() },
                indexOfHref = { epubReadingOrderIndex(openedPublication, it) },
                jump = { moveToLocator(it, ReaderJump.Consult) },
            )
            directories = withContext(Dispatchers.Default) { readiumDirectories(openedPublication) }
            _visited.value = bookmarkStore?.visited(edition).orEmpty()
        }
        bookmarkCoordinator.load()

        val explicitLocator = initialTarget?.let { target ->
            if (target is com.ermao.library.shared.modules.reader.ReaderNavigationTargetVolumeEdge) {
                val link = if (target.atEnd) openedPublication.readingOrder.last() else openedPublication.readingOrder.first()
                val edge = openedPublication.locatorFromLink(link)
                    ?: throw ReaderOpenFailure(ReaderError(ReaderErrorCode.LocationRestoreFailed))
                requestedNavigationTarget = ReaderNavigationTargetReflowable(edge.href.toString())
                return@let edge.copy(locations = Locator.Locations(progression = if (target.atEnd) 1.0 else 0.0))
            }
            val resolvedTarget = when (target) {
                is ReaderNavigationTargetChapter -> resolveChapterTarget(target)
                else -> target
            }
            locatorMapper.navigationLocator(resolvedTarget, openedPublication)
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
        val initialLocator = when {
            layoutPosition != null -> layoutPosition.ebookLocator()?.also { rememberImage(layoutPosition) }
            explicitLocator != null -> explicitLocator
            writer.speechLocator != null -> writer.speechLocator
            localPosition != null -> restoreLocator(openedPublication, localPosition.position)
            startupPositionSource == ReaderStartupPositionSource.ServerSnapshot && remoteSnapshot != null ->
                restoreLocator(openedPublication, remoteSnapshot.position)
            else -> null
        }
        if (localPosition != null && initialLocator != null) {
            val restoredLocalLocator = initialLocator
            _currentLocation.value = locatorMapper.toDomain(restoredLocalLocator)
            _presentationProgress.value = localPosition.position.presentation.totalProgression
            writer.restored(localPosition.position)
        }
        if (explicitLocator != null) journey.trackMovement(from = null)

        val localFonts = if (supportsTextLayout) documentStyle.declarations(_preferences.value) else emptyMap()
        if (supportsTextLayout) styleScript = documentStyle.script(_preferences.value, preferencesMapper.systemDark)
        val fragmentFactory = EpubNavigatorFactory(openedPublication).createFragmentFactory(
            initialLocator = initialLocator,
            initialPreferences = preferencesMapper.toReadium(
                _preferences.value,
                supportsTextLayout = capabilities.supportsWritingMode,
            ),
            configuration = readerNavigatorConfiguration(localFonts).apply {
                textTools?.let {
                    selectionActionModeCallback = it
                    decorationTemplates[ReaderLine::class] = readerLineTemplate
                }
            },
            paginationListener = object : EpubNavigatorFragment.PaginationListener {
                override fun onPageLoaded() { styleLoadedPages() }
                override fun onPageChanged(pageIndex: Int, totalPages: Int, locator: Locator) {
                    pageCount = totalPages
                    if (supportsTextLayout && totalPages > 0) {
                        val rtl = _preferences.value.epub.readingProgression == ReaderReadingProgression.RightToLeft
                        val index = epubReadingOrderIndex(openedPublication, locator.href.toString())
                        firstInVolume = index == 0 && (if (rtl) pageIndex == totalPages - 1 else pageIndex == 0)
                        lastInVolume = index == openedPublication.readingOrder.lastIndex &&
                            (if (rtl) pageIndex == 0 else pageIndex == totalPages - 1)
                    }
                    firstPageReady.complete(true)
                    styleLoadedPages()
                }
            },
            listener = object : EpubNavigatorFragment.Listener {
                override fun onResourceLoadFailed(href: Url, error: ReadError) {
                    if (initialLocator == null || href.toString().substringBefore('#') == initialLocator.href.toString().substringBefore('#')) {
                        firstPageReady.complete(false)
                    }
                    LOGGER.log(
                        Level.SEVERE,
                        "reader_error platform=android format=epub entry=reader stage=resource_load " +
                            "code=READIUM_RESOURCE_LOAD_FAILED",
                    )
                }

                override fun shouldFollowInternalLink(link: Link, context: HyperlinkNavigator.LinkContext?): Boolean {
                    if (!supportsTextLayout) {
                        manualNavigation()
                        return true
                    }
                    comfort?.pause()
                    if (context is HyperlinkNavigator.FootnoteContext) {
                        closeFootnote()
                        footnoteJob = bookmarkScope?.launch {
                            _footnote.value = try {
                                withContext(Dispatchers.IO) { readiumFootnoteWithLinks(openedPublication, link, context.noteContent) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                LOGGER.log(Level.WARNING, "reader_footnote_links_failed", failure)
                                readiumFootnote(link, context.noteContent)
                            }
                        }
                        return false
                    }
                    val from = navigator?.currentLocator?.value ?: return true
                    if (journey.begin(ReaderJump.Direct, from.toJSON().toString())) {
                        manualNavigation()
                        journey.finish(true)
                        _visit.value = journey.state
                    }
                    return true
                }

                override fun onExternalLinkActivated(url: org.readium.r2.shared.util.AbsoluteUrl) {
                    comfort?.pause()
                    externalLinkHandler(url.toString())
                }
            },
        )
        val created = fragmentFactory.instantiate(classLoader, EpubNavigatorFragment::class.java.name)
            as EpubNavigatorFragment
        navigator = created
        created.addInputListener(object : org.readium.r2.navigator.input.InputListener {
            override fun onTap(event: org.readium.r2.navigator.input.TapEvent): Boolean {
                val x = event.point.x / (created.view?.width ?: 1).coerceAtLeast(1)
                val y = event.point.y / (created.view?.height ?: 1).coerceAtLeast(1)
                val controls = comfort
                if (controls?.consumePauseTap() == true) return true
                val scope = bookmarkScope
                if (controls == null || scope == null) onUnhandledTap(x, y)
                else scope.launch(Dispatchers.Main.immediate) {
                    val script = ReaderDocumentPresentation.illustration(x.toDouble(), y.toDouble())
                    val image = try {
                        created.evaluateJavascript(script)?.trim('"')?.replace("\\/", "/")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { null }
                    if (created !== navigator) return@launch
                    if (image?.startsWith("data:image/png;base64,") == true) {
                        controls.pause()
                        controls.image(image.substringAfter(','))
                    } else onUnhandledTap(x, y)
                }
                return true
            }
            override fun onDrag(event: DragEvent): Boolean {
                // Readium can emit End for a plain tap, without a preceding Start.
                if (event.type != DragEvent.Type.Start) return false
                comfort?.pause()
                manualNavigation()
                return false
            }
        })
        return created
    }


    private fun prepareComfort() {
        val values = ReaderPreferenceLayers(
            _preferences.value, null,
            source.bookId?.takeIf(String::isNotBlank) ?: source.resourceId,
            ReaderComfortPolicy.screen(readium.application.resources.configuration.screenWidthDp.toDouble()),
        )
        layers = values
        _preferences.value = values.effective
        comfort = ReaderReadingComfort(
            values, transfer = null,
            devices = bookmarkSyncPort?.preferences?.let { port ->
                com.ermao.library.shared.modules.reader.ReaderDeviceSync(
                    port, styleAssets as? com.ermao.library.shared.modules.reader.ReaderPreferenceFiles,
                    deviceIdentity.stableDeviceId(), deviceIdentity.settingsName(),
                )
            },
            persist = { defaults, _ -> persistPreferences(defaults, null) },
            present = ::presentPreferences,
            layout = ::showAutomaticLayout,
            scroll = { command, speed ->
                val epub = _preferences.value.epub
                if (command == "start") manualNavigation()
                val script = ReaderDocumentPresentation.autoScroll(command, speed,
                    epub.writingMode == ReaderWritingMode.Vertical, epub.readingProgression == ReaderReadingProgression.RightToLeft)
                navigator?.evaluateJavascript(script)?.trim('"').orEmpty()
            },
            move = { continuous ->
                if (!continuous) goNext()
                else viewportNavigationMutex.withLock {
                    val active = navigator ?: return@withLock false
                    val epub = _preferences.value.epub
                    goToAdjacentScrollResource(active, ReaderPageTurnDirection.Next, epub.writingMode, epub.readingProgression)
                }
            },
        )
    }

    override fun bind(scope: CoroutineScope) {
        checkNotNull(navigator) { "Reader navigator is not prepared" }
        check(locationJob == null) { "Reader navigator is already bound" }
        bookmarkScope = scope
        comfort?.bind(scope)
        bookmarkCoordinator.bind(scope)
        textTools?.bind(scope, checkNotNull(navigator))
        // Prepare the protected navigation only after first paint. An early
        // panel open or a speech request joins the same session load.
        if (protectedEpubAsset != null && writer.chapters == null) {
            contentsJob = scope.launch {
                firstPageReady.await()
                try {
                    loadTableOfContents()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    LOGGER.log(Level.WARNING, "reader_contents_preload_failed", error)
                }
            }
        }
        speech?.let { followSpeech(scope, checkNotNull(navigator), it) }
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
            val active = checkNotNull(navigator)
            initialAnchor?.let { saved ->
                val expected = heldLocator
                if (expected != null && firstPageReady.await() && navigator === active && heldLocator === expected) {
                    val script = locatorProbe(expected)
                    if (script != null && !anchorExists(active, script) && heldLocator === expected) {
                        failedRestore(saved, expected)
                    }
                }
                initialAnchor = null
            }
            active.currentLocator.collect { locator -> observeLocation(locator) }
        }
    }

    private suspend fun observeLocation(locator: Locator) = locationMutex.withLock {
        updateChapterAnchor(locator)
        if (navigator?.currentLocator?.value != locator) return@withLock
        lastObservedLocator = locator
        val mapped = locatorMapper.toDomain(locator)
        val moved = confirmManualMovement(mapped)
        val eventReport = positionReport(locator)
        _currentNavigationEntryId.value = eventReport.presentation.chapter?.navigationKey
        _currentLocation.value = mapped
        if (heldLocator == null || _presentationProgress.value == null) {
            _presentationProgress.value = eventReport.presentation.totalProgression
        }
        if (moved && _resumeNotice.value != null) hideResumeNotice()
        if (heldLocator != null || writer.speechLocator != null || (!readingWhilePaused && speech?.display?.value?.active == true)) return@withLock
        currentPageUnreadable = isUnreadablePage(mapped)
        if (!moved || currentPageUnreadable) return@withLock
        persist(locator, eventReport)
    }

    override fun goPrevious(): Boolean = turnPage(ReaderPageTurnDirection.Previous)

    override fun goNext(): Boolean = turnPage(ReaderPageTurnDirection.Next)

    private fun turnPage(direction: ReaderPageTurnDirection): Boolean {
        val active = navigator ?: return false
        dismissResumeNotice()
        if (isContinuousScroll(displayedPreferences)) return advanceContinuousScroll(direction)
        val forward = direction == ReaderPageTurnDirection.Next
        if (!journey.state.consulting && (if (forward) lastInVolume else firstInVolume)) return onBoundary(forward)
        manualNavigation()
        val accepted = if (forward) active.goForward(animated = navigationAnimationsEnabled())
            else active.goBackward(animated = navigationAnimationsEnabled())
        if (!accepted) journey.stopTrackingMovement()
        return accepted
    }

    private fun isContinuousScroll(preferences: ReaderPreferences): Boolean =
        preferences.epub.flow == ReaderReadingMode.ContinuousScroll ||
            (capabilities.supportsWritingMode && preferences.epub.writingMode == ReaderWritingMode.Vertical)

    private fun advanceContinuousScroll(direction: ReaderPageTurnDirection): Boolean {
        val activeNavigator = navigator ?: return false
        val activeScope = bookmarkScope ?: return false
        val animated = navigationAnimationsEnabled()
        val epub = _preferences.value.epub
        val writingMode = if (capabilities.supportsWritingMode) epub.writingMode else ReaderWritingMode.Horizontal
        val readingProgression = if (capabilities.supportsReadingProgression) {
            epub.readingProgression
        } else {
            ReaderReadingProgression.LeftToRight
        }
        activeScope.launch(Dispatchers.Main.immediate) {
            viewportNavigationMutex.withLock {
                manualNavigation()
                val result = runCatching {
                    activeNavigator.evaluateJavascript(
                        continuousScrollViewportScript(
                            direction = direction,
                            animated = animated,
                            writingMode = writingMode,
                            readingProgression = readingProgression,
                        ),
                    ).orEmpty().trim().trim('"')
                }.getOrDefault("unavailable")
                if (result == "moved" && animated) {
                    awaitContinuousScrollSettle(
                        activeNavigator,
                        writingMode,
                        readingProgression,
                    )
                }
                val accepted = when (result) {
                    "moved" -> true
                    "boundary" -> goToAdjacentScrollResource(activeNavigator, direction, writingMode, readingProgression)
                    else -> false
                }
                if (!accepted) journey.stopTrackingMovement()
            }
        }
        return true
    }

    private suspend fun awaitContinuousScrollSettle(
        activeNavigator: EpubNavigatorFragment,
        writingMode: ReaderWritingMode,
        readingProgression: ReaderReadingProgression,
    ) {
        var previous: Double? = null
        var stableSamples = 0
        repeat(SCROLL_SETTLE_SAMPLE_LIMIT) { sampleIndex ->
            delay(SCROLL_SETTLE_SAMPLE_MILLIS)
            val current = runCatching {
                activeNavigator.evaluateJavascript(
                    continuousScrollOffsetScript(writingMode, readingProgression),
                ).orEmpty().trim().trim('"').toDoubleOrNull()
            }.getOrNull() ?: return
            stableSamples = if (previous != null && abs(current - previous) <=
                ReaderNavigationPolicy.SCROLL_BOUNDARY_EPSILON_CSS_PIXELS
            ) stableSamples + 1 else 0
            if (sampleIndex >= SCROLL_SETTLE_MINIMUM_SAMPLE_INDEX &&
                stableSamples >= SCROLL_SETTLE_REQUIRED_SAMPLES
            ) return
            previous = current
        }
    }

    private suspend fun goToAdjacentScrollResource(
        activeNavigator: EpubNavigatorFragment,
        direction: ReaderPageTurnDirection,
        writingMode: ReaderWritingMode,
        readingProgression: ReaderReadingProgression,
    ): Boolean {
        val openedPublication = publication ?: return false
        val resourceKey = activeNavigator.currentLocator.value.href.toString().substringBefore('#')
        val currentIndex = openedPublication.readingOrder.indexOfFirst { link ->
            link.href.toString().substringBefore('#') == resourceKey ||
                openedPublication.url(link).toString().substringBefore('#') == resourceKey
        }
        if (currentIndex < 0) return false
        val offset = if (direction == ReaderPageTurnDirection.Next) 1 else -1
        val targetLink = openedPublication.readingOrder.getOrNull(currentIndex + offset)
            ?: return !journey.state.consulting && onBoundary(direction == ReaderPageTurnDirection.Next)
        val baseLocator = openedPublication.locatorFromLink(targetLink) ?: return false
        val target = baseLocator.copy(
            locations = Locator.Locations(
                progression = ReaderNavigationPolicy.adjacentResourceProgression(direction),
            ),
        )
        requestedNavigationTarget = ReaderNavigationTargetReflowable(target.href.toString())
        // A native cross-resource animation may complete after the next queued
        // command and overwrite its locator. Viewport turns remain animated;
        // resource commits are intentionally atomic.
        val accepted = activeNavigator.go(target, animated = false)
        if (!accepted) return false
        val targetKey = target.href.toString().substringBefore('#')
        val loaded = withTimeoutOrNull(3_000) {
            activeNavigator.currentLocator.first {
                it.href.toString().substringBefore('#') == targetKey
            }
        } != null
        // Readium already applies the locator's vertical scroll position. Only
        // vertical writing needs a horizontal adjustment. Reapplying the edge
        // after the chapter appears would undo the reader's first swipe.
        if (!loaded || writingMode != ReaderWritingMode.Vertical) return loaded
        activeNavigator.evaluateJavascript(continuousScrollResourceEdgeScript(direction, readingProgression))
        return true
    }

    override fun goTo(location: ReaderLocation): Boolean {
        val openedPublication = publication ?: return false
        val target = locatorMapper.resourceLocator(location, openedPublication)
            ?: return false
        requestedNavigationTarget = com.ermao.library.shared.modules.reader.ReaderNavigationTargetReflowable(target.href.toString())
        return moveToLocator(target, ReaderJump.Direct)
    }


    private data class VolumeDrag(val x: Float, val y: Float, val previous: Boolean, val next: Boolean)
    private var volumeDrag: VolumeDrag? = null

    fun atVolumeEdge(forward: Boolean): Boolean {
        if (journey.state.consulting || !capabilities.supportsReadingProgression || !firstPageReady.isCompleted) return false
        if (!isContinuousScroll(displayedPreferences)) return if (forward) lastInVolume else firstInVolume
        val active = navigator ?: return false
        val opened = publication ?: return false
        val index = epubReadingOrderIndex(opened, active.currentLocator.value.href.toString()) ?: return false
        if (index != (if (forward) opened.readingOrder.lastIndex else 0)) return false
        val visible = active.view?.allViews?.filterIsInstance<WebView>()?.singleOrNull {
            it.isShown && it.getGlobalVisibleRect(android.graphics.Rect())
        } ?: return false
        val direction = if (forward) 1 else -1
        val epub = _preferences.value.epub
        return if (epub.writingMode == ReaderWritingMode.Vertical) {
            !visible.canScrollHorizontally(if (epub.readingProgression == ReaderReadingProgression.RightToLeft) -direction else direction)
        } else !visible.canScrollVertically(direction)
    }

    // Observe the SDK gesture without taking ownership of scrolling, selection or pinch-zoom.
    fun observeVolumeSwipe(event: MotionEvent, enabled: Boolean, density: Float) {
        if (!enabled || event.pointerCount != 1 || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            volumeDrag = null
            return
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> volumeDrag = VolumeDrag(event.x, event.y, atVolumeEdge(false), atVolumeEdge(true))
            MotionEvent.ACTION_UP -> {
                val drag = volumeDrag ?: return
                volumeDrag = null
                val epub = _preferences.value.epub
                val vertical = isContinuousScroll(displayedPreferences) && epub.writingMode != ReaderWritingMode.Vertical
                val dx = ((event.x - drag.x) / density).toDouble()
                val dy = ((event.y - drag.y) / density).toDouble()
                val direction = ReaderVolumeSwipe.direction(
                    if (vertical) dy else dx, if (vertical) dx else dy, (event.eventTime - event.downTime).toDouble(),
                    !vertical && epub.readingProgression == ReaderReadingProgression.RightToLeft,
                ) ?: return
                val forward = direction == ReaderPageTurnDirection.Next
                if ((if (forward) drag.next else drag.previous) && atVolumeEdge(forward)) onBoundary(forward)
            }
        }
    }

    private var firstInVolume = false
    private var lastInVolume = false
    private var pageCount = 0
    private val journey = ReaderJourney()
    private val _visit = MutableStateFlow(journey.state)
    override val visit = _visit.asStateFlow()
    override val quickReturns = MutableSharedFlow<suspend () -> Boolean>(extraBufferCapacity = 1)
    private val _footnote = MutableStateFlow<ReaderFootnote?>(null)
    override val footnote = _footnote.asStateFlow()
    private val _visited = MutableStateFlow<Set<String>>(emptySet())
    override val visited = _visited.asStateFlow()
    private val edition get() = listOf(source.assetId, openedSize, openedModified).joinToString(":")
    override val textNavigation: ReaderTextNavigation? get() = if (capabilities.supportsWritingMode) this else null
    override var directories: Map<ReaderDirectory, List<ReaderTocNode>> = emptyMap()
        private set

    private fun markRead(id: String?) {
        if (id == null || id in _visited.value || !journey.writable || heldLocator != null) return
        _visited.value = _visited.value + id
        bookmarkStore?.saveVisited(edition, _visited.value)
    }

    private fun beginJump(kind: ReaderJump): Boolean {
        val active = navigator ?: return false
        if (!journey.begin(kind, (heldLocator ?: active.currentLocator.value).toJSON().toString())) return false
        _visit.value = journey.state
        if (kind != ReaderJump.Direct && speech?.display?.value?.active == true) stopTts()
        if (kind != ReaderJump.Remote) dismissResumeNotice()
        return true
    }

    private fun completeJump(moved: Boolean): Locator? {
        val origin = journey.finish(moved)
        _visit.value = journey.state
        if (origin != null) quickReturns.tryEmit {
            !journey.state.consulting && returnToLocator(origin, ReaderJump.Direct)
        }
        // A verified jump may have delivered its only locator while the jump was pending.
        return if (moved && journey.trackingMovement) navigator?.currentLocator?.value else null
    }

    private suspend fun jumpToEntry(entry: ReaderTocEntry, kind: ReaderJump): ReaderNavigationResult {
        if (!beginJump(kind)) return ReaderNavigationRejected("READER_NAVIGATION_REJECTED")
        var moved = false
        try {
            val result = navigateToEntry(entry)
            moved = result is ReaderNavigationCompleted
            if (moved && entry.id in writer.chapters?.byId.orEmpty()) {
                val target = (entry.target as? ReaderNavigationTargetReflowable)?.href
                if (target?.contains('#') == true) {
                    writer.chapters?.selectedAnchor = entry.id
                    _currentNavigationEntryId.value = entry.id
                }
            }
            return result
        } finally {
            completeJump(moved)?.let { observeLocation(it) }
        }
    }

    override suspend fun navigateTo(entry: ReaderTocEntry): ReaderNavigationResult {
        val chapters = writer.chapters
        val kind = when {
            chapters != null && entry.id in chapters.byId ->
                chapters.navigation.chapterJump(_currentNavigationEntryId.value, entry.id)
            directories[ReaderDirectory.Pages]?.any { it.entry.id == entry.id } == true -> ReaderJump.Seek
            else -> ReaderJump.Direct
        }
        return jumpToEntry(entry, kind)
    }

    override suspend fun consult(entry: ReaderTocEntry): ReaderNavigationResult = jumpToEntry(entry, ReaderJump.Consult)

    private var lookupDispatched: Job? = null

    // Readium's initial page placement can override an anchor, especially on a backward jump.
    // Its first locator for the new resource signals that we can apply the target in that document.
    private suspend fun EpubNavigatorFragment.reapplyAfterResourceChange(target: Locator): Boolean {
        currentLocator.first { it.href == target.href }
        return navigator === this && go(target, animated = false)
    }

    private fun moveToLocator(locator: Locator, kind: ReaderJump): Boolean {
        val book = publication ?: return false
        val active = navigator ?: return false
        if (epubReadingOrderIndex(book, locator.href.toString()) == null || !beginJump(kind)) return false
        manualNavigation()
        requestedNavigationTarget = ReaderNavigationTargetReflowable(locator.href.toString())
        var moved = false
        try {
            val changesResource = active.currentLocator.value.href != locator.href
            moved = active.go(locator, animated = navigationAnimationsEnabled())
            if (moved && kind == ReaderJump.Remote) heldLocator = locator
            if (moved && kind == ReaderJump.Consult && locator.text.highlight != null) {
                // Readium schedules text scrolling in the WebView. Wait for that queue before a
                // native page restore, which can otherwise land before the previous text scroll.
                lookupDispatched = bookmarkScope?.launch {
                    withTimeoutOrNull(com.ermao.library.features.reader.application.NAVIGATION_VERIFICATION_TIMEOUT_MILLIS) {
                        if (changesResource && !active.reapplyAfterResourceChange(locator)) return@withTimeoutOrNull
                        active.evaluateJavascript("document.scrollingElement.scrollLeft")
                        kotlinx.coroutines.android.awaitFrame()
                    }
                }
            }
            return moved
        } finally {
            completeJump(moved)?.let { current ->
                bookmarkScope?.launch(Dispatchers.Main.immediate) { observeLocation(current) }
            }
        }
    }

    override suspend fun travel(kind: ReaderJump): Boolean {
        if (kind == ReaderJump.Consult) {
            if (!beginJump(kind)) return false
            completeJump(true)
            return true
        }
        return returnToLocator(journey.destination(kind) ?: return false, kind)
    }

    private suspend fun returnToLocator(raw: String, kind: ReaderJump): Boolean {
        lookupDispatched?.join()
        val locator = Locator.fromJSON(org.json.JSONObject(raw)) ?: return false
        val active = navigator ?: return false
        val book = publication ?: return false
        // Rapid jumps can end on their own origin. Replaying a rounded
        // progression in that case can push the viewport onto the next page.
        if (kind == ReaderJump.Direct && isLocatorVisible(active, locator)) return true
        if (!beginJump(kind)) return false
        var moved = false
        try {
            if (epubReadingOrderIndex(book, locator.href.toString()) == null) return false
            requestedNavigationTarget = ReaderNavigationTargetReflowable(locator.href.toString())
            writer.chapters?.selectedAnchor = null
            val fromText = lookupDispatched != null
            lookupDispatched = null
            if (!active.go(locator, animated = false)) return false
            moved = withTimeoutOrNull(com.ermao.library.features.reader.application.NAVIGATION_VERIFICATION_TIMEOUT_MILLIS) {
                active.currentLocator.first { it.href == locator.href }
                if (fromText && locator.text.highlight == null && locator.locations.fragments.isEmpty() &&
                    locator.locations["cssSelector"] == null && locator.locations.progression != null) {
                    // Keep the return on Readium's own JS scroll queue after a text locator.
                    active.evaluateJavascript("readium.scrollToPosition(${locator.locations.progression})")
                }
                while (!isLocatorVisible(active, locator)) delay(50)
                true
            } == true
            if (moved) {
                heldLocator = locator
                _presentationProgress.value = positionReport(locator).presentation.totalProgression
            }
        } finally {
            completeJump(moved)
        }
        if (moved && !journey.state.consulting) textTools?.endPreview()
        // A quick return saves the verified locator. Temporary lookups retain the old record.
        if (moved && journey.writable && !isUnreadablePage(locatorMapper.toDomain(locator))) persist(locator)
        return moved
    }

    override suspend fun continueHere(): Boolean {
        lookupDispatched?.join()
        val current = navigator?.currentLocator?.value ?: return false
        if (isUnreadablePage(locatorMapper.toDomain(current)) || !journey.commit()) return false
        _visit.value = journey.state
        clearRestoreWarning()
        textTools?.endPreview()
        heldLocator = null
        writer.returnToPage()
        persist(current)
        return true
    }

    private var footnoteJob: Job? = null

    override fun closeFootnote() {
        footnoteJob?.cancel()
        footnoteJob = null
        _footnote.value = null
    }

    override suspend fun followFootnote(href: String): Boolean {
        if (!com.ermao.library.shared.modules.reader.readerAllowsAuthoredUserNavigation(href)) return false
        if (Url(href) is org.readium.r2.shared.util.AbsoluteUrl) {
            externalLinkHandler(href)
            return true
        }
        val target = ReaderNavigationTargetReflowable(href)
        val book = publication ?: return false
        if (epubReadingOrderIndex(book, href) == null) return false
        val entry = ReaderTocEntry(href, ReflowReaderLocation(resourceKey = href.substringBefore('#'), progression = 0.0), target = target)
        if (consult(entry) !is ReaderNavigationCompleted) return false
        closeFootnote()
        return true
    }

    private suspend fun navigateToEntry(entry: ReaderTocEntry): ReaderNavigationResult {
        val navigationTarget = entry.target
        val target = navigationTarget as? ReaderNavigationTargetReflowable
            ?: return if (navigationTarget is ReaderNavigationTargetInvalid) {
                ReaderNavigationRejected(navigationTarget.reasonCode)
            } else {
                ReaderNavigationRejected("READER_NAVIGATION_REJECTED")
            }
        val openedPublication = publication ?: return ReaderNavigationRejected("READER_NAVIGATION_REJECTED")
        val activeNavigator = navigator ?: return ReaderNavigationRejected("READER_NAVIGATION_REJECTED")
        val targetHref = target.href
        val targetLocator = locatorMapper.navigationLocator(target, openedPublication)
            ?: return ReaderNavigationRejected("READER_NAVIGATION_REJECTED")

        if (isLocatorVisible(activeNavigator, targetLocator)) {
            return ReaderNavigationCompleted(moved = false)
        }
        manualNavigation()
        dismissResumeNotice()
        requestedNavigationTarget = ReaderNavigationTargetReflowable(targetHref)
        val before = activeNavigator.currentLocator.value
        val changesResource = before.href != targetLocator.href
        if (!activeNavigator.go(targetLocator, animated = navigationAnimationsEnabled())) {
            return ReaderNavigationRejected("READER_NAVIGATION_REJECTED")
        }
        val verified = withTimeoutOrNull(com.ermao.library.features.reader.application.NAVIGATION_VERIFICATION_TIMEOUT_MILLIS) {
            if (changesResource && !activeNavigator.reapplyAfterResourceChange(targetLocator)) {
                return@withTimeoutOrNull false
            }
            while (!isLocatorVisible(activeNavigator, targetLocator)) delay(50)
            // The DOM can show the anchor before Readium publishes the new page.
            // Wait for the page change, without requiring an echoed HTML fragment.
            if (!changesResource && targetLocator.locations.fragments.isNotEmpty() && !isContinuousScroll(displayedPreferences)) {
                activeNavigator.currentLocator.first {
                    it.locations.progression != before.locations.progression || it.locations.position != before.locations.position
                }
            }
            true
        } == true
        return if (verified) ReaderNavigationCompleted(moved = true)
        else ReaderNavigationRejected("READER_NAVIGATION_VERIFICATION_FAILED")
    }

    override fun goToTotalProgression(totalProgression: Double): Boolean {
        require(totalProgression in 0.0..1.0) { "Total progression is outside 0..1" }
        val target = writer.publicationPositionIndex.nearestLocator(totalProgression) ?: return false
        requestedNavigationTarget = com.ermao.library.shared.modules.reader.ReaderNavigationTargetReflowable(target.href.toString())
        return moveToLocator(target, ReaderJump.Seek)
    }

    private suspend fun updateChapterAnchor(locator: Locator) {
        val chapters = writer.chapters ?: return
        val active = navigator ?: return
        if (!capabilities.supportsWritingMode || active.currentLocator.value != locator) return
        val previous = chapters.selectedAnchor
        val probe = ReaderDocumentPresentation.chapterProbe(chapters.navigation, locator.href.toString(), previous) ?: return
        try {
            val index = active.evaluateJavascript(probe.script)?.toIntOrNull() ?: return
            if (active.currentLocator.value == locator && chapters.selectedAnchor == previous) {
                chapters.selectedAnchor = probe.entryId(index)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LOGGER.log(Level.WARNING, "reader_chapter_projection_failed", error)
        }
    }

    override suspend fun loadTableOfContents(): List<ReaderTocEntry> = contentsMutex.withLock {
        writer.chapters?.let { return@withLock it.entries }
        val openedPublication = publication ?: return@withLock emptyList()
        val loaded = withContext(Dispatchers.Default) {
            ReadiumChapterIndex(buildTableOfContents(openedPublication))
        }
        withContext(Dispatchers.Main.immediate) {
            writer.chapters = loaded
            lastObservedLocator?.let { updateChapterAnchor(it) }
            _currentNavigationEntryId.value = lastObservedLocator?.let(loaded::current)?.id
            markRead(_currentNavigationEntryId.value)
        }
        loaded.entries
    }

    override fun dismissResumeNotice() {
        progressCoordinator?.dismissRemotePositionNotice()
        hideResumeNotice()
    }

    private fun hideResumeNotice() {
        remoteTarget = null
        _resumeNotice.value = null
        _resumeActionFailed.value = false
    }

    override fun returnToResumeNotice(): Boolean {
        if (journey.state.consulting) return false
        val snapshot = remoteTarget ?: return false
        val original = positionLocator(snapshot.position)
        val locator = original?.ebookLocator() ?: run {
            _resumeActionFailed.value = true
            return false
        }
        val moved = runCatching {
            moveToLocator(locator, ReaderJump.Remote)
        }.getOrDefault(false)
        if (!moved) {
            _resumeActionFailed.value = true
            return false
        }
        _presentationProgress.value = snapshot.position.presentation.totalProgression
        bookmarkScope?.launch {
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
        rememberImage(original)
        writer.restored(snapshot.position)
        hideResumeNotice()
        return true
    }

    override suspend fun offlineReady(): Boolean = withContext(Dispatchers.IO) {
        try {
            val file = publicationStore.resolve(source)
            file.isFile && file.length() == openedSize && file.lastModified() == openedModified
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            LOGGER.log(Level.WARNING, "reader_offline_check_failed", e)
            false
        }
    }

    override suspend fun applyPreferences(updated: ReaderPreferences): ReaderCommandResult =
        viewportNavigationMutex.withLock {
            val previous = _preferences.value.epub.personal
            val result = super.applyPreferences(updated)
            if (_preferences.value == updated && previous != updated.epub.personal) {
                val next = updated.epub.personal
                val unused = (previous.fonts.map { it.id } + previous.themes.map { it.backgroundId } + previous.paperImage).toSet() -
                    next.fonts.map { it.id }.toSet() - next.themes.map { it.backgroundId }.toSet() - next.paperImage - ""
                unused.filter { it.isNotEmpty() && layers?.references(it) != true }.forEach { id ->
                    try { styleAssets?.remove(id) } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { LOGGER.log(Level.WARNING, "reader_style_cleanup_failed", failure) }
                }
            }
            result
        }

    private suspend fun isLocatorVisible(active: EpubNavigatorFragment, locator: Locator): Boolean {
        if (active.currentLocator.value.href != locator.href) return false
        val selector = locator.locations["cssSelector"] as? String
        // TOC locators come from locatorFromLink, which preserves the authored URL fragment.
        val htmlId = locator.locations.fragments.singleOrNull()?.removePrefix("#")
        val element = when {
            selector != null -> "document.querySelector(${org.json.JSONObject.quote(selector)})"
            htmlId != null -> "document.getElementById(${org.json.JSONObject.quote(htmlId)})"
            else -> {
                if (locator.locations.fragments.isNotEmpty()) return false
                val target = locator.locations.progression ?: 0.0
                val current = active.currentLocator.value.locations.progression ?: 0.0
                if (isContinuousScroll(displayedPreferences)) {
                    if (abs(target - current) < 0.000001) return true
                    val vertical = _preferences.value.epub.writingMode != ReaderWritingMode.Horizontal
                    val axis = if (vertical) "Width" else "Height"
                    return active.evaluateJavascript("""
                        (() => {
                          const size = document.scrollingElement.scroll$axis;
                          const view = window.inner$axis;
                          return size > 0 && Math.abs(Math.min($target * size, size - view) - $current * size) <= 1;
                        })()
                    """.trimIndent()) == "true"
                }
                val count = pageCount.coerceAtLeast(1)
                val page = kotlin.math.round(target * count).toInt().coerceIn(0, count - 1)
                return abs(current * count - page) < 0.5
            }
        }
        return active.evaluateJavascript("""
            (() => {
              const element = $element;
              return element && [...element.getClientRects()].some(rect =>
                rect.width > 0 && rect.height > 0 && rect.right > 0 && rect.bottom > 0 &&
                rect.left < window.innerWidth && rect.top < window.innerHeight);
            })()
        """.trimIndent()) == "true"
    }

    override fun updatePreferences(updated: ReaderPreferences) {
        checkNotNull(navigator) { "READER_NOT_READY" }
        if (_preferences.value == updated) return
        comfort?.edit(updated) ?: persistPreferences(updated, null)
        presentPreferences(updated, false)
    }

    private fun showAutomaticLayout(scroll: Boolean?) {
        if (scroll != null && speech?.display?.value?.state?.playbackState == TtsPlaybackState.Paused) {
            readingWhilePaused = true
            browsing.value = true
            writer.returnToPage()
        }
        if (automaticScroll == scroll) return
        val previous = displayedPreferences
        automaticScroll = scroll
        renderPreferences(previous, displayedPreferences, refreshFiles = false, automatic = true)
    }

    private fun presentPreferences(supported: ReaderPreferences, refreshFiles: Boolean) {
        if (_preferences.value == supported && !refreshFiles) return
        if (_preferences.value.epub.flow != supported.epub.flow) comfort?.stop()
        val previous = displayedPreferences
        _preferences.value = supported
        renderPreferences(previous, displayedPreferences, refreshFiles, automatic = false)
    }

    private fun renderPreferences(
        previous: ReaderPreferences, supported: ReaderPreferences, refreshFiles: Boolean, automatic: Boolean,
    ) {
        val active = navigator ?: return
        val target = preferencesMapper.toReadium(supported, capabilities.supportsWritingMode)
        val changed = target != preferencesMapper.toReadium(previous, capabilities.supportsWritingMode)
        if (changed || refreshFiles || previous.epub.copy(comfort = supported.epub.comfort) != supported.epub) {
            if (!automatic) comfort?.pause()
            journey.stopTrackingMovement()
            heldLocator = heldLocator ?: active.currentLocator.value
            if (changed) active.submitPreferences(target)
            refreshDocumentStyle()
        }
    }

    override fun unavailableControls(preferences: ReaderPreferences): Set<com.ermao.library.shared.modules.reader.ReaderControl> {
        val opened = publication ?: return com.ermao.library.shared.modules.reader.ReaderControl.entries.toSet()
        val native = preferencesMapper.toReadium(preferences, capabilities.supportsWritingMode)
        // A null textAlign means publisher default, not that selecting an alignment is unsupported.
        return EpubNavigatorFactory(opened).createPreferencesEditor(
            native.copy(textAlign = native.textAlign ?: org.readium.r2.navigator.preferences.TextAlign.START),
        ).unavailableReaderControls()
    }

    private fun navigationAnimationsEnabled(): Boolean =
        shouldAnimateAndroidReaderNavigation(_preferences.value, morphology)

    override fun refreshBookmarks() = bookmarkCoordinator.refresh()

    override fun toggleCurrentBookmark(): ReaderBookmarkChange? =
        bookmarkCoordinator.toggleCurrentBookmark()

    override fun undoBookmarkChange(change: ReaderBookmarkChange): Boolean =
        bookmarkCoordinator.undoBookmarkChange(change)

    override fun renameBookmark(id: String, label: String) = bookmarkCoordinator.renameBookmark(id, label)
    override fun removeBookmark(id: String) = bookmarkCoordinator.removeBookmark(id)

    override fun undoBookmarkRemoval(id: String): Boolean =
        bookmarkCoordinator.undoBookmarkRemoval(id)

    override fun goToBookmark(id: String): Boolean = bookmarkCoordinator.goToBookmark(id)

    private fun navigateToBookmarkPosition(position: ReaderPositionReport): Boolean {
        val locator = positionForBookmark(position) ?: return false
        val original = positionLocator(position)
        if (textTools == null) return moveToLocator(locator, ReaderJump.Direct).also { if (it) rememberImage(original) }
        if (!moveToLocator(locator, ReaderJump.Consult)) return false
        rememberImage(original)
        if (!locator.text.highlight.isNullOrBlank()) textTools?.focus(locator)
        return true
    }

    private fun positionForBookmark(position: ReaderPositionReport): Locator? {
        val locator = positionLocator(position)?.ebookLocator() ?: return null
        val opened = publication ?: return null
        val index = epubReadingOrderIndex(opened, locator.href.toString()) ?: return null
        val presented = position.presentation.currentHref
        return locator.takeIf { presented == null || epubReadingOrderIndex(opened, presented) == index }
    }

    private fun epubReadingOrderIndex(publication: Publication, href: String): Int? {
        val normalized = href.substringBefore('#')
        return publication.readingOrder.indexOfFirst { link ->
            link.href.toString().substringBefore('#') == normalized ||
                publication.url(link).toString().substringBefore('#') == normalized
        }.takeIf { it >= 0 }
    }

    // Let an already observed turn finish validation before closing the book.
    // The current SDK viewport alone is never a new reading position.
    override suspend fun flush() = locationMutex.withLock {
        journey.stopTrackingMovement()
        writer.flush()
    }

    override suspend fun close() {
        try {
            flush()
        } finally {
            release()
        }
    }

    suspend fun imageBook(): AndroidImageBook? =
        AndroidImageBook.inspect(requireNotNull(publication), restoredImage ?: navigator?.currentLocator?.value, ::release)

    fun detachNavigator() {
        comfort?.close()
        comfort = null
        lookupDispatched?.cancel()
        lookupDispatched = null
        textTools?.release()
        textTools = null
        closeFootnote()
        styleJob?.cancel()
        styleJob = null
        styleScript = null
        styledPages.clear()
        contentsJob?.cancel()
        contentsJob = null
        locationJob?.cancel()
        locationJob = null
        bookmarkCoordinator.release()
        bookmarkScope = null
        navigator = null
        speechJob?.cancel()
        followJob?.cancel()
    }

    override fun release() {
        detachNavigator()
        val owner = speech
        speech = null
        if (owner != null) owner.detach() else {
            publication?.close()
            mobiPublication?.close()
            openingSafetyFailureSink?.clear()
        }
        publication = null
        _presentationProgress.value = null
        mobiPublication = null
        remoteTarget = null
        openingSafetyFailureSink = null
    }

    private fun bookmarkId(resourceKey: String, progression: Double): String {
        val rounded = kotlin.math.round(progression * 10_000) / 10_000
        val wireProgression = BigDecimal.valueOf(rounded).stripTrailingZeros().toPlainString()
        return "reflowable:epub:position:$resourceKey:$wireProgression"
    }

    private suspend fun isUnreadablePage(location: ReflowReaderLocation): Boolean {
        openingSafetyFailureSink?.throwIfPresent()
        val openedPublication = publication ?: return false
        val target = location.resourceKey?.substringBefore('#') ?: return false
        val link = openedPublication.readingOrder.firstOrNull {
            it.href.toString().substringBefore('#') == target ||
                openedPublication.url(it).toString().substringBefore('#') == target
        } ?: return false
        val resource = openedPublication.get(link) ?: return false
        val content = resource.read().getOrElse { return false }
        return content.containsSequence(UNREADABLE_PAGE_MARKER)
    }

    private suspend fun loadPositionSafely(): ReaderPositionLocalState? = try {
        progressStore.load(source.resourceId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun resumeNotice(snapshot: ReaderProgressSnapshotV5): ReaderResumeNotice = ReaderResumeNotice(
        capturedAtEpochMillis = snapshot.capturedAtEpochMillis,
        percent = snapshot.position.presentation.displayPercent,
        chapterLabel = snapshot.position.presentation.chapter?.title,
        pageNumber = snapshot.position.presentation.page?.number,
    )

    @OptIn(DelicateReadiumApi::class)
    private fun restoreLocator(opened: Publication, position: ReaderPositionReport): Locator? {
        val original = positionLocator(position)
        val locator = original?.ebookLocator()
        // Readium 3.3 enters Loading before looking up the initial href. If no page matches,
        // go() still returns true but no page can complete loading or unblock speech.
        if (locator != null && opened.readingOrder.firstWithHref(opened.normalizeLocator(locator).href) != null) {
            if (capabilities.supportsWritingMode) {
                heldLocator = locator
                _presentationProgress.value = position.presentation.totalProgression
                if (locator.locations.fragments.isNotEmpty() || locator.locations["cssSelector"] != null) {
                    initialAnchor = position
                }
            }
            rememberImage(original)
            return locator
        }
        failedRestore(position, locator)
        return null
    }

    private fun locatorProbe(locator: Locator): String? = ReaderDocumentPresentation.locatorProbe(
        locator.locations.fragments, locator.locations["cssSelector"] as? String,
    )

    private suspend fun anchorExists(active: EpubNavigatorFragment, script: String): Boolean = try {
        active.evaluateJavascript(script) == "true"
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        LOGGER.log(Level.WARNING, "reader_restore_target_failed", error)
        false
    }

    private fun failedRestore(position: ReaderPositionReport, locator: Locator?) {
        heldLocator = null
        val details = listOfNotNull(position.presentation.chapter?.title,
            java.text.NumberFormat.getPercentInstance().format(position.presentation.totalProgression),
            locator?.text?.highlight).joinToString(" · ")
        journey.restoreFailed(position.locator.canonicalJson, details)
        _visit.value = journey.state
        publishReaderRestoreWarning(_contentError, source.format.name, "initial_locator")
    }

    private fun positionLocator(position: ReaderPositionReport): Locator? = runCatching {
        Locator.fromJSON(org.json.JSONObject(position.locator.canonicalJson))
    }.getOrNull()

    private fun rememberImage(original: Locator?) {
        restoredImage = original?.takeIf { ImageBookChapter.isImage(it.mediaType.toString()) }
        if (restoredImage != null) journey.stopTrackingMovement()
    }

    private fun Locator.ebookLocator(): Locator? {
        if (!ImageBookChapter.isImage(mediaType.toString())) return this
        val value = locations.otherLocations[ImageBookChapter.progressionKey] as? Number
        val opened = publication ?: return null
        val link = opened.readingOrder.firstOrNull { it.url() == href } ?: return null
        val chapter = opened.locatorFromLink(link) ?: return null
        return chapter.copy(locations = chapter.locations.copy(
            progression = ImageBookChapter.savedProgression(value?.toDouble() ?: 0.0),
        ))
    }

    private suspend fun buildTableOfContents(openedPublication: Publication): List<ReaderTocEntry> {
        // For an EPUB, read nav/NCX from the same protected container that was
        // handed to PublicationOpener. Readium's processed TOC is not a stable
        // source for chapter-core identity because it may promote or rewrite
        // structural nodes. Synthetic TXT/FB2/MOBI publications have no asset
        // here and keep their factory-owned authored links.
        val links = if (protectedEpubAsset != null) {
            EpubChapterProjection.project(requireNotNull(protectedEpubAsset))
        } else {
            openedPublication.tableOfContents
        }
        return mapReadiumTocEntries(links)
    }

    private suspend fun resolveChapterTarget(
        target: ReaderNavigationTargetChapter,
    ): ReaderNavigationTargetReflowable {
        loadTableOfContents()
        return writer.chapters?.byId?.get(target.navigationKey)?.target as? ReaderNavigationTargetReflowable
            ?: throw ReaderOpenFailure(ReaderError(ReaderErrorCode.LocationRestoreFailed))
    }

    private companion object {
        val LOGGER: Logger = Logger.getLogger("MobileReader")
        const val RESTORE_STABLE_OBSERVATIONS = 3
        const val SCROLL_SETTLE_SAMPLE_MILLIS = 16L
        const val SCROLL_SETTLE_SAMPLE_LIMIT = 38
        const val SCROLL_SETTLE_MINIMUM_SAMPLE_INDEX = 7
        const val SCROLL_SETTLE_REQUIRED_SAMPLES = 3
        val UNREADABLE_PAGE_MARKER =
            "data-shuku-resource-error=\"RESOURCE_UNREADABLE\"".encodeToByteArray()
    }

}

/** Keeps the chapter-core navigation tree intact while projecting it into the
 * renderer-neutral model. Structural entries remain in place with an Invalid
 * target; their children are never promoted or re-keyed. */
internal fun mapReadiumTocEntries(links: List<Link>): List<ReaderTocEntry> {
    val usedIds = linkedSetOf<String>()

    fun map(items: List<Link>): List<ReaderTocEntry> = buildList {
        items.forEach { link ->
            // Keep the authored Link href, including its fragment. Readium's
            // Locator projection may carry the fragment separately in
            // locations.fragments, so deriving the target from the projected
            // resource key can silently turn an anchored TOC entry into a
            // resource-only entry.
            val href = link.href.toString().takeIf { it.substringBefore('#').isNotBlank() }
            val rawNavigationKey = link.properties.otherProperties["shuku:navigationKey"]
                ?.toString()
                ?.takeIf(String::isNotBlank)
            val id = requireNotNull(rawNavigationKey) {
                "Chapter-core TOC link is missing shuku:navigationKey"
            }
            require(usedIds.add(id)) { "Duplicate chapter-core TOC key: $id" }
            require(id.startsWith("chapter-")) { "Chapter-core TOC key is invalid: $id" }
            // The list only needs the resource key. Resolve the SDK Locator
            // once in navigateTo, with the complete authored target.
            val location = ReflowReaderLocation(resourceKey = href?.substringBefore('#'), progression = 0.0)
            val entryIndex = rawNavigationKey
                .removePrefix("chapter-")
                .toIntOrNull()
                ?: error("Chapter-core TOC key has no numeric index: $rawNavigationKey")
            val children = map(link.children)
            val title = link.title?.takeIf(String::isNotBlank)
                ?: error("Chapter-core TOC link has a blank title: $id")
            add(
                ReaderTocEntry(
                    title = title,
                    location = location,
                    children = children,
                    id = id,
                    index = entryIndex,
                    target = if (href != null) {
                        ReaderNavigationTargetReflowable(href)
                    } else {
                        ReaderNavigationTargetInvalid()
                    },
                ),
            )
        }
    }

    return map(links)
}

private fun ByteArray.containsSequence(needle: ByteArray): Boolean {
    if (needle.isEmpty() || size < needle.size) return false
    return (0..size - needle.size).any { offset ->
        needle.indices.all { index -> this[offset + index] == needle[index] }
    }
}

private fun continuousScrollViewportScript(
    direction: ReaderPageTurnDirection,
    animated: Boolean,
    writingMode: ReaderWritingMode,
    readingProgression: ReaderReadingProgression,
): String {
    val behavior = if (animated) "smooth" else "auto"
    val logicalDelta = if (direction == ReaderPageTurnDirection.Next) 1 else -1
    val coordinates = continuousScrollCoordinateDeclarations(writingMode, readingProgression)
    return """
        (() => {
          const root = document.scrollingElement || document.documentElement;
          if (!root) return 'unavailable';
$coordinates
          const current = Math.max(0, Math.min(maximum,
            normalize(horizontal ? root.scrollLeft : root.scrollTop)));
          const atBoundary = $logicalDelta < 0
            ? current <= ${ReaderNavigationPolicy.SCROLL_BOUNDARY_EPSILON_CSS_PIXELS}
            : maximum - current <= ${ReaderNavigationPolicy.SCROLL_BOUNDARY_EPSILON_CSS_PIXELS};
          if (atBoundary) return 'boundary';
          const viewport = horizontal ? window.innerWidth : window.innerHeight;
          const target = Math.max(0, Math.min(maximum,
            current + ($logicalDelta * viewport * ${ReaderNavigationPolicy.SCROLL_VIEWPORT_FRACTION})));
          if (horizontal) root.scrollTo({ left: denormalize(target), behavior: '$behavior' });
          else root.scrollTo({ top: target, behavior: '$behavior' });
          return 'moved';
        })()
    """.trimIndent()
}

private fun continuousScrollOffsetScript(
    writingMode: ReaderWritingMode,
    readingProgression: ReaderReadingProgression,
): String {
    val coordinates = continuousScrollCoordinateDeclarations(writingMode, readingProgression)
    return """
        (() => {
          const root = document.scrollingElement || document.documentElement;
          if (!root) return null;
$coordinates
          return Math.max(0, Math.min(maximum,
            normalize(horizontal ? root.scrollLeft : root.scrollTop)));
        })()
    """.trimIndent()
}

private fun continuousScrollResourceEdgeScript(
    direction: ReaderPageTurnDirection,
    readingProgression: ReaderReadingProgression,
): String {
    val coordinates = continuousScrollCoordinateDeclarations(ReaderWritingMode.Vertical, readingProgression)
    val atEnd = direction == ReaderPageTurnDirection.Previous
    return """
        (() => {
          const root = document.scrollingElement || document.documentElement;
          if (!root) return false;
$coordinates
          const target = $atEnd ? maximum : 0;
          root.scrollTo({ left: denormalize(target), behavior: 'auto' });
        })()
    """.trimIndent()
}

private fun continuousScrollCoordinateDeclarations(
    writingMode: ReaderWritingMode,
    readingProgression: ReaderReadingProgression,
): String {
    val horizontal = writingMode == ReaderWritingMode.Vertical
    val rtl = horizontal && readingProgression == ReaderReadingProgression.RightToLeft
    return """
        const horizontal = $horizontal;
        const rtl = $rtl;
        const maximum = Math.max(0, horizontal
          ? root.scrollWidth - window.innerWidth
          : root.scrollHeight - window.innerHeight);
        let rtlModel = 'reverse';
        if (rtl) {
          const outer = document.createElement('div');
          const inner = document.createElement('div');
          outer.dir = 'rtl';
          outer.style.cssText = 'position:absolute;left:-10000px;top:-10000px;width:4px;height:1px;overflow:scroll;visibility:hidden';
          inner.style.cssText = 'width:8px;height:1px';
          outer.appendChild(inner);
          document.body.appendChild(outer);
          if (outer.scrollLeft > 0) rtlModel = 'default';
          else { outer.scrollLeft = 1; rtlModel = outer.scrollLeft === 0 ? 'negative' : 'reverse'; }
          outer.remove();
        }
        const normalize = raw => !rtl ? raw
          : rtlModel === 'negative' ? -raw
          : rtlModel === 'reverse' ? raw
          : maximum - raw;
        const denormalize = value => !rtl ? value
          : rtlModel === 'negative' ? -value
          : rtlModel === 'reverse' ? value
          : maximum - value;
    """.trimIndent().prependIndent("          ")
}

private fun MobiPublicationErrorKind.toReaderErrorCode(): ReaderErrorCode = when (this) {
    MobiPublicationErrorKind.Unsupported -> ReaderErrorCode.UnsupportedFormat
    MobiPublicationErrorKind.Corrupt -> ReaderErrorCode.CorruptFile
    MobiPublicationErrorKind.LimitExceeded, MobiPublicationErrorKind.OutOfMemory -> ReaderErrorCode.OutOfMemoryRisk
    MobiPublicationErrorKind.Io -> ReaderErrorCode.ResourceMissing
}
