package com.ermao.library.features.shelves.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.withTransform
import com.ermao.library.ui.components.BrandImage
import com.ermao.library.ui.theme.WarmPageThemeValues

/** Decorative bookplate. The drawing uses a 160 × 128 viewport around the existing cat portrait. */
@Composable
internal fun ShelfIllustration() {
    val theme = WarmPageThemeValues
    val colors = theme.colors
    val unit = theme.spacing.four
    Box(Modifier.size(unit * 5, unit * 4), contentAlignment = Alignment.TopCenter) {
        BrandImage(Modifier.size(unit * 3))
        Canvas(Modifier.matchParentSize()) {
            withTransform({ scale(size.width / 160f, size.height / 128f, Offset.Zero) }) {
                fun glint(x: Float, y: Float, r: Float) {
                    drawPath(Path().apply {
                        moveTo(x, y - r)
                        quadraticTo(x, y, x + r, y)
                        quadraticTo(x, y, x, y + r)
                        quadraticTo(x, y, x - r, y)
                        quadraticTo(x, y, x, y - r)
                    }, colors.brandAccent)
                }
                fun book(left: Float, top: Float, width: Float, cover: Color, reversed: Boolean) {
                    drawRoundRect(cover, Offset(left, top), Size(width, 16f), CornerRadius(6f))
                    val pages = if (reversed) left else left + 12f
                    drawRoundRect(colors.surface, Offset(pages, top + 2f), Size(width - 12f, 12f), CornerRadius(4f))
                    for (y in listOf(top + 6f, top + 10f)) {
                        drawLine(colors.divider, Offset(pages + 4f, y), Offset(pages + width - 16f, y))
                    }
                }
                drawOval(colors.divider, Offset(6f, 115f), Size(148f, 10f))
                glint(23f, 54f, 9f)
                glint(130f, 24f, 7f)
                glint(139f, 39f, 4f)
                book(15f, 104f, 126f, colors.textPrimary, reversed = false)
                book(26f, 88f, 119f, colors.textSecondary, reversed = true)
                book(21f, 72f, 109f, colors.brandAccent, reversed = false)
                drawPath(Path().apply {
                    moveTo(108f, 94f)
                    lineTo(118f, 94f)
                    lineTo(118f, 113f)
                    lineTo(113f, 109f)
                    lineTo(108f, 113f)
                    close()
                }, colors.brandAccent)
            }
        }
    }
}
