@file:OptIn(org.readium.r2.shared.InternalReadiumApi::class)

package com.ermao.library.features.reader.infrastructure

import android.graphics.Bitmap
import android.graphics.PointF
import android.os.Bundle
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import kotlinx.coroutines.android.awaitFrame
import com.ermao.library.features.reader.application.AutoReading
import com.ermao.library.features.reader.application.ReaderPageAutoPlayback
import kotlinx.coroutines.delay
import com.ermao.library.features.reader.application.ReaderPdfTextTools
import com.ermao.library.shared.modules.reader.ReaderPdfBox
import com.ermao.library.shared.modules.reader.ReaderPdfCropMargins
import com.ermao.library.shared.modules.reader.ReaderPdfFit
import com.ermao.library.shared.modules.reader.ReaderPdfFlow
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import com.ermao.library.shared.modules.reader.ReaderSettingsCatalog
import androidx.lifecycle.lifecycleScope
import com.ermao.library.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readium.r2.navigator.OverflowableNavigator
import org.readium.r2.navigator.SimpleOverflow
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.pdf.PdfDocumentFragment
import org.readium.r2.navigator.pdf.PdfDocumentFragmentInput
import org.readium.r2.navigator.pdf.PdfEngineProvider
import org.readium.r2.navigator.preferences.Axis
import org.readium.r2.navigator.preferences.Configurable
import org.readium.r2.navigator.preferences.PreferencesEditor
import org.readium.r2.navigator.preferences.ReadingProgression
import org.readium.r2.navigator.util.SingleFragmentFactory
import org.readium.r2.navigator.util.createFragmentFactory
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Metadata
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.ReadError

internal data class ShukuPdfiumSettings(val page: ReaderPdfPreferences) : Configurable.Settings

internal data class ShukuPdfiumPreferences(val page: ReaderPdfPreferences? = null) :
    Configurable.Preferences<ShukuPdfiumPreferences> {
    override fun plus(other: ShukuPdfiumPreferences) = if (other.page == null) this else other
}

internal class ShukuPdfiumPreferencesEditor(initial: ShukuPdfiumPreferences) : PreferencesEditor<ShukuPdfiumPreferences> {
    override var preferences = initial
        private set
    override fun clear() { preferences = ShukuPdfiumPreferences() }
}

@OptIn(ExperimentalReadiumApi::class)
internal class ShukuPdfiumEngineProvider(
    private val document: ShukuPdfiumDocument,
    private val tools: ReaderPdfTextTools,
    private val onInteraction: () -> Unit,
    private val onDocument: (ShukuPdfiumDocumentFragment) -> Unit,
    private val restoreFocus: (Int) -> ReaderPdfPoint?,
    private val rememberViewport: (Int, ReaderPdfPoint, ReaderPdfPreferences?) -> Unit,
) : PdfEngineProvider<ShukuPdfiumSettings, ShukuPdfiumPreferences, ShukuPdfiumPreferencesEditor> {
    override fun createDocumentFragmentFactory(
        input: PdfDocumentFragmentInput<ShukuPdfiumSettings>,
    ): SingleFragmentFactory<ShukuPdfiumDocumentFragment> = createFragmentFactory {
        ShukuPdfiumDocumentFragment(
            document = document, tools = tools, onInteraction = onInteraction,
            href = input.href,
            initialPageIndex = input.pageIndex,
            settings = input.settings,
            initialFocus = restoreFocus(input.pageIndex),
            rememberViewport = rememberViewport,
            listener = object : ShukuPdfiumDocumentFragment.Listener {
                override fun onFailure(href: Url, error: Exception) {
                    input.navigatorListener?.onResourceLoadFailed(href, ReadError.Decoding(error))
                }

                override fun onTap(point: PointF): Boolean =
                    input.inputListener?.onTap(TapEvent(point)) ?: false
            },
        ).also(onDocument)
    }

    override fun computeSettings(metadata: Metadata, preferences: ShukuPdfiumPreferences): ShukuPdfiumSettings =
        ShukuPdfiumSettings(preferences.page ?: ReaderPdfPreferences())

    override fun computeOverflow(settings: ShukuPdfiumSettings): OverflowableNavigator.Overflow =
        if (settings.page.flow == ReaderPdfFlow.Continuous)
            SimpleOverflow(ReadingProgression.LTR, scroll = true, axis = Axis.VERTICAL)
        else SimpleOverflow(ReadingProgression.LTR, scroll = false, axis = Axis.HORIZONTAL)

    override fun createPreferenceEditor(
        publication: Publication,
        initialPreferences: ShukuPdfiumPreferences,
    ): ShukuPdfiumPreferencesEditor = ShukuPdfiumPreferencesEditor(initialPreferences)

    override fun createEmptyPreferences(): ShukuPdfiumPreferences = ShukuPdfiumPreferences()
}

@OptIn(ExperimentalReadiumApi::class)
internal class ShukuPdfiumDocumentFragment(
    private val document: ShukuPdfiumDocument,
    private val tools: ReaderPdfTextTools,
    private val onInteraction: () -> Unit,
    private val href: Url,
    initialPageIndex: Int,
    settings: ShukuPdfiumSettings,
    initialFocus: ReaderPdfPoint?,
    private val rememberViewport: (Int, ReaderPdfPoint, ReaderPdfPreferences?) -> Unit,
    private val listener: Listener?,
) : PdfDocumentFragment<ShukuPdfiumSettings>() {
    internal interface Listener {
        fun onFailure(href: Url, error: Exception)
        fun onTap(point: PointF): Boolean
    }

    private val pageMutex = Mutex()
    private val mutablePageIndex = kotlinx.coroutines.flow.MutableStateFlow(initialPageIndex)
    override val pageIndex: kotlinx.coroutines.flow.StateFlow<Int> = mutablePageIndex
    private lateinit var imageView: PdfPageImage
    fun redrawMarks() {
        strip?.redrawMarks()
        if (::imageView.isInitialized) imageView.invalidate()
    }
    private var renderJob: Job? = null
    private var prefetchJob: Job? = null
    private var bitmap: Bitmap? = null
    private var retryButton: View? = null
    private var stopped = false
    private var strip: AndroidPdfStrip? = null
    private var pageSettings = settings.page
    val currentFocus: ReaderPdfPoint? get() = focus
    fun turnStrip(forward: Boolean) = strip?.turn(forward) == true
    private var focus = initialFocus
    private var previousView = pageSettings.takeUnless { it.zoom == 1.0 }
    private val zoomSetting = ReaderSettingsCatalog.androidSettings.first { it.id == "pdfZoom" }
    private var layout: PdfPageLayout? = null
    private var renderedPage = -1
    private var renderedSettings: ReaderPdfPreferences? = null
    private var sampledPage = -1
    private var detected: ReaderPdfBox? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = FrameLayout(inflater.context).apply {
        // Leave the page margins transparent so the Reader canvas follows theme changes.
        imageView = PdfPageImage(context, tools).apply {
            scaleType = ImageView.ScaleType.MATRIX
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        addView(
            imageView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        installGestures(this)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) render(mutablePageIndex.value)
        }
    }

    fun followPassage(page: Int, box: ReaderPdfBox?): Boolean {
        val point = box?.let { ReaderPdfPoint((it.left + it.right) / 2, (it.top + it.bottom) / 2) }
        if (page == mutablePageIndex.value && point != null) {
            val current = strip?.layout(page) ?: layout
            if (current?.isVisible(point) == true) return true
        }
        return openAt(page, point)
    }

    suspend fun runAutomatic(owner: ReaderPageAutoPlayback) {
        var previous = 0L
        var published = 0L
        try {
            while (!stopped && view != null && owner.state.value == AutoReading.Running) {
                val time = awaitFrame()
                if (owner.state.value != AutoReading.Running || stopped || view == null) break
                val page = mutablePageIndex.value
                val continuous = strip
                when {
                    retryButton != null || continuous?.centerFailed == true -> owner.pause()
                    pageSettings.flow == ReaderPdfFlow.Continuous -> {
                        if (continuous?.centerReady != true) {
                            previous = 0L
                            continue
                        }
                        if (previous != 0L) {
                            val elapsed = (time - previous).coerceIn(0L, 100_000_000L) / 1e9
                            val distance = elapsed * pageSettings.scrollSpeed * resources.displayMetrics.density
                            if (distance > 0 && !continuous.pan(0.0, distance)) owner.stop()
                            if (time - published >= 500_000_000L) {
                                continuous.settle()
                                published = time
                            }
                        }
                        previous = time
                    }
                    renderedPage == page && layout != null -> {
                        try {
                            delay(owner.clock.begin(page, pageSettings.turnSeconds))
                        } finally {
                            owner.clock.pause()
                        }
                        if (owner.state.value == AutoReading.Running && page == mutablePageIndex.value) {
                            owner.clock.reset()
                            if (!goToPageIndex(page + 1, false)) owner.stop()
                        }
                    }
                }
            }
        } finally {
            if (!stopped && view != null && previous != 0L) strip?.settle()
            owner.pause()
        }
    }

    override fun goToPageIndex(index: Int, animated: Boolean): Boolean {
        if (stopped || index !in 0 until document.pageCount) return false
        if (index == mutablePageIndex.value) return true
        return openAt(index, null)
    }

    fun openAt(index: Int, anchor: ReaderPdfPoint?, preferences: ReaderPdfPreferences = pageSettings): Boolean {
        if (stopped || index !in 0 until document.pageCount || view == null) return false
        mutablePageIndex.value = index
        pageSettings = preferences
        focus = anchor
        if (anchor != null) rememberViewport(index, anchor, null)
        layout = null
        render(index)
        return true
    }

    override fun applySettings(settings: ShukuPdfiumSettings) {
        if (pageSettings == settings.page) return
        if (pageSettings.fit != settings.page.fit) focus = null
        pageSettings = settings.page
        if (pageSettings.zoom != 1.0) previousView = pageSettings
        // Wait for the new geometry before interpreting another gesture.
        layout = null
        render(mutablePageIndex.value)
    }

    override fun onDestroyView() {
        clearPage()
        super.onDestroyView()
    }

    fun stopReading() {
        stopped = true
        clearPage()
    }

    private fun clearPage() {
        if (!::imageView.isInitialized) return
        removeRetry()
        strip?.close()
        strip = null
        renderJob?.cancel()
        prefetchJob?.cancel()
        discardBitmap()
    }

    private fun discardBitmap() {
        imageView.setImageDrawable(null)
        bitmap?.recycle()
        bitmap = null
        layout = null
        renderedPage = -1
    }

    private fun removeRetry() {
        retryButton?.let { (view as? FrameLayout)?.removeView(it) }
        retryButton = null
    }

    private fun retryPage(index: Int, error: Throwable) {
        val parent = view as? FrameLayout ?: return
        if (stopped || index != mutablePageIndex.value) return
        discardBitmap()
        retryButton = parent.pdfRetryButton(index, error, android.view.Gravity.CENTER) { render(index) }
    }

    private fun rejectPublication(failure: ReaderOpenFailure) {
        listener?.onFailure(href, failure)
    }

    private fun render(index: Int) {
        if (stopped || !::imageView.isInitialized || imageView.width <= 0 || imageView.height <= 0 || view == null) return
        removeRetry()
        renderJob?.cancel()
        prefetchJob?.cancel()
        strip?.close()
        strip = null
        if (pageSettings.flow == ReaderPdfFlow.Continuous) {
            discardBitmap()
            imageView.visibility = View.INVISIBLE
            strip = AndroidPdfStrip(
                requireView() as FrameLayout, document, viewLifecycleOwner.lifecycleScope,
                index, pageSettings, focus, ::commitViewport, ::rejectPublication, tools,
            )
            strip?.refresh()
            return
        }
        imageView.visibility = View.VISIBLE
        renderJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                pageMutex.withLock {
                    val size = document.pageSize(index)
                    val w = size.widthPoints.toDouble()
                    val h = size.heightPoints.toDouble()
                    if (pageSettings.cropMargins == ReaderPdfCropMargins.Auto && sampledPage != index) {
                        detected = document.sampleCrop(index, w, h)
                        sampledPage = index
                    }
                    val next = PdfPageLayout(w, h, imageView.width, imageView.height, pageSettings, detected, focus)
                    val samePage = renderedPage == index && bitmap != null
                    if (samePage) show(next)
                    val desired = next.raster()
                    if (!samePage || bitmap?.width != desired.width || bitmap?.height != desired.height ||
                        renderedSettings?.paper != pageSettings.paper || renderedSettings?.preserveColors != pageSettings.preserveColors
                    ) {
                        val rendered = document.renderPage(index, desired.width, desired.height, pageSettings)
                        if (index != mutablePageIndex.value || view == null) {
                            rendered.recycle()
                            return@launch
                        }
                        val previous = bitmap
                        bitmap = rendered
                        renderedPage = index
                        renderedSettings = pageSettings
                        imageView.page = index
                        imageView.setImageBitmap(rendered)
                        imageView.contentDescription = getString(R.string.reader_pdf_page_description, index + 1, document.pageCount)
                        show(next)
                        previous?.recycle()
                    }
                    if (focus != next.focusAfterLayout) {
                        focus = next.focusAfterLayout
                        rememberViewport(index, next.focusAfterLayout, null)
                    }
                    if (!samePage) {
                        val neighbor = (index + 1).takeIf { it < document.pageCount }
                            ?: (index - 1).takeIf { it >= 0 }
                        if (neighbor != null) prefetchJob = viewLifecycleOwner.lifecycleScope.launch {
                            try {
                                document.prefetchPage(neighbor)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                val rejection = error.pdfPublicationFailure()
                                if (rejection != null) rejectPublication(rejection)
                                else java.util.logging.Logger.getLogger("MobileReader")
                                    .log(java.util.logging.Level.FINE, "reader_pdf_prefetch_failed", error)
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val rejection = error.pdfPublicationFailure()
                if (rejection != null) rejectPublication(rejection) else retryPage(index, error)
            } catch (error: OutOfMemoryError) {
                ensureActive()
                retryPage(index, error)
            }
        }
    }

    private fun show(next: PdfPageLayout) {
        val image = bitmap ?: return
        next.display(imageView, image)
        layout = next
    }

    private fun commitViewport(index: Int, selected: ReaderPdfPoint, settings: ReaderPdfPreferences) {
        val previous = pageSettings
        pageSettings = settings
        try {
            val changedView = settings.takeUnless { it == previous }
            rememberViewport(index, selected, changedView)
            focus = selected
            mutablePageIndex.value = index
            if (changedView != null) {
                if (settings.fit == ReaderPdfFit.Width && settings.zoom == 1.0) previousView = previous
                else if (settings.zoom != 1.0) previousView = settings
            }
        } catch (failure: com.ermao.library.features.reader.application.ReaderPreferenceSaveFailure) {
            pageSettings = previous
            android.widget.Toast.makeText(requireContext(), R.string.reader_preferences_save_failed, android.widget.Toast.LENGTH_SHORT).show()
            render(mutablePageIndex.value)
        }
    }

    // Single taps call view.performClick() from onSingleTapConfirmed, after the double-tap timeout.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun installGestures(view: View) {
        var selection: PdfPageImage? = null
        fun pageAt(event: MotionEvent): PdfPageImage? {
            val x = event.x.toDouble()
            val y = event.y.toDouble()
            return strip?.pageAt(x, y) ?: imageView.takeIf { layout?.contains(x, y) == true }
        }
        fun PdfPageImage.point(event: MotionEvent): ReaderPdfPoint? = pageLayout?.let {
            it.sourceAt(event.x.toDouble().coerceIn(it.clipLeft, it.clipRight),
                event.y.toDouble().coerceIn(it.clipTop, it.clipBottom))
        }

        var pendingTap = PointF()
        var multiTouch = false
        var changed = false
        var focusX = 0.0
        var focusY = 0.0
        view.isClickable = true
        view.setOnClickListener { listener?.onTap(pendingTap) }

        fun preview(next: PdfPageLayout) {
            renderJob?.cancel()
            changed = true
            show(next)
        }
        val scaleDetector = ScaleGestureDetector(
            view.context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    focusX = detector.focusX.toDouble()
                    focusY = detector.focusY.toDouble()
                    return layout != null || strip != null
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val current = strip?.zoom ?: layout?.preferences?.zoom ?: return false
                    val zoom = (current * detector.scaleFactor)
                        .coerceIn(zoomSetting.minimum, zoomSetting.maximum)
                    if (!zoom.isFinite()) return false
                    val x = detector.focusX.toDouble()
                    val y = detector.focusY.toDouble()
                    val continuous = strip
                    if (continuous != null) {
                        if (!continuous.pinch(focusX, focusY, x, y, zoom)) return false
                        changed = true
                    } else preview(checkNotNull(layout).transform(focusX, focusY, x, y, zoom))
                    focusX = x
                    focusY = y
                    return true
                }
            },
        ).apply { isQuickScaleEnabled = false }
        val gestureDetector = GestureDetector(
            view.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(event: MotionEvent): Boolean = true

                override fun onLongPress(event: MotionEvent) {
                    if (multiTouch || changed || stopped) return
                    val target = pageAt(event) ?: return
                    val start = target.point(event) ?: return
                    target.drag = start to start
                    selection = target
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                }

                override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
                    if (multiTouch || !view.isAttachedToWindow || stopped) return false
                    pageAt(event)?.let { target ->
                        val point = target.point(event)
                        if (point != null && tools.editAt(target.page, point)) return true
                    }
                    pendingTap = PointF(event.x, event.y)
                    return view.performClick()
                }

                override fun onDoubleTap(event: MotionEvent): Boolean {
                    val x = event.x.toDouble()
                    val y = event.y.toDouble()
                    strip?.let {
                        changed = it.doubleTap(x, y, previousView)
                        return changed
                    }
                    val current = layout ?: return false
                    preview(current.doubleTap(x, y, previousView))
                    return true
                }

                override fun onScroll(
                    first: MotionEvent?,
                    second: MotionEvent,
                    distanceX: Float,
                    distanceY: Float,
                ): Boolean {
                    if (multiTouch || second.pointerCount > 1) return false
                    strip?.let {
                        if (it.pan(distanceX.toDouble(), distanceY.toDouble())) changed = true
                        return true
                    }
                    val current = layout ?: return false
                    preview(current.pan(distanceX.toDouble(), distanceY.toDouble()))
                    return true
                }

                override fun onFling(
                    first: MotionEvent?,
                    second: MotionEvent,
                    velocityX: Float,
                    velocityY: Float,
                ): Boolean {
                    if (first == null || multiTouch) return false
                    strip?.let {
                        if (kotlin.math.abs(velocityY) < kotlin.math.abs(velocityX)) return false
                        it.startFling(velocityY)
                        return true
                    }
                    if (layout?.canSwipePage != true ||
                        kotlin.math.abs(velocityX) <= kotlin.math.abs(velocityY)
                    ) return false
                    val target = if (velocityX < 0) mutablePageIndex.value + 1 else mutablePageIndex.value - 1
                    return goToPageIndex(target, animated = true)
                }
            },
        )
        view.setOnTouchListener { _, event ->
            if (stopped) return@setOnTouchListener false
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                onInteraction()
                multiTouch = false
                strip?.interruptFling()
            }
            if (event.pointerCount > 1) multiTouch = true
            selection?.let { target ->
                val start = target.drag?.first
                val end = target.point(event)
                if (multiTouch || event.actionMasked == MotionEvent.ACTION_CANCEL || start == null || end == null) {
                    target.drag = null
                    selection = null
                } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                    target.drag = null
                    selection = null
                    if (target.isAttachedToWindow) tools.select(target.page, start, end)
                } else target.drag = start to end
            }
            val scaled = scaleDetector.onTouchEvent(event)
            val gestured = gestureDetector.onTouchEvent(event)
            if (changed && (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)) {
                changed = false
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    render(mutablePageIndex.value)
                } else if (strip != null) {
                    strip?.settle()
                } else layout?.let { current ->
                    val selected = if (current.preferences == pageSettings) current.focusAfterPan(focus) else current.focus
                    commitViewport(mutablePageIndex.value, selected, current.preferences)
                    val raster = current.raster()
                    if (current.preferences == pageSettings && (bitmap?.width != raster.width || bitmap?.height != raster.height)) {
                        render(mutablePageIndex.value)
                    }
                }
            }
            gestured || scaled
        }
    }
}
