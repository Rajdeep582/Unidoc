package com.rajdeep.unidoc.core.imaging

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Test

class OneEuroFilterTest {
    private val frame = 33_000_000L // ~30 fps

    @Test
    fun removesJitterWhileStill() {
        val f = OneEuroFilter(minCutoff = 0.4, beta = 20.0)
        val rnd = Random(1)
        var maxDev = 0.0
        for (i in 0 until 120) {
            val out = f.filter(0.5 + rnd.nextDouble(-0.004, 0.004), i * frame)
            if (i > 10) maxDev = maxOf(maxDev, abs(out - 0.5))
        }
        // Raw jitter is ±0.004; a 50/50 moving average leaves ~0.0026.
        assertTrue("jitter left: $maxDev", maxDev < 0.0023)
    }

    @Test
    fun followsMovementWithLittleLag() {
        val f = OneEuroFilter(minCutoff = 0.4, beta = 20.0)
        var out = 0.0
        // Page slides 0.3 of the frame in one second.
        for (i in 0..30) out = f.filter(0.2 + 0.3 * i / 30.0, i * frame)
        // A 50/50 moving average lags 0.01 here.
        assertTrue("lag: ${0.5 - out}", 0.5 - out < 0.007)
    }
}
