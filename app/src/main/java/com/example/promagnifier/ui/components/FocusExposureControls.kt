package com.example.promagnifier.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Exposure
import androidx.compose.material.icons.filled.FilterCenterFocus
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.promagnifier.camera.CameraUiState
import com.example.promagnifier.camera.FocusMode
import com.example.promagnifier.camera.formatZoom
import com.example.promagnifier.util.ContrastFilter
import com.example.promagnifier.util.ImageAdjustments
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.roundToInt

/** Zoom-Schnellwahl + stufenloser (logarithmischer) Zoom-Slider. */
@Composable
fun ZoomControls(
    state: CameraUiState,
    onZoom: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val range = state.zoomRange
    val presets = ZOOM_PRESETS.filter { it >= range.start - 0.01f && it <= range.endInclusive + 0.01f }
    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            presets.forEach { p ->
                val active = kotlin.math.abs(state.zoom - p) < 0.05f
                Surface(
                    onClick = { onZoom(p.coerceIn(range)) },
                    shape = RoundedCornerShape(50),
                    color = if (active) MaterialTheme.colorScheme.primary else Color(0xE0202020),
                    contentColor = if (active) MaterialTheme.colorScheme.onPrimary else Color.White,
                ) {
                    Text(formatZoom(p), modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), fontWeight = FontWeight.Bold)
                }
            }
        }
        if (range.endInclusive > range.start) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(formatZoom(state.zoom), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, modifier = Modifier.width(56.dp))
                val minL = ln(range.start)
                val maxL = ln(range.endInclusive)
                Slider(
                    value = ((ln(state.zoom.coerceIn(range)) - minL) / (maxL - minL)).coerceIn(0f, 1f),
                    onValueChange = { t -> onZoom(exp(minL + t * (maxL - minL)).coerceIn(range)) },
                    modifier = Modifier.weight(1f),
                )
                Text(formatZoom(range.endInclusive), color = Color.LightGray, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

private val ZOOM_PRESETS = listOf(0.6f, 1f, 2f, 3f, 5f, 10f, 20f, 30f)

/** Fokus-Modus, manueller Fokus-Slider und Belichtungskorrektur. */
@Composable
fun FocusExposureControls(
    state: CameraUiState,
    onAutoFocus: () -> Unit,
    onManualFocus: (Float) -> Unit,
    onExposure: (Int) -> Unit,
    onStabilization: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Vibration, contentDescription = null, tint = Color.White)
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text("Stabilisierung", color = Color.White)
                Text(state.stabilizationInfo, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
            }
            Switch(
                checked = state.stabilizationEnabled,
                onCheckedChange = onStabilization,
                enabled = state.stabilizationAvailable,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.focusMode != FocusMode.MANUAL,
                onClick = onAutoFocus,
                label = { Text(if (state.focusMode == FocusMode.TAP) "AF (Punkt)" else "Autofokus") },
                leadingIcon = { Icon(Icons.Filled.CenterFocusStrong, null) },
            )
            if (state.manualFocusAvailable) {
                FilterChip(
                    selected = state.focusMode == FocusMode.MANUAL,
                    onClick = { onManualFocus(if (state.focusMode == FocusMode.MANUAL) state.manualFocusDiopters else state.reportedFocusDiopters ?: (state.minFocusDiopters / 2f)) },
                    label = { Text("Manuell") },
                    leadingIcon = { Icon(Icons.Filled.FilterCenterFocus, null) },
                )
            } else {
                Text("Kein manueller Fokus", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (state.manualFocusAvailable && state.focusMode == FocusMode.MANUAL) {
            val max = state.minFocusDiopters
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("∞", color = Color.White, modifier = Modifier.width(24.dp))
                Slider(
                    value = state.manualFocusDiopters.coerceIn(0f, max),
                    onValueChange = onManualFocus,
                    valueRange = 0f..max,
                    modifier = Modifier.weight(1f),
                )
                Text(distanceLabel(state.manualFocusDiopters), color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(72.dp).padding(start = 8.dp))
            }
        }
        val range = state.exposureRange
        if (range.last > range.first) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Exposure, contentDescription = "Belichtung", tint = Color.White, modifier = Modifier.width(24.dp))
                Slider(
                    value = state.exposureIndex.toFloat(),
                    onValueChange = { onExposure(it.roundToInt()) },
                    valueRange = range.first.toFloat()..range.last.toFloat(),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "%+.1f EV".format(state.exposureIndex * state.exposureStep),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.width(72.dp).padding(start = 8.dp),
                )
                if (state.exposureIndex != 0) {
                    TextButton(onClick = { onExposure(0) }) { Text("0") }
                }
            }
        }
    }
}

private fun distanceLabel(diopters: Float): String = when {
    diopters <= 0.01f -> "∞"
    else -> {
        val cm = 100f / diopters
        if (cm >= 100f) "%.1f m".format(cm / 100f) else "%.0f cm".format(cm)
    }
}

/** Kontrast, Helligkeit und (ab Android 13) Schärfe – wirkt live, im Freeze-Bild und beim Speichern. */
@Composable
fun ImageAdjustControls(
    adjustments: ImageAdjustments,
    onContrast: (Float) -> Unit,
    onBrightness: (Float) -> Unit,
    onSharpness: (Float) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(horizontal = 16.dp)) {
        AdjustSlider("Kontrast", adjustments.contrast, 0.5f..3f, "%.1fx".format(adjustments.contrast), onContrast)
        AdjustSlider("Helligkeit", adjustments.brightness, -100f..100f, "%+.0f".format(adjustments.brightness), onBrightness)
        if (ContrastFilter.shaderSupported) {
            AdjustSlider("Schärfe", adjustments.sharpness, 0f..2f, "%.1f".format(adjustments.sharpness), onSharpness)
        }
        if (!adjustments.isNeutral || adjustments.filter != ContrastFilter.NORMAL) {
            TextButton(onClick = onReset) { Text("Regler zurücksetzen") }
        }
    }
}

@Composable
private fun AdjustSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(72.dp))
        Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f))
        Text(valueText, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(56.dp).padding(start = 8.dp))
    }
}
