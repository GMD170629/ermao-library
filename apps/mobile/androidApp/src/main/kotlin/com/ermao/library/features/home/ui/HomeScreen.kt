package com.ermao.library.features.home.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.progressSemantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import com.ermao.library.R
import com.ermao.library.features.updates.HomeUpdateBanner
import com.ermao.library.features.updates.homeUpdate
import com.ermao.library.features.content.BookIdentityLayout
import com.ermao.library.features.content.BookIdentityTitle
import com.ermao.library.features.content.bookFrontispiece
import com.ermao.library.features.content.bookPaperColor
import com.ermao.library.features.content.model.BookCard
import com.ermao.library.features.content.model.ContinueReadingCard
import com.ermao.library.features.content.ui.BookCover
import com.ermao.library.features.content.ui.BookGridItem
import com.ermao.library.features.content.ui.BookListItem
import com.ermao.library.features.content.ui.CoverRole
import com.ermao.library.features.content.ui.compactCoverGridColumnCount
import com.ermao.library.features.content.ui.compactCoverGridItemWidth
import com.ermao.library.features.content.ui.normalizedProgress
import com.ermao.library.features.home.application.HomeUiState
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.shared.modules.library.isAdditionalRecentBook
import com.ermao.library.shared.modules.library.selectContinuePositionLabel
import com.ermao.library.ui.components.BrandImage
import com.ermao.library.ui.components.WarmPageEmptyState
import com.ermao.library.ui.components.WarmPageErrorState
import com.ermao.library.ui.components.WarmPageLoadingState
import com.ermao.library.ui.components.WarmPagePrimaryAction
import com.ermao.library.ui.components.WarmPageScaffold
import com.ermao.library.ui.components.WarmPageSectionHeader
import com.ermao.library.ui.components.WarmPageTopBarAction
import com.ermao.library.ui.components.WarmPageTopBarRole
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.NumberFormat
import java.time.Clock
import java.time.ZoneId
import java.util.Date
import java.util.TimeZone

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    repository: ContentRepository,
    context: ContentRequestContext,
    onOpenBook: (String) -> Unit,
    onContinueReading: (ContinueReadingCard) -> Unit,
    onOpenLibrary: () -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    lastReadClock: Clock = Clock.systemDefaultZone(),
    offline: Boolean = false,
) {
    val theme = WarmPageThemeValues
    val update = homeUpdate(context)
    WarmPageScaffold(
        role = WarmPageTopBarRole.Root,
        title = stringResource(R.string.app_name),
        actions = listOf(
            WarmPageTopBarAction(
                icon = if (offline) Icons.Outlined.CloudOff else Icons.Outlined.Refresh,
                label = stringResource(if (offline) R.string.offline_reconnect else R.string.home_refresh),
                onClick = onRefresh,
            ),
        ),
        topBarContainerColor = if (!state.isLoading && state.content?.continueReading != null) bookPaperColor() else null,
        titleMark = { BrandImage(Modifier.size(theme.components.page.brandMarkSize)) },
        modifier = modifier.testTag("tab-home"),
    ) { padding ->
        when {
            state.isLoading -> WarmPageLoadingState(
                title = stringResource(R.string.content_loading_title),
                message = stringResource(R.string.home_loading_message),
                modifier = Modifier.padding(padding),
            )
            state.content == null -> Column(Modifier.padding(padding)) {
                update?.let { HomeUpdateBanner(it, Modifier.padding(horizontal = theme.components.page.compactGutter)) }
                WarmPageErrorState(
                    title = stringResource(R.string.content_error_title),
                    message = stringResource(R.string.content_error_message),
                    retryLabel = stringResource(R.string.retry_action),
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            else -> {
                val content = state.content
                val recent = content.recentReading.filter { book ->
                    isAdditionalRecentBook(book.id, content.continueReading?.book?.id)
                }
                PullToRefreshBox(
                    isRefreshing = state.isRefreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize().padding(padding),
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = theme.components.page.contentBottomInset),
                        verticalArrangement = Arrangement.spacedBy(theme.spacing.two),
                    ) {
                        if (update != null) {
                            item(key = "app-update") {
                                HomeUpdateBanner(update, Modifier.padding(horizontal = theme.components.page.compactGutter))
                            }
                        }
                        content.continueReading?.let { continueReading ->
                            item {
                                ContinueReadingTask(
                                    item = continueReading,
                                    repository = repository,
                                    context = context,
                                    onOpenBook = onOpenBook,
                                    onContinueReading = onContinueReading,
                                    lastReadClock = lastReadClock,
                                )
                            }
                        }
                        if (
                            content.continueReading == null &&
                            recent.isEmpty() &&
                            content.recentAdded.isEmpty() && content.downloaded.isEmpty()
                        ) {
                            item {
                                WarmPageEmptyState(
                                    modifier = Modifier.padding(horizontal = theme.components.page.compactGutter),
                                    title = stringResource(R.string.home_empty_title),
                                    message = stringResource(R.string.home_empty_message),
                                    actionLabel = stringResource(R.string.home_browse_library),
                                    onAction = onOpenLibrary,
                                )
                            }
                        } else {
                            if (recent.isNotEmpty()) {
                                item {
                                    if (recent.size == 1) {
                                        HomeSingleRecentReading(
                                            book = recent.single(),
                                            repository = repository,
                                            context = context,
                                            onOpenBook = onOpenBook,
                                        )
                                    } else {
                                        HomeShelf(
                                            title = stringResource(R.string.home_recent_reading),
                                            listTag = "home-recent-reading-list",
                                            books = recent,
                                            repository = repository,
                                            context = context,
                                            onOpenBook = onOpenBook,
                                        )
                                    }
                                }
                            }
                            if (content.downloaded.isNotEmpty()) {
                                item {
                                    HomeShelf(
                                        title = stringResource(R.string.offline_downloaded),
                                        listTag = "home-downloads-list",
                                        books = content.downloaded,
                                        repository = repository,
                                        context = context,
                                        onOpenBook = onOpenBook,
                                    )
                                }
                            }
                            if (content.recentAdded.isNotEmpty()) {
                                item {
                                    HomeShelf(
                                        title = stringResource(R.string.home_recent_added),
                                        listTag = "home-recent-added-list",
                                        books = content.recentAdded,
                                        repository = repository,
                                        context = context,
                                        onOpenBook = onOpenBook,
                                    )
                                }
                            }
                        }
                        state.errorCode?.let {
                            item {
                                WarmPageErrorState(
                                    modifier = Modifier.padding(horizontal = theme.components.page.compactGutter),
                                    title = stringResource(R.string.home_partial_error_title),
                                    message = stringResource(R.string.home_partial_error_message),
                                    retryLabel = stringResource(R.string.retry_action),
                                    onRetry = onRetry,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSingleRecentReading(
    book: BookCard,
    repository: ContentRepository,
    context: ContentRequestContext,
    onOpenBook: (String) -> Unit,
) {
    val theme = WarmPageThemeValues
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = theme.components.page.compactGutter)
            .testTag("home-recent-reading-list"),
        verticalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
    ) {
        WarmPageSectionHeader(title = stringResource(R.string.home_recent_reading), showBookmark = theme.components.page.showPageArtwork)
        BookListItem(
            book = book,
            repository = repository,
            context = context,
            progressOnCover = true,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenBook(book.id) },
        )
    }
}

@Composable
internal fun ContinueReadingTask(
    item: ContinueReadingCard,
    repository: ContentRepository,
    context: ContentRequestContext,
    onOpenBook: (String) -> Unit,
    onContinueReading: (ContinueReadingCard) -> Unit,
    lastReadClock: Clock,
) {
    val theme = WarmPageThemeValues
    val locale = LocalConfiguration.current.locales[0]
    val positionLabel = selectContinuePositionLabel(
        bookTitle = item.book.title,
        bookAuthor = item.book.author,
        positionLabel = item.positionLabel,
        resourceTitle = item.resourceTitle,
    )
    val lastReadLabel = homeLastReadPresentation(
        lastReadAtEpochMillis = item.lastReadAtEpochMillis,
        now = lastReadClock.instant(),
        zoneId = lastReadClock.zone,
    )?.localizedLabel(lastReadClock.zone)
    val progress = item.book.progressPercent?.coerceIn(0, 100)
    val isAudio = item.readerType.equals("audio", ignoreCase = true)
    val progressLabel = progress?.let { value ->
        if (isAudio) {
            val percent = NumberFormat.getPercentInstance(locale).format(value / 100.0)
            stringResource(R.string.home_listening_progress, percent)
        } else {
            stringResource(R.string.progress_percent, value)
        }
    }
    val progressAndTimeLabel = when {
        progressLabel != null && lastReadLabel != null -> stringResource(
            R.string.home_progress_last_read,
            progressLabel,
            lastReadLabel,
        )
        progressLabel != null -> progressLabel
        else -> lastReadLabel
    }
    BookIdentityLayout(
        compactCoverWidth = theme.components.covers.continueWidth,
        modifier = Modifier
            .padding(horizontal = theme.components.page.compactGutter)
            .bookFrontispiece(horizontalBleed = theme.components.page.compactGutter)
            .padding(top = theme.spacing.one, bottom = theme.spacing.two)
            .testTag("home-continue")
            .clickable { onOpenBook(item.book.id) },
        cover = { coverModifier ->
            BookCover(
                book = item.book,
                repository = repository,
                context = context,
                role = CoverRole.Hero,
                modifier = coverModifier,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
            BookIdentityTitle(item.book.title, maxLines = 2)
            item.book.author.takeIf(String::isNotBlank)?.let { author ->
                Text(
                    text = author,
                    style = theme.typography.label,
                    color = theme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            positionLabel?.let { position ->
                Text(
                    text = position,
                    style = theme.typography.label,
                    color = theme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("home-continue-position"),
                )
            }
            progressAndTimeLabel?.let { summary ->
                val progressStyle = SpanStyle(
                    color = theme.colors.textPrimary,
                    fontWeight = theme.typography.headline.fontWeight,
                )
                Text(
                    text = buildAnnotatedString {
                        append(summary)
                        if (progressLabel != null) {
                            val start = summary.indexOf(progressLabel)
                            if (start >= 0) addStyle(progressStyle, start, start + progressLabel.length)
                        }
                    },
                    style = theme.typography.caption,
                    color = theme.colors.textSecondary,
                    modifier = Modifier.testTag("home-continue-progress-summary").then(
                        if (progress != null) Modifier.progressSemantics(normalizedProgress(progress)) else Modifier,
                    ),
                )
            }
            WarmPagePrimaryAction(
                label = stringResource(if (isAudio) R.string.work_primary_listen_action else R.string.work_primary_read_action),
                leadingIcon = if (isAudio) Icons.Outlined.Headphones else Icons.AutoMirrored.Outlined.MenuBook,
                onClick = { onContinueReading(item) },
                modifier = Modifier.padding(top = theme.spacing.one).testTag("home-continue-action"),
            )
        }
    }
}

@Composable
private fun HomeLastReadPresentation.localizedLabel(zoneId: ZoneId): String {
    val context = LocalContext.current
    val timeZone = TimeZone.getTimeZone(zoneId)
    val date = Date.from(instant)
    val timeLabel = android.text.format.DateFormat.getTimeFormat(context).apply {
        this.timeZone = timeZone
    }.format(date)
    return when (this) {
        is HomeLastReadPresentation.Today -> stringResource(R.string.home_last_read_today, timeLabel)
        is HomeLastReadPresentation.Yesterday -> stringResource(R.string.home_last_read_yesterday, timeLabel)
        is HomeLastReadPresentation.Absolute -> {
            val dateLabel = android.text.format.DateFormat.getDateFormat(context).apply {
                this.timeZone = timeZone
            }.format(date)
            stringResource(R.string.home_last_read_absolute, dateLabel, timeLabel)
        }
    }
}

@Composable
internal fun HomeShelf(
    title: String,
    listTag: String,
    books: List<BookCard>,
    repository: ContentRepository,
    context: ContentRequestContext,
    onOpenBook: (String) -> Unit,
) {
    val theme = WarmPageThemeValues
    Column(verticalArrangement = Arrangement.spacedBy(theme.components.grid.headerGap)) {
        val gutter = theme.components.page.compactGutter
        WarmPageSectionHeader(title = title, showBookmark = theme.components.page.showPageArtwork, modifier = Modifier.padding(horizontal = gutter))
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val columns = compactCoverGridColumnCount(
                compactColumns = theme.components.grid.compactColumns,
                largeTextColumns = theme.components.grid.largeTextColumns,
                fontScale = LocalDensity.current.fontScale,
            )
            val itemWidth = compactCoverGridItemWidth(
                availableWidth = maxWidth - gutter * 2,
                horizontalGap = theme.components.grid.horizontalGap,
                columns = columns,
            )
            // Allow the first and last shadows to extend into the gutter, keeping adjacent books off screen.
            val shadowInset = gutter / 2
            val compactTitleWidth = with(LocalDensity.current) { theme.typography.gridTitle.fontSize.toDp() * 6 }
            val titleLines = if (columns < theme.components.grid.compactColumns || itemWidth < compactTitleWidth) 2 else 1
            LazyRow(
                modifier = Modifier.padding(horizontal = gutter - shadowInset).testTag(listTag),
                contentPadding = PaddingValues(horizontal = shadowInset, vertical = theme.components.covers.elevation),
                horizontalArrangement = Arrangement.spacedBy(theme.components.grid.horizontalGap),
            ) {
                items(books, key = BookCard::id) { book ->
                    BookGridItem(
                        book = book,
                        repository = repository,
                        context = context,
                        titleLines = titleLines,
                        modifier = Modifier
                            .width(itemWidth)
                            .clickable { onOpenBook(book.id) },
                    )
                }
            }
        }
    }
}
