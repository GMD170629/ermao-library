package com.ermao.library.features.reader.infrastructure

import android.graphics.Bitmap
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.OverScroller
import androidx.appcompat.widget.AppCompatButton
import com.ermao.library.features.reader.application.ReaderPdfTextTools
import com.ermao.library.R
import com.ermao.library.shared.modules.reader.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.ReaderPdfCropMargins
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import com.ermao.library.shared.modules.reader.ReaderPdfRaster
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** A bounded set of views backed by a single, cancellable PDFium request at a time. */
internal class AndroidPdfStrip(
    private val parent: FrameLayout,
    private val document: ShukuPdfiumDocument,
    private val scope: CoroutineScope,
    initialPage: Int,
    settings: ReaderPdfPreferences,
    initialFocus: ReaderPdfPoint?,
    private val onPosition: (Int, ReaderPdfPoint, ReaderPdfPreferences) -> Unit,
    private val rejectPublication: (ReaderOpenFailure) -> Unit,
    private val tools: ReaderPdfTextTools,
) {
    private val viewport = PdfStripViewport(
        document.pageCount, parent.width, parent.height,
        ReaderNavigationPolicy.PDF_PAGE_GAP * parent.resources.displayMetrics.density.toDouble(),
        settings, initialPage, initialFocus,
    )
    val zoom get() = viewport.settings.zoom
    private val frames = mutableMapOf<Int, Frame>()
    private val scroller = OverScroller(parent.context)
    private var lastFlingY = 0
    private var job: Job? = null
    private var loading: Request? = null
    private var pinching = false
    private var publish = true

    private data class Request(val index: Int, val raster: ReaderPdfRaster?)

    private inner class Frame(val index: Int) {
        val view = PdfPageImage(parent.context, tools).apply {
            page = index
            scaleType = ImageView.ScaleType.MATRIX
            contentDescription = resources.getString(R.string.reader_pdf_page_description, index + 1, document.pageCount)
            parentView().addView(this, FrameLayout.LayoutParams(-1, -1))
        }
        var image: Bitmap? = null
        var retry: AppCompatButton? = null

        private fun parentView() = parent

        fun discard() {
            view.setImageDrawable(null)
            image?.recycle()
            image = null
        }

        fun release() {
            discard()
            parent.removeView(view)
            retry?.let(parent::removeView)
            viewport.forget(index)
        }

        fun failed(error: Throwable) {
            discard()
            retry = parent.pdfRetryButton(index, error) {
                retry = null
                refresh()
            }
        }

        fun display(layout: PdfPageLayout?) {
            val top = viewport.top(index)
            val bottom = top + viewport.pageHeight(index)
            val visible = bottom > 0 && top < parent.height
            view.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            retry?.let { button ->
                button.visibility = view.visibility
                val midpoint = (maxOf(0.0, top) + minOf(parent.height.toDouble(), bottom)) / 2
                button.translationY = (midpoint - button.minimumHeight / 2).toFloat().coerceAtLeast(0f)
            }
            image?.let { layout?.display(view, it) }
        }
    }

    fun pageAt(x: Double, y: Double): PdfPageImage? = frames.values.firstOrNull {
        it.image != null && it.view.pageLayout?.contains(x, y) == true
    }?.view

    fun redrawMarks() = frames.values.forEach { it.view.invalidate() }

    fun close() {
        stopFling()
        job?.cancel()
        loading = null
        frames.values.forEach(Frame::release)
        frames.clear()
    }

    fun refresh() {
        val pages = viewport.window()
        for (index in frames.keys - pages.toSet()) frames.remove(index)?.release()
        var request: Request? = null
        for (index in pages) {
            val frame = frames.getOrPut(index) { Frame(index) }
            val layout = viewport.layout(index)
            val active = index == viewport.currentPage
            val raster = layout?.stripRaster(active)
            frame.display(layout)
            if (pinching || frame.retry != null) continue
            val image = frame.image
            if (raster != null && image?.width == raster.width && image.height == raster.height) continue
            // Keep the old center visible until its smaller replacement is ready. Render that
            // replacement first so only one page at a time uses the center pixel budget.
            val shrink = !active && raster != null && image != null &&
                (image.width > raster.width || image.height > raster.height)
            if (shrink || request == null) request = Request(index, raster)
        }
        if (publish && !pinching && frames[viewport.currentPage]?.retry == null) {
            viewport.anchor()?.let {
                publish = false
                onPosition(viewport.currentPage, it, viewport.settings)
            }
        }
        if (loading == request) return
        job?.cancel()
        loading = request
        val next = request ?: return
        val frame = frames.getValue(next.index)
        job = scope.launch {
            try {
                val raster = next.raster
                if (raster == null) {
                    val page = document.pageSize(next.index)
                    val width = page.widthPoints.toDouble()
                    val height = page.heightPoints.toDouble()
                    val crop = if (viewport.settings.cropMargins == ReaderPdfCropMargins.Auto) {
                        document.sampleCrop(next.index, width, height)
                    } else null
                    ensureActive()
                    viewport.measure(next.index, PdfPageGeometry(width, height, crop))
                } else {
                    val image = document.renderPage(next.index, raster.width, raster.height, viewport.settings)
                    if (loading !== next || frames[next.index] !== frame) {
                        image.recycle()
                        return@launch
                    }
                    val previous = frame.image
                    frame.image = image
                    frame.view.setImageBitmap(image)
                    previous?.recycle()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (loading !== next || frames[next.index] !== frame) return@launch
                error.pdfPublicationFailure()?.let {
                    rejectPublication(it)
                    return@launch
                }
                frame.failed(error)
            } catch (error: OutOfMemoryError) {
                ensureActive()
                if (loading !== next || frames[next.index] !== frame) return@launch
                frame.failed(error)
            }
            loading = null
            job = null
            refresh()
        }
    }

    fun layout(page: Int) = frames[page]?.view?.pageLayout
    val centerReady get() = frames[viewport.currentPage]?.image != null
    val centerFailed get() = frames[viewport.currentPage]?.retry != null

    fun turn(forward: Boolean): Boolean {
        stopFling()
        if (!viewport.turn(forward)) return false
        settle()
        return true
    }

    fun pan(dx: Double, dy: Double): Boolean {
        if (pinching || !viewport.pan(dx, dy)) return false
        publish = false
        refresh()
        return true
    }

    fun pinch(fromX: Double, fromY: Double, x: Double, y: Double, zoom: Double): Boolean =
        preview(viewport.transform(fromX, fromY, x, y, viewport.settings.copy(zoom = zoom)))

    fun doubleTap(x: Double, y: Double, previous: ReaderPdfPreferences?): Boolean =
        preview(viewport.doubleTap(x, y, previous))

    private fun preview(transformed: Boolean): Boolean {
        if (!transformed) return false
        pinching = true
        refresh()
        return true
    }

    fun settle() {
        pinching = false
        publish = true
        refresh()
    }

    private val fling = object : Runnable {
        override fun run() {
            if (scroller.computeScrollOffset()) {
                val delta = scroller.currY - lastFlingY
                lastFlingY = scroller.currY
                if (delta == 0 || pan(0.0, delta.toDouble())) {
                    parent.postOnAnimation(this)
                    return
                }
            }
            stopFling()
            settle()
        }
    }

    fun startFling(velocityY: Float) {
        lastFlingY = 0
        scroller.fling(0, 0, 0, -velocityY.roundToInt(), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
        parent.postOnAnimation(fling)
    }

    fun interruptFling() {
        if (scroller.isFinished) return
        stopFling()
        settle()
    }

    private fun stopFling() {
        parent.removeCallbacks(fling)
        scroller.forceFinished(true)
    }
}
