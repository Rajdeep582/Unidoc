package com.rajdeep.unidoc.core.imaging

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Decides when a live detection is steady and in focus enough to auto-capture.
 *
 * Feed normalized quads (0..1) per analyzed frame. [progress] rises with the time the page has
 * stayed within [tolerance] of where the steady stretch began (an anchor, so a slow drift can't
 * count as "still" the way frame-to-frame checks did) and completes after [holdMillis] and at least
 * [minFrames] frames — the same wait on a 10 fps and a 30 fps phone.
 *
 * Focus is judged relative to the page itself: a frame must be at least [focusRatio] as sharp as
 * the sharpest frame of this steady stretch (and above a low absolute floor). An absolute threshold
 * either never passes on a blank or low-texture page or passes in the middle of an autofocus sweep;
 * the relative test waits until focus has settled. A big exposure change (metering moved onto the
 * page) restarts the sharpness reference, since sharpness scales with brightness.
 */
class StabilityTracker(
    private val holdMillis: Long = 650,
    private val minFrames: Int = 5,
    private val tolerance: Double = 0.02,
    private val minSharpness: Double = 8.0,
    private val focusRatio: Double = 0.8
) {
    private var anchor: Quad? = null
    private var since = 0L
    private var frames = 0
    private var peak = 0.0
    private var peakBrightness = 0.0

    var progress: Float = 0f
        private set

    val isReady: Boolean get() = progress >= 1f

    fun update(normalizedQuad: Quad?, sharpness: Double, brightness: Double = 128.0, timeMillis: Long = System.currentTimeMillis()): Float {
        if (normalizedQuad == null) {
            reset()
            return 0f
        }
        val a = anchor
        if (a == null || normalizedQuad.maxCornerDistance(a) > tolerance) {
            anchor = normalizedQuad
            since = timeMillis
            frames = 1
            peak = sharpness
            peakBrightness = brightness
            progress = 0f
            return 0f
        }
        frames++
        if (peakBrightness > 0 && abs(brightness - peakBrightness) / peakBrightness > 0.12) {
            peak = sharpness
            peakBrightness = brightness
        } else {
            peak = max(peak, sharpness)
        }
        val inFocus = sharpness >= minSharpness && sharpness >= peak * focusRatio
        val held = min(((timeMillis - since).toFloat() / holdMillis), frames.toFloat() / minFrames).coerceIn(0f, 1f)
        progress = if (inFocus) held else min(held, 0.95f)
        return progress
    }

    fun reset() {
        anchor = null
        frames = 0
        peak = 0.0
        progress = 0f
    }
}
