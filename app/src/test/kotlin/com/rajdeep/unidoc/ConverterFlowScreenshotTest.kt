package com.rajdeep.unidoc

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.rajdeep.unidoc.core.common.handoff.FileHandoff
import com.rajdeep.unidoc.core.ui.theme.UnidocTheme
import com.rajdeep.unidoc.feature.converter.hub.IncomingFilesSheet
import com.rajdeep.unidoc.feature.converter.tools.SampleTool
import com.rajdeep.unidoc.feature.converter.tools.ToolScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Open with Unidoc" tool picker and the "Continue with" chain on a finished job. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7, sdk = [35])
class ConverterFlowScreenshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun incoming(name: String, inc: FileHandoff.Incoming, scanner: Boolean) {
        composeRule.setContent {
            UnidocTheme {
                Box(Modifier.fillMaxSize()) {
                    IncomingFilesSheet(inc, {}, if (scanner) ({}) else null, {})
                }
            }
        }
        composeRule.waitForIdle()
        captureScreenRoboImage("src/test/screenshots/converter-flow/$name.png")
    }

    @Test fun sharedPdf() = incoming("incoming_pdf", FileHandoff.Incoming(listOf("content://x/a.pdf"), listOf("application/pdf")), true)

    @Test
    fun sharedPhotos() = incoming(
        "incoming_photos",
        FileHandoff.Incoming(listOf("content://x/1.jpg", "content://x/2.jpg"), listOf("image/jpeg", "image/jpeg")),
        true
    )

    @Test
    fun doneContinueWith() {
        composeRule.setContent { UnidocTheme { ToolScreen(SampleTool.done, {}, {}, {}) } }
        composeRule.waitForIdle()
        captureScreenRoboImage("src/test/screenshots/converter-flow/tool_done_continue.png")
    }
}
