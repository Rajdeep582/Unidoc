package com.rajdeep.unidoc.core.imaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar

class SkewEstimatorTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun setup() = Fixtures.loadOpenCv()
    }

    @Test
    fun findsTiltAndStraightenUndoesIt() {
        val page = Fixtures.page(seed = 4)
        for (tilt in listOf(-6.0, -2.5, 0.0, 3.0, 8.0)) {
            // straighten(+t) turns the content clockwise by t.
            val tilted = if (tilt == 0.0) page.clone() else PerspectiveWarper.straighten(page, tilt)
            val correction = SkewEstimator.estimate(tilted)
            assertNotNull("no estimate for $tilt°", correction)
            // The anticlockwise correction equals the clockwise tilt.
            assertEquals("tilt $tilt°", tilt, correction!!, 0.35)
            // Applying it with the editor's convention (tilt -= correction) levels the page.
            val fixed = PerspectiveWarper.straighten(tilted, -correction)
            val residual = SkewEstimator.estimate(fixed) ?: 0.0
            assertTrue("residual $residual after $tilt°", kotlin.math.abs(residual) < 0.35)
        }
    }

    @Test
    fun blankPageHasNoAnswer() {
        val blank = Mat(1600, 1131, CvType.CV_8UC3, Scalar(250.0, 250.0, 250.0))
        assertNull(SkewEstimator.estimate(blank))
    }
}
