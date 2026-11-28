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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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

private val ZOOM_PRESETS = listOf(0.6f, 1f, 2f, 3f, 5f, 10f, 20f)

/** Fokus-Modus, manueller Fokus-Slider und Belichtungskorrektur. */
@Composable
fun FocusExposureControls(
    state: CameraUiState,
    onAutoFocus: () -> Unit,
    onManualFocus: (Float) -> Unit,
    onExposure: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(horizontal = 16.dp)) {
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
