package com.rajdeep.unidoc.core.imaging

import kotlin.math.sqrt
import kotlin.random.Random
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfInt
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc

/** Synthetic rectified page photo with known clean original and region masks, for filter quality metrics. */
object FilterBench {
    class Sample(
        val name: String,
        val clean: Mat,
        val photo: Mat,
        val text: Mat,
        val paper: Mat,
        val picture: Rect,
        val header: Rect,
        val stamp: Rect,
        val shadowMask: Mat
    )

    fun cleanPage(w: Int = 1240, h: Int = 1754): Triple<Mat, Mat, Rect> {
        val page = Mat(h, w, CvType.CV_8UC3, Scalar(243.0, 246.0, 247.0))
        val text = Mat(h, w, CvType.CV_8UC1, Scalar(0.0))
        val rnd = Random(7)
        // Heading text.
        Imgproc.putText(
            page,
            "Quarterly Report 2026",
            Point(90.0, 120.0),
            Imgproc.FONT_HERSHEY_DUPLEX,
            2.2,
            Scalar(25.0, 25.0, 25.0),
            4,
            Imgproc.LINE_AA
        )
        Imgproc.putText(
            text,
            "Quarterly Report 2026",
            Point(90.0, 120.0),
            Imgproc.FONT_HERSHEY_DUPLEX,
            2.2,
            Scalar(255.0),
            4,
            Imgproc.LINE_AA
        )
        // Coloured header band (brand blue).
        Imgproc.rectangle(page, Rect(90, 160, 700, 40), Scalar(170.0, 90.0, 30.0), -1)
        // Picture block: smooth colourful gradient + shapes, large (bigger than any local window).
        val pic = Rect(700, 300, 450, 380)
        for (y in 0 until pic.height) {
            for (x in 0 until pic.width) {
                val u = x / pic.width.toDouble()
                val v = y / pic.height.toDouble()
                page.put(
                    pic.y + y,
                    pic.x + x,
                    byteArrayOf((60 + 120 * v).toInt().toByte(), (90 + 100 * u).toInt().toByte(), (150 + 80 * (1 - v)).toInt().toByte())
                )
            }
        }
        Imgproc.circle(page, Point(pic.x + 150.0, pic.y + 190.0), 90, Scalar(40.0, 140.0, 60.0), -1)
        // Body text: lines of small words.
        var y = 260
        val words = listOf("invoice", "total", "amount", "the", "of", "payment", "due", "date", "account", "number", "ref", "GST", "123.45")
        while (y < h - 160) {
            var x = 90
            val right = if (y in 280..700) 660 else w - 90
            while (true) {
                val wd = words[rnd.nextInt(words.size)]
                val sz = Imgproc.getTextSize(wd, Imgproc.FONT_HERSHEY_SIMPLEX, 0.8, 2, IntArray(1))
                if (x + sz.width > right) break
                Imgproc.putText(
                    page,
                    wd,
                    Point(x.toDouble(), y.toDouble()),
                    Imgproc.FONT_HERSHEY_SIMPLEX,
                    0.8,
                    Scalar(35.0, 30.0, 30.0),
                    2,
                    Imgproc.LINE_AA
                )
                Imgproc.putText(
                    text,
                    wd,
                    Point(x.toDouble(), y.toDouble()),
                    Imgproc.FONT_HERSHEY_SIMPLEX,
                    0.8,
                    Scalar(255.0),
                    2,
                    Imgproc.LINE_AA
                )
                x += sz.width.toInt() + 14
            }
            y += 40
            if (y in 1180..1260) y = 1300
        }
        // Light table rules and a faint pencil note (must survive B&W).
        Imgproc.line(page, Point(90.0, 1220.0), Point(w - 90.0, 1220.0), Scalar(150.0, 150.0, 150.0), 2)
        Imgproc.putText(
            page,
            "faint pencil note",
            Point(100.0, 1265.0),
            Imgproc.FONT_HERSHEY_SIMPLEX,
            0.9,
            Scalar(165.0, 165.0, 165.0),
            2,
            Imgproc.LINE_AA
        )
        Imgproc.putText(
            text,
            "faint pencil note",
            Point(100.0, 1265.0),
            Imgproc.FONT_HERSHEY_SIMPLEX,
            0.9,
            Scalar(255.0),
            2,
            Imgproc.LINE_AA
        )
        // Blue stamp + yellow highlighter.
        Imgproc.circle(page, Point(1000.0, 1450.0), 90, Scalar(160.0, 60.0, 40.0), 6)
        Imgproc.rectangle(page, Rect(90, 1395, 420, 30), Scalar(110.0, 235.0, 250.0), -1)
        return Triple(page, text, pic)
    }

    private fun noise(img: Mat, sigma: Double) {
        val n = Mat(img.size(), CvType.CV_16SC3)
        Core.randn(n, 0.0, sigma)
        val f = Mat()
        img.convertTo(f, CvType.CV_16SC3)
        Core.add(f, n, f)
        f.convertTo(img, CvType.CV_8UC3)
    }

    /** Multiplies by a light field: colour cast + vignetting + soft gradient shadow + hard-edged phone shadow. */
    fun photograph(clean: Mat, cast: Boolean, hardShadow: Boolean, strength: Double): Pair<Mat, Mat> {
        val w = clean.cols()
        val h = clean.rows()
        val light = Mat(h, w, CvType.CV_32FC3)
        val shadow = Mat(h, w, CvType.CV_8UC1, Scalar(0.0))
        val row = FloatArray(w * 3)
        val sh = ByteArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val u = x / w.toDouble()
                val v = y / h.toDouble()
                var l = 0.92 - 0.25 * ((u - 0.5) * (u - 0.5) + (v - 0.45) * (v - 0.45)) // vignette
                l *= 1.0 - strength * ((u + v) - 1.1).coerceIn(0.0, 0.6) / 0.6 * 0.7 // soft gradient
                var hard = false
                if (hardShadow) {
                    // Phone/hand silhouette at the top-right with a ~25 px soft edge.
                    val d = (u * w - (w * 0.55 + 0.25 * y)) / 25.0
                    val t = (d.coerceIn(-1.0, 1.0) + 1) / 2
                    // Fades out softly towards the middle of the page (no straight horizontal cut).
                    val fade = ((0.6 - v) / 0.08).coerceIn(0.0, 1.0)
                    l *= 1 - strength * 0.9 * t * fade
                    hard = t > 0.9 && fade > 0.99
                }
                sh[x] = if (hard) 255.toByte() else 0
                val cb = if (cast) 0.78 else 1.0
                val cg = if (cast) 0.93 else 1.0
                row[x * 3] = (l * cb).toFloat()
                row[x * 3 + 1] = (l * cg).toFloat()
                row[x * 3 + 2] = l.toFloat()
            }
            light.put(y, 0, row)
            shadow.put(y, 0, sh)
        }
        val f = Mat()
        clean.convertTo(f, CvType.CV_32FC3)
        Core.multiply(f, light, f)
        val out = Mat()
        f.convertTo(out, CvType.CV_8UC3)
        Imgproc.GaussianBlur(out, out, Size(3.0, 3.0), 0.7)
        noise(out, 4.0)
        val buf = MatOfByte()
        Imgcodecs.imencode(".jpg", out, buf, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 88))
        return Imgcodecs.imdecode(buf, Imgcodecs.IMREAD_COLOR) to shadow
    }

    fun samples(): List<Sample> {
        val (clean, text, pic) = cleanPage()
        val paper = Mat()
        // Paper = not text, not coloured/graphic areas.
        val nonPaper = Mat(clean.size(), CvType.CV_8UC1, Scalar(0.0))
        val g = Mat()
        Imgproc.cvtColor(clean, g, Imgproc.COLOR_BGR2GRAY)
        Core.compare(g, Scalar(235.0), nonPaper, Core.CMP_LT)
        Imgproc.dilate(nonPaper, nonPaper, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0)))
        Core.bitwise_not(nonPaper, paper)
        return listOf(
            Triple("even light", false, false) to 0.0,
            Triple("lamp cast + gradient shadow", true, false) to 0.5,
            Triple("hard phone shadow", false, true) to 0.6,
            Triple("cast + hard shadow, dim", true, true) to 0.75
        ).map { (cfg, s) ->
            val (photo, shadow) = photograph(clean, cfg.second, cfg.third, s)
            Sample(cfg.first, clean, photo, text, paper, pic, Rect(90, 160, 700, 40), Rect(905, 1355, 190, 190), shadow)
        }
    }

    // ------------------------------------------------------------- metrics

    fun meanStd(img: Mat, mask: Mat): Pair<Double, Double> {
        val m = org.opencv.core.MatOfDouble()
        val s = org.opencv.core.MatOfDouble()
        val g = if (img.channels() == 1) img else Mat().also { Imgproc.cvtColor(img, it, Imgproc.COLOR_BGR2GRAY) }
        Core.meanStdDev(g, m, s, mask)
        return m.toArray()[0] to s.toArray()[0]
    }

    /** Mean ΔE (CIE76) between [a] and [b] in [r], after mapping each image's paper white to 255. */
    fun deltaE(a: Mat, b: Mat, r: Rect): Double {
        fun lab(m: Mat): Mat {
            val bgr = if (m.channels() == 1) Mat().also { Imgproc.cvtColor(m, it, Imgproc.COLOR_GRAY2BGR) } else m
            val f = Mat()
            bgr.submat(r).convertTo(f, CvType.CV_32FC3, 1 / 255.0)
            val l = Mat()
            Imgproc.cvtColor(f, l, Imgproc.COLOR_BGR2Lab)
            return l
        }
        val la = lab(a)
        val lb = lab(b)
        val diff = Mat()
        Core.subtract(la, lb, diff)
        Core.multiply(diff, diff, diff)
        val ch = ArrayList<Mat>()
        Core.split(diff, ch)
        val sum = Mat()
        Core.add(ch[0], ch[1], sum)
        Core.add(sum, ch[2], sum)
        Core.sqrt(sum, sum)
        return Core.mean(sum).`val`[0]
    }

    var lastPR = 0.0 to 0.0
    var zone: Mat? = null

    fun buildZone(clean: Mat, text: Mat) {
        val g = Mat()
        Imgproc.cvtColor(clean, g, Imgproc.COLOR_BGR2GRAY)
        val paperish = Mat()
        Core.compare(g, Scalar(238.0), paperish, Core.CMP_GE)
        val z = Mat()
        Core.bitwise_or(paperish, text, z)
        zone = z
    }

    /** F-measure of black pixels vs. the text mask (B&W). */
    fun fMeasure(bw: Mat, text: Mat): Double {
        val ink = Mat()
        Core.compare(bw, Scalar(128.0), ink, Core.CMP_LT)
        val truth = Mat()
        Core.compare(text, Scalar(100.0), truth, Core.CMP_GT)
        val tp = Mat()
        Core.bitwise_and(ink, truth, tp)
        // Only judge ink where the clean page is paper or text (graphics may legitimately go black).
        zone?.let { Core.bitwise_and(ink, it, ink) }
        val t = Core.countNonZero(tp).toDouble()
        val p = Core.countNonZero(ink).toDouble()
        val g = Core.countNonZero(truth).toDouble()
        val prec = if (p == 0.0) 0.0 else t / p
        val rec = if (g == 0.0) 0.0 else t / g
        lastPR = prec to rec
        return if (prec + rec == 0.0) 0.0 else 2 * prec * rec / (prec + rec)
    }

    fun inkContrast(img: Mat, text: Mat, paper: Mat): Double {
        val t = Mat()
        Core.compare(text, Scalar(200.0), t, Core.CMP_GT)
        return meanStd(img, paper).first - meanStd(img, t).first
    }

    fun shadowResidual(img: Mat, paper: Mat, shadow: Mat): Double {
        if (Core.countNonZero(shadow) < 100) return 0.0
        val inS = Mat()
        Core.bitwise_and(paper, shadow, inS)
        val outS = Mat()
        val ns = Mat()
        Core.bitwise_not(shadow, ns)
        Core.bitwise_and(paper, ns, outS)
        return meanStd(img, outS).first - meanStd(img, inS).first
    }
}
