package com.rajdeep.unidoc.feature.scanner.capture.camera

import android.content.Context
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.LifecycleOwner
import com.rajdeep.unidoc.core.model.FlashMode
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Owns the CameraX use cases. Preview, analysis and capture all use 4:3 so the overlay maps 1:1
 * onto the viewfinder without crop math.
 */
class CameraController(private val context: Context) {
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val _surfaceRequest = MutableStateFlow<SurfaceRequest?>(null)
    val surfaceRequest: StateFlow<SurfaceRequest?> = _surfaceRequest.asStateFlow()

    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null

    private val ratio43 = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY

    private val preview = Preview.Builder()
        .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio43).build())
        .build()
        .also { it.setSurfaceProvider { request -> _surfaceRequest.value = request } }

    // Colour frames (CameraX converts with libyuv, ~2 ms): a white page on an equally bright but
    // coloured desk has no brightness edge, only a colour one, and was invisible to a luma-only
    // live detector — so auto-capture never fired there.
    private val analysis = ImageAnalysis.Builder()
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(ratio43)
                .setResolutionStrategy(ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build()
        )
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
        .build()

    private val capture = ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(ratio43)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .build()
        )
        .build()

    suspend fun bind(owner: LifecycleOwner, analyzer: ImageAnalysis.Analyzer) {
        val p = ProcessCameraProvider.awaitInstance(context)
        provider = p
        analysis.setAnalyzer(analysisExecutor, analyzer)
        p.unbindAll()
        camera = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, capture)
    }

    val hasFlash: Boolean get() = camera?.cameraInfo?.hasFlashUnit() == true

    /** Zoom range of the bound camera (1..1 until bound). Capped at 4×: beyond that a page loses too much detail. */
    val zoomRange: ClosedFloatingPointRange<Float>
        get() {
            val z = camera?.cameraInfo?.zoomState?.value ?: return 1f..1f
            return z.minZoomRatio.coerceAtLeast(1f)..minOf(z.maxZoomRatio, 4f).coerceAtLeast(1f)
        }

    fun setZoom(ratio: Float) {
        val control = camera?.cameraControl ?: return
        val range = zoomRange
        runCatching { control.setZoomRatio(ratio.coerceIn(range.start, range.endInclusive)) }
    }

    /**
     * Focuses and meters on the page: [x], [y] are normalized to the upright analysis frame and
     * [rotationDegrees] is that frame's rotation from the sensor buffer. Continuous AF/AE weight the
     * whole scene, so a page on a dark desk can come out soft or with blown-out paper; pointing both
     * at the page fixes that. Auto-cancels so the camera goes back to continuous mode.
     */
    fun focusOn(x: Float, y: Float, rotationDegrees: Int, onDone: (Boolean) -> Unit = {}) {
        val control = camera?.cameraControl ?: return onDone(false)
        // Undo the upright rotation: sensor-buffer coordinates are what the factory expects.
        val (sx, sy) = when (((rotationDegrees % 360) + 360) % 360) {
            90 -> y to 1f - x
            180 -> 1f - x to 1f - y
            270 -> 1f - y to x
            else -> x to y
        }
        val point = androidx.camera.core.SurfaceOrientedMeteringPointFactory(1f, 1f, analysis)
            .createPoint(sx.coerceIn(0f, 1f), sy.coerceIn(0f, 1f), 0.3f)
        val action = androidx.camera.core.FocusMeteringAction.Builder(
            point,
            androidx.camera.core.FocusMeteringAction.FLAG_AF or androidx.camera.core.FocusMeteringAction.FLAG_AE
        ).setAutoCancelDuration(4, java.util.concurrent.TimeUnit.SECONDS).build()
        runCatching {
            val future = control.startFocusAndMetering(action)
            future.addListener(
                { onDone(runCatching { future.get().isFocusSuccessful }.getOrDefault(false)) },
                ContextCompat.getMainExecutor(context)
            )
        }.onFailure { onDone(false) }
    }

    fun setFlash(mode: FlashMode) {
        val control = camera?.cameraControl ?: return
        when (mode) {
            FlashMode.TORCH -> {
                capture.flashMode = ImageCapture.FLASH_MODE_OFF
                control.enableTorch(true)
            }
            else -> {
                control.enableTorch(false)
                capture.flashMode = when (mode) {
                    FlashMode.ON -> ImageCapture.FLASH_MODE_ON
                    FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
                    else -> ImageCapture.FLASH_MODE_OFF
                }
            }
        }
    }

    suspend fun takePicture(dest: File): File = suspendCancellableCoroutine { cont ->
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(dest).build(),
            analysisExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    tagFocalLength(dest)
                    cont.resume(dest)
                }

                override fun onError(exception: ImageCaptureException) = cont.resumeWithException(exception)
            }
        )
    }

    /** 35 mm-equivalent focal length of the bound lens, from the sensor size; null if unknown. */
    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun focal35mm(): Int? = runCatching {
        val info = androidx.camera.camera2.interop.Camera2CameraInfo.from(camera!!.cameraInfo)
        val focal = info.getCameraCharacteristic(
            android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
        )?.firstOrNull()
        val sensor = info.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        if (focal == null || sensor == null || focal <= 0f) {
            null
        } else {
            (focal * 43.27 / kotlin.math.hypot(sensor.width.toDouble(), sensor.height.toDouble())).roundToInt().takeIf { it in 10..300 }
        }
    }.getOrNull()

    /**
     * Writes the 35 mm focal length into the photo's EXIF when the camera didn't: the perspective
     * correction uses it to recover the page's true proportions from a tilted shot.
     */
    private fun tagFocalLength(file: File) {
        runCatching {
            val exif = ExifInterface(file)
            if (exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0) > 0) return
            val f35 = focal35mm() ?: return
            exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, f35.toString())
            exif.saveAttributes()
        }
    }

    fun release() {
        analysis.clearAnalyzer()
        provider?.unbindAll()
        analysisExecutor.shutdown()
    }
}
