package com.tenaciouscast.testlab

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import java.io.File

/** Takes one photo with the rear camera. Saves it as `<name>.jpg` in the external files folder. */
class CaptureActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var camera: CameraDevice? = null
    private var reader: ImageReader? = null

    // onResume can occur again after a screen change. One activity takes only one photo.
    private var started = false

    override fun onResume() {
        super.onResume()
        if (started) return
        started = true
        try {
            open()
        } catch (e: Exception) {
            fail("Camera open failed", e)
        }
    }

    @SuppressLint("MissingPermission") // The test lab grants the permission with adb.
    private fun open() {
        val name = intent.getStringExtra("name").orEmpty().replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "frame" }
        val manager = getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.first {
            manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
        }
        val sizes = manager.getCameraCharacteristics(id)[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]!!
            .getOutputSizes(ImageFormat.JPEG)
        val size = sizes.filter { it.width <= 2600 }.maxBy { it.width.toLong() * it.height }
        val photo = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 1).also { reader = it }
        photo.setOnImageAvailableListener({ source ->
            source.acquireNextImage().use { image ->
                val buffer = image.planes[0].buffer
                val bytes = ByteArray(buffer.remaining()).also(buffer::get)
                File(getExternalFilesDir(null), "$name.jpg").writeBytes(bytes)
            }
            Log.i(TAG, "CAPTURED $name")
            finish()
        }, handler)
        val preview = Surface(SurfaceTexture(0).apply { setDefaultBufferSize(1280, 720) })
        manager.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                camera = device
                startSession(device, preview, photo.surface)
            }

            override fun onDisconnected(device: CameraDevice) = fail("Camera disconnected", null)
            override fun onError(device: CameraDevice, error: Int) = fail("Camera error $error", null)
        }, handler)
    }

    private fun startSession(device: CameraDevice, preview: Surface, photo: Surface) {
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                val warmUp = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(preview)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                }
                session.setRepeatingRequest(warmUp.build(), null, handler)
                // Focus and exposure become stable before the photo. Then the request locks the exposure.
                handler.postDelayed({
                    if (camera == null) return@postDelayed
                    val still = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                        addTarget(photo)
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        set(CaptureRequest.CONTROL_AE_LOCK, true)
                        set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                    }
                    session.capture(still.build(), null, handler)
                }, WARM_UP_MS)
            }

            override fun onConfigureFailed(session: CameraCaptureSession) = fail("Camera session failed", null)
        }
        device.createCaptureSession(
            SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                listOf(OutputConfiguration(preview), OutputConfiguration(photo)),
                mainExecutor,
                callback,
            ),
        )
    }

    private fun fail(message: String, cause: Exception?) {
        Log.e(TAG, message, cause)
        finish()
    }

    override fun onDestroy() {
        camera?.close()
        camera = null
        reader?.close()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "TenaciousTestLab"
        const val WARM_UP_MS = 2500L
    }
}
