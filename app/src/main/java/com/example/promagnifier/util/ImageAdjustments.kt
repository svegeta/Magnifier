package com.example.promagnifier.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import androidx.annotation.RequiresApi
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Alle Bildeinstellungen der Lupe: Filter + Kontrast/Helligkeit/Schärfe.
 *
 * Verarbeitungsreihenfolge (GPU und CPU identisch):
 * 1. Shader-Stufe: Schärfen (Laplace) bzw. Falschfarben/Kanten
 * 2. Matrix-Stufe: Kontrast/Helligkeit, danach die Filter-Farbmatrix
 */
data class ImageAdjustments(
    val filter: ContrastFilter = ContrastFilter.NORMAL,
    /** 1 = neutral, 0.5 … 3 */
    val contrast: Float = 1f,
    /** -100 … +100 (Werte auf der 0..255-Skala) */
    val brightness: Float = 0f,
    /** 0 = aus … 2 = stark (nur Android 13+) */
    val sharpness: Float = 0f,
) {
    val isNeutral: Boolean
        get() = filter == ContrastFilter.NORMAL && abs(contrast - 1f) < 0.01f && abs(brightness) < 0.5f && sharpness < 0.01f

    private val usesShader: Boolean
        get() = ContrastFilter.shaderSupported && (filter.needsShader || sharpness >= 0.01f)

    /** Kombinierte Matrix der Matrix-Stufe oder null, wenn neutral. */
    fun colorMatrix(): FloatArray? {
        val adjustNeutral = abs(contrast - 1f) < 0.01f && abs(brightness) < 0.5f
        if (adjustNeutral && filter.matrix == null) return null
        val m = ColorMatrix()
        if (!adjustNeutral) {
            val c = contrast
            val t = 128f * (1f - c) + brightness
            m.set(
                floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        }
        filter.matrix?.let { m.postConcat(ColorMatrix(it)) }
        return m.array
    }

    fun layerPaint(): Paint? = colorMatrix()?.let { arr -> Paint().apply { colorFilter = ColorMatrixColorFilter(arr) } }

    /** GPU-Effekt (Android 13+) für View.setRenderEffect / Compose graphicsLayer. */
    @RequiresApi(33)
    fun renderEffect(): RenderEffect? {
        val matrix = colorMatrix()
        val shaderEffect = if (usesShader) {
            val shader = RuntimeShader(AGSL).apply {
                setFloatUniform("sharpness", if (filter.needsShader) 0f else sharpness)
                setFloatUniform("mode", filter.shaderMode.code)
            }
            RenderEffect.createRuntimeShaderEffect(shader, "content")
        } else null
        return when {
            matrix != null && shaderEffect != null -> RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(matrix), shaderEffect)
            matrix != null -> RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(matrix))
            else -> shaderEffect
        }
    }

    /** Wendet alle Einstellungen auf eine Kopie des Bitmaps an (CPU, für das Speichern). */
    fun applyTo(source: Bitmap): Bitmap {
        if (isNeutral) return source
        var bmp = source
        val shaderActive = filter.needsShader || sharpness >= 0.01f
        if (shaderActive) bmp = applyShaderStageCpu(bmp)
        val matrix = colorMatrix() ?: return bmp
        val result = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        Canvas(result).drawBitmap(bmp, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) })
        if (bmp !== source) bmp.recycle()
        return result
    }

    private fun applyShaderStageCpu(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val soft = if (src.config == Bitmap.Config.ARGB_8888) src else src.copy(Bitmap.Config.ARGB_8888, false)
        val px = IntArray(w * h)
        soft.getPixels(px, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        val mode = filter.shaderMode
        val s = if (filter.needsShader) 0f else sharpness
        // Luminanz 0..1 vorberechnen
        val lum = FloatArray(w * h) { i ->
            val c = px[i]
            (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)) / 255f
        }
        fun idx(x: Int, y: Int) = y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val c = px[i]
                val a = c ushr 24
                var r: Float
                var g: Float
                var b: Float
                when (mode) {
                    ShaderMode.EDGES -> {
                        val m = sobel(lum, ::idx, x, y)
                        r = m; g = m; b = m
                    }
                    ShaderMode.FALSE_COLOR -> {
                        val l = lum[i]
                        r = jet(l, 3f); g = jet(l, 2f); b = jet(l, 1f)
                    }
                    ShaderMode.NONE -> {
                        r = ((c shr 16) and 0xFF) / 255f
                        g = ((c shr 8) and 0xFF) / 255f
                        b = (c and 0xFF) / 255f
                        if (s > 0f) {
                            val n = px[idx(x, y - 1)]; val so = px[idx(x, y + 1)]
                            val e = px[idx(x + 1, y)]; val wv = px[idx(x - 1, y)]
                            r = sharpen(r, s, n, so, e, wv, 16)
                            g = sharpen(g, s, n, so, e, wv, 8)
                            b = sharpen(b, s, n, so, e, wv, 0)
                        }
                    }
                }
                out[i] = (a shl 24) or (to255(r) shl 16) or (to255(g) shl 8) or to255(b)
            }
        }
        if (soft !== src) soft.recycle()
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun sharpen(v: Float, s: Float, n: Int, so: Int, e: Int, w: Int, shift: Int): Float {
        fun ch(c: Int) = ((c shr shift) and 0xFF) / 255f
        return (v * (1f + 4f * s) - s * (ch(n) + ch(so) + ch(e) + ch(w))).coerceIn(0f, 1f)
    }

    private inline fun sobel(lum: FloatArray, idx: (Int, Int) -> Int, x: Int, y: Int): Float {
        val tl = lum[idx(x - 1, y - 1)]; val t = lum[idx(x, y - 1)]; val tr = lum[idx(x + 1, y - 1)]
        val l = lum[idx(x - 1, y)]; val r = lum[idx(x + 1, y)]
        val bl = lum[idx(x - 1, y + 1)]; val bo = lum[idx(x, y + 1)]; val br = lum[idx(x + 1, y + 1)]
        val gx = (tr + 2f * r + br) - (tl + 2f * l + bl)
        val gy = (bl + 2f * bo + br) - (tl + 2f * t + tr)
        return (sqrt(gx * gx + gy * gy) * EDGE_GAIN).coerceIn(0f, 1f)
    }

    private fun to255(v: Float) = (v * 255f).roundToInt().coerceIn(0, 255)

    companion object {
        private const val EDGE_GAIN = 1.5f

        /** "Jet"-Farbskala: Kanal-Offset 3 = Rot, 2 = Grün, 1 = Blau. */
        fun jet(t: Float, offset: Float): Float = (1.5f - abs(4f * t - offset)).coerceIn(0f, 1f)

        private const val AGSL = """
uniform shader content;
uniform float sharpness;
uniform float mode;

float3 px(float2 p) {
    return float3(content.eval(p).rgb);
}

float lum(float2 p) {
    return dot(px(p), float3(0.299, 0.587, 0.114));
}

float3 jet(float t) {
    return float3(
        clamp(1.5 - abs(4.0 * t - 3.0), 0.0, 1.0),
        clamp(1.5 - abs(4.0 * t - 2.0), 0.0, 1.0),
        clamp(1.5 - abs(4.0 * t - 1.0), 0.0, 1.0));
}

half4 main(float2 p) {
    float4 c = float4(content.eval(p));
    float3 col = c.rgb;
    if (mode > 1.5) {
        float tl = lum(p + float2(-1.0, -1.0));
        float tt = lum(p + float2(0.0, -1.0));
        float tr = lum(p + float2(1.0, -1.0));
        float ll = lum(p + float2(-1.0, 0.0));
        float rr = lum(p + float2(1.0, 0.0));
        float bl = lum(p + float2(-1.0, 1.0));
        float bb = lum(p + float2(0.0, 1.0));
        float br = lum(p + float2(1.0, 1.0));
        float gx = (tr + 2.0 * rr + br) - (tl + 2.0 * ll + bl);
        float gy = (bl + 2.0 * bb + br) - (tl + 2.0 * tt + tr);
        float m = clamp(sqrt(gx * gx + gy * gy) * 1.5, 0.0, 1.0);
        col = float3(m, m, m);
    } else if (mode > 0.5) {
        col = jet(dot(col, float3(0.299, 0.587, 0.114)));
    } else if (sharpness > 0.0) {
        float3 n = px(p + float2(0.0, -1.0));
        float3 s = px(p + float2(0.0, 1.0));
        float3 e = px(p + float2(1.0, 0.0));
        float3 w = px(p + float2(-1.0, 0.0));
        col = clamp(col * (1.0 + 4.0 * sharpness) - sharpness * (n + s + e + w), 0.0, 1.0);
    }
    return half4(half3(col), half(c.a));
}
"""
    }
}
