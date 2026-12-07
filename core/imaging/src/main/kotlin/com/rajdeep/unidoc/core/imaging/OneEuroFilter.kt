package com.rajdeep.unidoc.core.imaging

import kotlin.math.PI
import kotlin.math.abs

/**
 * 1€ filter (Casiez, Roussel & Vogel, CHI 2012): a low-pass filter whose cutoff rises with speed.
 * Held still, the live outline gets heavy smoothing (no shimmer); moved, it follows with little lag.
 * A fixed moving average must pick one of the two.
 *
 * [minCutoff] (Hz) sets jitter removal at rest; [beta] how fast the cutoff opens with speed (units/s).
 */
class OneEuroFilter(private val minCutoff: Double = 1.0, private val beta: Double = 0.0, private val derivativeCutoff: Double = 1.0) {
    private var lastValue = 0.0
    private var lastDerivative = 0.0
    private var lastTimeNanos = 0L
    private var initialized = false

    fun filter(value: Double, timeNanos: Long): Double {
        if (!initialized) {
            initialized = true
            lastValue = value
            lastDerivative = 0.0
            lastTimeNanos = timeNanos
            return value
        }
        val dt = ((timeNanos - lastTimeNanos) / 1e9).coerceIn(1e-3, 0.5)
        lastTimeNanos = timeNanos
        val derivative = (value - lastValue) / dt
        lastDerivative += alpha(derivativeCutoff, dt) * (derivative - lastDerivative)
        val cutoff = minCutoff + beta * abs(lastDerivative)
        lastValue += alpha(cutoff, dt) * (value - lastValue)
        return lastValue
    }

    fun reset() {
        initialized = false
    }

    private fun alpha(cutoff: Double, dt: Double): Double {
        val tau = 1.0 / (2 * PI * cutoff)
        return 1.0 / (1.0 + tau / dt)
    }
}

/** One [OneEuroFilter] per corner coordinate of a normalized quad. */
class QuadSmoother(minCutoff: Double = 0.4, beta: Double = 20.0) {
    private val filters = List(8) { OneEuroFilter(minCutoff, beta) }

    fun smooth(quad: Quad, timeNanos: Long): Quad {
        val v = quad.points.flatMap { listOf(it.x, it.y) }.mapIndexed { i, c -> filters[i].filter(c, timeNanos) }
        return Quad(Pt(v[0], v[1]), Pt(v[2], v[3]), Pt(v[4], v[5]), Pt(v[6], v[7]))
    }

    fun reset() = filters.forEach { it.reset() }
}
