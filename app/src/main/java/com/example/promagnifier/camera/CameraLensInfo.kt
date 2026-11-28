package com.example.promagnifier.camera

import android.graphics.Rect
import android.util.Size
import android.util.SizeF

enum class LensFacing { BACK, FRONT, EXTERNAL, UNKNOWN }

enum class LensType { ULTRA_WIDE, MAIN, TELE, FRONT, EXTERNAL, UNKNOWN }

/**
 * Alle relevanten Metadaten einer Kamera (Top-Level-ID aus `cameraIdList`
 * oder physische Sub-Kamera einer logischen Multi-Kamera).
 */
data class CameraLensInfo(
    /** Die ID dieser Kamera (Top-Level-ID oder physische ID). */
    val id: String,
    /** Bei physischen Sub-Kameras: die logische Kamera, zu der sie gehört. */
    val parentLogicalId: String?,
    /** `true`, wenn die ID in `CameraManager.getCameraIdList()` steht und direkt geöffnet werden kann. */
    val isTopLevel: Boolean,
    val facing: LensFacing,
    /** LENS_INFO_AVAILABLE_FOCAL_LENGTHS in mm. */
    val focalLengths: List<Float>,
    /** Die für die Klassifizierung genutzte Brennweite (mm). */
    val primaryFocalLength: Float?,
    /** SENSOR_INFO_PHYSICAL_SIZE in mm. */
    val sensorPhysicalSize: SizeF?,
    val pixelArraySize: Size?,
    val activeArraySize: Rect?,
    /** Kleinbildäquivalente Brennweite (mm), aus Brennweite und Sensordiagonale berechnet. */
    val equivalentFocalLength: Float?,
    /** Diagonales Sichtfeld in Grad. */
    val diagonalFovDegrees: Float?,
    /** LENS_INFO_MINIMUM_FOCUS_DISTANCE in Dioptrien (0 = Fixfokus). */
    val minFocusDistanceDiopters: Float?,
    val hyperfocalDistanceDiopters: Float?,
    /** LENS_INFO_FOCUS_DISTANCE_CALIBRATION als Text. */
    val focusCalibration: String?,
    /** CONTROL_ZOOM_RATIO_RANGE (API 30+), sonst null. */
    val zoomRatioRange: ClosedFloatingPointRange<Float>?,
    /** SCALER_AVAILABLE_MAX_DIGITAL_ZOOM. */
    val maxDigitalZoom: Float,
    val isLogicalMultiCamera: Boolean,
    val physicalCameraIds: List<String>,
    val flashAvailable: Boolean,
    val hardwareLevel: String,
    val capabilities: List<String>,
    val afModes: List<Int>,
    val aeCompensationRange: IntRange?,
    val aeCompensationStep: Float,
    val oisAvailable: Boolean,
    val sensorOrientation: Int,
    val maxAfRegions: Int,
    val maxAeRegions: Int,
    val maxJpegSize: Size?,
    val previewSizes: List<Size>,
    /** CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES (0=OFF, 1=ON, 2=PREVIEW_STABILIZATION). */
    val videoStabilizationModes: List<Int> = emptyList(),
    // --- Ergebnis der Klassifizierung ---
    val type: LensType = LensType.UNKNOWN,
    /** Vergrößerung relativ zur Hauptkamera (z. B. 0.6, 1.0, 3.0, 10.0). */
    val relativeZoom: Float? = null,
    val isMacroCapable: Boolean = false,
    /** Benutzerfreundliche Beschriftung, z. B. "Tele 1 (3x)". */
    val label: String = id,
) {
    /** Naheinstellgrenze in cm (null bei Fixfokus / unbekannt). */
    val minFocusDistanceCm: Float?
        get() = minFocusDistanceDiopters?.takeIf { it > 0f }?.let { 100f / it }

    val supportsManualFocus: Boolean
        get() = (minFocusDistanceDiopters ?: 0f) > 0f && afModes.contains(android.hardware.camera2.CameraMetadata.CONTROL_AF_MODE_OFF)

    /** Effektiver Zoombereich, den die App für diese Kamera nutzen kann. */
    val effectiveZoomRange: ClosedFloatingPointRange<Float>
        get() = zoomRatioRange ?: (1f..maxDigitalZoom.coerceAtLeast(1f))

    val isPhysicalSubCamera: Boolean get() = parentLogicalId != null

    /** Nicht in getCameraIdList() gelistet, aber per Probe gefunden. */
    val isHiddenId: Boolean get() = parentLogicalId == null && !isTopLevel
}

/** Was tatsächlich geöffnet wird: eine Kamera-ID, optional an eine physische Sub-Kamera gebunden. */
data class LensSelection(
    val cameraId: String,
    /** Wenn gesetzt, wird der Stream per `OutputConfiguration.setPhysicalCameraId()` an diese Sub-Kamera gebunden. */
    val physicalId: String? = null,
)

enum class LensOptionKind {
    /** Top-Level-Kamera, direkt über ihre ID geöffnet. */
    DIRECT,
    /** Linse ist nur in einer logischen Kamera verfügbar: Umschaltung über CONTROL_ZOOM_RATIO. */
    LOGICAL_ZOOM,
    /** Experimentell: direkte Bindung an die physische Sub-Kamera. */
    PHYSICAL_BINDING,
}

/** Ein Eintrag in der Linsen-Leiste. */
data class LensOption(
    val key: String,
    val label: String,
    val shortLabel: String,
    val selection: LensSelection,
    val kind: LensOptionKind,
    /** Zoomwert, der beim Auswählen gesetzt wird (bei LOGICAL_ZOOM z. B. 3.0). */
    val zoomPreset: Float? = null,
    val lens: CameraLensInfo,
)

data class CameraScanResult(
    val deviceDescription: String,
    val topLevel: List<CameraLensInfo>,
    val physical: List<CameraLensInfo>,
    val options: List<LensOption>,
    val physicalBindingOptions: List<LensOption>,
    val defaultOption: LensOption?,
    val errors: List<String>,
) {
    /** Rück-Linsen, die die App wirklich nutzen kann (direkt, versteckt oder über Zoom/Bindung). */
    fun reachableBackLenses(): List<CameraLensInfo> =
        (options + physicalBindingOptions).map { it.lens }
            .filter { it.facing == LensFacing.BACK }
            .distinctBy { it.label }

    val hasReachableTele: Boolean
        get() = (options + physicalBindingOptions).any { it.lens.type == LensType.TELE }

    /** Beschriftung zu einer (physischen oder direkten) ID, z. B. für die aktive Linse. */
    fun labelFor(id: String): String? = (physical + topLevel).firstOrNull { it.id == id }?.label

    fun find(id: String): CameraLensInfo? =
        topLevel.firstOrNull { it.id == id } ?: physical.firstOrNull { it.id == id }

    /** Liefert die Metadaten passend zur Auswahl (bei physischer Bindung die der Sub-Kamera). */
    fun lensFor(selection: LensSelection): CameraLensInfo? =
        selection.physicalId?.let { pid -> physical.firstOrNull { it.id == pid && it.parentLogicalId == selection.cameraId } }
            ?: topLevel.firstOrNull { it.id == selection.cameraId }
}
