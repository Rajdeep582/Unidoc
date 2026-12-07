package com.rajdeep.unidoc.core.imaging

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * A white page in shade on a coloured desk of the same brightness: no brightness edge at all, only
 * a colour edge. Live preview runs on colour frames and refinement falls back to colour distance.
 */
class IsoLuminantDetectionTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun setup() = Fixtures.loadOpenCv()
    }

    private val corners = listOf(Point(260.0, 300.0), Point(1240.0, 250.0), Point(1330.0, 1720.0), Point(180.0, 1780.0))

    private fun scenes(): List<Pair<String, Mat>> = listOf(
        "yellow" to Scalar(90.0, 228.0, 250.0),
        "blue" to Scalar(255.0, 215.0, 160.0),
        "green" to Scalar(150.0, 240.0, 150.0)
    ).mapIndexed { i, (name, col) ->
        val page = Fixtures.page(seed = 55 + i)
        Core.multiply(page, Scalar(0.86, 0.86, 0.86), page)
        name to Scenes.place(page, Scenes.plain(1500, 2000, col.`val`[0], col.`val`[1], col.`val`[2]), corners)
    }

    @Test
    fun previewFindsAndRefinesColourOnlyEdges() {
        val detector = DocumentDetector(workingSize = 400, refine = true, refineSize = 960)
        scenes().forEach { (name, img) ->
            val small = Mat()
            Imgproc.resize(img, small, Size(img.cols() * 0.48, img.rows() * 0.48), 0.0, 0.0, Imgproc.INTER_AREA)
            val r = detector.detect(small)
            assertNotNull("preview missed $name", r)
            val e = cornerError(r!!.quad.scaled(1 / 0.48), corners, img.cols(), img.rows())
            println("ISO preview %.3f%% %s".format(e, name))
            assertTrue("preview $name error $e%", e < 0.25)
        }
    }

    @Test
    fun stillPhotoRefinesColourOnlyEdges() {
        val detector = DocumentDetector()
        scenes().forEach { (name, img) ->
            val r = detector.detect(img)
            assertNotNull("still missed $name", r)
            val e = cornerError(r!!.quad, corners, img.cols(), img.rows())
            println("ISO still %.3f%% %s".format(e, name))
            assertTrue("still $name error $e%", e < 0.25)
        }
    }
}
