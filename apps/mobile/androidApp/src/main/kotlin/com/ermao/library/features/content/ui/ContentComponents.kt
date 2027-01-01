package com.ermao.library.features.content.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ermao.library.R
import com.ermao.library.shared.modules.offline.OfflineCopyStatus
import com.ermao.library.shared.modules.offline.OfflineLibraryState
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.features.content.model.BookCard
import com.ermao.library.platform.persistence.AndroidCoverCache
import com.ermao.library.shared.modules.library.ContentRepository
import com.ermao.library.shared.modules.library.ContentRequestContext
import com.ermao.library.ui.components.WarmPageContentMessage
import com.ermao.library.ui.components.WarmPageContentMessageKind
import com.ermao.library.ui.components.rememberForwardProgress
import com.ermao.library.ui.theme.WarmPageThemeValues
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class CoverRole {
    Compact,
    Shelf,
    Hero,
}

/** Compatibility surface for screens that have not migrated to [CoverRole] yet. */
enum class CoverSize {
    Small,
    Medium,
    Large,
}

internal fun compactCoverGridColumnCount(
    compactColumns: Int,
    largeTextColumns: Int,
    fontScale: Float,
): Int = if (fontScale >= COMPACT_COVER_LARGE_TEXT_SCALE) {
    minOf(largeTextColumns, compactColumns)
} else {
    compactColumns
}

internal fun compactCoverGridItemWidth(
    availableWidth: Dp,
    horizontalGap: Dp,
    columns: Int,
): Dp {
    require(columns > 0)
    return ((availableWidth - horizontalGap * (columns - 1)) / columns).coerceAtLeast(0.dp)
}

/** Leave rounding pixels in the end gutter so equal-aspect covers share one physical height. */
internal data class BookGridColumns(private val count: Int) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val width = (availableSize - spacing * (count - 1)).coerceAtLeast(0) / count
        return List(count) { width }
    }
}

// A completed lookup can legitimately have no image. Only show the missing-book glyph then.
private class LoadedCover(val bitmap: ImageBitmap?)

private const val COMPACT_COVER_LARGE_TEXT_SCALE = 1.3f

internal val LocalOfflineCatalog = androidx.compose.runtime.compositionLocalOf { OfflineLibraryState() }

@Composable
internal fun offlineCopyLabel(status: OfflineCopyStatus): String = stringResource(
    when (status) {
        OfflineCopyStatus.OnlineOnly -> R.string.offline_online_only
        OfflineCopyStatus.Ready, OfflineCopyStatus.Partial -> R.string.offline_ready
        OfflineCopyStatus.Downloading -> R.string.offline_preparing
        OfflineCopyStatus.Paused -> R.string.offline_paused
        OfflineCopyStatus.Failed -> R.string.offline_failed
        OfflineCopyStatus.Outdated -> R.string.offline_outdated
        OfflineCopyStatus.Invalid -> R.string.offline_invalid
    },
)

@Composable
private fun OfflineCoverMark(bookId: String, modifier: Modifier) {
    val catalog = LocalOfflineCatalog.current
    val copy = catalog.copies.book(bookId)
    val status = copy?.status ?: OfflineCopyStatus.OnlineOnly
    if (status == OfflineCopyStatus.OnlineOnly && !catalog.offline) return
    val theme = WarmPageThemeValues
    val symbol = when (status) {
        OfflineCopyStatus.Ready -> Icons.Filled.Check
        OfflineCopyStatus.Downloading, OfflineCopyStatus.Partial -> Icons.Outlined.Download
        OfflineCopyStatus.Paused -> Icons.Outlined.Pause
        OfflineCopyStatus.Failed, OfflineCopyStatus.Invalid -> Icons.Outlined.ErrorOutline
        OfflineCopyStatus.Outdated -> Icons.Outlined.Sync
        OfflineCopyStatus.OnlineOnly -> Icons.Outlined.CloudOff
    }
    val description = if (copy != null && status == OfflineCopyStatus.Partial) {
        stringResource(R.string.offline_count, copy.downloaded, copy.total)
    } else offlineCopyLabel(status)
    Box(
        modifier.padding(theme.spacing.half)
            .background(theme.colors.surfaceRaised.copy(alpha = 0.96f), CircleShape)
            .padding(theme.spacing.half),
        contentAlignment = Alignment.Center,
    ) {
        if (status == OfflineCopyStatus.Partial && copy != null) {
            Text(
                "${copy.downloaded}/${copy.total}", maxLines = 1, style = theme.typography.caption,
                color = theme.colors.textPrimary,
                modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            )
        } else {
            Icon(symbol, description, Modifier.size(theme.spacing.two), tint = theme.colors.actionAccent)
        }
    }
}

@Composable
fun BookCover(
    book: BookCard,
    repository: ContentRepository,
    context: ContentRequestContext,
    role: CoverRole,
    modifier: Modifier = Modifier,
    cacheRevision: Int = 0,
    managementEnabled: Boolean = true,
    showProgress: Boolean = false,
    progressStateDescription: String? = null,
) {
    val cover: @Composable () -> Unit = {
        ContentCover(
            contentId = book.id,
            title = book.title,
            coverUrl = book.coverUrl,
            repository = repository,
            context = context,
            role = role,
            modifier = if (managementEnabled) Modifier else modifier,
            cacheRevision = cacheRevision,
            progressPercent = book.progressPercent.takeIf { showProgress },
            progressStateDescription = progressStateDescription,
            markBook = managementEnabled,
        )
    }
    if (managementEnabled) com.ermao.library.features.workmanagement.ManageableBookCover(book.id, book.title, modifier, completed = book.completed, content = cover) else cover()
}

@Composable
fun BookCover(
    book: BookCard,
    repository: ContentRepository,
    context: ContentRequestContext,
    size: CoverSize,
    modifier: Modifier = Modifier,
    cacheRevision: Int = 0,
) {
    BookCover(
        book = book,
        repository = repository,
        context = context,
        role = size.toCoverRole(),
        modifier = modifier,
        cacheRevision = cacheRevision,
    )
}

@Composable
fun ContentCover(
    contentId: String,
    title: String,
    coverUrl: String,
    repository: ContentRepository,
    context: ContentRequestContext,
    role: CoverRole,
    modifier: Modifier = Modifier,
    cacheRevision: Int = 0,
    progressPercent: Int? = null,
    progressStateDescription: String? = null,
    markBook: Boolean = false,
) {
    val theme = WarmPageThemeValues
    val hero = role == CoverRole.Hero
    val radius = if (hero) theme.radii.coverHero else theme.radii.coverCompact
    val shape = RoundedCornerShape(
        topStart = radius / 3, bottomStart = radius / 3,
        topEnd = radius, bottomEnd = radius,
    )
    Box(
        modifier = modifier
            .aspectRatio(if (hero) theme.components.covers.heroAspectRatio else theme.metrics.coverAspectRatio),
        contentAlignment = Alignment.Center,
    ) {
        AuthenticatedCoverArtwork(
            contentId = contentId,
            title = title,
            coverUrl = coverUrl,
            repository = repository,
            context = context,
            modifier = Modifier.fillMaxSize(),
            artworkShape = shape,
            artworkAlignment = if (role == CoverRole.Shelf) Alignment.BottomCenter else Alignment.Center,
            cacheRevision = cacheRevision,
            progressPercent = progressPercent,
            progressStateDescription = progressStateDescription,
        )
        if (markBook) OfflineCoverMark(contentId, Modifier.align(Alignment.TopEnd))
    }
}

/** Authenticated cover bytes without prescribing the consumer's aspect ratio or surface. */
@Composable
internal fun AuthenticatedCoverArtwork(
    contentId: String,
    title: String,
    coverUrl: String,
    repository: ContentRepository,
    context: ContentRequestContext,
    modifier: Modifier = Modifier,
    cacheRevision: Int = 0,
    progressPercent: Int? = null,
    progressStateDescription: String? = null,
    artworkShape: Shape? = null,
    artworkAlignment: Alignment = Alignment.Center,
) {
    val theme = WarmPageThemeValues
    val appContext = LocalContext.current.applicationContext
    val managementRevision = com.ermao.library.features.workmanagement.managementRevision()
    val loaded by key(contentId, coverUrl, context.namespace, cacheRevision, managementRevision) {
        produceState<LoadedCover?>(null) {
            val bitmap = coverUrl.takeIf(String::isNotBlank)?.let { authenticatedPath ->
                AndroidCoverCache.load(appContext, context, authenticatedPath, repository)
            }?.let { bytes ->
                withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }
            }
            value = LoadedCover(bitmap)
        }
    }
    BoxWithConstraints(modifier = modifier, contentAlignment = artworkAlignment) {
        val artwork = loaded?.bitmap
        val artworkRatio = artwork?.let { it.width.toFloat() / it.height }
        val artworkModifier = if (artworkRatio != null) {
            Modifier.width(minOf(maxWidth, maxHeight * artworkRatio))
                .height(minOf(maxHeight, maxWidth / artworkRatio))
        } else {
            Modifier.fillMaxSize()
        }
        // Only the placeholder occupies the entire slot. Bind the printed image at its natural ratio.
        val binding = when {
            artworkShape == null -> Modifier
            artwork == null -> Modifier.background(theme.colors.navigation, artworkShape)
            else -> Modifier
                .shadow(theme.components.covers.elevation, artworkShape)
                .border(theme.components.dividerThickness, theme.colors.textPrimary.copy(alpha = 0.12f), artworkShape)
        }
        Box(modifier = artworkModifier.then(binding), contentAlignment = Alignment.Center) {
            if (artwork != null) {
                Image(
                    bitmap = artwork,
                    contentDescription = stringResource(R.string.cover_content_description, title),
                    contentScale = ContentScale.Fit,
                    modifier = if (artworkShape != null && artwork.width < artwork.height && theme.components.covers.showSpine) {
                        Modifier.fillMaxSize().bookSpine(theme.colors.textPrimary, theme.colors.surfaceRaised)
                    } else {
                        Modifier.fillMaxSize()
                    },
                )
            } else if (loaded != null || coverUrl.isBlank()) {
                Icon(
                    imageVector = Icons.Outlined.Book,
                    contentDescription = stringResource(R.string.cover_content_description, title),
                    tint = theme.colors.textTertiary,
                    modifier = Modifier.size(theme.spacing.four),
                )
            }
            progressPercent?.let { progress ->
                CoverProgress(
                    progressPercent = progress,
                    stateDescription = progressStateDescription,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}

/** The crease and catchlight are proportional to the printed cover, independent of screen density. */
private fun Modifier.bookSpine(ink: Color, paper: Color): Modifier = drawWithContent {
    drawContent()
    val crease = size.width / 20f
    val hairline = crease / 7f
    fun vertical(x: Float, weight: Float, color: Color) {
        drawLine(color, Offset(x, 0f), Offset(x, size.height), weight)
    }
    vertical(crease / 2, crease, ink.copy(alpha = 0.08f))
    vertical(hairline * 1.5f, hairline, paper.copy(alpha = 0.28f))
    vertical(crease, hairline * 2, ink.copy(alpha = 0.18f))
    vertical(crease + hairline * 1.5f, hairline, paper.copy(alpha = 0.30f))
    vertical(size.width - hairline * 2, hairline, ink.copy(alpha = 0.12f))
    vertical(size.width - hairline, hairline, paper.copy(alpha = 0.48f))
}

@Composable
fun ContentCover(
    contentId: String,
    title: String,
    coverUrl: String,
    repository: ContentRepository,
    context: ContentRequestContext,
    size: CoverSize,
    modifier: Modifier = Modifier,
) {
    ContentCover(
        contentId = contentId,
        title = title,
        coverUrl = coverUrl,
        repository = repository,
        context = context,
        role = size.toCoverRole(),
        modifier = modifier,
    )
}

@Composable
fun BookGridItem(
    book: BookCard,
    repository: ContentRepository,
    context: ContentRequestContext,
    modifier: Modifier = Modifier,
    titleLines: Int = 2,
) {
    val theme = WarmPageThemeValues
    val titleStyle = theme.typography.gridTitle
    val measurer = rememberTextMeasurer()
    // Compose minLines measures Latin glyphs. A CJK fallback can extend the first
    // and last lines, so reserve their measured height for every title in the grid.
    val titleHeight = remember(measurer, titleStyle, titleLines) {
        val sample = List(titleLines) { "Ag国" }.joinToString("\n")
        measurer.measure(sample, titleStyle, softWrap = false).size.height
    }
    Column(modifier = modifier.testTag("book-${book.id}")) {
        BookCover(
            book = book,
            repository = repository,
            context = context,
            role = CoverRole.Shelf,
            modifier = Modifier.fillMaxWidth(),
            showProgress = book.progressPercent in 1..100,
        )
        Text(
            text = book.title,
            style = titleStyle,
            maxLines = titleLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = theme.spacing.one)
                .heightIn(min = with(LocalDensity.current) { titleHeight.toDp() }),
        )
        book.author.takeIf { it.isNotBlank() }?.let { author ->
            Text(
                text = author,
                color = theme.colors.textSecondary,
                style = theme.typography.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun BookListItem(
    book: BookCard,
    repository: ContentRepository,
    context: ContentRequestContext,
    modifier: Modifier = Modifier,
    progressOnCover: Boolean = false,
) {
    val theme = WarmPageThemeValues
    Row(
        modifier = modifier.testTag("book-${book.id}"),
        horizontalArrangement = Arrangement.spacedBy(theme.spacing.two),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BookCover(
            book = book,
            repository = repository,
            context = context,
            role = CoverRole.Compact,
            modifier = Modifier.width(theme.spacing.eight),
            showProgress = progressOnCover && book.progressPercent in 1..100,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.half),
        ) {
            Text(
                text = book.title,
                style = theme.typography.headline,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            book.author.takeIf { it.isNotBlank() }?.let { author ->
                Text(
                    text = author,
                    color = theme.colors.textSecondary,
                    style = theme.typography.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            book.progressPercent?.takeIf { !progressOnCover && it in 1..100 }?.let { progress ->
                ReadingProgress(progressPercent = progress)
            }
        }
    }
}

@Composable
fun CoverProgress(
    progressPercent: Int,
    modifier: Modifier = Modifier,
    stateDescription: String? = null,
) {
    val theme = WarmPageThemeValues
    val progress = normalizedProgress(progressPercent)
    val animatedProgress = rememberForwardProgress(progress)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .progressSemantics(progress)
            .withOptionalStateDescription(stateDescription)
            .padding(horizontal = theme.metrics.coverProgressHorizontalInset)
            .height(theme.spacing.two),
        contentAlignment = Alignment.CenterEnd,
    ) {
        if (progressPercent.coerceIn(0, 100) == 100) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = theme.colors.brandAccent,
                modifier = Modifier.size(GeneratedDesignTokens.ReaderControls.SettingCheckSize.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(theme.metrics.coverProgressHeight)
                    .clip(CircleShape)
                    .background(theme.colors.divider),
            ) {
                if (animatedProgress > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(animatedProgress)
                            .height(theme.metrics.coverProgressHeight)
                            .clip(CircleShape)
                            .background(theme.colors.brandAccent),
                    )
                }
            }
        }
    }
}

@Composable
fun ReadingProgress(
    progressPercent: Int,
    modifier: Modifier = Modifier,
    stateDescription: String? = null,
) {
    val theme = WarmPageThemeValues
    val progress = normalizedProgress(progressPercent)
    val locale = LocalConfiguration.current.locales[0]
    val percentLabel = remember(locale, progressPercent) {
        NumberFormat.getPercentInstance(locale).apply {
            maximumFractionDigits = 0
        }.format(progress)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .progressSemantics(progress)
            .withOptionalStateDescription(stateDescription),
        verticalArrangement = Arrangement.spacedBy(theme.spacing.half),
    ) {
        ReadingProgressTrack(progressPercent)
        Text(
            text = percentLabel,
            color = theme.colors.textSecondary,
            style = theme.typography.caption.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.align(Alignment.End),
        )
    }
}

@Composable
fun ReadingProgressTrack(
    progressPercent: Int,
    modifier: Modifier = Modifier,
    stateDescription: String? = null,
) {
    val theme = WarmPageThemeValues
    val progress = normalizedProgress(progressPercent)
    val animatedProgress = rememberForwardProgress(progress)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(theme.metrics.readingProgressHeight)
            .clip(CircleShape)
            .background(theme.colors.divider)
            .progressSemantics(progress)
            .withOptionalStateDescription(stateDescription),
    ) {
        if (animatedProgress > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedProgress)
                    .height(theme.metrics.readingProgressHeight)
                    .clip(CircleShape)
                    .background(theme.colors.brandAccent),
            )
        }
    }
}

internal fun responsiveCoverColumnCount(availableWidth: Dp, fontScale: Float): Int =
    if (availableWidth >= 360.dp && fontScale <= 1.15f) 3 else 2

@Composable
fun ContentAreaMessage(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    loading: Boolean = false,
) {
    WarmPageContentMessage(
        kind = if (loading) WarmPageContentMessageKind.Loading else WarmPageContentMessageKind.Error,
        title = title,
        message = message,
        modifier = modifier,
        actionLabel = actionLabel,
        onAction = onAction,
    )
}

internal fun normalizedProgress(progressPercent: Int): Float = progressPercent.coerceIn(0, 100) / 100f

private fun CoverSize.toCoverRole(): CoverRole = when (this) {
    CoverSize.Small,
    CoverSize.Medium,
    -> CoverRole.Compact

    CoverSize.Large -> CoverRole.Hero
}

private fun Modifier.withOptionalStateDescription(description: String?): Modifier = if (description == null) {
    this
} else {
    semantics { stateDescription = description }
}
