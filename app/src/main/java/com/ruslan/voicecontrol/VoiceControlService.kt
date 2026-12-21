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
import com.k2fsa.sherpa.onnx.*
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/** Continuous microphone capture; sherpa-onnx/VAD processes speech without Android SpeechRecognizer restarts or audio-focus requests. */
class VoiceControlService : Service() {
    companion object {
        const val CHANNEL_ID = "ruslan_voice_channel"
        const val ACTION_STATUS = "com.ruslan.voicecontrol.STATUS"
        const val EXTRA_STATUS = "status"
        private const val RATE = 16000
        private const val WINDOW = 512
        private const val MODEL_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2"
        private const val VAD_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
        private const val SPEAKER_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val decoder = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(2), ThreadPoolExecutor.DiscardOldestPolicy())
    private lateinit var router: CommandRouter
    @Volatile private var running = false
    @Volatile private var recorder: AudioRecord? = null
    private var started = false
    private var recognizer: OfflineRecognizer? = null
    private var vad: Vad? = null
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
            setSound(null, null)
            enableVibration(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        startForeground(101, notification("Подготовка локального движка…"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) {
            started = true
            running = true
            worker.execute { runEngine() }
        }
        return START_STICKY
    }

    private fun runEngine() {
        try {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                publish("Нет разрешения на микрофон.")
                stopSelf()
                return
            }
            val dir = File(filesDir, "sherpa_whisper_base")
            val vadFile = File(filesDir, "silero_vad.onnx")
            if (!modelReady(dir) || !vadFile.exists() || vadFile.length() < 100_000L) {
                publish("Первый запуск: загружаю языковую модель Whisper Base (около 200 МБ). Нужен интернет.")
                if (!modelReady(dir)) installModel(dir)
                if (!vadFile.exists() || vadFile.length() < 100_000L) download(VAD_URL, vadFile)
            }
            val lang = getSharedPreferences("voice_settings", MODE_PRIVATE).getString("recognition_language", "ru") ?: "ru"
            val whisper = OfflineWhisperModelConfig().apply {
                encoder = File(dir, "base-encoder.int8.onnx").absolutePath
                decoder = File(dir, "base-decoder.int8.onnx").absolutePath
                language = if (lang == "uk") "uk" else "ru"
                task = "transcribe"
            }
            val model = OfflineModelConfig().apply {
                this.whisper = whisper
                tokens = File(dir, "base-tokens.txt").absolutePath
                numThreads = max(2, min(4, Runtime.getRuntime().availableProcessors()))
                debug = false
                provider = "cpu"
                modelType = "whisper"
            }
            val recognizerConfig = OfflineRecognizerConfig().apply {
                modelConfig = model
                decodingMethod = "greedy_search"
            }
            recognizer = OfflineRecognizer(config = recognizerConfig)

            val silero = SileroVadModelConfig().apply {
                this.model = vadFile.absolutePath
                threshold = 0.58f
                minSilenceDuration = 0.45f
                minSpeechDuration = 0.30f
                windowSize = WINDOW
                maxSpeechDuration = 7.0f
            }
            val vadConfig = VadModelConfig().apply {
                sileroVadModelConfig = silero
                sampleRate = RATE
                numThreads = 1
                debug = false
                provider = "cpu"
            }
            vad = Vad(config = vadConfig)
            initSpeakerVerification()
            captureLoop()
        } catch (e: Exception) {
            publish("Ошибка голосового движка: ${e.message ?: "не удалось запустить"}. Проверь интернет и перезапусти управление.")
            running = false
            stopSelf()
        } finally {
            stopCapture()
            decoder.shutdown()
            try { decoder.awaitTermination(20, TimeUnit.SECONDS) } catch (_: Exception) { decoder.shutdownNow() }
            try { vad?.release() } catch (_: Exception) {}
            vad = null
            try { recognizer?.release() } catch (_: Exception) {}
            recognizer = null
            try { speakerExtractor?.release() } catch (_: Exception) {}
            speakerExtractor = null
            speakerProfile = null
        }
    }

    private fun captureLoop() {
        val minBytes = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBytes <= 0) throw IllegalStateException("Микрофон не поддерживает 16 кГц")
        val input = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBytes * 2, WINDOW * 16))
        if (input.state != AudioRecord.STATE_INITIALIZED) {
            input.release()
            throw IllegalStateException("Не удалось открыть микрофон")
        }
        recorder = input
        try { if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(input.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
        try { if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(input.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}

        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        input.startRecording()
        publish("Wake-AK слушает. Движок работает без перезапуска и не запрашивает аудиофокус.")
        val pcm = ShortArray(WINDOW)
        val floats = FloatArray(WINDOW)
        while (running) {
            var filled = 0
            while (filled < WINDOW && running) {
                val n = input.read(pcm, filled, WINDOW - filled, AudioRecord.READ_BLOCKING)
                if (n < 0) {
                    if (running) throw IllegalStateException("Ошибка чтения микрофона: $n")
                    break
                }
                if (n > 0) filled += n
            }
            if (!running) break
            if (filled != WINDOW) continue
            for (i in 0 until WINDOW) floats[i] = pcm[i] / 32768.0f
            val detector = vad ?: break
            detector.acceptWaveform(floats)
            while (!detector.empty()) {
                val samples = detector.front().samples
                if (samples.isNotEmpty() && running) {
                    try { decoder.execute { decodeSegment(samples.copyOf()) } } catch (_: Exception) {}
                }
                detector.pop()
            }
        }
    }

    private fun decodeSegment(samples: FloatArray) {
        val profile = speakerProfile
        if (profile != null) {
            val verifier = speakerExtractor ?: return
            // Very short utterances do not contain enough speaker information; fail closed.
            if (samples.size < RATE * 2) return
            val speakerStream = verifier.createStream()
            val accepted = try {
                speakerStream.acceptWaveform(samples, sampleRate = RATE)
                speakerStream.inputFinished()
                if (!verifier.isReady(speakerStream)) false
                else cosineSimilarity(verifier.compute(speakerStream), profile) >= 0.52f
            } finally { speakerStream.release() }
            if (!accepted) return
        }
        val engine = recognizer ?: return
        val stream = engine.createStream()
        try {
            stream.acceptWaveform(samples, RATE)
            engine.decode(stream)
            val text = engine.getResult(stream).text.lowercase(Locale.ROOT)
                .replace(Regex("[^а-яёіїєґa-z0-9 ]"), " ")
                .replace(Regex("\\s+"), " ").trim()
            if (text.isBlank()) return
            val now = System.currentTimeMillis()
            if (text == lastText && now - lastAt < 2200L) return
            lastText = text
            lastAt = now
            main.post {
                if (running) publish("Распознано: «$text». ${router.execute(text)}")
            }
        } finally {
            stream.release()
        }
    }

    private fun initSpeakerVerification() {
        val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
        if (!prefs.getBoolean("speaker_verification_enabled", false)) return
        val raw = prefs.getString("speaker_embedding", null)
            ?: throw IllegalStateException("Включена проверка голоса, но профиль не найден. Запиши голос заново в настройках.")
        val json = org.json.JSONArray(raw)
        if (json.length() < 32) throw IllegalStateException("Голосовой профиль повреждён. Запиши голос заново.")
        val profile = FloatArray(json.length()) { json.getDouble(it).toFloat() }
        val modelFile = File(filesDir, "speaker-eres2net.onnx")
        if (!modelFile.exists() || modelFile.length() < 1_000_000L) {
            publish("Загружаю локальную модель проверки говорящего…")
            download(SPEAKER_URL, modelFile)
        }
        val extractor = SpeakerEmbeddingExtractor(config = SpeakerEmbeddingExtractorConfig(
            model = modelFile.absolutePath, numThreads = 2, debug = false, provider = "cpu"
        ))
        if (extractor.dim() != profile.size) {
            extractor.release()
            throw IllegalStateException("Размер голосового профиля не совпадает с моделью. Запиши голос заново.")
        }
        speakerExtractor = extractor
        speakerProfile = profile
        publish("Проверка твоего голоса включена. Короткие фразы могут требовать повторения.")
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return -1f
        var dot = 0.0
        var aa = 0.0
        var bb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            aa += a[i] * a[i]
            bb += b[i] * b[i]
        }
        if (aa <= 0.0 || bb <= 0.0) return -1f
        return (dot / kotlin.math.sqrt(aa * bb)).toFloat()
    }

    private fun modelReady(dir: File): Boolean =
        File(dir, "base-encoder.int8.onnx").let { it.exists() && it.length() > 1_000_000L } &&
        File(dir, "base-decoder.int8.onnx").let { it.exists() && it.length() > 1_000_000L } &&
        File(dir, "base-tokens.txt").let { it.exists() && it.length() > 10_000L }

    private fun installModel(dir: File) {
        dir.deleteRecursively()
        if (!dir.mkdirs() && !dir.exists()) throw IllegalStateException("Не удалось создать папку модели")
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000; readTimeout = 60000; instanceFollowRedirects = true
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) throw IllegalStateException("Ошибка загрузки модели: HTTP ${connection.responseCode}")
            TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(connection.inputStream))).use { tar ->
                val needed = setOf("base-encoder.int8.onnx", "base-decoder.int8.onnx", "base-tokens.txt")
                var entry = tar.nextTarEntry
                while (entry != null) {
                    if (entry.isFile) {
                        val name = entry.name.substringAfterLast('/')
                        if (name in needed) FileOutputStream(File(dir, name)).use { tar.copyTo(it) }
                    }
                    entry = tar.nextTarEntry
                }
            }
        } finally { connection.disconnect() }
        if (!modelReady(dir)) {
            dir.deleteRecursively()
            throw IllegalStateException("Модель загрузилась не полностью. Повтори запуск при стабильном интернете.")
        }
    }

    private fun download(url: String, destination: File) {
        val part = File(destination.parentFile, destination.name + ".part")
        part.delete()
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000; readTimeout = 60000; instanceFollowRedirects = true
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) throw IllegalStateException("Не удалось загрузить файл VAD")
            connection.inputStream.use { input -> FileOutputStream(part).use { input.copyTo(it) } }
            if (part.length() < 100_000L || !part.renameTo(destination)) throw IllegalStateException("Файл VAD загружен не полностью")
        } finally { connection.disconnect(); part.delete() }
    }

    private fun stopCapture() {
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { aec?.release() } catch (_: Exception) {}
        aec = null
        try { ns?.release() } catch (_: Exception) {}
        ns = null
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

    override fun onDestroy() {
        running = false
        stopCapture()
        worker.shutdownNow()
        decoder.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}