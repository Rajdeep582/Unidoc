package com.rajdeep.unidoc

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.rajdeep.unidoc.core.model.FlashMode
import com.rajdeep.unidoc.core.model.UserSettings
import com.rajdeep.unidoc.core.ui.theme.UnidocTheme
import com.rajdeep.unidoc.feature.scanner.capture.CaptureHint
import com.rajdeep.unidoc.feature.scanner.capture.CaptureScreen
import com.rajdeep.unidoc.feature.scanner.capture.CaptureUiState
import com.rajdeep.unidoc.feature.scanner.capture.SampleCapture
import com.rajdeep.unidoc.feature.settings.SettingsScreen
import com.rajdeep.unidoc.feature.settings.StorageInfo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Camera guidance states (dark scene, manual "ready", next page in batch, zoomed) and storage settings. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7, sdk = [35])
class CaptureStatesScreenshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun capture(name: String, state: CaptureUiState) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent { UnidocTheme { CaptureScreen(state, {}) } }
        composeRule.mainClock.advanceTimeBy(1_500)
        composeRule.waitForIdle()
        captureScreenRoboImage("src/test/screenshots/capture/$name.png")
    }

    private val quad = SampleCapture.detecting.quad

    @Test
    fun tooDark() = capture("too_dark", CaptureUiState(hint = CaptureHint.TOO_DARK, flash = FlashMode.OFF, maxZoom = 4f))

    @Test
    fun readyManual() = capture(
        "ready_manual",
        CaptureUiState(hint = CaptureHint.READY, autoCapture = false, quad = quad, maxZoom = 4f, zoom = 2f)
    )

    @Test
    fun nextPageBatch() = capture(
        "next_page",
        CaptureUiState(hint = CaptureHint.NEXT_PAGE, batch = true, pageCount = 4, quad = quad, maxZoom = 4f)
    )

    @Test
    fun fitPage() = capture(
        "fit_page",
        CaptureUiState(
            hint = CaptureHint.FIT_PAGE,
            quad = listOf(Offset(0.0f, 0.1f), Offset(0.9f, 0.08f), Offset(0.93f, 0.85f), Offset(0.02f, 0.88f)),
            focusPoint = Offset(0.5f, 0.45f),
            focusTick = 1
        )
    )

    @Test
    fun settingsStorage() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            UnidocTheme {
                SettingsScreen(UserSettings.Default, {}, "1.0.0", {}, null, storage = StorageInfo(184_000_000, 23_400_000))
            }
        }
        composeRule.mainClock.advanceTimeBy(800)
        composeRule.waitForIdle()
        captureScreenRoboImage("src/test/screenshots/capture/settings_storage.png")
    }
}
