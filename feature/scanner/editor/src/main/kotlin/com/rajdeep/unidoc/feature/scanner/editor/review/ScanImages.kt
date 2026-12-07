package com.rajdeep.unidoc.feature.scanner.editor.review

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.rajdeep.unidoc.core.scan.annotation.PageAnnotation
import com.rajdeep.unidoc.feature.scanner.editor.AnnotateTool
import com.rajdeep.unidoc.feature.scanner.editor.EditorPage
import java.io.File

/**
 * Rendered page sized to its true aspect ratio with the markup layer on top; spinner while
 * (re)processing. [markupTool] non-null makes the markup interactive.
 */
@Composable
fun ScanPageImage(
    page: EditorPage,
    modifier: Modifier = Modifier,
    markupTool: AnnotateTool? = null,
    markupColor: Long = 0xFF12131C,
    markupStroke: Float = 0.35f,
    onAnnotations: (List<PageAnnotation>) -> Unit = {},
    onTextRequest: (Float, Float) -> Unit = { _, _ -> },
    onSignatureRequest: (Float, Float) -> Unit = { _, _ -> },
    /** Called when a new render is on screen, with its path and width/height. */
    onShown: (String, Float) -> Unit = { _, _ -> },
    /** The page is zoomed in: decode it at full resolution so small print stays sharp. */
    zoomedIn: Boolean = false
) {
    val shape = RoundedCornerShape(6.dp)
    // What is on screen right now: the last image that finished decoding, with its shape. A new
    // render is decoded invisibly on top and only then swapped in, so edits never flash a blank,
    // stretched or wrongly turned page.
    var shown by remember { mutableStateOf<Pair<String, Float>?>(null) }
    val filters = remember { HashMap<String, ColorFilter?>() }
    val lastPreview = remember { arrayOfNulls<String>(1) }
    val colorFilter = page.liveColorMatrix?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }
    page.imagePath?.let { filters[it] = colorFilter }
    page.pendingPreview?.let { lastPreview[0] = it }
    val aspect = shown?.second ?: page.aspect
    Box(modifier, contentAlignment = Alignment.Center) {
        if (page.imagePath == null || aspect == null) {
            ProcessingPage(Modifier.fillMaxWidth())
        } else {
            Box(
                Modifier
                    .aspectRatio(aspect, matchHeightConstraintsFirst = aspect < 0.75f)
                    .shadow(10.dp, shape, ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.35f))
                    .clip(shape)
                    .background(Color.White)
            ) {
                val current = shown?.first == page.imagePath
                // Straighten preview: same cover-zoom the renderer uses, so no corners open up.
                val tiltLayer = if (page.liveTilt != 0f) {
                    Modifier.graphicsLayer {
                        val rad = Math.toRadians(kotlin.math.abs(page.liveTilt).toDouble())
                        val w = size.width.toDouble()
                        val h = size.height.toDouble()
                        val cover = if (w <= 0 || h <= 0) {
                            1.0
                        } else {
                            maxOf(
                                (w * kotlin.math.cos(rad) + h * kotlin.math.sin(rad)) / w,
                                (w * kotlin.math.sin(rad) + h * kotlin.math.cos(rad)) / h
                            )
                        }
                        rotationZ = page.liveTilt
                        scaleX = cover.toFloat()
                        scaleY = cover.toFloat()
                    }
                } else {
                    Modifier
                }
                shown?.first?.takeIf { !current }?.let { old ->
                    AsyncImage(
                        model = File(old),
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        colorFilter = filters[old],
                        modifier = Modifier.fillMaxSize().then(tiltLayer)
                    )
                }
                val path = page.imagePath
                val newAspect = page.aspect
                AsyncImage(
                    model = File(path),
                    contentDescription = "Page",
                    contentScale = ContentScale.FillBounds,
                    colorFilter = colorFilter,
                    onSuccess = {
                        shown = path to (newAspect ?: aspect)
                        lastPreview[0] = null
                        onShown(path, newAspect ?: aspect)
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = if (current) 1f else 0f }
                        .then(tiltLayer)
                )
                // Zoomed in: the screen-sized decode would be magnified into blur. Decode the page at
                // full resolution on top (the screen-sized one stays underneath until it is ready).
                if (zoomedIn && current && page.liveTilt == 0f) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val request = remember(path) {
                        coil3.request.ImageRequest.Builder(context)
                            .data(File(path))
                            .size(coil3.size.Size.ORIGINAL)
                            .build()
                    }
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        colorFilter = colorFilter,
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                // Instant look of a newly picked filter (low-res) until the full render is on screen.
                (page.pendingPreview ?: lastPreview[0]?.takeIf { !current })?.let { preview ->
                    AsyncImage(
                        model = File(preview),
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        colorFilter = page.previewColorMatrix?.let { ColorFilter.colorMatrix(ColorMatrix(it)) },
                        modifier = Modifier.fillMaxSize().then(tiltLayer)
                    )
                }
                MarkupLayer(
                    annotations = page.annotations,
                    tool = markupTool,
                    color = markupColor,
                    strokeValue = markupStroke,
                    onChange = onAnnotations,
                    onTextRequest = onTextRequest,
                    onSignatureRequest = onSignatureRequest,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        // Busy badge: only for renders that take a moment (no blink on fast ones), tucked in the
        // corner so it never covers what is being judged. First render: centred spinner.
        val busy = page.processing || page.imagePath == null
        var showBusy by remember { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(busy) {
            if (busy) kotlinx.coroutines.delay(250)
            showBusy = busy
        }
        AnimatedVisibility(
            showBusy,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = if (page.imagePath == null) Modifier else Modifier.align(Alignment.TopEnd)
        ) {
            Box(
                Modifier
                    .padding(10.dp)
                    .size(if (page.imagePath == null) 44.dp else 30.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.9f)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(if (page.imagePath == null) 28.dp else 18.dp)
                )
            }
        }
    }
}

/**
 * A page that is still being processed for the first time: blank paper with a soft light sweep
 * (not a made-up page, which looked like someone else's document for a second).
 */
@Composable
internal fun ProcessingPage(modifier: Modifier = Modifier) {
    val sweep by androidx.compose.animation.core.rememberInfiniteTransition(label = "processingPage").animateFloat(
        initialValue = -0.6f,
        targetValue = 1.6f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(1300, easing = androidx.compose.animation.core.LinearEasing)
        ),
        label = "processingSweep"
    )
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier
            .aspectRatio(1f / 1.414f)
            .shadow(10.dp, shape, ambientColor = Color.Black.copy(alpha = 0.3f), spotColor = Color.Black.copy(alpha = 0.3f))
            .clip(shape)
            .background(Color(0xFFF7F8FA))
            .drawWithContent {
                drawContent()
                val x = size.width * sweep
                drawRect(
                    androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(Color.Transparent, Color(0x1A2952E3), Color.Transparent),
                        start = androidx.compose.ui.geometry.Offset(x - size.width * 0.5f, 0f),
                        end = androidx.compose.ui.geometry.Offset(x + size.width * 0.5f, size.height)
                    )
                )
            }
    )
}
