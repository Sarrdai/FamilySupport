package io.github.sarrdai.familysupport.core

import kotlin.math.abs

/** Validates incoming gestures and recognizes system navigation swipes. */
object GestureInterpreter {
    const val MAX_STROKES = 10
    const val MAX_POINTS = 1000
    const val MAX_DURATION_MS = 20_000

    private const val EDGE_ZONE = 0.04f
    private const val MIN_SWIPE = 0.08f
    private const val HOLD_RADIUS = 0.02f
    private const val HOLD_MS = 350

    /** Clamps coordinates and returns null for gestures the platform would refuse. */
    fun sanitize(strokes: List<Stroke>): List<Stroke>? {
        val valid = strokes.size in 1..MAX_STROKES && strokes.all { stroke ->
            stroke.size in 1..MAX_POINTS &&
                stroke.all { it.x.isFinite() && it.y.isFinite() && it.t in 0..MAX_DURATION_MS } &&
                stroke.zipWithNext().all { (a, b) -> a.t <= b.t }
        }
        if (!valid) return null
        return strokes.map { stroke -> stroke.map { it.copy(x = it.x.coerceIn(0f, 1f), y = it.y.coerceIn(0f, 1f)) } }
    }

    /**
     * Injected touches do not reliably trigger Android's gesture navigation, because the system tracks edge
     * swipes separately from app input. Such swipes are therefore translated to the matching system action.
     *
     * @param gestureNavigation whether the controlled device uses gesture navigation instead of buttons
     */
    fun recognizeSystemGesture(strokes: List<Stroke>, gestureNavigation: Boolean): RemoteKey? {
        val stroke = strokes.singleOrNull() ?: return null
        val start = stroke.first()
        val end = stroke.last()
        val dx = end.x - start.x
        val dy = end.y - start.y
        val vertical = abs(dy) > abs(dx)
        return when {
            vertical && start.y <= EDGE_ZONE && dy >= MIN_SWIPE -> RemoteKey.Notifications
            !gestureNavigation -> null
            vertical && start.y >= 1 - EDGE_ZONE && -dy >= MIN_SWIPE ->
                if (isHeldAtEnd(stroke)) RemoteKey.Recents else RemoteKey.Home
            !vertical && start.x <= EDGE_ZONE && dx >= MIN_SWIPE -> RemoteKey.Back
            !vertical && start.x >= 1 - EDGE_ZONE && -dx >= MIN_SWIPE -> RemoteKey.Back
            else -> null
        }
    }

    /** Whether a gesture may turn out to be a system gesture. */
    fun startsAtEdge(x: Float, y: Float) = x <= EDGE_ZONE || x >= 1 - EDGE_ZONE || y <= EDGE_ZONE || y >= 1 - EDGE_ZONE

    private fun isHeldAtEnd(stroke: Stroke): Boolean {
        val end = stroke.last()
        val arrival = stroke.takeLastWhile { abs(it.x - end.x) <= HOLD_RADIUS && abs(it.y - end.y) <= HOLD_RADIUS }.first()
        return end.t - arrival.t >= HOLD_MS
    }
}

/** Collects the touches of one gesture, from the first finger down to the last finger up. */
class GestureRecorder {
    private val active = mutableMapOf<Int, MutableList<GesturePoint>>()
    private val strokes = mutableListOf<MutableList<GesturePoint>>()
    private var startMs = 0L

    fun down(pointer: Int, x: Float, y: Float, timeMs: Long) {
        if (strokes.isEmpty()) startMs = timeMs
        if (strokes.size >= GestureInterpreter.MAX_STROKES) return
        val stroke = mutableListOf(point(x, y, timeMs))
        active[pointer] = stroke
        strokes += stroke
    }

    fun move(pointer: Int, x: Float, y: Float, timeMs: Long) {
        val stroke = active[pointer] ?: return
        val last = stroke.last()
        if (stroke.size < GestureInterpreter.MAX_POINTS - 1 && (abs(last.x - x) >= MIN_DISTANCE || abs(last.y - y) >= MIN_DISTANCE))
            stroke += point(x, y, timeMs)
    }

    /** Returns the finished gesture once the last finger was lifted. */
    fun up(pointer: Int, x: Float, y: Float, timeMs: Long): List<Stroke>? {
        active.remove(pointer)?.add(point(x, y, timeMs))
        if (active.isNotEmpty() || strokes.isEmpty()) return null
        return strokes.toList().also { strokes.clear() }
    }

    fun cancel() {
        active.clear()
        strokes.clear()
    }

    private fun point(x: Float, y: Float, timeMs: Long) =
        GesturePoint(x, y, (timeMs - startMs).coerceIn(0, GestureInterpreter.MAX_DURATION_MS.toLong()).toInt())

    private companion object {
        const val MIN_DISTANCE = 0.002f
    }
}
