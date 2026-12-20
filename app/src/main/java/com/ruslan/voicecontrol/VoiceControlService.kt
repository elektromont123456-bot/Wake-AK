package com.ruslan.voicecontrol

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import java.util.Locale

class VoiceControlService : Service() {

    companion object {
        const val CHANNEL_ID = "ruslan_voice_channel"
        const val ACTION_STATUS = "com.ruslan.voicecontrol.STATUS"
        const val EXTRA_STATUS = "status"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private lateinit var router: CommandRouter
    private var isRunning = false
    private var isListening = false
    private var restartScheduled = false
    private var hasAnnouncedListening = false
    private var lastCommand = ""
    private var lastCommandTime = 0L

    private val restartRunnable = Runnable {
        restartScheduled = false
        startListening()
    }

    override fun onCreate() {
        super.onCreate()
        router = CommandRouter(this)
        createNotificationChannel()
        startForeground(101, buildNotification("Ожидаю голосовую команду"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isRunning) {
            isRunning = true
            startListening()
        }
        return START_STICKY
    }

    // Keep one SpeechRecognizer instance alive. Recreating it after every phrase
    // causes unnecessary service churn and can produce repeated system sounds.
    private fun ensureRecognizer(): Boolean {
        if (recognizer != null) return true
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            publishStatus("Не найден сервис распознавания речи. Проверь приложение Google и русский языковой пакет.")
            scheduleRestart(5000L)
            return false
        }
        return try {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(listener)
            }
            true
        } catch (_: Exception) {
            publishStatus("Не удалось создать распознаватель речи.")
            scheduleRestart(3000L)
            false
        }
    }

    private fun startListening() {
        if (!isRunning || isListening || restartScheduled) return
        if (!ensureRecognizer()) return

        val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)

            // Give the user time to think and speak; silence is normal while waiting.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3500L)
        }

        try {
            isListening = true
            recognizer?.startListening(speechIntent)
            if (!hasAnnouncedListening) {
                hasAnnouncedListening = true
                publishStatus("Ожидаю голосовую команду")
            }
        } catch (_: Exception) {
            isListening = false
            recreateRecognizer()
            scheduleRestart(1200L)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!isRunning || restartScheduled) return
        restartScheduled = true
        handler.postDelayed(restartRunnable, delayMs)
    }

    private fun recreateRecognizer() {
        isListening = false
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            isListening = false
            val alternatives = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val text = alternatives
                ?.firstOrNull()
                ?.lowercase(Locale("ru", "RU"))
                ?.replace(Regex("[^а-яёa-z0-9 ]"), " ")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                .orEmpty()

            if (text.isNotBlank()) {
                val now = System.currentTimeMillis()
                if (text != lastCommand || now - lastCommandTime > 1500L) {
                    lastCommand = text
                    lastCommandTime = now
                    val result = router.execute(text)
                    publishStatus(result)
                }
            }
            scheduleRestart(350L)
        }

        override fun onError(error: Int) {
            isListening = false

            // No speech / no match simply means the user is still thinking.
            // Do not show an error, toast, or change the notification for silence.
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    scheduleRestart(250L)
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    scheduleRestart(900L)
                }
                SpeechRecognizer.ERROR_CLIENT -> {
                    recreateRecognizer()
                    scheduleRestart(700L)
                }
                else -> {
                    publishStatus(errorMessage(error))
                    if (error == SpeechRecognizer.ERROR_AUDIO ||
                        error == SpeechRecognizer.ERROR_SERVER) {
                        recreateRecognizer()
                    }
                    scheduleRestart(1200L)
                }
            }
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun errorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "Ошибка микрофона. Проверь разрешение и работу микрофона."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет разрешения на микрофон."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Нет связи с сервисом распознавания речи."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Распознаватель занят, продолжаю ожидание."
        SpeechRecognizer.ERROR_SERVER -> "Временная ошибка сервиса распознавания."
        else -> "Ошибка распознавания речи: $error"
    }

    private fun publishStatus(message: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(101, buildNotification(message))
        sendBroadcast(Intent(ACTION_STATUS).putExtra(EXTRA_STATUS, message))
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Голосовое управление телефоном",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setSound(null, null)
            enableVibration(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Голосовое управление")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        isListening = false
        restartScheduled = false
        handler.removeCallbacksAndMessages(null)
        recreateRecognizer()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
