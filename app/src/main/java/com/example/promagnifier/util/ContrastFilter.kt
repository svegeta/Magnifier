package com.example.promagnifier.util

import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint

/**
 * Lese-/Kontrastfilter als 4x5-Farbmatrix (Android-Konvention, Offsets 0..255).
 * Wird identisch für die Live-Preview (TextureView-Layer-Paint), die Freeze-Ansicht (Compose)
 * und beim Speichern angewendet.
 */
enum class ContrastFilter(val label: String, val matrix: FloatArray?) {
    NORMAL("Normal", null),
    HIGH_CONTRAST("Kontrast S/W", grayContrast(CONTRAST, invert = false, yellow = false)),
    INVERTED("Invertiert", grayContrast(CONTRAST, invert = true, yellow = false)),
    YELLOW_ON_BLACK("Gelb/Schwarz", grayContrast(CONTRAST, invert = true, yellow = true)),
    ;

    fun layerPaint(): Paint? = matrix?.let { m -> Paint().apply { colorFilter = ColorMatrixColorFilter(m) } }
}

private const val CONTRAST = 2.2f

/**
 * Graustufen (Rec. 601) mit Kontrastverstärkung um die Mitte (128).
 * invert: dunkle Schrift wird hell. yellow: Ausgabe nur in Rot+Grün (= Gelb), Blau = 0.
 */
private fun grayContrast(c: Float, invert: Boolean, yellow: Boolean): FloatArray {
    val sign = if (invert) -1f else 1f
    val r = 0.299f * c * sign
    val g = 0.587f * c * sign
    val b = 0.114f * c * sign
    // normal:   out = c*gray + 128(1-c)
    // invert:   out = 255 - (c*gray + 128(1-c)) = -c*gray + 127 + 128c
    val offset = if (invert) 127f + 128f * c else 128f * (1f - c)
    val blueRow = if (yellow) floatArrayOf(0f, 0f, 0f, 0f, 0f) else floatArrayOf(r, g, b, 0f, offset)
    return floatArrayOf(
        r, g, b, 0f, offset,
        r, g, b, 0f, offset,
        blueRow[0], blueRow[1], blueRow[2], blueRow[3], blueRow[4],
        0f, 0f, 0f, 1f, 0f,
    )
}
