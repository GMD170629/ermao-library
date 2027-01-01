package com.ermao.library.shared.modules.reader.domain

/** Rebase queued edits onto the latest committed settings without losing unrelated changes. */
fun mergeReaderPreferenceChanges(base: ReaderPreferences, requested: ReaderPreferences, current: ReaderPreferences): ReaderPreferences {
    fun <T> select(before: T, after: T, latest: T): T = if (before == after) latest else after
    fun mergeZones(before: List<String>, after: List<String>, latest: List<String>): List<String> {
        if (before == after || before == latest) return select(before, after, latest)
        return List(9) { index ->
            select(before.getOrNull(index).orEmpty(), after.getOrNull(index).orEmpty(), latest.getOrNull(index).orEmpty())
        }.takeIf { it.any(String::isNotEmpty) }.orEmpty()
    }
    fun <V> mergeMap(before: Map<String, V>, after: Map<String, V>, latest: Map<String, V>,
                     merge: (V?, V?, V?) -> V?): Map<String, V> {
        if (before == after || before == latest) return select(before, after, latest)
        val next = latest.toMutableMap()
        for (key in before.keys + after.keys) {
            if (before[key] == after[key]) continue
            val value = merge(before[key], after[key], latest[key])
            if (value == null) next.remove(key) else next[key] = value
        }
        return next
    }
    fun mergeProfile(before: ReaderBindingProfile?, after: ReaderBindingProfile?, latest: ReaderBindingProfile?): ReaderBindingProfile? {
        val old = before ?: ReaderBindingProfile()
        val edit = after ?: ReaderBindingProfile()
        val saved = latest ?: ReaderBindingProfile()
        return ReaderBindingProfile(
            preset = select(old.preset, edit.preset, saved.preset),
            zones = mergeZones(old.zones, edit.zones, saved.zones),
            keys = mergeMap(old.keys, edit.keys, saved.keys, ::select),
        ).takeUnless { it == ReaderBindingProfile() }
    }
    return current.copy(
        speech = current.speech.copy(
            speed = select(base.speech.speed, requested.speech.speed, current.speech.speed),
            voice = select(base.speech.voice, requested.speech.voice, current.speech.voice),
        ),
        appearance = current.appearance.copy(
            theme = select(base.appearance.theme, requested.appearance.theme, current.appearance.theme),
            eInk = select(base.appearance.eInk, requested.appearance.eInk, current.appearance.eInk),
            themeMode = select(base.appearance.themeMode, requested.appearance.themeMode, current.appearance.themeMode),
        ),
        display = current.display.copy(
            progressStyle = select(base.display.progressStyle, requested.display.progressStyle, current.display.progressStyle),
            showClock = select(base.display.showClock, requested.display.showClock, current.display.showClock),
        ),
        interaction = current.interaction.copy(
            tapZones = select(base.interaction.tapZones, requested.interaction.tapZones, current.interaction.tapZones),
            swipePageTurn = select(base.interaction.swipePageTurn, requested.interaction.swipePageTurn, current.interaction.swipePageTurn),
            keyboardPageTurn = select(base.interaction.keyboardPageTurn, requested.interaction.keyboardPageTurn, current.interaction.keyboardPageTurn),
            volumeKeyPageTurn = select(base.interaction.volumeKeyPageTurn, requested.interaction.volumeKeyPageTurn, current.interaction.volumeKeyPageTurn),
            keepScreenAwake = select(base.interaction.keepScreenAwake, requested.interaction.keepScreenAwake, current.interaction.keepScreenAwake),
        ),
        epub = current.epub.copy(
            readingProgression = select(base.epub.readingProgression, requested.epub.readingProgression, current.epub.readingProgression),
            writingMode = select(base.epub.writingMode, requested.epub.writingMode, current.epub.writingMode),
            fontSize = select(base.epub.fontSize, requested.epub.fontSize, current.epub.fontSize),
            lineHeight = select(base.epub.lineHeight, requested.epub.lineHeight, current.epub.lineHeight),
            pageWidth = select(base.epub.pageWidth, requested.epub.pageWidth, current.epub.pageWidth),
            fontFamily = select(base.epub.fontFamily, requested.epub.fontFamily, current.epub.fontFamily),
            fontWeight = select(base.epub.fontWeight, requested.epub.fontWeight, current.epub.fontWeight),
            letterSpacing = select(base.epub.letterSpacing, requested.epub.letterSpacing, current.epub.letterSpacing),
            pageMargin = select(base.epub.pageMargin, requested.epub.pageMargin, current.epub.pageMargin),
            spreadMode = select(base.epub.spreadMode, requested.epub.spreadMode, current.epub.spreadMode),
            pageTurnAnimation = select(base.epub.pageTurnAnimation, requested.epub.pageTurnAnimation, current.epub.pageTurnAnimation),
            flow = select(base.epub.flow, requested.epub.flow, current.epub.flow),
            design = current.epub.design.copy(
                wordSpacing = select(base.epub.design.wordSpacing, requested.epub.design.wordSpacing, current.epub.design.wordSpacing),
                hyphens = select(base.epub.design.hyphens, requested.epub.design.hyphens, current.epub.design.hyphens),
                ligatures = select(base.epub.design.ligatures, requested.epub.design.ligatures, current.epub.design.ligatures),
                headingScale = select(base.epub.design.headingScale, requested.epub.design.headingScale, current.epub.design.headingScale),
                ruby = select(base.epub.design.ruby, requested.epub.design.ruby, current.epub.design.ruby),
                customMargins = select(base.epub.design.customMargins, requested.epub.design.customMargins, current.epub.design.customMargins),
                marginTop = select(base.epub.design.marginTop, requested.epub.design.marginTop, current.epub.design.marginTop),
                marginBottom = select(base.epub.design.marginBottom, requested.epub.design.marginBottom, current.epub.design.marginBottom),
                marginLeft = select(base.epub.design.marginLeft, requested.epub.design.marginLeft, current.epub.design.marginLeft),
                marginRight = select(base.epub.design.marginRight, requested.epub.design.marginRight, current.epub.design.marginRight),
                columnGap = select(base.epub.design.columnGap, requested.epub.design.columnGap, current.epub.design.columnGap),
                optimalLineLength = select(base.epub.design.optimalLineLength, requested.epub.design.optimalLineLength, current.epub.design.optimalLineLength),
                imageFilter = select(base.epub.design.imageFilter, requested.epub.design.imageFilter, current.epub.design.imageFilter),
            ),
            comfort = current.epub.comfort.copy(
                showTitle = select(base.epub.comfort.showTitle, requested.epub.comfort.showTitle, current.epub.comfort.showTitle),
                showChapter = select(base.epub.comfort.showChapter, requested.epub.comfort.showChapter, current.epub.comfort.showChapter),
                edgeLight = select(base.epub.comfort.edgeLight, requested.epub.comfort.edgeLight, current.epub.comfort.edgeLight),
                turnSeconds = select(base.epub.comfort.turnSeconds, requested.epub.comfort.turnSeconds, current.epub.comfort.turnSeconds),
                scrollSpeed = select(base.epub.comfort.scrollSpeed, requested.epub.comfort.scrollSpeed, current.epub.comfort.scrollSpeed),
                zones = mergeZones(base.epub.comfort.zones, requested.epub.comfort.zones, current.epub.comfort.zones),
                profiles = mergeMap(base.epub.comfort.profiles, requested.epub.comfort.profiles, current.epub.comfort.profiles, ::mergeProfile),
                keys = mergeMap(base.epub.comfort.keys, requested.epub.comfort.keys, current.epub.comfort.keys, ::select),
            ),
            personal = current.epub.personal.copy(
                chineseFont = select(base.epub.personal.chineseFont, requested.epub.personal.chineseFont, current.epub.personal.chineseFont),
                latinFont = select(base.epub.personal.latinFont, requested.epub.personal.latinFont, current.epub.personal.latinFont),
                fonts = select(base.epub.personal.fonts, requested.epub.personal.fonts, current.epub.personal.fonts),
                paper = select(base.epub.personal.paper, requested.epub.personal.paper, current.epub.personal.paper),
                paperImage = select(base.epub.personal.paperImage, requested.epub.personal.paperImage, current.epub.personal.paperImage),
                themes = select(base.epub.personal.themes, requested.epub.personal.themes, current.epub.personal.themes),
                day = select(base.epub.personal.day, requested.epub.personal.day, current.epub.personal.day),
                night = select(base.epub.personal.night, requested.epub.personal.night, current.epub.personal.night),
            ),
            typography = current.epub.typography.copy(
                paragraphIndent = select(base.epub.typography.paragraphIndent, requested.epub.typography.paragraphIndent, current.epub.typography.paragraphIndent),
                paragraphSpacing = select(base.epub.typography.paragraphSpacing, requested.epub.typography.paragraphSpacing, current.epub.typography.paragraphSpacing),
                textAlign = select(base.epub.typography.textAlign, requested.epub.typography.textAlign, current.epub.typography.textAlign),
                preservePublisherStyles = select(base.epub.typography.preservePublisherStyles, requested.epub.typography.preservePublisherStyles, current.epub.typography.preservePublisherStyles),
            ),
            optimization = current.epub.optimization.copy(
                enabled = select(base.epub.optimization.enabled, requested.epub.optimization.enabled, current.epub.optimization.enabled),
                deduplicateIndent = select(base.epub.optimization.deduplicateIndent, requested.epub.optimization.deduplicateIndent, current.epub.optimization.deduplicateIndent),
                indentUnindented = select(base.epub.optimization.indentUnindented, requested.epub.optimization.indentUnindented, current.epub.optimization.indentUnindented),
            ),
        ),
        comic = current.comic.copy(
            direction = select(base.comic.direction, requested.comic.direction, current.comic.direction),
            spreadMode = select(base.comic.spreadMode, requested.comic.spreadMode, current.comic.spreadMode),
            pageTurnAnimation = select(base.comic.pageTurnAnimation, requested.comic.pageTurnAnimation, current.comic.pageTurnAnimation),
            imageFit = select(base.comic.imageFit, requested.comic.imageFit, current.comic.imageFit),
            imageVariant = select(base.comic.imageVariant, requested.comic.imageVariant, current.comic.imageVariant),
            zoom = select(base.comic.zoom, requested.comic.zoom, current.comic.zoom),
            pageWidth = select(base.comic.pageWidth, requested.comic.pageWidth, current.comic.pageWidth),
            flow = select(base.comic.flow, requested.comic.flow, current.comic.flow),
            coverSingle = select(base.comic.coverSingle, requested.comic.coverSingle, current.comic.coverSingle),
            widePageMode = select(base.comic.widePageMode, requested.comic.widePageMode, current.comic.widePageMode),
            verticalPaging = select(base.comic.verticalPaging, requested.comic.verticalPaging, current.comic.verticalPaging),
            stripInset = select(base.comic.stripInset, requested.comic.stripInset, current.comic.stripInset),
            stripGap = select(base.comic.stripGap, requested.comic.stripGap, current.comic.stripGap),
            tapLayout = select(base.comic.tapLayout, requested.comic.tapLayout, current.comic.tapLayout),
            turnSeconds = select(base.comic.turnSeconds, requested.comic.turnSeconds, current.comic.turnSeconds),
            scrollSpeed = select(base.comic.scrollSpeed, requested.comic.scrollSpeed, current.comic.scrollSpeed),
            brightness = select(base.comic.brightness, requested.comic.brightness, current.comic.brightness),
            contrast = select(base.comic.contrast, requested.comic.contrast, current.comic.contrast),
            whiteBalance = select(base.comic.whiteBalance, requested.comic.whiteBalance, current.comic.whiteBalance),
            sharpen = select(base.comic.sharpen, requested.comic.sharpen, current.comic.sharpen),
            descreen = select(base.comic.descreen, requested.comic.descreen, current.comic.descreen),
            skipRead = select(base.comic.skipRead, requested.comic.skipRead, current.comic.skipRead),
            skipDuplicates = select(base.comic.skipDuplicates, requested.comic.skipDuplicates, current.comic.skipDuplicates),
            flashOnTurn = select(base.comic.flashOnTurn, requested.comic.flashOnTurn, current.comic.flashOnTurn),
            trimMargins = select(base.comic.trimMargins, requested.comic.trimMargins, current.comic.trimMargins),
            pageGap = select(base.comic.pageGap, requested.comic.pageGap, current.comic.pageGap),
        ),
        pdf = current.pdf.copy(
            zoom = select(base.pdf.zoom, requested.pdf.zoom, current.pdf.zoom),
            pageWidth = select(base.pdf.pageWidth, requested.pdf.pageWidth, current.pdf.pageWidth),
            fit = select(base.pdf.fit, requested.pdf.fit, current.pdf.fit),
            flow = select(base.pdf.flow, requested.pdf.flow, current.pdf.flow),
            lockHorizontal = select(base.pdf.lockHorizontal, requested.pdf.lockHorizontal, current.pdf.lockHorizontal),
            turnSeconds = select(base.pdf.turnSeconds, requested.pdf.turnSeconds, current.pdf.turnSeconds),
            scrollSpeed = select(base.pdf.scrollSpeed, requested.pdf.scrollSpeed, current.pdf.scrollSpeed),
            paper = select(base.pdf.paper, requested.pdf.paper, current.pdf.paper),
            preserveColors = select(base.pdf.preserveColors, requested.pdf.preserveColors, current.pdf.preserveColors),
            rotation = select(base.pdf.rotation, requested.pdf.rotation, current.pdf.rotation),
            cropMargins = select(base.pdf.cropMargins, requested.pdf.cropMargins, current.pdf.cropMargins),
            cropLeft = select(base.pdf.cropLeft, requested.pdf.cropLeft, current.pdf.cropLeft),
            cropTop = select(base.pdf.cropTop, requested.pdf.cropTop, current.pdf.cropTop),
            cropRight = select(base.pdf.cropRight, requested.pdf.cropRight, current.pdf.cropRight),
            cropBottom = select(base.pdf.cropBottom, requested.pdf.cropBottom, current.pdf.cropBottom),
        ),
    )
}

fun changedReaderControls(before: ReaderPreferences, after: ReaderPreferences): Set<ReaderControl> = buildSet {
    if (before.appearance.theme != after.appearance.theme || before.appearance.eInk != after.appearance.eInk) add(ReaderControl.Theme)
    if (before.appearance.themeMode != after.appearance.themeMode) add(ReaderControl.SystemTheme)
    if (before.display.progressStyle != after.display.progressStyle) add(ReaderControl.ProgressStyle)
    if (before.display.showClock != after.display.showClock) add(ReaderControl.Clock)
    if (before.interaction.keepScreenAwake != after.interaction.keepScreenAwake) add(ReaderControl.KeepAwake)
    if (before.interaction.swipePageTurn != after.interaction.swipePageTurn) add(ReaderControl.Swipe)
    if (before.interaction.volumeKeyPageTurn != after.interaction.volumeKeyPageTurn) add(ReaderControl.VolumeKeys)
    if (before.epub.writingMode != after.epub.writingMode) add(ReaderControl.WritingMode)
    if (before.epub.readingProgression != after.epub.readingProgression) add(ReaderControl.ReadingProgression)
    if (before.epub.design.wordSpacing != after.epub.design.wordSpacing) add(ReaderControl.TextDesign)
    if (before.epub.design.hyphens != after.epub.design.hyphens) add(ReaderControl.TextDesign)
    if (before.epub.design.ligatures != after.epub.design.ligatures) add(ReaderControl.TextDesign)
    if (before.epub.design.headingScale != after.epub.design.headingScale) add(ReaderControl.TextDesign)
    if (before.epub.design.ruby != after.epub.design.ruby) add(ReaderControl.TextDesign)
    if (before.epub.design.customMargins != after.epub.design.customMargins) add(ReaderControl.PageMargins)
    if (before.epub.design.marginTop != after.epub.design.marginTop) add(ReaderControl.PageMargins)
    if (before.epub.design.marginBottom != after.epub.design.marginBottom) add(ReaderControl.PageMargins)
    if (before.epub.design.marginLeft != after.epub.design.marginLeft) add(ReaderControl.PageMargins)
    if (before.epub.design.marginRight != after.epub.design.marginRight) add(ReaderControl.PageMargins)
    if (before.epub.design.columnGap != after.epub.design.columnGap) add(ReaderControl.PageMargins)
    if (before.epub.design.optimalLineLength != after.epub.design.optimalLineLength) add(ReaderControl.PageMargins)
    if (before.epub.design.imageFilter != after.epub.design.imageFilter) add(ReaderControl.Theme)
    if (before.epub.personal.fonts != after.epub.personal.fonts ||
        before.epub.personal.chineseFont != after.epub.personal.chineseFont ||
        before.epub.personal.latinFont != after.epub.personal.latinFont
    ) add(ReaderControl.FontFamily)
    if (before.epub.personal.paper != after.epub.personal.paper ||
        before.epub.personal.paperImage != after.epub.personal.paperImage ||
        before.epub.personal.themes != after.epub.personal.themes ||
        before.epub.personal.day != after.epub.personal.day ||
        before.epub.personal.night != after.epub.personal.night
    ) add(ReaderControl.Theme)
    if (before.epub.fontSize != after.epub.fontSize) add(ReaderControl.FontSize)
    if (before.epub.fontFamily != after.epub.fontFamily) add(ReaderControl.FontFamily)
    if (before.epub.fontWeight != after.epub.fontWeight) add(ReaderControl.FontWeight)
    if (before.epub.lineHeight != after.epub.lineHeight) add(ReaderControl.LineHeight)
    if (before.epub.pageMargin != after.epub.pageMargin) add(ReaderControl.PageMargins)
    if (before.epub.pageWidth != after.epub.pageWidth) add(ReaderControl.PageWidth)
    if (before.epub.flow != after.epub.flow) add(ReaderControl.ReadingMode)
    if (before.epub.spreadMode != after.epub.spreadMode) add(ReaderControl.Spread)
    if (before.epub.pageTurnAnimation != after.epub.pageTurnAnimation) add(ReaderControl.CommandAnimation)
    if (before.epub.typography.paragraphIndent != after.epub.typography.paragraphIndent) add(ReaderControl.ParagraphIndent)
    if (before.epub.typography.paragraphSpacing != after.epub.typography.paragraphSpacing) add(ReaderControl.ParagraphSpacing)
    if (before.epub.typography.textAlign != after.epub.typography.textAlign) add(ReaderControl.TextAlignment)
    if (before.epub.typography.preservePublisherStyles != after.epub.typography.preservePublisherStyles) add(ReaderControl.PublisherStyles)
    if (before.epub.optimization.enabled != after.epub.optimization.enabled) add(ReaderControl.SmartOptimization)
    if (before.epub.optimization.deduplicateIndent != after.epub.optimization.deduplicateIndent) add(ReaderControl.DeduplicateIndent)
    if (before.epub.optimization.indentUnindented != after.epub.optimization.indentUnindented) add(ReaderControl.IndentUnindented)
    if (before.comic.flow != after.comic.flow) add(ReaderControl.ReadingMode)
    if (before.comic.spreadMode != after.comic.spreadMode) add(ReaderControl.Spread)
    if (before.comic.pageTurnAnimation != after.comic.pageTurnAnimation) add(ReaderControl.CommandAnimation)
    if (before.comic.zoom != after.comic.zoom) add(ReaderControl.ComicZoom)
    if (before.comic.imageFit != after.comic.imageFit) add(ReaderControl.ComicFit)
    if (before.comic.imageVariant != after.comic.imageVariant) add(ReaderControl.ComicQuality)
    if (before.comic.pageWidth != after.comic.pageWidth) add(ReaderControl.PageWidth)
    if (before.comic.widePageMode != after.comic.widePageMode) add(ReaderControl.ComicWidePage)
    if (before.comic.verticalPaging != after.comic.verticalPaging) add(ReaderControl.ComicVerticalPaging)
    if (before.comic.stripInset != after.comic.stripInset) add(ReaderControl.ComicStripInset)
    if (before.comic.stripGap != after.comic.stripGap) add(ReaderControl.ComicStripGap)
    if (before.comic.turnSeconds != after.comic.turnSeconds) add(ReaderControl.ComicTurnSeconds)
    if (before.comic.scrollSpeed != after.comic.scrollSpeed) add(ReaderControl.ComicScrollSpeed)
    if (before.comic.brightness != after.comic.brightness) add(ReaderControl.ComicBrightness)
    if (before.comic.contrast != after.comic.contrast) add(ReaderControl.ComicContrast)
    if (before.comic.whiteBalance != after.comic.whiteBalance) add(ReaderControl.ComicWhiteBalance)
    if (before.comic.sharpen != after.comic.sharpen) add(ReaderControl.ComicSharpen)
    if (before.comic.descreen != after.comic.descreen) add(ReaderControl.ComicDescreen)
    if (before.comic.skipRead != after.comic.skipRead) add(ReaderControl.ComicSkipRead)
    if (before.comic.skipDuplicates != after.comic.skipDuplicates) add(ReaderControl.ComicSkipDuplicates)
    if (before.comic.flashOnTurn != after.comic.flashOnTurn) add(ReaderControl.ComicFlashOnTurn)
    if (before.comic.trimMargins != after.comic.trimMargins) add(ReaderControl.ComicTrimMargins)
    if (before.comic.direction != after.comic.direction) add(ReaderControl.ComicDirection)
    if (before.comic.coverSingle != after.comic.coverSingle) add(ReaderControl.ComicCoverSingle)
    if (before.comic.pageGap != after.comic.pageGap) add(ReaderControl.ComicPageGap)
    if (before.pdf.zoom != after.pdf.zoom) add(ReaderControl.PdfZoom)
    if (before.pdf.fit != after.pdf.fit) add(ReaderControl.PdfFit)
    if (before.pdf.flow != after.pdf.flow) add(ReaderControl.PdfFlow)
    if (before.pdf.lockHorizontal != after.pdf.lockHorizontal) add(ReaderControl.PdfLockHorizontal)
    if (before.pdf.turnSeconds != after.pdf.turnSeconds) add(ReaderControl.PdfTurnSeconds)
    if (before.pdf.scrollSpeed != after.pdf.scrollSpeed) add(ReaderControl.PdfScrollSpeed)
    if (before.pdf.paper != after.pdf.paper) add(ReaderControl.PdfPaper)
    if (before.pdf.preserveColors != after.pdf.preserveColors) add(ReaderControl.PdfPreserveColors)
    if (before.pdf.rotation != after.pdf.rotation) add(ReaderControl.PdfRotation)
    if (before.pdf.cropMargins != after.pdf.cropMargins ||
        before.pdf.cropLeft != after.pdf.cropLeft || before.pdf.cropTop != after.pdf.cropTop ||
        before.pdf.cropRight != after.pdf.cropRight || before.pdf.cropBottom != after.pdf.cropBottom
    ) add(ReaderControl.PdfCrop)
    if (before.epub.letterSpacing != after.epub.letterSpacing) {
        add(if (after.epub.letterSpacing < 0) ReaderControl.NegativeLetterSpacing else ReaderControl.LetterSpacing)
    }
}
