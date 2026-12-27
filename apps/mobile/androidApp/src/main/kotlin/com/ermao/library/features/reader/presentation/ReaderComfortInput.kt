package com.ermao.library.features.reader.presentation

import android.content.Context
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.ermao.library.features.reader.application.ReaderReadingComfort
import com.ermao.library.shared.modules.reader.ReaderComfortPolicy
import kotlin.math.abs

internal fun readerShortcut(event: KeyEvent): String {
    // Only the physical side buttons are shortcuts. System Back stays with the dispatcher.
    if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> return "mouseBack"
            KeyEvent.KEYCODE_FORWARD -> return "mouseForward"
        }
    }
    val name = when (event.keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> "ArrowLeft"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "ArrowRight"
        KeyEvent.KEYCODE_DPAD_UP -> "ArrowUp"
        KeyEvent.KEYCODE_DPAD_DOWN -> "ArrowDown"
        KeyEvent.KEYCODE_PAGE_UP -> "PageUp"
        KeyEvent.KEYCODE_PAGE_DOWN -> "PageDown"
        KeyEvent.KEYCODE_MOVE_HOME -> "Home"
        KeyEvent.KEYCODE_MOVE_END -> "End"
        KeyEvent.KEYCODE_ENTER -> "Enter"
        KeyEvent.KEYCODE_SPACE -> "Space"
        KeyEvent.KEYCODE_TAB -> "Tab"
        KeyEvent.KEYCODE_DEL -> "Backspace"
        KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "F" + (event.keyCode - KeyEvent.KEYCODE_F1 + 1)
        else -> event.getUnicodeChar(if (event.isShiftPressed) KeyEvent.META_SHIFT_ON else 0)
            .takeIf { it > 0 }?.toChar()?.toString() ?: return ""
    }
    return ReaderComfortPolicy.key(name, event.isCtrlPressed, event.isAltPressed, event.isShiftPressed, event.isMetaPressed)
}

internal fun screenLight(context: Context): Float {
    // Some displays expose their native scale (e.g. 0..4095) in SCREEN_BRIGHTNESS.
    val resources = context.resources
    // This optional OEM integer belongs to the device framework, outside the app's resource table.
    @android.annotation.SuppressLint("DiscouragedApi")
    val id = resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
    val maximum = if (id != 0) resources.getInteger(id).coerceAtLeast(1) else 255
    val value = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, maximum / 2)
    return (value.toFloat() / maximum).coerceIn(0.01f, 1f)
}

/** Give horizontal movement and short taps back to Readium. On capture, cancel its drag once. */
internal class EdgeLightGesture(context: Context) {
    private val width = context.resources.displayMetrics.density * 28
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var origin: Pair<Float, Float>? = null
    private var adjusting = false
    private var initial = 0f

    fun handle(
        event: MotionEvent, height: Int, controls: ReaderReadingComfort, enabled: Boolean,
        base: () -> Float, cancel: (MotionEvent) -> Unit,
    ): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                origin = if (enabled && event.x <= width) event.x to event.y else null
                adjusting = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> origin = null
            MotionEvent.ACTION_MOVE -> {
                val start = origin ?: return adjusting
                val dy = start.second - event.y
                val dx = abs(start.first - event.x)
                if (!adjusting) {
                    if (maxOf(abs(dy), dx) < slop) return false
                    if (dx > abs(dy)) { origin = null; return false }
                    initial = controls.state.value.brightness ?: base()
                    controls.pause()
                    adjusting = true
                    val cancelled = MotionEvent.obtain(event)
                    try {
                        cancelled.action = MotionEvent.ACTION_CANCEL
                        cancel(cancelled)
                    } finally { cancelled.recycle() }
                }
                controls.light(initial + dy / (height.coerceAtLeast(1) * 0.7f))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                origin = null
                val handled = adjusting
                adjusting = false
                return handled
            }
        }
        return adjusting
    }
}
