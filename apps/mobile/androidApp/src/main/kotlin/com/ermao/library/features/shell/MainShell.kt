package com.ermao.library.features.shell

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Headphones
import com.ermao.library.features.me.model.MeOperation
import com.ermao.library.shared.modules.offline.ServerReachability
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.ermao.library.shared.modules.reader.ReaderFormatSupport
import com.ermao.library.shared.modules.reader.ReaderDeliveryMode

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ermao.library.R
import com.ermao.library.features.content.model.LibraryScope
import com.ermao.library.features.content.model.ContinueReadingCard
import com.ermao.library.features.content.model.ResourceContent
import com.ermao.library.features.home.application.HomeViewModel
import com.ermao.library.features.home.ui.HomeScreen
import com.ermao.library.features.library.application.FacetViewModel
import com.ermao.library.features.library.application.LibraryViewModel
import com.ermao.library.features.library.application.WorkDetailViewModel
import com.ermao.library.features.library.ui.FacetScreen
import com.ermao.library.features.library.ui.LibraryScreen
import com.ermao.library.features.library.ui.WorkDetailScreen
import com.ermao.library.features.audio.ui.AudioMiniPlayer
import com.ermao.library.features.audio.model.AndroidAudioPhase
import com.ermao.library.features.audio.ui.AudioNowPlayingDialog
import com.ermao.library.features.reader.presentation.ReaderActivity
import com.ermao.library.features.reader.presentation.ReaderLaunchMode
import com.ermao.library.shared.navigation.MobileNavigation
import com.ermao.library.shared.modules.audio.AudioChromeEvent
import com.ermao.library.shared.modules.audio.AudioChromeState
import com.ermao.library.shared.modules.audio.AudioPlaybackStage
import com.ermao.library.shared.modules.audio.reduceAudioChromeState
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.domain.ReadingUnit
import com.ermao.library.shared.navigation.TabId
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.personalsettings.PersonalSettingsRepository
import com.ermao.library.features.me.application.AndroidMeFeatureFactory
import com.ermao.library.features.me.application.SettingsSideEffects
import com.ermao.library.features.me.model.MeRoute
import com.ermao.library.features.me.platform.AppLocaleController
import com.ermao.library.features.me.ui.AboutScreen
import com.ermao.library.features.me.ui.LanguageScreen
import com.ermao.library.features.me.ui.MeRootScreen
import com.ermao.library.features.me.ui.ProfileScreen
import com.ermao.library.features.me.ui.SecurityScreen
import com.ermao.library.features.administrativesettings.AdministrativeCapability
import com.ermao.library.features.administrativesettings.AdministrativeLocale
import com.ermao.library.features.administrativesettings.AdministrativeSettingsContext
import com.ermao.library.features.administrativesettings.AdministrativeSettingsDestination
import com.ermao.library.features.administrativesettings.AdministrativeSettingsFeatureFactory
import com.ermao.library.features.administrativesettings.isRetiredMobileRoute
import com.ermao.library.features.administrativesettings.AdministrativeSettingsRoute
import com.ermao.library.features.administrativesettings.AdministrativeSettingsSideEffects
import com.ermao.library.features.administrativesettings.AdministrativeSettingsSystemActions
import com.ermao.library.features.administrativesettings.AdministrativeSettingsViewModel
import com.ermao.library.features.administrativesettings.EmailKindleTab
import com.ermao.library.features.administrativesettings.KindleSettings
import com.ermao.library.features.administrativesettings.KindleQueueSnapshot
import com.ermao.library.features.administrativesettings.QueueStatus
import com.ermao.library.features.administrativesettings.SharedAdministrativeSettingsAdapter
import com.ermao.library.features.administrativesettings.rememberAdministrativeSettingsSystemActions
import com.ermao.library.BuildConfig
import com.ermao.library.features.downloads.application.DownloadCenterViewModel
import com.ermao.library.features.downloads.application.DownloadedBookViewModel
import com.ermao.library.features.downloads.infrastructure.AndroidDownloadCatalog
import com.ermao.library.features.downloads.infrastructure.AtomicDownloadFileSink
import com.ermao.library.features.downloads.model.AndroidDownloadNamespace
import com.ermao.library.features.downloads.ui.DownloadCenterScreen
import com.ermao.library.features.downloads.ui.StorageScreen
import com.ermao.library.platform.persistence.AndroidCoverCache
import com.ermao.library.shared.modules.offline.OfflineCache
import com.ermao.library.features.downloads.ui.DownloadedBookScreen
import com.ermao.library.shared.modules.downloads.DownloadCatalogRepository
import com.ermao.library.shared.modules.downloads.toDownloadNamespace
import com.ermao.library.shared.modules.downloads.DownloadsRuntime
import com.ermao.library.shared.modules.workmanagement.application.WorkManagementRepository
import com.ermao.library.features.workmanagement.application.WorkManagementViewModel
import com.ermao.library.features.content.ui.BookCover
import com.ermao.library.features.content.ui.ContentCover
import com.ermao.library.features.content.ui.CoverRole
import com.ermao.library.features.content.ui.ContentAreaMessage
import com.ermao.library.shared.modules.administrativesettings.AdministrativeSettingsRepository
import com.ermao.library.shared.modules.administrativesettings.createAdministrativeSettingsContext
import com.ermao.library.ui.components.WarmPageNavigationSuite
import com.ermao.library.ui.components.WarmPageScaffold
import com.ermao.library.ui.components.WarmPageTopBarRole
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.createAndroidAudioMediaTransport
import com.ermao.library.shared.createAndroidReaderBootstrapGateway
import kotlinx.serialization.Serializable

private fun AndroidAudioPhase.toSharedAudioPlaybackStage(): AudioPlaybackStage = when (this) {
    AndroidAudioPhase.Idle -> AudioPlaybackStage.Idle
    AndroidAudioPhase.Loading -> AudioPlaybackStage.Preparing
    AndroidAudioPhase.Ready -> AudioPlaybackStage.Ready
    AndroidAudioPhase.Playing -> AudioPlaybackStage.Playing
    AndroidAudioPhase.Paused -> AudioPlaybackStage.Paused
    AndroidAudioPhase.Buffering -> AudioPlaybackStage.Buffering
    AndroidAudioPhase.Ended -> AudioPlaybackStage.Ended
    AndroidAudioPhase.Error -> AudioPlaybackStage.Error
}

internal fun continueReading(
    item: ContinueReadingCard,
    openBook: (String) -> Unit,
    openReader: (String) -> Unit,
    openAudio: (String, String, String) -> Unit,
) {
    val resourceId = item.resumeResourceId
    if (resourceId.isNullOrBlank()) {
        openBook(item.book.id)
    } else if (item.readerType.equals("audio", ignoreCase = true)) {
        openAudio(resourceId, item.resourceTitle?.takeIf(String::isNotBlank) ?: item.book.title, item.book.coverUrl)
    } else {
        openReader(resourceId)
    }
}

@Serializable
data object HomeRoot : NavKey

@Serializable
data object LibraryRoot : NavKey

@Serializable
data object ShelvesRoot : NavKey

@Serializable
data class ShelfDetailRoute(val shelfId: String) : NavKey

@Serializable
data object MeRoot : NavKey

@Serializable
data class BookDetailRoute(val bookId: String) : NavKey

@Serializable
data class FacetRoute(
    val kind: String,
    val facetId: String,
) : NavKey

@Serializable
data object DownloadsCenterRoute : NavKey

@Serializable
data object OfflineStorageRoute : NavKey

@Serializable
data class DownloadedBookRoute(val bookId: String) : NavKey

@Serializable
data class ReaderUnavailableRoute(
    val resourceId: String,
    val accessKind: String,
) : NavKey

internal fun popShellDestination(backStack: MutableList<NavKey>) {
    // A delayed or repeated back callback must never remove a tab's root destination.
    if (backStack.size > 1) backStack.removeLastOrNull()
}

internal fun <T : NavKey> navigateToShelvesRoot(
    shelvesBackStack: MutableList<T>,
    selectTab: (TabId) -> Unit,
) {
    while (shelvesBackStack.size > 1) shelvesBackStack.removeAt(shelvesBackStack.lastIndex)
    selectTab(TabId.Shelves)
}

@Composable
fun MainShell(
    session: AppSession.Authenticated,
    contentRepository: ContentRepository,
    personalSettingsRepository: PersonalSettingsRepository,
    administrativeSettingsRepository: AdministrativeSettingsRepository,
    workManagementRepository: WorkManagementRepository,
    downloadCatalog: AndroidDownloadCatalog,
    downloadFiles: AtomicDownloadFileSink,
    sharedDownloadCatalog: DownloadCatalogRepository,
    localeController: AppLocaleController,
    onSessionUnauthorized: () -> Unit,
    onRefreshSession: suspend () -> Unit,
    onPurgeCurrentNamespace: suspend () -> Unit,
    onLogout: suspend (purgeNamespace: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    audioPlayerRequested: Boolean = false,
    onAudioPlayerRequestConsumed: () -> Unit = {},
) {
    val homeBackStack = rememberNavBackStack(HomeRoot)
    val libraryBackStack = rememberNavBackStack(LibraryRoot)
    val shelvesBackStack = rememberNavBackStack(ShelvesRoot)
    val meBackStack = rememberNavBackStack(MeRoot)
    fun openSettings(route: NavKey) {
        if (meBackStack.lastOrNull() != route) meBackStack.add(route)
    }
    LaunchedEffect(Unit) {
        meBackStack.removeAll { key ->
            (key as? AdministrativeSettingsRoute)?.isRetiredMobileRoute() == true
        }
    }
    var selectedTabValue by rememberSaveable { mutableStateOf(TabId.Home.stableValue) }
    val onViewShelves = {
        navigateToShelvesRoot(
            shelvesBackStack = shelvesBackStack,
            selectTab = { selectedTabValue = it.stableValue },
        )
    }
    val selectedTab = MobileNavigation.tabIdOrDefault(selectedTabValue)
    val contentContext = ContentRequestContext(session.profile, session.identity.namespace)
    var shelfMembershipRevision by remember(contentContext.namespace) { mutableStateOf(0L) }
    val downloadNamespace = AndroidDownloadNamespace(
        session.identity.namespace.serverIdentity,
        session.identity.namespace.userId,
        session.identity.namespace.authorizationVersion,
    )
    val appContext = LocalContext.current.applicationContext
    val application = appContext as com.ermao.library.ErmaoLibraryApplication
    val offline = application.offlineLibrary
    val catalog by offline.state.collectAsStateWithLifecycle()
    LaunchedEffect(catalog.server) {
        if (catalog.server == ServerReachability.SessionChanged) {
            onRefreshSession()
        }
    }
    val audioRuntime = application.audioPlaybackRuntime
    val speech by application.readerPlayback.current.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val audioSnapshot by audioRuntime.snapshot.collectAsStateWithLifecycle()
    LaunchedEffect(contentContext.namespace, audioSnapshot.hasSession, speech != null) {
        offline.mediaActive(audioSnapshot.hasSession || speech != null)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, audioRuntime) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) audioRuntime.checkForRemoteProgressUpdates()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val audioBootstrapGateway = remember(appContext) {
        createAndroidReaderBootstrapGateway(appContext)
    }
    val audioMediaTransport = remember(
        session.profile,
        session.identity.namespace.authorizationVersion,
    ) {
        createAndroidAudioMediaTransport(appContext, session.profile)
    }
    val shelfRepository = offline.shelves
    val shelfCatalogRepository = offline.shelfCatalog
    val sharedDownloadsRuntime = remember(sharedDownloadCatalog) { DownloadsRuntime(sharedDownloadCatalog) }
    val sharedDownloadNamespace = session.identity.namespace.toDownloadNamespace()
    val contentKey = listOf(
        session.identity.namespace.serverIdentity,
        session.identity.namespace.userId,
        session.identity.namespace.authorizationVersion,
        // These models capture the connection, not just the account's data namespace.
        session.profile.id,
        session.profile.baseUrl.value,
        session.profile.tlsMode,
    ).joinToString("-")
    var audioChromeState by rememberSaveable { mutableStateOf(AudioChromeState.Hidden) }
    val audioNowPlayingVisible = audioChromeState == AudioChromeState.NowPlaying
    val audioMiniPlayerVisible = audioChromeState == AudioChromeState.Mini
    fun dispatchAudioChrome(
        event: AudioChromeEvent,
        hasSessionOverride: Boolean? = null,
        playbackStageOverride: AudioPlaybackStage? = null,
    ) {
        audioChromeState = reduceAudioChromeState(
            currentState = audioChromeState,
            event = event,
            hasSession = hasSessionOverride ?: audioSnapshot.hasSession,
            playbackStage = playbackStageOverride ?: audioSnapshot.phase.toSharedAudioPlaybackStage(),
            hasRecoverableError = audioSnapshot.error?.recoverable == true,
        )
    }
    LaunchedEffect(audioPlayerRequested) {
        if (audioPlayerRequested) {
            dispatchAudioChrome(AudioChromeEvent.RequestNowPlaying)
            onAudioPlayerRequestConsumed()
        }
    }
    LaunchedEffect(
        audioSnapshot.hasSession,
        audioSnapshot.phase,
        audioSnapshot.error?.recoverable,
    ) {
        dispatchAudioChrome(AudioChromeEvent.PlaybackChanged)
    }
    val launchScope = rememberCoroutineScope()
    var unavailableNotice by remember(contentKey, catalog.offline) { mutableStateOf(0) }
    LaunchedEffect(unavailableNotice) {
        if (unavailableNotice > 0) {
            kotlinx.coroutines.delay(4_000)
            unavailableNotice = 0
        }
    }
    fun openReading(resourceId: String, open: () -> Unit) {
        if (!catalog.offline) {
            open()
            return
        }
        launchScope.launch {
            val missing = offline.missingOffline(contentContext, resourceId)
            if (application.mobileRuntime.currentSession != session) return@launch
            if (missing) unavailableNotice++ else open()
        }
    }
    var audioLaunch by remember(contentKey) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    suspend fun localAudio(resourceId: String, assetId: String?, position: Long?): Boolean {
        val artifact = offline.localAudio(contentContext, resourceId, assetId) ?: return false
        val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            downloadFiles.resolveLocalReference(artifact.localReference)?.takeIf {
                it.isFile && it.length() == artifact.verifiedBytes
            }
        } ?: return false
        if (application.mobileRuntime.currentSession != session) return false
        val descriptor = artifact.descriptor
        audioRuntime.launchLocal(
            namespace = com.ermao.library.features.audio.model.AndroidAudioNamespace(
                downloadNamespace.serverIdentity, downloadNamespace.userId, downloadNamespace.authorizationVersion,
            ),
            bookId = artifact.identity.bookId, resourceId = artifact.identity.resourceId,
            title = descriptor.bookTitle, author = descriptor.bookAuthor, assetId = artifact.identity.assetId,
            localFile = file, mimeType = descriptor.source.mimeType, sourceApiPath = descriptor.source.apiPath,
            profile = session.profile, artworkApiPath = descriptor.coverApiPath, positionMillis = position,
        )
        return true
    }
    LaunchedEffect(audioSnapshot.error?.code, audioSnapshot.namespace?.key) {
        val errorCode = audioSnapshot.error?.code
        if (errorCode in setOf("UNAUTHORIZED", "AUTHENTICATION_REQUIRED")) {
            audioRuntime.pause()
            onSessionUnauthorized()
        } else if (errorCode in setOf("AUDIO_NETWORK_UNAVAILABLE", "REQUEST_TIMEOUT", "NETWORK_UNAVAILABLE") ||
            errorCode?.startsWith("ERROR_CODE_IO_") == true
        ) {
            val resourceId = audioSnapshot.resourceId
            val assetId = audioSnapshot.assetId
            if (resourceId != null && assetId != null) {
                localAudio(resourceId, assetId, audioSnapshot.positionMillis)
            }
        }
    }
    DisposableEffect(contentKey, activity, audioRuntime) {
        onDispose {
            // The application owns playback across Activity configuration changes.
            // Account/shell disposal still stops the authenticated audio session.
            if (activity?.isChangingConfigurations != true) audioRuntime.stop()
        }
    }
    val downloadActionsViewModel = remember(contentKey) {
        (appContext.applicationContext as com.ermao.library.ErmaoLibraryApplication).accountDownloads(session)
    }
    val downloadRecordsByResource by downloadActionsViewModel.recordsByResource.collectAsStateWithLifecycle()
    val fileStates = downloadRecordsByResource.values.map { Triple(it.resourceId, it.status, it.localReference) }
    LaunchedEffect(contentKey, fileStates) { offline.localChanged() }
    var preparedTrack by remember(contentKey) { mutableStateOf<String?>(null) }
    LaunchedEffect(audioSnapshot.resourceId, audioSnapshot.phase, audioSnapshot.namespace) {
        val id = audioSnapshot.resourceId
        if (id == null) preparedTrack = null
        if (id != null && id != preparedTrack && audioSnapshot.phase == AndroidAudioPhase.Playing &&
            audioSnapshot.namespace == com.ermao.library.features.audio.model.AndroidAudioNamespace(
                downloadNamespace.serverIdentity, downloadNamespace.userId, downloadNamespace.authorizationVersion,
            )
        ) {
            preparedTrack = id
            downloadActionsViewModel.prepareOffline(offline, contentContext.namespace, id)
        }
    }
    val downloadFailuresByResource by downloadActionsViewModel.failureByResource.collectAsStateWithLifecycle()
    val meViewModel: com.ermao.library.features.me.application.MeViewModel = viewModel(
        key = "me-$contentKey",
        factory = AndroidMeFeatureFactory.viewModelFactory(
            repository = personalSettingsRepository,
            session = session,
            sideEffects = object : SettingsSideEffects {
                override suspend fun refreshSession() = onRefreshSession()
                override suspend fun purgeCurrentNamespace() {
                    audioRuntime.stop()
                    downloadActionsViewModel.cancelAllAndJoin()
                    sharedDownloadCatalog.clearNamespace(session.identity.namespace.toDownloadNamespace())
                    onPurgeCurrentNamespace()
                }
                override suspend fun logoutAfterPasswordChange() {
                    audioRuntime.stop()
                    downloadActionsViewModel.cancelAllAndJoin()
                    sharedDownloadCatalog.clearNamespace(session.identity.namespace.toDownloadNamespace())
                    onPurgeCurrentNamespace()
                    onLogout(false)
                }
                override suspend fun logout() {
                    audioRuntime.stop()
                    downloadActionsViewModel.cancelAllAndJoin()
                    onLogout(false)
                }
                override fun requireReauthentication() = onSessionUnauthorized()
            },
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        ),
    )
    val meRootState by meViewModel.rootState.collectAsStateWithLifecycle()
    LaunchedEffect(catalog.server) {
        if ((catalog.server == ServerReachability.Online || catalog.server == ServerReachability.Legacy) &&
            meRootState.failure?.operation == MeOperation.Load
        ) meViewModel.retryLoad()
    }
    val meProfileState by meViewModel.profileState.collectAsStateWithLifecycle()
    val meSecurityState by meViewModel.securityState.collectAsStateWithLifecycle()
    val meAboutState by meViewModel.aboutState.collectAsStateWithLifecycle()
    val administrativeCapabilities = buildSet {
        add(AdministrativeCapability.ManageEmail)
        add(AdministrativeCapability.ManageKindleQueue)
        if (session.authorization.isAdmin || session.authorization.canManageSystem) {
            add(AdministrativeCapability.ViewAdministration)
        }
        if (session.authorization.isAdmin) add(AdministrativeCapability.ManageUsers)
        if (session.authorization.canManageSystem) {
            add(AdministrativeCapability.ManageLibrarySources)
            add(AdministrativeCapability.ManageImports)
            add(AdministrativeCapability.ManageOrganization)
            add(AdministrativeCapability.ManageMetadata)
            add(AdministrativeCapability.ManageOpds)
            add(AdministrativeCapability.ManageSystem)
            add(AdministrativeCapability.ViewLogs)
            add(AdministrativeCapability.ManageLogs)
        }
    }
    val administrativeLocale = if (session.identity.locale == "zh-CN") {
        AdministrativeLocale.ZhCn
    } else {
        AdministrativeLocale.EnUs
    }
    val sharedAdministrativeContext = createAdministrativeSettingsContext(
        profileId = session.profile.id,
        displayName = session.profile.displayName,
        baseUrl = session.profile.baseUrl.value,
        serverIdentity = session.profile.serverIdentity,
        acceptsInsecureTls = session.profile.tlsMode ==
            com.ermao.library.shared.modules.servers.domain.TlsMode.InsecureSkipAllValidation,
    )
    val administrativeViewModel: AdministrativeSettingsViewModel = viewModel(
        key = "administrative-$contentKey-${administrativeLocale.name}",
        factory = AdministrativeSettingsFeatureFactory.viewModelFactory(
            repository = SharedAdministrativeSettingsAdapter(
                sharedRepository = administrativeSettingsRepository,
                sharedContext = sharedAdministrativeContext,
            ),
            context = AdministrativeSettingsContext(
                profileId = session.profile.id,
                serverIdentity = session.profile.serverIdentity,
                actorId = session.identity.namespace.userId,
                locale = administrativeLocale,
                capabilities = administrativeCapabilities,
            ),
            sideEffects = AdministrativeSettingsSideEffects(onSessionUnauthorized),
        ),
    )
    val administrativeStates by administrativeViewModel.states.collectAsStateWithLifecycle()
    val meEmailAndKindleRoute = remember { AdministrativeSettingsRoute.EmailKindle(EmailKindleTab.Kindle) }
    val meRootVisible = selectedTab == TabId.Me && meBackStack.lastOrNull() == MeRoot
    LaunchedEffect(administrativeViewModel, meRootVisible) {
        if (meRootVisible) {
            administrativeViewModel.load(meEmailAndKindleRoute)
            administrativeViewModel.load(AdministrativeSettingsRoute.KindleQueue)
        }
    }
    val kindleSettings = administrativeStates[meEmailAndKindleRoute]?.snapshot as? KindleSettings
    val kindleQueueSnapshot = administrativeStates[AdministrativeSettingsRoute.KindleQueue]?.snapshot as? KindleQueueSnapshot
    val administrativeSystemActions = rememberAdministrativeSettingsSystemActions()
    val currentBackStack = when (selectedTab) {
        TabId.Home -> homeBackStack
        TabId.Library -> libraryBackStack
        TabId.Shelves -> shelvesBackStack
        TabId.Me -> meBackStack
    }
    // NavDisplay owns full pages only. Settings sit above their actual caller, including
    // when a book operation routes directly to Kindle from a different tab.
    val sheetRoutes = if (selectedTab == TabId.Me) {
        meBackStack.takeLastWhile { it is MeRoute || it is AdministrativeSettingsRoute }
    } else emptyList()
    val pageBackStack = if (sheetRoutes.isEmpty()) currentBackStack else meBackStack.dropLast(sheetRoutes.size)
    val bookDisplayStore = com.ermao.library.features.content.rememberBookDisplayStore(contentContext.namespace)
    val libraryViewModel: LibraryViewModel = viewModel(
        key = "library-$contentKey",
        factory = LibraryViewModel.factory(contentRepository, contentContext, bookDisplayStore, onSessionUnauthorized),
    )
    val libraryState by libraryViewModel.uiState.collectAsState()
    LaunchedEffect(catalog.revision, catalog.offline, libraryViewModel) {
        if (catalog.revision != 0L || catalog.offline) libraryViewModel.refreshCatalog()
    }
    val openBook: (String) -> Unit = { bookId ->
        val route = BookDetailRoute(bookId)
        val existing = libraryBackStack.indexOf(route)
        if (existing >= 0) {
            while (libraryBackStack.lastIndex > existing) libraryBackStack.removeLastOrNull()
        } else if (libraryBackStack.lastOrNull() is BookDetailRoute) {
            libraryBackStack[libraryBackStack.lastIndex] = route
        } else libraryBackStack.add(route)
    }
    val libraryContent: @Composable (Modifier) -> Unit = { libraryModifier ->
        LibraryScreen(
            state = libraryState,
            repository = contentRepository,
            context = contentContext,
            onSelectLibrary = libraryViewModel::selectLibrary,
            onQueryChanged = libraryViewModel::updateQuery,
            onClearQuery = libraryViewModel::clearQuery,
            onSelectSort = libraryViewModel::selectSort,
            onSelectViewMode = libraryViewModel::selectViewMode,
            onApplyFilter = libraryViewModel::applyFilter,
            onDownloadedOnly = libraryViewModel::downloadedOnly,
            onOpenWork = openBook,
            onOpenFacet = { kind, id ->
                val route = FacetRoute(kind.name, id)
                val existingIndex = libraryBackStack.indexOf(route)
                if (existingIndex >= 0) {
                    while (libraryBackStack.lastIndex > existingIndex) libraryBackStack.removeLastOrNull()
                } else {
                    libraryBackStack.add(route)
                }
            },
            onRetry = { offline.refresh(); libraryViewModel.retry() },
            onLoadNextPage = libraryViewModel::loadNextPage,
            onScrollAnchorChanged = libraryViewModel::updateScrollAnchor,
            modifier = libraryModifier,
        )
    }
    fun openAudio(
        resourceId: String,
        title: String,
        coverUrl: String,
        unit: ReadingUnit? = null,
        downloadedAsset: String? = null,
    ) {
        audioLaunch?.cancel()
        audioLaunch = launchScope.launch {
            val position = unit?.startMillis ?: 0L.takeIf { unit?.unitType.equals("track", true) }
            if (!localAudio(resourceId, downloadedAsset ?: unit?.assetId, position)) {
                if (catalog.offline) {
                    unavailableNotice++
                    offline.refresh()
                    return@launch
                }
                if (downloadedAsset != null) {
                    meBackStack.add(ReaderUnavailableRoute(resourceId, "audio"))
                    return@launch
                }
                audioRuntime.launchRemote(
                    profile = session.profile,
                    namespace = ReaderSyncNamespace(
                        session.identity.namespace.serverIdentity,
                        session.identity.namespace.userId,
                        session.identity.namespace.authorizationVersion,
                    ),
                    resourceId = resourceId, chapterId = unit?.id, titleHint = title,
                    artworkUri = coverUrl.takeIf(String::isNotBlank), bootstrapGateway = audioBootstrapGateway,
                    mediaTransport = audioMediaTransport,
                )
            }
            dispatchAudioChrome(
                event = AudioChromeEvent.RequestNowPlaying, hasSessionOverride = true,
                playbackStageOverride = AudioPlaybackStage.Preparing,
            )
        }
    }
    val navigationItems = MobileNavigation.orderedRootTabs.map { it.presentation }
    androidx.compose.runtime.CompositionLocalProvider(
        com.ermao.library.features.content.ui.LocalOfflineCatalog provides catalog,
    ) {
    com.ermao.library.features.workmanagement.BookManagementHost(
        repository = workManagementRepository, context = contentContext,
        loadTagOptions = remember(contentRepository, contentContext) { { query -> contentRepository.loadTagOptions(contentContext, query) } },
        canManage = session.authorization.canManageSystem,
        onUnauthorized = onSessionUnauthorized, onRefreshAuthorization = onRefreshSession,
        onChanged = { change ->
            contentRepository.invalidate(contentContext.namespace)
            libraryViewModel.refreshAfterManagement()
            if (change.deleted && change.resourceId == null) {
                listOf(homeBackStack, libraryBackStack, shelvesBackStack, meBackStack).forEach { stack ->
                    val index = stack.indexOfFirst { it is BookDetailRoute && it.bookId == change.bookId }
                    if (index >= 0) while (stack.size > index) stack.removeLastOrNull()
                }
                downloadActionsViewModel.removeBook(change.bookId)
            }
        },
        onOpenKindleSettings = { selectedTabValue = TabId.Me.stableValue; openSettings(AdministrativeSettingsRoute.EmailKindle(EmailKindleTab.Kindle)) },
        onOpenKindleQueue = { selectedTabValue = TabId.Me.stableValue; openSettings(AdministrativeSettingsRoute.KindleQueue) },
    ) {
    WarmPageNavigationSuite(
        items = navigationItems,
        selected = selectedTab,
        onSelect = { tab ->
            if (tab == selectedTab) {
                while (currentBackStack.size > 1) currentBackStack.removeLastOrNull()
            } else {
                selectedTabValue = tab.stableValue
            }
        },
        modifier = modifier,
        showNavigationChrome = selectedTab != TabId.Me || pageBackStack.lastOrNull() == MeRoot,
        bottomAccessory = {
            Column {
                if (catalog.positionConflict != null || (catalog.progressFailed && !catalog.offline)) {
                    OfflineReadingNotice(offline, catalog.positionConflict)
                } else if (catalog.offline || catalog.server == ServerReachability.SyncFailed) {
                    val theme = WarmPageThemeValues
                    Text(
                        text = stringResource(when {
                            unavailableNotice > 0 -> R.string.offline_missing
                            catalog.pendingMemberships > 0 -> R.string.offline_shelves_waiting
                            catalog.offline -> R.string.offline_banner
                            else -> R.string.offline_sync_problem
                        }),
                        color = theme.colors.textSecondary, style = theme.typography.label,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().testTag("offline-status")
                            .clickable(
                                role = androidx.compose.ui.semantics.Role.Button,
                                onClickLabel = stringResource(R.string.offline_reconnect),
                                onClick = offline::refresh,
                            )
                            .padding(horizontal = theme.spacing.two, vertical = theme.spacing.one),
                    )
                }
                val book: com.ermao.library.features.reader.ReadAloud? = speech
                if (book != null) {
                    SpeechMiniPlayer(book)
                } else if (audioMiniPlayerVisible) {
                    AudioMiniPlayer(
                        snapshot = audioSnapshot,
                        repository = contentRepository,
                        context = contentContext,
                        onOpen = {
                            dispatchAudioChrome(AudioChromeEvent.RequestNowPlaying)
                        },
                        onPlayPause = {
                            if (audioSnapshot.phase == AndroidAudioPhase.Playing) {
                                dispatchAudioChrome(AudioChromeEvent.PauseFromMini)
                                audioRuntime.pause()
                            } else {
                                audioRuntime.play()
                            }
                        },
                    )
                }
            }
        },
    ) {
        NavDisplay(
                    backStack = pageBackStack,
                    onBack = { popShellDestination(currentBackStack) },
                    entryProvider = entryProvider {
                entry<HomeRoot> {
                    val homeViewModel: HomeViewModel = viewModel(
                        key = "home-$contentKey",
                        factory = HomeViewModel.factory(contentRepository, contentContext, appContext, onSessionUnauthorized),
                    )
                    val managementRevision = com.ermao.library.features.workmanagement.managementRevision()
                    val managementChange = com.ermao.library.features.workmanagement.managementChange()
                    LaunchedEffect(managementRevision) {
                        if (managementRevision > 0 && managementChange != null) {
                            homeViewModel.refreshAfterManagement(managementChange.bookId, managementChange.readingStatusChanged)
                        }
                    }
                    LaunchedEffect(catalog.revision, catalog.server) {
                        if (catalog.revision != 0L || catalog.offline) homeViewModel.refresh()
                    }
                    val homeState by homeViewModel.uiState.collectAsState()
                    HomeScreen(
                        state = homeState,
                        repository = contentRepository,
                        context = contentContext,
                        onOpenBook = { bookId ->
                            val route = BookDetailRoute(bookId)
                            if (homeBackStack.lastOrNull() != route) homeBackStack.add(route)
                        },
                        onContinueReading = { item ->
                            continueReading(
                                item = item,
                                openBook = { bookId ->
                                    val route = BookDetailRoute(bookId)
                                    if (homeBackStack.lastOrNull() != route) homeBackStack.add(route)
                                },
                                openReader = { resourceId ->
                                    openReading(resourceId) {
                                        appContext.startActivity(
                                            ReaderActivity.createServerIntent(appContext, session.profile.id, resourceId),
                                        )
                                    }
                                },
                                openAudio = { resourceId, title, coverUrl ->
                                    openAudio(resourceId, title, coverUrl)
                                },
                            )
                        },
                        onOpenLibrary = { selectedTabValue = TabId.Library.stableValue },
                        onRetry = { offline.refresh(); homeViewModel.retry() },
                        onRefresh = { offline.refresh(); homeViewModel.refresh() },
                    )
                }
                entry<LibraryRoot> {
                    libraryContent(Modifier.fillMaxSize())
                }
                entry<ShelvesRoot> {
                    com.ermao.library.features.shelves.ShelfCatalogRoute(
                        repository = shelfCatalogRepository, contentRepository = contentRepository, context = contentContext,
                        membershipRevision = shelfMembershipRevision + catalog.revision,
                        onRefreshCatalog = offline::refresh,
                        onUnauthorized = onSessionUnauthorized, onBack = {},
                        onOpenShelf = { id -> shelvesBackStack.add(ShelfDetailRoute(id)) },
                        onOpenBook = { id -> shelvesBackStack.add(BookDetailRoute(id)) },
                    )
                }
                entry<ShelfDetailRoute> { route ->
                    com.ermao.library.features.shelves.ShelfCatalogRoute(
                        repository = shelfCatalogRepository, contentRepository = contentRepository, context = contentContext,
                        membershipRevision = shelfMembershipRevision + catalog.revision,
                        onRefreshCatalog = offline::refresh,
                        shelfId = route.shelfId, onUnauthorized = onSessionUnauthorized,
                        onBack = { shelvesBackStack.removeLastOrNull() },
                        onOpenShelf = { id ->
                            val target = ShelfDetailRoute(id)
                            if (shelvesBackStack.lastOrNull() != target) shelvesBackStack.add(target)
                        },
                        onOpenBook = { id ->
                            val target = BookDetailRoute(id)
                            if (shelvesBackStack.lastOrNull() != target) shelvesBackStack.add(target)
                        },
                    )
                }
                entry<MeRoot> {
                    MeRootScreen(
                        state = meRootState,
                        offline = catalog.offline,
                        onSync = offline::syncNow,
                        onLogout = meViewModel::logout,
                        isLoggingOut = meSecurityState.isSaving,
                        onOpenProfile = { openSettings(MeRoute.Profile) },
                        onOpenSecurity = { openSettings(MeRoute.Security) },
                        onOpenLanguage = { openSettings(MeRoute.Language) },
                        onOpenAbout = { openSettings(MeRoute.About) },
                        onOpenDownloads = { meBackStack.add(DownloadsCenterRoute) },
                        downloadStatus = downloadRecordsByResource.size.takeIf { it > 0 }?.toString(),
                        appVersion = BuildConfig.VERSION_NAME,
                        kindleConfigured = !kindleSettings?.recipient.isNullOrBlank(),
                        failedKindleTaskCount = kindleQueueSnapshot?.tasks?.count { it.status == QueueStatus.Failed } ?: 0,
                        isAdmin = session.authorization.isAdmin,
                        canManageSystem = session.authorization.canManageSystem,
                        onOpenEmailAndKindle = {
                            openSettings(meEmailAndKindleRoute)
                        },
                        onOpenKindleQueue = { openSettings(AdministrativeSettingsRoute.KindleQueue) },
                        onOpenUsers = { openSettings(AdministrativeSettingsRoute.Users) },
                        onOpenOpds = { openSettings(AdministrativeSettingsRoute.Opds) },
                        onOpenSmtp = { openSettings(AdministrativeSettingsRoute.EmailKindle(EmailKindleTab.Smtp)) },
                        onOpenLogs = { openSettings(AdministrativeSettingsRoute.Logs) },
                        onRetry = meViewModel::retryLoad,
                        modifier = Modifier.testTag("tab-me"),
                    )
                }
                entry<DownloadsCenterRoute> {
                    val downloadsViewModel: DownloadCenterViewModel = viewModel(
                        key = "downloads-$contentKey",
                        factory = DownloadCenterViewModel.factory(downloadCatalog, downloadNamespace) { record ->
                            downloadFiles.hasLocalArtifact(record.localReference, record.expectedBytes)
                        },
                    )
                    val downloadsState by downloadsViewModel.uiState.collectAsStateWithLifecycle()
                    DownloadCenterScreen(
                        state = downloadsState,
                        onBack = { meBackStack.removeLastOrNull() },
                        onQueryChanged = downloadsViewModel::updateQuery,
                        onClearQuery = downloadsViewModel::clearQuery,
                        onOpenBook = { bookId -> meBackStack.add(DownloadedBookRoute(bookId)) },
                        onRetry = downloadsViewModel::retry,
                        downloadMode = catalog.downloadMode,
                        onSetDownloadMode = { offline.setDownloadMode(contentContext.namespace, it) },
                        onOpenStorage = { meBackStack.add(OfflineStorageRoute) },
                        cover = { book ->
                            ContentCover(book.bookId, book.title, book.coverUrl, contentRepository, contentContext, CoverRole.Compact)
                        },
                    )
                }
                entry<OfflineStorageRoute> {
                    StorageScreen(
                        onBack = { meBackStack.removeLastOrNull() },
                        load = {
                            offline.storage(
                                contentContext.namespace, downloadActionsViewModel.fileUsage(),
                                AndroidCoverCache.storedBytes(appContext, contentContext),
                            )
                        },
                        clear = { kind ->
                            offline.clearCache(contentContext.namespace, kind)
                            if (kind == OfflineCache.Covers) AndroidCoverCache.clearNamespace(appContext, contentContext)
                        },
                        remove = downloadActionsViewModel::removeStored,
                    )
                }
                entry<DownloadedBookRoute> { route ->
                    val downloadedBookViewModel: DownloadedBookViewModel = viewModel(
                        key = "downloaded-book-$contentKey-${route.bookId}",
                        factory = DownloadedBookViewModel.factory(downloadCatalog, downloadNamespace, route.bookId) { record ->
                            downloadFiles.hasLocalArtifact(record.localReference, record.expectedBytes)
                        },
                    )
                    val downloadedBookState by downloadedBookViewModel.uiState.collectAsStateWithLifecycle()
                    DownloadedBookScreen(
                        state = downloadedBookState,
                        cover = { book ->
                            ContentCover(book.bookId, book.title, book.coverUrl, contentRepository, contentContext, CoverRole.Hero)
                        },
                        onRetry = downloadedBookViewModel::retry,
                        onAction = downloadActionsViewModel::executeCatalogAction,
                        onBack = { meBackStack.removeLastOrNull() },
                        onOpenResource = { record ->
                            if (record.readerType.equals("audio", ignoreCase = true)) {
                                openAudio(record.resourceId, record.bookTitle, record.coverUrl, downloadedAsset = record.assetId)
                            } else if (ReaderFormatSupport.canReadOriginal(record.readerType, record.format)) {
                                appContext.startActivity(
                                    ReaderActivity.createManagedDownloadIntent(
                                        context = appContext,
                                        profileId = session.profile.id,
                                        bookId = record.bookId,
                                        resourceId = record.resourceId,
                                        assetId = record.assetId,
                                        displayTitle = record.resourceTitle,
                                        localReference = checkNotNull(record.localReference),
                                        sourceFormat = record.format,
                                    ),
                                )
                            } else {
                                meBackStack.add(ReaderUnavailableRoute(record.resourceId, record.readerType))
                            }
                        },
                    )
                }
                entry<ReaderUnavailableRoute> { route ->
                    ReaderUnavailableScreen(
                        isRemoteStream = route.accessKind.equals("pdf", true) || route.accessKind.equals("comic", true),
                        onBack = { meBackStack.removeLastOrNull() },
                    )
                }
                entry<BookDetailRoute> { route ->
                    BoxWithConstraints {
                        val showMaster = selectedTab == TabId.Library &&
                            maxWidth >= WarmPageThemeValues.components.page.expandedBreakpoint
                        Row(Modifier.fillMaxSize()) {
                            if (showMaster) libraryContent(Modifier.weight(0.44f))
                            Box(Modifier.weight(if (showMaster) 0.56f else 1f).fillMaxSize()) {
                                BookContentNavigation(
                                    sourceTab = selectedTab,
                                    bookId = route.bookId, repository = contentRepository, shelfRepository = shelfRepository,
                                    context = contentContext, managementRepository = workManagementRepository,
                                    downloads = downloadActionsViewModel, canManageSystem = session.authorization.canManageSystem,
                                    onBack = { popShellDestination(currentBackStack) }, onUnauthorized = onSessionUnauthorized,
                                    onViewShelves = onViewShelves,
                                    onShelfEditFinished = { shelfMembershipRevision++ },
                                    onOpenFacet = { kind, id -> currentBackStack.add(FacetRoute(kind.name, id)) },
                                    onOpenResource = { resource ->
                                        if (resource.readerType.equals("audio", ignoreCase = true)) {
                                            openAudio(resource.id, resource.title, resource.coverUrl)
                                        } else {
                                            openReading(resource.id) {
                                                openResource(appContext, session.profile.id, resource) { currentBackStack.add(it) }
                                            }
                                        }
                                    },
                                    onListen = { resource ->
                                        openReading(resource.id) {
                                            openResource(appContext, session.profile.id, resource, mode = ReaderLaunchMode.Listen) {
                                                currentBackStack.add(it)
                                            }
                                        }
                                    },
                                    onOpenReadingUnit = { resource, unit ->
                                        if (resource.readerType.equals("audio", ignoreCase = true)) {
                                            openAudio(resource.id, resource.title, resource.coverUrl, unit)
                                        } else {
                                            openReading(resource.id) {
                                                openResource(appContext, session.profile.id, resource, unit) { currentBackStack.add(it) }
                                            }
                                        }
                                    },
                                    onOpenDownload = { record ->
                                        openDownloadedResource(appContext, session.profile.id, record) { currentBackStack.add(it) }
                                    },
                                )
                            }
                        }
                    }
                }
                entry<FacetRoute> { route ->
                    val kind = LibraryScope.entries.firstOrNull { it.name == route.kind } ?: LibraryScope.Series
                    val facetViewModel: FacetViewModel = viewModel(
                        key = "facet-$contentKey-${route.kind}-${route.facetId}",
                        factory = FacetViewModel.factory(contentRepository, contentContext, kind, route.facetId, onSessionUnauthorized),
                    )
                    val managementRevision = com.ermao.library.features.workmanagement.managementRevision()
                    LaunchedEffect(managementRevision, catalog.revision) {
                        if (managementRevision > 0 || catalog.revision > 0) facetViewModel.refreshAfterManagement()
                    }
                    val facetState by facetViewModel.uiState.collectAsState()
                    FacetScreen(
                        kind = kind,
                        state = facetState,
                        repository = contentRepository,
                        context = contentContext,
                        onBack = { popShellDestination(currentBackStack) },
                        onOpenWork = { bookId ->
                            val route = BookDetailRoute(bookId)
                            val existingIndex = currentBackStack.indexOf(route)
                            if (existingIndex >= 0) {
                                while (currentBackStack.lastIndex > existingIndex) currentBackStack.removeLastOrNull()
                            } else {
                                currentBackStack.add(route)
                            }
                        },
                        onRetry = { offline.refresh(); facetViewModel.retry() },
                        onLoadNextPage = facetViewModel::loadNextPage,
                    )
                }
                    },
                )
        sheetRoutes.filterIsInstance<MeRoute>().forEach { route ->
            val close: () -> Unit = {
                if (meBackStack.lastOrNull() == route) meBackStack.removeLastOrNull()
            }
            when (route) {
                MeRoute.Root -> Unit
                MeRoute.Profile -> {
                    meRootState.account?.let { account ->
                        ProfileScreen(
                            state = meProfileState,
                            account = account,
                            avatarBytes = meRootState.avatarBytes,
                            onBack = close,
                            onDisplayNameChanged = meViewModel::updateDisplayName,
                            onAvatarReady = meViewModel::stageAvatar,
                            onSaveName = meViewModel::saveName,
                            onUploadAvatar = meViewModel::uploadAvatar,
                            onDeleteAvatar = meViewModel::deleteAvatar,
                        )
                    }
                }
                MeRoute.Security -> {
                    SecurityScreen(
                        state = meSecurityState,
                        onBack = close,
                        onAccountChanged = meViewModel::updateAccount,
                        onAccountCurrentPasswordChanged = meViewModel::updateAccountCurrentPassword,
                        onCurrentPasswordChanged = meViewModel::updateSecurityCurrentPassword,
                        onNewPasswordChanged = meViewModel::updateNewPassword,
                        onPasswordConfirmationChanged = meViewModel::updatePasswordConfirmation,
                        onSaveAccount = meViewModel::saveAccount,
                        onSavePassword = meViewModel::savePassword,
                    )
                }
                MeRoute.Language -> {
                    LanguageScreen(
                        selected = meRootState.locale,
                        onBack = close,
                        onSelect = { meViewModel.selectLocale(it, localeController::apply) },
                    )
                }
                MeRoute.About -> {
                    AboutScreen(
                        state = meAboutState,
                        onBack = close,
                        onRetry = meViewModel::loadAbout,
                    )
                }
            }
        }
        val administrativeRoutes = sheetRoutes.filterIsInstance<AdministrativeSettingsRoute>()
        if (administrativeRoutes.isNotEmpty()) {
            AdministrativeDestination(
                administrativeRoutes, administrativeViewModel, administrativeLocale,
                administrativeCapabilities, administrativeSystemActions, meBackStack,
                kindleCover = { task ->
                    com.ermao.library.features.content.ui.ContentCover(
                        task.id, task.title, com.ermao.library.shared.modules.library.bookCoverRequestPath(task.bookId).orEmpty(),
                        contentRepository, contentContext, com.ermao.library.features.content.ui.CoverRole.Compact,
                    )
                },
            )
        }
        AudioNowPlayingDialog(
            visible = audioNowPlayingVisible,
            snapshot = audioSnapshot,
            runtime = audioRuntime,
            repository = contentRepository,
            context = contentContext,
            onDismiss = {
                dispatchAudioChrome(AudioChromeEvent.DismissNowPlaying)
            },
        )
    }
}
}
}

private fun openResource(
    context: android.content.Context,
    profileId: String,
    resource: ResourceContent,
    unit: com.ermao.library.shared.modules.library.domain.ReadingUnit? = null,
    mode: ReaderLaunchMode = ReaderLaunchMode.Read,
    onUnavailable: (ReaderUnavailableRoute) -> Unit,
) {
    if (ReaderFormatSupport.deliveryMode(resource.readerType, resource.format) != ReaderDeliveryMode.Unsupported) {
        context.startActivity(ReaderActivity.createServerIntent(context, profileId, resource.id,
            unit?.let { com.ermao.library.shared.modules.reader.readingUnitLaunchTarget(resource.readerType, it.href, it.metadata.pageNumber, it.metadata.navigationKey) }, mode))
    } else {
        onUnavailable(ReaderUnavailableRoute(resource.id, resource.readerType))
    }
}

private fun openDownloadedResource(
    context: android.content.Context,
    profileId: String,
    record: com.ermao.library.features.downloads.model.AndroidDownloadRecord,
    onUnavailable: (ReaderUnavailableRoute) -> Unit,
) {
    val localReference = record.localReference
    if (!record.isReadable || localReference.isNullOrBlank()) return
    if (ReaderFormatSupport.canReadOriginal(record.readerType, record.format)) {
        context.startActivity(
            ReaderActivity.createManagedDownloadIntent(
                context = context,
                profileId = profileId,
                bookId = record.bookId,
                resourceId = record.resourceId,
                assetId = record.assetId,
                displayTitle = record.resourceTitle,
                localReference = localReference,
                sourceFormat = record.format,
            ),
        )
    } else {
        onUnavailable(ReaderUnavailableRoute(record.resourceId, record.readerType))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderUnavailableScreen(
    isRemoteStream: Boolean,
    onBack: () -> Unit,
) {
    val theme = WarmPageThemeValues
    Scaffold(
        containerColor = theme.colors.canvas,
        topBar = {
            androidx.compose.material3.TopAppBar(
                title = { Text(stringResource(R.string.reader_not_implemented_title)) },
                navigationIcon = {
                    androidx.compose.material3.IconButton(onClick = onBack) {
                        androidx.compose.material3.Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            stringResource(R.string.navigate_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = theme.colors.canvas),
            )
        },
    ) { padding ->
        ContentAreaMessage(
            title = stringResource(R.string.reader_not_implemented_title),
            message = stringResource(
                if (isRemoteStream) R.string.work_reader_renderer_pending else R.string.reader_not_implemented_message,
            ),
            modifier = Modifier.padding(padding),
        )
    }
}

@Composable
private fun AdministrativeDestination(
    routes: List<AdministrativeSettingsRoute>,
    viewModel: AdministrativeSettingsViewModel,
    locale: AdministrativeLocale,
    capabilities: Set<AdministrativeCapability>,
    systemActions: AdministrativeSettingsSystemActions,
    backStack: MutableList<NavKey>,
    kindleCover: @Composable (com.ermao.library.features.administrativesettings.KindleTask) -> Unit = { com.ermao.library.ui.components.ContentListCoverPlaceholder() },
) {
    AdministrativeSettingsDestination(
        routes = routes,
        viewModel = viewModel,
        locale = locale,
        capabilities = capabilities,
        systemActions = systemActions,
        kindleCover = kindleCover,
        onNavigate = { destination ->
            if (backStack.lastOrNull() != destination) backStack.add(destination)
        },
        onReplace = { destination ->
            backStack.removeLastOrNull()
            backStack.add(destination)
        },
        onBack = { if (backStack.lastOrNull() == routes.last()) backStack.removeLastOrNull() },
    )
}

@Composable
private fun EmptyTabRoot(tab: TabId) {
    val presentation = tab.presentation
    WarmPageScaffold(
        role = WarmPageTopBarRole.Root,
        title = stringResource(presentation.labelResource),
    ) { contentPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .testTag("tab-${tab.stableValue}"),
        )
    }
}

@Composable
internal fun SpeechMiniPlayer(book: com.ermao.library.features.reader.ReadAloud) {
    val display by book.display.collectAsStateWithLifecycle()
    val playing = display.state.playbackState == com.ermao.library.shared.modules.tts.TtsPlaybackState.Playing
    com.ermao.library.features.audio.ui.MediaMiniPlayer(
        title = book.title,
        chapter = listOfNotNull(display.chapter ?: stringResource(R.string.reader_tts_title),
            java.text.NumberFormat.getPercentInstance().format(display.progress).takeIf { display.hasSpokenPosition })
            .joinToString(" · "),
        status = stringResource(if (playing) R.string.reader_tts_playing else R.string.reader_tts_paused),
        progress = display.progress.toFloat(),
        playing = playing,
        playPauseEnabled = true,
        onOpen = book::showReader,
        onPlayPause = { if (playing) book.pause() else book.resume() },
        onStop = book::stop,
    ) {
        androidx.compose.material3.Icon(
            androidx.compose.material.icons.Icons.Filled.Headphones, null,
        )
    }
}
