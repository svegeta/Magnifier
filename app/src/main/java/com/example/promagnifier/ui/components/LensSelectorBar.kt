package com.example.promagnifier.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.promagnifier.camera.LensOption
import com.example.promagnifier.camera.LensOptionKind
import com.example.promagnifier.camera.LensType
import kotlin.math.roundToInt

/** Pill-Buttons für alle erkannten Linsen (Rückkameras, Zoom-Linsen der logischen Kamera, Front). */
@Composable
fun LensSelectorBar(
    options: List<LensOption>,
    activeKey: String?,
    onSelect: (LensOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(options, key = { it.key }) { option ->
            val selected = option.key == activeKey
            val kind = when {
                option.kind == LensOptionKind.PHYSICAL_BINDING -> "direkt ${option.lens.id}"
                option.lens.type == LensType.ULTRA_WIDE -> "Weitwinkel"
                option.lens.type == LensType.MAIN -> "Haupt"
                option.lens.type == LensType.TELE -> "Tele"
                else -> "ID ${option.lens.id}"
            }
            // Naheinstellgrenze direkt an der Pill: entscheidend für die Lupe.
            val subtitle = option.lens.minFocusDistanceCm?.let { "$kind · ab ${it.roundToInt()} cm" } ?: kind
            Surface(
                onClick = { onSelect(option) },
                shape = RoundedCornerShape(50),
                color = if (selected) MaterialTheme.colorScheme.primary else Color(0xE0202020),
                contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
                border = if (option.kind == LensOptionKind.PHYSICAL_BINDING) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
                modifier = Modifier
                    .heightIn(min = 52.dp)
                    .semantics { contentDescription = option.label + if (selected) ", aktiv" else "" },
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(option.shortLabel, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(subtitle, fontSize = 11.sp)
                }
            }
        }
    }
}
