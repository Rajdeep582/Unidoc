package com.rajdeep.unidoc.feature.scanner.capture

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rajdeep.unidoc.core.datastore.SettingsRepository
import com.rajdeep.unidoc.core.imaging.PageSignature
import com.rajdeep.unidoc.core.imaging.Quad
import com.rajdeep.unidoc.core.imaging.QuadSmoother
import com.rajdeep.unidoc.core.imaging.StabilityTracker
import com.rajdeep.unidoc.core.model.FlashMode
import com.rajdeep.unidoc.core.model.ScanMode
import com.rajdeep.unidoc.core.scan.ScanRepository
import com.rajdeep.unidoc.feature.scanner.capture.camera.FrameResult
import com.rajdeep.unidoc.feature.scanner.capture.navigation.CaptureRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface CaptureEffect {
    /** Ask the camera layer to shoot into [file]. */
    data class TakePicture(val file: File) : CaptureEffect

    data class ApplyFlash(val mode: FlashMode) : CaptureEffect

    /** Point focus + exposure at a spot (normalized upright coords); report back with [CaptureViewModel.onFocusDone]. */
    data class FocusOn(val x: Float, val y: Float, val rotationDegrees: Int) : CaptureEffect

    data class SetZoom(val ratio: Float) : CaptureEffect

    data class OpenReview(val sessionId: String) : CaptureEffect

    data object Close : CaptureEffect
}

@HiltViewModel
class CaptureViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    @param:ApplicationContext private val context: Context,
    private val repository: ScanRepository,
    private val settings: SettingsRepository
) : ViewModel() {

    private val route = savedState.toRoute<CaptureRoute>()
    private val tracker = StabilityTracker()

    // Written from the camera's analysis thread and the main thread.
    @Volatile private var lastCaptureAt = 0L

    /** Session id survives process death; created lazily on the first capture. */
    private var sessionId: String? = savedState.get<String>(KEY_SESSION) ?: route.sessionId
        set(value) {
            field = value
            savedState[KEY_SESSION] = value
        }

    /** Pages taken on this screen (when adding to an existing document, only those count as "unsaved"). */
    private val startPages = route.sessionId?.let { repository.observe(it).value?.pages?.size } ?: 0

    private val _uiState = MutableStateFlow(
        CaptureUiState(
            // Adding pages to a document continues in its mode (a book stays a book).
            mode = route.mode?.let(ScanMode::valueOf)
                ?: sessionId?.let { repository.observe(it).value?.mode }
                ?: ScanMode.DOCUMENT,
            pageCount = sessionId?.let { repository.observe(it).value?.pages?.size } ?: 0
        )
    )
    val uiState: StateFlow<CaptureUiState> = _uiState.asStateFlow()

    private val _effects = Channel<CaptureEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private var watchJob: Job? = null

    init {
        viewModelScope.launch {
            val s = settings.settings.first()
            _uiState.update {
                it.copy(
                    autoCapture = s.autoCapture,
                    flash = s.captureFlash,
                    // Re-shooting one page has nothing to batch.
                    batch = s.batchCapture && route.replacePageId == null
                )
            }
            _effects.trySend(CaptureEffect.ApplyFlash(s.captureFlash))
        }
        sessionId?.let(::watchSession)
    }

    /** Keeps the page counter and the last page's thumbnail current while pages render. */
    private fun watchSession(id: String) {
        watchJob?.cancel()
        watchJob = viewModelScope.launch {
            repository.observe(id).filterNotNull()
                .map { s -> s.pages.size to s.pages.lastOrNull()?.thumbnail?.let { repository.file(id, it).absolutePath } }
                .distinctUntilChanged()
                .collectLatest { (count, thumb) -> _uiState.update { it.copy(pageCount = count, lastThumbnail = thumb) } }
        }
    }

    fun onCameraReady(hasFlash: Boolean, maxZoom: Float) {
        _uiState.update { it.copy(hasFlashUnit = hasFlash, maxZoom = maxZoom) }
        _effects.trySend(CaptureEffect.ApplyFlash(_uiState.value.flash))
    }

    fun onAction(action: CaptureAction) {
        when (action) {
            is CaptureAction.ModeChanged -> changeMode(action.mode)
            CaptureAction.CycleFlash -> {
                val order = listOf(FlashMode.OFF, FlashMode.AUTO, FlashMode.ON, FlashMode.TORCH)
                setFlash(order[(order.indexOf(_uiState.value.flash) + 1) % order.size])
            }
            CaptureAction.TorchOn -> setFlash(FlashMode.TORCH)
            CaptureAction.ToggleGrid -> _uiState.update { it.copy(gridVisible = !it.gridVisible) }
            CaptureAction.ToggleAutoCapture -> {
                tracker.reset()
                val next = !_uiState.value.autoCapture
                _uiState.update { it.copy(autoCapture = next, stability = 0f) }
                viewModelScope.launch { settings.setAutoCapture(next) }
            }
            CaptureAction.ToggleBatch -> {
                val next = !_uiState.value.batch
                _uiState.update { it.copy(batch = next) }
                viewModelScope.launch { settings.setBatchCapture(next) }
            }
            CaptureAction.Shutter -> shoot()
            CaptureAction.Done -> sessionId?.let { _effects.trySend(CaptureEffect.OpenReview(it)) }
            CaptureAction.OpenGallery -> Unit // handled by the route (system picker)
            CaptureAction.Close -> {
                val unsaved = _uiState.value.pageCount - startPages
                when {
                    // Nothing taken, or pages added to a document that already holds them: just leave.
                    unsaved <= 0 || route.sessionId != null -> {
                        if (_uiState.value.pageCount == 0) sessionId?.let(repository::discard)
                        _effects.trySend(CaptureEffect.Close)
                    }
                    else -> _uiState.update { it.copy(confirmLeave = true) }
                }
            }
            CaptureAction.DiscardAndClose -> {
                _uiState.update { it.copy(confirmLeave = false) }
                sessionId?.let(repository::discard)
                _effects.trySend(CaptureEffect.Close)
            }
            CaptureAction.DismissLeave -> _uiState.update { it.copy(confirmLeave = false) }
            CaptureAction.DismissQr -> _uiState.update { it.copy(qr = null) }
            is CaptureAction.TapFocus -> {
                focusedOnPage = true // the user chose the spot; don't move focus back to the page centre
                _uiState.update { it.copy(focusPoint = Offset(action.x, action.y), focusTick = it.focusTick + 1) }
                requestFocus(action.x, action.y)
            }
            is CaptureAction.ZoomBy -> setZoom(_uiState.value.zoom * action.factor)
            CaptureAction.ResetZoom -> setZoom(if (_uiState.value.zoom > 1.05f) 1f else minOf(2f, _uiState.value.maxZoom))
        }
    }

    private fun setFlash(mode: FlashMode) {
        _uiState.update { it.copy(flash = mode) }
        _effects.trySend(CaptureEffect.ApplyFlash(mode))
        viewModelScope.launch { settings.setCaptureFlash(mode) }
    }

    private fun setZoom(ratio: Float) {
        val z = ratio.coerceIn(1f, _uiState.value.maxZoom.coerceAtLeast(1f))
        if (z == _uiState.value.zoom) return
        tracker.reset()
        smoother.reset()
        _uiState.update { it.copy(zoom = z, stability = 0f) }
        _effects.trySend(CaptureEffect.SetZoom(z))
    }

    /**
     * Document, receipt, whiteboard and book pages can be mixed in one scan (the mode only picks the
     * new page's filter / spread split). ID cards pair a front with a back, so an ID scan keeps its
     * mode and other scans can't switch into it. QR never adds pages, so it is always available.
     */
    private fun changeMode(mode: ScanMode) {
        val s = _uiState.value
        if (mode == s.mode) return
        val sessionMode = sessionId?.let { repository.observe(it).value?.mode }
        val locked = s.pageCount > 0 &&
            mode != ScanMode.QR &&
            (sessionMode == ScanMode.ID_CARD || mode == ScanMode.ID_CARD)
        if (locked) {
            _uiState.update {
                it.copy(notice = if (sessionMode == ScanMode.ID_CARD) "Finish this ID card first" else "ID cards are scanned on their own")
            }
            return
        }
        tracker.reset()
        smoother.reset()
        shownQuad = null
        armed = true
        _uiState.update { it.copy(mode = mode, quad = null, stability = 0f, qr = null, hint = CaptureHint.SEARCHING) }
    }

    fun consumeNotice() = _uiState.update { it.copy(notice = null) }

    private var shownQuad: List<Offset>? = null
    private var missedFrames = 0
    private val smoother = QuadSmoother()

    /** Focus/metering has been pointed at the page currently in view. */
    private var focusedOnPage = false

    /** A focus/metering request is running: auto-capture waits for it (or its timeout). */
    @Volatile private var focusPendingSince = 0L

    private var lastRotation = 0

    /**
     * Steadies the live outline with a 1€ filter per corner (strong smoothing while still, little
     * lag while moving); a big jump (new page) snaps, and a few missed detections keep the last
     * outline instead of blinking it off and on.
     */
    private fun smoothQuad(found: Quad?, timeNanos: Long): List<Offset>? {
        val prev = shownQuad
        if (found == null) {
            missedFrames++
            if (missedFrames > 4) {
                shownQuad = null
                smoother.reset()
            }
            return shownQuad
        }
        missedFrames = 0
        val raw = found.points.map { p -> Offset(p.x.toFloat(), p.y.toFloat()) }
        if (prev == null || prev.zip(raw).maxOf { (a, b) -> (a - b).getDistance() } > 0.12f) smoother.reset()
        shownQuad = smoother.smooth(found, timeNanos).points.map { p -> Offset(p.x.toFloat(), p.y.toFloat()) }
        return shownQuad
    }

    /**
     * After a shot, auto-capture stays off until a new page is in view: the page was taken away
     * (lost for a moment), or what is inside the outline changed (page turned, sheet swapped, card
     * flipped). Without this, batch mode re-shot the same page every two seconds.
     */
    @Volatile private var armed = true

    @Volatile private var shotSignature: FloatArray? = null
    private var lostFrames = 0

    private fun updateArming(frame: FrameResult) {
        if (armed) return
        if (frame.quad == null) {
            if (++lostFrames >= 3) armed = true
            return
        }
        lostFrames = 0
        val before = shotSignature
        val now = frame.signature
        if (before == null || now == null) return
        if (PageSignature.similarity(before, now) < NEW_PAGE_SIMILARITY) armed = true
    }

    fun onFrame(frame: FrameResult) {
        val s = _uiState.value
        if (s.mode == ScanMode.QR || s.capturing) return
        lastRotation = frame.rotationDegrees
        frame.signature?.let { lastFrameSignature = it }
        updateArming(frame)
        val stability = tracker.update(frame.quad, frame.sharpness, frame.brightness)
        val now = System.currentTimeMillis()
        val inCooldown = now - lastCaptureAt < COOLDOWN_MS
        val focusPending = focusPendingSince > 0 && now - focusPendingSince < FOCUS_TIMEOUT_MS
        val cutOff =
            frame.quad?.points?.any { p -> p.x < EDGE_MARGIN || p.y < EDGE_MARGIN || p.x > 1 - EDGE_MARGIN || p.y > 1 - EDGE_MARGIN } ==
                true
        val awaitingBack = s.mode == ScanMode.ID_CARD && s.pageCount > 0 && needsBack
        val hint = when {
            awaitingBack && !armed -> CaptureHint.FLIP_CARD
            frame.brightness < DARK_LEVEL && s.flash != FlashMode.TORCH -> CaptureHint.TOO_DARK
            !armed && s.pageCount > 0 -> CaptureHint.NEXT_PAGE
            frame.quad == null -> CaptureHint.SEARCHING
            frame.areaFraction < MIN_AREA -> CaptureHint.MOVE_CLOSER
            cutOff -> CaptureHint.FIT_PAGE
            tracker.isReady && !focusPending -> if (s.autoCapture && armed) CaptureHint.CAPTURING else CaptureHint.READY
            else -> CaptureHint.HOLD_STEADY
        }
        _uiState.update {
            it.copy(
                quad = smoothQuad(frame.quad, frame.timeNanos),
                stability = if (it.autoCapture && armed) stability else 0f,
                hint = hint
            )
        }
        // Once the page holds still, point focus and exposure at it (centre of the quad) — once per
        // page, so the camera isn't kept hunting. Losing the page re-arms it.
        val seen = frame.quad
        if (seen == null) {
            if (missedFrames > 4) focusedOnPage = false
        } else if (!focusedOnPage && stability >= 0.2f && frame.areaFraction >= MIN_AREA) {
            focusedOnPage = true
            val cx = seen.points.sumOf { it.x } / 4
            val cy = seen.points.sumOf { it.y } / 4
            requestFocus(cx.toFloat(), cy.toFloat())
        }
        if (s.autoCapture && armed && tracker.isReady && !focusPending && !inCooldown && !cutOff && frame.areaFraction >= MIN_AREA) {
            shoot(frame.signature)
        }
    }

    private fun requestFocus(x: Float, y: Float) {
        focusPendingSince = System.currentTimeMillis()
        _effects.trySend(CaptureEffect.FocusOn(x, y, lastRotation))
    }

    /** Focus/metering finished (either way): auto-capture may go ahead. */
    fun onFocusDone(@Suppress("UNUSED_PARAMETER") success: Boolean) {
        focusPendingSince = 0L
    }

    fun onBarcode(payload: QrPayload) {
        if (_uiState.value.qr == null && payload.raw.isNotEmpty()) _uiState.update { it.copy(qr = payload) }
    }

    /** ID card: true while the last page still needs its back side. */
    private var needsBack = false

    private var lastFrameSignature: FloatArray? = null

    private fun shoot(signature: FloatArray? = null) {
        if (_uiState.value.capturing) return
        lastCaptureAt = System.currentTimeMillis()
        tracker.reset()
        focusedOnPage = false
        armed = false
        lostFrames = 0
        shotSignature = signature ?: lastFrameSignature
        _uiState.update { it.copy(capturing = true, stability = 0f) }
        val file = File(context.cacheDir, "capture_${System.nanoTime()}.jpg")
        _effects.trySend(CaptureEffect.TakePicture(file))
    }

    fun onPictureTaken(file: File) {
        val replace = route.replacePageId
        if (replace != null && sessionId != null) {
            viewModelScope.launch {
                _uiState.update { it.copy(capturing = false) }
                runCatching { repository.replaceOriginal(sessionId!!, replace, file) }
                    .onFailure { e -> _uiState.update { it.copy(error = e.message ?: "Couldn't save the photo") } }
                _effects.trySend(CaptureEffect.OpenReview(sessionId!!))
            }
            return
        }
        viewModelScope.launch {
            val mode = _uiState.value.mode
            val id = sessionId ?: repository.createSession(mode).id.also {
                sessionId = it
                watchSession(it)
            }
            _uiState.update { it.copy(capturing = false) }
            runCatching { repository.addCapture(id, file, mode) }
                .onFailure { e -> _uiState.update { it.copy(error = e.message ?: "Couldn't save the photo") } }
            val session = repository.observe(id).value
            val pages = session?.pages.orEmpty()
            needsBack = session?.mode == ScanMode.ID_CARD && pages.lastOrNull()?.backOriginal == null
            _uiState.update { it.copy(pageCount = pages.size) }
            val singleDone = !_uiState.value.batch && !(session?.mode == ScanMode.ID_CARD && needsBack)
            if (singleDone) _effects.trySend(CaptureEffect.OpenReview(id))
        }
    }

    fun onPictureFailed(message: String?) {
        armed = true
        _uiState.update { it.copy(capturing = false, error = message ?: "Capture failed") }
    }

    fun consumeError() = _uiState.update { it.copy(error = null) }

    private companion object {
        const val KEY_SESSION = "session_id"
        const val COOLDOWN_MS = 1_200L
        const val FOCUS_TIMEOUT_MS = 1_500L

        /** Document must cover this much of the frame (receipts and ID cards are small). */
        const val MIN_AREA = 0.14

        /** A corner this close to the frame edge (normalized) means the page is probably cut off. */
        const val EDGE_MARGIN = 0.012

        /** Mean frame brightness below which the scene is too dark to scan well. */
        const val DARK_LEVEL = 45.0

        /** Below this page-signature similarity the page in view counts as a different page. */
        const val NEW_PAGE_SIMILARITY = 0.8
    }
}
