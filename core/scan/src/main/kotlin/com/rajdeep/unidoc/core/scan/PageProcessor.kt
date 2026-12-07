package com.rajdeep.unidoc.core.scan

import com.rajdeep.unidoc.core.imaging.BookSplitter
import com.rajdeep.unidoc.core.imaging.DocumentDetector
import com.rajdeep.unidoc.core.imaging.IdCardComposer
import com.rajdeep.unidoc.core.imaging.ImageEncoder
import com.rajdeep.unidoc.core.imaging.ImageFilters
import com.rajdeep.unidoc.core.imaging.PageClassifier
import com.rajdeep.unidoc.core.imaging.PerspectiveWarper
import com.rajdeep.unidoc.core.imaging.Quad
import com.rajdeep.unidoc.core.model.ScanFilter
import com.rajdeep.unidoc.core.model.ScanMode
import javax.inject.Inject
import org.opencv.core.Mat

/**
 * Renders one session page: original → (detect) → perspective warp → book half / ID composite
 * → rotation → filter → working image + thumbnail on disk. Pure function of the page's edit
 * state, so any edit is just "change state, re-render" (non-destructive).
 */
@javax.inject.Singleton
class PageProcessor @Inject constructor(private val store: ScanSessionStore) {
    private val detector = DocumentDetector()

    private companion object {
        /** Rectified pages kept in memory (≈26 MB each at A4/300 dpi). */
        const val RECTIFIED_CACHE_SIZE = 2

        /** Long side of the quick preview render. */
        const val QUICK_SIDE = 1600
    }

    /** Detects corners for an original if the page doesn't have them yet. Returns normalized quad or null. */
    fun detectCorners(sessionId: String, fileName: String): Quad? {
        val mat = MatIO.readBgr(store.file(sessionId, fileName), maxSide = 2400)
        return try {
            detector.detect(mat)?.quad?.normalized(mat.cols(), mat.rows())
        } finally {
            mat.release()
        }
    }

    /**
     * The rectified page (warped, ID card composed or book half split) before rotation, filter and
     * adjustments — the expensive part of a render (decode a 12 MP photo, find the edges, warp).
     * Kept for the last few pages so a filter, tune, rotate or straighten edit starts from here
     * instead of re-doing it: the edit lands in a fraction of the time.
     */
    private class Rectified(val mat: Mat, val corners: List<Double>, val backCorners: List<Double>?)

    private val rectifiedCache = object : LinkedHashMap<List<Any?>, Rectified>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<Any?>, Rectified>): Boolean {
            val evict = size > RECTIFIED_CACHE_SIZE
            if (evict) eldest.value.mat.release()
            return evict
        }
    }

    private fun rectifiedKey(sessionId: String, mode: ScanMode, page: SessionPage, corners: List<Double>?, backCorners: List<Double>?) =
        listOf(sessionId, mode, page.original, corners, page.warp, page.backOriginal, backCorners, page.region)

    /** A copy of the cached rectified page for [page]'s current geometry, or null. */
    private fun cachedRectified(session: ScanSession, page: SessionPage): Rectified? = synchronized(rectifiedCache) {
        if (page.corners == null) return null // not detected yet: nothing can be cached under it
        rectifiedCache[rectifiedKey(session.id, session.mode, page, page.corners, page.backCorners)]
            ?.let { Rectified(it.mat.clone(), it.corners, it.backCorners) }
    }

    private fun cacheRectified(session: ScanSession, page: SessionPage, mat: Mat) = synchronized(rectifiedCache) {
        val key = rectifiedKey(session.id, session.mode, page, page.corners, page.backCorners)
        rectifiedCache.remove(key)?.mat?.release()
        rectifiedCache[key] = Rectified(mat.clone(), page.corners.orEmpty(), page.backCorners)
    }

    /** Drops cached pages of [sessionId] (session deleted). */
    fun evict(sessionId: String) = synchronized(rectifiedCache) {
        val gone = rectifiedCache.keys.filter { it.first() == sessionId }
        gone.forEach { rectifiedCache.remove(it)?.mat?.release() }
    }

    /** True when rendering [page] must start from the photo (no rectified copy cached): the slow path. */
    fun needsRectify(session: ScanSession, page: SessionPage): Boolean = synchronized(rectifiedCache) {
        page.corners == null || rectifiedCache[rectifiedKey(session.id, session.mode, page, page.corners, page.backCorners)] == null
    }

    /**
     * Renders [page]. [quick] makes a ~1600 px preview in a fraction of the time (small decode and
     * warp): shown while the full-resolution render runs, so a new capture or crop appears almost at
     * once. A quick render keeps [SessionPage.renderedStamp], i.e. the page still counts as rendering.
     */
    fun render(session: ScanSession, page: SessionPage, quick: Boolean = false): SessionPage {
        OpenCv.ensureLoaded()
        val mats = ArrayList<Mat>()

        // Not named t(): org.opencv.core.Mat.t() is a member (transpose) and members win over
        // extensions — that silently transposed every page and mis-applied the crop corners.
        fun <M : Mat> M.tracked(): M = also { mats += it }
        try {
            var page = page
            val composed: Mat
            val cached = if (quick) null else cachedRectified(session, page)
            if (cached != null) {
                composed = cached.mat.tracked()
                page = page.copy(corners = cached.corners, backCorners = cached.backCorners)
            } else {
                val readSide = if (quick) QUICK_SIDE else MatIO.MAX_ORIGINAL_SIDE
                val front = MatIO.readBgr(store.file(session.id, page.original), maxSide = readSide).tracked()
                val focal35 = focal35mm(store.file(session.id, page.original))
                val (frontWarped, frontCorners) = rectify(front, page.corners, page.warp, session.mode, focal35).let {
                    it.first.tracked() to
                        it.second
                }
                front.release()
                page = page.copy(corners = frontCorners)

                var built: Mat = frontWarped
                if (session.mode == ScanMode.ID_CARD) {
                    val back = page.backOriginal?.let { name ->
                        val b = MatIO.readBgr(store.file(session.id, name), maxSide = readSide).tracked()
                        val (bw, bc) = rectify(b, page.backCorners, true, session.mode, focal35mm(store.file(session.id, name)))
                        page = page.copy(backCorners = bc)
                        bw.tracked()
                    }
                    built = IdCardComposer.compose(frontWarped, back, dpi = if (quick) 150 else 300).tracked()
                } else if (page.region != PageRegion.FULL) {
                    val halves = BookSplitter.split(frontWarped).onEach { it.tracked() }
                    built = if (halves.size == 2) halves[if (page.region == PageRegion.LEFT) 0 else 1] else halves[0]
                }
                composed = built
                if (!quick) cacheRectified(session, page, composed)
            }

            var rotated = PerspectiveWarper.rotate(composed, page.rotation).tracked()
            if (page.flipHorizontal) rotated = PerspectiveWarper.flip(rotated).tracked()
            if (page.tilt != 0f) rotated = PerspectiveWarper.straighten(rotated, page.tilt.toDouble()).tracked()
            var filtered = if (page.filter == ScanFilter.BLACK_WHITE) {
                // B&W: the sliders steer the binarization itself (stroke weight, faint-mark
                // sensitivity, edge crispness) instead of greying a finished 1-bit page.
                ImageFilters.blackWhite(rotated, page.brightness, page.contrast, page.sharpness).tracked()
            } else {
                ImageFilters.apply(rotated, page.filter).tracked()
            }
            if (page.hasAdjustments && page.filter != ScanFilter.BLACK_WHITE) {
                filtered = ImageFilters.adjust(filtered, page.brightness, page.contrast, page.saturation, page.sharpness).tracked()
            }
            val kind = PageClassifier.classify(filtered, page.filter)

            val version = page.version + 1
            val (bytes, ext) = if (quick) {
                // Preview only: a fast JPEG even for 1-channel pages.
                ImageEncoder.thumbnail(filtered, QUICK_SIDE) to "jpg"
            } else {
                ImageEncoder.encodeWorking(filtered)
            }
            // Unique per render: a name is never reused for different pixels, so no image cache
            // (Coil, aspect cache) can show an older crop under a current name.
            val tag = java.util.UUID.randomUUID().toString().take(6)
            val processedName = "p_${page.id}_v${version}_${if (quick) "q" else ""}$tag.$ext"
            store.file(session.id, processedName).writeBytes(bytes)
            val thumbName = "t_${page.id}_v${version}_$tag.jpg"
            store.file(session.id, thumbName).writeBytes(ImageEncoder.thumbnail(filtered))
            return page.copy(
                processed = processedName,
                thumbnail = thumbName,
                kind = kind,
                version = if (quick) page.version else version,
                renderedStamp = if (quick) page.renderedStamp else page.editStamp
            )
        } finally {
            mats.forEach { it.release() }
        }
    }

    /**
     * Small previews of every filter for [page] with its current crop, side and rotation, so the
     * filter picker shows the real page instead of a generic icon. Cached on disk per crop state;
     * older previews of the page are removed.
     */
    fun filterPreviews(session: ScanSession, page: SessionPage, longSide: Int = 480): Map<ScanFilter, java.io.File> {
        val key = listOf(page.original, page.corners, page.warp, page.region, page.rotation, page.flipHorizontal, page.tilt)
            .hashCode().toUInt().toString(16)
        val files = ScanFilter.entries.associateWith { store.file(session.id, "fp_${page.id}_${key}_${it.ordinal}.jpg") }
        if (files.values.all { it.exists() }) return files
        OpenCv.ensureLoaded()
        val mats = ArrayList<Mat>()
        fun <M : Mat> M.tracked(): M = also { mats += it }
        try {
            var img: Mat = cachedRectified(session, page)?.mat?.tracked()?.let { full ->
                val f = 1400.0 / maxOf(full.cols(), full.rows())
                if (f >= 1.0) {
                    full
                } else {
                    Mat().tracked().also {
                        org.opencv.imgproc.Imgproc.resize(
                            full,
                            it,
                            org.opencv.core.Size(full.cols() * f, full.rows() * f),
                            0.0,
                            0.0,
                            org.opencv.imgproc.Imgproc.INTER_AREA
                        )
                    }
                }
            } ?: run {
                val src = MatIO.readBgr(store.file(session.id, page.original), maxSide = 1400).tracked()
                var r: Mat = rectify(src, page.corners, page.warp, session.mode).first.tracked()
                if (session.mode != ScanMode.ID_CARD && page.region != PageRegion.FULL) {
                    val halves = BookSplitter.split(r).onEach { it.tracked() }
                    r = if (halves.size == 2) halves[if (page.region == PageRegion.LEFT) 0 else 1] else halves[0]
                }
                r
            }
            img = PerspectiveWarper.rotate(img, page.rotation).tracked()
            if (page.flipHorizontal) img = PerspectiveWarper.flip(img).tracked()
            if (page.tilt != 0f) img = PerspectiveWarper.straighten(img, page.tilt.toDouble()).tracked()
            // Filters judge shading at page scale: run them on a mid-size copy, then shrink.
            val base = Mat().tracked()
            val f = 720.0 / maxOf(img.cols(), img.rows())
            org.opencv.imgproc.Imgproc.resize(
                img,
                base,
                org.opencv.core.Size(img.cols() * minOf(1.0, f), img.rows() * minOf(1.0, f)),
                0.0,
                0.0,
                org.opencv.imgproc.Imgproc.INTER_AREA
            )
            files.forEach { (filter, file) ->
                val out = ImageFilters.apply(base, filter).tracked()
                file.writeBytes(ImageEncoder.thumbnail(out, longSide))
            }
            store.file(session.id, "x").parentFile
                ?.listFiles { f2 -> f2.name.startsWith("fp_${page.id}_") && !f2.name.startsWith("fp_${page.id}_${key}_") }
                ?.forEach { it.delete() }
            return files
        } finally {
            mats.forEach { it.release() }
        }
    }

    /** 35 mm-equivalent focal length from the photo's EXIF (helps undo perspective exactly). */
    private fun focal35mm(file: java.io.File): Double? = runCatching {
        androidx.exifinterface.media.ExifInterface(
            file
        ).getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
            .takeIf { it in 10..300 }?.toDouble()
    }.getOrNull()

    /** Returns the warped image and the (normalized) corners actually used. */
    private fun rectify(src: Mat, stored: List<Double>?, warp: Boolean, mode: ScanMode, focal35: Double? = null): Pair<Mat, List<Double>> {
        if (!warp || stored?.isEmpty() == true) return src.clone() to emptyList()
        val quad = stored?.toQuad()
            ?: detector.detect(src)?.quad?.normalized(src.cols(), src.rows())
            ?: return src.clone() to emptyList()
        val aspect = if (mode == ScanMode.ID_CARD) IdCardComposer.CARD_ASPECT else null
        val focalPx = focal35?.let { PerspectiveWarper.focalPxFrom35mm(it, src.cols(), src.rows()) }
        val warped = PerspectiveWarper.warp(src, quad.denormalized(src.cols(), src.rows()), aspect, focalPx = focalPx)
        return warped to quad.toList()
    }
}
