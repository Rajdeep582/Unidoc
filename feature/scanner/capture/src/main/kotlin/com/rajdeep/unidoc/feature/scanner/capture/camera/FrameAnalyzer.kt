package com.rajdeep.unidoc.feature.scanner.capture.camera

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.rajdeep.unidoc.core.imaging.DocumentDetector
import com.rajdeep.unidoc.core.imaging.PageSignature
import com.rajdeep.unidoc.core.imaging.PerspectiveWarper
import com.rajdeep.unidoc.core.imaging.Quad
import com.rajdeep.unidoc.core.scan.OpenCv
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

/** One analyzed preview frame, in upright (display-rotated) orientation. */
data class FrameResult(
    /** Normalized to the upright frame; null when no document found. */
    val quad: Quad?,
    val areaFraction: Double,
    /** Sharpness of the page itself (middle of the quad), or of the frame when there is no page. */
    val sharpness: Double,
    val brightness: Double,
    /** Tiny normalized picture of the page (tells "same page" from "next page"); null without a page. */
    val signature: FloatArray? = null,
    /** Rotation from the analysis buffer to upright (needed to map points back for focusing). */
    val rotationDegrees: Int = 0,
    val timeNanos: Long = System.nanoTime()
)

/**
 * Runs document detection on each colour preview frame, or barcode scanning in QR mode. Frames are
 * dropped while busy (KEEP_ONLY_LATEST).
 */
class FrameAnalyzer(
    private val qrMode: () -> Boolean,
    private val onFrame: (FrameResult) -> Unit,
    private val onBarcode: (Barcode) -> Unit
) : ImageAnalysis.Analyzer {
    // Live preview: detect at 400 px, then refine each side on the ~960 px frame. Refinement costs a
    // few ms and cuts the outline error from ~1% of the diagonal to ~0.05%: the overlay hugs the
    // page and stays still, so auto-capture locks sooner.
    private val detector = DocumentDetector(workingSize = 400, refine = true, refineSize = 960)
    private val barcodeScanner by lazy { BarcodeScanning.getClient() }

    override fun analyze(image: ImageProxy) {
        if (qrMode()) {
            val bitmap = runCatching { qrFrame(image) }.getOrNull()
            if (bitmap == null) {
                image.close()
                return
            }
            barcodeScanner.process(InputImage.fromBitmap(bitmap, image.imageInfo.rotationDegrees))
                .addOnSuccessListener { codes -> codes.firstOrNull { it.rawValue != null }?.let(onBarcode) }
                // The next frame only arrives after this close, so the reused bitmap is free again.
                .addOnCompleteListener { image.close() }
            return
        }
        try {
            OpenCv.ensureLoaded()
            val rgba = rgbaToMat(image)
            val bgr = Mat()
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            rgba.release()
            val upright = PerspectiveWarper.rotate(bgr, image.imageInfo.rotationDegrees)
            bgr.release()
            val gray = Mat()
            Imgproc.cvtColor(upright, gray, Imgproc.COLOR_BGR2GRAY)
            val brightness = Core.mean(gray).`val`[0]
            val result = detector.detect(upright)
            val w = upright.cols()
            val h = upright.rows()
            upright.release()
            val quad = result?.quad?.normalized(w, h)
            val sharpness = DocumentDetector.sharpness(gray, quad)
            val signature = quad?.let { runCatching { PageSignature.of(gray, it) }.getOrNull() }
            gray.release()
            onFrame(
                FrameResult(
                    quad = quad,
                    areaFraction = quad?.area() ?: 0.0,
                    sharpness = sharpness,
                    brightness = brightness,
                    signature = signature,
                    rotationDegrees = image.imageInfo.rotationDegrees
                )
            )
        } finally {
            image.close()
        }
    }

    /** One bitmap reused for every QR frame (a new 5 MB bitmap per frame churned the GC). */
    private var qrBitmap: android.graphics.Bitmap? = null

    private fun qrFrame(image: ImageProxy): android.graphics.Bitmap {
        val plane = image.planes[0]
        if (plane.rowStride != image.width * 4) return image.toBitmap()
        val bmp = qrBitmap?.takeIf { it.width == image.width && it.height == image.height }
            ?: android.graphics.Bitmap.createBitmap(image.width, image.height, android.graphics.Bitmap.Config.ARGB_8888).also {
                qrBitmap =
                    it
            }
        bmp.copyPixelsFromBuffer(plane.buffer.duplicate().apply { rewind() })
        return bmp
    }

    private fun rgbaToMat(image: ImageProxy): Mat {
        val plane = image.planes[0]
        val buffer = plane.buffer.duplicate().apply { rewind() }
        val rowStride = plane.rowStride
        val w = image.width
        val h = image.height
        val rowBytes = w * 4
        val data = ByteArray(rowBytes * h)
        if (rowStride == rowBytes) {
            buffer.get(data, 0, minOf(data.size, buffer.remaining()))
        } else {
            for (y in 0 until h) {
                buffer.position(y * rowStride)
                buffer.get(data, y * rowBytes, minOf(rowBytes, buffer.remaining()))
            }
        }
        val mat = Mat(h, w, CvType.CV_8UC4)
        mat.put(0, 0, data)
        return mat
    }
}
