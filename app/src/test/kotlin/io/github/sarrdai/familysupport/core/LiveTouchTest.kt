package io.github.sarrdai.familysupport.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTouchTest {
    private val timeline = TouchTimeline()

    private fun add(pointer: Int, action: TouchAction, x: Float, t: Int) = timeline.add(listOf(TouchPoint(pointer, action, x, 0.5f, t)))

    @Test
    fun touchesAreForwardedWhileTheyHappen() {
        val sent = mutableListOf<ControlMessage>()
        val touches = TouchForwarder(sent::add)
        touches.down(0, 0.5f, 0.5f, 1000, first = true)
        touches.flush()
        touches.move(0, 0.5001f, 0.5f, 1010) // too small a movement
        touches.flush()
        touches.move(0, 0.6f, 0.5f, 1020)
        touches.cancel()
        assertEquals(
            listOf(
                ControlMessage.Touch(listOf(TouchPoint(0, TouchAction.Down, 0.5f, 0.5f, 0))),
                ControlMessage.Touch(listOf(TouchPoint(0, TouchAction.Move, 0.6f, 0.5f, 20), TouchPoint(0, TouchAction.Up, 0.6f, 0.5f, 20))),
            ),
            sent,
        )
    }

    @Test
    fun edgeGesturesAreSentAsAWhole() {
        val sent = mutableListOf<ControlMessage>()
        val touches = TouchForwarder(sent::add)
        touches.down(0, 0.01f, 0.5f, 1000, first = true)
        touches.move(0, 0.4f, 0.5f, 1050)
        touches.flush()
        assertTrue(sent.isEmpty())
        touches.up(0, 0.4f, 0.5f, 1060)
        assertEquals(1, (sent.single() as ControlMessage.Gesture).strokes.size)
    }

    @Test
    fun segmentsContainEverythingThatArrivedMeanwhile() {
        add(0, TouchAction.Down, 0.1f, 0)
        val begin = timeline.next()!!
        assertEquals(1L, begin.durationMs)
        assertTrue(begin.strokes.single().run { begins && !ends })
        assertNull("finger rests", timeline.next())
        assertTrue(timeline.isBusy)

        add(0, TouchAction.Move, 0.2f, 100)
        add(0, TouchAction.Move, 0.3f, 200)
        val move = timeline.next()!!
        assertEquals(listOf(0.1f, 0.2f, 0.3f), move.strokes.single().points.map { it.x })
        assertTrue("catches up", move.durationMs in 100..199)

        add(0, TouchAction.Up, 0.3f, 210)
        assertTrue(timeline.next()!!.strokes.single().ends)
        assertFalse(timeline.isBusy)
    }

    @Test
    fun doubleTapKeepsBothTaps() {
        for (t in listOf(0, 100)) {
            add(0, TouchAction.Down, 0.5f, t)
            add(0, TouchAction.Up, 0.5f, t + 40)
        }
        repeat(2) { assertTrue(timeline.next()!!.strokes.single().run { begins && ends }) }
        assertNull(timeline.next())
    }

    @Test
    fun restingFingersAreMentioned() {
        add(0, TouchAction.Down, 0.2f, 0)
        add(1, TouchAction.Down, 0.8f, 5)
        timeline.next()
        add(1, TouchAction.Move, 0.9f, 20)
        assertEquals(setOf(0, 1), timeline.next()!!.strokes.map { it.pointer }.toSet())
        timeline.release()
        assertTrue(timeline.next()!!.strokes.all { it.ends })
        assertFalse(timeline.isBusy)
    }

    @Test
    fun remainsOfCancelledTouchesAreIgnored() {
        add(0, TouchAction.Down, 0.2f, 0)
        timeline.next()
        timeline.reset()
        add(0, TouchAction.Move, 0.3f, 20)
        add(0, TouchAction.Up, 0.3f, 30)
        assertNull(timeline.next())
        assertFalse(timeline.isBusy)
    }
}
