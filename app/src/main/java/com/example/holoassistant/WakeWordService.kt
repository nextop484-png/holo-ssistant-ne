package com.example.holoassistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/** User-started foreground microphone listener for the Russian wake phrase. */
class WakeWordService : Service() {
    companion object {
        const val ACTION_START = "com.example.holoassistant.WAKE_START"
        const val ACTION_STOP = "com.example.holoassistant.WAKE_STOP"
        const val EXTRA_WAKE_DETECTED = "com.example.holoassistant.WAKE_DETECTED"
        private const val CHANNEL_ID = "holo_wake_word"
        private const val FOREGROUND_ID = 4201
        private const val WAKE_ID = 4202
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var stopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        val notification = buildNotification("Ожидаю фразу «Холо, проснись!»")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(FOREGROUND_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(FOREGROUND_ID, notification)
        }
        stopped = false
        startRecognition()
        // Microphone listening must only resume after a fresh user action.\n        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Голосовое пробуждение Холо", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Уведомление о работе микрофона Холо"
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (message.startsWith("Я услышала тебя")) {
                putExtra(EXTRA_WAKE_DETECTED, true)
            }
        }
        val pending = launch?.let {
            PendingIntent.getActivity(this, WAKE_ID, it, PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0))
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
            else Notification.Builder(this)
        builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Holo Assistant")
            .setContentText(message)
            .setOngoing(message.startsWith("Ожидаю"))
            .setCategory(Notification.CATEGORY_SERVICE)
        if (pending != null) builder.setContentIntent(pending)
        return builder.build()
    }

    private fun startRecognition() {
        if (stopped || listening) return
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { listening = true }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { listening = false }
                override fun onError(error: Int) {
                    listening = false
                    scheduleRestart()
                }
                override fun onResults(results: Bundle?) {
                    listening = false
                    val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.joinToString(" ")?.lowercase(Locale("ru", "RU")).orEmpty()
                    if (heard.contains("холо") && heard.contains("проснись")) {
                        stopped = true
                        recognizer?.cancel()
                        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        manager.notify(WAKE_ID, buildNotification("Я услышала тебя! Нажми, чтобы открыть Холо."))
                        stopSelf()
                    } else {
                        scheduleRestart()
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        try {
            recognizer?.startListening(request)
            listening = true
        } catch (_: Exception) {
            listening = false
            scheduleRestart()
        }
    }

    private fun scheduleRestart() {
        if (stopped) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ startRecognition() }, 800)
    }

    override fun onDestroy() {
        stopped = true
        handler.removeCallbacksAndMessages(null)
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) { }
        recognizer = null
        getSharedPreferences("holo_settings", MODE_PRIVATE).edit().putBoolean("wake_word_enabled", false).apply()
        super.onDestroy()
    }
}
