package com.rajdeep.unidoc.core.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Zoom/pan state for a piece of content (a page, a photo) inside a larger viewport.
 *
 * The content is laid out "fitted" and transformed with a graphics layer, so it stays sharp at any
 * zoom when its source is high-resolution. Panning is clamped so the zoomed content never leaves a
 * gap at the viewport edges, but it may slide under floating toolbars — they hover over it.
 */
@Stable
class ZoomState(private val scope: CoroutineScope, val maxScale: Float = 5f) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    /** Content bounds (unzoomed) in viewport coordinates, and the viewport size. */
    internal var content: Rect = Rect.Zero
        set(value) {
            if (value == field) return
            field = value
            // Layout changed (a toolbar opened, the screen rotated): keep the zoomed view valid.
            if (isZoomed) offset = clamp(offset, scale)
        }
    internal var viewport by mutableStateOf(IntSize.Zero)
    internal var viewportOrigin = Offset.Zero

    val isZoomed: Boolean get() = scale > 1.01f

    private var anim: kotlinx.coroutines.Job? = null

    /** Viewport point → unzoomed content-local point. */
    fun toContent(p: Offset): Offset {
        val c = content.center
        val q = c + (p - c - offset) / scale
        return q - content.topLeft
    }

    /** Unzoomed content-local point → viewport point. */
    fun toViewport(q: Offset): Offset {
        val c = content.center
        return c + (q + content.topLeft - c) * scale + offset
    }

    internal fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        anim?.cancel()
        val s = scale
        val ns = (s * zoom).coerceIn(1f, maxScale)
        val c = content.center
        var o = centroid - c - (centroid - c - offset) * (ns / s)
        o += pan
        scale = ns
        offset = clamp(o, ns)
    }

    internal fun pan(delta: Offset) {
        anim?.cancel()
        offset = clamp(offset + delta, scale)
    }

    private fun clamp(o: Offset, s: Float): Offset {
        if (content == Rect.Zero || viewport == IntSize.Zero) return o
        val c = content.center
        fun axis(v: Float, size: Float, center: Float, view: Float): Float {
            val half = size * s / 2
            if (half * 2 <= view) return 0f
            // Scaled content edges must stay outside the viewport edges.
            val max = half - center // left edge at 0
            val min = view - center - half // right edge at view
            return v.coerceIn(min, max)
        }
        return Offset(
            axis(o.x, content.width, c.x, viewport.width.toFloat()),
            axis(o.y, content.height, c.y, viewport.height.toFloat())
        )
    }

    /** Double-tap behaviour: zoom into [at] (viewport coords), or back to fit when zoomed. */
    fun toggle(at: Offset, target: Float = 2.5f) {
        if (isZoomed) {
            animateTo(1f, Offset.Zero)
        } else {
            val c = content.center
            val ns = target.coerceAtMost(maxScale)
            animateTo(ns, clamp((at - c) * (1 - ns), ns))
        }
    }

    fun reset(animated: Boolean = true) {
        if (animated) {
            animateTo(1f, Offset.Zero)
        } else {
            anim?.cancel()
            scale = 1f
            offset = Offset.Zero
        }
    }

    private fun animateTo(targetScale: Float, targetOffset: Offset) {
        anim?.cancel()
        val fromS = scale
        val fromO = offset
        anim = scope.launch {
            val t = Animatable(0f)
            t.animateTo(1f, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)) {
                scale = fromS + (targetScale - fromS) * value
                offset = fromO + (targetOffset - fromO) * value
            }
        }
    }
}

@Composable
fun rememberZoomState(maxScale: Float = 5f): ZoomState {
    val scope = rememberCoroutineScope()
    return remember(scope) { ZoomState(scope, maxScale) }
}

/**
 * Gestures for the viewport that holds zoomable content:
 *  - two fingers: pinch zoom + pan (always; taken before children so a pen stroke never starts);
 *  - one finger while zoomed: pan, when [panWithOneFinger] (off while drawing on the page);
 *  - double tap: zoom in at the tap / back to fit, when [doubleTapZoom].
 * At 1× one-finger drags pass through untouched, so a parent pager can still swipe pages.
 */
fun Modifier.zoomViewport(state: ZoomState, panWithOneFinger: Boolean = true, doubleTapZoom: Boolean = true): Modifier = this
    .onPlaced {
        state.viewport = it.size
        state.viewportOrigin = it.positionInRoot()
    }
    .pointerInput(state, panWithOneFinger, doubleTapZoom) {
        var lastTapAt = 0L
        var lastTapPos = Offset.Zero
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var multi = false
            var travel = 0f
            var panning = false
            val downAt = down.uptimeMillis
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.count { it.pressed }
                if (pressed == 0) break
                if (pressed >= 2) {
                    multi = true
                    state.transform(event.calculateCentroid(useCurrent = true), event.calculatePan(), event.calculateZoom())
                    event.changes.forEach { it.consume() }
                } else if (!multi) {
                    val pan = event.calculatePan()
                    travel += pan.getDistance()
                    if (panWithOneFinger && state.isZoomed && (panning || travel > slop)) {
                        panning = true
                        state.pan(pan)
                        event.changes.forEach { it.consume() }
                    }
                } else {
                    // Lifted one finger of a pinch: keep the gesture, don't let the rest draw.
                    event.changes.forEach { it.consume() }
                }
            }
            val now = System.currentTimeMillis()
            val isTap = !multi && travel <= slop && down.uptimeMillis - downAt < 300
            if (doubleTapZoom && isTap) {
                if (now - lastTapAt < 320 && (down.position - lastTapPos).getDistance() < slop * 4) {
                    state.toggle(down.position)
                    lastTapAt = 0L
                } else {
                    lastTapAt = now
                    lastTapPos = down.position
                }
            }
        }
    }

/** Applies [state]'s zoom to the content and reports its fitted bounds. */
fun Modifier.zoomContent(state: ZoomState): Modifier = this
    .onPlaced {
        val size = it.size
        state.content = if (size.width < 1) Rect.Zero else Rect(it.positionInRoot() - state.viewportOrigin, size.toSize())
    }
    .graphicsLayer {
        scaleX = state.scale
        scaleY = state.scale
        translationX = state.offset.x
        translationY = state.offset.y
    }
