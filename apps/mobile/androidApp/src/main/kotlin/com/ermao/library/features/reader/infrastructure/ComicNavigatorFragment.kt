package com.ermao.library.features.reader.infrastructure

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.radzivon.bartoshyk.avif.coder.Coder
import com.radzivon.bartoshyk.avif.coder.PreferredColorConfig
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.rememberScrollable2DState
import androidx.compose.foundation.gestures.scrollable2D
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.ermao.library.features.reader.application.AutoReading
import com.ermao.library.features.reader.application.ComicPageActions
import com.ermao.library.shared.modules.reader.ComicImageTreatment
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.ScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.ermao.library.shared.modules.reader.ComicPageRegion
import com.ermao.library.shared.modules.reader.ComicScrollPosition
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.ermao.library.shared.modules.reader.ComicEdgePan
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import com.ermao.library.R
import com.ermao.library.features.reader.application.readerAnimationsEnabled
import com.ermao.library.shared.modules.reader.ComicGuidedPage
import com.ermao.library.shared.modules.reader.ReaderComicPreferences
import com.ermao.library.shared.modules.reader.ReaderComicSpreadMode
import com.ermao.library.shared.modules.reader.ReaderComicWidePageMode
import com.ermao.library.shared.modules.reader.ReaderReadingMode
import com.ermao.library.shared.modules.reader.ComicNavigationCommand
import com.ermao.library.shared.modules.reader.ComicPresentationInput
import com.ermao.library.shared.modules.reader.ComicPresentationPlan
import com.ermao.library.shared.modules.reader.ComicReaderRuntime
import com.ermao.library.shared.modules.reader.ComicViewport
import com.ermao.library.shared.modules.reader.ReaderComicDirection
import com.ermao.library.shared.modules.reader.ReaderComicImageFit
import com.ermao.library.shared.modules.reader.ReaderComicPage
import com.ermao.library.shared.modules.reader.ReaderError
import com.ermao.library.shared.modules.reader.ReaderErrorCode
import com.ermao.library.shared.modules.reader.ReaderLocation
import com.ermao.library.shared.modules.reader.ReaderPreferences
import com.ermao.library.shared.modules.reader.comicNavigationGoToIndex
import com.ermao.library.shared.modules.reader.comicNavigationGoToProgress
import com.ermao.library.shared.modules.reader.comicNavigationNext
import com.ermao.library.shared.modules.reader.comicNavigationPrevious
import com.ermao.library.shared.modules.reader.readerSafetyComicPageMaxBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.ThrowableError
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Publication
import kotlin.math.roundToInt

internal class ComicNavigatorFragment : Fragment() {
    private var publication: Publication? = null
    private var imageLinks: List<org.readium.r2.shared.publication.Link>? = null
    private var pages: List<ReaderComicPage> = emptyList()
    private var onError: (ReaderError) -> Unit = {}
    private var revisionExpired = false
    private var onUnhandledTap: (Float, Float) -> Unit = { _, _ -> }
    private lateinit var actions: ComicPageActions
    private lateinit var bookTitle: String
    private lateinit var volumeTitle: String
    private var onWindow: (List<Int>) -> Unit = {}
    private val pageFrames = mutableMapOf<Pair<Int, String>, Rect>()
    private val imageFrames = mutableMapOf<Pair<Int, String>, Pair<LayoutCoordinates, ComicPageRegion>>()
    private var viewportFrame: LayoutCoordinates? = null
    private lateinit var guide: MutableStateFlow<ComicGuidedPage?>
    private val temporary = MutableStateFlow<Pair<Int, Bitmap>?>(null)
    val originalIndex: Int? get() = temporary.value?.first
    private val boundary = MutableStateFlow<Pair<Long, Double>?>(null)
    private enum class PageState { Ready, Failed }
    private val settled = MutableStateFlow<Map<Int, PageState>>(emptyMap())

    suspend fun awaitVisiblePages(): Boolean = combine(presentation, settled) { view, pages ->
        val visible = view?.plan?.logicalPageIndices.orEmpty()
        when {
            visible.any { pages[it] == PageState.Failed } -> false
            visible.isNotEmpty() && visible.all { pages[it] == PageState.Ready } -> true
            else -> null
        }
    }.first { it != null } == true

    suspend fun showOriginal(index: Int, bytes: ByteArray): Boolean {
        val current = publication ?: return false
        val image = withContext(Dispatchers.Default) {
            decodeComicBitmap(bytes, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        }
        if (publication !== current || index !in pageFrames.keys.map { it.first }) return false
        temporary.value = index to image
        return true
    }

    private fun toolsAt(point: Offset) {
        val page = pageFrames.entries.firstOrNull { it.value.contains(point) }?.key?.first
        actions.openPageTools(page ?: focusedPageIndex)
    }

    private fun effectiveComic(preferences: ReaderPreferences): ReaderComicPreferences =
        if (guide.value == null) preferences.comic else preferences.comic.copy(
            flow = ReaderReadingMode.Paged, spreadMode = ReaderComicSpreadMode.Single,
            widePageMode = ReaderComicWidePageMode.Whole, zoom = 1.0, trimMargins = false,
        )

    private fun doubleTap(point: Offset, zoom: () -> Unit) {
        if (!actions.doubleTapGuide.value) {
            zoom()
            return
        }
        val viewport = viewportFrame?.takeIf { it.isAttached } ?: return
        val root = viewport.localToRoot(point)
        val hit = pageFrames.entries.firstOrNull { it.value.contains(root) }?.key ?: return
        val (coordinates, area) = imageFrames[hit] ?: return
        if (!coordinates.isAttached || coordinates.size.width <= 0 || coordinates.size.height <= 0) return
        val local = coordinates.localPositionOf(viewport, point)
        val x = local.x.toDouble() / coordinates.size.width
        val y = local.y.toDouble() / coordinates.size.height
        if (x in 0.0..1.0 && y in 0.0..1.0) {
            setGuided(true, ComicGuidedPage(hit.first, 0, area.left + x * (area.right - area.left), area.top + y * (area.bottom - area.top)))
        }
    }

    fun setGuided(enabled: Boolean, target: ComicGuidedPage = ComicGuidedPage(focusedPageIndex)) {
        val current = runtime ?: return
        if (enabled == (guide.value != null) || target.page !in pages.indices) return
        actions.automatic.stop()
        actions.closePageTools()
        boundary.value = null
        scrollPosition = null
        if (target.page != focusedPageIndex) pageOffset = 0.0
        guide.value = target.takeIf { enabled }
        current.update(preferences = effectiveComic(preferenceState.value))
        focusedPageIndex = target.page
        publishPlan(current.dispatch(comicNavigationGoToIndex(target.page)).plan, navigate = true)
    }

    private val preferenceState = MutableStateFlow(ReaderPreferences())
    private val _presentation = MutableStateFlow<Presentation?>(null)
    val presentation: StateFlow<Presentation?> = _presentation.asStateFlow()
    val currentProgress: Double
        get() = _presentation.value?.progress ?: 0.0
    private var pageOffset = 0.0
    private var restoringOffset = false
    private var scrollPosition: ComicScrollPosition? = null
    private val _currentLocation = MutableStateFlow<ReaderLocation?>(null)
    val currentLocation: StateFlow<ReaderLocation?> = _currentLocation.asStateFlow()
    private var runtime: ComicReaderRuntime? = null
    private var viewport = ComicViewport(width = 600, height = 800, wide = false)
    private var focusedPageIndex = 0
    private val decodedPages = mutableMapOf<Int, Bitmap>()
    private val pageLoads = mutableMapOf<Int, Mutex>()

    fun configure(
        publication: Publication,
        pages: List<ReaderComicPage>,
        preferences: ReaderPreferences,
        initialPageIndex: Int,
        onUnhandledTap: (Float, Float) -> Unit,
        actions: ComicPageActions,
        bookTitle: String,
        volumeTitle: String,
        onWindow: (List<Int>) -> Unit,
        onError: (ReaderError) -> Unit,
        singlePages: List<Int> = emptyList(),
        initialOffset: Double = 0.0,
        startAtEnd: Boolean = false,
        imageLinks: List<org.readium.r2.shared.publication.Link>? = null,
        guideState: MutableStateFlow<ComicGuidedPage?> = MutableStateFlow(null),
    ) {
        check(runtime == null) { "Comic navigator is already configured" }
        require(pages.isNotEmpty()) { "Comic navigator requires pages" }
        this.imageLinks = imageLinks
        this.publication = publication
        this.pages = pages
        focusedPageIndex = initialPageIndex.coerceIn(0, pages.lastIndex)
        pageOffset = initialOffset
        restoringOffset = initialOffset > 0
        this.onError = onError
        this.onUnhandledTap = onUnhandledTap
        this.actions = actions
        this.guide = guideState
        this.bookTitle = bookTitle
        this.volumeTitle = volumeTitle
        this.onWindow = onWindow
        preferenceState.value = preferences
        runtime = ComicReaderRuntime(
            ComicPresentationInput(
                pageCount = pages.size,
                preferences = effectiveComic(preferences),
                currentPageIndex = focusedPageIndex,
                viewport = viewport,
                resourceHrefs = pages.map(ReaderComicPage::resourceHref),
                reducedMotion = !preferences.readerAnimationsEnabled(ValueAnimator.areAnimatorsEnabled()),
            ),
        )
        val wide = pages.filter { (it.width ?: 0) > (it.height ?: Int.MAX_VALUE) }.map { it.pageIndex }
        val reader = requireNotNull(runtime)
        val plan = reader.setPageGroups(wide, singlePages)
        publishPlan(if (startAtEnd) reader.openAtVolumeEnd() else plan)
    }

    fun setSinglePages(pages: List<Int>) {
        publishPlan(requireNotNull(runtime).setSinglePages(pages))
    }

    private fun imageReady(pageIndex: Int, bitmap: Bitmap) {
        val current = runtime ?: return
        if (bitmap.width > bitmap.height) {
            val old = current.plan
            val grouped = current.recordWidePage(pageIndex)
            if (old.units != grouped.units) publishPlan(grouped)
        }
    }

    fun updatePreferences(preferences: ReaderPreferences) {
        val current = checkNotNull(runtime) { "Comic navigator is not configured" }
        if (preferenceState.value.comic.flow != preferences.comic.flow) {
            pageOffset = 0.0
            restoringOffset = false
            scrollPosition = null
        }
        val old = preferenceState.value.comic
        if (old.direction != preferences.comic.direction || old.widePageMode != preferences.comic.widePageMode ||
            old.imageVariant != preferences.comic.imageVariant
        ) guide.value = guide.value?.pending()
        preferenceState.value = preferences
        val updated = current.update(
            preferences = effectiveComic(preferences),
            viewport = viewport,
            reducedMotion = !preferences.readerAnimationsEnabled(ValueAnimator.areAnimatorsEnabled()),
        )
        publishPlan(updated)
    }

    fun replacePublication(publication: Publication, preferences: ReaderPreferences) {
        checkNotNull(runtime) { "Comic navigator is not configured" }
        this.publication = publication
        decodedPages.clear()
        pageLoads.clear()
        temporary.value = null
        settled.value = emptyMap()
        updatePreferences(preferences)
    }

    fun updateViewport(width: Int, height: Int, wide: Boolean, reducedMotion: Boolean) {
        val current = runtime ?: return
        val safeWidth = width.coerceAtLeast(1)
        val safeHeight = height.coerceAtLeast(1)
        val nextViewport = ComicViewport(safeWidth, safeHeight, wide)
        if (nextViewport == viewport && current.plan.animatePageTurn ==
            (preferenceState.value.comic.pageTurnAnimation ==
                com.ermao.library.shared.modules.reader.ReaderPageTurnAnimation.Slide && !reducedMotion)
        ) return
        viewport = nextViewport
        publishPlan(current.update(viewport = viewport, reducedMotion = reducedMotion))
    }

    fun goBackward(animated: Boolean): Boolean = turn(forward = false, animated)

    fun goForward(animated: Boolean): Boolean = turn(forward = true, animated)

    private fun turn(forward: Boolean, animated: Boolean): Boolean {
        val stop = guide.value
        if (stop != null) {
            if (stop.panel == null && settled.value[stop.page] != PageState.Failed) return false
            stop.step(forward)?.let {
                guide.value = it
                return true
            }
            val page = stop.page + if (forward) 1 else -1
            if (page !in pages.indices) return actions.turnVolume(forward)
            return dispatch(comicNavigationGoToIndex(page), animated = false, last = !forward)
        }
        val position = scrollPosition
        if (position != null && position.canScroll(forward)) {
            val target = position.nextOffset(forward)
            val moved = (target - position.withinPage) * position.height / position.viewport
            val line = if (forward) 1.0 - moved else -moved
            boundary.value = System.nanoTime() to line.coerceIn(0.0, 1.0)
            return goTo(focusedPageIndex, animated = false, offset = target)
        }
        val view = presentation.value ?: return false
        if (if (forward) view.atEnd else view.atStart) return actions.turnVolume(forward)
        return dispatch(if (forward) comicNavigationNext() else comicNavigationPrevious(), animated,
            offset = if (!forward && position != null) 1.0 else 0.0)
    }

    fun goTo(pageIndex: Int, animated: Boolean, offset: Double = 0.0): Boolean =
        dispatch(comicNavigationGoToIndex(pageIndex), animated, offset)

    fun goToProgress(progression: Double, animated: Boolean): Boolean =
        dispatch(comicNavigationGoToProgress(progression), animated, if (pages.size == 1) progression * (scrollPosition?.extent ?: 0.0) else 0.0)

    fun release() {
        publication = null
        viewportFrame = null
        imageFrames.clear()
        pageFrames.clear()
        decodedPages.clear()
        pageLoads.clear()
        temporary.value = null
        settled.value = emptyMap()
        pages = emptyList()
        runtime = null
        _presentation.value = null
        _currentLocation.value = null
    }

    override fun onCreateView(
        inflater: android.view.LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: android.os.Bundle?,
    ): View {
        checkNotNull(runtime) { "Comic navigator is not configured" }
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { ComicNavigatorContent(this@ComicNavigatorFragment) }
        }
    }

    private fun dispatch(command: ComicNavigationCommand, animated: Boolean, offset: Double = 0.0, last: Boolean = false): Boolean {
        val current = runtime ?: return false
        val result = current.dispatch(command)
        val nextOffset = if (result.plan.flow == com.ermao.library.shared.modules.reader.ReaderReadingMode.ContinuousScroll) offset else 0.0
        val moved = result.moved || (command != comicNavigationNext() && command != comicNavigationPrevious() && pageOffset != nextOffset)
        if (!moved) return false
        // Publish the new reading line and its percentage together. The lazy list's
        // remeasurement runs after the location observer has saved this navigation.
        scrollPosition = scrollPosition?.takeIf { focusedPageIndex == result.plan.currentPageIndex }?.let {
            ComicScrollPosition(nextOffset * it.height, it.height, it.viewport)
        }
        focusedPageIndex = result.plan.currentPageIndex
        if (guide.value != null) guide.value = ComicGuidedPage(focusedPageIndex, if (last) -1 else 0)
        pageOffset = nextOffset
        restoringOffset = nextOffset > 0
        publishPlan(result.plan, animated, navigate = true)
        return true
    }

    private fun publishPlan(next: ComicPresentationPlan, animated: Boolean = false, navigate: Boolean = false) {
        if (originalIndex !in next.logicalPageIndices) temporary.value = null
        onWindow(next.cachePageIndices)
        val retained = next.cachePageIndices.toSet()
        if (settled.value.keys.any { it !in retained }) settled.value = settled.value.filterKeys { it in retained }
        decodedPages.keys.retainAll(retained)
        pageLoads.keys.retainAll(retained)
        val pageIndex = focusedPageIndex.takeIf { it in next.logicalPageIndices } ?: next.anchorPageIndex
        val continuous = next.flow == com.ermao.library.shared.modules.reader.ReaderReadingMode.ContinuousScroll
        val progress = if (continuous) {
            scrollPosition?.progress(pageIndex, pages.size) ?: (pageIndex + pageOffset) / pages.size
        } else next.progress
        _presentation.value = Presentation(
            next, animated, scrollTarget = next.anchorPageIndex.takeIf { navigate }, targetOffset = pageOffset,
            progress = progress,
            position = scrollPosition,
        )
        focusedPageIndex = pageIndex
        val page = pages.getOrNull(pageIndex) ?: return
        _currentLocation.value = com.ermao.library.shared.modules.reader.ComicReaderLocation(
            resourceHref = page.resourceHref,
            pageIndex = page.pageIndex,
            progression = pageOffset,
        )
    }

    private fun onVisibleUnit(index: Int, offset: Double = 0.0) {
        if (guide.value != null) return
        val current = runtime ?: return
        if (index == current.plan.unitIndex) return
        val result = current.navigateToUnit(index)
        if (result.moved) {
            focusedPageIndex = result.plan.currentPageIndex
            pageOffset = offset
            publishPlan(result.plan)
        }
    }

    private fun recordScroll(index: Int, position: ComicScrollPosition, userScroll: Boolean) {
        if (guide.value != null) return
        if (userScroll) {
            restoringOffset = false
            scrollPosition = position
            onVisibleUnit(index, position.withinPage)
        }
        val state = _presentation.value ?: return
        if (state.plan.currentPageIndex != index) return
        scrollPosition = position
        _presentation.value = state.copy(
            progress = position.progress(index, pages.size),
            position = position,
        )
        if (!userScroll || pageOffset == position.withinPage) return
        pageOffset = position.withinPage
        val current = _currentLocation.value as? com.ermao.library.shared.modules.reader.ComicReaderLocation ?: return
        _currentLocation.value = current.copy(progression = pageOffset)
    }

    data class Presentation(
        val plan: ComicPresentationPlan,
        val animated: Boolean,
        val scrollTarget: Int?,
        val targetOffset: Double = 0.0,
        val progress: Double,
        val position: ComicScrollPosition?,
    ) {
        val atStart: Boolean get() = !plan.canTurn(false, position)
        val atEnd: Boolean get() = !plan.canTurn(true, position) &&
            (plan.flow != com.ermao.library.shared.modules.reader.ReaderReadingMode.ContinuousScroll || position != null)
    }

    companion object {
        private const val MAX_DECODE_DIMENSION_PX = 8192
    }

    @Composable
    private fun ComicNavigatorContent(fragment: ComicNavigatorFragment) {
        val presentation by fragment.presentation.collectAsState()
        val preferences by fragment.preferenceState.collectAsState()
        val currentPresentation = presentation ?: return
        val currentPlan = currentPresentation.plan
        val guided by guide.collectAsState()
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { viewportFrame = it }
                .testTag("comic-viewport")
                .background(Color.Transparent),
        ) {
            val width = maxWidth.value.toInt().coerceAtLeast(1)
            val height = maxHeight.value.toInt().coerceAtLeast(1)
            val wide = maxWidth > 640.dp
            val reducedMotion = !preferences.readerAnimationsEnabled(ValueAnimator.areAnimatorsEnabled())
            LaunchedEffect(width, height, wide, reducedMotion) {
                fragment.updateViewport(width, height, wide, reducedMotion)
            }
            val units = remember(fragment.pages, currentPlan.units) {
                currentPlan.units.map { unit ->
                    RenderUnit(unit.anchor, unit.visualPages.map { fragment.pages[it] }, unit.slice)
                }
            }
            if (units.isEmpty()) return@BoxWithConstraints
            val playback by actions.automatic.state.collectAsState()
            val playing = playback == AutoReading.Running
            val paged = currentPlan.flow == com.ermao.library.shared.modules.reader.ReaderReadingMode.Paged
            val finished by settled.collectAsState()
            val visibleReady = currentPlan.logicalPageIndices.all { finished[it] == PageState.Ready }
            val visibleFailure = currentPlan.logicalPageIndices.any { finished[it] == PageState.Failed }
            LaunchedEffect(playing, paged, visibleReady, visibleFailure, currentPlan.unitIndex, preferences.comic.turnSeconds) {
                if (playing && visibleFailure) actions.automatic.stop()
                else if (playing && paged && visibleReady) {
                    val clock = actions.automatic.clock
                    try {
                        delay(clock.begin(currentPlan.unitIndex, preferences.comic.turnSeconds))
                    } finally {
                        clock.pause()
                    }
                    if (actions.automatic.state.value == AutoReading.Running) {
                        clock.reset()
                        if (!goForward(currentPlan.animatePageTurn)) actions.automatic.stop()
                    }
                }
            }
            val stop = guided
            if (stop != null) {
                key(stop.page, currentPlan.imageVariant) {
                    ComicPageImage(fragment, fragment.pages[stop.page], "whole", currentPlan,
                        Modifier.fillMaxSize().background(Color.Black), stop)
                }
            } else when (currentPlan.flow) {
                com.ermao.library.shared.modules.reader.ReaderReadingMode.Paged -> key(units) {
                    // Keep the pager's count, item keys and remembered position
                    // in the same layout when single/spread grouping changes.
                    PaginatedComic(
                        fragment = fragment,
                        units = units,
                        plan = currentPlan,
                        animated = currentPresentation.animated,
                        preferences = preferences,
                    )
                }
                com.ermao.library.shared.modules.reader.ReaderReadingMode.ContinuousScroll ->
                    ContinuousComic(
                        fragment = fragment,
                        units = units,
                        presentation = currentPresentation,
                    )
            }
            val mark by boundary.collectAsState()
            LaunchedEffect(mark) {
                if (mark != null) {
                    delay(850)
                    boundary.value = null
                }
            }
            val linePosition = mark?.second
            if (!paged && linePosition != null) {
                Box(Modifier.offset { IntOffset(0, (maxHeight * linePosition.toFloat()).roundToPx()) }
                    .fillMaxWidth().height(2.dp).background(androidx.compose.material3.MaterialTheme.colorScheme.primary)
                    .testTag("comic-reading-line"))
            }
            var prior by remember { mutableIntStateOf(currentPlan.unitIndex) }
            var flash by remember { mutableStateOf<Color?>(null) }
            LaunchedEffect(currentPlan.unitIndex, preferences.comic.flashOnTurn, paged) {
                val changed = prior != currentPlan.unitIndex
                prior = currentPlan.unitIndex
                flash = null
                if (paged && changed && preferences.comic.flashOnTurn) {
                    flash = Color.Black
                    delay(70)
                    flash = Color.White
                    delay(70)
                    flash = null
                }
            }
            flash?.let { Box(Modifier.fillMaxSize().background(it).testTag("comic-ink-refresh")) }
        }
    }

    private data class RenderUnit(
        val anchorPageIndex: Int,
        val pages: List<ReaderComicPage>,
        val slice: String,
    )

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun PaginatedComic(
        fragment: ComicNavigatorFragment,
        units: List<RenderUnit>,
        plan: ComicPresentationPlan,
        animated: Boolean,
        preferences: ReaderPreferences,
    ) {
        val currentUnit = plan.unitIndex
        val vertical = preferences.comic.verticalPaging
        val completed by fragment.settled.collectAsState()
        val prefetch = if (plan.logicalPageIndices.all { it in completed }) 1 else 0
        val pagerState = rememberPagerState(
            initialPage = currentUnit,
            pageCount = { units.size },
        )
        var totalScale by remember(plan.zoom, plan.imageVariant) {
            mutableFloatStateOf(plan.zoom.toFloat())
        }
        var translationX by remember(plan.zoom, plan.imageVariant) { mutableFloatStateOf(0f) }
        var translationY by remember(plan.zoom, plan.imageVariant) { mutableFloatStateOf(0f) }
        LaunchedEffect(currentUnit) {
            // A paginated pinch belongs only to the current page/spread.
            totalScale = plan.zoom.toFloat()
            translationX = 0f
            translationY = 0f
        }
        LaunchedEffect(pagerState, units, currentUnit, plan.imageFit, plan.zoom, plan.pageGap, animated) {
            // A cancelled animation can settle on an intermediate page. Finish
            // the requested jump before accepting viewport reports, as in continuous mode.
            if (pagerState.currentPage != currentUnit || pagerState.currentPageOffsetFraction != 0f) {
                launch {
                    if (animated && plan.animatePageTurn) pagerState.animateScrollToPage(currentUnit)
                    else pagerState.scrollToPage(currentUnit)
                }.join()
            }
            snapshotFlow { pagerState.settledPage }
                .distinctUntilChanged()
                .collectLatest { index ->
                    // A newer command may already be published before recomposition cancels this observer.
                    if (fragment.presentation.value?.plan?.unitIndex == currentUnit) {
                        fragment.onVisibleUnit(index)
                    }
                }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val viewportWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val viewportHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
            fun panBy(panChange: Offset): Offset {
                val previous = Offset(translationX, translationY)
                val maxX = ((viewportWidthPx * totalScale) - viewportWidthPx)
                    .coerceAtLeast(0f) / 2f
                val maxY = ((viewportHeightPx * totalScale) - viewportHeightPx)
                    .coerceAtLeast(0f) / 2f
                translationX = (translationX + panChange.x).coerceIn(-maxX, maxX)
                translationY = (translationY + panChange.y).coerceIn(-maxY, maxY)
                return Offset(translationX, translationY) - previous
            }
            fun zoomAt(focus: Offset, scale: Float, pan: Offset = Offset.Zero) {
                val ratio = scale / totalScale
                val center = Offset(viewportWidthPx / 2, viewportHeightPx / 2)
                totalScale = scale
                panBy(pan + (center + Offset(translationX, translationY) - focus) * (ratio - 1f))
            }
            val viewportPan = rememberScrollable2DState { delta ->
                // This scroller is inside the scaled layer, like its image children.
                panBy(delta * totalScale) / totalScale
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(currentUnit, plan.zoom, plan.imageVariant, viewportWidthPx, viewportHeightPx) {
                        detectTapGestures(
                            onDoubleTap = { point -> fragment.doubleTap(point) { zoomAt(point, if (totalScale > 1f) 1f else 2f) } },
                            onLongPress = fragment::toolsAt,
                            onTap = { fragment.onUnhandledTap(it.x / viewportWidthPx, it.y / size.height.coerceAtLeast(1)) },
                        )
                    }
                    .pointerInput(currentUnit, plan, vertical, preferences.interaction.swipePageTurn, viewportWidthPx) {
                        if (!preferences.interaction.swipePageTurn) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (totalScale <= 1.0001f) return@awaitEachGesture
                            val limit = (if (vertical) viewportHeightPx else viewportWidthPx) * (totalScale - 1f) / 2
                            val movement = if (vertical) translationY else translationX
                            val left = movement >= limit - 1
                            val right = movement <= 1 - limit
                            if (!left && !right) return@awaitEachGesture
                            while (true) {
                                val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                                    ?: break // Never turn a page with a pinch or a remaining finger.
                                val drag = change.position - down.position
                                val delta = if (vertical) Offset(drag.y, drag.x) else drag
                                if (delta.getDistance() > viewConfiguration.touchSlop &&
                                    !ComicEdgePan.outward(delta.x.toDouble(), delta.y.toDouble(), left, right)
                                ) break
                                if (!change.pressed) {
                                    if (kotlin.math.abs(delta.x) >= 48.dp.toPx() &&
                                        change.uptimeMillis - down.uptimeMillis <= 900 &&
                                        ComicEdgePan.outward(delta.x.toDouble(), delta.y.toDouble(), left, right)
                                    ) {
                                        val next = (delta.x > 0) == (!vertical && plan.direction == ReaderComicDirection.RightToLeft)
                                        if (next) fragment.goForward(true) else fragment.goBackward(true)
                                    }
                                    break
                                }
                            }
                        }
                    }
                    .comicPinch(plan.zoom, plan.imageVariant) { focus, zoomChange, panChange ->
                        zoomAt(focus, comicTotalScaleAfterGesture(totalScale, zoomChange), panChange)
                    },
            ) {
                val pagerModifier = Modifier
                        .fillMaxSize()
                        .volumeSwipe(vertical, !vertical && plan.direction == ReaderComicDirection.RightToLeft,
                            enabled = { preferences.interaction.swipePageTurn && totalScale <= 1.0001f },
                            atStart = { !pagerState.canScrollBackward }, atEnd = { !pagerState.canScrollForward },
                            turn = actions::turnVolume)
                        .graphicsLayer {
                            scaleX = totalScale
                            scaleY = totalScale
                            this.translationX = translationX
                            this.translationY = translationY
                        }
                        .scrollable2D(viewportPan, enabled = totalScale > 1.0001f)
                val swipe = preferences.interaction.swipePageTurn && totalScale <= 1.0001f
                val pageKey: (Int) -> Any = { "${units[it].anchorPageIndex}-${units[it].slice}" }
                val render: @Composable (Int) -> Unit = { index ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        ComicRenderUnit(
                            fragment = fragment,
                            unit = units[index],
                            plan = plan,
                            modifier = Modifier.width(plan.effectivePageWidth.dp),
                        )
                    }
                }
                if (vertical) {
                    VerticalPager(state = pagerState, modifier = pagerModifier, userScrollEnabled = swipe,
                        beyondViewportPageCount = prefetch, key = pageKey) { render(it) }
                } else {
                    HorizontalPager(state = pagerState, modifier = pagerModifier, userScrollEnabled = swipe,
                        beyondViewportPageCount = prefetch, key = pageKey,
                        reverseLayout = plan.direction == ReaderComicDirection.RightToLeft) { render(it) }
                }
            }
        }
    }

    @Composable
    private fun ContinuousComic(
        fragment: ComicNavigatorFragment,
        units: List<RenderUnit>,
        presentation: Presentation,
    ) {
        val plan = presentation.plan
        // Continuous mode always has exactly one image per list item.
        val listState = rememberLazyListState(initialFirstVisibleItemIndex = plan.anchorPageIndex)
        LaunchedEffect(listState, units, presentation.scrollTarget, presentation.targetOffset, plan.effectivePageWidth) {
            // A visible-page update is progress, never an instruction to align its
            // top. Observe only after a requested jump, so intermediate pages
            // cannot cancel it. A finger can still interrupt the child scroll.
            presentation.scrollTarget?.let { target ->
                launch {
                    if (target == fragment.focusedPageIndex && presentation.targetOffset > 0 && listState.mostVisibleItemIndex() == target) return@launch
                    if (presentation.animated && plan.animatePageTurn) listState.animateScrollToItem(target)
                    else listState.scrollToItem(target)
                }.join()
            }
            var active = false
            var restoredHeight = 0
            snapshotFlow {
                val index = listState.mostVisibleItemIndex()
                val info = listState.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.index == index }
                val viewport = info.viewportEndOffset - info.viewportStartOffset
                if (item == null || viewport <= 0) null else VisibleComicPage(
                    index, info.viewportStartOffset - item.offset, item.size, viewport, listState.isScrollInProgress,
                )
            }.collect { item ->
                if (item == null) return@collect
                val userScroll = item.moving || active
                active = item.moving
                if (userScroll) restoredHeight = item.height
                val offset = fragment.pageOffset
                if (fragment.restoringOffset && !userScroll && item.index == fragment.focusedPageIndex && item.height != restoredHeight &&
                    item.height > item.viewport && offset > 0.0
                ) {
                    restoredHeight = item.height
                    val target = (item.height * offset).roundToInt().coerceAtMost(item.height - item.viewport)
                    if (kotlin.math.abs(item.offset - target) > 1) {
                        listState.scrollToItem(item.index, target)
                        return@collect
                    }
                }
                fragment.recordScroll(item.index, ComicScrollPosition(
                    item.offset.toDouble(), item.height.toDouble(), item.viewport.toDouble(),
                ), userScroll)
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val viewportWidth = maxWidth.value.roundToInt().coerceAtLeast(1)
            val viewportHeight = maxHeight.value.roundToInt().coerceAtLeast(1)
            var totalScale by remember(plan.zoom, plan.imageVariant) {
                mutableFloatStateOf(plan.zoom.toFloat())
            }
            val horizontalScrollState = remember(plan.zoom, plan.imageVariant) { ScrollState(0) }
            val baseStreamWidth = minOf(viewportWidth, plan.effectivePageWidth).coerceAtLeast(1)
            val density = LocalDensity.current
            val playback by actions.automatic.state.collectAsState()
            val playing = playback == AutoReading.Running
            val prefs by preferenceState.collectAsState()
            val loaded by settled.collectAsState()
            val visibleReady = loaded[plan.currentPageIndex] == PageState.Ready
            LaunchedEffect(playing, listState, prefs.comic.scrollSpeed, totalScale, visibleReady) {
                if (!playing || !visibleReady) return@LaunchedEffect
                val velocity = prefs.comic.scrollSpeed * density.density / totalScale
                var previous = withFrameNanos { it }
                while (actions.automatic.state.value == AutoReading.Running) {
                    val time = withFrameNanos { it }
                    if (!listState.canScrollForward) {
                        if (listState.layoutInfo.totalItemsCount > 0) actions.turnVolume(true)
                        actions.automatic.stop()
                        break
                    }
                    val distance = velocity * ((time - previous) / 1_000_000_000f)
                    previous = time
                    listState.scrollBy(distance)
                    val info = listState.layoutInfo
                    val index = listState.mostVisibleItemIndex()
                    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: continue
                    fragment.recordScroll(index, ComicScrollPosition(
                        (info.viewportStartOffset - item.offset).toDouble(), item.size.toDouble(),
                        (info.viewportEndOffset - info.viewportStartOffset).toDouble(),
                    ), userScroll = true)
                }
            }
            val streamWidthPx = with(density) { baseStreamWidth.dp.toPx() }
            val viewportWidthPx = with(density) { maxWidth.toPx() }
            var horizontalTarget by remember(horizontalScrollState) { mutableStateOf<Float?>(null) }
            fun zoomAt(focus: Offset, scale: Float, pan: Offset = Offset.Zero) {
                val before = maxOf(viewportWidthPx, streamWidthPx * totalScale)
                val after = maxOf(viewportWidthPx, streamWidthPx * scale)
                val left = horizontalTarget ?: horizontalScrollState.value.toFloat()
                horizontalTarget = (after / 2 + (left + focus.x - before / 2) * scale / totalScale - focus.x - pan.x)
                    .coerceIn(0f, (after - viewportWidthPx).coerceAtLeast(0f))
                listState.dispatchRawDelta(focus.y / totalScale - (focus.y + pan.y) / scale)
                totalScale = scale
            }
            LaunchedEffect(horizontalTarget, horizontalScrollState.maxValue) {
                val target = horizontalTarget?.roundToInt() ?: return@LaunchedEffect
                horizontalScrollState.scrollTo(target)
                if (target <= horizontalScrollState.maxValue + 1) horizontalTarget = null
            }
            val scaledWidth = (baseStreamWidth * totalScale).roundToInt()
                .coerceAtLeast(viewportWidth)
            val logicalHeight = (viewportHeight / totalScale).roundToInt().coerceAtLeast(1)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .volumeSwipe(vertical = true, rtl = false, enabled = { totalScale <= 1.0001f },
                        atStart = { !listState.canScrollBackward }, atEnd = { !listState.canScrollForward },
                        turn = actions::turnVolume)
                    .pointerInput(horizontalScrollState, streamWidthPx, viewportWidthPx) {
                        detectTapGestures(
                            onDoubleTap = { point -> fragment.doubleTap(point) { zoomAt(point, if (totalScale > 1f) 1f else 2f) } },
                            onLongPress = fragment::toolsAt,
                            onTap = { fragment.onUnhandledTap(it.x / viewportWidthPx, it.y / size.height.coerceAtLeast(1)) },
                        )
                    }
                    .comicPinch(plan.zoom, plan.imageVariant) { focus, zoomChange, panChange ->
                        zoomAt(focus, comicTotalScaleAfterGesture(totalScale, zoomChange), panChange)
                    }
                    .horizontalScroll(
                        state = horizontalScrollState,
                        enabled = scaledWidth > viewportWidth,
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .width(scaledWidth.dp)
                        .height(viewportHeight.dp),
                ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .wrapContentHeight(align = Alignment.Top, unbounded = true)
                        .requiredSize(baseStreamWidth.dp, logicalHeight.dp)
                        .graphicsLayer {
                            scaleX = totalScale
                            scaleY = totalScale
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        },
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(plan.pageGap.dp),
                        ) {
                            items(
                                items = units,
                                key = { it.anchorPageIndex },
                            ) { unit ->
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    ComicRenderUnit(
                                        fragment = fragment,
                                        unit = unit,
                                        plan = plan,
                                        modifier = Modifier.width(plan.effectivePageWidth.dp),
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
    private fun ComicRenderUnit(
        fragment: ComicNavigatorFragment,
        unit: RenderUnit,
        plan: ComicPresentationPlan,
        modifier: Modifier,
    ) {
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(plan.pageGap.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            unit.pages.forEach { page ->
                ComicPageImage(
                    fragment = fragment,
                    page = page,
                    slice = unit.slice,
                    plan = plan,
                    modifier = if (unit.pages.size > 1) Modifier.weight(1f) else Modifier.fillMaxWidth(),
                )
            }
        }
    }

    @Composable
    private fun ComicPageImage(
        fragment: ComicNavigatorFragment,
        page: ReaderComicPage,
        slice: String,
        plan: ComicPresentationPlan,
        modifier: Modifier,
        stop: ComicGuidedPage? = null,
    ) {
        val density = LocalDensity.current
        var loadError by remember(page.pageIndex, plan.imageVariant) { mutableStateOf<ReaderError?>(null) }
        var attempt by remember(page.pageIndex, plan.imageVariant) { mutableIntStateOf(0) }
        val frameKey = page.pageIndex to slice
        DisposableEffect(frameKey) {
            onDispose {
                pageFrames.remove(frameKey)
                imageFrames.remove(frameKey)
            }
        }
        val overlay by temporary.collectAsState()
        val loaded by settled.collectAsState()
        val canRequest = plan.flow != com.ermao.library.shared.modules.reader.ReaderReadingMode.Paged ||
            page.pageIndex in plan.logicalPageIndices || page.pageIndex in loaded ||
            plan.logicalPageIndices.all { it in loaded }
        val normal by androidx.compose.runtime.produceState<Bitmap?>(
            null,
            fragment.publication,
            page.pageIndex,
            plan.imageVariant,
            attempt,
            canRequest,
        ) {
            if (!canRequest) return@produceState
            val opened = fragment.publication ?: return@produceState
            if (fragment.revisionExpired) return@produceState
            value = null
            loadError = null
            value = try {
                pageLoads.getOrPut(page.pageIndex) { Mutex() }.withLock {
                    decodedPages[page.pageIndex] ?: loadComicPageBitmap(
                        opened, page,
                        with(density) { plan.decodeMaxWidth.dp.roundToPx() },
                        with(density) { plan.decodeMaxHeight.dp.roundToPx() },
                    ).also { image ->
                        currentCoroutineContext().ensureActive()
                        if (publication === opened && page.pageIndex in runtime?.plan?.cachePageIndices.orEmpty()) {
                            decodedPages[page.pageIndex] = image
                            imageReady(page.pageIndex, image)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ReaderOpenFailure) {
                loadError = failure.readerError
                null
            } catch (error: OutOfMemoryError) {
                loadError = ReaderError(ReaderErrorCode.ComicOutOfMemoryRisk)
                null
            } catch (_: Exception) {
                loadError = ReaderError(ReaderErrorCode.ComicPageDecodeFailed)
                null
            }
        }
        val bitmap = overlay?.takeIf { it.first == page.pageIndex }?.second ?: normal
        val failure = loadError
        LaunchedEffect(page.pageIndex, failure, normal, plan.cachePageIndices) {
            if ((normal != null || failure != null) && page.pageIndex in runtime?.plan?.cachePageIndices.orEmpty()) {
                val state = if (failure == null) PageState.Ready else PageState.Failed
                settled.value = settled.value + (page.pageIndex to state)
            }
        }
        val pageMessage = when (failure?.code) {
            ReaderErrorCode.ComicPageDecodeFailed -> R.string.reader_error_comic_page_decode
            ReaderErrorCode.ComicOutOfMemoryRisk -> R.string.reader_error_comic_memory
            null, ReaderErrorCode.PublicationChanged, ReaderErrorCode.Unauthorized, ReaderErrorCode.Forbidden -> null
            else -> R.string.reader_comic_load_failed
        }
        if (failure != null && pageMessage == null) {
            LaunchedEffect(failure) {
                if (failure.code == ReaderErrorCode.PublicationChanged) fragment.revisionExpired = true
                fragment.onError(failure)
            }
        }
        BoxWithConstraints(
            modifier = modifier
                .onGloballyPositioned { pageFrames[frameKey] = it.boundsInRoot() }
                .clip(RectangleShape)
                // Keep the initial scroll anchor while images are decoding. Spinner-sized
                // placeholders can collapse the whole list and clamp it back to page one.
                .heightIn(
                    min = if (
                        bitmap == null &&
                        plan.flow == com.ermao.library.shared.modules.reader.ReaderReadingMode.ContinuousScroll
                    ) plan.decodeMaxHeight.dp else 1.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap == null) {
                if (pageMessage == null) {
                    CircularProgressIndicator()
                } else {
                    val details = stringResource(R.string.reader_comic_issue_details, bookTitle, volumeTitle,
                        page.pageIndex + 1, failure?.safeContext?.get("code") ?: failure?.code?.wireValue.orEmpty())
                    val context = androidx.compose.ui.platform.LocalContext.current
                    androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(pageMessage), textAlign = TextAlign.Center)
                        FilledTonalButton(onClick = {
                            settled.value = settled.value - page.pageIndex
                            attempt++
                        }) {
                            Text(stringResource(R.string.reader_comic_retry, page.pageIndex + 1))
                        }
                        androidx.compose.material3.TextButton(onClick = {
                            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText(bookTitle, details))
                            android.widget.Toast.makeText(context, R.string.reader_comic_copy_issue_done, android.widget.Toast.LENGTH_SHORT).show()
                        }) { Text(stringResource(R.string.reader_comic_copy_issue)) }
                    }
                }
                return@BoxWithConstraints
            }
            val image = requireNotNull(bitmap)
            val preferences = fragment.preferenceState.collectAsState().value.comic
            val trim = preferences.trimMargins
            val treatment = remember(preferences.brightness, preferences.contrast, preferences.whiteBalance,
                preferences.sharpen, preferences.descreen) { ComicImageTreatment(preferences) }
            val context = androidx.compose.ui.platform.LocalContext.current
            val filtered by key(image) {
                androidx.compose.runtime.produceState(image, image, treatment.sharpen, treatment.descreen) {
                    value = if (treatment.sharpen || treatment.descreen) {
                        try {
                            withContext(Dispatchers.Default) { image.filterComicLines(treatment) }
                        } catch (_: OutOfMemoryError) {
                            currentCoroutineContext().ensureActive()
                            if (page.pageIndex in runtime?.plan?.logicalPageIndices.orEmpty()) {
                                android.widget.Toast.makeText(context, R.string.reader_comic_filter_memory, android.widget.Toast.LENGTH_LONG).show()
                            }
                            image
                        }
                    } else image
                }
            }
            val color = remember(treatment) { treatment.colorFilter() }
            if (stop != null) {
                GuidedComicImage(
                    image, filtered, color, stop, preferenceState.collectAsState().value, plan.animatePageTurn,
                    onResolved = { regions ->
                        val current = guide.value
                        if (current?.page == stop.page) guide.value = current.resolve(regions)
                    },
                    onTap = fragment.onUnhandledTap,
                    onStep = { fragment.turn(it, animated = false) },
                    onTools = { actions.openPageTools(stop.page) },
                    onExit = { fragment.setGuided(false) },
                )
                return@BoxWithConstraints
            }
            val region by androidx.compose.runtime.produceState(ComicPageRegion.Full, image, trim) {
                value = if (trim) withContext(Dispatchers.Default) { sampleComicPage(image) { gray, width, height -> ComicPageRegion.detect(gray, width, height) } } else ComicPageRegion.Full
            }
            val area = region.slice(slice)
            val x = (image.width * area.left).toInt().coerceIn(0, image.width - 1)
            val y = (image.height * area.top).toInt().coerceIn(0, image.height - 1)
            val sourceWidth = (kotlin.math.ceil(image.width * area.right).toInt() - x).coerceAtLeast(1)
            val sourceHeight = (kotlin.math.ceil(image.height * area.bottom).toInt() - y).coerceAtLeast(1)
            val viewportWidthPx = constraints.maxWidth.coerceAtLeast(1)
            val viewportHeightPx = if (constraints.hasBoundedHeight) {
                constraints.maxHeight.coerceAtLeast(1)
            } else {
                with(density) { plan.decodeMaxHeight.dp.roundToPx() }.coerceAtLeast(1)
            }
            val imageSize = imageSizeFor(
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                fit = plan.imageFit,
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
            )
            key(page.pageIndex, plan.imageVariant, plan.imageFit, plan.flow) {
                // Width/Height can exceed one viewport axis even at 100% zoom.
                // Measure that axis without the viewport cap and let native scroll
                // expose its edges; clipping width/height separately stretches pixels.
                var imageModifier: Modifier = Modifier
                if (imageSize.first > viewportWidthPx) {
                    imageModifier = imageModifier.horizontalScroll(rememberScrollState())
                }
                if (constraints.hasBoundedHeight && imageSize.second > viewportHeightPx) {
                    imageModifier = imageModifier.verticalScroll(rememberScrollState())
                }
                // ContinuousComic supplies unbounded height: its LazyColumn already
                // owns vertical movement, so no nested vertical scroller is installed.
                Image(
                    colorFilter = color,
                    painter = remember(filtered, x, y, sourceWidth, sourceHeight) {
                        BitmapPainter(filtered.asImageBitmap(), IntOffset(x, y), IntSize(sourceWidth, sourceHeight))
                    },
                    contentDescription = stringResource(R.string.reader_comic_page, page.pageIndex + 1),
                    contentScale = ContentScale.FillBounds,
                    modifier = imageModifier.requiredSize(
                        width = with(density) { imageSize.first.toDp() },
                        height = with(density) { imageSize.second.toDp() },
                    ).onGloballyPositioned { imageFrames[frameKey] = it to area },
                )
            }
        }
    }

    suspend fun preview(page: ReaderComicPage): Bitmap? =
        publication?.let { loadComicPageBitmap(it, page, 480, 480) }

    private suspend fun loadComicPageBitmap(
        publication: Publication,
        page: ReaderComicPage,
        maxWidthPx: Int,
        maxHeightPx: Int,
    ): Bitmap = withContext(Dispatchers.IO) {
        decodeComicBitmap(readBytes(page, publication), maxWidthPx, maxHeightPx)
    }

    suspend fun readBytes(page: ReaderComicPage, publication: Publication = requireNotNull(this.publication)): ByteArray =
        withContext(Dispatchers.IO) {
        val link = (imageLinks ?: publication.readingOrder).getOrNull(page.pageIndex)
            ?: error("Comic page is outside the publication reading order")
        val resource = publication.get(link)
            ?: error("Comic page resource is missing")
        val bytes = resource.read().getOrElse { failure ->
            val cause = (failure.cause as? ThrowableError<*>)?.throwable
            if (cause != null) throw cause
            error("Comic page resource could not be read")
        }
        require(bytes.isNotEmpty()) { "Comic page resource is empty" }
        require(bytes.size.toLong() <= readerSafetyComicPageMaxBytes()) { "Comic page exceeds safety budget" }
        bytes
    }

    fun decodeComicBitmap(bytes: ByteArray, maxWidthPx: Int, maxHeightPx: Int): Bitmap {
        // A recognized HEIF signature does not guarantee the bundled codec can read the image.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val platformSupported = bounds.outWidth > 0 && bounds.outHeight > 0
        val extended = if (!platformSupported && bytes.size >= 12 && bytes.decodeToString(4, 8) == "ftyp") {
            Coder().takeIf { it.isSupportedImage(bytes) }
        } else null
        val size = extended?.getSize(bytes)
        val width = size?.width ?: bounds.outWidth
        val height = size?.height ?: bounds.outHeight
        require(width > 0 && height > 0) { "Comic page image bounds are invalid" }
        val target = maxOf(maxWidthPx, maxHeightPx).coerceIn(1, MAX_DECODE_DIMENSION_PX)
        var sample = 1
        while (
            width / sample > target * 2 ||
            height / sample > target * 2
        ) {
            sample = (sample * 2).coerceAtMost(MAX_DECODE_DIMENSION_PX)
            if (sample == MAX_DECODE_DIMENSION_PX) break
        }
        if (extended != null) {
            return extended.decodeSampled(
                bytes, (width / sample).coerceAtLeast(1), (height / sample).coerceAtLeast(1),
                PreferredColorConfig.RGBA_8888,
            )
        }
        val decoded = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        )
        return decoded ?: error("Comic page image could not be decoded")
    }

    private fun imageSizeFor(
        sourceWidth: Int,
        sourceHeight: Int,
        fit: ReaderComicImageFit,
        viewportWidthPx: Int,
        viewportHeightPx: Int,
    ): Pair<Int, Int> {
        val aspect = sourceWidth.toFloat() / sourceHeight.toFloat().coerceAtLeast(1f)
        return when (fit) {
            ReaderComicImageFit.Width -> {
                val width = viewportWidthPx
                width to (width / aspect).toInt().coerceAtLeast(1)
            }
            ReaderComicImageFit.Height -> {
                val height = viewportHeightPx
                (height * aspect).toInt().coerceAtLeast(1) to height
            }
            ReaderComicImageFit.Contain -> {
                val width = minOf(viewportWidthPx.toFloat(), viewportHeightPx * aspect).toInt().coerceAtLeast(1)
                width to (width / aspect).toInt().coerceAtLeast(1)
            }
            ReaderComicImageFit.Original -> {
                val shrink = minOf(
                    1f,
                    viewportWidthPx.toFloat() / sourceWidth.coerceAtLeast(1),
                    viewportHeightPx.toFloat() / sourceHeight.coerceAtLeast(1),
                )
                (sourceWidth * shrink).toInt().coerceAtLeast(1) to
                    (sourceHeight * shrink).toInt().coerceAtLeast(1)
            }
        }
    }

    private data class VisibleComicPage(val index: Int, val offset: Int, val height: Int, val viewport: Int, val moving: Boolean)

    private fun androidx.compose.foundation.lazy.LazyListState.mostVisibleItemIndex(): Int {
        val viewportStart = layoutInfo.viewportStartOffset
        val viewportEnd = layoutInfo.viewportEndOffset
        return layoutInfo.visibleItemsInfo.maxByOrNull { item ->
            val visibleStart = maxOf(item.offset, viewportStart)
            val visibleEnd = minOf(item.offset + item.size, viewportEnd)
            (visibleEnd - visibleStart).coerceAtLeast(0)
        }?.index ?: firstVisibleItemIndex
    }
}

/** Observe only a fresh outward drag. Never treat an in-volume fling, a
 * remeasurement, a pinch or an automatically restored offset as a volume turn. */
private fun Modifier.volumeSwipe(
    vertical: Boolean, rtl: Boolean, enabled: () -> Boolean,
    atStart: () -> Boolean, atEnd: () -> Boolean, turn: (Boolean) -> Boolean,
): Modifier = pointerInput(vertical, rtl, enabled, atStart, atEnd) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!enabled()) return@awaitEachGesture
        val start = atStart()
        val end = atEnd()
        if (!start && !end) return@awaitEachGesture
        while (true) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
            if (change.id != down.id || !enabled()) break
            if (change.pressed) continue
            val drag = change.position - down.position
            val along = if (vertical) drag.y else drag.x
            val cross = if (vertical) drag.x else drag.y
            val intent = com.ermao.library.shared.modules.reader.ReaderVolumeSwipe.direction(
                (along / density).toDouble(), (cross / density).toDouble(), (change.uptimeMillis - down.uptimeMillis).toDouble(), rtl,
            ) ?: break
            val forward = intent == com.ermao.library.shared.modules.reader.ReaderPageTurnDirection.Next
            if ((if (forward) end && atEnd() else start && atStart()) && turn(forward)) change.consume()
            break
        }
    }
}

// Consume a multi-touch gesture before the pager/list sees the fingers
// moving in opposite directions. A remaining finger cannot start a turn.
@Composable
private fun Modifier.comicPinch(
    baseZoom: Double,
    variant: com.ermao.library.shared.modules.reader.ReaderComicImageVariant,
    transform: (Offset, Float, Offset) -> Unit,
): Modifier {
    val onTransform by androidx.compose.runtime.rememberUpdatedState(transform)
    return pointerInput(baseZoom, variant) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var pinch = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    pinch = true
                    if (event.changes.count { it.pressed && it.previousPressed } >= 2) {
                        onTransform(event.calculateCentroid(useCurrent = false), event.calculateZoom(), event.calculatePan())
                    }
                }
                if (pinch) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

private fun comicTotalScaleAfterGesture(currentScale: Float, zoomChange: Float): Float {
    val safeZoomChange = zoomChange.takeIf { it.isFinite() && it > 0f } ?: 1f
    return (currentScale * safeZoomChange).coerceIn(0.6f, 2.4f)
}
