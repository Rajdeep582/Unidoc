package com.rajdeep.unidoc.core.imaging

import kotlin.math.max
import kotlin.math.sqrt
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * A tiny, exposure-normalized picture of the page inside a quad. Comparing two of them tells
 * "still the same page" (the phone moved, the light changed) from "a new page" (turned, swapped,
 * flipped), which a comparison of whole frames or of the outline's position cannot: a new sheet put
 * in the same place has the same outline, and moving the phone changes the whole frame.
 */
object PageSignature {
    private const val W = 24
    private const val H = 32

    /** [gray]: upright frame; [quad]: normalized corners. Null for a degenerate quad. */
    fun of(gray: Mat, quad: Quad): FloatArray? = withMats {
        val g = track(gray.toGray())
        val s = 320.0 / max(g.cols(), g.rows())
        val small = mat()
        Imgproc.resize(g, small, Size(g.cols() * s, g.rows() * s), 0.0, 0.0, Imgproc.INTER_AREA)
        // Text lines are finer than the sampling grid: blur first so sampling doesn't alias.
        Imgproc.GaussianBlur(small, small, Size(0.0, 0.0), 1.6)
        val q = quad.denormalized(small.cols(), small.rows())
        if (q.area() < 64) return@withMats null
        val src = track(MatOfPoint2f(*q.points.map { Point(it.x, it.y) }.toTypedArray()))
        val dst = track(MatOfPoint2f(Point(0.0, 0.0), Point(W - 1.0, 0.0), Point(W - 1.0, H - 1.0), Point(0.0, H - 1.0)))
        val m = track(Imgproc.getPerspectiveTransform(src, dst))
        val out = mat()
        Imgproc.warpPerspective(small, out, m, Size(W.toDouble(), H.toDouble()), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
        val bytes = ByteArray(W * H)
        out.get(0, 0, bytes)
        val v = FloatArray(W * H) { (bytes[it].toInt() and 0xFF).toFloat() }
        val mean = v.average().toFloat()
        var sq = 0.0
        for (x in v) sq += (x - mean) * (x - mean)
        val std = sqrt(sq / v.size).toFloat()
        // A blank page has no pattern to compare: mark it flat (all zeros).
        if (std < 3f) FloatArray(v.size) else FloatArray(v.size) { (v[it] - mean) / std }
    }

    /**
     * Normalized cross-correlation, -1..1: ≈1 for the same page, low for a different one. Two
     * blank pages count as the same (nothing tells them apart).
     */
    fun similarity(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size) return 0.0
        val flatA = a.all { it == 0f }
        val flatB = b.all { it == 0f }
        if (flatA || flatB) return if (flatA && flatB) 1.0 else 0.0
        var dot = 0.0
        for (i in a.indices) dot += a[i] * b[i]
        return dot / a.size
    }
}
