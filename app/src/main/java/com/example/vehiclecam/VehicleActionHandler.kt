package com.example.vehiclecam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.speech.tts.TextToSpeech
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

data class VehicleGpsData(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val timestampMs: Long
)

class VehicleActionHandler(
    private val context: Context,
    private val vehicleCooldownMs: Long = 3000L,
    private val ttsCooldownMs: Long = 2500L,
    private val onVehicleAction: (imageFile: File, gps: VehicleGpsData?, vehicleLabel: String) -> Unit = { _, _, _ -> }
) {
    private val appContext = context.applicationContext
    private val fusedLocationClient = LocationServices.getFusedLocationProviderClient(appContext)

    private var lastVehicleTriggerMs = 0L
    private var lastTtsMs = 0L
    private var ttsReady = false

    private val tts: TextToSpeech = TextToSpeech(appContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            ttsReady = true
        }
    }

    fun handleDetectionResult(
        vehicleDetected: Boolean,
        vehicleLabel: String? = null,
        nonVehicleLabel: String? = null,
        frameBitmap: Bitmap?
    ) {
        val now = System.currentTimeMillis()

        if (vehicleDetected && !vehicleLabel.isNullOrBlank()) {
            if (now - lastVehicleTriggerMs < vehicleCooldownMs) return
            lastVehicleTriggerMs = now

            val imageFile = frameBitmap?.let { saveFrameJpeg(it, now) } ?: return
            fetchCurrentGps { gpsData ->
                // Runs after image is saved and GPS is fetched:
                onVehicleAction(imageFile, gpsData, vehicleLabel)
            }
        } else {
            // Otherwise: speak TTS alert
            val alertText = if (!nonVehicleLabel.isNullOrBlank()) {
                "Alert: $nonVehicleLabel ahead"
            } else {
                "No vehicle detected"
            }
            speakAlert(alertText, now)
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchCurrentGps(onResult: (VehicleGpsData?) -> Unit) {
        val cancellationToken = CancellationTokenSource()
        fusedLocationClient
            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cancellationToken.token)
            .addOnSuccessListener { location ->
                if (location != null) {
                    onResult(
                        VehicleGpsData(
                            latitude = location.latitude,
                            longitude = location.longitude,
                            accuracyMeters = location.accuracy,
                            timestampMs = System.currentTimeMillis()
                        )
                    )
                } else {
                    onResult(null)
                }
            }
            .addOnFailureListener {
                onResult(null)
            }
    }

    private fun saveFrameJpeg(bitmap: Bitmap, timestampMs: Long): File {
        val dir = File(appContext.getExternalFilesDir(null), "vehicle_captures").apply {
            if (!exists()) mkdirs()
        }
        val file = File(dir, "vehicle_${timestampMs}.jpg")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        return file
    }

    private fun speakAlert(message: String, nowMs: Long) {
        if (!ttsReady || nowMs - lastTtsMs < ttsCooldownMs) return
        lastTtsMs = nowMs
        tts.speak(message, TextToSpeech.QUEUE_FLUSH, null, "tts_${nowMs}")
    }

    fun release() {
        tts.stop()
        tts.shutdown()
    }
}
