package com.example.promagnifier.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.promagnifier.camera.CameraEnumerator
import com.example.promagnifier.camera.CameraLensInfo
import com.example.promagnifier.camera.CameraScanResult
import com.example.promagnifier.camera.CameraUiState
import com.example.promagnifier.camera.LensOption
import com.example.promagnifier.camera.afModeName
import com.example.promagnifier.camera.formatZoom
import com.example.promagnifier.camera.toReport

/** Hardware-Diagnose: alle vom Gerät gemeldeten Kamera-IDs, Brennweiten, Zoombereiche und Fähigkeiten. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraDebugSheet(
    scan: CameraScanResult,
    state: CameraUiState,
    showPhysicalOptions: Boolean,
    onShowPhysicalOptions: (Boolean) -> Unit,
    onTest: (LensOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("Kamera-Hardware", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(scan.deviceDescription, color = Color.LightGray, fontSize = 13.sp)
                Spacer(Modifier.padding(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val text = scan.toReport() + "\n\n" + liveReport(state)
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("ProMagnifier Kamera-Report", text))
                        Toast.makeText(context, "Report kopiert", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Kopieren")
                    }
                    OutlinedButton(onClick = {
                        val text = scan.toReport() + "\n\n" + liveReport(state)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "ProMagnifier Kamera-Report")
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(send, "Report teilen"))
                    }) {
                        Icon(Icons.Filled.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Teilen")
                    }
                }
            }

            item { LensSummaryCard(scan) }

            item { LiveStatusCard(state) }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Physische Sub-Kameras direkt binden", fontWeight = FontWeight.Bold)
                            Text(
                                "Experimentell: zeigt Linsen mit * in der Leiste, die per OutputConfiguration.setPhysicalCameraId() " +
                                    "gebunden werden. Lehnt das Gerät ab, wird automatisch auf CONTROL_ZOOM_RATIO zurückgefallen.",
                                fontSize = 12.sp, color = Color.LightGray,
                            )
                        }
                        Switch(checked = showPhysicalOptions, onCheckedChange = onShowPhysicalOptions)
                    }
                }
            }

            if (scan.errors.isNotEmpty()) {
                item {
                    Text("Fehler beim Auslesen", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                    scan.errors.forEach { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                }
            }

            item { SectionTitle("Top-Level-Kameras (getCameraIdList)") }
            items(scan.topLevel, key = { "t" + it.id }) { info ->
                val option = scan.options.firstOrNull { it.lens.id == info.id && it.selection.physicalId == null && it.zoomPreset == null }
                LensCard(info, active = state.streamingSelection?.let { it.cameraId == info.id && it.physicalId == null } == true, onTest = option?.let { { onTest(it) } })
            }

            if (scan.physical.isNotEmpty()) {
                item { SectionTitle("Physische Sub-Kameras (physicalCameraIds)") }
                items(scan.physical, key = { "p" + it.parentLogicalId + ":" + it.id }) { info ->
                    val option = scan.physicalBindingOptions.firstOrNull { it.lens.id == info.id && it.selection.cameraId == info.parentLogicalId }
                    LensCard(
                        info,
                        active = state.activePhysicalId == info.id,
                        onTest = option?.let { { onTest(it) } },
                        testLabel = "Direkt binden",
                    )
                }
            }

            item {
                SectionTitle("Linsen-Leiste")
                scan.options.forEach {
                    Text("• ${it.label}  [${it.kind}${it.zoomPreset?.let { z -> " @ " + formatZoom(z) } ?: ""}]", fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun LensSummaryCard(scan: CameraScanResult) {
    val back = scan.reachableBackLenses()
    val hidden = scan.topLevel.filter { it.isHiddenId }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(12.dp)) {
            Text("Für diese App erreichbare Rück-Linsen", fontWeight = FontWeight.Bold)
            back.forEach { Text("✓ ${it.label}", fontSize = 13.sp) }
            if (!scan.hasReachableTele) {
                Text(
                    "✗ Keine Tele-Linse freigegeben. Das Gerät meldet weder eine Tele-ID noch eine logische " +
                        "Multi-Kamera mit Tele-Sub-Kamera. Zoom über 1x ist dann reiner Digitalzoom der Hauptkamera. " +
                        "(Samsung schaltet die Teles teils nur für eigene oder freigegebene Apps frei.)",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                "Versteckte IDs (0–${CameraEnumerator.HIDDEN_ID_PROBE_COUNT - 1} geprüft): " +
                    hidden.joinToString { "${it.id} (${it.label})" }.ifEmpty { "keine gefunden" },
                fontSize = 12.sp, color = Color.LightGray,
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun LiveStatusCard(state: CameraUiState) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(12.dp)) {
            Text("Live-Status", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            liveRows(state).forEach { (k, v) -> InfoRow(k, v) }
        }
    }
}

private fun liveRows(state: CameraUiState): List<Pair<String, String>> = listOf(
    "Geöffnet" to (state.streamingSelection?.let { "ID ${it.cameraId}" + (it.physicalId?.let { p -> " → phys. $p" } ?: "") } ?: "– (nicht aktiv)"),
    "Linse" to (state.lens?.label ?: "–"),
    "Aktive phys. ID" to (state.activePhysicalId ?: "– (nicht gemeldet)"),
    "Brennweite (live)" to (state.reportedFocalLength?.let { "%.2f mm".format(it) } ?: "–"),
    "Fokus (live)" to (state.reportedFocusDiopters?.let { "%.2f dpt".format(it) + if (it > 0f) " ≈ %.1f cm".format(100f / it) else " (∞)" } ?: "–"),
    "Zoom" to "${formatZoom(state.zoom)} (Bereich ${formatZoom(state.zoomRange.start)}–${formatZoom(state.zoomRange.endInclusive)})",
    "Preview" to (state.previewSize?.toString() ?: "–"),
    "Standbild-Stream" to if (state.stillCaptureAvailable) "JPEG aktiv" else "nein (Freeze nutzt Preview)",
    "Torch" to if (state.torchAvailable) (if (state.torchOn) "an" else "aus") else "nicht verfügbar",
    "Fehler" to (state.error ?: "–"),
)

private fun liveReport(state: CameraUiState): String =
    "=== Live-Status ===\n" + liveRows(state).joinToString("\n") { (k, v) -> "$k: $v" }

@Composable
private fun LensCard(info: CameraLensInfo, active: Boolean, onTest: (() -> Unit)?, testLabel: String = "Öffnen") {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(info.label, fontWeight = FontWeight.Bold)
                    Text(
                        if (info.isPhysicalSubCamera) "Physische ID ${info.id} (in logischer ID ${info.parentLogicalId})" else "Kamera-ID ${info.id}",
                        color = Color.LightGray, fontSize = 12.sp,
                    )
                }
                if (onTest != null) TextButton(onClick = onTest) { Text(testLabel) }
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            lensRows(info).forEach { (k, v) -> InfoRow(k, v) }
        }
    }
}

private fun lensRows(info: CameraLensInfo): List<Pair<String, String>> = listOf(
    "Facing" to info.facing.name,
    "Typ" to "${info.type}${if (info.isMacroCapable) " · Makro" else ""}${info.relativeZoom?.let { " · " + formatZoom(it) } ?: ""}",
    "Brennweite" to info.focalLengths.joinToString { "%.2f".format(it) }.ifEmpty { "?" } + " mm",
    "KB-äquivalent" to (info.equivalentFocalLength?.let { "%.1f mm".format(it) } ?: "?"),
    "Sichtfeld (diag.)" to (info.diagonalFovDegrees?.let { "%.1f°".format(it) } ?: "?"),
    "Sensorgröße" to (info.sensorPhysicalSize?.let { "%.2f × %.2f mm".format(it.width, it.height) } ?: "?"),
    "Pixel-Array" to (info.pixelArraySize?.toString() ?: "?"),
    "Naheinstellgr." to (info.minFocusDistanceDiopters?.let { d ->
        if (d <= 0f) "Fixfokus" else "%.2f dpt ≈ %.1f cm".format(d, 100f / d)
    } ?: "?") + (info.focusCalibration?.let { " ($it)" } ?: ""),
    "Hyperfokal" to (info.hyperfocalDistanceDiopters?.let { "%.2f dpt".format(it) } ?: "?"),
    "Zoom-Ratio" to (info.zoomRatioRange?.let { "${formatZoom(it.start)} – ${formatZoom(it.endInclusive)}" } ?: "n/a"),
    "Max. Digitalzoom" to "%.1fx".format(info.maxDigitalZoom),
    "Logisch (Multi)" to if (info.isLogicalMultiCamera) "ja → ${info.physicalCameraIds.joinToString()}" else "nein",
    "Blitz/Torch" to if (info.flashAvailable) "ja" else "nein",
    "OIS" to if (info.oisAvailable) "ja" else "nein",
    "HW-Level" to info.hardwareLevel,
    "Sensor-Orient." to "${info.sensorOrientation}°",
    "AF-Modi" to info.afModes.joinToString { afModeName(it) }.ifEmpty { "–" },
    "AF/AE-Regionen" to "${info.maxAfRegions} / ${info.maxAeRegions}",
    "Belichtungskorr." to (info.aeCompensationRange?.let { "$it × %.2f EV".format(info.aeCompensationStep) } ?: "–"),
    "Max. JPEG" to (info.maxJpegSize?.toString() ?: "?"),
    "Preview-Größen" to "${info.previewSizes.size}",
    "Capabilities" to info.capabilities.joinToString(", "),
)

@Composable
private fun InfoRow(key: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(key, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.width(120.dp))
        Text(value, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.weight(1f))
    }
}
