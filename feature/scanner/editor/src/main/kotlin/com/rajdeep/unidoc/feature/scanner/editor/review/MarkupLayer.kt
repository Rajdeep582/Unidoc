package com.rajdeep.unidoc.feature.scanner.editor.review

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.rajdeep.unidoc.core.scan.annotation.AnnotationRenderer
import com.rajdeep.unidoc.core.scan.annotation.InkAnnotation
import com.rajdeep.unidoc.core.scan.annotation.InkTool
import com.rajdeep.unidoc.core.scan.annotation.PageAnnotation
import com.rajdeep.unidoc.core.scan.annotation.SignatureAnnotation
import com.rajdeep.unidoc.core.scan.annotation.TextAnnotation
import com.rajdeep.unidoc.feature.scanner.editor.AnnotateTool
import java.util.UUID
import kotlin.math.hypot

/** Stroke widths/sizes as a fraction of page width for slider value 0..1. */
object MarkupMetrics {
    fun pen(v: Float) = 0.002f + v * 0.01f

    fun highlight(v: Float) = 0.015f + v * 0.03f

    fun text(v: Float) = 0.022f + v * 0.04f
}

/**
 * Interactive markup overlay sized exactly to the page image. Draws with the same renderer used for
 * export. [interactive] = false shows annotations only (read view / other tools).
 */
@Composable
fun MarkupLayer(
    annotations: List<PageAnnotation>,
    tool: AnnotateTool?,
    color: Long,
    strokeValue: Float,
    onChange: (List<PageAnnotation>) -> Unit,
    onTextRequest: (x: Float, y: Float) -> Unit,
    onSignatureRequest: (x: Float, y: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val current by rememberUpdatedState(annotations)
    val inProgress = remember { mutableStateListOf<Float>() }
    var dragTarget by remember { mutableStateOf<String?>(null) }

    fun hit(list: List<PageAnnotation>, p: Offset, w: Float, h: Float): PageAnnotation? = list.lastOrNull { a ->
        when (a) {
            is InkAnnotation -> {
                val tol = a.width * w + 18f
                a.points.chunked(2).any { (x, y) -> hypot(x * w - p.x, y * h - p.y) < tol }
            }
            is TextAnnotation -> {
                val lines = a.text.lines()
                val bw = (lines.maxOf { it.length } * a.size * 0.56f) * w
                val bh = lines.size * a.size * 1.3f * w
                p.x in a.x * w..a.x * w + bw && p.y in a.y * h..a.y * h + bh
            }
            is SignatureAnnotation -> {
                val bw = a.width * w
                p.x in a.x * w..a.x * w + bw && p.y in a.y * h..a.y * h + bw / a.aspect
            }
            else -> false
        }
    }

    val change by rememberUpdatedState(onChange)
    // A text / signature being moved: shown at its new place locally and saved once on release
    // (saving every move event would make it trail the finger).
    var dragOffset by remember { mutableStateOf(Offset.Zero) }

    fun ink(points: List<Float>) = InkAnnotation(
        id = UUID.randomUUID().toString(),
        tool = if (tool == AnnotateTool.PEN) InkTool.PEN else InkTool.HIGHLIGHT,
        color = color,
        width = if (tool == AnnotateTool.PEN) MarkupMetrics.pen(strokeValue) else MarkupMetrics.highlight(strokeValue),
        points = points
    )

    fun moved(a: PageAnnotation, d: Offset): PageAnnotation = when (a) {
        is TextAnnotation -> a.copy(x = (a.x + d.x).coerceIn(0f, 0.98f), y = (a.y + d.y).coerceIn(0f, 0.98f))
        is SignatureAnnotation -> a.copy(x = (a.x + d.x).coerceIn(-0.2f, 1f), y = (a.y + d.y).coerceIn(-0.2f, 1f))
        else -> a
    }

    val gestures = if (tool == null) {
        Modifier
    } else {
        Modifier
            .pointerInput(tool, color, strokeValue) {
                detectTapGestures { p ->
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    when (tool) {
                        // A tap with the pen leaves a dot (full stops, ticks, bullet marks).
                        AnnotateTool.PEN, AnnotateTool.HIGHLIGHT -> change(current + ink(listOf(p.x / w, p.y / h)))
                        AnnotateTool.ERASER -> hit(current, p, w, h)?.let { target -> change(current.filterNot { it.id == target.id }) }
                        AnnotateTool.TEXT -> if (hit(current, p, w, h) !is TextAnnotation) onTextRequest(p.x / w, p.y / h)
                        AnnotateTool.SIGNATURE -> if (hit(current, p, w, h) !is SignatureAnnotation) onSignatureRequest(p.x / w, p.y / h)
                        else -> Unit
                    }
                }
            }
            .pointerInput(tool, color, strokeValue) {
                var erased = current
                detectDragGestures(
                    onDragStart = { p ->
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        dragOffset = Offset.Zero
                        when (tool) {
                            AnnotateTool.PEN, AnnotateTool.HIGHLIGHT -> {
                                inProgress.clear()
                                inProgress.addAll(listOf(p.x / w, p.y / h))
                            }
                            AnnotateTool.TEXT, AnnotateTool.SIGNATURE -> dragTarget = hit(current, p, w, h)
                                ?.takeIf { it is TextAnnotation || it is SignatureAnnotation }?.id
                            AnnotateTool.ERASER -> {
                                erased = current
                                hit(erased, p, w, h)?.let { target ->
                                    erased = erased.filterNot { it.id == target.id }
                                    change(erased)
                                }
                            }
                            else -> Unit
                        }
                    },
                    onDragEnd = {
                        if ((tool == AnnotateTool.PEN || tool == AnnotateTool.HIGHLIGHT) && inProgress.size >= 2) {
                            change(current + ink(inProgress.toList()))
                        }
                        dragTarget?.let { id ->
                            val d = dragOffset
                            if (d != Offset.Zero) change(current.map { if (it.id == id) moved(it, d) else it })
                        }
                        inProgress.clear()
                        dragTarget = null
                        dragOffset = Offset.Zero
                    },
                    // A second finger (zoom) or the system took over: drop the half-made stroke.
                    onDragCancel = {
                        inProgress.clear()
                        dragTarget = null
                        dragOffset = Offset.Zero
                    }
                ) { event, amount ->
                    event.consume()
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    when (tool) {
                        AnnotateTool.PEN, AnnotateTool.HIGHLIGHT -> {
                            // Include the batched in-between samples: fast strokes stay round, not polygonal.
                            fun add(x: Float, y: Float) {
                                val n = inProgress.size
                                // Skip sub-pixel steps (keeps saved strokes small without losing shape).
                                if (n >= 2 && hypot((x - inProgress[n - 2]) * w, (y - inProgress[n - 1]) * h) < 1.5f) return
                                inProgress.addAll(listOf(x, y))
                            }
                            event.historical.forEach { add(it.position.x / w, it.position.y / h) }
                            add(event.position.x / w, event.position.y / h)
                        }
                        // Sweep-erase: everything the finger passes over goes, saved as it happens.
                        AnnotateTool.ERASER -> hit(erased, event.position, w, h)?.let { target ->
                            erased = erased.filterNot { it.id == target.id }
                            change(erased)
                        }
                        AnnotateTool.TEXT, AnnotateTool.SIGNATURE -> if (dragTarget != null) {
                            dragOffset += Offset(amount.x / w, amount.y / h)
                        }
                        else -> Unit
                    }
                }
            }
    }

    Canvas(modifier.then(gestures)) {
        val shown = dragTarget?.let { id -> annotations.map { if (it.id == id) moved(it, dragOffset) else it } } ?: annotations
        val live = if (inProgress.size >= 2 && (tool == AnnotateTool.PEN || tool == AnnotateTool.HIGHLIGHT)) {
            listOf(ink(inProgress.toList()).copy(id = "live"))
        } else {
            emptyList()
        }
        drawIntoCanvas { AnnotationRenderer.draw(it.nativeCanvas, size.width, size.height, shown + live) }
    }
}
