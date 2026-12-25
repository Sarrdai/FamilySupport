package io.github.sarrdai.familysupport.supporter

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.PointF
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import io.github.sarrdai.familysupport.Preferences
import io.github.sarrdai.familysupport.R
import io.github.sarrdai.familysupport.realDisplaySize
import kotlin.math.abs
import kotlin.math.max

/**
 * Makes a view draggable while still telling taps and long presses apart. The position is remembered as
 * fractions of the free space and shared by the bubble inside the session and the one above other apps.
 *
 * @param range free space in pixels in which the top left corner of the bubble may move
 */
@SuppressLint("ClickableViewAccessibility") // Taps go through performClick().
class BubbleDragger(
    private val view: View,
    private val range: () -> PointF,
    private val moveTo: (Float, Float) -> Unit,
    onTap: () -> Unit,
    private val onLongPress: (() -> Unit)? = null,
) : View.OnTouchListener {
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    private val position = PointF()
    private val downPosition = PointF()
    private val downTouch = PointF()
    private var dragging = false
    private var longPressed = false

    private val longPressTimer = Runnable {
        longPressed = true
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onLongPress?.invoke()
    }

    init {
        view.setOnTouchListener(this)
        view.setOnClickListener { onTap() }
    }

    fun restorePosition() {
        val saved = Preferences[KEY]?.split(';')?.mapNotNull(String::toFloatOrNull)?.takeIf { it.size == 2 } ?: listOf(1f, 0.3f)
        val range = range()
        place(saved[0] * range.x, saved[1] * range.y)
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = false
                longPressed = false
                downTouch.set(event.rawX, event.rawY)
                downPosition.set(position)
                if (onLongPress != null) view.postDelayed(longPressTimer, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downTouch.x
                val dy = event.rawY - downTouch.y
                if (!dragging && !longPressed && max(abs(dx), abs(dy)) > slop) {
                    dragging = true
                    view.removeCallbacks(longPressTimer)
                }
                if (dragging) place(downPosition.x + dx, downPosition.y + dy)
            }
            MotionEvent.ACTION_UP -> {
                view.removeCallbacks(longPressTimer)
                if (dragging) savePosition() else if (!longPressed) view.performClick()
            }
            MotionEvent.ACTION_CANCEL -> view.removeCallbacks(longPressTimer)
        }
        return true
    }

    private fun place(x: Float, y: Float) {
        val range = range()
        position.set(x.coerceIn(0f, max(0f, range.x)), y.coerceIn(0f, max(0f, range.y)))
        moveTo(position.x, position.y)
    }

    private fun savePosition() {
        val range = range()
        if (range.x > 0 && range.y > 0) Preferences[KEY] = "${position.x / range.x};${position.y / range.y}"
    }

    private companion object {
        const val KEY = "bubble"
    }
}

/** Bubble floating above other apps; tapping it brings the session back. */
class OverlayBubble(context: Context, restore: () -> Unit) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private val view = ImageView(context)

    init {
        val size = context.resources.getDimensionPixelSize(R.dimen.bubble)
        val padding = context.resources.getDimensionPixelSize(R.dimen.bubble_padding)
        view.contentDescription = context.getString(R.string.bubble_restore)
        view.setImageResource(R.drawable.ic_support)
        view.imageTintList = context.getColorStateList(R.color.on_primary)
        view.setBackgroundResource(R.drawable.bubble_background)
        view.setPadding(padding, padding, padding, padding)

        val layout = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT,
        )
        @SuppressLint("RtlHardcoded") // Positions are physical screen coordinates.
        layout.gravity = Gravity.TOP or Gravity.LEFT
        val dragger = BubbleDragger(
            view,
            range = { realDisplaySize().let { PointF((it.x - size).toFloat(), (it.y - size).toFloat()) } },
            moveTo = { x, y ->
                layout.x = x.toInt()
                layout.y = y.toInt()
                if (view.isAttachedToWindow) windows.updateViewLayout(view, layout)
            },
            onTap = restore,
        )
        dragger.restorePosition()
        windows.addView(view, layout)
    }

    fun remove() = windows.removeView(view)
}
