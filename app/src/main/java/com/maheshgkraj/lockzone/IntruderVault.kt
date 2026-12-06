package com.maheshgkraj.lockzone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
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

    fun captureSilentSelfie(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        targetAppName: String
    ) {
        if (!hasCameraPermission(context)) return

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            try {
                val cameraProvider = cameraProviderFuture.get()
                if (!cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) return@addListener

                val imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                    .build()

                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    imageCapture
                )

                val safeApp = targetAppName
                    .replace(Regex("[^a-zA-Z0-9_-]"), "_")
                    .take(24)
                    .ifBlank { "Protected_App" }
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val photoFile = File(getVaultDir(context), "__.jpg")

                val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()
                imageCapture.takePicture(
                    outputOptions,
                    ContextCompat.getMainExecutor(context),
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                            cameraProvider.unbindAll()
                        }

                        override fun onError(exception: ImageCaptureException) {
                            cameraProvider.unbindAll()
                        }
                    }
                )
            } catch (_: Exception) {
                // Fail silently so lock overlay remains uninterrupted
            }
        }, ContextCompat.getMainExecutor(context))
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