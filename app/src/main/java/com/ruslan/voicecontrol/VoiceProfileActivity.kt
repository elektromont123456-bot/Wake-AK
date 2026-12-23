package com.ruslan.voicecontrol

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.sqrt

class VoiceProfileActivity : AppCompatActivity() {
    companion object {
        private const val RATE = 16000
        private const val RECORD_SECONDS = 10
        private const val MODEL_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"
        private const val MODEL_FILE = "speaker-eres2net.onnx"
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var timer: TextView
    private lateinit var recordButton: Button
    private lateinit var saveButton: Button
    private lateinit var playButton: Button
    private var pendingEmbedding: FloatArray? = null
    private var recordedPcm: ShortArray? = null
    @Volatile private var recording = false
    private var countdownStartedAt = 0L
    private val tick = object : Runnable {
        override fun run() {
            if (!recording) return
            val elapsed = ((SystemClock.elapsedRealtime() - countdownStartedAt) / 1000L).toInt()
            val left = (RECORD_SECONDS - elapsed).coerceAtLeast(0)
            timer.text = "Осталось: $left сек."
            if (left > 0) main.postDelayed(this, 200)
        }
    }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startEnrollment() else status.text = "Нужно разрешение на микрофон."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 28, 28, 24)
        }
        root.addView(TextView(this).apply {
            text = "ГОЛОСОВОЙ ПАРОЛЬ WAKE-AK"
            textSize = 21f
        })
        root.addView(TextView(this).apply {
            text = "Нажми «Начать запись» и говори обычным голосом до конца отсчёта. Лучше произнести несколько разных предложений. После записи можно прослушать образец и отдельно подтвердить сохранение."
            textSize = 15f
            setPadding(0, 14, 0, 14)
        })
        timer = TextView(this).apply {
            text = "10"
            textSize = 36f
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 12)
        }
        root.addView(timer)
        status = TextView(this).apply {
            text = if (hasProfile()) "Сохранённый голосовой пароль найден. Новая запись не заменит его без подтверждения." else "Голосовой пароль ещё не создан."
            textSize = 14f
            setPadding(0, 8, 0, 14)
        }
        root.addView(status)
        recordButton = Button(this).apply {
            text = "Начать запись — 10 секунд"
            setOnClickListener {
                if (ContextCompat.checkSelfPermission(this@VoiceProfileActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startEnrollment()
                else permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        root.addView(recordButton)
        playButton = Button(this).apply {
            text = "Прослушать записанный голос"
            visibility = View.GONE
            setOnClickListener { playRecording() }
        }
        root.addView(playButton)
        saveButton = Button(this).apply {
            text = "Сохранить голосовой пароль"
            visibility = View.GONE
            setOnClickListener { confirmSave() }
        }
        root.addView(saveButton)
        root.addView(Button(this).apply {
            text = "Перезаписать"
            setOnClickListener {
                pendingEmbedding = null
                recordedPcm = null
                saveButton.visibility = View.GONE
                playButton.visibility = View.GONE
                timer.text = "10"
                status.text = "Можно записать голос заново. Старый сохранённый профиль пока не изменён."
            }
        })
        root.addView(Button(this).apply {
            text = "Удалить сохранённый голосовой пароль"
            setOnClickListener {
                AlertDialog.Builder(this@VoiceProfileActivity)
                    .setTitle("Удалить голосовой пароль?")
                    .setMessage("Проверка говорящего будет выключена.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Удалить") { _, _ ->
                        getSharedPreferences("voice_settings", MODE_PRIVATE).edit()
                            .remove("speaker_embedding").putBoolean("speaker_verification_enabled", false).apply()
                        pendingEmbedding = null
                        saveButton.visibility = View.GONE
                        status.text = "Сохранённый голосовой пароль удалён. Перезапусти голосовое управление."
                    }.show()
            }
        })
        root.addView(Button(this).apply { text = "Назад"; setOnClickListener { finish() } })
        setContentView(root)
    }

    private fun hasProfile(): Boolean =
        !getSharedPreferences("voice_settings", MODE_PRIVATE).getString("speaker_embedding", null).isNullOrBlank()

    private fun startEnrollment() {
        if (recording) return
        recordButton.isEnabled = false
        saveButton.visibility = View.GONE
        playButton.visibility = View.GONE
        pendingEmbedding = null
        status.text = "Проверяю модель голосового профиля…"
        thread(name = "voice-enrollment") {
            var extractor: SpeakerEmbeddingExtractor? = null
            var audio: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            try {
                val model = File(filesDir, MODEL_FILE)
                if (!model.exists() || model.length() < 1_000_000L) {
                    runOnUiThread { status.text = "Загружаю модель проверки голоса. Это делается один раз…" }
                    downloadModel(model)
                }
                val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minBuffer <= 0) throw IllegalStateException("Микрофон не поддерживает 16 кГц.")
                audio = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer * 2, RATE * 2))
                if (audio.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Не удалось открыть микрофон.")
                try { if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(audio.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
                try { if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(audio.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
                val pcm = ShortArray(RATE * RECORD_SECONDS)
                audio.startRecording()
                recording = true
                countdownStartedAt = SystemClock.elapsedRealtime()
                runOnUiThread {
                    timer.text = "Осталось: 10 сек."
                    status.text = "ИДЁТ ЗАПИСЬ. Говори обычным голосом."
                    main.removeCallbacks(tick)
                    main.post(tick)
                }
                var offset = 0
                while (offset < pcm.size && recording) {
                    val n = audio.read(pcm, offset, pcm.size - offset, AudioRecord.READ_BLOCKING)
                    if (n < 0) throw IllegalStateException("Ошибка чтения микрофона: $n")
                    if (n > 0) offset += n
                }
                recording = false
                main.removeCallbacks(tick)
                try { audio.stop() } catch (_: Exception) {}
                audio.release()
                audio = null
                if (offset < pcm.size) throw IllegalStateException("Запись остановлена раньше времени.")
                val samples = FloatArray(pcm.size) { pcm[it] / 32768.0f }
                val speech = trimProfileSilence(samples)
                if (speech.size < RATE * 2) throw IllegalStateException("В записи найдено меньше двух секунд отчётливой речи. Повтори 10-секундную запись, говоря почти непрерывно.")
                val rms = sqrt(speech.sumOf { it.toDouble() * it } / speech.size).toFloat()
                if (rms < 0.006f) throw IllegalStateException("Голос слишком тихий. Повтори запись ближе к микрофону.")
                runOnUiThread { timer.text = "10 секунд — готово"; status.text = "Выделено речи: ${speech.size / RATE} сек. Создаю профиль только по речи, без длинных пауз…" }
                extractor = SpeakerEmbeddingExtractor(config = SpeakerEmbeddingExtractorConfig(
                    model = model.absolutePath, numThreads = 2, debug = false, provider = "cpu"
                ))
                val stream = extractor.createStream()
                val embedding = try {
                    stream.acceptWaveform(speech, sampleRate = RATE)
                    stream.inputFinished()
                    if (!extractor.isReady(stream)) throw IllegalStateException("Модель не смогла обработать запись. Попробуй говорить непрерывнее.")
                    extractor.compute(stream)
                } finally { stream.release() }
                if (embedding.isEmpty()) throw IllegalStateException("Не удалось создать голосовой шаблон.")
                pendingEmbedding = embedding
                recordedPcm = pcm
                runOnUiThread {
                    status.text = "Образец записан и обработан. Прослушай его, затем нажми «Сохранить голосовой пароль». Старый профиль пока сохранён."
                    playButton.visibility = View.VISIBLE
                    saveButton.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                recording = false
                main.removeCallbacks(tick)
                runOnUiThread {
                    timer.text = "10"
                    status.text = "Запись не сохранена: ${e.message ?: "ошибка"}. Попробуй ещё раз."
                }
            } finally {
                recording = false
                main.removeCallbacks(tick)
                try { audio?.stop() } catch (_: Exception) {}
                try { audio?.release() } catch (_: Exception) {}
                try { extractor?.release() } catch (_: Exception) {}
                try { aec?.release() } catch (_: Exception) {}; try { ns?.release() } catch (_: Exception) {}
                runOnUiThread { recordButton.isEnabled = true }
            }
        }
    }

    private fun playRecording() {
        val pcm = recordedPcm ?: return
        playButton.isEnabled = false
        thread(name = "voice-preview") {
            var track: AudioTrack? = null
            try {
                val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(maxOf(min, pcm.size * 2))
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(RECORD_SECONDS * 1000L + 250L)
            } catch (_: Exception) {
            } finally {
                try { track?.stop() } catch (_: Exception) {}
                try { track?.release() } catch (_: Exception) {}
                runOnUiThread { playButton.isEnabled = true }
            }
        }
    }

    private fun confirmSave() {
        val embedding = pendingEmbedding ?: return
        AlertDialog.Builder(this)
            .setTitle("Сохранить голосовой пароль?")
            .setMessage("Будет сохранён математический шаблон голоса. Сама аудиозапись после закрытия экрана не сохраняется. Новый шаблон заменит предыдущий.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить") { _, _ ->
                val json = JSONArray()
                embedding.forEach { json.put(it.toDouble()) }
                getSharedPreferences("voice_settings", MODE_PRIVATE).edit()
                    .putString("speaker_embedding", json.toString())
                    .putBoolean("speaker_verification_enabled", true)
                    .apply()
                pendingEmbedding = null
                status.text = "Голосовой пароль сохранён. Перезапусти голосовое управление, чтобы проверка начала работать."
                Toast.makeText(this, "Голосовой пароль сохранён. Перезапусти голосовое управление.", Toast.LENGTH_LONG).show()
                saveButton.visibility = View.GONE
            }.show()
    }
 
    // Trim only leading/trailing silence; keep natural pauses inside the spoken sample.
    private fun trimProfileSilence(samples: FloatArray): FloatArray {
        val frameSize = RATE / 50 // 20 ms
        val rmsValues = ArrayList<Double>()
        var peak = 0.0
        var offset = 0
        while (offset + frameSize <= samples.size) {
            var sum = 0.0
            for (i in offset until offset + frameSize) {
                val v = samples[i].toDouble()
                sum += v * v
            }
            val rms = sqrt(sum / frameSize)
            rmsValues.add(rms)
            if (rms > peak) peak = rms
            offset += frameSize
        }
        if (peak < 0.006) return FloatArray(0)
        val threshold = maxOf(0.004, peak * 0.12)
        val active = rmsValues.indices.filter { rmsValues[it] >= threshold }
        if (active.isEmpty()) return FloatArray(0)
        val activeDuration = active.size * frameSize
        if (activeDuration < RATE * 2) return FloatArray(0)
        val margin = RATE / 4
        val from = (active.first() * frameSize - margin).coerceAtLeast(0)
        val to = (active.last() * frameSize + frameSize + margin).coerceAtMost(samples.size)
        return samples.copyOfRange(from, to)
    }

    private fun downloadModel(destination: File) {
        val part = File(filesDir, MODEL_FILE + ".part")
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 60000
            instanceFollowRedirects = true
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) throw IllegalStateException("Не удалось скачать модель голоса: HTTP ${connection.responseCode}")
            connection.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            if (part.length() < 1_000_000L || !part.renameTo(destination)) throw IllegalStateException("Модель загрузилась не полностью.")
        } finally {
            connection.disconnect()
            part.delete()
        }
    }

    override fun onDestroy() {
        recording = false
        main.removeCallbacks(tick)
        super.onDestroy()
    }
}