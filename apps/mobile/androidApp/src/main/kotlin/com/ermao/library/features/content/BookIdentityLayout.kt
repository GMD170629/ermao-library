package com.ermao.library.features.content

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.ermao.library.features.content.ui.compactCoverGridColumnCount
import com.ermao.library.features.content.ui.compactCoverGridItemWidth
import com.ermao.library.shared.modules.library.bookSubtitleBreakOffset
import com.ermao.library.ui.theme.WarmPageThemeValues

@Composable
internal fun bookPaperColor(): Color {
    val colors = WarmPageThemeValues.colors
    return lerp(colors.navigation, colors.accentSoft, 0.32f)
}

@Composable
internal fun BookIdentityTitle(
    title: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
) {
    val style = WarmPageThemeValues.typography.bookTitle.copy(lineBreak = LineBreak.Heading)
    val split = bookSubtitleBreakOffset(title)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val measurer = rememberTextMeasurer()
        fun fits(value: String) = measurer.measure(value, style, softWrap = false).size.width <= constraints.maxWidth
        val formatted = if (split > 0 && !fits(title) &&
            fits(title.substring(0, split)) && fits(title.substring(split))
        ) {
            // Paragraph boundaries wrap without inserting a newline into the accessible book title.
            buildAnnotatedString {
                append(title)
                addStyle(ParagraphStyle(), split, title.length)
            }
        } else {
            AnnotatedString(title)
        }
        Text(formatted, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

/** Print the page edges into the gutter too, without changing touch or text bounds. */
@Composable
internal fun Modifier.bookFrontispiece(horizontalBleed: Dp): Modifier {
    val theme = WarmPageThemeValues
    val paper = bookPaperColor()
    val showArtwork = theme.components.page.showPageArtwork
    val ink = theme.colors.brandAccent
    val highlight = theme.colors.surfaceRaised.copy(alpha = 0.50f)
    val illustrationHeight = theme.spacing.eight
    return drawWithCache {
        val bleed = horizontalBleed.toPx()
        val width = size.width + 2 * bleed
        val paperOrigin = Offset(-bleed, 0f)
        val paperSize = Size(width, size.height)
        if (!showArtwork) return@drawWithCache onDrawBehind { drawRect(paper, paperOrigin, paperSize) }
        val unit = minOf(width * 0.38f / 144f, illustrationHeight.toPx() / 64f)
        val right = size.width + bleed
        fun x(u: Float) = right - (144 - u) * unit
        fun y(v: Float) = size.height - (64 - v) * unit
        // A fan of page edges rises towards the outer corner of the sheet.
        val leaves = Path().apply {
            for (i in 0..5) {
                moveTo(x(2f + i * 13f), y(64f))
                cubicTo(x(78f + i * 4f), y(62f - i * 3f), x(89f + i * 6f), y(11f + i * 7f),
                    x(144f), y(10f + i * 8f))
            }
        }
        val fold = Path().apply {
            moveTo(x(2f), y(64f))
            cubicTo(x(78f), y(62f), x(89f), y(11f), x(144f), y(10f))
            lineTo(right, size.height)
            close()
        }
        val stroke = Stroke(width = unit * 0.85f)
        onDrawBehind {
            drawRect(paper, paperOrigin, paperSize)
            drawCircle(ink.copy(alpha = 0.35f), radius = unit * 11f, center = Offset(x(91f), y(24f)))
            drawPath(fold, paper)
            drawPath(fold, highlight)
            drawPath(leaves, ink.copy(alpha = 0.28f), style = stroke)
        }
    }
}

/** Align the featured cover with the first shelf column. Callers own actions and artwork. */
@Composable
fun BookIdentityLayout(
    compactCoverWidth: Dp,
    cover: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    identity: @Composable () -> Unit,
) {
    val theme = WarmPageThemeValues
    val grid = theme.components.grid
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val columns = compactCoverGridColumnCount(grid.compactColumns, grid.largeTextColumns, fontScale)
        val columnWidth = compactCoverGridItemWidth(maxWidth, grid.horizontalGap, grid.compactColumns)
        val coverWidth = columnWidth.coerceIn(compactCoverWidth, maxOf(compactCoverWidth, theme.components.workDetail.heroCoverWidth))
        val availableTextWidth = maxWidth - coverWidth - grid.horizontalGap
        if (columns < grid.compactColumns || availableTextWidth < compactCoverWidth * fontScale) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(theme.spacing.two),
            ) {
                cover(Modifier.width(compactCoverWidth).align(Alignment.CenterHorizontally))
                identity()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(grid.horizontalGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                cover(Modifier.width(coverWidth))
                Column(Modifier.weight(1f)) { identity() }
            }
        }
    }
}
