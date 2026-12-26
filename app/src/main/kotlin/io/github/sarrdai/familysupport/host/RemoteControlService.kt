package io.github.sarrdai.familysupport.host

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.sarrdai.familysupport.core.ControlMessage
import io.github.sarrdai.familysupport.core.GestureInterpreter
import io.github.sarrdai.familysupport.core.RemoteKey
import io.github.sarrdai.familysupport.core.Stroke
import io.github.sarrdai.familysupport.core.TouchTimeline
import io.github.sarrdai.familysupport.realDisplaySize
import kotlin.math.roundToInt

/**
 * Executes the supporter's input. Accessibility services are the only way for a regular app to do that;
 * the user has to enable it once in the system settings. It is driven solely by [HostController].
 */
class RemoteControlService : AccessibilityService() {
    private val queue = ArrayDeque<GestureDescription>()
    private val touches = TouchTimeline()

    /** Unfinished stroke and position of each finger that is currently down. */
    private val fingers = mutableMapOf<Int, Finger>()
    private var busy = false

    private class Finger(val stroke: GestureDescription.StrokeDescription, val x: Float, val y: Float)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        HostController.sendStatus()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        HostController.sendStatus()
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun execute(message: ControlMessage) {
        when (message) {
            is ControlMessage.Gesture -> {
                val strokes = GestureInterpreter.sanitize(message.strokes) ?: return
                val swipe = GestureInterpreter.recognizeSystemGesture(strokes, usesGestureNavigation())
                if (swipe != null) press(swipe) else enqueue(strokes)
            }
            is ControlMessage.Touch -> {
                touches.add(message.points)
                if (!busy) dispatchNext()
            }
            is ControlMessage.Key -> press(message.key)
            is ControlMessage.Text -> editFocusedField { content, start, end ->
                content.replaceRange(start, end, message.text) to start + message.text.length
            }
            is ControlMessage.Status, ControlMessage.Bye -> {}
        }
    }

    fun cancelPending() {
        queue.clear()
        touches.release()
        if (!busy) dispatchNext()
    }

    private fun press(key: RemoteKey) {
        when (key) {
            RemoteKey.Back -> performGlobalAction(GLOBAL_ACTION_BACK)
            RemoteKey.Home -> performGlobalAction(GLOBAL_ACTION_HOME)
            RemoteKey.Recents -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            RemoteKey.Notifications -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            RemoteKey.Enter ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    focusedField()?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                else
                    editFocusedField { content, start, end -> content.replaceRange(start, end, "\n") to start + 1 }
            RemoteKey.Backspace -> editFocusedField { content, start, end ->
                val from = if (start == end && start > 0) content.offsetByCodePoints(start, -1) else start
                content.removeRange(from, end) to from
            }
        }
    }

    // Android executes one injected gesture at a time; a second one would cancel the first.
    private fun enqueue(strokes: List<Stroke>) {
        if (queue.size >= MAX_QUEUED_GESTURES) return
        val size = realDisplaySize()
        val gesture = GestureDescription.Builder()
        for (stroke in strokes) {
            val path = Path()
            stroke.forEachIndexed { i, point ->
                val x = point.x * (size.x - 1)
                val y = point.y * (size.y - 1)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            val start = stroke.first().t.toLong()
            gesture.addStroke(GestureDescription.StrokeDescription(path, start, (stroke.last().t - start).coerceAtLeast(1)))
        }
        queue += gesture.build()
        if (!busy) dispatchNext()
    }

    private fun dispatchNext() {
        // A finger that is down must not be interrupted by another gesture.
        val gesture = if (touches.isBusy) nextSegment() else queue.removeFirstOrNull()
        busy = gesture != null && dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(description: GestureDescription?) = dispatchNext()
            override fun onCancelled(description: GestureDescription?) {
                forgetTouches()
                dispatchNext()
            }
        }, null)
        if (gesture != null && !busy) forgetTouches()
    }

    private fun forgetTouches() {
        touches.reset()
        fingers.clear()
    }

    /** Continues the touches that are going on with everything that has arrived since the last segment. */
    private fun nextSegment(): GestureDescription? {
        val segment = touches.next() ?: return null
        val size = realDisplaySize()
        val gesture = GestureDescription.Builder()
        for (stroke in segment.strokes) {
            val previous = if (stroke.begins) null else fingers[stroke.pointer] ?: continue
            val path = Path()
            // Whole pixels, because a segment has to start exactly where the previous one has ended.
            var x = previous?.x ?: (stroke.points.first().x * (size.x - 1)).roundToInt().toFloat()
            var y = previous?.y ?: (stroke.points.first().y * (size.y - 1)).roundToInt().toFloat()
            path.moveTo(x, y)
            for (point in stroke.points) {
                x = (point.x * (size.x - 1)).roundToInt().toFloat()
                y = (point.y * (size.y - 1)).roundToInt().toFloat()
                path.lineTo(x, y)
            }
            val description = previous?.stroke?.continueStroke(path, 0, segment.durationMs, !stroke.ends)
                ?: GestureDescription.StrokeDescription(path, 0, segment.durationMs, !stroke.ends)
            gesture.addStroke(description)
            if (stroke.ends) fingers -= stroke.pointer else fingers[stroke.pointer] = Finger(description, x, y)
        }
        return gesture.build()
    }

    private fun usesGestureNavigation() = Settings.Secure.getInt(contentResolver, "navigation_mode", 0) == 2

    // Nodes come from a cache that misses text changes, including our own; without a refresh, edits would undo each other.
    private fun focusedField(): AccessibilityNodeInfo? =
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.refresh() && it.isEditable }

    /** @param edit receives content, selection start and end; returns the new content and cursor position */
    private fun editFocusedField(edit: (String, Int, Int) -> Pair<String, Int>) {
        val node = focusedField() ?: return
        // Password fields expose only placeholder dots, so their content can merely be replaced.
        val content = if (node.isShowingHintText || node.isPassword) "" else node.text?.toString().orEmpty()
        fun position(value: Int) = if (value < 0) content.length else value.coerceAtMost(content.length)
        val from = position(node.textSelectionStart)
        val to = position(node.textSelectionEnd)
        val (text, cursor) = edit(content, minOf(from, to), maxOf(from, to))
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        })
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
        })
    }

    companion object {
        private const val MAX_QUEUED_GESTURES = 20

        /** Set while the service is enabled; bound and unbound by the system. */
        @Suppress("StaticFieldLeak")
        var instance: RemoteControlService? = null
            private set
    }
}
