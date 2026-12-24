package com.stratum.ui.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Log
import androidx.camera.core.ImageProxy
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stratum.StratumApp
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.Detection
import com.stratum.data.model.SessionEntity
import com.stratum.location.LocationTracker
import com.stratum.ml.InspectionResult
import com.stratum.ml.ModelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

data class CameraUiState(
    val result: InspectionResult? = null,
    val isProcessing: Boolean = false,
    val processingError: Boolean = false,
    val currentSession: SessionEntity? = null,
    val saliencyEnabled: Boolean = false,
    val adapterVersion: Int = 0,
    val inferenceTimeMs: Long = 0,
    val capturedBitmap: Bitmap? = null,
    val saliencyBitmap: Bitmap? = null,
    val totalDetections: Int = 0,
    val isDemoMode: Boolean = true,
    val selectedDetection: Detection? = null
) {
    val detections: List<Detection> get() = result?.detections.orEmpty()
}

class CameraViewModel : ViewModel() {
    companion object {
        const val TAG = "CameraViewModel"
    }

    private val modelManager = ModelManager.getInstance()
    private val app = StratumApp.instance
    private val db = StratumDatabase.getInstance(app, app.deviceId)
    private val locationTracker = LocationTracker.getInstance(app)

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState

    init {
        _uiState.update {
            it.copy(
                adapterVersion = modelManager.adapterVersion,
                isDemoMode = modelManager.isDemoMode()
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            locationTracker.refreshLocation()
            val active = db.sessionDao().getActiveSession()
            if (active != null) {
                _uiState.update { it.copy(currentSession = active) }
            }
        }
    }

    private suspend fun ensureActiveSession(): SessionEntity {
        val existing = db.sessionDao().getActiveSession()
        if (existing != null) return existing
        val loc = locationTracker.currentSnapshot()
        val created = SessionEntity(
            workerId = app.workerId,
            startTime = System.currentTimeMillis(),
            latitude = loc.latitude,
            longitude = loc.longitude,
            locationName = loc.formattedCoords()?.let { "GPS $it" },
            adapterVersion = modelManager.adapterVersion
        )
        db.sessionDao().insert(created)
        return created
    }

    fun processFrame(bitmap: Bitmap) {
        if (_uiState.value.isProcessing) return

        _uiState.update {
            it.copy(isProcessing = true, processingError = false, selectedDetection = null,
                capturedBitmap = bitmap, result = null, saliencyBitmap = null)
        }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                analyze(bitmap)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e(TAG, "Frame analysis failed", error)
                _uiState.update { it.copy(isProcessing = false, processingError = true) }
            }
        }
    }

    private suspend fun analyze(bitmap: Bitmap) {

        val startTime = System.currentTimeMillis()
        val result = modelManager.runInference(bitmap)
        val detections = result.detections
        val inferenceTime = System.currentTimeMillis() - startTime

        // Always generate saliency heatmap for the primary detection if available
        val saliencyBmp: Bitmap? = if (detections.isNotEmpty()) {
            modelManager.generateSaliency(
                bitmap, detections.first(), bitmap.width, bitmap.height
            )
        } else {
            null
        }

        // Trigger local hazard alerts if severe defect found
        if (detections.isNotEmpty()) {
            com.stratum.alert.AlertManager.getInstance(app).checkAndAlert(detections)
        }

        // Persist real image & detection counters to active Room session
        val updatedSession = runCatching {
            val session = ensureActiveSession()
            db.sessionDao().updateCounts(
                sessionId = session.id,
                images = 1,
                detections = detections.size,
                corrections = 0
            )
            db.sessionDao().getSessionById(session.id) ?: session
        }.getOrNull()

        _uiState.update { state ->
            state.copy(
                result = result,
                isProcessing = false,
                currentSession = updatedSession ?: state.currentSession,
                inferenceTimeMs = inferenceTime,
                capturedBitmap = bitmap,
                saliencyBitmap = saliencyBmp,
                totalDetections = state.totalDetections + detections.size,
                adapterVersion = modelManager.adapterVersion
            )
        }

        Log.d(TAG, "Processed frame: ${detections.size} detections in ${inferenceTime}ms")
    }

    fun toggleSaliency() {
        _uiState.update { state ->
            val newEnabled = !state.saliencyEnabled
            state.copy(saliencyEnabled = newEnabled)
        }
    }

    fun selectDetection(detection: Detection?) {
        _uiState.update { it.copy(selectedDetection = detection) }
    }

    fun clearDetections() {
        _uiState.update { it.copy(
            processingError = false,
            result = null,
            saliencyBitmap = null,
            selectedDetection = null,
            capturedBitmap = null
        ) }
    }

    /** Convert an ImageProxy (from CameraX) to a Bitmap with correct rotation */
    fun imageProxyToBitmap(imageProxy: ImageProxy): Bitmap? {
        return try {
            val rotationDegrees = imageProxy.imageInfo.rotationDegrees
            val bitmap: Bitmap? = if (imageProxy.format == ImageFormat.JPEG) {
                // ImageCapture produces JPEG format with 1 plane
                val buffer = imageProxy.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } else {
                // YUV_420_888 format conversion
                val yBuffer = imageProxy.planes[0].buffer
                val uBuffer = imageProxy.planes[1].buffer
                val vBuffer = imageProxy.planes[2].buffer

                val ySize = yBuffer.remaining()
                val uSize = uBuffer.remaining()
                val vSize = vBuffer.remaining()

                val nv21 = ByteArray(ySize + uSize + vSize)
                yBuffer.get(nv21, 0, ySize)
                vBuffer.get(nv21, ySize, vSize)
                uBuffer.get(nv21, ySize + vSize, uSize)

                val yuvImage = YuvImage(nv21, ImageFormat.NV21, imageProxy.width, imageProxy.height, null)
                val out = ByteArrayOutputStream()
                yuvImage.compressToJpeg(Rect(0, 0, imageProxy.width, imageProxy.height), 95, out)
                val imageBytes = out.toByteArray()
                BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
            }

            if (bitmap != null && rotationDegrees != 0) {
                val matrix = android.graphics.Matrix().apply {
                    postRotate(rotationDegrees.toFloat())
                }
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            } else {
                bitmap
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to convert ImageProxy to Bitmap: ${e.message}", e)
            null
        }
    }
}
