package com.ruslan.voicecontrol

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

class VoiceControlService : Service() {
    companion object {
        const val CHANNEL_ID = "ruslan_voice_channel"
        const val ACTION_STATUS = "com.ruslan.voicecontrol.STATUS"
        const val EXTRA_STATUS = "status"
        @Volatile var active = false
        private const val RATE = 16000
        private const val FRAME = 320
        private const val SPEAKER_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"
    }
    private val main = Handler(Looper.getMainLooper())
    private val serviceWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val processingWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(2))
    private val pendingCommands = AtomicInteger(0)
    @Volatile private var running = false
    @Volatile private var recorder: AudioRecord? = null
    private var started = false
    private lateinit var router: CommandRouter
    private var speakerExtractor: SpeakerEmbeddingExtractor? = null
    @Volatile private var speakerProfile: FloatArray? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var lastText = ""
    private var lastAt = 0L

    override fun onCreate() {
        super.onCreate()
        router = CommandRouter(this)
        val channel = NotificationChannel(CHANNEL_ID, "Голосовое управление", NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null); enableVibration(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        startForeground(101, notification("Подготовка личного голосового движка…"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) {
            started = true; running = true; active = true
            serviceWorker.execute { runEngine() }
        }
        return START_STICKY
    }

    private fun runEngine() {
        try {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                throw IllegalStateException("Нет разрешения на микрофон.")
            initSpeakerVerification()
            captureLoop()
        } catch (e: Exception) {
            publish("Ошибка голосового управления: ${e.message ?: "неизвестная ошибка"}. Сервис остановлен.")
            running = false
            stopSelf()
        } finally {
            stopCapture()
            try { speakerExtractor?.release() } catch (_: Exception) {}
            speakerExtractor = null; speakerProfile = null
        }
    }

    // Audio capture is kept separate from speaker verification and command matching.
    // If Android invalidates the microphone session, reopen it instead of silently dying.
    private fun captureLoop() {
        var failures = 0
        while (running) {
            try {
                captureSession()
                failures = 0
            } catch (e: Exception) {
                if (!running) break
                failures++
                publish("Микрофон переподключается (попытка $failures): ${e.message ?: "сбой чтения"}.")
                if (failures >= 8) throw IllegalStateException("Микрофон не удаётся восстановить. Перезапусти управление.")
                try { Thread.sleep(700) } catch (_: InterruptedException) { if (!running) break }
            }
        }
    }

    private fun captureSession() {
        val minBytes = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBytes <= 0) throw IllegalStateException("Микрофон не поддерживает 16 кГц.")
        val input = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, max(minBytes * 3, FRAME * 30))
        if (input.state != AudioRecord.STATE_INITIALIZED) { input.release(); throw IllegalStateException("Не удалось открыть микрофон.") }
        recorder = input
        try { if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(input.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
        try { if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(input.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        try {
            input.startRecording()
            val templates = getSharedPreferences("voice_settings", MODE_PRIVATE).getString("personal_voice_commands", "[]") ?: "[]"
            val count = try { JSONArray(templates).length() } catch (_: Exception) { 0 }
            publish(if (count > 0) "Слушаю постоянно. Записанных команд: $count. Микрофон активен." else "Микрофон активен. Сначала запиши команды в разделе обучения.")
            val pcm = ShortArray(FRAME)
            val utterance = ArrayList<Float>(RATE * 4)
            val preRoll = java.util.ArrayDeque<FloatArray>()
            var speech = false
            var silenceFrames = 0
            var noiseFloor = 0.0025
            while (running) {
                val n = input.read(pcm, 0, FRAME, AudioRecord.READ_BLOCKING)
                if (n < 0) throw IllegalStateException("AudioRecord вернул код $n")
                if (n == 0) continue
                var sum = 0.0
                for (i in 0 until n) { val v = pcm[i] / 32768.0; sum += v * v }
                val rms = sqrt(sum / n)
                val threshold = max(0.0045, noiseFloor * 2.2)
                val frame = FloatArray(n) { pcm[it] / 32768.0f }
                if (!speech) {
                    if (rms > threshold) {
                        speech = true; silenceFrames = 0
                        while (preRoll.isNotEmpty()) {
                            val old = preRoll.removeFirst()
                            for (v in old) utterance.add(v)
                        }
                        for (v in frame) utterance.add(v)
                        publish("Слышу речь…")
                    } else {
                        noiseFloor = (noiseFloor * 0.97 + rms * 0.03).coerceIn(0.0005, 0.03)
                        preRoll.addLast(frame)
                        while (preRoll.size > 5) preRoll.removeFirst()
                    }
                } else {
                    for (v in frame) utterance.add(v)
                    if (rms > threshold) silenceFrames = 0 else silenceFrames++
                    if (silenceFrames >= 16 || utterance.size >= RATE * 4) {
                        val clip = utterance.toFloatArray()
                        utterance.clear(); speech = false; silenceFrames = 0
                        preRoll.clear()
                        if (clip.size >= RATE / 3) enqueueUtterance(clip)
                    }
                }
            }
        } finally {
            try { input.stop() } catch (_: Exception) {}
            try { input.release() } catch (_: Exception) {}
            if (recorder === input) recorder = null
            try { aec?.release() } catch (_: Exception) {}; aec = null
            try { ns?.release() } catch (_: Exception) {}; ns = null
        }
    }

    private fun enqueueUtterance(samples: FloatArray) {
        val queued = pendingCommands.incrementAndGet()
        if (queued > 3) {
            pendingCommands.decrementAndGet()
            publish("Команда не поставлена в очередь: обработчик занят. Повтори фразу через секунду.")
            return
        }
        try {
            processingWorker.execute {
                try { processUtterance(samples) }
                catch (e: Exception) { publish("Ошибка обработки команды: ${e.message ?: "неизвестная ошибка"}") }
                finally { pendingCommands.decrementAndGet() }
            }
        } catch (_: Exception) {
            pendingCommands.decrementAndGet()
            publish("Обработчик занят. Повтори команду.")
        }
    }

    private fun processUtterance(samples: FloatArray) {
        val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
        publish("Речь принята. Проверяю голос владельца…")
        if (prefs.getBoolean("speaker_verification_enabled", false)) {
            val profile = speakerProfile ?: run { publish("Профиль владельца не загружен."); return }
            val verifier = speakerExtractor ?: run { publish("Проверка владельца недоступна."); return }
            val stream = verifier.createStream()
            val accepted = try {
                stream.acceptWaveform(samples, sampleRate = RATE); stream.inputFinished()
                verifier.isReady(stream) && cosine(verifier.compute(stream), profile) >= 0.52f
            } catch (_: Exception) { false } finally { stream.release() }
            if (!accepted) { publish("Голос не совпал с профилем владельца. Команда отклонена."); return }
        }
        val profile = speakerProfile ?: run { publish("Профиль владельца не загружен. Команда отклонена."); return }
        val verifier = speakerExtractor ?: run { publish("Проверка владельца недоступна. Команда отклонена."); return }
        val stream = verifier.createStream()
        val accepted = try {
            stream.acceptWaveform(samples, sampleRate = RATE); stream.inputFinished()
            verifier.isReady(stream) && cosine(verifier.compute(stream), profile) >= 0.52f
        } catch (_: Exception) { false } finally { stream.release() }
        if (!accepted) { publish("Голос не совпал с профилем владельца. Команда отклонена."); return }
        publish("Голос владельца подтверждён. Сравниваю всю фразу с сохранёнными командами…")
        val features = PersonalCommandEngine.extract(samples)
        val phrase = PersonalCommandEngine.bestMatch(features,
            prefs.getString("personal_voice_commands", "[]") ?: "[]")
        if (phrase == null) { publish("Речь обработана, но подходящая команда не найдена."); return }
        val now = System.currentTimeMillis()
        if (phrase.equals(lastText, true) && now - lastAt < 1400L) {
            publish("Повтор команды «$phrase» пропущен.")
            return
        }
        lastText = phrase; lastAt = now
        publish("Распознано: «$phrase». Передаю в программу…")
        main.post {
            if (running) {
                val result = try { router.execute(phrase) } catch (e: Exception) { "Ошибка выполнения: ${e.message ?: "неизвестная ошибка"}" }
                publish("Выполнено: «$phrase» — $result")
            }
        }
    }

    private fun initSpeakerVerification() {
        val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
        // Owner verification is mandatory. Never start command execution without a saved owner profile.
        val raw = prefs.getString("speaker_embedding", null)
            ?: throw IllegalStateException("Сначала запиши 10-секундный голосовой профиль владельца в настройках.")
        val json = JSONArray(raw)
        if (json.length() < 32) throw IllegalStateException("Голосовой профиль повреждён. Запиши его заново.")
        val profile = FloatArray(json.length()) { json.getDouble(it).toFloat() }
        val modelFile = File(filesDir, "speaker-eres2net.onnx")
        if (!modelFile.exists() || modelFile.length() < 1_000_000L) {
            publish("Загружаю модель 3D-Speaker для проверки владельца…")
            download(SPEAKER_URL, modelFile)
        }
        val extractor = SpeakerEmbeddingExtractor(config = SpeakerEmbeddingExtractorConfig(
            model = modelFile.absolutePath, numThreads = 2, debug = false, provider = "cpu"))
        if (extractor.dim() != profile.size) {
            extractor.release()
            throw IllegalStateException("Профиль голоса не совпадает с моделью. Запиши его заново.")
        }
        speakerExtractor = extractor; speakerProfile = profile
        publish("Проверка голоса владельца готова. Все команды будут проверяться по полному образцу.")
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return -1f
        var dot = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
        return if (aa <= 0.0 || bb <= 0.0) -1f else (dot / sqrt(aa * bb)).toFloat()
    }

    private fun download(url: String, destination: File) {
        val part = File(filesDir, destination.name + ".part")
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000; readTimeout = 60000; instanceFollowRedirects = true
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) throw IllegalStateException("Не удалось загрузить модель проверки голоса: HTTP ${connection.responseCode}")
            connection.inputStream.use { input -> FileOutputStream(part).use { input.copyTo(it) } }
            if (part.length() < 1_000_000L || !part.renameTo(destination)) throw IllegalStateException("Модель проверки голоса загрузилась не полностью.")
        } finally { connection.disconnect(); part.delete() }
    }

    private fun stopCapture() {
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { aec?.release() } catch (_: Exception) {}; aec = null
        try { ns?.release() } catch (_: Exception) {}; ns = null
    }

    private fun notification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID).setContentTitle("Wake-AK — голосовое управление")
            .setContentText(message).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true).build()

    private fun publish(message: String) {
        main.post {
            val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
            val history = try { JSONArray(prefs.getString("command_processing_log", "[]")) } catch (_: Exception) { JSONArray() }
            history.put(JSONObject().put("time", System.currentTimeMillis()).put("message", message))
            val trimmed = JSONArray()
            for (i in max(0, history.length() - 50) until history.length()) trimmed.put(history.getJSONObject(i))
            prefs.edit().putString("command_processing_log", trimmed.toString()).apply()
            getSystemService(NotificationManager::class.java).notify(101, notification(message))
            sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS, message))
        }
    }

    override fun onDestroy() {
        running = false; active = false
        stopCapture()
        serviceWorker.shutdownNow(); processingWorker.shutdownNow()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}