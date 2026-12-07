package com.rajdeep.unidoc.feature.scanner.editor

import com.rajdeep.unidoc.core.model.ScanFilter
import com.rajdeep.unidoc.core.scan.annotation.PageAnnotation

enum class EditorTool { CROP, FILTERS, ADJUST, ROTATE, ANNOTATE, PAGES, TEXT }

enum class Adjustment { BRIGHTNESS, CONTRAST, SATURATION, SHARPNESS }

enum class AnnotateTool { PEN, HIGHLIGHT, TEXT, SIGNATURE, ERASER, WATERMARK }

data class EditorPage(
    val id: Long,
    val filter: ScanFilter = ScanFilter.AUTO,
    val rotationDegrees: Int = 0,
    /** Session page key (real scans). */
    val key: String = id.toString(),
    /** Absolute path of the rendered page; null while processing for the first time. */
    val imagePath: String? = null,
    /** True while a new render is in progress. */
    val processing: Boolean = false,
    /** Width / height of the rendered page; null until known. */
    val aspect: Float? = null,
    val annotations: List<PageAnnotation> = emptyList(),
    /**
     * Instant feedback while an edit renders (so nothing waits on the full-resolution pipeline):
     * a colour matrix for Tune changes not yet in the image (4×5 row-major, or null), and an extra
     * straighten angle not yet in the image.
     */
    val liveColorMatrix: FloatArray? = null,
    val liveTilt: Float = 0f,
    /** Low-res preview of the filter being rendered, shown until the full page arrives. */
    val pendingPreview: String? = null,
    /** Committed Tune values for [pendingPreview] (previews are rendered without them). */
    val previewColorMatrix: FloatArray? = null,
    /** The image [rotationDegrees] applies to; once a different image is on screen the turn is in it. */
    val rotationBase: String? = null,
    /** Pending mirror flips × 180 (shown as a card flip), same rules as [rotationDegrees]. */
    val flipDegrees: Int = 0
) {
    override fun equals(other: Any?): Boolean = other is EditorPage &&
        id == other.id &&
        filter == other.filter &&
        rotationDegrees == other.rotationDegrees &&
        key == other.key &&
        imagePath == other.imagePath &&
        processing == other.processing &&
        aspect == other.aspect &&
        annotations == other.annotations &&
        liveTilt == other.liveTilt &&
        pendingPreview == other.pendingPreview &&
        rotationBase == other.rotationBase &&
        flipDegrees == other.flipDegrees &&
        (previewColorMatrix?.contentEquals(other.previewColorMatrix) ?: (other.previewColorMatrix == null)) &&
        (liveColorMatrix?.contentEquals(other.liveColorMatrix) ?: (other.liveColorMatrix == null))

    override fun hashCode(): Int = listOf(
        id, filter, rotationDegrees, key, imagePath, processing, aspect, annotations,
        liveTilt, pendingPreview, rotationBase, flipDegrees
    )
        .hashCode() * 31 + (liveColorMatrix?.contentHashCode() ?: 0)
}

/**
 * Colour matrix taking a page rendered with Tune values [from] to how it looks with [to]
 * (same formulas as the renderer: contrast ×(1+0.6c) about mid-grey, brightness +60b, saturation
 * ×(1+s)). Null when nothing visible changes. Sharpness can't be previewed this way.
 */
fun tunePreviewMatrix(from: Map<Adjustment, Float>, to: Map<Adjustment, Float>): FloatArray? {
    fun v(m: Map<Adjustment, Float>, a: Adjustment) = m[a] ?: 0f
    val a0 = 1f + v(from, Adjustment.CONTRAST) * 0.6f
    val a1 = 1f + v(to, Adjustment.CONTRAST) * 0.6f
    val b0 = v(from, Adjustment.BRIGHTNESS) * 60f + (1 - a0) * 128f
    val b1 = v(to, Adjustment.BRIGHTNESS) * 60f + (1 - a1) * 128f
    val k = a1 / a0
    val off = b1 - k * b0
    val sat = (1f + v(to, Adjustment.SATURATION)).coerceAtLeast(0f) / (1f + v(from, Adjustment.SATURATION)).coerceAtLeast(0.01f)
    if (kotlin.math.abs(k - 1f) < 1e-3f && kotlin.math.abs(off) < 0.5f && kotlin.math.abs(sat - 1f) < 1e-3f) return null
    // Saturation about luminance, then scale/offset.
    // Rec.601 weights: the renderer scales chroma in OpenCV's YCrCb, which is exactly this.
    val lr = 0.299f
    val lg = 0.587f
    val lb = 0.114f
    val s = sat
    val sm = floatArrayOf(
        lr * (1 - s) + s, lg * (1 - s), lb * (1 - s),
        lr * (1 - s), lg * (1 - s) + s, lb * (1 - s),
        lr * (1 - s), lg * (1 - s), lb * (1 - s) + s
    )
    return floatArrayOf(
        sm[0] * k, sm[1] * k, sm[2] * k, 0f, off,
        sm[3] * k, sm[4] * k, sm[5] * k, 0f, off,
        sm[6] * k, sm[7] * k, sm[8] * k, 0f, off,
        0f, 0f, 0f, 1f, 0f
    )
}

data class EditorUiState(
    val title: String,
    val pages: List<EditorPage>,
    val currentPage: Int = 0,
    val activeTool: EditorTool? = null,
    val adjustment: Adjustment = Adjustment.BRIGHTNESS,
    /** -1..1 per adjustment, 0 = neutral. */
    val adjustments: Map<Adjustment, Float> = Adjustment.entries.associateWith { 0f },
    val annotateTool: AnnotateTool = AnnotateTool.PEN,
    val annotateColorIndex: Int = 0,
    val strokeWidth: Float = 0.35f,
    val straighten: Float = 0f,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** Real previews of each filter for the current page (filter → image path); empty until ready. */
    val filterPreviews: Map<ScanFilter, String> = emptyMap()
) {
    val page: EditorPage? get() = pages.getOrNull(currentPage)
}

sealed interface EditorAction {
    data object Back : EditorAction

    data object Undo : EditorAction

    data object Redo : EditorAction

    data object Export : EditorAction

    data class PageChanged(val index: Int) : EditorAction

    data class ToolSelected(val tool: EditorTool?) : EditorAction

    data class FilterSelected(val filter: ScanFilter) : EditorAction

    data object ApplyFilterToAll : EditorAction

    data class AdjustmentSelected(val adjustment: Adjustment) : EditorAction

    data class AdjustmentChanged(val value: Float) : EditorAction

    data object RotateLeft : EditorAction

    data object RotateRight : EditorAction

    data object FlipHorizontal : EditorAction

    data class StraightenChanged(val degrees: Float) : EditorAction

    /** Level the page by its text lines. */
    data object AutoStraighten : EditorAction

    /** Back to neutral Tune values on this page. */
    data object ResetAdjustments : EditorAction

    data class Rename(val title: String) : EditorAction

    data class AnnotateToolSelected(val tool: AnnotateTool) : EditorAction

    data class AnnotateColorSelected(val index: Int) : EditorAction

    data class StrokeWidthChanged(val value: Float) : EditorAction

    data object NewSignature : EditorAction
}

object SampleEditor {
    val state = EditorUiState(
        title = "Offer letter — Northwind",
        pages = listOf(EditorPage(11), EditorPage(12, rotationDegrees = 0), EditorPage(13)),
        currentPage = 0,
        activeTool = EditorTool.FILTERS,
        canUndo = true
    )
}
