package com.rajdeep.unidoc.feature.scanner.editor.review

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rajdeep.unidoc.core.data.LibraryRepository
import com.rajdeep.unidoc.core.model.ScanFilter
import com.rajdeep.unidoc.core.scan.ScanRepository
import com.rajdeep.unidoc.core.scan.ScanSession
import com.rajdeep.unidoc.core.scan.SessionPage
import com.rajdeep.unidoc.core.scan.annotation.PageAnnotation
import com.rajdeep.unidoc.core.scan.annotation.SignatureAnnotation
import com.rajdeep.unidoc.core.scan.annotation.SignatureStore
import com.rajdeep.unidoc.core.scan.annotation.TextAnnotation
import com.rajdeep.unidoc.core.scan.annotation.WatermarkAnnotation
import com.rajdeep.unidoc.core.scan.ocr.OcrResult
import com.rajdeep.unidoc.feature.scanner.editor.Adjustment
import com.rajdeep.unidoc.feature.scanner.editor.AnnotateTool
import com.rajdeep.unidoc.feature.scanner.editor.EditorAction
import com.rajdeep.unidoc.feature.scanner.editor.EditorPage
import com.rajdeep.unidoc.feature.scanner.editor.EditorTool
import com.rajdeep.unidoc.feature.scanner.editor.EditorUiState
import com.rajdeep.unidoc.feature.scanner.editor.components.AnnotateColors
import com.rajdeep.unidoc.feature.scanner.editor.navigation.ReviewRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface OcrSheetState {
    data object Running : OcrSheetState

    data class Ready(val result: OcrResult) : OcrSheetState

    data class Failed(val message: String) : OcrSheetState
}

/** Dialogs/sheets owned by the review screen. */
sealed interface ReviewDialog {
    data class AddText(val x: Float, val y: Float) : ReviewDialog

    data class Signature(val x: Float, val y: Float) : ReviewDialog

    data object Watermark : ReviewDialog
}

data class ReviewUiState(
    val editor: EditorUiState?,
    val ocr: OcrSheetState? = null,
    val dialog: ReviewDialog? = null,
    val missing: Boolean = false
)

sealed interface ReviewEffect {
    data class OpenCrop(val sessionId: String, val pageKey: String) : ReviewEffect

    data class OpenPages(val sessionId: String) : ReviewEffect

    data class Export(val sessionId: String) : ReviewEffect

    data class Message(val text: String) : ReviewEffect

    data object Close : ReviewEffect
}

/** Quarter turns and mirror flips made on image [base] that are still rendering. */
internal data class PendingTurn(val base: String?, val degrees: Int = 0, val flips: Int = 0)

private data class LocalState(
    val currentPage: Int = 0,
    val tool: EditorTool? = EditorTool.FILTERS,
    val adjustment: Adjustment = Adjustment.BRIGHTNESS,
    val annotateTool: AnnotateTool = AnnotateTool.PEN,
    val colorIndex: Int = 0,
    val strokeWidth: Float = 0.35f,
    /** Slider values not yet committed (pageKey → values). */
    val pendingAdjust: Map<String, Map<Adjustment, Float>> = emptyMap(),
    val pendingTilt: Map<String, Float> = emptyMap(),
    val ocr: OcrSheetState? = null,
    val dialog: ReviewDialog? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** Real filter previews (filter → file path) for page [previewsFor]. */
    val previews: Map<com.rajdeep.unidoc.core.model.ScanFilter, String> = emptyMap(),
    val previewsFor: String? = null,
    /** Page geometry the previews were made for ([previewGeometry]); stale ones are never overlaid. */
    val previewsGeometry: Int = 0,
    /** Pending turns/flips per page, shown at once on the image they were made on. */
    val pendingTurn: Map<String, PendingTurn> = emptyMap()
)

@OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class ReviewViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    @param:ApplicationContext private val context: Context,
    private val repository: ScanRepository,
    private val library: LibraryRepository,
    private val signatures: SignatureStore
) : ViewModel() {
    val sessionId: String = savedState.toRoute<ReviewRoute>().sessionId

    private val local = MutableStateFlow(LocalState(currentPage = savedState[KEY_PAGE] ?: 0))
    private val _effects = Channel<ReviewEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()
    private val aspects = ConcurrentHashMap<String, Float>()

    // ---- undo / redo over page edit state ----
    private val undo = ArrayDeque<List<SessionPage>>()
    private val redo = ArrayDeque<List<SessionPage>>()
    private var lastEditState: List<SessionPage>? = null
    private var restoring = false

    /** Edit state behind each page's current image (updated whenever a render lands). */
    private data class Rendered(
        val processed: String?,
        val adjust: Map<Adjustment, Float>,
        val tilt: Float,
        val filter: com.rajdeep.unidoc.core.model.ScanFilter
    )

    private val renderedState = ConcurrentHashMap<String, Rendered>()

    private fun noteRendered(session: ScanSession) {
        session.pages.forEach { p ->
            if (!p.isRendering && renderedState[p.id]?.processed != p.processed) {
                renderedState[p.id] = Rendered(
                    p.processed,
                    mapOf(
                        Adjustment.BRIGHTNESS to p.brightness,
                        Adjustment.CONTRAST to p.contrast,
                        Adjustment.SATURATION to p.saturation,
                        Adjustment.SHARPNESS to p.sharpness
                    ),
                    p.tilt,
                    p.filter
                )
            }
        }
    }

    private var adjustJob: Job? = null
    private var tiltJob: Job? = null

    val uiState: StateFlow<ReviewUiState> = combine(repository.observe(sessionId), local) { session, l ->
        if (session == null) return@combine ReviewUiState(editor = null, missing = true)
        noteRendered(session)
        ReviewUiState(editor = session.toEditor(l), ocr = l.ocr, dialog = l.dialog)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReviewUiState(editor = null))

    init {
        viewModelScope.launch { repository.ensureRendered(sessionId) }
        viewModelScope.launch {
            repository.observe(sessionId).filterNotNull().collect { trackHistory(it) }
        }
        viewModelScope.launch {
            repository.observe(sessionId).filterNotNull().debounce(600).collect { runCatching { library.sync(it) } }
        }
        // Real filter previews for the page on screen while the filter strip is open; rebuilt when
        // its crop / side / rotation changes (not when only the filter changes).
        viewModelScope.launch {
            combine(repository.observe(sessionId).filterNotNull(), local) { s, l ->
                if (l.tool != EditorTool.FILTERS) return@combine null
                val p = s.pages.getOrNull(l.currentPage.coerceIn(0, (s.pages.size - 1).coerceAtLeast(0))) ?: return@combine null
                p.id to p.previewGeometry()
            }.distinctUntilChanged().collectLatest { key ->
                val pageId = key?.first ?: return@collectLatest
                val files = repository.filterPreviews(sessionId, pageId)
                local.update {
                    it.copy(previews = files.mapValues { (_, f) -> f.absolutePath }, previewsFor = pageId, previewsGeometry = key.second)
                }
            }
        }
    }

    /** Straighten angle not yet in the image on screen (0 while a mirror flip is rendering). */
    private fun liveTilt(p: SessionPage, shownTilt: Float?, l: LocalState): Float {
        val pending = l.pendingTilt[p.id]
        if (!p.isRendering && pending == null) return 0f
        if ((l.pendingTurn[p.id]?.flips ?: 0) % 2 != 0) return 0f
        return (pending ?: p.tilt) - (shownTilt ?: p.tilt)
    }

    private fun SessionPage.previewGeometry(): Int = listOf(original, corners, warp, region, rotation, flipHorizontal, tilt).hashCode()

    private fun SessionPage.editState() =
        copy(processed = null, thumbnail = null, kind = null, version = 0, editStamp = 0, renderedStamp = -1, ocr = null)

    private fun trackHistory(session: ScanSession) {
        val state = session.pages.map { it.editState() }
        // A first render fills in auto-detected corners (null → found): that is not a user edit, and
        // recording it left an undo step that visibly did nothing. Carry them into the baseline.
        val last = lastEditState?.map { before ->
            val now = state.firstOrNull { it.id == before.id }
            if (now != null &&
                before.corners == null &&
                now.corners != null &&
                before.copy(corners = now.corners, backCorners = now.backCorners) == now
            ) {
                now
            } else if (now != null &&
                before.backCorners == null &&
                now.backCorners != null &&
                before.copy(backCorners = now.backCorners) == now
            ) {
                now
            } else {
                before
            }
        }
        if (last != null && state != last) {
            if (restoring) {
                restoring = false
            } else {
                undo.addLast(last)
                if (undo.size > MAX_HISTORY) undo.removeFirst()
                redo.clear()
            }
        }
        lastEditState = state
        local.update { it.copy(canUndo = undo.isNotEmpty(), canRedo = redo.isNotEmpty()) }
    }

    private fun applyHistory(from: ArrayDeque<List<SessionPage>>, to: ArrayDeque<List<SessionPage>>) {
        val target = from.removeLastOrNull() ?: return
        lastEditState?.let { to.addLast(it) }
        restoring = true
        viewModelScope.launch { repository.restorePages(sessionId, target) }
    }

    private fun aspectOf(path: String): Float? = aspects[path] ?: run {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth > 0) (o.outWidth.toFloat() / o.outHeight).also { aspects[path] = it } else null
    }

    private fun ScanSession.toEditor(l: LocalState): EditorUiState {
        val pages = pages.map { p ->
            val path = p.processed?.let { repository.file(id, it).absolutePath }
            val committed = mapOf(
                Adjustment.BRIGHTNESS to p.brightness,
                Adjustment.CONTRAST to p.contrast,
                Adjustment.SATURATION to p.saturation,
                Adjustment.SHARPNESS to p.sharpness
            )
            // What the image on screen was rendered with: while re-rendering it is the previous
            // state, so preview from there; afterwards the image already has everything.
            val shown = renderedState[p.id]
            val live = l.pendingAdjust[p.id] ?: if (p.isRendering) committed else null
            val base = shown?.adjust ?: committed
            EditorPage(
                id = p.id.hashCode().toLong(),
                key = p.id,
                filter = p.filter,
                imagePath = path,
                processing = p.isRendering,
                aspect = path?.let(::aspectOf),
                annotations = p.annotations,
                rotationDegrees = l.pendingTurn[p.id]?.degrees ?: 0,
                flipDegrees = (l.pendingTurn[p.id]?.flips ?: 0) * 180,
                rotationBase = l.pendingTurn[p.id]?.base?.let { repository.file(id, it).absolutePath },
                // B&W applies Tune inside the binarization (stroke weight etc.): a colour matrix
                // can't show that, so those pages wait for the (quick) render instead.
                liveColorMatrix = live?.takeIf { p.filter != ScanFilter.BLACK_WHITE }
                    ?.let { com.rajdeep.unidoc.feature.scanner.editor.tunePreviewMatrix(base, it) },
                liveTilt = liveTilt(p, shown?.tilt, l),
                pendingPreview = if (p.isRendering &&
                    shown != null &&
                    shown.filter != p.filter &&
                    l.previewsFor == p.id &&
                    l.previewsGeometry == p.previewGeometry()
                ) {
                    l.previews[p.filter]
                } else {
                    null
                },
                previewColorMatrix = com.rajdeep.unidoc.feature.scanner.editor.tunePreviewMatrix(
                    emptyMap(),
                    l.pendingAdjust[p.id] ?: committed
                )
            )
        }
        val index = l.currentPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        val page = this.pages.getOrNull(index)
        val adjust = page?.let { p ->
            l.pendingAdjust[p.id] ?: mapOf(
                Adjustment.BRIGHTNESS to p.brightness,
                Adjustment.CONTRAST to p.contrast,
                Adjustment.SATURATION to p.saturation,
                Adjustment.SHARPNESS to p.sharpness
            )
        } ?: Adjustment.entries.associateWith { 0f }
        return EditorUiState(
            title = title,
            pages = pages,
            currentPage = index,
            activeTool = l.tool,
            adjustment = l.adjustment,
            adjustments = adjust,
            annotateTool = l.annotateTool,
            annotateColorIndex = l.colorIndex,
            strokeWidth = l.strokeWidth,
            straighten = page?.let { l.pendingTilt[it.id] ?: it.tilt } ?: 0f,
            canUndo = l.canUndo,
            canRedo = l.canRedo,
            filterPreviews = if (page != null && l.previewsFor == page.id) l.previews else emptyMap()
        )
    }

    private val currentPage: SessionPage?
        get() {
            val editor = uiState.value.editor ?: return null
            val key = editor.pages.getOrNull(editor.currentPage)?.key ?: return null
            return repository.observe(sessionId).value?.pages?.firstOrNull { it.id == key }
        }

    val annotationColor: Long get() = AnnotateColors[local.value.colorIndex].toArgb().toLong() and 0xFFFFFFFFL

    fun onAction(action: EditorAction) {
        when (action) {
            EditorAction.Back -> _effects.trySend(ReviewEffect.Close)
            is EditorAction.PageChanged -> {
                savedState[KEY_PAGE] = action.index
                local.update { it.copy(currentPage = action.index) }
            }
            is EditorAction.ToolSelected -> when (action.tool) {
                EditorTool.CROP -> currentPage?.let { _effects.trySend(ReviewEffect.OpenCrop(sessionId, it.id)) }
                EditorTool.TEXT -> recognize()
                EditorTool.PAGES -> _effects.trySend(ReviewEffect.OpenPages(sessionId))
                else -> local.update { it.copy(tool = action.tool) }
            }
            // Re-picking the current filter would only re-render the same pixels.
            is EditorAction.FilterSelected -> if (currentPage?.filter != action.filter) {
                launchEdit { repository.setFilter(sessionId, it.id, action.filter) }
            }
            EditorAction.ApplyFilterToAll -> currentPage?.let { p ->
                viewModelScope.launch { repository.applyFilterToAll(sessionId, p.filter) }
                _effects.trySend(ReviewEffect.Message("Applying to all pages"))
            }
            is EditorAction.AdjustmentSelected -> local.update { it.copy(adjustment = action.adjustment) }
            is EditorAction.AdjustmentChanged -> adjust(action.value)
            EditorAction.RotateLeft -> turn(degrees = -90)
            EditorAction.RotateRight -> turn(degrees = 90)
            EditorAction.FlipHorizontal -> turn(flip = true)
            is EditorAction.StraightenChanged -> tilt(action.degrees)
            EditorAction.AutoStraighten -> autoStraighten()
            EditorAction.ResetAdjustments -> resetAdjustments()
            is EditorAction.Rename -> viewModelScope.launch { library.rename(sessionId, action.title) }
            is EditorAction.AnnotateToolSelected -> {
                local.update { it.copy(annotateTool = action.tool) }
                if (action.tool == AnnotateTool.WATERMARK) local.update { it.copy(dialog = ReviewDialog.Watermark) }
            }
            is EditorAction.AnnotateColorSelected -> local.update { it.copy(colorIndex = action.index) }
            is EditorAction.StrokeWidthChanged -> local.update { it.copy(strokeWidth = action.value) }
            EditorAction.Undo -> applyHistory(undo, redo)
            EditorAction.Redo -> applyHistory(redo, undo)
            EditorAction.Export -> _effects.trySend(ReviewEffect.Export(sessionId))
            EditorAction.NewSignature -> newSignature()
        }
    }

    private fun adjust(value: Float) {
        val page = currentPage ?: return
        val adjustment = local.value.adjustment
        val values = (uiState.value.editor?.adjustments ?: emptyMap()) + (adjustment to value)
        local.update { it.copy(pendingAdjust = it.pendingAdjust + (page.id to values)) }
        adjustJob?.cancel()
        adjustJob = viewModelScope.launch {
            delay(COMMIT_DELAY)
            repository.setAdjustments(
                sessionId,
                page.id,
                values[Adjustment.BRIGHTNESS] ?: 0f,
                values[Adjustment.CONTRAST] ?: 0f,
                values[Adjustment.SATURATION] ?: 0f,
                values[Adjustment.SHARPNESS] ?: 0f
            )
            local.update { it.copy(pendingAdjust = it.pendingAdjust - page.id) }
        }
    }

    private fun resetAdjustments() {
        val page = currentPage ?: return
        adjustJob?.cancel()
        local.update { it.copy(pendingAdjust = it.pendingAdjust - page.id) }
        if (page.hasAdjustments) launchEdit { repository.setAdjustments(sessionId, it.id, 0f, 0f, 0f, 0f) }
    }

    private fun autoStraighten() {
        val page = currentPage ?: return
        tiltJob?.cancel()
        local.update { it.copy(pendingTilt = it.pendingTilt - page.id) }
        viewModelScope.launch {
            val change = runCatching { repository.autoStraighten(sessionId, page.id) }.getOrNull()
            _effects.trySend(
                ReviewEffect.Message(
                    when {
                        change == null -> "No text lines to straighten by"
                        change == 0f -> "Already straight"
                        else -> "Straightened by ${"%.1f".format(kotlin.math.abs(change))}°"
                    }
                )
            )
        }
    }

    /** Turns / mirrors the page on screen at once; the re-render catches up behind it. */
    private fun turn(degrees: Int = 0, flip: Boolean = false) {
        val page = currentPage ?: return
        val base = page.processedBeforeEdits()
        local.update { l ->
            // Still on the image the previous turn was made on → add up; otherwise start fresh.
            val prev = l.pendingTurn[page.id]?.takeIf { it.base == base } ?: PendingTurn(base)
            val next = prev.copy(degrees = prev.degrees + degrees, flips = prev.flips + if (flip) 1 else 0)
            l.copy(pendingTurn = l.pendingTurn + (page.id to next))
        }
        launchEdit { if (flip) repository.toggleFlip(sessionId, it.id) else repository.rotate(sessionId, it.id, degrees) }
    }

    /** The image currently on screen for [this] page (the last finished render). */
    private fun SessionPage.processedBeforeEdits(): String? = renderedState[id]?.processed ?: processed

    private fun tilt(degrees: Float) {
        val page = currentPage ?: return
        local.update { it.copy(pendingTilt = it.pendingTilt + (page.id to degrees)) }
        tiltJob?.cancel()
        tiltJob = viewModelScope.launch {
            delay(COMMIT_DELAY)
            repository.setTilt(sessionId, page.id, degrees)
            local.update { it.copy(pendingTilt = it.pendingTilt - page.id) }
        }
    }

    // ---- markup ----

    fun setAnnotations(pageKey: String, annotations: List<PageAnnotation>) {
        viewModelScope.launch { repository.setAnnotations(sessionId, pageKey, annotations) }
    }

    fun requestText(x: Float, y: Float) = local.update { it.copy(dialog = ReviewDialog.AddText(x, y)) }

    fun addText(text: String) {
        val d = local.value.dialog as? ReviewDialog.AddText ?: return
        val page = currentPage ?: return
        dismissDialog()
        if (text.isBlank()) return
        val annotation =
            TextAnnotation(
                UUID.randomUUID().toString(),
                text.trim(),
                d.x,
                d.y,
                MarkupMetrics.text(local.value.strokeWidth),
                annotationColor
            )
        setAnnotations(page.id, page.annotations + annotation)
    }

    fun requestSignature(x: Float, y: Float) {
        val saved = signatures.current()
        if (saved != null) {
            placeSignature(saved.strokes, saved.aspect, x, y)
        } else {
            local.update { it.copy(dialog = ReviewDialog.Signature(x, y)) }
        }
    }

    fun newSignature() = local.update { it.copy(dialog = ReviewDialog.Signature(0.3f, 0.75f)) }

    fun useSignature(strokes: List<List<Float>>, aspect: Float) {
        val d = local.value.dialog as? ReviewDialog.Signature ?: return
        dismissDialog()
        signatures.save(strokes, aspect)
        placeSignature(strokes, aspect, d.x, d.y)
    }

    private fun placeSignature(strokes: List<List<Float>>, aspect: Float, x: Float, y: Float) {
        val page = currentPage ?: return
        val width = 0.32f
        val sig =
            SignatureAnnotation(
                UUID.randomUUID().toString(),
                strokes,
                (x - width / 2).coerceIn(0f, 1f - width),
                y,
                width,
                aspect,
                annotationColor
            )
        setAnnotations(page.id, page.annotations + sig)
    }

    fun applyWatermark(text: String, opacity: Float) {
        dismissDialog()
        viewModelScope.launch {
            repository.setWatermark(
                sessionId,
                text.trim().takeIf { it.isNotEmpty() }?.let { WatermarkAnnotation("watermark", it, opacity, 0xFF7A7F99) }
            )
        }
    }

    fun dismissDialog() = local.update { it.copy(dialog = null) }

    // ---- OCR ----

    fun dismissOcr() = local.update { it.copy(ocr = null) }

    private fun recognize() {
        val page = currentPage ?: return
        local.update { it.copy(ocr = OcrSheetState.Running) }
        viewModelScope.launch {
            val state = runCatching { repository.recognizeText(sessionId, page.id) }
                .fold({ OcrSheetState.Ready(it) }, { OcrSheetState.Failed(it.message ?: "Text recognition failed") })
            local.update { it.copy(ocr = state) }
        }
    }

    private fun launchEdit(block: suspend (SessionPage) -> Unit) {
        val page = currentPage ?: return
        viewModelScope.launch {
            runCatching { block(page) }.onFailure { _effects.trySend(ReviewEffect.Message(it.message ?: "Edit failed")) }
        }
    }

    private companion object {
        const val KEY_PAGE = "page"
        const val MAX_HISTORY = 40
        const val COMMIT_DELAY = 380L
    }
}
