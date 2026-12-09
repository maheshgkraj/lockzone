package com.maheshgkraj.lockzone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class IntruderRecord(
    val file: File,
    val appName: String,
    val timestampText: String
)

object IntruderVault {

    fun hasCameraPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

    private fun getVaultDir(context: Context): File {
        val dir = File(context.filesDir, "intruders")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    @SuppressLint("MissingPermission")
    fun captureSilentSelfie(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        targetAppName: String
    ) {
        if (!hasCameraPermission(context)) return

        try {
            val appCtx = context.applicationContext
            val cameraManager = appCtx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val frontCameraId = cameraManager.cameraIdList.firstOrNull { id ->
                val facing = cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING)
                facing == CameraCharacteristics.LENS_FACING_FRONT
            } ?: return

            val thread = HandlerThread("LockZoneIntruderCam").apply { start() }
            val handler = Handler(thread.looper)

            val imageReader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 1)
            var activeDevice: CameraDevice? = null

            fun cleanup() {
                try { activeDevice?.close() } catch (_: Exception) {}
                try { imageReader.close() } catch (_: Exception) {}
                try { thread.quitSafely() } catch (_: Exception) {}
            }

            imageReader.setOnImageAvailableListener({ reader ->
                try {
                    val image = reader.acquireLatestImage()
                    if (image != null) {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        image.close()

                        val safeApp = targetAppName
                            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
                            .take(24)
                            .ifBlank { "Protected_App" }
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        val photoFile = File(getVaultDir(appCtx), "${stamp}__${safeApp}.jpg")
                        photoFile.writeBytes(bytes)
                    }
                } catch (_: Exception) {
                } finally {
                    cleanup()
                }
            }, handler)

            cameraManager.openCamera(frontCameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    activeDevice = camera
                    try {
                        val surface = imageReader.surface
                        val captureBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                            addTarget(surface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        }
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(
                            listOf(surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    try {
                                        session.capture(captureBuilder.build(), null, handler)
                                    } catch (_: Exception) {
                                        cleanup()
                                    }
                                }

                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    cleanup()
                                }
                            },
                            handler
                        )
                    } catch (_: Exception) {
                        cleanup()
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    cleanup()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    cleanup()
                }
            }, handler)
        } catch (_: Exception) {
            // Fail silently so lock overlay remains uninterrupted
        }
    }

    fun listRecords(context: Context): List<IntruderRecord> {
        val dir = getVaultDir(context)
        val inputFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        val outputFmt = SimpleDateFormat("dd MMM yyyy, hh:mm:ss a", Locale.getDefault())

        return dir.listFiles { file -> file.extension.equals("jpg", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                val parts = file.nameWithoutExtension.split("__", limit = 2)
                val rawStamp = parts.getOrNull(0) ?: ""
                val rawApp = parts.getOrNull(1)?.replace('_', ' ') ?: "Protected App"
                val formattedDate = try {
                    val parsed = inputFmt.parse(rawStamp)
                    if (parsed != null) outputFmt.format(parsed) else rawStamp
                } catch (_: Exception) {
                    outputFmt.format(Date(file.lastModified()))
                }
                IntruderRecord(file = file, appName = rawApp, timestampText = formattedDate)
            } ?: emptyList()
    }

    fun deleteRecord(record: IntruderRecord) {
        if (record.file.exists()) record.file.delete()
    }

    fun clearAll(context: Context) {
        getVaultDir(context).listFiles()?.forEach { it.delete() }
    }
}