package com.rajdeep.unidoc.core.imaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {
    @Test
    fun orderedHandlesShuffledInput() {
        val q = Quad.ordered(listOf(Pt(90.0, 110.0), Pt(10.0, 5.0), Pt(5.0, 100.0), Pt(100.0, 0.0)))
        assertEquals(Pt(10.0, 5.0), q.tl)
        assertEquals(Pt(100.0, 0.0), q.tr)
        assertEquals(Pt(90.0, 110.0), q.br)
        assertEquals(Pt(5.0, 100.0), q.bl)
    }

    @Test
    fun areaAnglesConvexity() {
        val sq = Quad.full(101, 101)
        assertEquals(10000.0, sq.area(), 1e-6)
        sq.angles().forEach { assertEquals(90.0, it, 1e-6) }
        assertTrue(sq.isConvex())
        assertFalse(Quad(Pt(0.0, 0.0), Pt(10.0, 0.0), Pt(2.0, 2.0), Pt(0.0, 10.0)).isConvex())
    }

    @Test
    fun stabilityRequiresSteadySharpFrames() {
        val t = StabilityTracker(holdMillis = 300, minFrames = 3, tolerance = 0.02, minSharpness = 5.0)
        val q = Quad(Pt(0.2, 0.2), Pt(0.8, 0.2), Pt(0.8, 0.8), Pt(0.2, 0.8))
        var now = 0L
        fun feed(quad: Quad?, sharp: Double = 100.0, dt: Long = 100, brightness: Double = 128.0): Float {
            now += dt
            return t.update(quad, sharp, brightness, now)
        }
        assertEquals(0f, feed(q))
        feed(q)
        assertFalse("needs the hold time", t.isReady)
        feed(q)
        feed(q)
        assertTrue(t.isReady)
        // Moving resets.
        val moved = q.scaled(1.1)
        assertEquals(0f, feed(moved))
        // A slow drift (small per frame, large overall) never counts as steady.
        var drift = moved
        repeat(10) {
            drift = Quad(
                Pt(drift.tl.x + 0.006, drift.tl.y),
                Pt(drift.tr.x + 0.006, drift.tr.y),
                Pt(drift.br.x + 0.006, drift.br.y),
                Pt(drift.bl.x + 0.006, drift.bl.y)
            )
            feed(drift)
        }
        assertFalse("drift must not complete", t.isReady)
        // Mid-focus-sweep frames (much softer than the sharpest seen) hold it just short of ready.
        t.reset()
        feed(q, 100.0)
        repeat(6) { feed(q, 40.0) }
        assertFalse("blurry frames must not complete", t.isReady)
        feed(q, 95.0)
        assertTrue("sharp again completes", t.isReady)
        // A blank page (low absolute sharpness, but steady) still completes.
        t.reset()
        repeat(5) { feed(q, 9.0) }
        assertTrue("low-texture pages must still auto-capture", t.isReady)
        assertEquals(0f, feed(null))
    }
}
