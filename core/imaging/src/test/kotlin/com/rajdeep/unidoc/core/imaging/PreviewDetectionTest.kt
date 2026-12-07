package com.rajdeep.unidoc.core.imaging

import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** Live-preview configuration (grey ~960 px frame, detect at 400, refine): the overlay must hug the page. */
class PreviewDetectionTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun setup() = Fixtures.loadOpenCv()
    }

    @Test
    fun previewOutlineIsPrecise() {
        val detector = DocumentDetector(workingSize = 400, refine = true, refineSize = 960)
        val errors = ArrayList<Double>()
        (Scenes.all() + Scenes.physical()).forEach { s ->
            val corners = s.corners ?: return@forEach
            val gray = Mat()
            Imgproc.cvtColor(s.image, gray, Imgproc.COLOR_BGR2GRAY)
            val small = Mat()
            val f = 0.48
            Imgproc.resize(gray, small, Size(gray.cols() * f, gray.rows() * f), 0.0, 0.0, Imgproc.INTER_AREA)
            val r = detector.detect(small)
            if (r != null) {
                val e = cornerError(r.quad.scaled(1 / f), corners, s.image.cols(), s.image.rows())
                println("PREVIEW %.2f%% %s".format(e, s.name))
                errors += e
            }
            gray.release()
            small.release()
        }
        errors.sort()
        // Median well under 0.1% of the diagonal (the unrefined preview quad was ~1%).
        assertTrue("median ${errors[errors.size / 2]}", errors[errors.size / 2] < 0.1)
        assertTrue("found ${errors.size}", errors.size >= 17)
    }
}
