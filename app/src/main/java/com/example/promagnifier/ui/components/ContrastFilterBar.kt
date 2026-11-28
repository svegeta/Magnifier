package com.example.promagnifier.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.FilterBAndW
import androidx.compose.material.icons.filled.InvertColors
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.example.promagnifier.util.ContrastFilter

@Composable
fun ContrastFilterBar(
    selected: ContrastFilter,
    onSelect: (ContrastFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ContrastFilter.entries.forEach { filter ->
            FilterChip(
                selected = filter == selected,
                onClick = { onSelect(filter) },
                label = { Text(filter.label) },
                leadingIcon = { Icon(filter.icon(), contentDescription = null) },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = Color(0xE0202020),
                    labelColor = Color.White,
                    iconColor = Color.White,
                ),
            )
        }
    }
}

private fun ContrastFilter.icon(): ImageVector = when (this) {
    ContrastFilter.NORMAL -> Icons.Filled.Photo
    ContrastFilter.HIGH_CONTRAST -> Icons.Filled.FilterBAndW
    ContrastFilter.INVERTED -> Icons.Filled.InvertColors
    ContrastFilter.YELLOW_ON_BLACK -> Icons.Filled.Contrast
}
