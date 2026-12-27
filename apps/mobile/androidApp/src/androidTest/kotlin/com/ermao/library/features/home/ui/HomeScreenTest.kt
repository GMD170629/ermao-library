package com.ermao.library.features.home.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ermao.library.R
import com.ermao.library.features.content.BookIdentityTitle
import com.ermao.library.features.content.model.ContinueReadingCard
import com.ermao.library.features.content.model.HomeContent
import com.ermao.library.features.content.model.BookCard
import com.ermao.library.features.content.ui.BookGridItem
import com.ermao.library.features.home.application.HomeUiState
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.library.AuthenticatedCover
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.ContentResult
import com.ermao.library.shared.modules.library.FacetPage
import com.ermao.library.shared.modules.library.FacetQuery
import com.ermao.library.shared.modules.library.GroupingQuery
import com.ermao.library.shared.modules.library.GroupingSummary
import com.ermao.library.shared.modules.library.HomeSnapshot
import com.ermao.library.shared.modules.library.LibraryPage
import com.ermao.library.shared.modules.library.BooksQuery
import com.ermao.library.shared.modules.library.BookDetailQuery
import com.ermao.library.shared.modules.library.domain.BookDetailSummary
import com.ermao.library.shared.modules.library.domain.BookSummary
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode
import com.ermao.library.ui.theme.WarmPageTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun audioContinueShowsListeningProgressIncludingZeroAndKeepsResumeTarget() =
        assertAudioContinue(java.util.Locale.SIMPLIFIED_CHINESE)

    @Test
    fun englishAudioContinueShowsListeningProgressAndKeepsResumeTarget() =
        assertAudioContinue(java.util.Locale.US)

    private fun assertAudioContinue(locale: java.util.Locale) {
        var continuedResourceId: String? = null
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = android.content.res.Configuration(targetContext.resources.configuration).apply { setLocale(locale) }
        val context = targetContext.createConfigurationContext(configuration)
        val home = dailyHomeContent()
        val audio = home.continueReading!!.copy(
            readerType = "AuDiO",
            book = home.continueReading.book.copy(progressPercent = 0),
        )
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalContext provides context,
                androidx.compose.ui.platform.LocalConfiguration provides configuration,
            ) {
                WarmPageTheme {
                    HomeScreen(
                        state = HomeUiState(isLoading = false, content = home.copy(continueReading = audio)),
                        repository = StubContentRepository,
                        context = contentRequestContext(),
                        onOpenBook = {},
                        onContinueReading = { continuedResourceId = it.resumeResourceId },
                        onOpenLibrary = {}, onRetry = {}, onRefresh = {},
                        lastReadClock = FixedHomeTestClock,
                    )
                }
            }
        }
        val percent = java.text.NumberFormat.getPercentInstance(context.resources.configuration.locales[0]).format(0)
        compose.onNodeWithTag("home-continue-progress-summary", useUnmergedTree = true)
            .assertTextContains(context.getString(R.string.home_listening_progress, percent), substring = true)
        compose.onNodeWithTag("home-continue-action")
            .assertTextContains(context.getString(R.string.work_primary_listen_action))
            .performClick()
        assertEquals("resume-resource", continuedResourceId)
        compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and
                hasAnyAncestor(hasTestTag("home-continue")),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        try {
            java.io.File(targetContext.getExternalFilesDir(null), "home-listening-${locale.toLanguageTag()}.png")
                .outputStream().use { screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            screenshot.recycle()
        }
    }

    @Test
    fun subtitleFitsOnItsOwnLineWithoutChangingTheBookTitle() {
        val title = "星河之旅：银河漫游指南"
        compose.setContent {
            WarmPageTheme {
                val width = with(LocalDensity.current) { 180.sp.toDp() }
                BookIdentityTitle(title, modifier = Modifier.width(width), maxLines = 2)
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(title).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals(20.sp, layout.layoutInput.style.fontSize)
        assertEquals(2, layout.lineCount)
        assertEquals(5, layout.getLineStart(1))
        assertTrue(!layout.hasVisualOverflow)
    }

    @Test
    fun gridLongTitleIsSingleLineEllipsizedAndProgressIsAboveTitle() {
        val title = "A deliberately long book title that cannot fit on a single grid line"
        val home = dailyHomeContent().copy(
            continueReading = null,
            recentReading = listOf(book("long-grid", title, 37), book("other-grid", "Other", null)),
        )
        compose.setContent {
            WarmPageTheme {
                HomeScreen(
                    state = HomeUiState(isLoading = false, content = home),
                    repository = StubContentRepository, context = contentRequestContext(),
                    onOpenBook = {}, onContinueReading = {}, onOpenLibrary = {}, onRetry = {}, onRefresh = {},
                )
            }
        }
        val titleNode = compose.onNodeWithText(title, useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        titleNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        assertTrue(layouts.single().isLineEllipsized(0))
        val progress = compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and
                hasAnyAncestor(hasTestTag("book-long-grid")),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot()
        assertTrue(progress.bottom <= titleNode.getUnclippedBoundsInRoot().top)
    }

    @Test
    fun gridAuthorsAlignUnderShortAndWrappedTitles() {
        val short = book("short", "三体", null).copy(author = "刘慈欣")
        val wrapped = book("long", "在山丘上看海的日子", null).copy(author = "林野")
        compose.setContent {
            WarmPageTheme {
                Row {
                    val width = with(LocalDensity.current) { 108.sp.toDp() }
                    for (item in listOf(short, wrapped)) {
                        BookGridItem(item, StubContentRepository, contentRequestContext(), Modifier.width(width))
                    }
                }
            }
        }
        fun authorTop(item: BookCard, lines: Int): androidx.compose.ui.unit.Dp {
            val node = compose.onNodeWithText(item.title, useUnmergedTree = true)
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(lines, layouts.single().lineCount)
            assertEquals(14.sp, layouts.single().layoutInput.style.fontSize)
            val author = compose.onNodeWithText(item.author, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val title = node.getUnclippedBoundsInRoot()
            assertEquals(title.bottom, author.top)
            return author.top
        }
        assertEquals(authorTop(short, 1), authorTop(wrapped, 2))
    }

    @Test
    fun dailyStateUsesCompactGutterThreeScanTargetsAndOneTruthfulPrimaryAction() {
        var openedBookId: String? = null
        var continuedResourceId: String? = null
        compose.setContent {
            WarmPageTheme {
                HomeScreen(
                    state = HomeUiState(
                        isLoading = false,
                        content = dailyHomeContent(),
                    ),
                    repository = StubContentRepository,
                    context = contentRequestContext(),
                    onOpenBook = { openedBookId = it },
                    onContinueReading = { continuedResourceId = it.resumeResourceId },
                    onOpenLibrary = {},
                    onRetry = {},
                    onRefresh = {},
                    lastReadClock = FixedHomeTestClock,
                )
            }
        }

        compose.waitForIdle()
        compose.onNodeWithTag("home-continue")
            .assertIsDisplayed()
            .assertLeftPositionInRootIsEqualTo(20.dp)
        compose.onNodeWithTag("book-recent-1").assertIsDisplayed()
        compose.onNodeWithTag("book-recent-2").assertIsDisplayed()
        compose.onNodeWithTag("book-recent-3").assertIsDisplayed()
        compose.onNodeWithTag("home-continue-action")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals("resume-resource", continuedResourceId)
        assertEquals(null, openedBookId)
        compose.onNodeWithTag("home-continue").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals("continue-book", openedBookId) }
    }

    @Test
    fun featuredBookStaysInNewArrivalsButDoesNotOccupyASecondReadingSlot() {
        val home = dailyHomeContent()
        val featured = requireNotNull(home.continueReading).book
        var opened: String? = null
        compose.setContent {
            WarmPageTheme {
                HomeScreen(
                    state = HomeUiState(
                        isLoading = false,
                        content = home.copy(
                            recentReading = listOf(featured) + home.recentReading,
                            recentAdded = listOf(featured),
                        ),
                    ),
                    repository = StubContentRepository,
                    context = contentRequestContext(),
                    onOpenBook = { opened = it },
                    onContinueReading = {},
                    onOpenLibrary = {}, onRetry = {}, onRefresh = {},
                    lastReadClock = FixedHomeTestClock,
                )
            }
        }
        compose.onNodeWithTag("home-continue").assertIsDisplayed()
        compose.onNode(hasTestTag("book-" + featured.id) and hasAnyAncestor(hasTestTag("home-recent-reading-list")))
            .assertDoesNotExist()
        compose.onNodeWithTag("book-recent-3").assertIsDisplayed()
        compose.onNodeWithTag("book-" + featured.id).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(featured.id, opened) }
    }

    @Test
    fun oneRecentReadingBookUsesTheListSectionPresentation() {
        var openedBookId: String? = null
        compose.setContent {
            WarmPageTheme {
                HomeScreen(
                    state = HomeUiState(
                        isLoading = false,
                        content = HomeContent(
                            continueReading = null,
                            recentReading = listOf(book("only-recent", "Only recent", progress = 24)),
                            recentAdded = emptyList(),
                        ),
                    ),
                    repository = StubContentRepository,
                    context = contentRequestContext(),
                    onOpenBook = { openedBookId = it },
                    onContinueReading = {},
                    onOpenLibrary = {},
                    onRetry = {},
                    onRefresh = {},
                    lastReadClock = FixedHomeTestClock,
                )
            }
        }

        compose.onNodeWithTag("home-recent-reading-list").assertIsDisplayed()
        compose.onNodeWithTag("book-only-recent").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("only-recent", openedBookId) }
    }

    @Test
    fun defaultFontContinueCardCompactsDuplicateMetadataAndNeverShowsWireTimestamp() {
        val longTitle = "A Deliberately Long Work Title That Needs Two Lines"
        val wireTimestamp = "2026-08-15T13:47:38.286000Z"
        compose.setContent {
            WarmPageTheme {
                HomeScreen(
                    state = HomeUiState(
                        isLoading = false,
                        content = HomeContent(
                            continueReading = ContinueReadingCard(
                                book = book("long-book", longTitle, progress = 72),
                                resourceTitle = "  $longTitle  ",
                                positionLabel = " $longTitle ",
                                lastReadAtEpochMillis = Instant.parse(wireTimestamp).toEpochMilli(),
                                resumeResourceId = "long-resource",
                            ),
                            recentReading = emptyList(),
                            recentAdded = emptyList(),
                        ),
                    ),
                    repository = StubContentRepository,
                    context = contentRequestContext(),
                    onOpenBook = {},
                    onContinueReading = {},
                    onOpenLibrary = {},
                    onRetry = {},
                    onRefresh = {},
                    lastReadClock = FixedHomeTestClock,
                )
            }
        }

        compose.waitForIdle()
        val continueCard = compose.onNodeWithTag("home-continue").assertIsDisplayed()
        val continueCardBounds = continueCard.getUnclippedBoundsInRoot()
        assertTrue(
            "Continue card should stay within the compact default-font height budget",
            continueCardBounds.bottom - continueCardBounds.top <= 248.dp,
        )
        compose.onAllNodesWithText(longTitle).assertCountEquals(1)
        compose.onNodeWithTag("home-continue-position").assertDoesNotExist()
        compose.onNodeWithText(wireTimestamp).assertDoesNotExist()
        compose.onNodeWithTag(
            testTag = "home-continue-progress-summary",
            useUnmergedTree = true,
        )
            .performScrollTo()
            .assertIsDisplayed()
    }
}

private val FixedHomeTestClock: Clock = Clock.fixed(
    Instant.parse("2026-08-15T14:00:00Z"),
    ZoneId.of("Asia/Shanghai"),
)

private fun dailyHomeContent(): HomeContent = HomeContent(
    continueReading = ContinueReadingCard(
        book = book("continue-book", "The Three-Body Problem", progress = 34),
        resourceTitle = "Resource 1",
        positionLabel = "Chapter 2",
        lastReadAtEpochMillis = Instant.parse("2026-08-15T01:18:00Z").toEpochMilli(),
        resumeResourceId = "resume-resource",
    ),
    recentReading = listOf(
        book("recent-1", "Dune", progress = 12),
        book("recent-2", "Sapiens", progress = 8),
        book("recent-3", "The Milky Way", progress = 18),
    ),
    recentAdded = emptyList(),
)

private fun book(id: String, title: String, progress: Int?): BookCard = BookCard(
    id = id,
    title = title,
    author = "Author",
    coverUrl = "/covers/$id",
    progressPercent = progress,
)

private fun contentRequestContext(): ContentRequestContext {
    val parsed = ServerBaseUrl.parse("https://books.example.com")
    check(parsed is ServerBaseUrlParseResult.Valid)
    val profile = ServerProfile(
        id = "home-test-profile",
        displayName = "Home Library",
        baseUrl = parsed.baseUrl,
        serverIdentity = "home-test-server",
        isActive = true,
        tlsMode = TlsMode.SystemTrust,
    )
    return ContentRequestContext(
        profile = profile,
        namespace = PrivateDataNamespace(profile.serverIdentity, "home-test-user", 1),
    )
}

private object StubContentRepository : ContentRepository {
    override suspend fun loadHome(context: ContentRequestContext): ContentResult<HomeSnapshot> = unused()

    override suspend fun loadContinueReading(
        context: ContentRequestContext,
    ): ContentResult<com.ermao.library.shared.modules.library.ContinueReadingItem?> = unused()

    override suspend fun loadRecentReading(
        context: ContentRequestContext,
        limit: Int,
    ): ContentResult<List<BookSummary>> = unused()

    override suspend fun loadRecentAdded(
        context: ContentRequestContext,
        limit: Int,
    ): ContentResult<List<BookSummary>> = unused()

    override suspend fun loadBooks(
        context: ContentRequestContext,
        query: BooksQuery,
    ): ContentResult<LibraryPage<BookSummary>> = unused()

    override suspend fun loadGroupings(
        context: ContentRequestContext,
        query: GroupingQuery,
    ): ContentResult<LibraryPage<GroupingSummary>> = unused()

    override suspend fun loadFacet(
        context: ContentRequestContext,
        query: FacetQuery,
    ): ContentResult<FacetPage> = unused()

    override suspend fun loadBookDetail(
        context: ContentRequestContext,
        query: BookDetailQuery,
    ): ContentResult<BookDetailSummary> = unused()

    override suspend fun loadCover(
        context: ContentRequestContext,
        apiPath: String,
        etag: String?,
    ): ContentResult<AuthenticatedCover> = ContentResult.Content(
        value = AuthenticatedCover(ByteArray(0), null, null),
    )

    override suspend fun invalidate(namespace: PrivateDataNamespace) = Unit

    private fun unused(): Nothing = error("This repository operation is not used by the Home UI test")
}
