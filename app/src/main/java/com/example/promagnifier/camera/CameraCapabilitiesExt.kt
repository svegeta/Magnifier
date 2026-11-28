package com.example.promagnifier.camera

import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.StreamConfigurationMap
import android.util.Size
import android.util.SizeF
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Diagonale eines Kleinbild-Sensors (36 x 24 mm). */
const val FULL_FRAME_DIAGONAL_MM = 43.2666f

fun equivalentFocalLength(focalMm: Float?, sensor: SizeF?): Float? {
    if (focalMm == null || sensor == null) return null
    val diag = hypot(sensor.width, sensor.height)
    if (diag <= 0f) return null
    return focalMm * FULL_FRAME_DIAGONAL_MM / diag
}

fun diagonalFovDegrees(focalMm: Float?, sensor: SizeF?): Float? {
    if (focalMm == null || focalMm <= 0f || sensor == null) return null
    val diag = hypot(sensor.width, sensor.height)
    return Math.toDegrees(2.0 * atan(diag / (2.0 * focalMm))).toFloat()
}

/** Formatiert einen Zoomfaktor kompakt: 0.6x, 1x, 2.5x, 10x. */
fun formatZoom(z: Float): String {
    val rounded = (z * 10f).roundToInt() / 10f
    return if (abs(rounded - rounded.roundToInt()) < 0.05f) "${rounded.roundToInt()}x" else "${rounded}x"
}

/** Rundet einen errechneten Linsenfaktor auf "schöne" Werte (0.6, 1, 3, 10 ...). */
fun niceLensFactor(raw: Float): Float = when {
    raw < 0.95f -> (raw * 10f).roundToInt() / 10f
    raw < 1.5f -> 1f
    else -> (raw * 2f).roundToInt() / 2f
}

fun facingOf(chars: CameraCharacteristics): LensFacing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
    CameraMetadata.LENS_FACING_BACK -> LensFacing.BACK
    CameraMetadata.LENS_FACING_FRONT -> LensFacing.FRONT
    CameraMetadata.LENS_FACING_EXTERNAL -> LensFacing.EXTERNAL
    else -> LensFacing.UNKNOWN
}

fun hardwareLevelName(level: Int?): String = when (level) {
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
    null -> "?"
    else -> "UNBEKANNT($level)"
}

fun capabilityName(cap: Int): String = when (cap) {
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE -> "BACKWARD_COMPATIBLE"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR -> "MANUAL_SENSOR"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING -> "MANUAL_POST_PROCESSING"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW -> "RAW"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING -> "PRIVATE_REPROCESSING"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_READ_SENSOR_SETTINGS -> "READ_SENSOR_SETTINGS"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE -> "BURST_CAPTURE"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING -> "YUV_REPROCESSING"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT -> "DEPTH_OUTPUT"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO -> "HIGH_SPEED_VIDEO"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MOTION_TRACKING -> "MOTION_TRACKING"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA -> "LOGICAL_MULTI_CAMERA"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME -> "MONOCHROME"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_SECURE_IMAGE_DATA -> "SECURE_IMAGE_DATA"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_SYSTEM_CAMERA -> "SYSTEM_CAMERA"
    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_OFFLINE_PROCESSING -> "OFFLINE_PROCESSING"
    16 -> "ULTRA_HIGH_RESOLUTION_SENSOR"
    17 -> "REMOSAIC_REPROCESSING"
    18 -> "DYNAMIC_RANGE_TEN_BIT"
    19 -> "STREAM_USE_CASE"
    20 -> "COLOR_SPACE_PROFILES"
    else -> "CAP_$cap"
}

fun afModeName(mode: Int): String = when (mode) {
    CameraMetadata.CONTROL_AF_MODE_OFF -> "OFF"
    CameraMetadata.CONTROL_AF_MODE_AUTO -> "AUTO"
    CameraMetadata.CONTROL_AF_MODE_MACRO -> "MACRO"
    CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO -> "C_VIDEO"
    CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE -> "C_PICTURE"
    CameraMetadata.CONTROL_AF_MODE_EDOF -> "EDOF"
    else -> "AF_$mode"
}

fun focusCalibrationName(value: Int?): String? = when (value) {
    CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED -> "UNCALIBRATED"
    CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> "APPROXIMATE"
    CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED -> "CALIBRATED"
    null -> null
    else -> "CAL_$value"
}

/**
 * Wählt eine Preview-Größe: Seitenverhältnis möglichst wie der aktive Sensorbereich,
 * höchstens 1920 x 1440 (sicher garantierte Preview-Kombination), möglichst groß.
 */
fun choosePreviewSize(map: StreamConfigurationMap?, sensorAspect: Float?): Size? {
    val sizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
    if (sizes.isEmpty()) return null
    val target = sensorAspect ?: (4f / 3f)
    val bounded = sizes.filter { it.width <= 1920 && it.height <= 1440 }.ifEmpty { sizes }
    val matching = bounded.filter { abs(it.width.toFloat() / it.height - target) < 0.02f }
    val pool = matching.ifEmpty { bounded }
    return pool.maxByOrNull { it.width.toLong() * it.height }
}

/** Größte JPEG-Ausgabegröße, auf ~50 MP begrenzt (zum Speichern/Einfrieren völlig ausreichend). */
fun chooseJpegSize(map: StreamConfigurationMap?): Size? {
    val sizes = map?.getOutputSizes(android.graphics.ImageFormat.JPEG)?.toList().orEmpty()
    if (sizes.isEmpty()) return null
    val capped = sizes.filter { it.width.toLong() * it.height <= 50_000_000L }.ifEmpty { sizes }
    return capped.maxByOrNull { it.width.toLong() * it.height }
}
