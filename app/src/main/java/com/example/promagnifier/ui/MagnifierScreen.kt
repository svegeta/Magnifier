package com.example.promagnifier.ui

import android.graphics.SurfaceTexture
import android.os.Build
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.promagnifier.MagnifierViewModel
import com.example.promagnifier.camera.CameraLensInfo
import com.example.promagnifier.camera.CameraScanResult
import com.example.promagnifier.camera.CameraUiState
import com.example.promagnifier.camera.LensFacing
import com.example.promagnifier.camera.LensType
import com.example.promagnifier.camera.LensOption
import com.example.promagnifier.camera.LensOptionKind
import com.example.promagnifier.camera.MagnifierCameraController
import com.example.promagnifier.camera.formatZoom
import com.example.promagnifier.ui.components.ContrastFilterBar
import com.example.promagnifier.ui.components.FocusExposureControls
import com.example.promagnifier.ui.components.ImageAdjustControls
import com.example.promagnifier.ui.components.LensSelectorBar
import com.example.promagnifier.ui.components.ZoomControls
import com.example.promagnifier.ui.theme.ControlBackground
import com.example.promagnifier.util.ImageAdjustments
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun MagnifierScreen(vm: MagnifierViewModel) {
    val controller = vm.controller
    val state by controller.state.collectAsStateWithLifecycle()
    val adjustments by vm.adjustments.collectAsStateWithLifecycle()
    val frozen by vm.frozen.collectAsStateWithLifecycle()
    val selectedKey by vm.selectedKey.collectAsStateWithLifecycle()
    val showPhysical by vm.showPhysicalOptions.collectAsStateWithLifecycle()

    var showDebug by rememberSaveable { mutableStateOf(false) }
    var showTune by rememberSaveable { mutableStateOf(false) }
    var textureView by remember { mutableStateOf<MagnifierTextureView?>(null) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusSerial by remember { mutableIntStateOf(0) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(state.messageSerial) {
        state.message?.let {
            controller.clearMessage()
            snackbar.showSnackbar(it)
        }
    }
    LaunchedEffect(Unit) {
        vm.events.collect { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    }

    val options = remember(showPhysical) {
        if (showPhysical) vm.scan.options + vm.scan.physicalBindingOptions else vm.scan.options
    }
    val activeKey = activeOptionKey(options, selectedKey, state)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // ---------------- Live-Preview + Gesten ----------------
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = onTap@{ pos ->
                            val tv = textureView ?: return@onTap
                            if (!controller.state.value.tapFocusAvailable) return@onTap
                            val (nx, ny) = tv.toNormalized(pos.x, pos.y)
                            controller.tapToFocus(nx, ny)
                            focusPoint = pos
                            focusSerial++
                        },
                        onDoubleTap = { controller.setZoom(1f) },
                    )
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (zoom != 1f) controller.zoomBy(zoom)
                    }
                },
        ) {
            CameraPreview(
                controller = controller,
                state = state,
                adjustments = adjustments,
                onViewCreated = { textureView = it },
            )
            FocusRing(focusPoint, focusSerial)
        }

        if (!state.isStreaming) {
            Text(
                state.error ?: "Kamera wird gestartet…",
                color = if (state.error != null) MaterialTheme.colorScheme.error else Color.LightGray,
                textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).padding(32.dp),
            )
        }

        // ---------------- Top-Bar ----------------
        TopBar(
            state = state,
            scan = vm.scan,
            showTune = showTune,
            onToggleTune = { showTune = !showTune },
            onInfo = { showDebug = true },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // ---------------- Bedienelemente unten ----------------
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(ControlBackground)
                .navigationBarsPadding()
                .padding(top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SnackbarHost(snackbar, modifier = Modifier.align(Alignment.CenterHorizontally))
            if (showTune) {
                FocusExposureControls(
                    state = state,
                    onAutoFocus = controller::resetAutoFocus,
                    onManualFocus = controller::setManualFocus,
                    onExposure = controller::setExposureIndex,
                    onStabilization = controller::setStabilization,
                )
                ImageAdjustControls(
                    adjustments = adjustments,
                    onContrast = vm::setContrast,
                    onBrightness = vm::setBrightness,
                    onSharpness = vm::setSharpness,
                    onReset = vm::resetAdjustments,
                )
            }
            ZoomControls(state = state, onZoom = controller::setZoom)
            ContrastFilterBar(selected = adjustments.filter, onSelect = vm::setFilter)
            LensSelectorBar(options = options, activeKey = activeKey, onSelect = vm::selectOption)
            ActionRow(
                state = state,
                onSave = { vm.saveLive(textureView?.captureUpright()) },
                onFreeze = { vm.freeze(textureView?.captureUpright()) },
                onTorch = { controller.setTorch(!state.torchOn) },
            )
        }

        frozen?.let { frame ->
            FrozenImageViewer(
                frame = frame,
                adjustments = adjustments,
                onFilter = vm::setFilter,
                onClose = vm::unfreeze,
                onSave = vm::saveFrozen,
            )
        }

        if (showDebug) {
            CameraDebugSheet(
                scan = vm.scan,
                state = state,
                showPhysicalOptions = showPhysical,
                onShowPhysicalOptions = vm::setShowPhysicalOptions,
                onTest = vm::selectOption,
                onDismiss = { showDebug = false },
            )
        }
    }
}

/**
 * Welche Pill hervorgehoben wird. Bei der logischen Kamera folgt die Markierung dem Zoom
 * (wie in der System-Kamera): 3x-Zoom markiert z. B. "Tele 1 (3x) · über Zoom".
 */
private fun activeOptionKey(options: List<LensOption>, selectedKey: String?, state: CameraUiState): String? {
    val selection = state.selection ?: return selectedKey
    val selected = options.firstOrNull { it.key == selectedKey }
    if (selected != null && selected.selection == selection && selected.kind == LensOptionKind.PHYSICAL_BINDING) return selected.key
    val sameCamera = options.filter {
        it.selection == selection && (it.kind == LensOptionKind.LOGICAL_ZOOM || it.kind == LensOptionKind.DIRECT)
    }
    if (sameCamera.size > 1) {
        val withPreset = sameCamera.map { it to (it.zoomPreset ?: 1f) }.sortedBy { it.second }
        return (withPreset.lastOrNull { state.zoom >= it.second - 0.05f } ?: withPreset.first()).first.key
    }
    return sameCamera.firstOrNull()?.key ?: selectedKey
}

@Composable
private fun CameraPreview(
    controller: MagnifierCameraController,
    state: CameraUiState,
    adjustments: ImageAdjustments,
    onViewCreated: (MagnifierTextureView) -> Unit,
) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            MagnifierTextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        controller.setDisplayRotation(rotationDegrees(displayRotation))
                        controller.attachSurface(st)
                        updateTransform()
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                        updateTransform()
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        controller.detachSurface(st)
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
                onViewCreated(this)
            }
        },
        update = { view ->
            view.previewSize = state.previewSize
            view.extraScale = if (state.hardwareZoomMax > 0f) (state.zoom / state.zoom.coerceAtMost(state.hardwareZoomMax)).coerceAtLeast(1f) else 1f
            if (view.appliedAdjustments != adjustments) {
                view.appliedAdjustments = adjustments
                if (Build.VERSION.SDK_INT >= 33) {
                    view.setLayerPaint(null)
                    view.setRenderEffect(adjustments.renderEffect())
                } else {
                    view.setLayerPaint(adjustments.layerPaint())
                }
            }
            controller.setDisplayRotation(rotationDegrees(view.displayRotation))
        },
    )
}

private fun rotationDegrees(rotation: Int) = when (rotation) {
    Surface.ROTATION_90 -> 90
    Surface.ROTATION_180 -> 180
    Surface.ROTATION_270 -> 270
    else -> 0
}

@Composable
private fun FocusRing(point: Offset?, serial: Int) {
    if (point == null) return
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(serial) {
        alpha.snapTo(1f)
        alpha.animateTo(0f, tween(durationMillis = 1500, delayMillis = 700))
    }
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        if (alpha.value > 0f) {
            drawCircle(color.copy(alpha = alpha.value), radius = 44.dp.toPx(), center = point, style = Stroke(width = 3.dp.toPx()))
            drawCircle(color.copy(alpha = alpha.value), radius = 4.dp.toPx(), center = point)
        }
    }
}

@Composable
private fun TopBar(
    state: CameraUiState,
    scan: CameraScanResult,
    showTune: Boolean,
    onToggleTune: () -> Unit,
    onInfo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(ControlBackground)
            .statusBarsPadding()
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(state.lens?.label ?: "ProMagnifier", fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1)
            val details = buildList {
                state.streamingSelection?.let { add("ID ${it.cameraId}" + (it.physicalId?.let { p -> "→$p" } ?: "")) }
                state.activePhysicalId?.let { add("aktiv: ${scan.labelFor(it)?.substringBefore(" · ") ?: "ID $it"}") }
                add(formatZoom(state.zoom))
                state.reportedFocusDiopters?.takeIf { it > 0f }?.let { add("Fokus %.0f cm".format(100f / it)) }
            }
            Text(details.joinToString(" · "), color = Color.LightGray, fontSize = 12.sp, maxLines = 1)
            lensHint(state, scan)?.let { hint ->
                Text(hint, color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, maxLines = 2)
            }
        }
        IconToggleButton(checked = showTune, onCheckedChange = { onToggleTune() }) {
            Icon(
                Icons.Filled.Tune,
                contentDescription = "Fokus & Belichtung",
                tint = if (showTune) MaterialTheme.colorScheme.primary else Color.White,
            )
        }
        IconButton(onClick = onInfo) {
            Icon(Icons.Filled.Info, contentDescription = "Kamera-Diagnose", tint = Color.White)
        }
    }
}

/** Hinweis, was optisch passiert: echte Tele-Linse aktiv oder nur Digitalzoom. */
private fun lensHint(state: CameraUiState, scan: CameraScanResult): String? {
    val lens = state.lens ?: return null
    if (lens.facing != LensFacing.BACK || !state.isStreaming) return null
    fun short(l: CameraLensInfo) = l.label.substringBefore(" · ")
    val extra = if (state.hardwareZoomMax > 0f && state.zoom > state.hardwareZoomMax + 0.01f) {
        " + Lupenzoom ${formatZoom(state.zoom / state.hardwareZoomMax)}"
    } else ""
    val active = state.activePhysicalId?.let { scan.find(it) }

    // Logische Multi-Kamera (z. B. Samsung ID 0): Welche Linse wäre für diesen Zoom ideal,
    // und welche nutzt das Gerät tatsächlich? Samsung bleibt unterhalb der Naheinstellgrenze
    // (oder bei wenig Licht) auf der kürzeren Linse und zoomt digital.
    if (lens.isLogicalMultiCamera && active != null) {
        val hwZoom = state.zoom.coerceAtMost(state.hardwareZoomMax)
        val ideal = scan.physical
            .filter { it.parentLogicalId == lens.id && it.facing == LensFacing.BACK && it.relativeZoom != null }
            .filter { (it.relativeZoom ?: 0f) <= hwZoom + 0.05f }
            .maxByOrNull { it.relativeZoom ?: 0f }
        if (ideal != null && ideal.id != active.id && (ideal.relativeZoom ?: 0f) > (active.relativeZoom ?: 0f)) {
            val cm = ideal.minFocusDistanceCm
            val need = if (cm != null) "braucht mind. ${cm.roundToInt()} cm Abstand (und genug Licht)" else "ist gerade nicht aktiv"
            return "${short(ideal)} $need – aktiv: ${short(active)} + Digitalzoom$extra"
        }
        return "Optisch: ${short(active)}$extra"
    }
    return when {
        active?.type == LensType.TELE -> "Optisch: ${short(active)}$extra"
        lens.type == LensType.TELE -> "Optisch: ${short(lens)}$extra"
        // Ohne ACTIVE_PHYSICAL_ID: deutlich längere gemeldete Brennweite = Gerät hat intern auf Tele umgeschaltet.
        (state.reportedFocalLength ?: 0f) > (lens.primaryFocalLength ?: Float.MAX_VALUE) * 1.5f ->
            "Optisch: Tele aktiv (%.1f mm)".format(state.reportedFocalLength) + extra
        state.zoom >= 2f && !scan.hasReachableTele ->
            "Digitalzoom – das Gerät gibt die Tele-Linsen für diese App nicht frei"
        state.zoom >= 2f && !lens.isLogicalMultiCamera ->
            "Digitalzoom auf ${short(lens)} – für optischen Zoom eine Tele-Pill wählen"
        extra.isNotEmpty() -> extra.removePrefix(" + ")
        else -> null
    }
}

@Composable
private fun ActionRow(
    state: CameraUiState,
    onSave: () -> Unit,
    onFreeze: () -> Unit,
    onTorch: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            FilledTonalIconButton(onClick = onSave, enabled = state.isStreaming, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Filled.SaveAlt, contentDescription = "Foto speichern")
            }
            Text("Speichern", fontSize = 11.sp, color = Color.LightGray)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            FilledIconButton(
                onClick = onFreeze,
                enabled = state.isStreaming,
                shape = CircleShape,
                modifier = Modifier.size(80.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(Icons.Filled.AcUnit, contentDescription = "Bild einfrieren", modifier = Modifier.size(40.dp))
            }
            Spacer(Modifier.height(2.dp))
            Text("Einfrieren", fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            FilledTonalIconButton(
                onClick = onTorch,
                enabled = state.torchAvailable && state.isStreaming,
                modifier = Modifier.size(56.dp),
                colors = if (state.torchOn) IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) else IconButtonDefaults.filledTonalIconButtonColors(),
            ) {
                Icon(
                    if (state.torchOn) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff,
                    contentDescription = if (state.torchOn) "Licht aus" else "Licht an",
                )
            }
            Text(if (state.torchAvailable) "Licht" else "Kein Licht", fontSize = 11.sp, color = Color.LightGray)
        }
    }
}
