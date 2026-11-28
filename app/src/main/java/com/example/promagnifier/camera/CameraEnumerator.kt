package com.example.promagnifier.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Log
import kotlin.math.abs

/**
 * Scannt alle Kameras über [CameraManager], liest die Metadaten aus, klassifiziert die Linsen
 * (Ultra-Weitwinkel/Makro, Hauptkamera, Tele 1, Tele 2 …) und baut die Optionen für die
 * Linsen-Leiste inkl. Fallbacks für Hersteller, die Linsen nur in einer logischen Kamera kapseln.
 *
 * Alle Ergebnisse werden zusätzlich unter dem Log-Tag [TAG] ausgegeben:
 * `adb logcat -s CameraEnumerator`
 */
class CameraEnumerator(context: Context) {

    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    fun scan(): CameraScanResult {
        val errors = mutableListOf<String>()
        val ids = try {
            manager.cameraIdList.toList()
        } catch (e: Exception) {
            errors += "getCameraIdList() fehlgeschlagen: ${e.message}"
            emptyList()
        }

        val topLevelRaw = ids.mapNotNull { id ->
            readInfo(id, parentLogicalId = null, isTopLevel = true, errors = errors)
        }

        // Physische Sub-Kameras aller logischen Kameras auslesen (API 28+).
        val physicalRaw = mutableListOf<CameraLensInfo>()
        for (logical in topLevelRaw.filter { it.isLogicalMultiCamera }) {
            for (pid in logical.physicalCameraIds) {
                readInfo(pid, parentLogicalId = logical.id, isTopLevel = pid in ids, errors = errors)
                    ?.let { physicalRaw += it }
            }
        }

        // Samsung & Co. geben Tele-Linsen oft nicht in getCameraIdList() frei. Manche Geräte
        // beantworten aber Anfragen für nicht gelistete IDs -> vorsichtig proben (nur Metadaten).
        val known = ids.toSet() + physicalRaw.map { it.id }
        val hiddenRaw = (0 until HIDDEN_ID_PROBE_COUNT).map { it.toString() }
            .filter { it !in known }
            .mapNotNull { id -> probeHidden(id) }
        Log.i(TAG, "Versteckte IDs 0..${HIDDEN_ID_PROBE_COUNT - 1} geprüft, gefunden: ${hiddenRaw.joinToString { it.id }.ifEmpty { "keine" }}")

        val (topLevel, physical) = classify(topLevelRaw + hiddenRaw, physicalRaw)
        val (options, physicalOptions) = buildOptions(topLevel, physical)
        val default = options.firstOrNull { it.lens.facing == LensFacing.BACK && it.lens.isLogicalMultiCamera && it.kind == LensOptionKind.DIRECT }
            ?: options.firstOrNull { it.lens.type == LensType.MAIN && it.kind == LensOptionKind.DIRECT }
            ?: options.firstOrNull { it.lens.facing == LensFacing.BACK }
            ?: options.firstOrNull()

        val result = CameraScanResult(
            deviceDescription = "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}) · Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}",
            topLevel = topLevel,
            physical = physical,
            options = options,
            physicalBindingOptions = physicalOptions,
            defaultOption = default,
            errors = errors,
        )
        log(result)
        return result
    }

    // ---------------------------------------------------------------------------------------
    // Auslesen
    // ---------------------------------------------------------------------------------------

    private fun probeHidden(id: String): CameraLensInfo? {
        val c = try {
            manager.getCameraCharacteristics(id)
        } catch (e: Exception) {
            return null
        }
        return runCatching { fromCharacteristics(id, c, parentLogicalId = null, isTopLevel = false) }.getOrNull()
    }

    private fun readInfo(id: String, parentLogicalId: String?, isTopLevel: Boolean, errors: MutableList<String>): CameraLensInfo? {
        val c = try {
            manager.getCameraCharacteristics(id)
        } catch (e: Exception) {
            errors += "Kamera $id: Characteristics nicht lesbar (${e.javaClass.simpleName}: ${e.message})"
            Log.w(TAG, "getCameraCharacteristics($id) failed", e)
            return null
        }
        return try {
            fromCharacteristics(id, c, parentLogicalId, isTopLevel)
        } catch (e: Exception) {
            errors += "Kamera $id: Auswertung fehlgeschlagen (${e.message})"
            Log.w(TAG, "parse($id) failed", e)
            null
        }
    }

    private fun fromCharacteristics(
        id: String,
        c: CameraCharacteristics,
        parentLogicalId: String?,
        isTopLevel: Boolean,
    ): CameraLensInfo {
        val focals = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty()
        val sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList().orEmpty()
        val isLogical = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
        val physicalIds = if (isLogical) c.physicalCameraIds.toList() else emptyList()
        val zoomRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { it.lower..it.upper }
        } else null

        // Logische Kameras melden teils mehrere Brennweiten. Für die Klassifizierung die
        // Brennweite nehmen, die am ehesten einer 1x-Hauptkamera entspricht.
        val primaryFocal = when {
            focals.isEmpty() -> null
            focals.size == 1 -> focals.first()
            isLogical && zoomRange != null && zoomRange.start < 1f ->
                focals.minByOrNull { abs((equivalentFocalLength(it, sensor) ?: it) - 25f) }
            else -> focals.first()
        }
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val sensorAspect = active?.let { it.width().toFloat() / it.height() }
        val aeRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val ois = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.any {
            it == CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
        } ?: false

        return CameraLensInfo(
            id = id,
            parentLogicalId = parentLogicalId,
            isTopLevel = isTopLevel,
            facing = facingOf(c),
            focalLengths = focals,
            primaryFocalLength = primaryFocal,
            sensorPhysicalSize = sensor,
            pixelArraySize = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE),
            activeArraySize = active,
            equivalentFocalLength = equivalentFocalLength(primaryFocal, sensor),
            diagonalFovDegrees = diagonalFovDegrees(primaryFocal, sensor),
            minFocusDistanceDiopters = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE),
            hyperfocalDistanceDiopters = c.get(CameraCharacteristics.LENS_INFO_HYPERFOCAL_DISTANCE),
            focusCalibration = focusCalibrationName(c.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)),
            zoomRatioRange = zoomRange,
            maxDigitalZoom = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f,
            isLogicalMultiCamera = isLogical,
            physicalCameraIds = physicalIds,
            flashAvailable = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
            hardwareLevel = hardwareLevelName(c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)),
            capabilities = caps.map(::capabilityName),
            afModes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toList().orEmpty(),
            aeCompensationRange = aeRange?.let { it.lower..it.upper },
            aeCompensationStep = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f,
            oisAvailable = ois,
            sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
            maxAfRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0,
            maxAeRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0,
            maxJpegSize = chooseJpegSize(map),
            previewSizes = map?.getOutputSizes(android.graphics.SurfaceTexture::class.java)?.toList().orEmpty(),
            videoStabilizationModes = c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList().orEmpty(),
        ).let { info ->
            // Preview-Größe vorab einmal prüfen, damit Fehler früh im Log stehen.
            if (choosePreviewSize(map, sensorAspect) == null) Log.w(TAG, "Kamera $id: keine Preview-Größe")
            info
        }
    }

    // ---------------------------------------------------------------------------------------
    // Klassifizierung & Benennung
    // ---------------------------------------------------------------------------------------

    private fun classify(
        topLevel: List<CameraLensInfo>,
        physical: List<CameraLensInfo>,
    ): Pair<List<CameraLensInfo>, List<CameraLensInfo>> {
        val allBack = (topLevel + physical).filter { it.facing == LensFacing.BACK }

        // Referenz (1x): logische Rückkamera, sonst die Rückkamera mit ~24-28 mm KB-Äquivalent.
        val mainEq: Float? = topLevel.firstOrNull { it.facing == LensFacing.BACK && it.isLogicalMultiCamera }?.equivalentFocalLength
            ?: allBack.mapNotNull { it.equivalentFocalLength }.minByOrNull { abs(it - 26f) }

        // Makro-Kandidat: Rückkamera mit der kürzesten Naheinstellgrenze (wenn < 10 cm).
        val closestFocus = allBack
            .filter { !it.isLogicalMultiCamera }
            .maxByOrNull { it.minFocusDistanceDiopters ?: 0f }
            ?.takeIf { (it.minFocusDistanceDiopters ?: 0f) >= 10f }

        fun typeAndFactor(info: CameraLensInfo): Pair<LensType, Float?> = when (info.facing) {
            LensFacing.FRONT -> LensType.FRONT to null
            LensFacing.EXTERNAL -> LensType.EXTERNAL to null
            LensFacing.UNKNOWN -> LensType.UNKNOWN to null
            LensFacing.BACK -> {
                val eq = info.equivalentFocalLength
                if (info.isLogicalMultiCamera) LensType.MAIN to 1f
                else if (eq == null || mainEq == null) LensType.UNKNOWN to null
                else {
                    val factor = niceLensFactor(eq / mainEq)
                    when {
                        factor < 0.85f -> LensType.ULTRA_WIDE
                        factor < 1.5f -> LensType.MAIN
                        else -> LensType.TELE
                    } to factor
                }
            }
        }

        val typed = (topLevel + physical).map { info ->
            val (type, factor) = typeAndFactor(info)
            val macro = info.facing == LensFacing.BACK && (
                (closestFocus != null && sameLens(info, closestFocus)) ||
                    (type == LensType.ULTRA_WIDE && (info.minFocusDistanceCm ?: Float.MAX_VALUE) <= 5f)
                )
            info.copy(type = type, relativeZoom = factor, isMacroCapable = macro)
        }

        // Tele-Nummerierung nach Faktor (gleiche Linse -> gleiche Nummer, egal ob Top-Level oder physisch).
        val teleFactors = typed.filter { it.type == LensType.TELE }.mapNotNull { it.relativeZoom }.distinct().sorted()
        val frontIds = typed.filter { it.type == LensType.FRONT && it.isTopLevel }.map { it.id }

        val labeled = typed.map { info ->
            val f = info.relativeZoom?.let(::formatZoom)
            val base = when (info.type) {
                LensType.ULTRA_WIDE -> if (info.isMacroCapable) "Ultra-Weitwinkel / Makro" else "Ultra-Weitwinkel"
                LensType.MAIN -> if (info.isMacroCapable) "Hauptkamera / Makro" else "Hauptkamera"
                LensType.TELE -> if (teleFactors.size > 1) "Tele ${teleFactors.indexOf(info.relativeZoom) + 1}" else "Tele"
                LensType.FRONT -> if (frontIds.size > 1 && info.id in frontIds) "Frontkamera ${frontIds.indexOf(info.id) + 1}" else "Frontkamera"
                LensType.EXTERNAL -> "Externe Kamera"
                LensType.UNKNOWN -> "Kamera"
            }
            val label = buildString {
                append(base)
                if (f != null) append(" ($f)")
                if (info.isLogicalMultiCamera) append(" · Multi")
                if (info.isHiddenId) append(" · versteckt")
            }
            info.copy(label = label)
        }

        // Gleich beschriftete Top-Level-Kameras unterscheidbar machen.
        val dupLabels = labeled.filter { it.parentLogicalId == null }
            .groupBy { it.label }.filterValues { it.size > 1 }.keys
        val final = labeled.map { if (it.label in dupLabels && it.parentLogicalId == null) it.copy(label = "${it.label} · ID ${it.id}") else it }

        return final.filter { it.parentLogicalId == null } to final.filter { it.parentLogicalId != null }
    }

    /** Zwei Einträge beschreiben dieselbe Hardware-Linse (Brennweite + Sensorgröße gleich). */
    private fun sameLens(a: CameraLensInfo, b: CameraLensInfo): Boolean {
        if (a.id == b.id) return true
        if (a.facing != b.facing || a.isLogicalMultiCamera || b.isLogicalMultiCamera) return false
        val fa = a.primaryFocalLength ?: return false
        val fb = b.primaryFocalLength ?: return false
        val sa = a.sensorPhysicalSize
        val sb = b.sensorPhysicalSize
        val sensorMatch = sa == null || sb == null || (abs(sa.width - sb.width) < 0.05f && abs(sa.height - sb.height) < 0.05f)
        return abs(fa - fb) < 0.05f && sensorMatch
    }

    private fun buildOptions(
        topLevel: List<CameraLensInfo>,
        physical: List<CameraLensInfo>,
    ): Pair<List<LensOption>, List<LensOption>> {
        val options = mutableListOf<LensOption>()

        // 1) Alle direkt ansprechbaren Kameras (Rückkameras zuerst, nach Faktor sortiert).
        val sortedTop = topLevel.sortedWith(
            compareBy<CameraLensInfo>({ if (it.facing == LensFacing.BACK) 0 else 1 }, { it.relativeZoom ?: 99f }, { it.id.toIntOrNull() ?: 999 })
        )
        for (info in sortedTop) {
            options += LensOption(
                key = "direct:${info.id}",
                label = info.label,
                shortLabel = shortLabel(info),
                selection = LensSelection(info.id),
                kind = LensOptionKind.DIRECT,
                lens = info,
            )
        }

        // 2) Linsen, die nur als physische Sub-Kamera existieren -> über Zoom auf der logischen Kamera.
        val logicalZoomOptions = mutableListOf<LensOption>()
        val physicalOptions = mutableListOf<LensOption>()
        for (p in physical) {
            val parent = topLevel.firstOrNull { it.id == p.parentLogicalId } ?: continue
            physicalOptions += LensOption(
                key = "phys:${parent.id}:${p.id}",
                label = "${p.label} · direkt (ID ${p.id})",
                shortLabel = "${shortLabel(p)}*",
                selection = LensSelection(parent.id, p.id),
                kind = LensOptionKind.PHYSICAL_BINDING,
                lens = p,
            )
            val reachableDirectly = topLevel.any { !it.isLogicalMultiCamera && sameLens(it, p) }
            val factor = p.relativeZoom ?: continue
            val range = parent.zoomRatioRange ?: continue
            if (reachableDirectly || p.facing != parent.facing) continue
            if (abs(factor - 1f) < 0.05f) continue // 1x ist die logische Kamera selbst
            if (factor < range.start - 0.05f || factor > range.endInclusive + 0.05f) continue
            if (logicalZoomOptions.any { abs((it.zoomPreset ?: 0f) - factor) < 0.05f && it.selection.cameraId == parent.id }) continue
            logicalZoomOptions += LensOption(
                key = "zoom:${parent.id}:$factor",
                label = "${p.label} · über Zoom",
                shortLabel = shortLabel(p),
                selection = LensSelection(parent.id),
                kind = LensOptionKind.LOGICAL_ZOOM,
                zoomPreset = factor.coerceIn(range.start, range.endInclusive),
                lens = p,
            )
        }
        // Zoom-Optionen hinter die zugehörige logische Kamera einsortieren.
        val result = mutableListOf<LensOption>()
        for (o in options) {
            result += o
            if (o.lens.isLogicalMultiCamera) {
                result.addAll(logicalZoomOptions.filter { it.selection.cameraId == o.selection.cameraId }.sortedBy { it.zoomPreset })
            }
        }
        // Rückkameras ohne Frontkameras zuerst, Frontkameras ans Ende.
        val ordered = result.filter { it.lens.facing != LensFacing.FRONT } + result.filter { it.lens.facing == LensFacing.FRONT }
        return ordered to physicalOptions.sortedBy { it.lens.relativeZoom ?: 99f }
    }

    private fun shortLabel(info: CameraLensInfo): String = when (info.type) {
        LensType.FRONT -> "Front"
        LensType.EXTERNAL -> "Ext"
        else -> buildString {
            append(info.relativeZoom?.let(::formatZoom) ?: "ID ${info.id}")
            if (info.isMacroCapable) append(" Makro")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Logging & Report
    // ---------------------------------------------------------------------------------------

    private fun log(result: CameraScanResult) {
        result.toReport().lines().forEach { Log.i(TAG, it) }
    }

    companion object {
        const val TAG = "CameraEnumerator"
        const val HIDDEN_ID_PROBE_COUNT = 100
    }
}

/** Menschenlesbarer Text-Report aller Kameras (für Logcat und "Kopieren" im Debug-Sheet). */
fun CameraScanResult.toReport(): String = buildString {
    appendLine("=== ProMagnifier Kamera-Report ===")
    appendLine(deviceDescription)
    appendLine("Top-Level-IDs: ${topLevel.joinToString { it.id }}")
    appendLine("Physische IDs: ${physical.joinToString { "${it.id}<-${it.parentLogicalId}" }.ifEmpty { "-" }}")
    appendLine("Versteckte IDs (geprobt 0..${CameraEnumerator.HIDDEN_ID_PROBE_COUNT - 1}): ${topLevel.filter { it.isHiddenId }.joinToString { it.id }.ifEmpty { "keine" }}")
    appendLine("Erreichbare Rück-Linsen: ${reachableBackLenses().joinToString { it.label }.ifEmpty { "-" }}")
    appendLine("Tele erreichbar: ${if (hasReachableTele) "ja" else "NEIN (nur Digitalzoom)"}")
    errors.forEach { appendLine("FEHLER: $it") }
    for (info in topLevel + physical) {
        appendLine()
        appendLine(info.toReportBlock())
    }
    appendLine()
    appendLine("Linsen-Leiste: " + options.joinToString { "${it.shortLabel}[${it.kind}${it.zoomPreset?.let { z -> "@" + formatZoom(z) } ?: ""}]" })
}

fun CameraLensInfo.toReportBlock(): String = buildString {
    appendLine("[${if (isPhysicalSubCamera) "PHYS ${id} (in $parentLogicalId)" else "ID $id"}] $label")
    appendLine("  facing=$facing  top-level=$isTopLevel  type=$type  macro=$isMacroCapable")
    appendLine("  Brennweiten=${focalLengths.joinToString { "%.2f".format(it) }} mm  KB-äquiv.=${equivalentFocalLength?.let { "%.1f".format(it) } ?: "?"} mm  FOV=${diagonalFovDegrees?.let { "%.1f°".format(it) } ?: "?"}")
    appendLine("  Sensor=${sensorPhysicalSize?.let { "%.2f x %.2f mm".format(it.width, it.height) } ?: "?"}  PixelArray=${pixelArraySize ?: "?"}  Active=${activeArraySize?.let { "${it.width()}x${it.height()}" } ?: "?"}")
    appendLine("  MinFokus=${minFocusDistanceDiopters?.let { "%.2f dpt".format(it) } ?: "?"} (${minFocusDistanceCm?.let { "%.1f cm".format(it) } ?: "fix/∞"})  Hyperfokal=${hyperfocalDistanceDiopters?.let { "%.2f dpt".format(it) } ?: "?"}  Kalibrierung=${focusCalibration ?: "?"}")
    appendLine("  ZoomRatio=${zoomRatioRange?.let { "${formatZoom(it.start)}–${formatZoom(it.endInclusive)}" } ?: "n/a"}  MaxDigitalZoom=${"%.1f".format(maxDigitalZoom)}  Faktor=${relativeZoom?.let(::formatZoom) ?: "-"}")
    appendLine("  Logical=$isLogicalMultiCamera  PhysicalIds=${physicalCameraIds.ifEmpty { listOf("-") }.joinToString()}")
    appendLine("  Blitz=$flashAvailable  OIS=$oisAvailable  EIS-Modi=${videoStabilizationModes.ifEmpty { listOf("-") }.joinToString()}  HW-Level=$hardwareLevel  SensorOrientation=$sensorOrientation°")
    appendLine("  AF=${afModes.joinToString { afModeName(it) }}  AF-Regionen=$maxAfRegions  AE-Komp=${aeCompensationRange ?: "-"} @ ${"%.2f".format(aeCompensationStep)} EV")
    appendLine("  Max JPEG=${maxJpegSize ?: "?"}  Preview-Größen=${previewSizes.size}")
    append("  Capabilities=${capabilities.joinToString()}")
}
