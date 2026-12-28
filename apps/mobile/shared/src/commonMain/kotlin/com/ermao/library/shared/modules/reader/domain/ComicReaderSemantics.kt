package com.ermao.library.shared.modules.reader.domain

import kotlin.math.floor
import kotlin.time.TimeSource

/** Only time spent looking at a ready spread counts towards its next turn. */
class ComicTurnClock {
    private var unit = -1
    private var interval = 0
    private var elapsed = 0L
    private var started: TimeSource.Monotonic.ValueTimeMark? = null

    private fun runningMs() = started?.elapsedNow()?.inWholeMilliseconds ?: 0L

    fun remainingMs(seconds: Int): Long =
        (seconds * 1000L - if (interval == seconds) elapsed + runningMs() else 0L).coerceAtLeast(0L)

    fun begin(index: Int, seconds: Int): Long {
        if (unit != index || interval != seconds) reset()
        unit = index
        interval = seconds
        if (started == null) started = TimeSource.Monotonic.markNow()
        return remainingMs(seconds)
    }

    fun pause() {
        elapsed += runningMs()
        started = null
    }

    fun reset() {
        started = null
        unit = -1
        elapsed = 0L
    }
}


/** The position stays relative to the image, independent of screen width and zoom. */
class ComicScrollPosition(val offset: Double, val height: Double, val viewport: Double) {
    val withinPage = if (height > viewport && viewport > 0) (offset / height).coerceIn(0.0, 1.0) else 0.0
    val extent = if (height > viewport && viewport > 0) 1 - viewport / height else 0.0
    val atBottom = offset + viewport >= height - ReaderNavigationPolicy.SCROLL_BOUNDARY_EPSILON_CSS_PIXELS

    fun canScroll(forward: Boolean): Boolean = extent > 0 &&
        if (forward) !atBottom else offset > ReaderNavigationPolicy.SCROLL_BOUNDARY_EPSILON_CSS_PIXELS

    fun nextOffset(forward: Boolean): Double {
        if (!canScroll(forward)) return withinPage
        val step = viewport * ReaderNavigationPolicy.SCROLL_VIEWPORT_FRACTION / height
        return (withinPage.coerceAtMost(extent) + if (forward) step else -step).coerceIn(0.0, extent)
    }

    fun progress(pageIndex: Int, pageCount: Int): Double {
        if (extent <= 0) return if (pageCount <= 1) 1.0 else pageIndex.toDouble() / (pageCount - 1)
        val fraction = if (atBottom) 1.0 else (withinPage / extent).coerceIn(0.0, 1.0)
        return (pageIndex + fraction) / pageCount.coerceAtLeast(1)
    }
}

/** Only a new, horizontal drag that starts at the boundary can leave a magnified page. */
object ComicEdgePan {
    fun outward(dx: Double, dy: Double, atLeft: Boolean, atRight: Boolean): Boolean =
        kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.15 && ((dx > 0 && atLeft) || (dx < 0 && atRight))
}

/** A physical page keeps its identity across SDKs, layouts and reading directions. */
data class ComicPageReference(val pageIndex: Int, val resourceHref: String) {
    val bookmarkId: String get() = "comic:position:${resourceHref.pageHref()}:$pageIndex"
}

/** Native adapters decode their SDK Locator and only pass its link and optional one-based position. */
class ComicPageIndex(readingOrder: List<String>) {
    private val pages = readingOrder.mapIndexed(::ComicPageReference)
    private val byHref = pages.groupBy { it.resourceHref.pageHref() }

    fun resolve(href: String, position: Int): ComicPageReference? {
        val page = if (position > 0) pages.getOrNull(position - 1) else null
        val group = byHref[href.pageHref()] ?: return page
        // Several consecutive images can share one EPUB/MOBI spine link.
        return page?.takeIf { it.resourceHref.pageHref() == href.pageHref() } ?: group.first()
    }

    fun resolveChapter(href: String, progression: Double): ComicPageReference? {
        val group = byHref[href.pageHref()] ?: return null
        return group[(progression * group.size).toInt().coerceIn(0, group.lastIndex)]
    }

    fun chapterProgression(pageIndex: Int): Double {
        val page = pages.getOrNull(pageIndex) ?: return 0.0
        val group = byHref.getValue(page.resourceHref.pageHref())
        return group.indexOf(page).toDouble() / group.size
    }
}

/** Platform parsers provide visible body text and ordered local image references. */
object ImageBookChapter {
    // The standard progression tracks the reading line within the image.
    // This extra Readium location lets the ebook navigator restore the same
    // illustration without rescanning other chapters during a cold start.
    const val progressionKey = "chapterProgression"

    fun savedProgression(value: Double): Double = value.takeIf { it in 0.0..1.0 } ?: 0.0

    fun hasText(text: String): Boolean = text.any { !it.isWhitespace() && it != '\u200b' && it != '\ufeff' }

    fun isImage(mediaType: String): Boolean = mediaType.startsWith("image/", ignoreCase = true)

    fun ignoreElement(name: String): Boolean = name.lowercase() in ignored
    private val ignored = setOf("style", "script", "head", "title", "desc")
}

private fun String.pageHref() = substringBefore('#').substringBefore('?')

/**
 * The rule used to turn a canonical reading order into paged comic spreads.
 *
 * This is deliberately not persisted.  The persisted `coverSingle` preference
 * is the wire-level contract; this value is the renderer-neutral interpretation
 * of that preference.
 */
enum class ComicPairingPolicy {
    PairedFromFirst,
    CoverSingle,
}

/**
 * Viewport facts needed by the comic layout policy.
 *
 * The dimensions are renderer logical units.  They are intentionally not
 * treated as source-image pixels; a platform adapter may map its density-aware
 * viewport into these units before asking for a plan.
 */
data class ComicViewport(
    val width: Int,
    val height: Int,
    val wide: Boolean = true,
) {
    init {
        require(width > 0) { "Comic viewport width must be positive" }
        require(height > 0) { "Comic viewport height must be positive" }
    }
}

/**
 * The complete effective comic presentation.  Native clients render this
 * value; they must not reinterpret `ReaderComicPreferences` independently.
 */
data class ComicPresentationPlan(
    val units: List<ComicDisplayUnit>,
    val unitIndex: Int,
    val pageCount: Int,
    val flow: ReaderReadingMode,
    val spreadMode: ReaderComicSpreadMode,
    val pairingPolicy: ComicPairingPolicy,
    val direction: ReaderComicDirection,
    /** The exact logical page requested by the user, even when the spread anchor differs. */
    val currentPageIndex: Int,
    val anchorPageIndex: Int,
    val logicalPageIndices: List<Int>,
    val previousAnchor: Int?,
    val nextAnchor: Int?,
    val progress: Double,
    val cachePageIndices: List<Int>,
    val preloadPageIndices: List<Int>,
    val imageFit: ReaderComicImageFit,
    val imageVariant: ReaderComicImageVariant,
    val zoom: Double,
    val effectivePageWidth: Int,
    val pageGap: Int,
    val decodeMaxWidth: Int,
    val decodeMaxHeight: Int,
    val animatePageTurn: Boolean,
) {
    init {
        require(pageCount > 0) { "Comic presentation requires at least one page" }
        require(currentPageIndex in 0 until pageCount)
        require(anchorPageIndex in 0 until pageCount)
        require(logicalPageIndices.isNotEmpty())
        require(logicalPageIndices.all { it in 0 until pageCount })
        require(previousAnchor == null || previousAnchor in 0 until pageCount)
        require(nextAnchor == null || nextAnchor in 0 until pageCount)
        require(progress.isFinite() && progress in 0.0..1.0)
        require(effectivePageWidth > 0)
        require(if (flow == ReaderReadingMode.Paged) pageGap in setOf(0, 8, 16, 24) else pageGap in 0..80)
        require(decodeMaxWidth > 0 && decodeMaxHeight > 0)
    }

    fun canTurn(forward: Boolean, position: ComicScrollPosition?): Boolean {
        val adjacent = if (forward) nextAnchor else previousAnchor
        return adjacent != null || (flow == ReaderReadingMode.ContinuousScroll && position?.canScroll(forward) == true)
    }
}

data class ComicPresentationInput(
    val pageCount: Int,
    val preferences: ReaderComicPreferences = ReaderComicPreferences(),
    val currentPageIndex: Int = 0,
    val viewport: ComicViewport,
    /** Canonical hrefs are required to validate an exact RestoreLocation command. */
    val resourceHrefs: List<String> = emptyList(),
    val reducedMotion: Boolean = false,
) {
    init {
        require(pageCount > 0) { "Comic page count must be positive" }
        require(currentPageIndex >= 0) { "Comic page index must not be negative" }
        require(resourceHrefs.isEmpty() || resourceHrefs.size == pageCount) {
            "Comic resource href metadata must cover every page"
        }
        require(resourceHrefs.all(String::isNotBlank)) { "Comic resource href metadata contains a blank href" }
    }
}

sealed interface ComicNavigationCommand {
    data object First : ComicNavigationCommand
    data object Last : ComicNavigationCommand
    data object Next : ComicNavigationCommand
    data object Previous : ComicNavigationCommand
    data class GoToIndex(val pageIndex: Int) : ComicNavigationCommand
    data class GoToProgress(val progression: Double) : ComicNavigationCommand
    data class RestoreLocation(val location: ComicReaderLocation) : ComicNavigationCommand
    data object Retry : ComicNavigationCommand
}

enum class ComicNavigationOutcome {
    Moved,
    NoOp,
    RetryRequested,
    InvalidLocation,
}

data class ComicNavigationResult(
    val outcome: ComicNavigationOutcome,
    val plan: ComicPresentationPlan,
) {
    val moved: Boolean
        get() = outcome == ComicNavigationOutcome.Moved
}

/** One stop in reading order. A split illustration has two stops and a single physical identity. */
data class ComicDisplayUnit(
    val logicalPages: List<Int>,
    val visualPages: List<Int>,
    val slice: String,
) {
    val anchor: Int get() = logicalPages.first()
}

private class ComicDisplayLayout(
    input: ComicPresentationInput,
    wide: Set<Int>,
    singles: Set<Int>,
) {
    val units: List<ComicDisplayUnit>
    private val firstUnit = IntArray(input.pageCount)

    init {
        val prefs = input.preferences
        val paged = prefs.flow == ReaderReadingMode.Paged
        val mode = if (paged) prefs.spreadMode else ReaderComicSpreadMode.Single
        val pairing = if (prefs.coverSingle) ComicPairingPolicy.CoverSingle else ComicPairingPolicy.PairedFromFirst
        val starts = comicSpreadStarts(comicOrderedPages(input.pageCount), mode, pairing, wide + singles)
        units = buildList {
            for ((index, start) in starts.withIndex()) {
                val end = starts.getOrNull(index + 1) ?: input.pageCount
                val pages = (start until end).toList()
                for (page in pages) firstUnit[page] = size
                if (paged && start in wide && prefs.widePageMode != ReaderComicWidePageMode.Whole) {
                    val left = prefs.widePageMode == ReaderComicWidePageMode.LeftFirst
                    add(ComicDisplayUnit(pages, pages, if (left) "left" else "right"))
                    add(ComicDisplayUnit(pages, pages, if (left) "right" else "left"))
                } else {
                    val visual = if (prefs.direction == ReaderComicDirection.RightToLeft) pages.asReversed() else pages
                    add(ComicDisplayUnit(pages, visual, "whole"))
                }
            }
        }
    }

    fun indexOf(page: Int, slice: String): Int {
        val first = firstUnit[page]
        return if (units.getOrNull(first + 1)?.let { it.anchor == page && it.slice == slice } == true) first + 1 else first
    }
}

/**
 * Pure state machine for a comic surface.  It owns logical page movement and
 * effective layout only; persistence, network requests and native views stay
 * behind their existing application/platform ports.
 */
class ComicReaderRuntime(input: ComicPresentationInput) {
    private var inputState: ComicPresentationInput = input

    private var keepLastUnit = false
    private var widePages = emptySet<Int>()
    private var singlePages = emptySet<Int>()
    private var layout = ComicDisplayLayout(input, widePages, singlePages)
    var plan: ComicPresentationPlan = comicPresentationPlan(input, layout, null)
        private set

    fun dispatch(command: ComicNavigationCommand): ComicNavigationResult {
        if (command == ComicNavigationCommand.Retry) {
            return ComicNavigationResult(ComicNavigationOutcome.RetryRequested, plan)
        }
        if (command is ComicNavigationCommand.RestoreLocation && !canRestore(command.location)) {
            return ComicNavigationResult(ComicNavigationOutcome.InvalidLocation, plan)
        }
        val unitIndex = when (command) {
            ComicNavigationCommand.First -> 0
            ComicNavigationCommand.Last -> layout.units.lastIndex
            ComicNavigationCommand.Next -> (plan.unitIndex + 1).coerceAtMost(layout.units.lastIndex)
            ComicNavigationCommand.Previous -> (plan.unitIndex - 1).coerceAtLeast(0)
            else -> null
        }
        if (unitIndex != null) return navigateToUnit(unitIndex)
        val target = when (command) {
            is ComicNavigationCommand.GoToIndex -> command.pageIndex
                .coerceIn(0, inputState.pageCount - 1)
            is ComicNavigationCommand.GoToProgress -> comicPageForProgress(
                command.progression,
                comicOrderedPages(inputState.pageCount),
            )
            is ComicNavigationCommand.RestoreLocation -> command.location.pageIndex
                .coerceIn(0, inputState.pageCount - 1)
            else -> return ComicNavigationResult(ComicNavigationOutcome.NoOp, plan)
        }
        return move(target, null)
    }

    fun navigateToUnit(unitIndex: Int): ComicNavigationResult {
        val unit = layout.units.getOrNull(unitIndex)
            ?: return ComicNavigationResult(ComicNavigationOutcome.InvalidLocation, plan)
        if (unitIndex == plan.unitIndex) return ComicNavigationResult(ComicNavigationOutcome.NoOp, plan)
        return move(unit.anchor, unitIndex)
    }

    private fun move(target: Int, unitIndex: Int?): ComicNavigationResult {
        keepLastUnit = false
        val nextInput = inputState.copy(currentPageIndex = target)
        val nextPlan = comicPresentationPlan(nextInput, layout, unitIndex)
        val outcome = if (nextPlan.unitIndex == plan.unitIndex &&
            nextPlan.currentPageIndex == plan.currentPageIndex
        ) {
            ComicNavigationOutcome.NoOp
        } else {
            ComicNavigationOutcome.Moved
        }
        inputState = nextInput
        plan = nextPlan
        return ComicNavigationResult(outcome, nextPlan)
    }

    private fun canRestore(location: ComicReaderLocation): Boolean {
        val expectedHref = inputState.resourceHrefs.getOrNull(location.pageIndex) ?: return false
        return expectedHref == location.resourceHref
    }

    /** Archive dimensions may arrive after the page was restored. The final slice is still the landing point. */
    fun openAtVolumeEnd(): ComicPresentationPlan {
        dispatch(ComicNavigationCommand.Last)
        keepLastUnit = true
        return plan
    }

    fun setPageGroups(wide: List<Int>, singles: List<Int>): ComicPresentationPlan {
        widePages = wide.toSet()
        singlePages = singles.toSet()
        return regroup()
    }

    fun setSinglePages(singles: List<Int>): ComicPresentationPlan {
        singlePages = singles.toSet()
        return regroup()
    }

    fun recordWidePage(pageIndex: Int): ComicPresentationPlan {
        if (pageIndex in widePages || pageIndex !in 0 until inputState.pageCount) return plan
        widePages = widePages + pageIndex
        val prefs = inputState.preferences
        if (prefs.flow != ReaderReadingMode.Paged ||
            (prefs.spreadMode == ReaderComicSpreadMode.Single && prefs.widePageMode == ReaderComicWidePageMode.Whole)
        ) return plan
        return regroup()
    }

    private fun regroup(): ComicPresentationPlan {
        val slice = layout.units[plan.unitIndex].slice
        layout = ComicDisplayLayout(inputState, widePages, singlePages)
        val index = if (keepLastUnit) layout.units.lastIndex else layout.indexOf(plan.currentPageIndex, slice)
        plan = comicPresentationPlan(inputState, layout, index)
        return plan
    }

    fun update(
        preferences: ReaderComicPreferences = inputState.preferences,
        viewport: ComicViewport = inputState.viewport,
        reducedMotion: Boolean = inputState.reducedMotion,
    ): ComicPresentationPlan {
        val previous = inputState.preferences
        inputState = inputState.copy(
            preferences = preferences,
            viewport = viewport,
            reducedMotion = reducedMotion,
            currentPageIndex = inputState.currentPageIndex,
        )
        if (previous.flow != preferences.flow || previous.coverSingle != preferences.coverSingle ||
            previous.direction != preferences.direction || previous.spreadMode != preferences.spreadMode ||
            previous.widePageMode != preferences.widePageMode
        ) return regroup()
        plan = comicPresentationPlan(inputState, layout, plan.unitIndex)
        return plan
    }
}

fun comicOrderedPages(pageCount: Int): List<Int> {
    require(pageCount >= 0) { "Comic page count must not be negative" }
    return List(pageCount) { it }
}

fun comicSpreadStarts(
    orderedPages: List<Int>,
    mode: ReaderComicSpreadMode,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
    singlePages: Set<Int> = emptySet(),
): List<Int> {
    if (mode == ReaderComicSpreadMode.Single) return orderedPages.toList()
    return buildList {
        var index = 0
        while (index < orderedPages.size) {
            val page = orderedPages[index]
            add(page)
            val paired = !(index == 0 && pairing == ComicPairingPolicy.CoverSingle) &&
                page !in singlePages && orderedPages.getOrNull(index + 1) !in singlePages
            index += if (paired) 2 else 1
        }
    }
}

fun comicNormalizePage(
    orderedPages: List<Int>,
    page: Int,
    mode: ReaderComicSpreadMode,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): Int {
    if (orderedPages.isEmpty()) return 0
    val clamped = page.coerceIn(orderedPages.first(), orderedPages.last())
    if (mode == ReaderComicSpreadMode.Single) return clamped
    if (pairing == ComicPairingPolicy.CoverSingle) {
        val index = orderedPages.indexOf(clamped)
        if (index <= 0) return orderedPages.first()
        return orderedPages[if (index % 2 == 1) index else index - 1]
    }
    val firstPage = orderedPages.first()
    return if ((clamped - firstPage) % 2 == 0) clamped else clamped - 1
}

fun comicAdjacentSpreadPage(
    orderedPages: List<Int>,
    page: Int,
    mode: ReaderComicSpreadMode,
    offset: Int,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): Int {
    require(offset == -1 || offset == 1) { "Comic spread offset must be -1 or 1" }
    val starts = comicSpreadStarts(orderedPages, mode, pairing)
    val current = comicNormalizePage(orderedPages, page, mode, pairing)
    val index = maxOf(0, starts.indexOf(current))
    return starts.getOrNull(index + offset) ?: current
}

fun comicLastSpreadPage(
    orderedPages: List<Int>,
    mode: ReaderComicSpreadMode,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): Int = comicSpreadStarts(orderedPages, mode, pairing).lastOrNull() ?: 0

fun comicSpreadPages(
    orderedPages: List<Int>,
    page: Int,
    mode: ReaderComicSpreadMode,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): List<Int> {
    val normalized = comicNormalizePage(orderedPages, page, mode, pairing)
    val index = orderedPages.indexOf(normalized)
    if (index < 0) return emptyList()
    if (mode == ReaderComicSpreadMode.Single) return listOf(normalized)
    if (pairing == ComicPairingPolicy.CoverSingle && index == 0) return listOf(normalized)
    return orderedPages.drop(index).take(2)
}

/** Reverses only the visual slots for RTL; logical progression remains stable. */
fun comicVisualPages(
    orderedPages: List<Int>,
    page: Int,
    mode: ReaderComicSpreadMode,
    direction: ReaderComicDirection,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): List<Int> {
    val pages = comicSpreadPages(orderedPages, page, mode, pairing)
    return if (direction == ReaderComicDirection.RightToLeft) pages.asReversed() else pages
}

fun comicCacheWindow(
    orderedPages: List<Int>,
    page: Int,
    mode: ReaderComicSpreadMode,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): List<Int> {
    val current = comicNormalizePage(orderedPages, page, mode, pairing)
    val previous = comicAdjacentSpreadPage(orderedPages, current, mode, -1, pairing)
    val next = comicAdjacentSpreadPage(orderedPages, current, mode, 1, pairing)
    return (comicSpreadPages(orderedPages, previous, mode, pairing) +
        comicSpreadPages(orderedPages, current, mode, pairing) +
        comicSpreadPages(orderedPages, next, mode, pairing)).distinct().sorted()
}

fun comicPreloadWindow(
    orderedPages: List<Int>,
    page: Int,
    mode: ReaderComicSpreadMode,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): List<Int> {
    val current = comicNormalizePage(orderedPages, page, mode, pairing)
    val visible = comicSpreadPages(orderedPages, current, mode, pairing).toSet()
    val previous = comicAdjacentSpreadPage(orderedPages, current, mode, -1, pairing)
    val next = comicAdjacentSpreadPage(orderedPages, current, mode, 1, pairing)
    return (comicSpreadPages(orderedPages, next, mode, pairing) +
        comicSpreadPages(orderedPages, previous, mode, pairing)).distinct().filterNot(visible::contains)
}

fun comicPagePercent(
    page: Int,
    orderedPages: List<Int>,
    mode: ReaderComicSpreadMode = ReaderComicSpreadMode.Single,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): Double {
    if (orderedPages.isEmpty()) return 0.0
    if (orderedPages.size == 1) return 100.0
    val visibleLastPage = comicSpreadPages(orderedPages, page, mode, pairing).lastOrNull() ?: page
    val index = maxOf(0, orderedPages.indexOf(visibleLastPage))
    return (index.toDouble() / (orderedPages.size - 1).toDouble()) * 100.0
}

/** Maps a normalized progression to the same rounded logical page as Web. */
fun comicPageForProgress(progression: Double, orderedPages: List<Int>): Int {
    if (orderedPages.isEmpty()) return 0
    val normalized = if (progression.isFinite()) progression.coerceIn(0.0, 1.0) else 0.0
    // JavaScript Math.round is floor(value + 0.5) for this non-negative range;
    // kotlin.math.round uses ties-to-even and would diverge at exact halves.
    val index = floor(normalized * (orderedPages.size - 1).toDouble() + 0.5).toInt()
    return orderedPages.getOrElse(index) { orderedPages.first() }
}

fun comicPresentationPlan(input: ComicPresentationInput): ComicPresentationPlan =
    comicPresentationPlan(input, ComicDisplayLayout(input, emptySet(), emptySet()), null)

private fun comicPresentationPlan(
    input: ComicPresentationInput,
    layout: ComicDisplayLayout,
    requestedUnit: Int?,
): ComicPresentationPlan {
    val paginated = input.preferences.flow == ReaderReadingMode.Paged
    val spreadMode = if (paginated) input.preferences.spreadMode else ReaderComicSpreadMode.Single
    val pairing = if (input.preferences.coverSingle) {
        ComicPairingPolicy.CoverSingle
    } else {
        ComicPairingPolicy.PairedFromFirst
    }
    val currentPage = input.currentPageIndex.coerceIn(0, input.pageCount - 1)
    val index = requestedUnit ?: layout.indexOf(currentPage, "whole")
    val unit = layout.units[index]
    val logicalPages = unit.logicalPages
    val previous = layout.units.getOrNull(index - 1)
    val next = layout.units.getOrNull(index + 1)
    val adjacent = (next?.logicalPages.orEmpty() + previous?.logicalPages.orEmpty()).distinct()
    val availableWidth = if (paginated) input.viewport.width
        else (input.viewport.width - 2 * input.preferences.stripInset).coerceAtLeast(1)
    val effectivePageWidth = if (input.viewport.wide) minOf(input.preferences.pageWidth, availableWidth) else availableWidth
    val effectiveGap = when {
        !paginated -> input.preferences.stripGap
        spreadMode == ReaderComicSpreadMode.Double -> input.preferences.pageGap
        else -> 0
    }
    val effectiveImageFit = if (paginated) input.preferences.imageFit else ReaderComicImageFit.Width
    return ComicPresentationPlan(
        units = layout.units,
        unitIndex = index,
        pageCount = input.pageCount,
        flow = input.preferences.flow,
        spreadMode = spreadMode,
        pairingPolicy = pairing,
        direction = input.preferences.direction,
        currentPageIndex = currentPage,
        anchorPageIndex = unit.anchor,
        logicalPageIndices = logicalPages,
        previousAnchor = previous?.anchor,
        nextAnchor = next?.anchor,
        progress = if (input.pageCount == 1) 1.0 else logicalPages.last().toDouble() / (input.pageCount - 1),
        cachePageIndices = (logicalPages + adjacent).distinct().sorted(),
        preloadPageIndices = adjacent.filterNot(logicalPages::contains),
        imageFit = effectiveImageFit,
        imageVariant = input.preferences.imageVariant,
        zoom = input.preferences.zoom,
        effectivePageWidth = effectivePageWidth,
        pageGap = effectiveGap,
        decodeMaxWidth = effectivePageWidth,
        decodeMaxHeight = input.viewport.height,
        // The flag also covers programmatic smooth scrolling in continuous
        // mode.  Reduced motion always wins on every navigation surface.
        animatePageTurn = input.preferences.pageTurnAnimation == ReaderPageTurnAnimation.Slide &&
            !input.reducedMotion,
    )
}
