package io.github.sarrdai.familysupport.core

import kotlin.math.abs

enum class TouchAction { Down, Move, Up }

/** Single step of a touch that is still going on. [x] and [y] are fractions of the remote display, [t] is in milliseconds. */
data class TouchPoint(val pointer: Int, val action: TouchAction, val x: Float, val y: Float, val t: Int)

/**
 * Supporter's side: forwards touches while they happen, so that the remote screen follows the finger.
 * Gestures starting at an edge may be meant for the system, which shows only at their end, and are sent as a whole.
 */
class TouchForwarder(private val send: (ControlMessage) -> Unit) {
    private val recorder = GestureRecorder()
    private val active = mutableMapOf<Int, TouchPoint>()
    private val pending = mutableListOf<TouchPoint>()
    private var startMs = 0L
    private var live = false

    /** @param first whether no other finger is on the screen */
    fun down(pointer: Int, x: Float, y: Float, timeMs: Long, first: Boolean) {
        if (first) {
            cancel()
            startMs = timeMs
            live = !GestureInterpreter.startsAtEdge(x, y)
        }
        if (!live) recorder.down(pointer, x, y, timeMs)
        else if (active.size < GestureInterpreter.MAX_STROKES) add(point(pointer, TouchAction.Down, x, y, timeMs))
    }

    fun move(pointer: Int, x: Float, y: Float, timeMs: Long) {
        if (!live) return recorder.move(pointer, x, y, timeMs)
        val last = active[pointer] ?: return
        if (abs(last.x - x) >= MIN_DISTANCE || abs(last.y - y) >= MIN_DISTANCE) add(point(pointer, TouchAction.Move, x, y, timeMs))
    }

    fun up(pointer: Int, x: Float, y: Float, timeMs: Long) {
        if (!live) recorder.up(pointer, x, y, timeMs)?.let { send(ControlMessage.Gesture(it)) }
        else if (pointer in active) add(point(pointer, TouchAction.Up, x, y, timeMs))
    }

    /** Sends what was collected since the last call; one input event may contain several steps. */
    fun flush() {
        if (pending.isNotEmpty()) send(ControlMessage.Touch(pending.toList()))
        pending.clear()
    }

    fun cancel() {
        recorder.cancel()
        active.values.toList().forEach { add(it.copy(action = TouchAction.Up)) }
        flush()
    }

    private fun add(point: TouchPoint) {
        pending += point
        if (point.action == TouchAction.Up) active -= point.pointer else active[point.pointer] = point
    }

    private fun point(pointer: Int, action: TouchAction, x: Float, y: Float, timeMs: Long) =
        TouchPoint(pointer, action, x, y, (timeMs - startMs).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())

    private companion object {
        const val MIN_DISTANCE = 0.002f
    }
}

/**
 * Sharing side: turns incoming steps into segments that can be injected one after the other. Android accepts the next
 * segment only after the previous one has finished, therefore each contains everything that has arrived in the meantime.
 */
class TouchTimeline {
    /** Way of one finger; starts where its previous segment has ended unless it [begins]. */
    data class Stroke(val pointer: Int, val points: List<TouchPoint>, val begins: Boolean, val ends: Boolean)
    data class Segment(val strokes: List<Stroke>, val durationMs: Long)

    private val queue = ArrayDeque<TouchPoint>()
    private val active = mutableMapOf<Int, TouchPoint>()
    private var playedUntil = 0

    /** Whether a finger is down or something remains to be injected. */
    val isBusy: Boolean get() = queue.isNotEmpty() || active.isNotEmpty()

    fun add(points: List<TouchPoint>) {
        for (point in points) if (point.x.isFinite() && point.y.isFinite() && queue.size < MAX_QUEUED)
            queue += point.copy(x = point.x.coerceIn(0f, 1f), y = point.y.coerceIn(0f, 1f))
    }

    /** Returns null if there is nothing new. */
    fun next(): Segment? {
        val ways = mutableMapOf<Int, MutableList<TouchPoint>>()
        val begun = mutableSetOf<Int>()
        val lifted = mutableSetOf<Int>()
        var until = playedUntil
        while (true) {
            val point = queue.firstOrNull() ?: break
            val isDown = point.action == TouchAction.Down
            if (isDown == (point.pointer in active) || isDown && active.size >= GestureInterpreter.MAX_STROKES) {
                queue.removeFirst() // Belongs to a touch that was cancelled or never started.
                continue
            }
            // A finger that has just been lifted has to leave the screen before the next one touches it.
            if (isDown && lifted.isNotEmpty()) break
            queue.removeFirst()
            if (isDown) {
                if (active.isEmpty()) playedUntil = point.t
                begun += point.pointer
                ways[point.pointer] = mutableListOf(point)
            } else {
                ways.getOrPut(point.pointer) { mutableListOf(active.getValue(point.pointer)) } += point
            }
            if (point.action == TouchAction.Up) {
                active -= point.pointer
                lifted += point.pointer
            } else {
                active[point.pointer] = point
            }
            until = point.t
        }
        if (ways.isEmpty()) return null
        // Android expects every finger on the screen to be mentioned.
        for ((pointer, position) in active) ways.getOrPut(pointer) { mutableListOf(position) }
        // Injecting slightly faster than the original makes up for the gaps between the segments.
        val duration = ((until - playedUntil).coerceIn(0, GestureInterpreter.MAX_DURATION_MS) * CATCH_UP).toLong().coerceAtLeast(1)
        playedUntil = until
        return Segment(ways.map { (pointer, points) -> Stroke(pointer, points, pointer in begun, pointer in lifted) }, duration)
    }

    /** Lifts all fingers, e.g. because the connection was lost. */
    fun release() {
        queue.clear()
        active.values.mapTo(queue) { it.copy(action = TouchAction.Up) }
    }

    /** Android has cancelled the touch, e.g. because the user touched the screen. */
    fun reset() {
        queue.clear()
        active.clear()
    }

    private companion object {
        const val MAX_QUEUED = 5_000
        const val CATCH_UP = 0.7f
    }
}
