package io.github.sarrdai.familysupport.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GestureTest {
    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, holdMs: Int = 0): List<Stroke> = listOf(
        listOf(GesturePoint(x1, y1, 0), GesturePoint((x1 + x2) / 2, (y1 + y2) / 2, 100), GesturePoint(x2, y2, 200), GesturePoint(x2, y2, 200 + holdMs)),
    )

    private fun recognize(strokes: List<Stroke>, gestureNavigation: Boolean = true) =
        GestureInterpreter.recognizeSystemGesture(strokes, gestureNavigation)

    @Test
    fun recognizesNavigationSwipes() {
        assertEquals(RemoteKey.Back, recognize(swipe(0.01f, 0.5f, 0.3f, 0.5f)))
        assertEquals(RemoteKey.Back, recognize(swipe(0.99f, 0.5f, 0.7f, 0.5f)))
        assertEquals(RemoteKey.Home, recognize(swipe(0.5f, 0.99f, 0.5f, 0.6f)))
        assertEquals(RemoteKey.Recents, recognize(swipe(0.5f, 0.99f, 0.5f, 0.6f, holdMs = 500)))
        assertEquals(RemoteKey.Notifications, recognize(swipe(0.5f, 0.01f, 0.5f, 0.4f), gestureNavigation = false))
    }

    @Test
    fun leavesOrdinaryInputAlone() {
        assertNull(recognize(swipe(0.3f, 0.5f, 0.8f, 0.5f)))
        assertNull(recognize(swipe(0.5f, 0.7f, 0.5f, 0.3f)))
        assertNull(recognize(swipe(0.01f, 0.5f, 0.01f, 0.5f)))
        // With button navigation the edges belong to the apps.
        assertNull(recognize(swipe(0.01f, 0.5f, 0.3f, 0.5f), gestureNavigation = false))
        assertNull(recognize(swipe(0.5f, 0.99f, 0.5f, 0.6f), gestureNavigation = false))
    }

    @Test
    fun sanitizeClampsAndRejects() {
        fun sanitize(vararg points: GesturePoint) = GestureInterpreter.sanitize(listOf(points.toList()))
        assertEquals(GesturePoint(1f, 0f, 0), sanitize(GesturePoint(1.5f, -3f, 0))!![0][0])
        assertNull(GestureInterpreter.sanitize(emptyList()))
        assertNull(sanitize())
        assertNull(sanitize(GesturePoint(Float.NaN, 0f, 0)))
        assertNull(sanitize(GesturePoint(0f, 0f, 50), GesturePoint(0f, 0f, 10)))
        assertNull(sanitize(GesturePoint(0f, 0f, Int.MAX_VALUE)))
        assertNull(sanitize(GesturePoint(0f, 0f, -1)))
    }

    @Test
    fun recorderKeepsLongPressAndMultiTouch() {
        val recorder = GestureRecorder()
        recorder.down(0, 0.5f, 0.5f, 1000)
        assertEquals(700, recorder.up(0, 0.5f, 0.5f, 1700)!![0].last().t)

        recorder.down(0, 0.4f, 0.5f, 5000)
        recorder.down(1, 0.6f, 0.5f, 5020)
        recorder.move(1, 0.8f, 0.5f, 5100)
        assertNull(recorder.up(0, 0.2f, 0.5f, 5200))
        val pinch = recorder.up(1, 0.9f, 0.5f, 5210)!!
        assertEquals(2, pinch.size)
        assertEquals(20, pinch[1][0].t)
    }

    @Test
    fun captureSizeIsEncoderFriendly() {
        assertEquals(CaptureSize(720, 1600), CaptureSize.fit(1080, 2400))
        assertEquals(CaptureSize(1600, 736), CaptureSize.fit(2340, 1080))
        assertEquals(CaptureSize(544, 1168), CaptureSize.fit(540, 1170))
    }
}
