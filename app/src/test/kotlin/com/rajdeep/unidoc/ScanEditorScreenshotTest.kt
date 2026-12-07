package com.rajdeep.unidoc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.rajdeep.unidoc.core.ui.theme.UnidocTheme
import com.rajdeep.unidoc.feature.scanner.editor.CropScreen
import com.rajdeep.unidoc.feature.scanner.editor.EditorScreen
import com.rajdeep.unidoc.feature.scanner.editor.EditorTool
import com.rajdeep.unidoc.feature.scanner.editor.EditorUiState
import com.rajdeep.unidoc.feature.scanner.editor.SampleCrop
import com.rajdeep.unidoc.feature.scanner.editor.SampleEditor
import com.rajdeep.unidoc.gallery.reduceEditor
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The immersive scan editor and crop screens, including zoomed states. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7, sdk = [35])
class ScanEditorScreenshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun shot(name: String) {
        composeRule.mainClock.advanceTimeBy(1_500)
        composeRule.waitForIdle()
        captureScreenRoboImage("src/test/screenshots/scan-editor/$name.png")
    }

    private fun editor(initial: EditorUiState, dark: Boolean = false) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            UnidocTheme(darkTheme = dark) {
                var s by remember { mutableStateOf(initial) }
                EditorScreen(s, { a -> s = reduceEditor(s, a) {} }, pageContent = { SamplePage() })
            }
        }
    }

    @Test fun filters() = editor(SampleEditor.state).also { shot("editor_filters") }

    @Test fun filtersDark() = editor(SampleEditor.state, dark = true).also { shot("editor_filters_dark") }

    @Test fun viewOnly() = editor(SampleEditor.state.copy(activeTool = null)).also { shot("editor_view") }

    @Test fun markup() = editor(SampleEditor.state.copy(activeTool = EditorTool.ANNOTATE)).also { shot("editor_markup") }

    @Test
    fun zoomed() {
        editor(SampleEditor.state.copy(activeTool = null))
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.onRoot().performTouchInput { doubleClick(Offset(centerX * 0.7f, centerY * 0.8f)) }
        shot("editor_zoomed")
    }

    @Test
    fun zoomedDarkFilters() {
        editor(SampleEditor.state, dark = true)
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.onRoot().performTouchInput { doubleClick(Offset(centerX, centerY * 0.6f)) }
        shot("editor_zoomed_dark")
    }

    /** Tune on a B&W page: sliders named for what they do there, no Saturation, Reset when changed. */
    @Test
    fun tuneBlackWhite() = editor(
        SampleEditor.state.copy(
            activeTool = EditorTool.ADJUST,
            pages = SampleEditor.state.pages.map { it.copy(filter = com.rajdeep.unidoc.core.model.ScanFilter.BLACK_WHITE) },
            adjustments = com.rajdeep.unidoc.feature.scanner.editor.Adjustment.entries.associateWith { 0f } +
                (com.rajdeep.unidoc.feature.scanner.editor.Adjustment.BRIGHTNESS to -0.3f)
        )
    ).also { shot("editor_tune_bw") }

    @Test
    fun rotatePanel() = editor(SampleEditor.state.copy(activeTool = EditorTool.ROTATE, straighten = 2.5f)).also { shot("editor_rotate") }

    private fun crop(hasBack: Boolean = false) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            UnidocTheme {
                var corners by remember { mutableStateOf(SampleCrop.corners) }
                var back by remember { mutableStateOf(false) }
                CropScreen(
                    corners,
                    { corners = it },
                    {},
                    {},
                    {},
                    {},
                    placeholder = { SamplePage() },
                    hasBack = hasBack,
                    back = back,
                    onSwitchSide = { back = it }
                )
            }
        }
    }

    /** ID card: both sides' edges can be adjusted. */
    @Test fun cropIdCard() = crop(hasBack = true).also { shot("crop_id_card") }

    @Test fun cropFit() = crop().also { shot("crop") }

    @Test
    fun cropZoomed() {
        crop()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.onRoot().performTouchInput { doubleClick(Offset(width * 0.3f, height * 0.45f)) }
        shot("crop_zoomed")
    }
}

/** A realistic text page so zoom shows real detail. */
@Composable
private fun SamplePage() {
    val body = TextStyle(fontSize = 5.5.sp, color = Color(0xFF2A2F3A), lineHeight = 7.5.sp)
    Column(
        Modifier.fillMaxSize().background(Color.White).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("NORTHWIND TRADERS", style = TextStyle(fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color(0xFF1D3BC0)))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF1D3BC0)))
        Text("Offer of Employment", style = TextStyle(fontSize = 8.sp, fontWeight = FontWeight.SemiBold, color = Color.Black))
        repeat(7) { i ->
            Text(
                "Dear Candidate, we are pleased to offer you the position of Senior Analyst at Northwind Traders. " +
                    "Your annual compensation, benefits, joining date and terms of employment are set out in clause ${i + 1} " +
                    "below. Please read this letter carefully and sign the acceptance section before the due date.",
                style = body
            )
        }
        Text("Signature: ____________________     Date: 18/11/2026", style = body.copy(fontWeight = FontWeight.SemiBold))
    }
}
