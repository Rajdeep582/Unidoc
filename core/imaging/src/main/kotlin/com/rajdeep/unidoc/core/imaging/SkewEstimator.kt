package com.rajdeep.unidoc.core.imaging

import kotlin.math.abs
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Finds how far the text lines on a page are tilted, for one-tap auto-straighten.
 *
 * Projection-profile method: the ink is rotated through candidate angles and summed per row; when
 * the rows line up with the text lines the profile alternates sharply between full rows (text) and
 * empty rows (line gaps), so its variance peaks. A coarse 1° sweep then a 0.1° refinement around
 * the best angle. Pages without a line structure (photos, drawings, blank) return null.
 */
object SkewEstimator {
    private const val RANGE = 15.0

    /**
     * Counter-clockwise correction in degrees (OpenCV convention: positive turns the content
     * anticlockwise) that levels the text, or null when there are no text lines to go by.
     */
    fun estimate(src: Mat): Double? = withMats {
        val gray = track(src.toGray())
        val (small, _) = gray.fitWithin(1000).let { track(it.first) to it.second }
        val ink = mat()
        Imgproc.adaptiveThreshold(small, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        // Edges of the page (shadow, desk remnants) are not text: leave them out.
        val mx = (ink.cols() * 0.04).toInt()
        val my = (ink.rows() * 0.04).toInt()
        val inner = track(ink.submat(my, ink.rows() - my, mx, ink.cols() - mx))
        val total = Core.countNonZero(inner)
        val area = inner.total().toDouble()
        if (total < area * 0.004 || total > area * 0.45) return@withMats null
        // Merge letters into line-shaped blobs so the profile sees lines, not glyph details.
        val wide = track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 1.0)))
        val blobs = mat()
        Imgproc.dilate(inner, blobs, wide)

        val center = Point(blobs.cols() / 2.0, blobs.rows() / 2.0)
        val rotated = mat()
        val profile = mat()
        fun score(angle: Double): Double {
            val m = Imgproc.getRotationMatrix2D(center, angle, 1.0)
            Imgproc.warpAffine(blobs, rotated, m, blobs.size(), Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, Scalar(0.0))
            m.release()
            Core.reduce(rotated, profile, 1, Core.REDUCE_SUM, CvType.CV_32F)
            val rows = FloatArray(profile.rows())
            profile.get(0, 0, rows)
            val mean = rows.average()
            var v = 0.0
            for (r in rows) v += (r - mean) * (r - mean)
            return v / rows.size
        }

        val coarse = (-RANGE.toInt()..RANGE.toInt()).map { it.toDouble() }.associateWith(::score)
        val (best, bestScore) = coarse.maxBy { it.value }
        // A real text page has one clear peak; a photo or drawing scores about the same everywhere.
        val median = coarse.values.sorted()[coarse.size / 2]
        if (median <= 0 || bestScore / median < 1.25) return@withMats null
        var fine = best
        var fineScore = bestScore
        var a = best - 1.0
        while (a <= best + 1.0 + 1e-9) {
            val s = score(a)
            if (s > fineScore) {
                fineScore = s
                fine = a
            }
            a += 0.1
        }
        if (abs(fine) > RANGE) null else fine
    }
}
