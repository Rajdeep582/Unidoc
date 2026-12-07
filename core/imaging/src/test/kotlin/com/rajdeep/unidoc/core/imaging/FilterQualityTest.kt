package com.rajdeep.unidoc.core.imaging

import com.rajdeep.unidoc.core.model.ScanFilter
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Filter quality on synthetic page photos with a known clean original (lamp colour cast, vignetting,
 * gradient and hard phone shadows, sensor noise, JPEG). Thresholds sit a little under what the
 * current filters reach; the previous filters failed most of them.
 */
class FilterQualityTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun setup() {
            Fixtures.loadOpenCv()
        }
    }

    private val samples by lazy { FilterBench.samples().also { FilterBench.buildZone(it[0].clean, it[0].text) } }

    private fun gray(m: Mat): Mat = if (m.channels() == 1) m else Mat().also { Imgproc.cvtColor(m, it, Imgproc.COLOR_BGR2GRAY) }

    @Test
    fun colourFiltersGiveEvenWhitePaperUnderShadow() {
        for (f in listOf(ScanFilter.AUTO, ScanFilter.GRAYSCALE, ScanFilter.ENHANCED, ScanFilter.LIGHTEN, ScanFilter.WHITEBOARD)) {
            for (s in samples) {
                val out = ImageFilters.apply(s.photo, f)
                val (mean, std) = FilterBench.meanStd(out, s.paper)
                val shadow = FilterBench.shadowResidual(out, s.paper, s.shadowMask)
                assertTrue("$f/${s.name}: paper $mean±$std", mean > 252 && std < 4.5)
                assertTrue("$f/${s.name}: shadow residual $shadow", shadow < 5.5)
                out.release()
            }
        }
    }

    @Test
    fun magicKeepsPicturesAndColoursTrue() {
        for (s in samples.take(2)) {
            val out = ImageFilters.magic(s.photo)
            val pic = FilterBench.deltaE(out, s.clean, s.picture)
            val header = FilterBench.deltaE(out, s.clean, s.header)
            // The old background estimate bleached large pictures (ΔE ≈ 29).
            assertTrue("${s.name}: picture ΔE $pic", pic < 11)
            assertTrue("${s.name}: header ΔE $header", header < 12)
            assertTrue("${s.name}: ink contrast", FilterBench.inkContrast(out, s.text, s.paper) > 205)
        }
    }

    @Test
    fun blackWhiteHasTrueStrokeWeightAndCleanPaper() {
        for (s in samples) {
            val bw = ImageFilters.blackWhite(s.photo)
            val f = FilterBench.fMeasure(bw, s.text)
            val (precision, recall) = FilterBench.lastPR
            assertTrue("${s.name}: F $f (P $precision R $recall)", f > 0.92 && recall > 0.95)
            val (mean, _) = FilterBench.meanStd(bw, s.paper)
            assertTrue("${s.name}: paper $mean", mean > 254)
        }
    }

    @Test
    fun picturesAndDarkPagesAreNotBleached() {
        val photo = Mat()
        Imgproc.resize(samples[0].clean.submat(samples[0].picture), photo, Size(900.0, 1200.0))
        val dark = Mat(1200, 900, CvType.CV_8UC3, Scalar(40.0, 35.0, 30.0))
        Imgproc.putText(dark, "White on dark", Point(60.0, 300.0), 0, 2.0, Scalar(235.0, 235.0, 235.0), 4)
        for (m in listOf(photo, dark)) {
            val out = ImageFilters.magic(m)
            val before = Core.mean(gray(m)).`val`[0]
            val after = Core.mean(gray(out)).`val`[0]
            // Magic may brighten a little; flattening a picture by itself used to wash it out to ~240.
            assertTrue("mean $before → $after", kotlin.math.abs(after - before) < 35)
        }
    }
}
