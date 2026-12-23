package com.stratum.alert

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Log

/**
 * Helper to control device flashlight / torch on physical devices.
 */
object TorchHelper {
    private const val TAG = "TorchHelper"
    @Volatile
    var isTorchOn: Boolean = false
        private set

    private var isCallbackRegistered = false

    fun init(context: Context) {
        if (isCallbackRegistered) return
        try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            cameraManager.registerTorchCallback(object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    super.onTorchModeChanged(cameraId, enabled)
                    isTorchOn = enabled
                    Log.d(TAG, "Torch mode updated: $cameraId -> $enabled")
                }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
            isCallbackRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Could not register torch callback: ${e.message}")
        }
    }

    fun turnOnTorch(context: Context) {
        init(context)
        setTorchMode(context, true)
    }

    fun turnOffTorch(context: Context) {
        init(context)
        setTorchMode(context, false)
    }

    fun toggleTorch(context: Context) {
        setTorchMode(context, !isTorchOn)
    }

    private fun setTorchMode(context: Context, enabled: Boolean) {
        try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            val cameraIdList = cameraManager.cameraIdList
            for (id in cameraIdList) {
                val characteristics = cameraManager.getCameraCharacteristics(id)
                val hasFlash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = characteristics.get(CameraCharacteristics.LENS_FACING)
                if (hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cameraManager.setTorchMode(id, enabled)
                    isTorchOn = enabled
                    Log.i(TAG, "Torch set to $enabled for camera $id")
                    return
                }
            }
            // Fallback: try first camera id
            cameraIdList.firstOrNull()?.let { id ->
                cameraManager.setTorchMode(id, enabled)
                isTorchOn = enabled
                Log.i(TAG, "Torch fallback set to $enabled for camera $id")
            }
        } catch (e: CameraAccessException) {
            Log.w(TAG, "Camera access exception toggling torch: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "Error toggling torch: ${e.message}")
        }
    }
}
