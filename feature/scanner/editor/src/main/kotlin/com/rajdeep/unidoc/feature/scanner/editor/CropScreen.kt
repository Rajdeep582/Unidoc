package com.rajdeep.unidoc.feature.scanner.editor

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import com.rajdeep.unidoc.core.ui.components.DocumentThumbnail
import com.rajdeep.unidoc.core.ui.components.GradientButton
import com.rajdeep.unidoc.core.ui.components.UnidocChip
import com.rajdeep.unidoc.core.ui.components.UnidocTopBar
import com.rajdeep.unidoc.core.ui.motion.rememberHaptics
import com.rajdeep.unidoc.core.ui.theme.Dimens
import com.rajdeep.unidoc.core.ui.theme.UnidocTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private const val LOUPE_ZOOM = 2.6f

private const val MAX_ZOOM = 6f

/**
 * Manual crop with 8 handles: 4 corners + the middle of each side (slides that side).
 *
 * The photo fills the screen. Pinch or double-tap to zoom (up to 6×) and drag with one finger to
 * look around — for pixel-exact edges on small print or ID cards. Handles stay the same size on
 * screen at any zoom. Touches respond on contact (no drag slop), the handle keeps its offset from
 * the finger (no jump), outlines that would cross or collapse are refused, and a magnifier shows
 * the exact pixels under the handle. While dragging, edits stay local and are committed on
 * release, so the outline never flickers between the finger and a lagging state round-trip.
 *
 * [corners] are normalized (0..1) TL, TR, BR, BL over the upright photo. [image] is that photo
 * (any resolution with the same aspect); [placeholder] is shown while it loads.
 */
@Composable
fun CropScreen(
    corners: List<Offset>,
    onCornersChange: (List<Offset>) -> Unit,
    onAutoDetect: () -> Unit,
    onNoCrop: () -> Unit,
    onDone: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    imageAspectRatio: Float = 1f / 1.414f,
    image: ImageBitmap? = null,
    applying: Boolean = false,
    placeholder: @Composable () -> Unit = { DocumentThumbnail(seed = 11, modifier = Modifier.fillMaxSize()) },
    /** ID card with a back side: show a Front / Back switch. */
    hasBack: Boolean = false,
    back: Boolean = false,
    onSwitchSide: (Boolean) -> Unit = {}
) {
    val colors = UnidocTheme.colors
    val haptics = rememberHaptics()
    var local by remember { mutableStateOf(corners) }
    var dragging by remember { mutableIntStateOf(CropGeometry.NONE) }
    LaunchedEffect(corners) { if (dragging == CropGeometry.NONE) local = corners }
    val currentLocal by rememberUpdatedState(local)
    val commit by rememberUpdatedState(onCornersChange)
    val accent = colors.gradientStart
    val accentEnd = colors.gradientEnd

    // Zoom of the whole photo area: screen = area * scale + pan (origin top-left).
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var areaSize by remember { mutableStateOf(IntSize.Zero) }
    val zoomAnim = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    // Another side is another photo: start it at fit.
    LaunchedEffect(back) {
        scale = 1f
        pan = Offset.Zero
    }

    UnidocTheme(darkTheme = true) {
        Box(modifier.fillMaxSize().background(Color(0xFF04070D))) {
            val density = LocalDensity.current
            val inset = with(density) { 14.dp.toPx() }
            val radius = with(density) { 44.dp.toPx() }
            val excl = with(density) { 30.dp.toPx() }
            var topPx by remember { mutableIntStateOf(0) }
            var bottomPx by remember { mutableIntStateOf(0) }
            // Photo fitted between the floating bars (unzoomed, area coordinates).
            val photo = run {
                val aw = areaSize.width.toFloat()
                val ah = areaSize.height.toFloat()
                val freeTop = topPx + inset
                val freeH = (ah - topPx - bottomPx - inset * 2).coerceAtLeast(1f)
                val freeW = (aw - inset * 2).coerceAtLeast(1f)
                val w = minOf(freeW, freeH * imageAspectRatio)
                val h = w / imageAspectRatio
                Rect(Offset((aw - w) / 2, freeTop + (freeH - h) / 2), Size(w, h))
            }
            val currentPhoto by rememberUpdatedState(photo)
            val currentScale by rememberUpdatedState(scale)
            val currentPan by rememberUpdatedState(pan)

            fun clampPan(p: Offset, s: Float): Offset = Offset(
                p.x.coerceIn(areaSize.width * (1 - s), 0f),
                p.y.coerceIn(areaSize.height * (1 - s), 0f)
            )
            fun zoomTo(target: Float, at: Offset) {
                val s0 = scale
                val p0 = pan
                val q = (at - p0) / s0
                val p1 = clampPan(at - q * target, target)
                scope.launch {
                    zoomAnim.snapTo(0f)
                    zoomAnim.animateTo(1f, spring(stiffness = Spring.StiffnessMediumLow)) {
                        scale = s0 + (target - s0) * value
                        pan = p0 + (p1 - p0) * value
                    }
                }
            }

            // Screen position of a photo-local point.
            fun toScreen(q: Offset) = (q + photo.topLeft) * scale + pan

            val view = LocalView.current
            var areaOrigin by remember { mutableStateOf(Offset.Zero) }
            // Corners + left/right side handles: 6 × 60 dp, within Android's 200 dp per-edge budget.
            LaunchedEffect(local, photo, scale, pan, areaOrigin) {
                if (photo.width < 2f) return@LaunchedEffect
                val pts = CropGeometry.handles(CropGeometry.toPx(local, photo.width, photo.height))
                val rects = listOf(0, 1, 2, 3, 5, 7).map { i ->
                    val c = toScreen(pts[i]) + areaOrigin
                    android.graphics.Rect(
                        (c.x - excl).roundToInt(),
                        (c.y - excl).roundToInt(),
                        (c.x + excl).roundToInt(),
                        (c.y + excl).roundToInt()
                    )
                }
                ViewCompat.setSystemGestureExclusionRects(view, rects)
            }
            DisposableEffect(view) { onDispose { ViewCompat.setSystemGestureExclusionRects(view, emptyList()) } }

            Box(
                Modifier
                    .fillMaxSize()
                    .onSizeChanged { areaSize = it }
                    .onPlaced { areaOrigin = it.positionInRoot() }
                    .pointerInput(Unit) {
                        var lastTapAt = 0L
                        var lastTapPos = Offset.Zero
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val rect = currentPhoto
                            val s0 = currentScale
                            val w = rect.width
                            val h = rect.height
                            fun photoLocal(p: Offset) = (p - currentPan) / currentScale - rect.topLeft
                            val startPx = CropGeometry.toPx(currentLocal, w, h)
                            var handle = CropGeometry.pick(startPx, photoLocal(down.position), radius / s0)
                            var grab = Offset.Zero
                            var last = startPx
                            if (handle != CropGeometry.NONE) {
                                down.consume()
                                dragging = handle
                                haptics.tick()
                                // Keep the handle where it was relative to the finger.
                                grab = CropGeometry.handles(startPx)[handle] - photoLocal(down.position)
                            }
                            var multi = false
                            var travel = 0f
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.count { it.pressed }
                                if (pressed == 0) break
                                if (pressed >= 2) {
                                    if (handle != CropGeometry.NONE) {
                                        // A second finger means "zoom", not "move this corner".
                                        local = CropGeometry.toNorm(startPx, w, h)
                                        last = startPx
                                        handle = CropGeometry.NONE
                                        dragging = CropGeometry.NONE
                                    }
                                    multi = true
                                    val c = event.calculateCentroid(useCurrent = true)
                                    val z = event.calculateZoom()
                                    val s = (currentScale * z).coerceIn(1f, MAX_ZOOM)
                                    val q = (c - currentPan) / currentScale
                                    pan = clampPan(c - q * s + event.calculatePan(), s)
                                    scale = s
                                    event.changes.forEach { it.consume() }
                                    continue
                                }
                                val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()
                                if (handle != CropGeometry.NONE) {
                                    change.consume()
                                    travel += change.positionChange().getDistance()
                                    val moved = CropGeometry.moveToward(startPx, last, handle, photoLocal(change.position) + grab, w, h)
                                    if (moved != last) {
                                        last = moved
                                        local = CropGeometry.toNorm(moved, w, h)
                                    }
                                } else if (!multi) {
                                    val d = change.positionChange()
                                    travel += d.getDistance()
                                    if (currentScale > 1.01f && travel > viewConfiguration.touchSlop) {
                                        pan = clampPan(currentPan + d, currentScale)
                                        change.consume()
                                    }
                                }
                            }
                            if (handle != CropGeometry.NONE) {
                                dragging = CropGeometry.NONE
                                commit(CropGeometry.toNorm(last, w, h))
                            }
                            // A tap (also on a handle, without moving it) counts towards double-tap zoom.
                            if (!multi && travel <= viewConfiguration.touchSlop) {
                                val now = System.currentTimeMillis()
                                if (now - lastTapAt < 320 && (down.position - lastTapPos).getDistance() < 60f) {
                                    zoomTo(if (currentScale > 1.01f) 1f else 2.5f, down.position)
                                    lastTapAt = 0L
                                } else {
                                    lastTapAt = now
                                    lastTapPos = down.position
                                }
                            }
                        }
                    }
            ) {
                // Zoomed layer: photo + outline (strokes counter-scaled to stay crisp and thin).
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = scale
                            scaleY = scale
                            translationX = pan.x
                            translationY = pan.y
                        }
                ) {
                    if (photo.width > 2f) {
                        Box(
                            Modifier
                                .offset { IntOffset(photo.left.roundToInt(), photo.top.roundToInt()) }
                                .size(with(density) { photo.width.toDp() }, with(density) { photo.height.toDp() })
                        ) {
                            if (image == null) placeholder()
                            Canvas(Modifier.fillMaxSize()) {
                                image?.let {
                                    drawImage(
                                        it,
                                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                                        filterQuality = if (scale > 1.5f) FilterQuality.High else FilterQuality.Medium
                                    )
                                }
                                val pts = CropGeometry.toPx(local, size.width, size.height)
                                drawOutline(pts, dragging, accent, accentEnd, scrim = true, scale = 1f / scale)
                            }
                        }
                    }
                }
                if (dragging != CropGeometry.NONE && photo.width > 2f) {
                    val pts = CropGeometry.toPx(local, photo.width, photo.height)
                    val focus = CropGeometry.handles(pts)[dragging]
                    Loupe(
                        focus = focus,
                        screenFocus = toScreen(focus),
                        corners = pts,
                        photoW = photo.width,
                        photoH = photo.height,
                        areaW = areaSize.width.toFloat(),
                        image = image,
                        accent = accent,
                        accentEnd = accentEnd,
                        zoom = (LOUPE_ZOOM * scale).coerceAtMost(LOUPE_ZOOM * 2.2f) / scale
                    )
                }
            }

            // Floating top bar over the photo.
            Column(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { topPx = it.height }
            ) {
                Box(Modifier.fillMaxWidth().background(Color(0xF504070D))) {
                    UnidocTopBar(
                        title = "Adjust edges",
                        subtitle = if (scale > 1.01f) "Drag to look around · double-tap to fit" else "Drag a handle · pinch to zoom",
                        onBack = onBack
                    )
                }
                Box(Modifier.fillMaxWidth().height(18.dp).background(Brush.verticalGradient(listOf(Color(0xF504070D), Color.Transparent))))
                if (hasBack) {
                    Row(
                        Modifier.align(Alignment.CenterHorizontally).padding(bottom = Dimens.SpaceS),
                        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceS)
                    ) {
                        UnidocChip("Front", !back, { onSwitchSide(false) })
                        UnidocChip("Back", back, { onSwitchSide(true) })
                    }
                }
            }
            // Floating bottom bar.
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(0f to Color.Transparent, 0.3f to Color(0xD904070D), 1f to Color(0xF704070D)))
                    .navigationBarsPadding()
                    .padding(horizontal = Dimens.Gutter, vertical = Dimens.SpaceM)
                    .onSizeChanged { bottomPx = it.height },
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceS),
                verticalAlignment = Alignment.CenterVertically
            ) {
                UnidocChip("Auto", false, onAutoDetect, leadingIcon = Icons.Rounded.AutoFixHigh)
                UnidocChip("Full", false, onNoCrop, leadingIcon = Icons.Rounded.CropFree)
                if (scale > 1.01f) {
                    UnidocChip("${(scale * 100).roundToInt()}%", false, { zoomTo(1f, Offset.Zero) }, leadingIcon = Icons.Rounded.ZoomOutMap)
                }
                Box(Modifier.weight(1f))
                GradientButton(
                    if (applying) "Applying…" else "Apply",
                    onDone,
                    enabled = !applying,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
                )
            }
        }
    }
}

/** Outline, optional scrim outside it, corner dots and side pills. */
private fun DrawScope.drawOutline(pts: List<Offset>, active: Int, accent: Color, accentEnd: Color, scrim: Boolean, scale: Float = 1f) {
    val outline = Path().apply {
        moveTo(pts[0].x, pts[0].y)
        for (i in 1 until 4) lineTo(pts[i].x, pts[i].y)
        close()
    }
    if (scrim) {
        val mask = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(0f, 0f, size.width, size.height))
            addPath(outline)
        }
        drawPath(mask, Color.Black.copy(alpha = 0.5f))
    }
    drawPath(outline, Brush.linearGradient(listOf(accent, accentEnd)), style = Stroke(2.dp.toPx() * scale))
    pts.forEachIndexed { i, p ->
        val r = (if (i == active) 13.dp else 10.dp).toPx() * scale
        drawCircle(Color.White, radius = r, center = p)
        drawCircle(accent, radius = r * 0.5f, center = p)
    }
    CropGeometry.midpoints(pts).forEachIndexed { side, m ->
        val a = pts[side]
        val b = pts[(side + 1) % 4]
        val len = (b - a).getDistance().coerceAtLeast(1f)
        val dir = (b - a) / len
        val half = (if (active == side + 4) 15.dp else 12.dp).toPx() * scale
        drawLine(Color.White, m - dir * half, m + dir * half, strokeWidth = 9.dp.toPx() * scale, cap = StrokeCap.Round)
        drawLine(
            accentEnd,
            m - dir * (half - 4.dp.toPx() * scale),
            m + dir * (half - 4.dp.toPx() * scale),
            strokeWidth =
            3.5f.dp.toPx() * scale,
            cap = StrokeCap.Round
        )
    }
}

/**
 * Magnifier drawn straight from the photo bitmap (sharp, no extra image load), floating above the
 * finger on screen. [focus] and [corners] are in photo pixels (unzoomed layout), [screenFocus] is
 * where that point is on screen; [zoom] is the magnification relative to the unzoomed photo.
 */
@Composable
private fun Loupe(
    focus: Offset,
    screenFocus: Offset,
    corners: List<Offset>,
    photoW: Float,
    photoH: Float,
    areaW: Float,
    image: ImageBitmap?,
    accent: Color,
    accentEnd: Color,
    zoom: Float
) {
    val density = LocalDensity.current
    val sizeDp = 124.dp
    val sizePx = with(density) { sizeDp.toPx() }
    val margin = with(density) { 8.dp.toPx() }
    val topLimit = with(density) { 96.dp.toPx() }
    // Above the finger; near the top, beside it on the side with more room.
    val gap = sizePx * 0.4f
    val (x, y) = if (screenFocus.y - gap - sizePx >= topLimit) {
        (screenFocus.x - sizePx / 2).coerceIn(margin, areaW - sizePx - margin) to screenFocus.y - gap - sizePx
    } else {
        val toRight = screenFocus.x < areaW / 2
        (if (toRight) screenFocus.x + gap else screenFocus.x - gap - sizePx) to (screenFocus.y - sizePx / 2).coerceAtLeast(topLimit)
    }
    Canvas(
        Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .size(sizeDp)
            .shadow(14.dp, CircleShape)
            .clip(CircleShape)
            .background(Color(0xFF141A26))
    ) {
        val circle = Path().apply { addOval(Rect(0f, 0f, size.width, size.height)) }
        clipPath(circle) {
            // Map photo coords → loupe: centre on focus, zoom.
            val ox = size.width / 2 - focus.x * zoom
            val oy = size.height / 2 - focus.y * zoom
            if (image != null) {
                val sx = image.width / photoW
                val sy = image.height / photoH
                val halfW = size.width / 2 / zoom
                val halfH = size.height / 2 / zoom
                val left = ((focus.x - halfW) * sx).roundToInt()
                val top = ((focus.y - halfH) * sy).roundToInt()
                val srcW = (halfW * 2 * sx).roundToInt().coerceAtLeast(1)
                val srcH = (halfH * 2 * sy).roundToInt().coerceAtLeast(1)
                // Clip the source rect to the bitmap and place it where it belongs in the loupe.
                val cl = left.coerceIn(0, image.width - 1)
                val ct = top.coerceIn(0, image.height - 1)
                val cr = (left + srcW).coerceIn(cl + 1, image.width)
                val cb = (top + srcH).coerceIn(ct + 1, image.height)
                val dstX = ((cl - left) / sx * zoom)
                val dstY = ((ct - top) / sy * zoom)
                drawImage(
                    image,
                    srcOffset = IntOffset(cl, ct),
                    srcSize = IntSize(cr - cl, cb - ct),
                    dstOffset = IntOffset(dstX.roundToInt(), dstY.roundToInt()),
                    dstSize = IntSize(((cr - cl) / sx * zoom).roundToInt(), ((cb - ct) / sy * zoom).roundToInt()),
                    filterQuality = FilterQuality.High
                )
            }
            translate(ox, oy) {
                val zoomed = corners.map { it * zoom }
                val path = Path().apply {
                    moveTo(zoomed[0].x, zoomed[0].y)
                    for (i in 1 until 4) lineTo(zoomed[i].x, zoomed[i].y)
                    close()
                }
                drawPath(path, accentEnd, style = Stroke(1.5.dp.toPx()))
            }
            // Crosshair at the exact handle position.
            val c = Offset(size.width / 2, size.height / 2)
            val arm = 10.dp.toPx()
            drawLine(Color.White, c - Offset(arm, 0f), c + Offset(arm, 0f), 3.dp.toPx())
            drawLine(Color.White, c - Offset(0f, arm), c + Offset(0f, arm), 3.dp.toPx())
            drawLine(accent, c - Offset(arm, 0f), c + Offset(arm, 0f), 1.5.dp.toPx())
            drawLine(accent, c - Offset(0f, arm), c + Offset(0f, arm), 1.5.dp.toPx())
        }
        drawCircle(Color.White.copy(alpha = 0.9f), radius = size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.5.dp.toPx()))
    }
}

object SampleCrop {
    val corners = listOf(Offset(0.06f, 0.05f), Offset(0.95f, 0.04f), Offset(0.93f, 0.95f), Offset(0.05f, 0.96f))
}
