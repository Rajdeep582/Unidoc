package com.rajdeep.unidoc.feature.scanner.capture

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rajdeep.unidoc.core.model.ScanMode
import com.rajdeep.unidoc.core.ui.components.GradientButton
import com.rajdeep.unidoc.core.ui.components.IconBadge
import com.rajdeep.unidoc.core.ui.components.UnidocBottomSheet
import com.rajdeep.unidoc.core.ui.components.UnidocChip
import com.rajdeep.unidoc.core.ui.motion.rememberHaptics
import com.rajdeep.unidoc.core.ui.theme.Dimens
import com.rajdeep.unidoc.core.ui.theme.UnidocTheme
import com.rajdeep.unidoc.feature.scanner.capture.camera.CameraController
import com.rajdeep.unidoc.feature.scanner.capture.camera.FrameAnalyzer

@Composable
fun CaptureRouteScreen(
    onClose: () -> Unit,
    onReview: (String) -> Unit,
    onPickFromGallery: () -> Unit,
    viewModel: CaptureViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.hasCameraPermission()) }
    var askedOnce by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        // "Don't ask again" (or a second denial) means only Settings can grant it now.
        askedOnce = !it && context.findActivity()?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false
    }
    LaunchedEffect(Unit) { if (!granted) permission.launch(Manifest.permission.CAMERA) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = context.hasCameraPermission() }

    LightSystemBarIcons()
    PortraitWhileScanning()
    UnidocTheme(darkTheme = true) {
        if (granted) {
            LiveCamera(viewModel, onClose, onReview, onPickFromGallery)
        } else {
            PermissionScreen(
                permanentlyDenied = askedOnce,
                onRequest = { permission.launch(Manifest.permission.CAMERA) },
                onOpenSettings = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                },
                onClose = onClose
            )
        }
    }
}

@Composable
private fun LiveCamera(viewModel: CaptureViewModel, onClose: () -> Unit, onReview: (String) -> Unit, onPickFromGallery: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptics = rememberHaptics()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val controller = remember { CameraController(context.applicationContext) }
    val surfaceRequest by controller.surfaceRequest.collectAsStateWithLifecycle()
    val currentMode by androidx.compose.runtime.rememberUpdatedState(state.mode)

    LaunchedEffect(controller) {
        val analyzer = FrameAnalyzer(
            qrMode = { currentMode == ScanMode.QR },
            onFrame = viewModel::onFrame,
            onBarcode = { viewModel.onBarcode(it.toPayload()) }
        )
        runCatching { controller.bind(owner, analyzer) }
            .onSuccess { viewModel.onCameraReady(controller.hasFlash, controller.zoomRange.endInclusive) }
            .onFailure { viewModel.onPictureFailed("Camera unavailable: ${it.message}") }
    }
    DisposableEffect(controller) { onDispose { controller.release() } }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is CaptureEffect.TakePicture -> runCatching { controller.takePicture(effect.file) }
                    .onSuccess {
                        haptics.confirm()
                        viewModel.onPictureTaken(it)
                    }
                    .onFailure { viewModel.onPictureFailed(it.message) }
                is CaptureEffect.ApplyFlash -> controller.setFlash(effect.mode)
                is CaptureEffect.FocusOn -> controller.focusOn(effect.x, effect.y, effect.rotationDegrees, viewModel::onFocusDone)
                is CaptureEffect.SetZoom -> controller.setZoom(effect.ratio)
                is CaptureEffect.OpenReview -> onReview(effect.sessionId)
                CaptureEffect.Close -> onClose()
            }
        }
    }
    LaunchedEffect(state.error) {
        state.error?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeError()
        }
    }
    LaunchedEffect(state.notice) {
        state.notice?.let {
            haptics.reject()
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeNotice()
        }
    }
    // System back = the close button (asks before throwing scanned pages away).
    androidx.activity.compose.BackHandler(enabled = state.pageCount > 0 && !state.confirmLeave) {
        viewModel.onAction(CaptureAction.Close)
    }

    CaptureScreen(
        state = state,
        onAction = { action ->
            if (action == CaptureAction.OpenGallery) onPickFromGallery() else viewModel.onAction(action)
        },
        preview = {
            surfaceRequest?.let { CameraXViewfinder(surfaceRequest = it, modifier = Modifier.matchParentSize()) }
                ?: ViewfinderPlaceholder()
        }
    )

    state.qr?.let { payload -> QrResultSheet(payload) { viewModel.onAction(CaptureAction.DismissQr) } }
    if (state.confirmLeave) {
        LeaveDialog(
            pages = state.pageCount,
            onSave = {
                viewModel.onAction(CaptureAction.DismissLeave)
                viewModel.onAction(CaptureAction.Done)
            },
            onDiscard = { viewModel.onAction(CaptureAction.DiscardAndClose) },
            onKeepScanning = { viewModel.onAction(CaptureAction.DismissLeave) }
        )
    }
}

@Composable
private fun LeaveDialog(pages: Int, onSave: () -> Unit, onDiscard: () -> Unit, onKeepScanning: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onKeepScanning,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
        containerColor = scheme.surfaceContainerHigh,
        title = { Text("Save ${if (pages == 1) "this page" else "these $pages pages"}?", style = MaterialTheme.typography.titleLarge) },
        text = {
            Text(
                "Save opens the scan to review and keep it. Discard throws the ${if (pages == 1) "page" else "pages"} away.",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant
            )
        },
        confirmButton = { TextButton(onClick = onSave) { Text("Save", color = scheme.primary) } },
        dismissButton = {
            Row {
                TextButton(onClick = onDiscard) { Text("Discard", color = scheme.error) }
                TextButton(onClick = onKeepScanning) { Text("Keep scanning") }
            }
        }
    )
}

@Composable
private fun QrResultSheet(payload: QrPayload, onDismiss: () -> Unit) {
    val context = LocalContext.current
    fun open(intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Toast.makeText(context, "No app can open this", Toast.LENGTH_SHORT).show() }
    }
    fun copy(text: String, label: String = "Copied") {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("QR", text))
        Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
    }
    val heading = when (payload.kind) {
        QrKind.URL -> "Link"
        QrKind.PHONE -> "Phone number"
        QrKind.EMAIL -> "Email"
        QrKind.SMS -> "Text message"
        QrKind.WIFI -> "Wi-Fi network"
        QrKind.GEO -> "Location"
        QrKind.CONTACT -> "Contact"
        QrKind.TEXT -> "Code found"
    }
    UnidocBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.padding(horizontal = Dimens.Gutter).padding(bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceL)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceM)) {
                IconBadge(Icons.Rounded.QrCode2)
                Text(heading, style = MaterialTheme.typography.headlineSmall)
            }
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
                    Text(payload.title, style = MaterialTheme.typography.bodyLarge)
                    payload.detail?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    payload.secret?.takeIf { it.isNotEmpty() }?.let {
                        Text(
                            "Password: $it",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceS),
                verticalArrangement = Arrangement.spacedBy(Dimens.SpaceS)
            ) {
                if (payload.kind == QrKind.WIFI && !payload.secret.isNullOrEmpty()) {
                    UnidocChip("Copy password", false, { copy(payload.secret, "Password copied") }, leadingIcon = Icons.Rounded.ContentCopy)
                } else {
                    UnidocChip("Copy", false, {
                        copy(
                            if (payload.kind == QrKind.TEXT ||
                                payload.kind == QrKind.URL
                            ) {
                                payload.raw
                            } else {
                                payload.title
                            }
                        )
                    }, leadingIcon = Icons.Rounded.ContentCopy)
                }
                UnidocChip("Share", false, {
                    open(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, payload.raw),
                            null
                        )
                    )
                }, leadingIcon = Icons.Rounded.Share)
            }
            val action: Pair<String, () -> Unit>? = when (payload.kind) {
                QrKind.URL -> payload.actionUri?.let { u -> "Open link" to { open(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } }
                QrKind.PHONE -> payload.actionUri?.let { u -> "Call" to { open(Intent(Intent.ACTION_DIAL, Uri.parse(u))) } }
                QrKind.EMAIL -> payload.actionUri?.let { u -> "Write email" to { open(Intent(Intent.ACTION_SENDTO, Uri.parse(u))) } }
                QrKind.SMS -> payload.actionUri?.let { u -> "Send message" to { open(Intent(Intent.ACTION_SENDTO, Uri.parse(u))) } }
                QrKind.GEO -> payload.actionUri?.let { u -> "Open map" to { open(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } }
                QrKind.WIFI -> "Open Wi-Fi settings" to { open(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                QrKind.CONTACT -> "Add contact" to {
                    open(
                        Intent(Intent.ACTION_INSERT, android.provider.ContactsContract.Contacts.CONTENT_URI).apply {
                            putExtra(android.provider.ContactsContract.Intents.Insert.NAME, payload.title)
                            payload.phone?.let { putExtra(android.provider.ContactsContract.Intents.Insert.PHONE, it) }
                            payload.email?.let { putExtra(android.provider.ContactsContract.Intents.Insert.EMAIL, it) }
                        }
                    )
                }
                QrKind.TEXT -> null
            }
            action?.let { (label, run) ->
                GradientButton(label, run, icon = Icons.AutoMirrored.Rounded.OpenInNew, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun PermissionScreen(permanentlyDenied: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xFF080C16)), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(Dimens.SpaceXxl), horizontalAlignment = Alignment.CenterHorizontally) {
            IconBadge(Icons.Rounded.CameraAlt, size = 72.dp, solid = true)
            Spacer(Modifier.height(Dimens.SpaceXl))
            Text("Camera access", style = MaterialTheme.typography.headlineSmall, color = Color.White)
            Spacer(Modifier.height(Dimens.SpaceS))
            Text(
                "Unidoc uses the camera only while you scan. Photos stay on your phone.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.7f),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(Dimens.SpaceXl))
            if (permanentlyDenied) {
                GradientButton("Open settings", onOpenSettings, modifier = Modifier.fillMaxWidth())
            } else {
                GradientButton("Allow camera", onRequest, modifier = Modifier.fillMaxWidth())
            }
            TextButton(onClick = onClose, modifier = Modifier.padding(top = Dimens.SpaceS)) { Text("Not now") }
        }
    }
}

/**
 * The camera screen is laid out for portrait (3:4 viewfinder, controls below) and the capture
 * orientation must not flip mid-scan: hold portrait while it is shown, then restore.
 */
@Composable
private fun PortraitWhileScanning() {
    val context = LocalContext.current
    DisposableEffect(Unit) {
        val activity = context.findActivity() ?: return@DisposableEffect onDispose { }
        val before = activity.requestedOrientation
        activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
        onDispose { activity.requestedOrientation = before }
    }
}

/** Camera is always dark: force light status/navigation icons while it is shown. */
@Composable
private fun LightSystemBarIcons() {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window ?: return@DisposableEffect onDispose { }
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, view)
        val wasLightStatus = controller.isAppearanceLightStatusBars
        val wasLightNav = controller.isAppearanceLightNavigationBars
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        onDispose {
            controller.isAppearanceLightStatusBars = wasLightStatus
            controller.isAppearanceLightNavigationBars = wasLightNav
        }
    }
}

private fun Context.findActivity(): android.app.Activity? {
    var c: Context? = this
    while (c is android.content.ContextWrapper) {
        if (c is android.app.Activity) return c
        c = c.baseContext
    }
    return null
}

private fun Context.hasCameraPermission() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
