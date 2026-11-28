package com.example.promagnifier.util

import android.os.Build

/** Art der Bildverarbeitung jenseits der reinen Farbmatrix (benötigt Shader, API 33+). */
enum class ShaderMode(val code: Float) { NONE(0f), FALSE_COLOR(1f), EDGES(2f) }

/**
 * Lese-/Kontrastfilter. Farbfilter sind 4x5-Farbmatrizen (Android-Konvention, Offsets 0..255) und
 * laufen auf allen Geräten. Falschfarben und Kanten brauchen einen AGSL-Shader (Android 13+).
 * Dieselbe Definition wird für Live-Preview, Freeze-Ansicht und beim Speichern verwendet.
 */
enum class ContrastFilter(
    val label: String,
    val matrix: FloatArray?,
    val shaderMode: ShaderMode = ShaderMode.NONE,
    val hint: String = "",
) {
    NORMAL("Normal", null),
    HIGH_CONTRAST("Kontrast S/W", grayContrast(CONTRAST, invert = false), hint = "Text auf Papier"),
    INVERTED("Invertiert", grayContrast(CONTRAST, invert = true), hint = "Weiß auf Schwarz"),
    YELLOW_ON_BLACK("Gelb/Schwarz", tinted(CONTRAST, r = 1f, g = 1f, b = 0f, bg = floatArrayOf(0f, 0f, 0f)), hint = "hoher Lesekontrast"),
    WHITE_ON_BLUE("Weiß/Blau", tinted(CONTRAST, r = 1f, g = 1f, b = 1f, bg = floatArrayOf(0f, 0f, 110f)), hint = "blendarm"),
    GREEN_ON_BLACK("Grün/Schwarz", tinted(CONTRAST, r = 0f, g = 1f, b = 0f, bg = floatArrayOf(0f, 0f, 0f)), hint = "blendarm"),
    RED_CHANNEL("Rotkanal", channel(0), hint = "Stempel, Leiterbahnen"),
    GREEN_CHANNEL("Grünkanal", channel(1), hint = "Schärfste Details"),
    BLUE_CHANNEL("Blaukanal", channel(2), hint = "Vergilbte Schrift"),
    FALSE_COLOR("Falschfarben", null, ShaderMode.FALSE_COLOR, hint = "kleinste Helligkeitsunterschiede"),
    EDGES("Kanten", null, ShaderMode.EDGES, hint = "Kratzer, Gravuren, Prägungen"),
    ;

    val needsShader: Boolean get() = shaderMode != ShaderMode.NONE

    companion object {
        val shaderSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        /** Filter, die auf diesem Gerät verfügbar sind. */
        val available: List<ContrastFilter> get() = entries.filter { !it.needsShader || shaderSupported }
    }
}

private const val CONTRAST = 2.2f

/** Graustufen (Rec. 601) mit Kontrastverstärkung um die Mitte (128), optional invertiert. */
private fun grayContrast(c: Float, invert: Boolean): FloatArray {
    val sign = if (invert) -1f else 1f
    val r = 0.299f * c * sign
    val g = 0.587f * c * sign
    val b = 0.114f * c * sign
    // normal: out = c*gray + 128(1-c);  invertiert: out = -c*gray + 127 + 128c
    val offset = if (invert) 127f + 128f * c else 128f * (1f - c)
    return floatArrayOf(
        r, g, b, 0f, offset,
        r, g, b, 0f, offset,
        r, g, b, 0f, offset,
        0f, 0f, 0f, 1f, 0f,
    )
}

/**
 * Invertierte, kontrastverstärkte Graustufe v (dunkle Schrift -> hell) und Einfärbung:
 * out = bg + v * (Textfarbe - bg/255). Ergebnis: Schrift in Textfarbe, Hintergrund in bg.
 */
private fun tinted(c: Float, r: Float, g: Float, b: Float, bg: FloatArray): FloatArray {
    val k0 = -0.299f * c
    val k1 = -0.587f * c
    val k2 = -0.114f * c
    val off = 127f + 128f * c
    fun row(color: Float, base: Float): FloatArray {
        val scale = color - base / 255f
        return floatArrayOf(k0 * scale, k1 * scale, k2 * scale, 0f, off * scale + base)
    }
    return row(r, bg[0]) + row(g, bg[1]) + row(b, bg[2]) + floatArrayOf(0f, 0f, 0f, 1f, 0f)
}

/** Zeigt einen einzelnen Farbkanal als Graustufe. */
private fun channel(index: Int): FloatArray {
    val row = FloatArray(5).also { it[index] = 1f }
    return row + row + row + floatArrayOf(0f, 0f, 0f, 1f, 0f)
}
