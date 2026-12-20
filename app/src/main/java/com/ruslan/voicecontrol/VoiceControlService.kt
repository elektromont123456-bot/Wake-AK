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
    private var lastCommand = ""
    private var lastCommandTime = 0L

    override fun onCreate() {
        super.onCreate()
        router = CommandRouter(this)
        createNotificationChannel()
        startForeground(101, buildNotification("Запускаю распознавание речи..."))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isRunning) {
            isRunning = true
            startListening()
        }
        return START_STICKY
    }

    private fun startListening() {
        if (!isRunning) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            publishStatus("На телефоне не найден сервис распознавания речи. Установите/включите приложение Google и русский офлайн-пакет.")
            scheduleRestart(5000L)
            return
        }

        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(listener)
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            recognizer?.startListening(intent)
            publishStatus("Слушаю команды. Голосовой пароль не требуется.")
        } catch (e: Exception) {
            publishStatus("Не удалось запустить микрофон: ${e.localizedMessage ?: "ошибка"}")
            scheduleRestart(2000L)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!isRunning) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ startListening() }, delayMs)
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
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
                    publishStatus("Распознано: $text")
                    val result = router.execute(text)
                    publishStatus(result)
                }
            }
            scheduleRestart(700L)
        }

        override fun onError(error: Int) {
            publishStatus(errorMessage(error))
            scheduleRestart(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1800L else 1000L)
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
        SpeechRecognizer.ERROR_AUDIO -> "Ошибка аудиозаписи. Проверьте микрофон."
        SpeechRecognizer.ERROR_CLIENT -> "Ошибка клиента распознавания речи."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет разрешения на микрофон."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Проблема с сетью или сервером распознавания."
        SpeechRecognizer.ERROR_NO_MATCH -> "Речь не распознана. Повторите команду."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Не услышал речь. Скажите команду."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Распознаватель занят, повторяю запуск."
        SpeechRecognizer.ERROR_SERVER -> "Ошибка сервера распознавания."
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
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Голосовое управление")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
