package com.ermao.library

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ermao.library.bootstrap.ErmaoLibraryRoot
import com.ermao.library.bootstrap.LoginFormState
import com.ermao.library.bootstrap.MainActions
import com.ermao.library.bootstrap.MainUiState
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.features.auth.MobileAccessActions
import com.ermao.library.features.auth.MobileAccessState
import com.ermao.library.features.auth.scanPhoto
import com.ermao.library.features.shell.MainShell
import com.ermao.library.shared.createAndroidContentRepository
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.auth.domain.Authorization
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.auth.domain.SessionIdentity
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerConnectionDraft
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode
import com.ermao.library.shared.createAndroidPersonalSettingsRepository
import com.ermao.library.shared.createAndroidAdministrativeSettingsRepository
import com.ermao.library.features.me.platform.AndroidXAppLocaleController
import com.ermao.library.ui.theme.WarmPageTheme
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ermao.library.shared.modules.library.BookContentsPage
import com.ermao.library.shared.modules.library.BookContentsQuery
import com.ermao.library.shared.modules.library.BookContentEntry
import com.ermao.library.shared.modules.library.BookDetailQuery
import com.ermao.library.shared.modules.library.BooksQuery
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.ContentResult
import com.ermao.library.shared.modules.library.HomeSnapshot
import com.ermao.library.shared.modules.library.HomeSection
import com.ermao.library.shared.modules.library.LibraryPage
import com.ermao.library.shared.modules.library.domain.BookSummary
import com.ermao.library.shared.modules.library.domain.BookDetailSummary
import com.ermao.library.features.shelves.ui.ShelfCatalogScreen
import com.ermao.library.features.library.ui.LibraryScreen
import com.ermao.library.features.library.application.LibraryUiState
import com.ermao.library.features.library.application.ScopeUiState
import com.ermao.library.features.content.model.LibraryScope
import com.ermao.library.features.content.model.BookCard
import com.ermao.library.shared.modules.shelf.ShelfCatalogScope
import com.ermao.library.features.content.model.WorksFilters
import com.ermao.library.features.shelves.application.ShelfCatalogUiState
import com.ermao.library.features.shelves.application.ShelfLoadState
import com.ermao.library.shared.modules.shelf.ShelfCatalogEntry
import com.ermao.library.shared.modules.shelf.ShelfCatalogPage
import com.ermao.library.shared.modules.shelf.ShelfKind
import com.ermao.library.shared.modules.shelf.ShelfBookPreview

@RunWith(AndroidJUnit4::class)
class AndroidShellSmokeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun setupShowsSixCharacterHintWithoutIntroductoryCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = authenticatedSession().profile
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                ErmaoLibraryRoot(
                    state = MainUiState(session = AppSession.SetupRequired(profile)),
                    actions = noOpMainActions,
                    contentRepository = createAndroidContentRepository(context),
                )
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.setup_heading)).assertExists()
        composeRule.onNodeWithText("此账户将管理本服务器", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("This account will administer", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.setup_password_label)).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.setup_password_placeholder)).assertExists()
    }

    @Test
    fun authenticationStatesUseTheSameLoginFormAndSubmitAction() {
        val authenticated = authenticatedSession()
        val profile = authenticated.profile
        val states = listOf(
            AppSession.NoServer,
            AppSession.SignedOut(profile),
            AppSession.SessionExpired(profile, authenticated.identity),
            AppSession.LoginFailed(profile, "reader@example.com", "INVALID_CREDENTIALS"),
            AppSession.AccountDisabled(profile, "reader@example.com"),
            AppSession.Authenticating(profile),
        )
        val state = mutableStateOf(MainUiState(
            session = states.first(),
            loginForm = LoginFormState(profile.baseUrl.value, "reader@example.com", "password"),
        ))
        var submissions = 0
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                ErmaoLibraryRoot(
                    state = state.value,
                    actions = noOpMainActions.copy(onLoginEntry = { submissions++ }),
                    contentRepository = createAndroidContentRepository(context),
                )
            }
        }
        for (session in states) {
            composeRule.runOnIdle {
                state.value = state.value.copy(
                    session = session,
                    operationErrorCode = if (session is AppSession.AccountDisabled) "ACCOUNT_DISABLED" else null,
                    operationInProgress = session is AppSession.Authenticating,
                )
            }
            composeRule.onNodeWithTag("login-server-address").performScrollTo()
                .assertIsDisplayed().assertTextContains(profile.baseUrl.value)
            composeRule.onNodeWithText("reader@example.com").assertExists()
            composeRule.onAllNodesWithTag("login-entry-close").assertCountEquals(0)
            if (session is AppSession.AccountDisabled) {
                composeRule.onNodeWithText(context.getString(R.string.login_account_disabled_message))
                    .performScrollTo().assertIsDisplayed()
                composeRule.runOnIdle { state.value = state.value.copy(operationErrorCode = null) }
                composeRule.onNodeWithText(context.getString(R.string.login_account_disabled_message)).assertDoesNotExist()
            }
            val submit = composeRule.onNodeWithTag("login-submit").performScrollTo()
            if (session is AppSession.Authenticating) {
                submit.assertIsNotEnabled()
            } else {
                submit.assertIsEnabled().performClick()
            }
        }
        composeRule.runOnIdle { assertEquals(states.size - 1, submissions) }
    }

    @Test
    fun libraryFilterOpensOnlyFromOverflowAndPreservesDraftActions() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ErmaoLibraryApplication
        val session = authenticatedSession()
        val state = mutableStateOf(LibraryUiState())
        val applied = mutableStateOf(WorksFilters())
        var applications = 0
        var selectedSort: com.ermao.library.features.content.model.ContentSort? = null
        var selectedView: com.ermao.library.features.content.model.ContentViewMode? = null
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                LibraryScreen(
                    state = state.value,
                    repository = application.contentRepository,
                    context = ContentRequestContext(session.profile, session.identity.namespace),
                    onSelectLibrary = {}, onQueryChanged = {}, onClearQuery = {},
                    onSelectSort = { selectedSort = it }, onSelectViewMode = { selectedView = it },
                    onOpenFilter = { state.value = state.value.copy(filterDraft = applied.value) },
                    onUpdateFilterDraft = { state.value = state.value.copy(filterDraft = it) },
                    onRemoveReadingFilter = {},
                    onApplyFilter = {
                        applied.value = requireNotNull(state.value.filterDraft)
                        applications += 1
                        state.value = state.value.copy(filterDraft = null)
                    },
                    onDismissFilter = { state.value = state.value.copy(filterDraft = null) },
                    onOpenWork = {}, onOpenFacet = { _, _ -> }, onRetry = {}, onLoadNextPage = {},
                    onScrollAnchorChanged = { _, _ -> },
                )
            }
        }
        val filterLabel = application.getString(R.string.library_filter_action)
        val unreadLabel = application.getString(R.string.reading_unread)
        composeRule.onNodeWithTag("library-filter").assertDoesNotExist()
        composeRule.onNodeWithText(filterLabel).assertDoesNotExist()
        composeRule.onNodeWithTag("library-more").performClick()
        composeRule.onNodeWithText(filterLabel).performClick()
        composeRule.onNodeWithTag("library-filter-sheet").assertIsDisplayed()
        composeRule.onNodeWithText(filterLabel).assertDoesNotExist()
        composeRule.onNodeWithText(unreadLabel).performClick()
        composeRule.onNodeWithTag("library-filter-cancel").assertDoesNotExist()
        composeRule.onNodeWithTag("library-filter-clear").assertDoesNotExist()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(0, applications); assertEquals(WorksFilters(), applied.value) }
        composeRule.onNodeWithTag("library-more").performClick()
        composeRule.onNodeWithText(filterLabel).performClick()
        composeRule.onNodeWithText(unreadLabel).performClick()
        composeRule.onNodeWithTag("library-filter-apply").performClick()
        composeRule.runOnIdle {
            assertEquals(1, applications)
            assertEquals(com.ermao.library.features.content.model.ReadingFilter.Unread, applied.value.reading)
        }
        composeRule.onNodeWithTag("library-more").performClick()
        composeRule.onNodeWithText(filterLabel).performClick()
        composeRule.onNodeWithText(unreadLabel).performClick()
        composeRule.onNodeWithTag("library-filter-apply").performClick()
        composeRule.runOnIdle { assertEquals(2, applications); assertEquals(WorksFilters(), applied.value) }
        composeRule.onNodeWithTag("library-more").performClick()
        composeRule.onNodeWithText(application.getString(R.string.library_sort_action)).performClick()
        composeRule.onNodeWithText(application.getString(R.string.close_action)).assertDoesNotExist()
        composeRule.onNodeWithText(application.getString(R.string.library_sort_title)).performClick()
        composeRule.runOnIdle { assertEquals(com.ermao.library.features.content.model.ContentSort.Title, selectedSort) }
        composeRule.onNodeWithTag("library-more").performClick()
        composeRule.onNodeWithText(application.getString(R.string.library_view_action)).performClick()
        composeRule.onNodeWithText(application.getString(R.string.close_action)).assertDoesNotExist()
        composeRule.onNodeWithText(application.getString(R.string.library_view_list)).performClick()
        composeRule.runOnIdle { assertEquals(com.ermao.library.features.content.model.ContentViewMode.List, selectedView) }
    }

    @Test
    fun libraryCountTracksRealResultsAndTwoLineTitlesKeepAuthorsAligned() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ErmaoLibraryApplication
        val session = authenticatedSession()
        val longTitle = "A long title that spans more than two lines on a compact three-column book grid"
        val scope = mutableStateOf(ScopeUiState())
        composeRule.setContent {
            WarmPageTheme {
                LibraryScreen(
                    state = LibraryUiState(scopes = mapOf(LibraryScope.Books to scope.value)),
                    repository = CatalogNavigationRepository(application.contentRepository),
                    context = ContentRequestContext(session.profile, session.identity.namespace),
                    onSelectLibrary = {}, onQueryChanged = {}, onClearQuery = {},
                    onSelectSort = {}, onSelectViewMode = {}, onOpenFilter = {}, onUpdateFilterDraft = {},
                    onRemoveReadingFilter = {}, onApplyFilter = {}, onDismissFilter = {},
                    onOpenWork = {}, onOpenFacet = { _, _ -> }, onRetry = {}, onLoadNextPage = {},
                    onScrollAnchorChanged = { _, _ -> },
                )
            }
        }
        fun count(n: Int) = application.resources.getQuantityString(R.plurals.library_result_count_works, n, n)
        composeRule.onNodeWithText(count(0)).assertDoesNotExist()
        composeRule.runOnIdle {
            scope.value = ScopeUiState(
                works = listOf(
                    BookCard("a", longTitle, "Alpha", "", null),
                    BookCard("b", "Short", "Beta", "", null),
                    BookCard("c", "多语言的长书名也要与相邻作品的作者对齐", "作者", "", null),
                ),
                total = 71,
                isLoading = false,
            )
        }
        composeRule.onNodeWithText(count(71)).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(longTitle, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(2, layouts.single().lineCount)
        assertEquals(true, layouts.single().isLineEllipsized(1))
        fun authorTop(text: String) = composeRule.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertEquals(authorTop("Alpha"), authorTop("Beta"))
        assertEquals(authorTop("Alpha"), authorTop("作者"))
        composeRule.runOnIdle { scope.value = ScopeUiState(isLoading = false) }
        composeRule.onNodeWithText(count(0)).assertIsDisplayed()
    }

    @Test
    fun firstShelfActionSharesTheCreateSheetAndOnlyAppearsForAnEmptyCatalog() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ErmaoLibraryApplication
        val session = authenticatedSession()
        val empty = ShelfCatalogUiState(content = ShelfLoadState.Ready(emptyList(), null))
        val state = mutableStateOf(empty)
        composeRule.setContent {
            WarmPageTheme {
                ShelfCatalogScreen(
                    state = state.value, isRoot = true,
                    repository = CatalogNavigationRepository(application.contentRepository),
                    context = ContentRequestContext(session.profile, session.identity.namespace),
                    onSearch = {}, onScope = {}, onRefresh = {}, onLoadMore = {}, onBack = {},
                    onOpenShelf = {}, onOpenBook = {}, onCreate = { _, _ -> error("Cancellation must not create a shelf") },
                    onClearSaveError = {},
                )
            }
        }
        val prompt = composeRule.onNodeWithTag("shelves-first-create")
        prompt.assertIsDisplayed().performClick()
        composeRule.onNodeWithText(application.getString(R.string.cancel_action)).performClick()
        prompt.assertIsDisplayed()
        composeRule.runOnIdle { state.value = empty.copy(queries = mapOf(ShelfCatalogScope.All to "missing")) }
        prompt.assertDoesNotExist()
        composeRule.onNodeWithText(application.getString(R.string.shelves_no_results)).assertIsDisplayed()
        composeRule.runOnIdle { state.value = empty.copy(scope = ShelfCatalogScope.Collections) }
        prompt.assertDoesNotExist()
        composeRule.runOnIdle { state.value = ShelfCatalogUiState() }
        prompt.assertDoesNotExist()
    }

    @Test
    fun shelfRowsForwardEachBooksOwnIdentity() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ErmaoLibraryApplication
        val session = authenticatedSession()
        val opened = mutableListOf<String>()
        val shelf = ShelfCatalogEntry(
            "shelf-test", "Reading", null, ShelfKind.Static, 2,
            listOf("Alpha", "Beta").map { ShelfBookPreview(it, "Navigation $it", null, "", 0.0) },
            emptyList(), true,
        )
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                ShelfCatalogScreen(
                    state = ShelfCatalogUiState(content = ShelfLoadState.Ready(
                        listOf(shelf), ShelfCatalogPage(shelf, emptyList(), 1, 1),
                    )),
                    isRoot = false, repository = CatalogNavigationRepository(application.contentRepository),
                    context = ContentRequestContext(session.profile, session.identity.namespace),
                    onSearch = {}, onScope = {}, onRefresh = {}, onLoadMore = {}, onBack = {},
                    onOpenShelf = {}, onOpenBook = { opened.add(it) }, onCreate = { _, _ -> }, onClearSaveError = {},
                )
            }
        }
        composeRule.onNodeWithText("Navigation Alpha").performClick()
        composeRule.onNodeWithText("Navigation Beta").performClick()
        composeRule.runOnIdle { assertEquals(listOf("Alpha", "Beta"), opened) }
    }

    @Test
    fun differentBooksAndSourceTabsNeverReuseThePreviousBookDetail() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ErmaoLibraryApplication
        val repository = CatalogNavigationRepository(application.contentRepository)
        val backLabel = application.getString(R.string.navigate_back)
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                MainShell(
                    session = authenticatedSession(), contentRepository = repository,
                    personalSettingsRepository = createAndroidPersonalSettingsRepository(application),
                    administrativeSettingsRepository = createAndroidAdministrativeSettingsRepository(application),
                    workManagementRepository = application.workManagementRepository,
                    downloadCatalog = application.downloadCatalog, downloadFiles = application.downloadFiles,
                    sharedDownloadCatalog = application.sharedDownloadCatalog,
                    localeController = AndroidXAppLocaleController(), onSessionUnauthorized = {},
                    onRefreshSession = {}, onPurgeCurrentNamespace = {}, onLogout = {},
                )
            }
        }
        composeRule.onNodeWithTag("tab-select-library").performClick()
        listOf("Alpha", "Beta", "Alpha").forEach { name ->
            composeRule.onNodeWithText("Navigation $name").performClick()
            composeRule.onNode(hasText("Author $name") and hasAnyAncestor(hasTestTag("work-detail")))
                .assertIsDisplayed()
            composeRule.onNodeWithContentDescription(backLabel).performClick()
            composeRule.onNodeWithTag("library-works-grid").assertIsDisplayed()
        }
        composeRule.onNodeWithText("Navigation Beta").performClick()
        composeRule.onNodeWithTag("tab-select-home").performClick()
        composeRule.onNodeWithText("Navigation Alpha").performClick()
        composeRule.onNode(hasText("Author Alpha") and hasAnyAncestor(hasTestTag("work-detail"))).assertIsDisplayed()
        composeRule.onNodeWithTag("tab-select-library").performClick()
        composeRule.onNode(hasText("Author Beta") and hasAnyAncestor(hasTestTag("work-detail"))).assertIsDisplayed()
    }

    @Test
    fun signInKeepsAccountFieldsAndOnlyScanShortcut() {
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                ErmaoLibraryRoot(
                    state = MainUiState(session = AppSession.NoServer),
                    actions = noOpMainActions,
                    contentRepository = createAndroidContentRepository(InstrumentationRegistry.getInstrumentation().targetContext),
                )
            }
        }

        composeRule.onNodeWithTag("login-server-address").assertIsDisplayed()
        composeRule.onNodeWithTag("login-username").assertIsDisplayed()
        composeRule.onNodeWithTag("login-password").assertIsDisplayed()
        composeRule.onNodeWithTag("login-submit").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("login-scan").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("login-fnos").assertDoesNotExist()
        composeRule.onNodeWithTag("login-fnos-id").assertDoesNotExist()
        composeRule.onNodeWithTag("login-other-fnos").assertDoesNotExist()
        composeRule.onNodeWithTag("login-server-address").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("login-password").assertExists()
        composeRule.onAllNodesWithTag("login-entry-close").assertCountEquals(0)
    }

    @Test
    fun unreadablePhotoAndReadablePhotoWithoutCodeHaveDifferentResults() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("scan", ".png", context.cacheDir)
        val uri = Uri.fromFile(file)
        try {
            try {
                scanPhoto(context, uri)
                error("Empty file must not be treated as a readable photo")
            } catch (_: IOException) {
                // The photo picker displays the read failure separately.
            }
            val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.WHITE)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                assertEquals(null, scanPhoto(context, uri))
            } finally {
                bitmap.recycle()
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun loginNoticesReplaceOneAnotherWithoutVersionOrCredentialErrors() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val state = mutableStateOf(MainUiState(session = AppSession.NoServer))
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                ErmaoLibraryRoot(
                    state = state.value, actions = noOpMainActions,
                    contentRepository = createAndroidContentRepository(context),
                )
            }
        }
        for ((code, resource) in listOf(
            "FNOS_CONNECTION_FAILED" to R.string.mobile_fnos_missing,
            "FNOS_LOGIN_FAILED" to R.string.mobile_fnos_login_failed,
            "PAIR_EXPIRED" to R.string.mobile_pair_expired,
            "PAIR_REJECTED" to R.string.mobile_pair_rejected,
            "PAIR_SESSION_FAILED" to R.string.mobile_pair_session_failed,
            "LOGIN_SERVER_CHANGED" to R.string.mobile_login_server_changed,
            "LOGIN_USER_CHANGED" to R.string.mobile_identity_changed,
            "TLS_FAILURE" to R.string.mobile_tls_failure,
        )) {
            composeRule.runOnIdle { state.value = state.value.copy(mobileAccess = MobileAccessState(message = code)) }
            composeRule.onNodeWithText(context.getString(resource)).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.mobile_version_error)).assertDoesNotExist()
            composeRule.onNodeWithText(context.getString(R.string.login_invalid_credentials)).assertDoesNotExist()
            composeRule.runOnIdle { state.value = state.value.copy(mobileAccess = MobileAccessState()) }
            composeRule.onNodeWithText(context.getString(resource)).assertDoesNotExist()
        }
    }

    @Test
    fun pairingWaitShowsProgressAndCancelWithoutCode() {
        var cancelled = false
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                com.ermao.library.features.auth.LoginProgress(awaitingApproval = true) { cancelled = true }
            }
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeRule.onNodeWithTag("login-pair-wait").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.mobile_pair_wait)).assertIsDisplayed()
        composeRule.onNodeWithTag("login-pair-code").assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.cancel)).performClick()
        composeRule.runOnIdle { check(cancelled) }
    }

    @Test
    fun loginCheckKeepsVisibleIndeterminateFeedbackAndPreventsAnotherSubmission() {
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                ErmaoLibraryRoot(
                    state = MainUiState(
                        session = AppSession.CheckingServer(
                            ServerConnectionDraft("127.0.0.1", "http://127.0.0.1:3000"),
                        ),
                        loginForm = LoginFormState(
                            serverAddress = "http://127.0.0.1:3000",
                            account = "reader@example.com",
                            password = "password",
                        ),
                        operationInProgress = true,
                    ),
                    actions = noOpMainActions,
                    contentRepository = createAndroidContentRepository(
                        InstrumentationRegistry.getInstrumentation().targetContext,
                    ),
                )
            }
        }

        val loading = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.login_in_progress)
        composeRule.onNodeWithTag("login-submit").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            .assertContentDescriptionEquals(loading)
        composeRule.onNode(
            SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
                androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate,
            ),
            useUnmergedTree = true,
        ).assertIsDisplayed()
    }

    @Test
    fun startupServerProbeLeavesTheLoginFormUsable() {
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                ErmaoLibraryRoot(
                    state = MainUiState(
                        session = AppSession.CheckingServer(
                            ServerConnectionDraft("127.0.0.1", "http://127.0.0.1:3000"),
                        ),
                        loginForm = LoginFormState(
                            serverAddress = "http://127.0.0.1:3000",
                            account = "reader@example.com",
                            password = "password",
                        ),
                    ),
                    actions = noOpMainActions,
                    contentRepository = createAndroidContentRepository(
                        InstrumentationRegistry.getInstrumentation().targetContext,
                    ),
                )
            }
        }

        composeRule.onNodeWithTag("login-submit").performScrollTo().assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun authenticatedServerManagementReusesLoginEntryAndCanReturnToShell() {
        val session = authenticatedSession()
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                ErmaoLibraryRoot(
                    state = MainUiState(
                        session = session,
                        serverProfiles = listOf(session.profile.toSnapshot()),
                        loginProfileId = session.profile.id,
                        showServerCenter = true,
                    ),
                    actions = noOpMainActions,
                    contentRepository = createAndroidContentRepository(InstrumentationRegistry.getInstrumentation().targetContext),
                )
            }
        }

        composeRule.onNodeWithTag("login-server-address").assertIsDisplayed()
        composeRule.onNodeWithTag("login-switch-server").assertIsDisplayed()
        composeRule.onNodeWithTag("login-entry-close").assertIsDisplayed()
        composeRule.onNodeWithTag("login-delete-server").assertDoesNotExist()
        composeRule.onNodeWithTag("login-servers").performClick()
        composeRule.onNodeWithTag("login-delete-server").assertIsDisplayed()
    }

    @Test
    fun eachRootTabOwnsAVisibleNavigationDestination() {
        val application = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .applicationContext as ErmaoLibraryApplication
        composeRule.setContent {
            WarmPageTheme(darkTheme = false) {
                MainShell(
                    session = authenticatedSession(),
                    contentRepository = application.contentRepository,
                    personalSettingsRepository = createAndroidPersonalSettingsRepository(
                        InstrumentationRegistry.getInstrumentation().targetContext,
                    ),
                    administrativeSettingsRepository = createAndroidAdministrativeSettingsRepository(
                        InstrumentationRegistry.getInstrumentation().targetContext,
                    ),
                    workManagementRepository = application.workManagementRepository,
                    downloadCatalog = application.downloadCatalog,
                    downloadFiles = application.downloadFiles,
                    sharedDownloadCatalog = application.sharedDownloadCatalog,
                    localeController = AndroidXAppLocaleController(),
                    onSessionUnauthorized = {},
                    onRefreshSession = {},
                    onPurgeCurrentNamespace = {},
                    onLogout = {},
                )
            }
        }

        composeRule.onNodeWithTag("tab-home").assertIsDisplayed()
        listOf(
            "library",
            "shelves",
            "me",
            "home",
        ).forEach { tab ->
            composeRule.onNodeWithTag("tab-select-$tab").performClick()
            composeRule.onNodeWithTag(if (tab == "shelves") "shelves-root" else "tab-$tab").assertIsDisplayed()
        }
    }

    @Test
    fun lightOnlyShellAndSupportedLocalesResolveFromResources() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val lightContext = context.withNightMode(Configuration.UI_MODE_NIGHT_NO)
        val darkContext = context.withNightMode(Configuration.UI_MODE_NIGHT_YES)
        val englishContext = context.withLocale(Locale.forLanguageTag("en-US"))
        val chineseContext = context.withLocale(Locale.forLanguageTag("zh-CN"))

        // The application shell is light-only under the shared visual contract.
        // Reader system-theme behavior is verified by ReaderPreferencesInstrumentedTest.
        val canvas = Color.parseColor(GeneratedDesignTokens.App.Canvas)
        assertEquals(
            canvas,
            ContextCompat.getColor(lightContext, R.color.window_background),
        )
        assertEquals(
            canvas,
            ContextCompat.getColor(darkContext, R.color.window_background),
        )
        assertEquals("Home", englishContext.getString(R.string.tab_home))
        assertEquals("首页", chineseContext.getString(R.string.tab_home))
    }
}

/** Only catalog reads are replaced; the real Shell and native detail stacks run unchanged. */
private class CatalogNavigationRepository(delegate: ContentRepository) : ContentRepository by delegate {
    private val books = listOf("Alpha", "Beta").map { BookSummary(it, "Navigation $it", "Author $it", "", 0.0) }

    override suspend fun loadHome(context: ContentRequestContext): ContentResult<HomeSnapshot> = ContentResult.Content(
        HomeSnapshot(HomeSection.Content(null), HomeSection.Content(emptyList()), HomeSection.Content(books)),
    )

    override suspend fun loadBooks(context: ContentRequestContext, query: BooksQuery): ContentResult<LibraryPage<BookSummary>> =
        ContentResult.Content(LibraryPage(books, 1, 24, books.size, 1))

    override suspend fun loadBookDetail(context: ContentRequestContext, query: BookDetailQuery): ContentResult<BookDetailSummary> {
        val book = books.single { it.id == query.bookId }
        return ContentResult.Content(BookDetailSummary(
            id = book.id, sourceNodeId = "node-${book.id}", title = book.title, author = book.author,
            description = null, tags = emptyList(), seriesName = null, seriesIndex = null,
            coverStatus = "MISSING", coverUrl = "", continueResourceId = null,
            continueResourceProgress = 0.0, completed = false, resources = emptyList(),
        ))
    }

    override suspend fun loadBookContents(context: ContentRequestContext, query: BookContentsQuery): ContentResult<BookContentsPage> {
        val node = BookContentEntry(
            sourceNodeId = "node-${query.bookId}", parentSourceNodeId = null,
            name = query.bookId, title = "Navigation ${query.bookId}", description = null,
            kind = "FOLDER", physicalKind = "DIRECTORY", sizeBytes = null,
            observedAt = "2026-08-27T00:00:00Z", hasChildren = false,
            resourceId = null, representativeResourceId = null, coverUrl = null,
        )
        return ContentResult.Content(BookContentsPage(
            query.bookId, node.sourceNodeId, null, node, emptyList(), null, emptyList(), emptyList(), 1, 100, 0, 1,
        ))
    }
}

private object TestMobileAccess : MobileAccessActions {
    override fun scanInvitation(text: String) = Unit
    override fun loginWithFnos(address: String) = Unit
    override fun cancelMobileLogin() = Unit
    override fun finishFnosWebLogin(address: String?, cookies: String?) = Unit
    override fun forgetFnos(address: String) = Unit
    override fun answerBinding(confirm: Boolean) = Unit
    override fun dismissMobileMessage() = Unit
}

private val noOpMainActions = MainActions(
    mobileAccess = TestMobileAccess,
    onOpenServerCenter = {},
    onCloseServerCenter = {},
    onLoginAccountChanged = {},
    onLoginPasswordChanged = {},
    onLoginServerAddressChanged = {},
    onLoginEntry = {},
    onSelectLoginServer = {},
    onDeleteLoginServer = {},
    onAcceptLoginUnsafeTls = {},
    onDismissOperationError = {},
    onSetupNameChanged = {},
    onSetupAccountChanged = {},
    onSetupPasswordChanged = {},
    onSetupConfirmationChanged = {},
    onSetup = {},
    onRetrySession = {},
    onRequireReauthentication = {},
    onRefreshSessionAwaiting = {},
    onPurgeCurrentNamespace = {},
    onLogoutAwaiting = {},
    onLogout = {},
)

private fun authenticatedSession(): AppSession.Authenticated {
    val parsed = ServerBaseUrl.parse("https://books.example.com")
    check(parsed is ServerBaseUrlParseResult.Valid)
    val profile = ServerProfile(
        id = "profile-test",
        displayName = "Home Library",
        baseUrl = parsed.baseUrl,
        serverIdentity = "server-test",
        isActive = true,
        tlsMode = TlsMode.SystemTrust,
    )
    val identity = SessionIdentity(
        userId = "user-test",
        account = "reader@example.com",
        displayName = "Reader",
        namespace = PrivateDataNamespace("server-test", "user-test", 1),
    )
    return AppSession.Authenticated(
        profile,
        identity,
        Authorization(false, false, true, emptySet(), false, 1),
    )
}

private fun Context.withLocale(locale: Locale): Context = createConfigurationContext(
    Configuration(resources.configuration).apply { setLocale(locale) },
)

private fun ServerProfile.toSnapshot() = com.ermao.library.shared.modules.servers.domain.ServerProfileSnapshot(
    id = id,
    displayName = displayName,
    baseUrl = baseUrl.value,
    serverIdentity = serverIdentity,
    isActive = isActive,
    tlsMode = tlsMode,
)

private fun Context.withNightMode(nightMode: Int): Context = createConfigurationContext(
    Configuration(resources.configuration).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
    },
)
