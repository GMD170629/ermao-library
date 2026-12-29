package com.ermao.library.features.reader.presentation

import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.PhotoSizeSelectActual
import androidx.compose.material.icons.outlined.ViewColumn
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.FilterFrames
import androidx.compose.material.icons.outlined.MoreTime
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.automirrored.outlined.Subject
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Brightness6
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatLineSpacing
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Height
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mouse
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Padding
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SettingsBrightness
import androidx.compose.material.icons.outlined.SlowMotionVideo
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SpaceBar
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Spellcheck
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Swipe
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.TabletMac
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.TextFormat
import androidx.compose.material.icons.outlined.TextRotationNone
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material.icons.outlined.ViewDay
import androidx.compose.material.icons.outlined.WidthNormal
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ermao.library.design.GeneratedDesignTokens.ReaderControls as Metrics
import com.ermao.library.ui.components.WarmSettingsCheckMark
import com.ermao.library.ui.components.WarmSettingsSwitchMark
import com.ermao.library.ui.theme.LocalReaderEInk
import com.ermao.library.ui.theme.WarmPageThemeValues

// Only the illustration is platform-specific. Order, titles and availability come from the catalog.
internal fun settingIcon(id: String): ImageVector = when (id) {
    "comicOriginal" -> Icons.Outlined.PhotoSizeSelectActual
    "comicTrimMargins" -> Icons.Outlined.CropFree
    "comicText" -> Icons.Outlined.Translate
    "comicWidePage" -> Icons.Outlined.ViewColumn
    "comicSave" -> Icons.Outlined.SaveAlt
    "comicCopy" -> Icons.Outlined.FileCopy
    "comicShare" -> Icons.Outlined.Share
    "comicDownload" -> Icons.Outlined.Download
    "comicTapLayout" -> Icons.Outlined.TouchApp
    "comicTurnSeconds" -> Icons.Outlined.MoreTime
    "comicScrollSpeed" -> Icons.Outlined.Speed
    "comicFlashOnTurn" -> Icons.Outlined.Contrast
    "bookmark" -> Icons.Outlined.Bookmark
    "brightness" -> Icons.Outlined.Brightness6
    "autoSpeed" -> Icons.Outlined.Speed
    "autoInterval" -> Icons.Outlined.Timer
    "Chapters" -> Icons.AutoMirrored.Outlined.MenuBook
    "Pages" -> Icons.AutoMirrored.Outlined.Article
    "Tables" -> Icons.Outlined.Dashboard
    "Illustrations" -> Icons.Outlined.Image
    "Video" -> Icons.Outlined.SlowMotionVideo
    "Audio" -> Icons.Outlined.Headphones
    "Volumes" -> Icons.Outlined.Layers
    "fonts", "fontSize", "quickFontSize", "headingScale" -> Icons.Outlined.TextFields
    "textAppearance" -> Icons.Outlined.TextFields
    "theme", "themeDetails" -> Icons.Outlined.Palette
    "themeMode", "imageFilter" -> Icons.Outlined.DarkMode
    "eInk" -> Icons.Outlined.Contrast
    "paper", "customThemes" -> Icons.Outlined.Layers
    "importFont" -> Icons.Outlined.Add
    "fontFamily", "localFonts" -> Icons.Outlined.TextFormat
    "lineHeight", "fineLineHeight", "paragraphSpacing", "fineSpacing" -> Icons.Outlined.FormatLineSpacing
    "fontWeight" -> Icons.Outlined.FormatBold
    "letterSpacing", "wordSpacing" -> Icons.Outlined.SpaceBar
    "pageMargin", "customMargins", "marginTop", "marginRight", "marginBottom", "marginLeft" -> Icons.Outlined.Padding
    "measure", "textPageWidth", "comicPageWidth", "pdfPageWidth", "columnGap", "optimalLineLength" -> Icons.Outlined.WidthNormal
    "epubAnimation", "comicAnimation" -> Icons.Outlined.ViewCarousel
    "pdfLockHorizontal" -> Icons.Outlined.Lock
    "pdfFlow" -> Icons.Outlined.ViewAgenda
    "pdfPaper" -> Icons.Outlined.Layers
    "pdfPreserveColors" -> Icons.Outlined.Palette
    "pdfRotation" -> Icons.AutoMirrored.Outlined.RotateRight
    "pdfCrop", "pdfCropLeft", "pdfCropTop", "pdfCropRight", "pdfCropBottom" -> Icons.Outlined.CropFree
    "comicImage", "comicQuality" -> Icons.Outlined.Image
    "comicFit", "pdfFit", "comicAppearance", "pdfAppearance" -> Icons.Outlined.AspectRatio
    "showClock" -> Icons.Outlined.Schedule
    "keepScreenAwake" -> Icons.Outlined.SettingsBrightness
    "autoRead" -> Icons.Outlined.Timer
    "swipePageTurn", "turning" -> Icons.Outlined.Swipe
    "controls", "tapZones", "inputBindings", "comicGuideDoubleTap" -> Icons.Outlined.TouchApp
    "layout" -> Icons.Outlined.Dashboard
    "advanced" -> Icons.Outlined.Tune
    "speech" -> Icons.Outlined.Headphones
    "optimization" -> Icons.Outlined.AutoFixHigh
    "devices" -> Icons.Outlined.Sync
    "phone" -> Icons.Outlined.Smartphone
    "tablet" -> Icons.Outlined.TabletMac
    "desktop" -> Icons.Outlined.Computer
    "source" -> Icons.Outlined.Devices
    "reset" -> Icons.Outlined.RestartAlt
    "status", "statusItems" -> Icons.Outlined.ViewAgenda
    "showChapter" -> Icons.AutoMirrored.Outlined.Article
    "showTitle" -> Icons.Outlined.Book
    "ruby" -> Icons.Outlined.Title
    "western" -> Icons.Outlined.Translate
    "mouse" -> Icons.Outlined.Mouse
    "keyboard", "keyboardPageTurn" -> Icons.Outlined.Keyboard
    "volumeKeyPageTurn" -> Icons.AutoMirrored.Outlined.VolumeUp
    "mode", "textSpread", "comicSpread", "comicCoverSingle" -> Icons.AutoMirrored.Outlined.MenuBook
    "paragraphIndent", "fineIndent", "deduplicateIndent", "indentUnindented" -> Icons.AutoMirrored.Outlined.FormatIndentIncrease
    "textReadingProgression", "comicDirection" -> Icons.Outlined.SwapHoriz
    "edgeLight" -> Icons.Outlined.Height
    "comicZoom", "pdfZoom" -> Icons.Outlined.ZoomIn
    "textAlign" -> Icons.Outlined.FormatAlignCenter
    "textFlow", "comicFlow" -> Icons.Outlined.ViewDay
    "comicPageGap" -> Icons.Outlined.OpenInFull
    "text", "preservePublisherStyles", "paragraph" -> Icons.AutoMirrored.Outlined.Subject
    "textWritingMode" -> Icons.Outlined.TextRotationNone
    "speechVoice" -> Icons.Outlined.RecordVoiceOver
    "speechSpeed" -> Icons.Outlined.Speed
    "hyphens", "ligatures" -> Icons.Outlined.Spellcheck
    "progressStyle" -> Icons.Outlined.SlowMotionVideo
    else -> Icons.Outlined.Tune
}

@Composable
internal fun Modifier.readerGroupSurface(
    first: Boolean = true, last: Boolean = true, selected: Boolean = false,
): Modifier {
    val theme = WarmPageThemeValues
    val top = if (first) theme.radii.task else 0.dp
    val bottom = if (last) theme.radii.task else 0.dp
    val shape = RoundedCornerShape(top, top, bottom, bottom)
    val colors = theme.colors
    val surface = when {
        selected && !LocalReaderEInk.current -> colors.accentSoft
        colors.surfaceRaised == colors.surface && !LocalReaderEInk.current -> colors.textPrimary.copy(alpha = 0.045f)
        else -> colors.surfaceRaised
    }
    return clip(shape).background(surface)
        .then(if (LocalReaderEInk.current) Modifier.border(1.dp, colors.divider, shape) else Modifier)
}

@Composable
internal fun ReaderSettingGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().readerGroupSurface()) { content() }
}

@Composable
internal fun ReaderSettingDivider() {
    val theme = WarmPageThemeValues
    HorizontalDivider(Modifier.padding(start = theme.spacing.oneAndHalf),
        thickness = if (LocalReaderEInk.current) 1.dp else 0.5.dp, color = theme.colors.divider)
}

@Composable
internal fun ReaderSettingHeading(label: String, modifier: Modifier = Modifier) {
    val theme = WarmPageThemeValues
    Text(label, modifier.semantics { heading() }.padding(start = theme.spacing.one, bottom = theme.spacing.half),
        style = theme.typography.label, color = theme.colors.textSecondary)
}

@Composable
private fun ReaderSettingIcon(id: String) {
    Icon(settingIcon(id), contentDescription = null, Modifier.size(Metrics.SettingIconSize.dp),
        tint = WarmPageThemeValues.colors.textSecondary)
}

@Composable
private fun ReaderSettingRow(
    id: String, label: String, modifier: Modifier, enabled: Boolean, description: String?,
    trailing: @Composable RowScope.() -> Unit,
) {
    val theme = WarmPageThemeValues
    Row(
        modifier.fillMaxWidth().heightIn(min = Metrics.SettingRowHeight.dp)
            .padding(horizontal = theme.spacing.oneAndHalf, vertical = theme.spacing.one),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(theme.spacing.oneAndHalf),
    ) {
        ReaderSettingIcon(id)
        Column(Modifier.weight(1f)) {
            Text(label, Modifier.fillMaxWidth(), style = theme.typography.callout, fontSize = Metrics.SettingLabelSize.sp,
                color = if (enabled) theme.colors.textPrimary else theme.colors.textSecondary)
            if (description != null) Text(description, style = theme.typography.caption, color = theme.colors.textSecondary)
        }
        trailing()
    }
}

@Composable
internal fun ReaderSettingAction(
    id: String, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit,
) {
    ReaderSettingRow(id, label, modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        enabled, null) {}
}

@Composable
internal fun ReaderSettingLink(
    id: String, label: String, summary: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    description: String? = null, onClick: () -> Unit,
) {
    val theme = WarmPageThemeValues
    ReaderSettingRow(id, label, modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        enabled, description) {
        Row(Modifier.widthIn(max = 152.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(theme.spacing.half)) {
            if (summary.isNotEmpty()) Text(summary, Modifier.weight(1f, fill = false), style = theme.typography.label,
                fontSize = Metrics.SettingValueSize.sp, color = theme.colors.textSecondary,
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(Metrics.SettingChevronSize.dp),
                tint = theme.colors.textSecondary)
        }
    }
}

@Composable
internal fun ReaderSettingOption(
    id: String, label: String, selected: Boolean, modifier: Modifier = Modifier,
    enabled: Boolean = true, summary: String = "", onClick: () -> Unit,
) {
    val theme = WarmPageThemeValues
    ReaderSettingRow(id, label, modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        enabled, null) {
        if (summary.isNotEmpty()) Text(summary, Modifier.widthIn(max = 144.dp), style = theme.typography.label,
            fontSize = Metrics.SettingValueSize.sp, color = if (selected) theme.colors.actionAccent else theme.colors.textSecondary,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
        if (selected) Icon(Icons.Outlined.Check, null, Modifier.size(Metrics.SettingCheckSize.dp),
            tint = WarmPageThemeValues.colors.actionAccent)
    }
}

@Composable
internal fun ReaderSettingCheckbox(
    id: String, label: String, checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit,
) {
    ReaderSettingRow(id, label, Modifier.toggleable(value = checked, enabled = enabled,
        role = Role.Checkbox, onValueChange = onCheckedChange), enabled, null) {
        ReaderCheckMark(checked, enabled)
    }
}

@Composable
internal fun ReaderCheckMark(checked: Boolean, enabled: Boolean = true) {
    WarmSettingsCheckMark(checked, enabled)
}

@Composable
internal fun ReaderCompactToggle(
    id: String, label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, description: String? = null,
) {
    ReaderSettingRow(id, label, modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        enabled, description) {
        WarmSettingsSwitchMark(checked, enabled)
    }
}

// A long label or large text can put the control on a separate line without reducing its tap targets.
@Composable
internal fun ReaderSettingLine(
    id: String, label: String, enabled: Boolean, minimumControlWidth: Dp,
    content: @Composable (Dp) -> Unit,
) {
    val theme = WarmPageThemeValues
    val style = theme.typography.callout.copy(fontSize = Metrics.SettingLabelSize.sp)
    val measured = rememberTextMeasurer().measure(label, style, softWrap = false)
    // Keep a pixel of breathing room when the glyph advances fall between physical pixels.
    val labelWidth = with(LocalDensity.current) { (measured.size.width + 1).toDp() }
    val gap = theme.spacing.oneAndHalf
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = Metrics.SettingRowHeight.dp)
        .padding(horizontal = gap), contentAlignment = Alignment.CenterStart) {
        val available = maxWidth - labelWidth - Metrics.SettingIconSize.dp - gap * 2
        val inline = available >= minimumControlWidth
        val width = if (inline) available else maxWidth
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().then(if (!inline) Modifier.padding(top = theme.spacing.one) else Modifier),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
                ReaderSettingIcon(id)
                Text(label, if (inline) Modifier.width(labelWidth) else Modifier.weight(1f),
                    style = style, color = if (enabled) theme.colors.textPrimary else theme.colors.textSecondary)
                if (inline) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { content(width) }
            }
            if (!inline) content(width)
        }
    }
}
