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
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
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
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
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
        if (!started) { started = true; running = true; active = true; worker.execute { runEngine() } }
        return START_STICKY
    }

    private fun runEngine() {
        try {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                throw IllegalStateException("Нет разрешения на микрофон.")
            initSpeakerVerification()
            captureLoop()
        } catch (e: Exception) {
            publish("Голосовой движок остановлен: ${e.message ?: "ошибка запуска"}")
            running = false
            stopSelf()
        } finally {
            stopCapture()
            try { speakerExtractor?.release() } catch (_: Exception) {}
            speakerExtractor = null; speakerProfile = null
        }
    }

    private fun captureLoop() {
        val minBytes = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBytes <= 0) throw IllegalStateException("Микрофон не поддерживает 16 кГц.")
        val input = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, max(minBytes * 2, FRAME * 20))
        if (input.state != AudioRecord.STATE_INITIALIZED) { input.release(); throw IllegalStateException("Не удалось открыть микрофон.") }
        recorder = input
        try { if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(input.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
        try { if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(input.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        input.startRecording()
        val templates = getSharedPreferences("voice_settings", MODE_PRIVATE).getString("personal_voice_commands", "[]") ?: "[]"
        val count = try { JSONArray(templates).length() } catch (_: Exception) { 0 }
        publish(if (count > 0) "Wake-AK слушает постоянно. Личных команд: $count." else "Микрофон включён. Сначала запиши команды в разделе обучения.")
        val pcm = ShortArray(FRAME)
        val utterance = ArrayList<Float>(RATE * 5)
        var speech = false
        var silenceFrames = 0
        var noiseFloor = 0.0025
        while (running) {
            val n = input.read(pcm, 0, FRAME, AudioRecord.READ_BLOCKING)
            if (n < 0) { if (running) throw IllegalStateException("Ошибка микрофона: $n"); break }
            if (n != FRAME) continue
            var sum = 0.0
            for (i in 0 until n) { val v = pcm[i] / 32768.0; sum += v * v }
            val rms = sqrt(sum / n)
            if (!speech) noiseFloor = (noiseFloor * 0.96 + rms * 0.04).coerceIn(0.0005, 0.03)
            val threshold = max(0.009, noiseFloor * 2.8)
            if (rms > threshold) {
                speech = true; silenceFrames = 0
                for (i in 0 until n) utterance.add(pcm[i] / 32768.0f)
            } else if (speech) {
                silenceFrames++
                for (i in 0 until n) utterance.add(pcm[i] / 32768.0f)
                if (silenceFrames >= 28 || utterance.size >= RATE * 5) {
                    val clip = utterance.toFloatArray()
                    utterance.clear(); speech = false; silenceFrames = 0
                    if (clip.size >= RATE / 3) processUtterance(clip)
                }
            }
        }
    }

    private fun processUtterance(samples: FloatArray) {
        val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
        if (prefs.getBoolean("speaker_verification_enabled", false)) {
            val profile = speakerProfile ?: return
            val verifier = speakerExtractor ?: return
            val stream = verifier.createStream()
            val accepted = try {
                stream.acceptWaveform(samples, sampleRate = RATE); stream.inputFinished()
                verifier.isReady(stream) && cosine(verifier.compute(stream), profile) >= 0.52f
            } catch (_: Exception) { false } finally { stream.release() }
            if (!accepted) return
        }
        val features = PersonalCommandEngine.extract(samples)
        val phrase = PersonalCommandEngine.bestMatch(features,
            prefs.getString("personal_voice_commands", "[]") ?: "[]") ?: return
        val now = System.currentTimeMillis()
        if (phrase.equals(lastText, true) && now - lastAt < 2200L) return
        lastText = phrase; lastAt = now
        main.post {
            if (running) publish("Команда: «$phrase». ${router.execute(phrase)}")
        }
    }

    private fun initSpeakerVerification() {
        val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
        if (!prefs.getBoolean("speaker_verification_enabled", false)) {
            throw IllegalStateException("Для защиты команд сначала запиши свой голосовой профиль в настройках.")
        }
        val raw = prefs.getString("speaker_embedding", null) ?: throw IllegalStateException("Сначала запиши голосовой профиль владельца.")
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
        publish("Проверка голоса владельца включена.")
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
            getSystemService(NotificationManager::class.java).notify(101, notification(message))
            sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS, message))
        }
    }
    override fun onDestroy() { running = false; active = false; stopCapture(); worker.shutdownNow(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}