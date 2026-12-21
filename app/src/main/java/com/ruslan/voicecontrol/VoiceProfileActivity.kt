package com.ruslan.voicecontrol

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class VoiceProfileActivity : AppCompatActivity() {
    companion object {
        private const val RATE = 16000
        private const val MODEL_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"
        private const val MODEL_FILE = "speaker-eres2net.onnx"
    }

    private lateinit var status: TextView
    private lateinit var enrollButton: Button
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) enroll() else status.text = "Нужно разрешение на микрофон, чтобы записать голос."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(32, 40, 32, 32)
        }
        root.addView(TextView(this).apply {
            text = "Обучение распознаванию твоего голоса"
            textSize = 22f
        })
        root.addView(TextView(this).apply {
            text = "Нажми кнопку и говори обычным голосом около 10 секунд. Назови несколько предложений с разными словами, не кричи и не шепчи. Запись обработается на телефоне и сохранится только как математический голосовой профиль — исходная запись не сохраняется."
            textSize = 16f
            setPadding(0, 20, 0, 20)
        })
        status = TextView(this).apply {
            text = if (hasProfile()) "Голосовой профиль уже записан. Можно обновить его." else "Голосовой профиль ещё не создан."
            textSize = 15f
            setPadding(0, 12, 0, 20)
        }
        root.addView(status)
        enrollButton = Button(this).apply {
            text = "Записать мой голос (10 секунд)"
            setOnClickListener {
                if (ContextCompat.checkSelfPermission(this@VoiceProfileActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) enroll()
                else permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        root.addView(enrollButton)
        root.addView(Button(this).apply {
            text = "Удалить мой голосовой профиль"
            setOnClickListener {
                getSharedPreferences("voice_settings", MODE_PRIVATE).edit()
                    .remove("speaker_embedding").putBoolean("speaker_verification_enabled", false).apply()
                status.text = "Профиль удалён. Пока не запишешь новый, проверка говорящего выключена."
                Toast.makeText(this@VoiceProfileActivity, "Голосовой профиль удалён.", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(Button(this).apply { text = "Назад"; setOnClickListener { finish() } })
        setContentView(root)
    }

    private fun hasProfile(): Boolean =
        !getSharedPreferences("voice_settings", MODE_PRIVATE).getString("speaker_embedding", null).isNullOrBlank()

    private fun enroll() {
        enrollButton.isEnabled = false
        status.text = "Подготовка модели распознавания голоса…"
        thread(name = "voice-enrollment") {
            var extractor: SpeakerEmbeddingExtractor? = null
            try {
                val model = File(filesDir, MODEL_FILE)
                if (!model.exists() || model.length() < 1_000_000L) downloadModel(model)
                runOnUiThread { status.text = "Говори сейчас: запись длится 10 секунд…" }
                val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minBuffer <= 0) throw IllegalStateException("Микрофон не поддерживает 16 кГц")
                val audio = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer * 2, RATE * 2))
                if (audio.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Не удалось открыть микрофон")
                val pcm = ShortArray(RATE * 10)
                try {
                    audio.startRecording()
                    var offset = 0
                    while (offset < pcm.size) {
                        val n = audio.read(pcm, offset, pcm.size - offset, AudioRecord.READ_BLOCKING)
                        if (n < 0) throw IllegalStateException("Ошибка записи микрофона: $n")
                        offset += n
                    }
                } finally {
                    try { audio.stop() } catch (_: Exception) {}
                    audio.release()
                }
                val samples = FloatArray(pcm.size) { pcm[it] / 32768.0f }
                val rms = kotlin.math.sqrt(samples.map { it * it }.average()).toFloat()
                if (rms < 0.008f) throw IllegalStateException("Запись слишком тихая. Повтори в тихом месте, говоря ближе к микрофону.")
                extractor = SpeakerEmbeddingExtractor(config = SpeakerEmbeddingExtractorConfig(
                    model = model.absolutePath, numThreads = 2, debug = false, provider = "cpu"
                ))
                val stream = extractor.createStream()
                val embedding = try {
                    stream.acceptWaveform(samples, sampleRate = RATE)
                    stream.inputFinished()
                    if (!extractor.isReady(stream)) throw IllegalStateException("Не удалось получить образец голоса. Попробуй говорить непрерывно все 10 секунд.")
                    extractor.compute(stream)
                } finally { stream.release() }
                if (embedding.isEmpty()) throw IllegalStateException("Модель не создала голосовой профиль.")
                val json = JSONArray()
                embedding.forEach { json.put(it.toDouble()) }
                getSharedPreferences("voice_settings", MODE_PRIVATE).edit()
                    .putString("speaker_embedding", json.toString())
                    .putBoolean("speaker_verification_enabled", true)
                    .apply()
                runOnUiThread {
                    status.text = "Голосовой профиль сохранён. Теперь Wake-AK будет проверять голос перед выполнением команд."
                    Toast.makeText(this, "Твой голос успешно записан.", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Не удалось записать голос: ${e.message ?: "ошибка"}. Попробуй ещё раз." }
            } finally {
                try { extractor?.release() } catch (_: Exception) {}
                runOnUiThread { enrollButton.isEnabled = true }
            }
        }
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
            if (part.length() < 1_000_000L || !part.renameTo(destination)) throw IllegalStateException("Модель голоса загрузилась не полностью.")
        } finally {
            connection.disconnect()
            part.delete()
        }
    }
}