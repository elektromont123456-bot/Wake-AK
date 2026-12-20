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
        private const val WAKE_WORD = "руслан"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private lateinit var verifier: VoiceprintVerifier
    private lateinit var router: CommandRouter
    private var awaitingCommand = false
    private var isRunning = false

    override fun onCreate() {
        super.onCreate()
        verifier = VoiceprintVerifier(this)
        router = CommandRouter(this)
        createNotificationChannel()
        startForeground(101, buildNotification("Ожидание пароля «Руслан»..."))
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
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(listener)
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            recognizer?.startListening(intent)
        } catch (_: Exception) {
            scheduleRestart(1500L)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ startListening() }, delayMs)
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val text = matches.firstOrNull()?.lowercase(Locale("ru", "RU")).orEmpty()
            if (text.isNotBlank()) {
                handleRecognizedText(text)
            }
            scheduleRestart(400L)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.lowercase(Locale("ru", "RU")).orEmpty()
            if (!awaitingCommand && text.contains(WAKE_WORD)) {
                handleRecognizedText(text)
            }
        }

        override fun onError(error: Int) {
            scheduleRestart(1000L)
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun handleRecognizedText(text: String) {
        if (!awaitingCommand && text.contains(WAKE_WORD)) {
            awaitingCommand = true
            val afterWake = text.substringAfter(WAKE_WORD).trim()
            publishStatus("Активировано «Руслан». Скажите команду...")
            if (afterWake.length >= 2) {
                runCommand(afterWake)
            }
            return
        }

        if (awaitingCommand) {
            runCommand(text)
            }
            awaitingCommand = true
            val afterWake = text.substringAfter(WAKE_WORD).trim()
            publishStatus("Активировано «Руслан» (%.2f). Скажите команду...".format(score))
            if (afterWake.length >= 2) {
                runCommand(afterWake)
            }
            return
        }

        if (awaitingCommand) {
            runCommand(text)
        }
    }

    private fun runCommand(command: String) {
        awaitingCommand = false
        val result = router.execute(command)
        publishStatus(result)
    }

    private fun publishStatus(message: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(101, buildNotification(message))
        sendBroadcast(Intent(ACTION_STATUS).putExtra(EXTRA_STATUS, message))
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Голосовое управление Руслан",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Руслан — голосовой контроль")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
