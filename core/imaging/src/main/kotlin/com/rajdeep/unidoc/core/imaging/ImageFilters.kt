package com.rajdeep.unidoc.core.imaging

import com.rajdeep.unidoc.core.model.ScanFilter
import kotlin.math.pow
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Document enhancement filters. Input is 8-bit BGR; colour filters return BGR, B&W and Gray return
 * 1-channel.
 *
 * Every filter except Original starts from the same **flattened** page: the paper's light field
 * (shadows, vignetting, lamp colour) is estimated and divided out, so paper becomes even white and
 * ink keeps its colour. The estimate is what decides quality:
 *  - **Closing**, not dilation, removes the ink. Dilation shifts every shadow edge outwards by half
 *    the kernel and left a grey halo along hand/phone shadows; closing keeps edges in place.
 *  - **Paper mask + push-pull fill.** Only pixels that look like paper (paper chromaticity, not
 *    near-black) vote; photos, logos and colour blocks larger than the kernel are filled in from
 *    the paper around them. Before, such areas were divided by themselves and bleached to white.
 * Tone curves then run per filter on the flattened page. Paper noise is clipped to pure white,
 * sharpening runs on luminance only (no colour fringes) and saturation is changed in YCrCb, which
 * leaves the white paper neutral.
 */
object ImageFilters {

    fun apply(srcBgr: Mat, filter: ScanFilter): Mat = when (filter) {
        ScanFilter.ORIGINAL -> srcBgr.clone()
        ScanFilter.AUTO -> magic(srcBgr)
        ScanFilter.BLACK_WHITE -> blackWhite(srcBgr)
        ScanFilter.GRAYSCALE -> grayscale(srcBgr)
        ScanFilter.ENHANCED -> enhanced(srcBgr)
        ScanFilter.LIGHTEN -> lighten(srcBgr)
        ScanFilter.WHITEBOARD -> whiteboard(srcBgr)
    }

    /** Magic: shadow-free, white-balanced, crisp dark text, colours kept true and a touch richer. */
    fun magic(src: Mat): Mat = withMats {
        val flat = track(flatten(src))
        val toned = track(tone(flat, black = 10, white = 242, gamma = 1.0))
        finish(toned, chroma = 1.06, sharpen = 0.55)
    }

    /**
     * Black & white: clean bilevel text, faint pencil kept, specks removed, solid areas filled.
     *
     * The Tune sliders (each -1..1) act on the binarization, since brightening or adding contrast to
     * a finished 1-bit page would only turn black ink grey: [brightness] sets the stroke weight
     * (lighter = thinner strokes, darker = bolder), [contrast] how faint a mark may be and still
     * count as ink (more = cleaner page, less = faint pencil kept), [sharpness] edge crispness.
     */
    fun blackWhite(src: Mat, brightness: Float = 0f, contrast: Float = 0f, sharpness: Float = 0f): Mat = withMats {
        val flat = track(flatten(src))
        var gray = track(flat.toGray())
        // Light denoise first: sensor grain on flattened paper must not become speckles.
        Imgproc.GaussianBlur(gray, gray, Size(0.0, 0.0), 0.7)
        if (sharpness > 0f) {
            gray = track(unsharp(gray, amount = sharpness * 1.0, sigma = 1.0))
        } else if (sharpness < 0f) {
            Imgproc.GaussianBlur(gray, gray, Size(0.0, 0.0), -sharpness * 1.4 + 0.1)
        }
        val bw = track(
            binarize(
                gray,
                level = (0.5 - brightness * 0.35).coerceIn(0.15, 0.85),
                minContrast = 40.0 * (1 + contrast * (if (contrast > 0) 0.9 else 0.6)),
                solidBelow = 125.0 - brightness * 45
            )
        )
        // Specks below ~a quarter of a full stop at this resolution (dots, i-dots must survive).
        despeckle(bw, minArea = maxOf(3, ((maxOf(gray.cols(), gray.rows()) / 1000.0).pow(2) * 2).toInt()))
        bw.clone()
    }

    /** Gray: flattened luminance with a clean white and deep black. */
    fun grayscale(src: Mat): Mat = withMats {
        val flat = track(flatten(src))
        val gray = track(flat.toGray())
        val toned = track(tone(gray, black = 18, white = 240, gamma = 1.06))
        unsharp(toned, amount = 0.6, sigma = 1.0)
    }

    /** Vivid: Magic with stronger colour and local contrast — for colour documents, cards, posters. */
    fun enhanced(src: Mat): Mat = withMats {
        val flat = track(flatten(src))
        val toned = track(tone(flat, black = 20, white = 236, gamma = 1.1))
        finish(toned, chroma = 1.35, sharpen = 0.6, clarity = 0.35)
    }

    /** Lighten: shadow-free and brighter mid-tones — for dim photos and dark paper; ink stays legible. */
    fun lighten(src: Mat): Mat = withMats {
        val flat = track(flatten(src))
        val toned = track(tone(flat, black = 8, white = 240, gamma = 0.78))
        finish(toned, chroma = 1.05, sharpen = 0.35)
    }

    /** Board: whiteboard glare and ghosting removed, marker strokes dense and saturated. */
    fun whiteboard(src: Mat): Mat = withMats {
        val flat = track(flatten(src, kernelFraction = 1.0 / 30))
        val toned = track(tone(flat, black = 35, white = 212, gamma = 1.15))
        finish(toned, chroma = 1.7, sharpen = 0.5, sigma = 1.2)
    }

    /**
     * Colour finishing in one YCrCb pass: optional clarity (large-radius contrast) and unsharp mask on
     * luminance only — sharper text without coloured fringes or chroma noise — and colourfulness
     * scaled on Cr/Cb, which leaves white paper and greys neutral (HSV saturation tints them).
     */
    private fun finish(bgr: Mat, chroma: Double, sharpen: Double, sigma: Double = 1.0, clarity: Double = 0.0): Mat = withMats {
        val ycc = mat()
        Imgproc.cvtColor(bgr, ycc, Imgproc.COLOR_BGR2YCrCb)
        val ch = ArrayList<Mat>()
        Core.split(ycc, ch)
        ch.forEach { track(it) }
        var y = ch[0]
        if (clarity > 0) {
            // Blur on a ¼-size copy: the radius is ~1% of the page, far too big to run at full size.
            val small = mat()
            Imgproc.resize(y, small, Size(y.cols() / 4.0, y.rows() / 4.0), 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.GaussianBlur(small, small, Size(0.0, 0.0), maxOf(y.cols(), y.rows()) / 4.0 / 120.0)
            val blur = mat()
            Imgproc.resize(small, blur, y.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
            val lifted = mat()
            Core.addWeighted(y, 1 + clarity, blur, -clarity, 0.0, lifted)
            y = lifted
        }
        if (sharpen > 0) y = track(unsharp(y, sharpen, sigma))
        if (chroma != 1.0) {
            ch[1].convertTo(ch[1], -1, chroma, 128 * (1 - chroma))
            ch[2].convertTo(ch[2], -1, chroma, 128 * (1 - chroma))
        }
        Core.merge(listOf(y, ch[1], ch[2]), ycc)
        val out = Mat()
        Imgproc.cvtColor(ycc, out, Imgproc.COLOR_YCrCb2BGR)
        out
    }

    /**
     * Manual adjustments, each in -1..1: brightness ±60 levels, contrast ×0.4..1.6,
     * saturation ×0..2 (colour only, on chroma), sharpness = unsharp mask (+) or gentle blur (−).
     * (B&W pages apply them inside [blackWhite] instead.)
     */
    fun adjust(src: Mat, brightness: Float, contrast: Float, saturation: Float, sharpness: Float): Mat = withMats {
        var cur: Mat = track(src.clone())
        if (brightness != 0f || contrast != 0f) {
            val alpha = 1.0 + contrast * 0.6
            val beta = brightness * 60.0 + (1 - alpha) * 128
            val out = mat()
            cur.convertTo(out, -1, alpha, beta)
            cur = out
        }
        if (saturation != 0f && cur.channels() == 3) cur = track(chroma(cur, (1.0 + saturation).coerceAtLeast(0.0)))
        if (sharpness > 0f) {
            cur = track(unsharp(cur, amount = sharpness * 1.2, sigma = 1.2))
        } else if (sharpness < 0f) {
            val out = mat()
            Imgproc.GaussianBlur(cur, out, Size(0.0, 0.0), -sharpness * 2.0 + 0.1)
            cur = out
        }
        cur.clone()
    }

    // ------------------------------------------------------------------ flattening

    /** Working size for the light-field estimate (it is smooth, so this loses nothing). */
    private const val FIELD_SIZE = 900

    /**
     * Divides the page by its estimated paper light field: paper → ~255, shadows and colour cast
     * gone, ink and pictures keep their colour relative to the paper. BGR in, BGR out.
     */
    fun flatten(src: Mat, kernelFraction: Double = 1.0 / 40): Mat = withMats {
        val bgr = if (src.channels() == 3) src else mat().also { Imgproc.cvtColor(src, it, Imgproc.COLOR_GRAY2BGR) }
        val (small, _) = bgr.fitWithin(FIELD_SIZE).let { track(it.first) to it.second }
        val k = (maxOf(small.cols(), small.rows()) * kernelFraction).toInt().coerceIn(7, 61).odd()
        // 1. Remove ink: closing (max then min) erases dark marks thinner than k and leaves
        //    shadow edges where they are.
        val closed = mat()
        Imgproc.morphologyEx(
            small,
            closed,
            Imgproc.MORPH_CLOSE,
            track(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(k.toDouble(), k.toDouble())))
        )
        Imgproc.medianBlur(closed, closed, 5)
        // 2. Which pixels are paper.
        val mask = track(paperMask(closed, k))
        // 3. Fill everything else (photos, colour blocks) from the surrounding paper.
        val channels = ArrayList<Mat>()
        Core.split(closed, channels)
        channels.forEach { track(it) }
        val coverage = Core.countNonZero(mask).toDouble() / (mask.cols() * mask.rows())
        val field = mat()
        if (coverage < 0.04 || inkFraction(small, closed, mask) < 0.003) {
            // Hardly any paper, or "paper" with no ink on it — a photo or smooth artwork, whose own
            // gradients would be mistaken for shading. Don't invent a light field; only lift the
            // brightest tone towards white so the picture itself is left alone.
            val white = paperWhite(closed)
            field.create(small.size(), CvType.CV_8UC3)
            field.setTo(Scalar(white[0], white[1], white[2]))
        } else {
            val weight = mat()
            mask.convertTo(weight, CvType.CV_32F, 1 / 255.0)
            val filled = channels.map { c -> track(pushPull(c, weight)) }
            val merged = mat()
            Core.merge(filled, merged)
            // Smooth the tiny steps of the median/closing without blurring real shadow edges much.
            Imgproc.GaussianBlur(merged, merged, Size(0.0, 0.0), k / 6.0)
            merged.convertTo(field, CvType.CV_8UC3)
        }
        Core.max(field, Scalar(12.0, 12.0, 12.0), field) // no divide-by-dark blow-ups
        val full = mat()
        Imgproc.resize(field, full, bgr.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
        val out = Mat()
        Core.divide(bgr, full, out, 255.0)
        out
    }

    /**
     * Paper = pixels whose chromaticity matches the page's paper and that aren't near-black.
     * Shadows keep the paper's chromaticity (they only scale its brightness); pictures, logos and
     * coloured blocks don't. Eroded so fills don't take colour bleeding from picture borders.
     */
    private fun paperMask(closed: Mat, k: Int): Mat = withMats {
        val w = closed.cols()
        val h = closed.rows()
        val n = w * h
        val data = ByteArray(n * 3)
        closed.get(0, 0, data)
        val luma = FloatArray(n)
        for (i in 0 until n) {
            val b = data[i * 3].toInt() and 0xFF
            val g = data[i * 3 + 1].toInt() and 0xFF
            val r = data[i * 3 + 2].toInt() and 0xFF
            luma[i] = 0.114f * b + 0.587f * g + 0.299f * r
        }
        val level = percentile(luma, 0.9)
        // A dark page (night shot, slide, inverted print) has no light paper to model the light from.
        if (level < 80f) return@withMats Mat(h, w, CvType.CV_8UC1, Scalar(0.0))
        // Paper chromaticity from the bright pixels (median of each normalized channel).
        val cb = ArrayList<Float>()
        val cg = ArrayList<Float>()
        for (i in 0 until n step 3) {
            if (luma[i] < level * 0.85f) continue
            val b = (data[i * 3].toInt() and 0xFF) + 1f
            val g = (data[i * 3 + 1].toInt() and 0xFF) + 1f
            val r = (data[i * 3 + 2].toInt() and 0xFF) + 1f
            val s = b + g + r
            cb += b / s
            cg += g / s
        }
        if (cb.isEmpty()) return@withMats Mat(h, w, CvType.CV_8UC1, Scalar(0.0))
        cb.sort()
        cg.sort()
        val pb = cb[cb.size / 2]
        val pg = cg[cg.size / 2]
        val pr = 1 - pb - pg
        val mask = ByteArray(n)
        for (i in 0 until n) {
            val b = (data[i * 3].toInt() and 0xFF) + 1f
            val g = (data[i * 3 + 1].toInt() and 0xFF) + 1f
            val r = (data[i * 3 + 2].toInt() and 0xFF) + 1f
            val s = b + g + r
            val d = kotlin.math.abs(b / s - pb) + kotlin.math.abs(g / s - pg) + kotlin.math.abs(r / s - pr)
            // Dark pixels have noisy chromaticity; allow a little more there.
            val tol = if (luma[i] > level * 0.5f) 0.07f else 0.10f
            mask[i] = if (d < tol && luma[i] > level * 0.15f) 255.toByte() else 0
        }
        val m = Mat(h, w, CvType.CV_8UC1)
        m.put(0, 0, mask)
        // Muted areas of a picture can match the paper's colour. They are cut off from the paper by
        // the picture's sharp outline, while even a hard shadow fades over many pixels — so split the
        // mask along sharp edges and keep only large connected pieces (the paper itself).
        val lumaMat = track(Mat(h, w, CvType.CV_32F)).also { it.put(0, 0, luma) }
        val grad = mat()
        Imgproc.morphologyEx(
            lumaMat,
            grad,
            Imgproc.MORPH_GRADIENT,
            track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0)))
        )
        val barrier = mat()
        Core.compare(grad, Scalar(30.0), barrier, Core.CMP_GT)
        Imgproc.dilate(barrier, barrier, track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))))
        m.setTo(Scalar(0.0), barrier)
        keepLargeParts(m)
        // Drop isolated "paper" specks inside pictures, then keep clear of picture borders.
        Imgproc.morphologyEx(m, m, Imgproc.MORPH_OPEN, track(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0))))
        val e = (k / 3).coerceAtLeast(3).odd().toDouble()
        Imgproc.erode(m, m, track(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(e, e))))
        m
    }

    /** Share of paper-mask pixels that hold ink (the closing removed something dark there). */
    private fun inkFraction(small: Mat, closed: Mat, mask: Mat): Double = withMats {
        val a = track(small.toGray())
        val b = track(closed.toGray())
        val diff = mat()
        Core.subtract(b, a, diff)
        val ink = mat()
        Core.compare(diff, Scalar(20.0), ink, Core.CMP_GT)
        Core.bitwise_and(ink, mask, ink)
        val m = Core.countNonZero(mask)
        if (m == 0) 0.0 else Core.countNonZero(ink).toDouble() / m
    }

    /** Keeps connected parts of [mask] that are large (≥3% of the image or ≥25% of the largest part). */
    private fun keepLargeParts(mask: Mat) = withMats {
        val labels = mat()
        val stats = mat()
        val n = Imgproc.connectedComponentsWithStats(mask, labels, stats, mat(), 4, CvType.CV_32S)
        if (n <= 2) return@withMats
        val area = IntArray(n)
        val a = IntArray(1)
        for (i in 1 until n) {
            stats.get(i, Imgproc.CC_STAT_AREA, a)
            area[i] = a[0]
        }
        val largest = area.max()
        val minKeep = minOf(largest * 0.25, mask.cols() * mask.rows() * 0.03)
        val lab = IntArray(mask.cols() * mask.rows())
        labels.get(0, 0, lab)
        val px = ByteArray(lab.size)
        mask.get(0, 0, px)
        for (i in lab.indices) if (lab[i] > 0 && area[lab[i]] < minKeep) px[i] = 0
        mask.put(0, 0, px)
    }

    /** Brightest roughly-neutral tone per channel (used when the page has no paper to measure). */
    private fun paperWhite(bgr: Mat): DoubleArray {
        val ch = ArrayList<Mat>()
        Core.split(bgr, ch)
        val out = DoubleArray(3) { c ->
            val d = ByteArray(ch[c].cols() * ch[c].rows())
            ch[c].get(0, 0, d)
            percentile(FloatArray(d.size) { (d[it].toInt() and 0xFF).toFloat() }, 0.99).toDouble().coerceAtLeast(215.0)
        }
        ch.forEach { it.release() }
        return out
    }

    /**
     * Push-pull hole filling (Gortler et al.): a weighted image pyramid is built down until every
     * cell has support, then pulled back up, taking a level's own value where its weight is high
     * and the coarser estimate elsewhere. Fills large holes smoothly from their surroundings.
     */
    private fun pushPull(channel: Mat, weight: Mat): Mat = withMats {
        val value = mat()
        channel.convertTo(value, CvType.CV_32F)
        val a = ArrayList<Mat>()
        val w = ArrayList<Mat>()
        a += track(Mat()).also { Core.multiply(value, weight, it) }
        w += track(weight.clone())
        while (minOf(a.last().cols(), a.last().rows()) > 6) {
            a += mat().also { Imgproc.pyrDown(a.last(), it) }
            w += mat().also { Imgproc.pyrDown(w.last(), it) }
        }
        val eps = Scalar(1e-4)
        var est = mat()
        Core.divide(a.last(), track(Mat()).also { Core.max(w.last(), eps, it) }, est)
        for (i in a.size - 2 downTo 0) {
            val up = mat()
            Imgproc.resize(est, up, a[i].size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
            val own = mat()
            Core.divide(a[i], track(Mat()).also { Core.max(w[i], eps, it) }, own)
            val c = mat()
            w[i].convertTo(c, -1, 4.0, 0.0)
            Core.min(c, Scalar(1.0), c)
            // est = c·own + (1−c)·up
            val next = mat()
            Core.subtract(own, up, next)
            Core.multiply(next, c, next)
            Core.add(next, up, next)
            est = next
        }
        est.clone()
    }

    // ------------------------------------------------------------------ tone & colour

    /**
     * Per-channel tone curve: [black]..[white] stretched to 0..255 with [gamma] (>1 darkens mid-tones,
     * i.e. denser ink). Values above [white] clip to pure white — that erases paper grain and the
     * last trace of shading.
     */
    fun tone(src: Mat, black: Int, white: Int, gamma: Double): Mat {
        val lut = Mat(1, 256, CvType.CV_8U)
        lut.put(
            0,
            0,
            ByteArray(256) { i ->
                val t = ((i - black).toDouble() / (white - black)).coerceIn(0.0, 1.0)
                (255.0 * t.pow(gamma)).toInt().coerceIn(0, 255).toByte()
            }
        )
        val out = Mat()
        Core.LUT(src, lut, out)
        lut.release()
        return out
    }

    // ------------------------------------------------------------------ binarization

    /**
     * Mid-level local threshold for a flattened page: each pixel is compared with the halfway point
     * between the local paper level (max) and the local ink level (min), both smoothed over a few
     * stroke widths. Strokes come out at their true weight — Sauvola's threshold sits near the
     * paper and fattens every letter — and faint pencil still separates because the halfway point
     * follows how dark the nearby ink actually is. Flat areas (no ink nearby) stay white; solid dark
     * areas stay black.
     */
    fun binarize(gray: Mat, level: Double = 0.5, minContrast: Double = 40.0, solidBelow: Double = 125.0): Mat = withMats {
        val longest = maxOf(gray.cols(), gray.rows())
        val w = (longest / 140).coerceIn(7, 41).odd().toDouble()
        val kernel = track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(w, w)))
        val hi = mat()
        val lo = mat()
        Imgproc.dilate(gray, hi, kernel)
        Imgproc.erode(gray, lo, kernel)
        val smooth = Size(w * 2 + 1, w * 2 + 1)
        Imgproc.blur(hi, hi, smooth)
        Imgproc.blur(lo, lo, smooth)
        // Threshold at [level] between the local ink (lo) and paper (hi) levels; 0.5 = halfway.
        val mid = mat()
        Core.addWeighted(hi, level, lo, 1 - level, 0.0, mid)
        val contrast = mat()
        Core.subtract(hi, lo, contrast)
        // Ink: darker than the threshold where there is real contrast nearby.
        val dark = mat()
        Core.compare(gray, mid, dark, Core.CMP_LT)
        val enough = mat()
        Core.compare(contrast, Scalar(minContrast), enough, Core.CMP_GT)
        Core.bitwise_and(dark, enough, dark)
        // Solid dark areas (headings, logos, photos) have no local contrast inside: keep them filled.
        val solid = mat()
        Core.compare(gray, Scalar(solidBelow), solid, Core.CMP_LT)
        Core.bitwise_or(dark, solid, dark)
        val out = Mat()
        Core.bitwise_not(dark, out)
        out
    }

    /**
     * Sauvola adaptive binarization — robust to uneven lighting and faint text.
     * T = m · (1 + k · (s / R − 1)) over a window ≈ page/40.
     */
    fun sauvola(gray: Mat, k: Double = 0.2, r: Double = 128.0): Mat = withMats {
        val w = (maxOf(gray.cols(), gray.rows()) / 40).coerceIn(15, 101).odd().toDouble()
        val f = mat()
        gray.convertTo(f, CvType.CV_32F)
        val mean = mat()
        Imgproc.boxFilter(f, mean, CvType.CV_32F, Size(w, w))
        val sq = mat()
        Core.multiply(f, f, sq)
        val sqMean = mat()
        Imgproc.boxFilter(sq, sqMean, CvType.CV_32F, Size(w, w))
        val meanSq = mat()
        Core.multiply(mean, mean, meanSq)
        val variance = mat()
        Core.subtract(sqMean, meanSq, variance)
        Core.max(variance, Scalar(0.0), variance)
        val std = mat()
        Core.sqrt(variance, std)
        // thresh = mean * (1 + k*(std/r - 1))
        val t = mat()
        Core.multiply(std, Scalar(k / r), t)
        Core.add(t, Scalar(1.0 - k), t)
        Core.multiply(mean, t, t)
        val mask = mat()
        Core.compare(f, t, mask, Core.CMP_GT)
        // Sauvola hollows out large solid ink areas (headers, logos, photos); force clearly dark
        // pixels to black so they stay filled.
        val dark = mat()
        Core.compare(f, Scalar(110.0), dark, Core.CMP_LT)
        mask.setTo(Scalar(0.0), dark)
        mask.clone()
    }

    /** Removes black specks smaller than [minArea] pixels (sensor noise, dust) from a bilevel page. */
    private fun despeckle(bw: Mat, minArea: Int) = withMats {
        val ink = mat()
        Core.bitwise_not(bw, ink)
        val labels = mat()
        val stats = mat()
        val n = Imgproc.connectedComponentsWithStats(ink, labels, stats, mat(), 8, CvType.CV_32S)
        if (n <= 1) return@withMats
        val small = BooleanArray(n)
        val area = IntArray(1)
        for (i in 1 until n) {
            stats.get(i, Imgproc.CC_STAT_AREA, area)
            small[i] = area[0] < minArea
        }
        if (small.none { it }) return@withMats
        val lut = IntArray(n) { if (small[it]) 1 else 0 }
        val lab = IntArray(labels.cols() * labels.rows())
        labels.get(0, 0, lab)
        val px = ByteArray(lab.size)
        bw.get(0, 0, px)
        for (i in lab.indices) if (lut[lab[i]] == 1) px[i] = 255.toByte()
        bw.put(0, 0, px)
    }

    // ------------------------------------------------------------------ building blocks

    fun unsharp(src: Mat, amount: Double, sigma: Double): Mat = withMats {
        val blur = mat()
        Imgproc.GaussianBlur(src, blur, Size(0.0, 0.0), sigma)
        val out = Mat()
        Core.addWeighted(src, 1 + amount, blur, -amount, 0.0, out)
        out
    }

    /**
     * Scales colourfulness on Cr/Cb (Y untouched): greys and white paper stay exactly neutral and
     * hues don't drift, unlike HSV saturation. Equals the editor's live colour-matrix preview.
     */
    fun chroma(bgr: Mat, factor: Double): Mat = withMats {
        val ycc = mat()
        Imgproc.cvtColor(bgr, ycc, Imgproc.COLOR_BGR2YCrCb)
        val ch = ArrayList<Mat>()
        Core.split(ycc, ch)
        ch.forEach { track(it) }
        ch[1].convertTo(ch[1], -1, factor, 128 * (1 - factor))
        ch[2].convertTo(ch[2], -1, factor, 128 * (1 - factor))
        Core.merge(ch, ycc)
        val out = Mat()
        Imgproc.cvtColor(ycc, out, Imgproc.COLOR_YCrCb2BGR)
        out
    }

    fun saturate(bgr: Mat, factor: Double): Mat = withMats {
        val hsv = mat()
        Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV)
        val ch = ArrayList<Mat>()
        Core.split(hsv, ch)
        ch.forEach { track(it) }
        ch[1].convertTo(ch[1], -1, factor, 0.0)
        Core.merge(ch, hsv)
        val out = Mat()
        Imgproc.cvtColor(hsv, out, Imgproc.COLOR_HSV2BGR)
        out
    }

    private fun percentile(values: FloatArray, p: Double): Float {
        val hist = IntArray(256)
        for (v in values) hist[v.toInt().coerceIn(0, 255)]++
        val target = (values.size * p).toInt()
        var acc = 0
        for (i in 0 until 256) {
            acc += hist[i]
            if (acc >= target) return i.toFloat()
        }
        return 255f
    }
}
