package com.example.promagnifier.ui

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import android.os.Build
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.promagnifier.FrozenFrame
import com.example.promagnifier.ui.components.ContrastFilterBar
import com.example.promagnifier.ui.theme.ControlBackground
import com.example.promagnifier.util.ContrastFilter
import com.example.promagnifier.util.ImageAdjustments

/** Eingefrorenes Bild mit Pan & Zoom (Pinch, Doppeltipp), Filtern und Speichern. */
@Composable
fun FrozenImageViewer(
    frame: FrozenFrame,
    adjustments: ImageAdjustments,
    onFilter: (ContrastFilter) -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
) {
    var scale by remember(frame.token) { mutableFloatStateOf(frame.initialScale.coerceIn(1f, 20f)) }
    var offset by remember(frame.token) { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    fun clamp(o: Offset, s: Float): Offset {
        val maxX = (size.width * (s - 1f)) / 2f
        val maxY = (size.height * (s - 1f)) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { size = it }
            .pointerInput(frame.token) {
                detectTapGestures(onDoubleTap = { tap ->
                    if (scale > 1.05f) {
                        scale = 1f; offset = Offset.Zero
                    } else {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val newScale = 3f
                        offset = clamp((center - tap) * (newScale - 1f), newScale)
                        scale = newScale
                    }
                })
            }
            .pointerInput(frame.token) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val newScale = (scale * zoom).coerceIn(1f, 20f)
                    val actualZoom = newScale / scale
                    val c = centroid - Offset(size.width / 2f, size.height / 2f)
                    // Punkt unter den Fingern bleibt fix: o' = o*z + c*(1-z) + pan
                    offset = clamp(offset * actualZoom + c * (1f - actualZoom) + pan, newScale)
                    scale = newScale
                }
            },
    ) {
        frame.bitmap?.let { bmp ->
            val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
            val effect = remember(adjustments) {
                if (Build.VERSION.SDK_INT >= 33) adjustments.renderEffect()?.asComposeRenderEffect() else null
            }
            Image(
                bitmap = imageBitmap,
                contentDescription = "Eingefrorenes Bild",
                contentScale = ContentScale.Fit,
                // Android 13+: kompletter GPU-Effekt (inkl. Schärfe/Kanten), sonst nur die Farbmatrix.
                colorFilter = if (Build.VERSION.SDK_INT >= 33) null else adjustments.colorMatrix()?.let { ColorFilter.colorMatrix(ColorMatrix(it)) },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (Build.VERSION.SDK_INT >= 33) renderEffect = effect
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        }

        // Top-Leiste
        Row(
            Modifier
                .fillMaxWidth()
                .background(ControlBackground)
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Live")
            }
            Spacer(Modifier.weight(1f))
            when {
                frame.loadingFullResolution -> {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Volle Auflösung lädt…", style = MaterialTheme.typography.bodySmall)
                }
                frame.fullResolution && frame.bitmap != null ->
                    Text("${frame.bitmap.width} × ${frame.bitmap.height}", style = MaterialTheme.typography.bodySmall)
                else -> Text("Vorschau-Auflösung", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.width(12.dp))
            Text("${"%.1f".format(scale)}x", color = MaterialTheme.colorScheme.primary)
        }

        // Unten: Filter + Speichern
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(ControlBackground)
                .navigationBarsPadding()
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ContrastFilterBar(selected = adjustments.filter, onSelect = onFilter)
            Button(onClick = onSave, enabled = frame.bitmap != null, modifier = Modifier.height(52.dp)) {
                Icon(Icons.Filled.SaveAlt, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("In Galerie speichern")
            }
        }
    }
}
