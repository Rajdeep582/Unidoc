package com.rajdeep.unidoc.core.imaging

import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc

/** "Same page" vs "next page" between preview frames (batch auto-capture must not re-shoot a page). */
class PageSignatureTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun setup() = Fixtures.loadOpenCv()
    }

    private fun frame(page: Mat, corners: List<Point>, gain: Double = 1.0): Pair<Mat, Quad> {
        val img = Scenes.place(page, Scenes.wood(1500, 2000, 3), corners)
        if (gain != 1.0) Core.multiply(img, Scalar(gain, gain, gain), img)
        val gray = Mat()
        Imgproc.cvtColor(img, gray, Imgproc.COLOR_BGR2GRAY)
        val q = Quad(
            Pt(corners[0].x / 1500, corners[0].y / 2000),
            Pt(corners[1].x / 1500, corners[1].y / 2000),
            Pt(corners[2].x / 1500, corners[2].y / 2000),
            Pt(corners[3].x / 1500, corners[3].y / 2000)
        )
        return gray to q
    }

    private fun pts(vararg v: Double) = v.toList().chunked(2).map { Point(it[0], it[1]) }

    @Test
    fun samePageMatchesNewPageDoesNot() {
        val a = Fixtures.page(seed = 1)
        val b = Fixtures.page(seed = 2)
        val c1 = pts(260.0, 300.0, 1240.0, 250.0, 1330.0, 1720.0, 180.0, 1780.0)
        // The phone moved and tilted a little, and exposure changed.
        val c2 = pts(300.0, 340.0, 1260.0, 320.0, 1300.0, 1760.0, 230.0, 1790.0)
        val (f1, q1) = frame(a, c1)
        val (f2, q2) = frame(a, c2, gain = 0.8)
        val (f3, q3) = frame(b, c1)
        val s1 = PageSignature.of(f1, q1)!!
        val same = PageSignature.similarity(s1, PageSignature.of(f2, q2)!!)
        val other = PageSignature.similarity(s1, PageSignature.of(f3, q3)!!)
        println("SIGNATURE same=%.3f other=%.3f".format(same, other))
        assertTrue("same page should match ($same)", same > 0.85)
        assertTrue("a different page must not ($other)", other < 0.7)
    }
}
