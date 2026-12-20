package com.ruslan.voicecontrol

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/**
 * Continuous offline voice recognition.
 *
 * Unlike Android SpeechRecognizer, Vosk reads microphone frames continuously:
 * it does not restart recognition every few seconds, play recognizer beeps,
 * or repeatedly request audio focus from media players.
 */
class VoiceControlService : Service() {

    companion object {
        const val CHANNEL_ID = "ruslan_voice_channel"
        const val ACTION_STATUS = "com.ruslan.voicecontrol.STATUS"
        const val EXTRA_STATUS = "status"

        private const val MODEL_URL =
            "https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip"
        private const val MODEL_DIR_NAME = "vosk-model-small-ru-0.22"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var router: CommandRouter

    @Volatile private var isRunning = false
    @Volatile private var model: Model? = null
    @Volatile private var speechService: SpeechService? = null
    private var lastCommand = ""
    private var lastCommandTime = 0L
    private var hasAnnouncedListening = false
    @Volatile private var lastPartialStatusTime = 0L

    override fun onCreate() {
        super.onCreate()
        router = CommandRouter(this)
        createNotificationChannel()
        startForeground(101, buildNotification("Подготавливаю распознавание речи"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isRunning) {
            isRunning = true
            worker.execute { prepareModelAndStart() }
        }
        return START_STICKY
    }

    private fun prepareModelAndStart() {
        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            val modelDirectory = File(filesDir, MODEL_DIR_NAME)

            if (!isModelReady(modelDirectory)) {
                postStatus("Загружаю русскую модель распознавания (около 45 МБ, один раз)")
                downloadAndExtractModel(modelDirectory)
            }

            if (!isRunning) return

            val loadedModel = Model(modelDirectory.absolutePath)
            model = loadedModel
            startContinuousRecognition(loadedModel)
        } catch (e: Exception) {
            postStatus("Не удалось запустить распознавание: ${e.localizedMessage ?: "ошибка модели"}")
        }
    }

    private fun isModelReady(directory: File): Boolean {
        return File(directory, "am/final.mdl").isFile &&
            File(directory, "conf/model.conf").isFile &&
            File(directory, "graph").isDirectory
    }

    private fun downloadAndExtractModel(destination: File) {
        val archive = File(cacheDir, "vosk-model-ru.zip")
        val staging = File(filesDir, "vosk-model-installing")
        if (staging.exists()) staging.deleteRecursively()
        if (archive.exists()) archive.delete()

        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 60000
            instanceFollowRedirects = true
            requestMethod = "GET"
        }

        try {
            connection.connect()
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("сервер модели ответил ${connection.responseCode}")
            }
            connection.inputStream.use { input ->
                FileOutputStream(archive).use { output -> input.copyTo(output) }
            }
        } finally {
            connection.disconnect()
        }

        if (!isRunning) {
            archive.delete()
            return
        }

        staging.mkdirs()
        ZipInputStream(BufferedInputStream(archive.inputStream())).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val relative = entry.name.substringAfter('/', "")
                if (relative.isNotEmpty()) {
                    val outputFile = File(staging, relative)
                    val canonicalRoot = staging.canonicalPath + File.separator
                    if (!outputFile.canonicalPath.startsWith(canonicalRoot)) {
                        throw SecurityException("Недопустимый путь в архиве модели")
                    }
                    if (entry.isDirectory) {
                        outputFile.mkdirs()
                    } else {
                        outputFile.parentFile?.mkdirs()
                        FileOutputStream(outputFile).use { output -> zip.copyTo(output) }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        archive.delete()

        if (!isModelReady(staging)) {
            staging.deleteRecursively()
            throw IllegalStateException("архив модели неполный или повреждён")
        }
        if (destination.exists()) destination.deleteRecursively()
        if (!staging.renameTo(destination)) {
            staging.copyRecursively(destination, overwrite = true)
            staging.deleteRecursively()
        }
    }

    private fun startContinuousRecognition(loadedModel: Model) {
        if (!isRunning) return
        val recognizer = Recognizer(loadedModel, 16000.0f)
        val service = SpeechService(recognizer, 16000.0f)
        speechService = service
        service.startListening(object : org.vosk.android.RecognitionListener {
            override fun onResult(hypothesis: String?) {
                handleRecognizedText(hypothesis)
            }

            override fun onPartialResult(hypothesis: String?) {
                // Show live diagnostic feedback without executing incomplete commands.
                val partial = extractRecognizedText(hypothesis, "partial")
                val now = System.currentTimeMillis()
                if (partial.isNotBlank() && now - lastPartialStatusTime >= 700L) {
                    lastPartialStatusTime = now
                    postStatus("Слышу: $partial")
                }
            }

            override fun onFinalResult(hypothesis: String?) {
                handleRecognizedText(hypothesis)
            }

            override fun onError(exception: Exception?) {
                if (isRunning) {
                    postStatus("Ошибка микрофона: ${exception?.localizedMessage ?: "неизвестная ошибка"}")
                }
            }

            override fun onTimeout() {
                // Vosk's microphone service normally stays active until stopped.
                // No periodic restart is required here.
            }
        })
        if (!hasAnnouncedListening) {
            hasAnnouncedListening = true
            postStatus("Микрофон запущен. Скажи команду; во время речи должно появиться «Слышу…»")
        }
    }

    private fun extractRecognizedText(hypothesis: String?, field: String = "text"): String {
        if (hypothesis.isNullOrBlank()) return ""
        return try {
            JSONObject(hypothesis).optString(field).trim()
        } catch (_: Exception) {
            hypothesis.trim()
        }
    }

    private fun handleRecognizedText(hypothesis: String?) {
        if (!isRunning || hypothesis.isNullOrBlank()) return
        val recognized = extractRecognizedText(hypothesis)
        val command = recognized.lowercase(java.util.Locale("ru", "RU"))
            .replace(Regex("[^а-яёa-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (command.isBlank()) return

        val now = System.currentTimeMillis()
        if (command == lastCommand && now - lastCommandTime < 1500L) return
        lastCommand = command
        lastCommandTime = now

        handler.post {
            if (!isRunning) return@post
            val result = router.execute(command)
            publishStatus("Распознано: «$command». $result")
        }
    }

    private fun postStatus(message: String) {
        handler.post {
            if (isRunning) publishStatus(message)
        }
    }

    private fun publishStatus(message: String) {
        getSystemService(NotificationManager::class.java)
            .notify(101, buildNotification(message))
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
        worker.shutdownNow()
        speechService?.stop()
        speechService?.shutdown()
        speechService = null
        model?.close()
        model = null
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
