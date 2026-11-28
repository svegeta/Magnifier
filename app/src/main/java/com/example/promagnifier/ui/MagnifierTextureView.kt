package com.example.promagnifier.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.util.Size
import android.view.Surface
import android.view.TextureView
import kotlin.math.max

/**
 * TextureView mit Center-Crop-Transformation für die Camera2-Preview.
 * Die Live-Farbfilter laufen über [setLayerPaint] (ColorMatrixColorFilter) direkt auf der GPU.
 */
class MagnifierTextureView(context: Context) : TextureView(context) {

    var previewSize: Size? = null
        set(value) {
            if (field != value) {
                field = value
                updateTransform()
            }
        }

    /** Zusätzlicher Lupenzoom über das Hardware-Maximum hinaus (reine Ansichtsskalierung). */
    var extraScale: Float = 1f
        set(value) {
            if (field != value) {
                field = value
                updateTransform()
            }
        }

    /** Zuletzt angewendete Bildeinstellungen (vermeidet unnötiges Neuanlegen der Shader). */
    var appliedAdjustments: Any? = null

    val displayRotation: Int
        get() = display?.rotation ?: Surface.ROTATION_0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateTransform()
    }

    fun updateTransform() {
        val ps = previewSize ?: return
        if (width == 0 || height == 0) return
        val vw = width.toFloat()
        val vh = height.toFloat()
        val cx = vw / 2f
        val cy = vh / 2f
        val rotation = displayRotation
        val m = Matrix()
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            val viewRect = RectF(0f, 0f, vw, vh)
            val bufferRect = RectF(0f, 0f, ps.height.toFloat(), ps.width.toFloat())
            bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY())
            m.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = max(vh / ps.height, vw / ps.width)
            m.postScale(scale, scale, cx, cy)
            m.postRotate(90f * (rotation - 2), cx, cy)
        } else {
            // Natürliche Hochkant-Ausrichtung: Inhalt ist (ps.height x ps.width) und wird
            // von TextureView auf die View gestreckt -> Center-Crop-Skalierung korrigieren.
            val contentW = ps.height.toFloat()
            val contentH = ps.width.toFloat()
            val s = max(vw / contentW, vh / contentH)
            m.setScale(contentW * s / vw, contentH * s / vh, cx, cy)
            if (rotation == Surface.ROTATION_180) m.postRotate(180f, cx, cy)
        }
        if (extraScale > 1f) m.postScale(extraScale, extraScale, cx, cy)
        setTransform(m)
    }

    /**
     * Rechnet einen Tap (View-Koordinaten) in normierte Koordinaten des aufrechten Bildes in
     * natürlicher Geräteorientierung um (Eingabe für [com.example.promagnifier.camera.MagnifierCameraController.tapToFocus]).
     */
    fun toNormalized(x: Float, y: Float): Pair<Float, Float> {
        val inverse = Matrix()
        getTransform(null).invert(inverse)
        val pts = floatArrayOf(x, y)
        inverse.mapPoints(pts)
        return (pts[0] / width).coerceIn(0f, 1f) to (pts[1] / height).coerceIn(0f, 1f)
    }

    /** Schnelles Standbild der Preview (unverzerrt, aufrecht zur aktuellen Displaylage). */
    fun captureUpright(): Bitmap? {
        val ps = previewSize ?: return null
        if (!isAvailable) return null
        // getBitmap() ignoriert setTransform: Inhalt in natürlicher (Hochkant-)Ausrichtung anfordern.
        val raw = runCatching { getBitmap(ps.height, ps.width) }.getOrNull() ?: return null
        val degrees = when (displayRotation) {
            Surface.ROTATION_90 -> -90f
            Surface.ROTATION_180 -> 180f
            Surface.ROTATION_270 -> 90f
            else -> 0f
        }
        if (degrees == 0f) return raw
        val m = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
    }
}
