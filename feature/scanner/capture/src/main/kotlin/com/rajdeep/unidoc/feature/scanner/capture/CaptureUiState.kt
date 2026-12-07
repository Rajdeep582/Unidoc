package com.rajdeep.unidoc.feature.scanner.capture

import androidx.compose.ui.geometry.Offset
import com.rajdeep.unidoc.core.model.FlashMode
import com.rajdeep.unidoc.core.model.ScanMode

/** Guidance shown above the viewfinder. */
enum class CaptureHint {
    SEARCHING,
    MOVE_CLOSER,

    /** A side of the page touches the frame edge: probably cut off. */
    FIT_PAGE,
    HOLD_STEADY,

    /** Auto-capture is about to fire. */
    CAPTURING,

    /** Steady and sharp, auto-capture off: the user should tap the shutter. */
    READY,
    TOO_DARK,
    FLIP_CARD,

    /** Batch: the last page was taken; waiting for the next one (it won't re-shoot the same page). */
    NEXT_PAGE
}

/** What a scanned QR / barcode holds, with what can be done with it. */
enum class QrKind { URL, PHONE, EMAIL, SMS, WIFI, GEO, CONTACT, TEXT }

data class QrPayload(
    val raw: String,
    val kind: QrKind = QrKind.TEXT,
    /** Main line (link, number, network name, contact name…). */
    val title: String = raw,
    /** Secondary line (email subject, Wi-Fi security, address…). */
    val detail: String? = null,
    /** Wi-Fi password. */
    val secret: String? = null,
    /** Intent URI for the main action (tel:, mailto:, smsto:, geo:, https:). */
    val actionUri: String? = null,
    val phone: String? = null,
    val email: String? = null
)

data class CaptureUiState(
    val mode: ScanMode = ScanMode.DOCUMENT,
    val flash: FlashMode = FlashMode.OFF,
    val gridVisible: Boolean = false,
    val autoCapture: Boolean = true,
    // Single shot by default: each capture opens the page for review (adjust edges, filters).
    val batch: Boolean = false,
    val pageCount: Int = 0,
    /** Thumbnail (file path) of the last captured page, once processed. */
    val lastThumbnail: String? = null,
    val hint: CaptureHint = CaptureHint.SEARCHING,
    /** 0..1 progress of the auto-capture stability window. */
    val stability: Float = 0f,
    /** Detected document corners, normalized to the preview (TL, TR, BR, BL); null when none. */
    val quad: List<Offset>? = null,
    val capturing: Boolean = false,
    /** Decoded QR/barcode in QR mode. */
    val qr: QrPayload? = null,
    val hasFlashUnit: Boolean = true,
    val zoom: Float = 1f,
    val maxZoom: Float = 1f,
    /** Where the user tapped to focus (normalized), and a counter so repeated taps re-animate. */
    val focusPoint: Offset? = null,
    val focusTick: Int = 0,
    /** Leaving with unsaved pages: ask keep / discard. */
    val confirmLeave: Boolean = false,
    /** Short transient message (e.g. why a mode can't be picked now). */
    val notice: String? = null,
    val error: String? = null
)

sealed interface CaptureAction {
    data class ModeChanged(val mode: ScanMode) : CaptureAction

    data object CycleFlash : CaptureAction

    /** From the "too dark" hint: switch the torch on. */
    data object TorchOn : CaptureAction

    data object ToggleGrid : CaptureAction

    data object ToggleAutoCapture : CaptureAction

    data object ToggleBatch : CaptureAction

    data object Shutter : CaptureAction

    data object OpenGallery : CaptureAction

    data object Done : CaptureAction

    data object Close : CaptureAction

    /** Leave dialog: throw the scanned pages away. */
    data object DiscardAndClose : CaptureAction

    data object DismissLeave : CaptureAction

    data object DismissQr : CaptureAction

    /** Tap on the viewfinder (normalized). */
    data class TapFocus(val x: Float, val y: Float) : CaptureAction

    /** Pinch: multiply the zoom by [factor]. */
    data class ZoomBy(val factor: Float) : CaptureAction

    data object ResetZoom : CaptureAction
}
