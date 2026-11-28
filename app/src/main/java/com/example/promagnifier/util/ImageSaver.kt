package com.example.promagnifier.util

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Speichert Bilder über MediaStore in "Bilder/ProMagnifier" (ab API 29 ohne Speicher-Berechtigung). */
object ImageSaver {

    fun save(context: Context, bitmap: Bitmap, adjustments: ImageAdjustments): Result<Uri> = runCatching {
        val output = adjustments.applyTo(bitmap)
        val name = "ProMagnifier_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ProMagnifier")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore-Eintrag konnte nicht angelegt werden")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                check(output.compress(Bitmap.CompressFormat.JPEG, 95, out)) { "JPEG-Kodierung fehlgeschlagen" }
            } ?: error("Ausgabestream nicht verfügbar")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        } finally {
            if (output !== bitmap) output.recycle()
        }
        uri
    }
}
