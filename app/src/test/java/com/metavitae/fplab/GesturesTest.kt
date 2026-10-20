package com.metavitae.fplab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GesturesTest {
    /** A flat pretend hand: wrist at the bottom, each finger's knuckle and tip straight up (or curled back). */
    private fun hand(index: Boolean, middle: Boolean, ring: Boolean, pinky: Boolean): List<P> {
        val pts = MutableList(21) { P(0.5f, 0.8f) }
        listOf(Triple(5, 8, index), Triple(9, 12, middle), Triple(13, 16, ring), Triple(17, 20, pinky)).forEachIndexed { i, (k, t, up) ->
            val x = 0.4f + 0.05f * i
            pts[k] = P(x, 0.6f)
            pts[t] = if (up) P(x, 0.4f) else P(x, 0.65f)
        }
        return pts
    }

    @Test fun shapes() {
        assertEquals("POINT", Gestures.classify(hand(true, false, false, false)))
        assertEquals("PEACE", Gestures.classify(hand(true, true, false, false)))
        assertEquals("OPEN", Gestures.classify(hand(true, true, true, true)))
        assertEquals("FIST", Gestures.classify(hand(false, false, false, false)))
        assertEquals("OTHER", Gestures.classify(hand(false, true, true, false)))
    }

    @Test fun mirroredCursor() {
        val p = Gestures.toScreen(P(0.2f, 0.5f))
        assertTrue("hand on the camera's left = screen right", p.x > 0.5f)
        assertEquals(0.5f, p.y, 1e-4f)
    }

    @Test fun traceScore() {
        val a = 16f / 9
        val c = Shapes.circle(a)
        val perfect = Trace.score(c, c, a)
        assertTrue(perfect.meanErrPct < 0.01 && perfect.coveragePct == 100)
        val half = Trace.score(c, c.take(c.size / 2), a)
        assertTrue(half.coveragePct in 45..60)
        assertEquals(0, Trace.score(c, emptyList(), a).coveragePct)
    }

    @Test fun lossCounting() {
        val lc = LossCounter(500)
        var t = 0L
        repeat(10) { lc.frame(true, t, 40); t += 33 }
        repeat(6) { lc.frame(false, t, 40); t += 33 }   // ~0.2 s gap: covered by the hold
        repeat(10) { lc.frame(true, t, 40); t += 33 }
        assertEquals(1, lc.losses.size)
        assertEquals(100, lc.withHoldPct())
        assertTrue(lc.seenPct() < 100)
    }
}
