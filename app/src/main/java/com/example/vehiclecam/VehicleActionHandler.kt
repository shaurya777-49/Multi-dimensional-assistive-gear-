package com.example.vehiclecam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.speech.tts.TextToSpeech
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

data class VehicleGpsData(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val timestampMs: Long
)

class VehicleActionHandler(
    private val context: Context,
    private var botToken: String = "9017054324:AAE65qGE1TjozvcRlus8EVmCPbr2xcALcAU",
    private var chatId: String = "5113735235",
    private val vehicleCooldownMs: Long = 3000L,
    private val ttsCooldownMs: Long = 2500L,
    private val onStatusUpdate: (String) -> Unit = {}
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

    fun updateTelegramCredentials(newBotToken: String, newChatId: String) {
        botToken = newBotToken.trim()
        chatId = newChatId.trim()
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
                // 1. Speak TTS alert immediately on vehicle detection
                speakAlert("$vehicleLabel detected", now, bypassCooldown = true)

                // 2. Simultaneously send captured image + GPS to Telegram Bot
                thread {
                    sendPhotoAndGpsToTelegram(imageFile, gpsData, vehicleLabel)
                }
            }
        } else {
            val alertText = if (!nonVehicleLabel.isNullOrBlank()) {
                "Alert: $nonVehicleLabel ahead"
            } else {
                "No vehicle detected"
            }
            speakAlert(alertText, now, bypassCooldown = false)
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

    private fun sendPhotoAndGpsToTelegram(imageFile: File, gps: VehicleGpsData?, label: String) {
        if (botToken.isBlank() || botToken == "YOUR_BOT_TOKEN_HERE" ||
            chatId.isBlank() || chatId == "YOUR_CHAT_ID_HERE"
        ) {
            onStatusUpdate("Set botToken and chatId before sending to Telegram.")
            return
        }

        try {
            val gpsText = if (gps != null) {
                "Lat: ${gps.latitude}, Lng: ${gps.longitude} (±${gps.accuracyMeters}m)\n" +
                    "Maps: https://maps.google.com/?q=${gps.latitude},${gps.longitude}"
            } else {
                "GPS: Unavailable"
            }

            val caption = "Vehicle Detected: $label\n$gpsText"
            val photoSent = uploadPhotoMultipart(imageFile, caption)
            val pinSent = if (gps != null) sendLocationPin(gps.latitude, gps.longitude) else true

            onStatusUpdate(
                if (photoSent && pinSent) {
                    "Sent $label image + GPS to Telegram."
                } else {
                    "Telegram send finished with warnings; check token, chatId, and internet."
                }
            )
        } catch (e: Exception) {
            onStatusUpdate("Telegram error: ${e.message ?: "unknown error"}")
        }
    }

    private fun uploadPhotoMultipart(imageFile: File, caption: String): Boolean {
        val boundary = "----AssistiveGearBoundary${System.currentTimeMillis()}"
        val url = URL("https://api.telegram.org/bot$botToken/sendPhoto")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }

        val lineBreak = "\r\n"
        val out = ByteArrayOutputStream()

        fun writeField(name: String, value: String) {
            out.write("--$boundary$lineBreak".toByteArray())
            out.write("Content-Disposition: form-data; name=\"$name\"$lineBreak$lineBreak".toByteArray())
            out.write("$value$lineBreak".toByteArray())
        }

        writeField("chat_id", chatId)
        writeField("caption", caption)

        out.write("--$boundary$lineBreak".toByteArray())
        out.write(
            "Content-Disposition: form-data; name=\"photo\"; filename=\"${imageFile.name}\"$lineBreak".toByteArray()
        )
        out.write("Content-Type: image/jpeg$lineBreak$lineBreak".toByteArray())
        out.write(imageFile.readBytes())
        out.write(lineBreak.toByteArray())
        out.write("--$boundary--$lineBreak".toByteArray())

        return try {
            conn.outputStream.use { it.write(out.toByteArray()) }
            val ok = conn.responseCode in 200..299
            ok
        } finally {
            conn.disconnect()
        }
    }

    private fun sendLocationPin(lat: Double, lng: Double): Boolean {
        val url = URL(
            "https://api.telegram.org/bot$botToken/sendLocation?chat_id=$chatId&latitude=$lat&longitude=$lng"
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 15_000
        }

        return try {
            conn.responseCode in 200..299
        } finally {
            conn.disconnect()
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

    private fun speakAlert(message: String, nowMs: Long, bypassCooldown: Boolean) {
        if (!ttsReady) return
        if (!bypassCooldown && nowMs - lastTtsMs < ttsCooldownMs) return
        lastTtsMs = nowMs
        tts.speak(message, TextToSpeech.QUEUE_FLUSH, null, "tts_${nowMs}")
    }

    fun release() {
        tts.stop()
        tts.shutdown()
    }
}
