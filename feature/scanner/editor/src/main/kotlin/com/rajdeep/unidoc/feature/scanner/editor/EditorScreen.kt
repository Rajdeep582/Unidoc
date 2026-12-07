package com.rajdeep.unidoc.feature.scanner.editor

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.TextSnippet
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Rotate90DegreesCcw
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rajdeep.unidoc.core.ui.components.DocumentThumbnail
import com.rajdeep.unidoc.core.ui.components.GradientButton
import com.rajdeep.unidoc.core.ui.components.IconButtonStyle
import com.rajdeep.unidoc.core.ui.components.IconButtonSurface
import com.rajdeep.unidoc.core.ui.components.ZoomState
import com.rajdeep.unidoc.core.ui.components.gradientTint
import com.rajdeep.unidoc.core.ui.components.zoomContent
import com.rajdeep.unidoc.core.ui.components.zoomViewport
import com.rajdeep.unidoc.core.ui.motion.UnidocMotion
import com.rajdeep.unidoc.core.ui.motion.rememberHaptics
import com.rajdeep.unidoc.core.ui.theme.Dimens
import com.rajdeep.unidoc.core.ui.theme.UnidocTheme
import com.rajdeep.unidoc.feature.scanner.editor.components.AdjustPanel
import com.rajdeep.unidoc.feature.scanner.editor.components.AnnotatePanel
import com.rajdeep.unidoc.feature.scanner.editor.components.FilterStrip
import com.rajdeep.unidoc.feature.scanner.editor.components.RotatePanel
import com.rajdeep.unidoc.feature.scanner.editor.components.ToolRailItem
import com.rajdeep.unidoc.feature.scanner.editor.components.filterLook
import kotlin.math.roundToInt

private val Rail = linkedMapOf(
    EditorTool.CROP to ToolRailItem("Adjust", Icons.Rounded.Crop),
    EditorTool.FILTERS to ToolRailItem("Filters", Icons.Rounded.AutoAwesome),
    EditorTool.ADJUST to ToolRailItem("Tune", Icons.Rounded.Tune),
    EditorTool.ROTATE to ToolRailItem("Rotate", Icons.Rounded.Rotate90DegreesCcw),
    EditorTool.ANNOTATE to ToolRailItem("Markup", Icons.Rounded.Draw),
    EditorTool.PAGES to ToolRailItem("Pages", Icons.Rounded.ViewModule),
    EditorTool.TEXT to ToolRailItem("Text", Icons.AutoMirrored.Rounded.TextSnippet)
)

/** Neutral canvas behind the page: lets paper read as paper in both themes. */
@Composable
internal fun editorCanvas(): Color = if (UnidocTheme.colors.isDark) Color(0xFF04070D) else Color(0xFFE2E7F0)

/** Frosted surface for the floating toolbars that hover over the page. */
@Composable
internal fun glass(): Color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = if (UnidocTheme.colors.isDark) 0.88f else 0.92f)

/**
 * Page review/editor — immersive: the page fills the screen, the toolbars float over it.
 *
 * Pinch (or double-tap) to zoom up to 5×, drag to look around; the bars hover over the zoomed
 * page instead of cutting it off. At 1× a swipe moves between pages. While marking up, one finger
 * draws and two fingers zoom/pan, so detail work is possible at any zoom.
 *
 * [pageContent] renders a page bitmap; defaults to an abstract page.
 */
/**
 * Lets page content report which render is on screen (so layout and turns follow the pixels), and
 * tells it whether the page is zoomed in (to load a sharper copy).
 */
class PageSlot(val onShown: (String, Float) -> Unit, private val zoomed: androidx.compose.runtime.State<Boolean>) {
    val zoomedIn: Boolean get() = zoomed.value
}

@Composable
fun EditorScreen(
    state: EditorUiState,
    onAction: (EditorAction) -> Unit,
    modifier: Modifier = Modifier,
    pageContent: @Composable PageSlot.(EditorPage) -> Unit = { page ->
        DocumentThumbnail(seed = page.id, modifier = Modifier.fillMaxSize().filterLook(page.filter))
    }
) {
    val pager = rememberPagerState(initialPage = state.currentPage) { state.pages.size }
    val scope = rememberCoroutineScope()
    val zooms = remember { HashMap<String, ZoomState>() }
    fun zoomFor(page: EditorPage) = zooms.getOrPut(page.key) { ZoomState(scope) }
    val currentZoom = state.page?.let(::zoomFor)
    // Page key → (image on screen, its width/height), reported by the page content.
    val shownImages = remember { mutableStateMapOf<String, Pair<String, Float>>() }

    LaunchedEffect(pager.currentPage) {
        if (pager.currentPage != state.currentPage) onAction(EditorAction.PageChanged(pager.currentPage))
        // Leaving a page puts it back to fit, so it's never found half-zoomed later.
        state.pages.forEachIndexed { i, p -> if (i != pager.currentPage) zooms[p.key]?.reset(animated = false) }
    }
    LaunchedEffect(state.currentPage) {
        if (pager.currentPage != state.currentPage) pager.animateScrollToPage(state.currentPage)
    }

    val density = LocalDensity.current
    var topPx by remember { mutableIntStateOf(0) }
    var bottomPx by remember { mutableIntStateOf(0) }
    val topPad by animateDpAsState(with(density) { topPx.toDp() } + 8.dp, UnidocMotion.spatial(), label = "topPad")
    val bottomPad by animateDpAsState(with(density) { bottomPx.toDp() } + 10.dp, UnidocMotion.spatial(), label = "bottomPad")
    val drawing = state.activeTool == EditorTool.ANNOTATE

    Box(modifier.fillMaxSize().background(editorCanvas())) {
        HorizontalPager(
            state = pager,
            pageSpacing = 16.dp,
            beyondViewportPageCount = 1,
            userScrollEnabled = !drawing && currentZoom?.isZoomed != true,
            modifier = Modifier.fillMaxSize()
        ) { index ->
            val page = state.pages[index]
            val zoom = zoomFor(page)
            val slot = remember(page.key, zoom) {
                PageSlot(
                    { path, aspect -> shownImages[page.key] = path to aspect },
                    androidx.compose.runtime.derivedStateOf {
                        zoom.scale >
                            1.4f
                    }
                )
            }
            // Optimistic turn: the image on screen turns at once while the real render runs; when
            // the turned render is on screen the angle drops to 0 in the same frame (no spin-back).
            val shown = shownImages[page.key]
            val turning = page.imagePath == null || (page.rotationBase != null && page.rotationBase == (shown?.first ?: page.imagePath))
            val turn = remember(page.key, page.rotationBase) { Animatable(0f) }
            LaunchedEffect(turn, page.rotationDegrees) { turn.animateTo(page.rotationDegrees.toFloat(), UnidocMotion.spatial()) }
            val flip = remember(page.key, page.rotationBase) { Animatable(0f) }
            LaunchedEffect(flip, page.flipDegrees) { flip.animateTo(page.flipDegrees.toFloat(), UnidocMotion.spatial()) }
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .zoomViewport(zoom, panWithOneFinger = !drawing, doubleTapZoom = !drawing)
                    .padding(top = topPad, bottom = bottomPad, start = 12.dp, end = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                // Fit the page to the free area (both dimensions), keeping its true shape.
                val aspect = shown?.second ?: page.aspect ?: (1f / 1.414f)
                val fitW = minOf(maxWidth.value, maxHeight.value * aspect)
                val fitH = fitW / aspect
                val areaW = maxWidth.value
                val areaH = maxHeight.value
                Box(
                    Modifier
                        .size(fitW.dp, fitH.dp)
                        .zoomContent(zoom)
                        .graphicsLayer {
                            if (turning && flip.value != 0f) {
                                rotationY = flip.value
                                cameraDistance = 16f * this.density
                            }
                            val angle = if (turning) turn.value else 0f
                            if (angle != 0f) {
                                // Keep the turning page fitted (a quarter turn swaps its sides).
                                val rad = Math.toRadians(angle.toDouble())
                                val c = kotlin.math.abs(kotlin.math.cos(rad)).toFloat()
                                val sn = kotlin.math.abs(kotlin.math.sin(rad)).toFloat()
                                val bw = fitW * c + fitH * sn
                                val bh = fitW * sn + fitH * c
                                val k = minOf(areaW / bw, areaH / bh)
                                rotationZ = angle
                                scaleX = k
                                scaleY = k
                            }
                        }
                ) { slot.pageContent(page) }
            }
        }

        // ---------------------------------------------------------------- floating top bar
        EditorTopBar(
            state = state,
            onAction = onAction,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .onSizeChanged { topPx = it.height }
        )

        // ---------------------------------------------------------------- floating bottom stack
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { bottomPx = it.height }
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Dimens.SpaceM, vertical = Dimens.SpaceS),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceS)
            ) {
                AnimatedVisibility(visible = state.page != null && !drawing, enter = fadeIn(), exit = fadeOut()) {
                    GlassPill(Icons.Rounded.Crop, "Adjust edges") { onAction(EditorAction.ToolSelected(EditorTool.CROP)) }
                }
                Spacer(Modifier.weight(1f))
                AnimatedVisibility(visible = currentZoom?.isZoomed == true, enter = fadeIn(), exit = fadeOut()) {
                    GlassPill(Icons.Rounded.ZoomOutMap, "${((currentZoom?.scale ?: 1f) * 100).roundToInt()}%") {
                        currentZoom?.reset()
                    }
                }
                if (state.pages.size > 1) {
                    // Tap to see all pages (reorder, add, delete).
                    GlassPill(null, "${state.currentPage + 1} / ${state.pages.size}") {
                        onAction(EditorAction.ToolSelected(EditorTool.PAGES))
                    }
                }
            }
            AnimatedContent(
                targetState = state.activeTool,
                transitionSpec = {
                    (fadeIn() + slideInVertically { it / 3 }) togetherWith (fadeOut() + slideOutVertically { it / 3 }) using
                        SizeTransform(clip = false)
                },
                label = "editorPanel"
            ) { tool ->
                val page = state.page
                val panel: (@Composable () -> Unit)? = when (tool) {
                    EditorTool.FILTERS -> page?.let {
                        {
                            FilterStrip(it.filter, { f -> onAction(EditorAction.FilterSelected(f)) }, {
                                onAction(EditorAction.ApplyFilterToAll)
                            }, previews = state.filterPreviews, showApplyAll = state.pages.size > 1)
                        }
                    }
                    EditorTool.ADJUST -> {
                        {
                            AdjustPanel(
                                state.adjustment,
                                state.adjustments,
                                { onAction(EditorAction.AdjustmentSelected(it)) },
                                { onAction(EditorAction.AdjustmentChanged(it)) },
                                filter = state.page?.filter ?: com.rajdeep.unidoc.core.model.ScanFilter.AUTO,
                                onReset = { onAction(EditorAction.ResetAdjustments) }
                            )
                        }
                    }
                    EditorTool.ROTATE -> {
                        {
                            RotatePanel(
                                state.straighten,
                                { onAction(EditorAction.RotateLeft) },
                                { onAction(EditorAction.RotateRight) },
                                { onAction(EditorAction.FlipHorizontal) },
                                { onAction(EditorAction.StraightenChanged(it)) },
                                { onAction(EditorAction.AutoStraighten) }
                            )
                        }
                    }
                    EditorTool.ANNOTATE -> {
                        {
                            AnnotatePanel(
                                state.annotateTool,
                                state.annotateColorIndex,
                                state.strokeWidth,
                                { onAction(EditorAction.AnnotateToolSelected(it)) },
                                { onAction(EditorAction.AnnotateColorSelected(it)) },
                                { onAction(EditorAction.StrokeWidthChanged(it)) },
                                { onAction(EditorAction.NewSignature) }
                            )
                        }
                    }
                    else -> null
                }
                if (panel == null) {
                    Spacer(Modifier.height(0.dp).fillMaxWidth())
                } else {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Dimens.SpaceS)
                            .padding(bottom = Dimens.SpaceS)
                            .clip(RoundedCornerShape(24.dp))
                            .background(glass())
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), RoundedCornerShape(24.dp))
                            .padding(vertical = Dimens.SpaceM)
                    ) { panel() }
                }
            }
            ToolRail(state.activeTool) { tool ->
                onAction(EditorAction.ToolSelected(if (tool == state.activeTool) null else tool))
            }
        }
    }
}

@Composable
private fun EditorTopBar(state: EditorUiState, onAction: (EditorAction) -> Unit, modifier: Modifier = Modifier) {
    val canvas = editorCanvas()
    // Solid frosted bar + a short fade, so a zoomed page slides under it without hurting legibility.
    Column(modifier.fillMaxWidth()) {
        EditorTopBarRow(state, onAction, Modifier.background(canvas.copy(alpha = 0.95f)))
        Box(Modifier.fillMaxWidth().height(16.dp).background(Brush.verticalGradient(listOf(canvas.copy(alpha = 0.95f), Color.Transparent))))
    }
}

@Composable
private fun EditorTopBarRow(state: EditorUiState, onAction: (EditorAction) -> Unit, modifier: Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = Dimens.SpaceS, end = Dimens.SpaceS, top = Dimens.SpaceS, bottom = Dimens.SpaceS),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButtonSurface(Icons.AutoMirrored.Rounded.ArrowBack, "Back", { onAction(EditorAction.Back) }, size = 40.dp)
        var renaming by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
        if (renaming) RenameDialog(state.title, { onAction(EditorAction.Rename(it)) }) { renaming = false }
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = Dimens.SpaceXs)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = "Rename") { renaming = true }
                .padding(horizontal = Dimens.SpaceS, vertical = 2.dp)
        ) {
            com.rajdeep.unidoc.core.ui.components.FitText(
                state.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                minSize = 13.sp
            )
            Text(
                "Page ${state.currentPage + 1} of ${state.pages.size}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButtonSurface(Icons.AutoMirrored.Rounded.Undo, "Undo", {
            onAction(EditorAction.Undo)
        }, style = IconButtonStyle.Ghost, enabled = state.canUndo, size = 36.dp)
        IconButtonSurface(Icons.AutoMirrored.Rounded.Redo, "Redo", {
            onAction(EditorAction.Redo)
        }, style = IconButtonStyle.Ghost, enabled = state.canRedo, size = 36.dp)
        GradientButton(
            text = "Export",
            onClick = { onAction(EditorAction.Export) },
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            modifier = Modifier.padding(start = Dimens.SpaceXs).height(44.dp)
        )
    }
}

@Composable
private fun RenameDialog(current: String, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    var title by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = androidx.compose.ui.text.input.TextFieldValue.Saver) {
        androidx.compose.runtime.mutableStateOf(
            androidx.compose.ui.text.input.TextFieldValue(current, androidx.compose.ui.text.TextRange(0, current.length))
        )
    }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val save = {
        if (title.text.isNotBlank()) onRename(title.text.trim())
        onDismiss()
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        title = { Text("Rename") },
        text = {
            androidx.compose.material3.OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
            )
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = save, enabled = title.text.isNotBlank()) { Text("Save") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Small frosted pill floating over the page (page count, zoom level, shortcuts). */
@Composable
private fun GlassPill(icon: androidx.compose.ui.graphics.vector.ImageVector?, label: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .clip(shape)
            .background(glass())
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (icon != null) Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun ToolRail(active: EditorTool?, onSelect: (EditorTool) -> Unit) {
    val haptics = rememberHaptics()
    val colors = UnidocTheme.colors
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(glass())
            .border(1.dp, scheme.outlineVariant.copy(alpha = 0.6f), shape)
            .navigationBarsPadding()
            .padding(horizontal = Dimens.SpaceXs, vertical = Dimens.SpaceS),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        Rail.forEach { (tool, item) ->
            val selected = tool == active
            val tint by animateColorAsState(
                if (selected) scheme.onSurface else scheme.onSurfaceVariant,
                label = "railTint"
            )
            // Equal-width slots keep the seven tools evenly spaced on any screen and font size.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(role = Role.Tab) {
                        haptics.tick()
                        onSelect(tool)
                    }
                    .semantics { this.selected = selected }
                    .padding(horizontal = 2.dp, vertical = 6.dp)
            ) {
                Box(
                    Modifier
                        .size(width = 44.dp, height = 32.dp)
                        .clip(CircleShape)
                        .then(if (selected) Modifier.background(colors.glow.copy(alpha = 0.35f)) else Modifier),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        item.icon,
                        null,
                        tint = tint,
                        modifier = Modifier.size(
                            22.dp
                        ).then(if (selected) Modifier.gradientTint(colors.brandBrush) else Modifier)
                    )
                }
                com.rajdeep.unidoc.core.ui.components.FitText(
                    item.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = tint,
                    minSize = 8.sp
                )
            }
        }
    }
}
