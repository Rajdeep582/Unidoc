package com.rajdeep.unidoc.feature.scanner.editor.review

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rajdeep.unidoc.core.imaging.Pt
import com.rajdeep.unidoc.core.imaging.Quad
import com.rajdeep.unidoc.core.scan.MatIO
import com.rajdeep.unidoc.core.scan.ScanRepository
import com.rajdeep.unidoc.core.scan.SessionPage
import com.rajdeep.unidoc.feature.scanner.editor.navigation.CropRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CropUiState(
    /** The upright original, decoded exactly like the processing pipeline sees it. */
    val image: ImageBitmap? = null,
    val aspect: Float = 1f / 1.414f,
    val corners: List<Offset> = FULL,
    val detecting: Boolean = false,
    val saving: Boolean = false,
    val done: Boolean = false,
    /** Set once the user moves a handle: late auto-detection must never overwrite their outline. */
    val edited: Boolean = false,
    /** ID card with a back side: which side is being edited. */
    val hasBack: Boolean = false,
    val back: Boolean = false
) {
    companion object {
        val FULL = listOf(Offset(0f, 0f), Offset(1f, 0f), Offset(1f, 1f), Offset(0f, 1f))
    }
}

@HiltViewModel
class CropViewModel @Inject constructor(savedState: SavedStateHandle, private val repository: ScanRepository) : ViewModel() {
    private val route = savedState.toRoute<CropRoute>()
    private val _uiState = MutableStateFlow(CropUiState())
    val uiState: StateFlow<CropUiState> = _uiState.asStateFlow()

    /** Outline per side (front = false, back = true) once known or edited; committed together on Apply. */
    private val outlines = HashMap<Boolean, List<Offset>>()
    private val editedSides = HashSet<Boolean>()
    private var loadJob: Job? = null

    private val page: SessionPage? get() = repository.observe(route.sessionId).value?.pages?.firstOrNull { it.id == route.pageKey }

    init {
        _uiState.update { it.copy(hasBack = page?.backOriginal != null) }
        load(back = false)
    }

    private fun load(back: Boolean) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val page = page ?: return@launch
            val name = if (back) page.backOriginal ?: return@launch else page.original
            val file = repository.file(route.sessionId, name)
            val (w, h) = withContext(Dispatchers.IO) { MatIO.orientedSize(file) }
            _uiState.update {
                it.copy(
                    aspect = w.toFloat() / h,
                    image = null,
                    back = back,
                    edited = back in editedSides,
                    corners = outlines[back] ?: it.corners
                )
            }
            // Corners first (fast), then the photo for the editor and its magnifier.
            launch {
                if (outlines[back] == null) {
                    val stored = if (back) page.backCorners else page.corners
                    val quad = when {
                        stored?.size == 8 -> Quad(
                            Pt(stored[0], stored[1]),
                            Pt(stored[2], stored[3]),
                            Pt(stored[4], stored[5]),
                            Pt(stored[6], stored[7])
                        )
                        stored?.isEmpty() == true -> null
                        else -> repository.detectCorners(route.sessionId, route.pageKey, back)
                    }
                    val found = quad?.toOffsets() ?: CropUiState.FULL
                    if (back !in editedSides) {
                        outlines[back] = found
                        _uiState.update { if (it.back == back && !it.edited) it.copy(corners = found) else it }
                    }
                }
            }
            val bitmap = withContext(Dispatchers.IO) { runCatching { MatIO.readBitmap(file, 2400).asImageBitmap() }.getOrNull() }
            _uiState.update { if (it.back == back) it.copy(image = bitmap) else it }
        }
    }

    fun switchSide(back: Boolean) {
        if (back == _uiState.value.back || (back && !_uiState.value.hasBack)) return
        load(back)
    }

    fun onCornersChange(corners: List<Offset>) {
        val side = _uiState.value.back
        outlines[side] = corners
        editedSides += side
        _uiState.update { it.copy(corners = corners, edited = true) }
    }

    fun autoDetect() {
        if (_uiState.value.detecting) return
        val side = _uiState.value.back
        _uiState.update { it.copy(detecting = true) }
        viewModelScope.launch {
            val q = repository.detectCorners(route.sessionId, route.pageKey, side)
            val corners = q?.toOffsets()
            if (corners != null) {
                outlines[side] = corners
                editedSides += side
            }
            _uiState.update {
                if (it.back ==
                    side
                ) {
                    it.copy(corners = corners ?: it.corners, detecting = false, edited = true)
                } else {
                    it.copy(detecting = false)
                }
            }
        }
    }

    fun noCrop() = onCornersChange(CropUiState.FULL)

    fun apply() {
        if (_uiState.value.saving) return
        _uiState.update { it.copy(saving = true) }
        viewModelScope.launch {
            // Only sides the user touched are written: an untouched side keeps its stored outline.
            for (side in editedSides.sortedBy { it }) {
                val c = outlines[side] ?: continue
                val pts = c.map { Pt(it.x.toDouble(), it.y.toDouble()) }
                // The editor only allows convex clockwise outlines, so keep the user's corner labels:
                // re-ordering could pick a different "top" side and rotate the page by 90°.
                val asGiven = Quad(pts[0], pts[1], pts[2], pts[3])
                val quad = if (asGiven.isConvex()) asGiven else Quad.ordered(pts)
                // Returns once the new crop is on screen (quick preview); the rest renders behind.
                runCatching { repository.setCorners(route.sessionId, route.pageKey, quad, back = side) }
            }
            _uiState.update { it.copy(saving = false, done = true) }
        }
    }

    private fun Quad.toOffsets() = points.map { Offset(it.x.toFloat(), it.y.toFloat()) }
}
