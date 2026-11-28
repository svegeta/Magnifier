package com.example.promagnifier.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ExifInterface
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

enum class FocusMode { CONTINUOUS, TAP, MANUAL }

data class CameraUiState(
    /** Gewünschte Auswahl (was der Nutzer angetippt hat, ggf. nach Fallback). */
    val selection: LensSelection? = null,
    /** Metadaten der aktuell gewählten Linse (bei physischer Bindung: Sub-Kamera). */
    val lens: CameraLensInfo? = null,
    /** Läuft die Preview gerade? */
    val isStreaming: Boolean = false,
    /** Selection, mit der die laufende Session konfiguriert ist. */
    val streamingSelection: LensSelection? = null,
    val previewSize: Size? = null,
    val sensorOrientation: Int = 90,
    val isFrontFacing: Boolean = false,
    val zoom: Float = 1f,
    /** Bedienbarer Zoombereich inkl. zusätzlichem Lupenzoom (Ansichtsskalierung). */
    val zoomRange: ClosedFloatingPointRange<Float> = 1f..1f,
    /** Größter Zoom, den die Kamera selbst liefert; darüber skaliert die Ansicht. */
    val hardwareZoomMax: Float = 1f,
    val torchAvailable: Boolean = false,
    val torchOn: Boolean = false,
    val focusMode: FocusMode = FocusMode.CONTINUOUS,
    val manualFocusAvailable: Boolean = false,
    val tapFocusAvailable: Boolean = false,
    val minFocusDiopters: Float = 0f,
    val manualFocusDiopters: Float = 0f,
    val exposureIndex: Int = 0,
    val exposureRange: IntRange = 0..0,
    val exposureStep: Float = 0f,
    val stillCaptureAvailable: Boolean = false,
    val stabilizationEnabled: Boolean = true,
    val stabilizationAvailable: Boolean = false,
    val stabilizationInfo: String = "",
    /** CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID – zeigt, welche Linse Samsung real nutzt. */
    val activePhysicalId: String? = null,
    val reportedFocalLength: Float? = null,
    val reportedFocusDiopters: Float? = null,
    val message: String? = null,
    val messageSerial: Long = 0,
    val error: String? = null,
)

/**
 * Camera2-Controller für die Lupe.
 *
 * Threading: Alle Kamera-Operationen laufen seriell auf einem eigenen [HandlerThread]. Öffnen und
 * Schließen folgen einer Zustandsmaschine (CLOSED → OPENING → OPEN → CLOSING → CLOSED). Eine neue
 * Kamera-ID wird erst geöffnet, nachdem `CameraDevice.StateCallback.onClosed` für die alte kam.
 * Callbacks veralteter Geräte/Sessions werden über Generationszähler verworfen. Dadurch gibt es
 * beim schnellen Umschalten keine Race Conditions.
 */
class MagnifierCameraController(
    context: Context,
    private val scan: CameraScanResult,
) : LifecycleEventObserver {

    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private val thread = HandlerThread("MagnifierCamera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val decodeExecutor = Executors.newSingleThreadExecutor()

    private val _state = MutableStateFlow(CameraUiState())
    val state: StateFlow<CameraUiState> = _state.asStateFlow()

    private enum class DeviceState { CLOSED, OPENING, OPEN, CLOSING }

    // ---- nur auf dem Kamera-Thread verwenden ----
    private var deviceState = DeviceState.CLOSED
    private var device: CameraDevice? = null
    private var deviceGen = 0
    private var openFailures = 0
    private var session: CameraCaptureSession? = null
    private var sessionGen = 0
    private var sessionSelection: LensSelection? = null
    private var desired: LensSelection? = null
    private var resumed = false
    private var surfaceTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var previewSurfaceOwner: SurfaceTexture? = null
    private var jpegReader: ImageReader? = null
    private val staleReaders = mutableListOf<ImageReader>()
    private val failedPhysical = mutableSetOf<String>()
    private var displayRotationDegrees = 0
    private var released = false

    private var zoom = 1f
    private var torchOn = false
    private var focusMode = FocusMode.CONTINUOUS
    private var manualDiopters = 0f
    private var aeIndex = 0
    private var stabilization = true
    private var afRegion: MeteringRectangle? = null
    private var lastResultPublish = 0L

    // =========================================================================================
    // Öffentliche API (thread-sicher)
    // =========================================================================================

    fun select(selection: LensSelection, zoomPreset: Float? = null) = post {
        var sel = selection
        var z = zoomPreset ?: 1f
        if (sel.physicalId != null && physicalKey(sel) in failedPhysical) {
            val lens = scan.lensFor(sel)
            z = lens?.relativeZoom ?: 1f
            sel = LensSelection(sel.cameraId)
            showMessage("Physische Kamera ${selection.physicalId} wurde zuvor abgelehnt – nutze Zoom ${formatZoom(z)}")
        }
        desired = sel
        zoom = z
        focusMode = FocusMode.CONTINUOUS
        manualDiopters = 0f
        aeIndex = 0
        afRegion = null
        openFailures = 0
        // Nach einem Session-Fehler erneutes Antippen derselben Linse -> neuer Versuch.
        if (session == null && sessionSelection == sel) sessionSelection = null
        _state.update { it.copy(selection = sel, lens = scan.lensFor(sel), zoom = z, error = null) }
        reconcile()
        if (deviceState == DeviceState.OPEN && session != null && desired == sessionSelection) {
            applySessionParameters()
        }
    }

    fun setZoom(value: Float) = post {
        zoom = value.coerceIn(uiZoomRange())
        _state.update { it.copy(zoom = zoom) }
        startRepeating()
    }

    fun zoomBy(factor: Float) = post {
        zoom = (zoom * factor).coerceIn(uiZoomRange())
        _state.update { it.copy(zoom = zoom) }
        startRepeating()
    }

    fun setTorch(on: Boolean) = post {
        val available = torchAvailable()
        torchOn = on && available
        _state.update { it.copy(torchOn = torchOn, torchAvailable = available) }
        startRepeating()
    }

    /** OIS + (Vorschau-)EIS an/aus. Besonders bei hohem Zoom hilfreich. */
    fun setStabilization(enabled: Boolean) = post {
        stabilization = enabled
        _state.update { it.copy(stabilizationEnabled = enabled) }
        startRepeating()
    }

    fun setExposureIndex(index: Int) = post {
        val range = logicalLens()?.aeCompensationRange ?: 0..0
        aeIndex = index.coerceIn(range)
        _state.update { it.copy(exposureIndex = aeIndex) }
        startRepeating()
    }

    fun setManualFocus(diopters: Float) = post {
        val lens = selectedLens() ?: return@post
        if (!lens.supportsManualFocus && logicalLens()?.supportsManualFocus != true) return@post
        val max = lens.minFocusDistanceDiopters ?: 0f
        focusMode = FocusMode.MANUAL
        manualDiopters = diopters.coerceIn(0f, max)
        _state.update { it.copy(focusMode = focusMode, manualFocusDiopters = manualDiopters) }
        startRepeating()
    }

    fun resetAutoFocus() = post {
        focusMode = FocusMode.CONTINUOUS
        afRegion = null
        _state.update { it.copy(focusMode = focusMode) }
        triggerAf(cancelOnly = true)
        startRepeating()
    }

    /**
     * Tap-to-Focus. [nx]/[ny] sind normierte Koordinaten (0..1) im aufrecht dargestellten Bild in
     * natürlicher Geräteorientierung (also nach Rückrechnung der TextureView-Transformation).
     */
    fun tapToFocus(nx: Float, ny: Float) = post {
        val logical = logicalLens() ?: return@post
        val sel = sessionSelection ?: return@post
        if (!logical.afModes.contains(CameraMetadata.CONTROL_AF_MODE_AUTO)) return@post
        afRegion = if (sel.physicalId == null && logical.maxAfRegions > 0) meteringRect(logical, nx, ny) else null
        focusMode = FocusMode.TAP
        _state.update { it.copy(focusMode = focusMode) }
        triggerAf(cancelOnly = false)
        startRepeating()
    }

    fun setDisplayRotation(degrees: Int) = post { displayRotationDegrees = degrees }

    fun onPermissionGranted() = post { openFailures = 0; reconcile() }

    fun attachSurface(texture: SurfaceTexture) = post {
        surfaceTexture = texture
        reconcile()
    }

    /** Synchron: schließt Session/Gerät, bevor die SurfaceTexture freigegeben wird. */
    fun detachSurface(texture: SurfaceTexture) {
        val latch = CountDownLatch(1)
        handler.post {
            if (surfaceTexture === texture) {
                surfaceTexture = null
                reconcile()
            }
            latch.countDown()
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
    }

    /**
     * Nimmt ein Standbild in voller Auflösung (JPEG-Stream) auf und liefert es als aufrecht
     * gedrehtes Bitmap. [onResult] wird auf dem Kamera-Thread mit null aufgerufen, falls nicht möglich.
     */
    fun captureStill(onResult: (Bitmap?) -> Unit) = post {
        val s = session
        val reader = jpegReader
        val preview = previewSurface
        if (s == null || reader == null || preview == null || device == null) {
            onResult(null); return@post
        }
        var done = false
        val finish: (Bitmap?) -> Unit = { bmp ->
            if (!done) {
                done = true
                runCatching { reader.setOnImageAvailableListener(null, null) }
                onResult(bmp)
            }
        }
        runCatching { reader.acquireLatestImage()?.close() }
        reader.setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireNextImage() }.getOrNull() ?: return@setOnImageAvailableListener
            val bytes = try {
                val buffer = image.planes[0].buffer
                ByteArray(buffer.remaining()).also { buffer.get(it) }
            } finally {
                image.close()
            }
            decodeExecutor.execute {
                val bmp = runCatching { decodeJpeg(bytes) }.getOrNull()
                handler.post { finish(bmp) }
            }
        }, handler)
        try {
            val b = buildRequest(CameraDevice.TEMPLATE_STILL_CAPTURE, listOf(preview, reader.surface))
            b.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation())
            b.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            s.capture(b.build(), null, handler)
            handler.postDelayed({ finish(null) }, 5000)
        } catch (e: Exception) {
            Log.w(TAG, "Still capture failed", e)
            finish(null)
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    /** Endgültig freigeben (z. B. in ViewModel.onCleared). */
    fun release() {
        handler.post {
            released = true
            resumed = false
            desired = null
            reconcile()
        }
        handler.postDelayed({
            closeReaders()
            previewSurface?.release()
            previewSurface = null
            thread.quitSafely()
        }, 2500)
        decodeExecutor.shutdown()
    }

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_RESUME -> post { resumed = true; openFailures = 0; reconcile() }
            Lifecycle.Event.ON_PAUSE -> post {
                // Kamera und Taschenlampe beim Pausieren (App-Wechsel, Drehen) zuverlässig freigeben.
                resumed = false
                torchOn = false
                _state.update { it.copy(torchOn = false) }
                reconcile()
            }
            else -> Unit
        }
    }

    // =========================================================================================
    // Zustandsmaschine
    // =========================================================================================

    private fun post(block: () -> Unit) {
        if (!handler.post(block)) Log.w(TAG, "Kamera-Thread beendet, Aufruf verworfen")
    }

    private fun hasPermission(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun reconcile() {
        val want = desired?.takeIf { resumed && !released && surfaceTexture != null && hasPermission() }
        when (deviceState) {
            DeviceState.CLOSED -> if (want != null && openFailures < MAX_OPEN_FAILURES) openDevice(want.cameraId)
            DeviceState.OPENING, DeviceState.CLOSING -> Unit // warten auf onOpened / onClosed
            DeviceState.OPEN -> when {
                want == null || want.cameraId != device?.id -> closeDevice()
                want != sessionSelection -> createSession(want, withJpeg = true)
            }
        }
    }

    private fun openDevice(cameraId: String) {
        deviceState = DeviceState.OPENING
        val gen = ++deviceGen
        Log.i(TAG, "Öffne Kamera $cameraId (gen $gen)")
        try {
            manager.openCamera(cameraId, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (gen != deviceGen || deviceState != DeviceState.OPENING) {
                        camera.close(); return
                    }
                    device = camera
                    deviceState = DeviceState.OPEN
                    sessionSelection = null
                    reconcile()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    if (gen == deviceGen) onDeviceLost(camera, "Kamera $cameraId wurde getrennt (evtl. von anderer App belegt)")
                    else camera.close()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    if (gen == deviceGen) onDeviceLost(camera, "Kamerafehler ${deviceErrorName(error)} bei ID $cameraId")
                    else camera.close()
                }

                override fun onClosed(camera: CameraDevice) {
                    if (gen == deviceGen && deviceState == DeviceState.CLOSING) onDeviceClosed()
                }
            })
        } catch (e: Exception) {
            // CameraAccessException, SecurityException, IllegalArgumentException
            Log.e(TAG, "openCamera($cameraId) failed", e)
            deviceState = DeviceState.CLOSED
            openFailures++
            _state.update { it.copy(isStreaming = false, error = "Kamera $cameraId lässt sich nicht öffnen: ${e.message}") }
        }
    }

    private fun onDeviceLost(camera: CameraDevice, message: String) {
        Log.w(TAG, message)
        openFailures++
        session = null
        sessionSelection = null
        device = null
        deviceState = DeviceState.CLOSING
        runCatching { camera.close() }
        scheduleCloseTimeout(deviceGen)
        _state.update { it.copy(isStreaming = false, error = message, activePhysicalId = null) }
    }

    private fun closeDevice() {
        val d = device
        if (d == null) {
            deviceState = DeviceState.CLOSED
            return
        }
        Log.i(TAG, "Schließe Kamera ${d.id}")
        deviceState = DeviceState.CLOSING
        runCatching { session?.close() }
        session = null
        sessionSelection = null
        runCatching { d.close() }
        scheduleCloseTimeout(deviceGen)
        _state.update { it.copy(isStreaming = false, streamingSelection = null, activePhysicalId = null) }
    }

    /** Falls ein Gerät nie onClosed meldet, nach Timeout trotzdem weitermachen. */
    private fun scheduleCloseTimeout(gen: Int) {
        handler.postDelayed({
            if (gen == deviceGen && deviceState == DeviceState.CLOSING) {
                Log.w(TAG, "onClosed-Timeout, fahre fort")
                onDeviceClosed()
            }
        }, 2000)
    }

    private fun onDeviceClosed() {
        device = null
        deviceState = DeviceState.CLOSED
        closeReaders()
        if (previewSurfaceOwner != null && previewSurfaceOwner !== surfaceTexture) {
            previewSurface?.release()
            previewSurface = null
            previewSurfaceOwner = null
        }
        reconcile()
    }

    private fun closeReaders() {
        jpegReader?.let { runCatching { it.close() } }
        jpegReader = null
        staleReaders.forEach { runCatching { it.close() } }
        staleReaders.clear()
    }

    // =========================================================================================
    // Session
    // =========================================================================================

    private fun createSession(sel: LensSelection, withJpeg: Boolean) {
        val d = device ?: return
        val texture = surfaceTexture ?: return
        sessionSelection = sel
        runCatching { session?.close() }
        session = null
        jpegReader?.let { staleReaders += it }
        jpegReader = null

        val streamCameraId = sel.physicalId ?: sel.cameraId
        val chars = try {
            manager.getCameraCharacteristics(streamCameraId)
        } catch (e: Exception) {
            onSessionFailed(sel, withJpeg = false, reason = "Characteristics für $streamCameraId fehlen")
            return
        }
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val previewSize = choosePreviewSize(map, active?.let { it.width().toFloat() / it.height() }) ?: Size(1280, 960)
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val surface = ensurePreviewSurface(texture)

        val reader = if (withJpeg) chooseJpegSize(map)?.let {
            ImageReader.newInstance(it.width, it.height, ImageFormat.JPEG, 2)
        } else null

        val outputs = buildList {
            add(OutputConfiguration(surface))
            reader?.let { add(OutputConfiguration(it.surface)) }
        }
        sel.physicalId?.let { pid -> outputs.forEach { it.setPhysicalCameraId(pid) } }

        val gen = ++sessionGen
        val config = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            outputs,
            executor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (gen != sessionGen || device !== d) {
                        s.close(); reader?.close(); return
                    }
                    session = s
                    jpegReader = reader
                    staleReaders.forEach { runCatching { it.close() } }
                    staleReaders.clear()
                    openFailures = 0
                    Log.i(TAG, "Session aktiv: $sel, Preview $previewSize, JPEG ${reader?.width}x${reader?.height}")
                    onSessionReady(sel, previewSize, reader != null)
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    reader?.close()
                    if (gen != sessionGen) return
                    onSessionFailed(sel, withJpeg, "onConfigureFailed")
                }
            },
        )

        try {
            if (sel.physicalId != null) {
                val supported = try {
                    d.isSessionConfigurationSupported(config)
                } catch (e: UnsupportedOperationException) {
                    true // Gerät kann es nicht vorab prüfen -> einfach versuchen
                }
                if (!supported) {
                    reader?.close()
                    onSessionFailed(sel, withJpeg, "isSessionConfigurationSupported = false")
                    return
                }
            }
            d.createCaptureSession(config)
        } catch (e: Exception) {
            Log.w(TAG, "createCaptureSession failed", e)
            reader?.close()
            onSessionFailed(sel, withJpeg, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun ensurePreviewSurface(texture: SurfaceTexture): Surface {
        val existing = previewSurface
        if (existing != null && previewSurfaceOwner === texture && existing.isValid) return existing
        existing?.release()
        return Surface(texture).also {
            previewSurface = it
            previewSurfaceOwner = texture
        }
    }

    private fun onSessionFailed(sel: LensSelection, withJpeg: Boolean, reason: String) {
        Log.w(TAG, "Session für $sel fehlgeschlagen ($reason), JPEG=$withJpeg")
        if (sel != sessionSelection || device == null) return
        when {
            // 1. Versuch ohne zusätzlichen JPEG-Stream (Einfrieren nutzt dann das Preview-Bild).
            withJpeg -> createSession(sel, withJpeg = false)
            // 2. Physische Bindung abgelehnt -> Fallback auf CONTROL_ZOOM_RATIO der logischen Kamera.
            sel.physicalId != null -> {
                failedPhysical += physicalKey(sel)
                val factor = scan.lensFor(sel)?.relativeZoom ?: 1f
                val fallback = LensSelection(sel.cameraId)
                desired = fallback
                zoom = factor
                sessionSelection = null
                showMessage("Gerät lehnt direkte Bindung an Kamera ${sel.physicalId} ab – Fallback auf Zoom ${formatZoom(factor)}")
                _state.update { it.copy(selection = fallback, lens = scan.lensFor(fallback)) }
                reconcile()
            }
            else -> _state.update { it.copy(isStreaming = false, error = "Kamera-Session konnte nicht erstellt werden ($reason)") }
        }
    }

    private fun onSessionReady(sel: LensSelection, previewSize: Size, hasJpeg: Boolean) {
        val logical = scan.find(sel.cameraId)
        val lens = scan.lensFor(sel) ?: logical
        zoom = zoom.coerceIn(uiZoomRange())
        torchOn = torchOn && torchAvailable()
        val manualAvailable = (lens?.supportsManualFocus == true) && logical?.afModes?.contains(CameraMetadata.CONTROL_AF_MODE_OFF) == true
        if (focusMode == FocusMode.MANUAL && !manualAvailable) focusMode = FocusMode.CONTINUOUS
        _state.update {
            it.copy(
                selection = sel,
                streamingSelection = sel,
                lens = lens,
                isStreaming = true,
                previewSize = previewSize,
                sensorOrientation = lens?.sensorOrientation ?: 90,
                isFrontFacing = lens?.facing == LensFacing.FRONT,
                zoom = zoom,
                zoomRange = uiZoomRange(),
                hardwareZoomMax = currentZoomRange().endInclusive,
                torchAvailable = torchAvailable(),
                torchOn = torchOn,
                focusMode = focusMode,
                manualFocusAvailable = manualAvailable,
                tapFocusAvailable = logical?.afModes?.contains(CameraMetadata.CONTROL_AF_MODE_AUTO) == true,
                minFocusDiopters = lens?.minFocusDistanceDiopters ?: 0f,
                manualFocusDiopters = manualDiopters,
                exposureIndex = aeIndex,
                exposureRange = logical?.aeCompensationRange ?: 0..0,
                exposureStep = logical?.aeCompensationStep ?: 0f,
                stillCaptureAvailable = hasJpeg,
                stabilizationEnabled = stabilization,
                stabilizationAvailable = stabilizationParts(logical).isNotEmpty(),
                stabilizationInfo = stabilizationParts(logical).joinToString(" + ").ifEmpty { "Vom Gerät nicht unterstützt" },
                error = null,
            )
        }
        startRepeating()
    }

    /** Nach Linsenwechsel innerhalb derselben Session (z. B. Zoom-Option der logischen Kamera). */
    private fun applySessionParameters() {
        zoom = zoom.coerceIn(uiZoomRange())
        _state.update { it.copy(zoom = zoom, focusMode = focusMode, exposureIndex = aeIndex, manualFocusDiopters = manualDiopters) }
        triggerAf(cancelOnly = true)
        startRepeating()
    }

    // =========================================================================================
    // Requests
    // =========================================================================================

    private fun startRepeating() {
        val s = session ?: return
        val preview = previewSurface ?: return
        try {
            s.setRepeatingRequest(buildRequest(CameraDevice.TEMPLATE_PREVIEW, listOf(preview)).build(), resultCallback, handler)
        } catch (e: Exception) {
            // IllegalStateException (Session geschlossen), CameraAccessException, IllegalArgumentException
            Log.w(TAG, "setRepeatingRequest failed", e)
        }
    }

    private fun triggerAf(cancelOnly: Boolean) {
        val s = session ?: return
        val preview = previewSurface ?: return
        try {
            val cancel = buildRequest(CameraDevice.TEMPLATE_PREVIEW, listOf(preview))
            cancel.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            s.capture(cancel.build(), null, handler)
            if (!cancelOnly) {
                val start = buildRequest(CameraDevice.TEMPLATE_PREVIEW, listOf(preview))
                start.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                s.capture(start.build(), null, handler)
            }
        } catch (e: Exception) {
            Log.w(TAG, "AF trigger failed", e)
        }
    }

    private fun buildRequest(template: Int, targets: List<Surface>): CaptureRequest.Builder {
        val d = device ?: throw IllegalStateException("Kein Gerät")
        val sel = sessionSelection ?: throw IllegalStateException("Keine Session")
        val logical = scan.find(sel.cameraId)
        val lens = scan.lensFor(sel) ?: logical
        val pid = sel.physicalId
        val b = if (pid != null) d.createCaptureRequest(template, setOf(pid)) else d.createCaptureRequest(template)
        targets.forEach(b::addTarget)

        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        b.set(
            CaptureRequest.FLASH_MODE,
            if (torchOn && torchAvailable()) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF,
        )
        logical?.aeCompensationRange?.let { b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, aeIndex.coerceIn(it)) }
        applyStabilization(b, template, logical)

        applyZoom(b, sel, logical, lens)

        val afModes = logical?.afModes.orEmpty()
        when (focusMode) {
            FocusMode.CONTINUOUS -> when {
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes ->
                    b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                CameraMetadata.CONTROL_AF_MODE_AUTO in afModes ->
                    b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            }
            FocusMode.TAP -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                afRegion?.let { r ->
                    if ((logical?.maxAfRegions ?: 0) > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(r))
                    if ((logical?.maxAeRegions ?: 0) > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(r))
                }
            }
            FocusMode.MANUAL -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, manualDiopters)
                if (pid != null) runCatching { b.setPhysicalCameraKey(CaptureRequest.LENS_FOCUS_DISTANCE, manualDiopters, pid) }
            }
        }
        return b
    }

    private fun applyStabilization(b: CaptureRequest.Builder, template: Int, logical: CameraLensInfo?) {
        if (logical == null) return
        if (logical.oisAvailable) {
            b.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                if (stabilization) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF,
            )
        }
        // Elektronische Stabilisierung nur für die Vorschau (der Still-Capture bleibt unbeschnitten).
        val modes = logical.videoStabilizationModes
        if (template != CameraDevice.TEMPLATE_PREVIEW || modes.isEmpty()) return
        val eis = when {
            !stabilization -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION in modes ->
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in modes -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
            else -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
        }
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, eis)
    }

    private fun stabilizationParts(logical: CameraLensInfo?): List<String> = buildList {
        if (logical == null) return@buildList
        if (logical.oisAvailable) add("optisch (OIS)")
        val modes = logical.videoStabilizationModes
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION in modes
        ) add("elektronisch (Vorschau-EIS)")
        else if (CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in modes) add("elektronisch (EIS)")
    }

    private fun applyZoom(b: CaptureRequest.Builder, sel: LensSelection, logical: CameraLensInfo?, lens: CameraLensInfo?) {
        val range = currentZoomRange()
        val z = zoom.coerceIn(range) // nie außerhalb des erlaubten Bereichs -> keine IllegalArgumentException
        val pid = sel.physicalId
        when {
            pid != null -> {
                // Physisch gebundener Stream: digitaler Crop direkt auf der Sub-Kamera.
                val active = lens?.activeArraySize ?: return
                runCatching { b.setPhysicalCameraKey(CaptureRequest.SCALER_CROP_REGION, centeredCrop(active, z), pid) }
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && logical?.zoomRatioRange != null ->
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, z)
            else -> logical?.activeArraySize?.let { b.set(CaptureRequest.SCALER_CROP_REGION, centeredCrop(it, z)) }
        }
    }

    private fun centeredCrop(active: Rect, z: Float): Rect {
        val w = (active.width() / z).roundToInt().coerceAtLeast(1)
        val h = (active.height() / z).roundToInt().coerceAtLeast(1)
        val left = (active.width() - w) / 2
        val top = (active.height() - h) / 2
        return Rect(left, top, left + w, top + h)
    }

    /** Hardware-Bereich plus Lupenzoom (Faktor [EXTRA_VIEW_ZOOM] über dem Hardware-Maximum). */
    private fun uiZoomRange(): ClosedFloatingPointRange<Float> {
        val hw = currentZoomRange()
        return hw.start..(hw.endInclusive * EXTRA_VIEW_ZOOM)
    }

    /** Bereich, den die Kamera per ZOOM_RATIO/CROP selbst umsetzt. */
    private fun currentZoomRange(): ClosedFloatingPointRange<Float> {
        val sel = sessionSelection ?: desired ?: return 1f..1f
        val logical = scan.find(sel.cameraId) ?: return 1f..1f
        return if (sel.physicalId != null) {
            val lens = scan.lensFor(sel) ?: logical
            1f..lens.maxDigitalZoom.coerceAtLeast(1f)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && logical.zoomRatioRange != null) {
            logical.zoomRatioRange
        } else {
            1f..logical.maxDigitalZoom.coerceAtLeast(1f)
        }
    }

    private fun meteringRect(logical: CameraLensInfo, nx: Float, ny: Float): MeteringRectangle? {
        val active = logical.activeArraySize ?: return null
        var x = nx.coerceIn(0f, 1f)
        val y = ny.coerceIn(0f, 1f)
        if (logical.facing == LensFacing.FRONT) x = 1f - x // Preview ist gespiegelt
        val (sx, sy) = when (logical.sensorOrientation) {
            90 -> y to 1f - x
            180 -> 1f - x to 1f - y
            270 -> 1f - y to x
            else -> x to y
        }
        // Mit CONTROL_ZOOM_RATIO beziehen sich 3A-Regionen auf das gezoomte Bild über den ganzen
        // aktiven Bereich; mit SCALER_CROP_REGION auf absolute Koordinaten innerhalb des Crops.
        val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && logical.zoomRatioRange != null) {
            Rect(0, 0, active.width(), active.height())
        } else centeredCrop(active, zoom.coerceIn(currentZoomRange()))
        val half = (minOf(base.width(), base.height()) * 0.08f).roundToInt().coerceAtLeast(10)
        val cx = (base.left + sx * base.width()).roundToInt()
        val cy = (base.top + sy * base.height()).roundToInt()
        val left = (cx - half).coerceIn(base.left, base.right - 1)
        val top = (cy - half).coerceIn(base.top, base.bottom - 1)
        val right = (cx + half).coerceIn(left + 1, base.right)
        val bottom = (cy + half).coerceIn(top + 1, base.bottom)
        return MeteringRectangle(Rect(left, top, right, bottom), MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    private val resultCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastResultPublish < 250) return
            lastResultPublish = now
            val physical = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            } else null
            val focal = result.get(CaptureResult.LENS_FOCAL_LENGTH)
            val focus = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
            val current = _state.value
            if (current.activePhysicalId != physical ||
                current.reportedFocalLength != focal ||
                abs((current.reportedFocusDiopters ?: -1f) - (focus ?: -1f)) > 0.05f
            ) {
                _state.update { it.copy(activePhysicalId = physical, reportedFocalLength = focal, reportedFocusDiopters = focus) }
            }
        }
    }

    // =========================================================================================
    // Helpers
    // =========================================================================================

    private fun logicalLens(): CameraLensInfo? = (sessionSelection ?: desired)?.let { scan.find(it.cameraId) }

    private fun selectedLens(): CameraLensInfo? = (sessionSelection ?: desired)?.let { scan.lensFor(it) }

    private fun torchAvailable(): Boolean = logicalLens()?.flashAvailable == true

    private fun physicalKey(sel: LensSelection) = "${sel.cameraId}:${sel.physicalId}"

    private fun showMessage(text: String) {
        Log.i(TAG, text)
        _state.update { it.copy(message = text, messageSerial = it.messageSerial + 1) }
    }

    private fun jpegOrientation(): Int {
        val lens = logicalLens() ?: return 0
        return if (lens.facing == LensFacing.FRONT) {
            (lens.sensorOrientation + displayRotationDegrees) % 360
        } else {
            (lens.sensorOrientation - displayRotationDegrees + 360) % 360
        }
    }

    private fun deviceErrorName(error: Int) = when (error) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> "CAMERA_IN_USE"
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> "MAX_CAMERAS_IN_USE"
        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "CAMERA_DISABLED"
        CameraDevice.StateCallback.ERROR_CAMERA_DEVICE -> "CAMERA_DEVICE"
        CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> "CAMERA_SERVICE"
        else -> "ERROR_$error"
    }

    companion object {
        private const val TAG = "MagnifierCamera"
        private const val MAX_OPEN_FAILURES = 3
        const val EXTRA_VIEW_ZOOM = 3f
        private const val MAX_DECODE_PIXELS = 24_000_000L

        /** Dekodiert ein JPEG speicherschonend und dreht es gemäß EXIF aufrecht. */
        fun decodeJpeg(bytes: ByteArray): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while ((bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > MAX_DECODE_PIXELS) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            val degrees = runCatching {
                when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            }.getOrDefault(0)
            if (degrees == 0) return bmp
            val m = Matrix().apply { postRotate(degrees.toFloat()) }
            return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
        }
    }
}
