package com.example.promagnifier

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.promagnifier.camera.CameraEnumerator
import com.example.promagnifier.camera.CameraScanResult
import com.example.promagnifier.camera.LensOption
import com.example.promagnifier.camera.MagnifierCameraController
import com.example.promagnifier.util.ContrastFilter
import com.example.promagnifier.util.ImageAdjustments
import com.example.promagnifier.util.ImageSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FrozenFrame(
    val bitmap: Bitmap?,
    val fullResolution: Boolean,
    val loadingFullResolution: Boolean,
    val token: Long,
    /** Start-Zoom der Ansicht (übernimmt den Lupenzoom über dem Hardware-Maximum). */
    val initialScale: Float = 1f,
)

class MagnifierViewModel(app: Application) : AndroidViewModel(app) {

    /** Einmaliger Scan beim Start (schnell, nur Metadaten). */
    val scan: CameraScanResult = CameraEnumerator(app).scan()

    /** Überlebt Bildschirmdrehungen; die Activity hängt ihn als Lifecycle-Observer an. */
    val controller = MagnifierCameraController(app, scan)

    private val _adjustments = MutableStateFlow(ImageAdjustments())
    val adjustments: StateFlow<ImageAdjustments> = _adjustments.asStateFlow()

    private val _frozen = MutableStateFlow<FrozenFrame?>(null)
    val frozen: StateFlow<FrozenFrame?> = _frozen.asStateFlow()

    private val _selectedKey = MutableStateFlow<String?>(null)
    val selectedKey: StateFlow<String?> = _selectedKey.asStateFlow()

    private val _showPhysicalOptions = MutableStateFlow(false)
    val showPhysicalOptions: StateFlow<Boolean> = _showPhysicalOptions.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var freezeToken = 0L

    init {
        scan.defaultOption?.let(::selectOption)
    }

    fun selectOption(option: LensOption) {
        _selectedKey.value = option.key
        controller.select(option.selection, option.zoomPreset)
    }

    fun setFilter(filter: ContrastFilter) {
        _adjustments.value = _adjustments.value.copy(filter = filter)
    }

    fun setContrast(value: Float) {
        _adjustments.value = _adjustments.value.copy(contrast = value)
    }

    fun setBrightness(value: Float) {
        _adjustments.value = _adjustments.value.copy(brightness = value)
    }

    fun setSharpness(value: Float) {
        _adjustments.value = _adjustments.value.copy(sharpness = value)
    }

    fun resetAdjustments() {
        _adjustments.value = ImageAdjustments(filter = _adjustments.value.filter)
    }

    fun setShowPhysicalOptions(show: Boolean) {
        _showPhysicalOptions.value = show
    }

    /** Friert sofort mit dem Preview-Bild ein und ersetzt es durch das Vollbild, sobald verfügbar. */
    fun freeze(previewBitmap: Bitmap?) {
        val token = ++freezeToken
        val s = controller.state.value
        val extra = if (s.hardwareZoomMax > 0f) (s.zoom / s.zoom.coerceAtMost(s.hardwareZoomMax)).coerceAtLeast(1f) else 1f
        _frozen.value = FrozenFrame(previewBitmap, fullResolution = false, loadingFullResolution = true, token = token, initialScale = extra)
        controller.captureStill { full ->
            viewModelScope.launch {
                val current = _frozen.value
                if (current == null || current.token != token) return@launch
                when {
                    full != null -> _frozen.value = current.copy(bitmap = full, fullResolution = true, loadingFullResolution = false)
                    current.bitmap != null -> _frozen.value = current.copy(loadingFullResolution = false)
                    else -> {
                        _frozen.value = null
                        _events.tryEmit("Einfrieren fehlgeschlagen")
                    }
                }
            }
        }
    }

    fun unfreeze() {
        freezeToken++
        _frozen.value = null
    }

    fun saveFrozen() {
        val bitmap = _frozen.value?.bitmap ?: return
        save(bitmap)
    }

    /** Live-Bild speichern: bevorzugt Vollbild per Still-Capture, sonst Preview-Bild. */
    fun saveLive(previewBitmap: Bitmap?) {
        controller.captureStill { full ->
            viewModelScope.launch {
                val bitmap = full ?: previewBitmap
                if (bitmap == null) _events.tryEmit("Kein Bild zum Speichern verfügbar") else save(bitmap)
            }
        }
    }

    private fun save(bitmap: Bitmap) {
        val adjustments = _adjustments.value
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) { ImageSaver.save(getApplication(), bitmap, adjustments) }
            _events.tryEmit(
                result.fold(
                    onSuccess = { "Gespeichert in Bilder/ProMagnifier" },
                    onFailure = { "Speichern fehlgeschlagen: ${it.message}" },
                )
            )
        }
    }

    override fun onCleared() {
        controller.release()
    }
}
