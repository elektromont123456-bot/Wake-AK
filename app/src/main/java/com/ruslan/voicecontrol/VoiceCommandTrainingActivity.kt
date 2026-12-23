package com.ruslan.voicecontrol

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Bundle
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread
import kotlin.math.sqrt

class VoiceCommandTrainingActivity : AppCompatActivity() {
    companion object { const val EXTRA_PHRASE = "initial_command_phrase" }
    private val prefs by lazy { getSharedPreferences("voice_settings", MODE_PRIVATE) }
    private lateinit var phrase: EditText
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var record: Button
    private var pendingFeatures: String? = null
    @Volatile private var recording = false
    private var restartListener = false
    private val requestMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) recordSample() else status.text = "Нужно разрешение на микрофон."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 20, 20, 20) }
        root.addView(TextView(this).apply { text = "ОБУЧЕНИЕ МОИХ ГОЛОСОВЫХ КОМАНД"; textSize = 21f })
        root.addView(TextView(this).apply {
            text = "Введи фразу, которую будешь произносить, например «следующее видео». Нажми запись и произнеси её один раз обычным голосом. Можно добавить несколько вариантов произношения одной команды. Сохраняются только признаки речи, не сама аудиозапись."
            textSize = 14f; setPadding(0, 10, 0, 12)
        })
        phrase = EditText(this).apply { hint = "Текст команды"; isSingleLine = true }
        root.addView(phrase)
        root.addView(TextView(this).apply {
            text = "Быстрые стандартные команды — нажми, чтобы подставить фразу, затем запиши её своим голосом:"
            textSize = 13f
            setPadding(0, 8, 0, 4)
        })
        val presets = listOf(
            "Громче", "Тише", "Без звука", "Включи звук",
            "Громкость 50 процентов", "Открой камеру", "Сделай фото",
            "Открой телефон", "Вася позвонить"
        )
        presets.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { preset ->
                row.addView(Button(this).apply {
                    text = preset
                    textSize = 11f
                    setOnClickListener { phrase.setText(preset); phrase.setSelection(phrase.text.length) }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            root.addView(row)
        }
        record = Button(this).apply {
            text = "Записать образец (3 секунды)"
            setOnClickListener {
                if (phrase.text.toString().trim().length < 2) { phrase.error = "Сначала введи команду"; return@setOnClickListener }
                if (ContextCompat.checkSelfPermission(this@VoiceCommandTrainingActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) recordSample()
                else requestMic.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        root.addView(record)
        root.addView(Button(this).apply { text = "Сохранить образец"; setOnClickListener { saveSample() } })
        status = TextView(this).apply { text = "Готов к записи."; setPadding(0, 10, 0, 10) }
        root.addView(status)
        root.addView(TextView(this).apply { text = "Сохранённые фразы"; textSize = 18f })
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list); root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Button(this).apply { text = "Готово"; setOnClickListener { finish() } })
        setContentView(root)
        intent.getStringExtra(EXTRA_PHRASE)?.takeIf { it.isNotBlank() }?.let {
            phrase.setText(it)
            phrase.setSelection(phrase.text.length)
        }
        if (VoiceControlService.active) {
            restartListener = true
            stopService(android.content.Intent(this, VoiceControlService::class.java))
        }
        refresh()
    }

    private fun recordSample() {
        if (recording) return
        record.isEnabled = false; pendingFeatures = null
        status.text = "Подготавливаю микрофон…"
        thread(name = "command-enrollment") {
            var audio: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            try {
                Thread.sleep(500)
                val rate = 16000
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (min <= 0) throw IllegalStateException("Микрофон не поддерживает нужный режим.")
                audio = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, rate))
                if (audio.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Не удалось открыть микрофон.")
                // Используем те же улучшения микрофона, что и при постоянном распознавании.
                try { if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(audio.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
                try { if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(audio.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
                val pcm = ShortArray(rate * 3)
                audio.startRecording(); recording = true
                var offset = 0
                while (offset < pcm.size && recording) {
                    val n = audio.read(pcm, offset, pcm.size - offset, AudioRecord.READ_BLOCKING)
                    if (n < 0) throw IllegalStateException("Ошибка записи: $n")
                    if (n > 0) offset += n
                }
                recording = false
                try { audio.stop() } catch (_: Exception) {}; audio.release(); audio = null
                if (offset < pcm.size) throw IllegalStateException("Запись прервана.")
                val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
                val rms = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
                if (rms < 0.006) throw IllegalStateException("Голос слишком тихий. Повтори ближе к микрофону.")
                val features = PersonalCommandEngine.extract(samples)
                if (features.size < 7) throw IllegalStateException("Не удалось выделить речь. Повтори запись.")
                pendingFeatures = PersonalCommandEngine.encode(features)
                runOnUiThread { status.text = "Образец готов. Проверь текст команды и нажми «Сохранить образец»." }
            } catch (e: Exception) {
                recording = false
                runOnUiThread { status.text = "Не удалось записать: ${e.message}" }
            } finally {
                recording = false
                try { aec?.release() } catch (_: Exception) {}; try { ns?.release() } catch (_: Exception) {}
                try { audio?.stop() } catch (_: Exception) {}; try { audio?.release() } catch (_: Exception) {}
                runOnUiThread { record.isEnabled = true }
            }
        }
    }

    private fun saveSample() {
        val features = pendingFeatures ?: run { status.text = "Сначала запиши образец."; return }
        val text = phrase.text.toString().trim()
        if (text.isBlank()) return
        val arr = try { JSONArray(prefs.getString("personal_voice_commands", "[]")) } catch (_: Exception) { JSONArray() }
        var found: JSONObject? = null
        for (i in 0 until arr.length()) if (arr.getJSONObject(i).optString("phrase").equals(text, true)) { found = arr.getJSONObject(i); break }
        val item = found ?: JSONObject().put("phrase", text).put("variants", JSONArray())
        item.getJSONArray("variants").put(features)
        if (found == null) arr.put(item)
        prefs.edit().putString("personal_voice_commands", arr.toString()).apply()
        pendingFeatures = null
        status.text = "Сохранено. Вариантов фразы «$text»: ${item.getJSONArray("variants").length()}."
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        val arr = try { JSONArray(prefs.getString("personal_voice_commands", "[]")) } catch (_: Exception) { JSONArray() }
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val phraseText = item.optString("phrase")
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(4, 10, 4, 10) }
            row.addView(TextView(this).apply { text = "$phraseText — ${item.optJSONArray("variants")?.length() ?: 0} образцов"; textSize = 16f })
            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            buttons.addView(Button(this@VoiceCommandTrainingActivity).apply {
                text = "Перезаписать / добавить"
                setOnClickListener { phrase.setText(phraseText); status.text = "Запиши новый вариант. Существующие образцы останутся." }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            buttons.addView(Button(this@VoiceCommandTrainingActivity).apply {
                text = "Удалить"
                setOnClickListener {
                    AlertDialog.Builder(this@VoiceCommandTrainingActivity).setTitle("Удалить команду?")
                        .setMessage("Фраза «$phraseText» перестанет распознаваться.")
                        .setNegativeButton("Отмена", null).setPositiveButton("Удалить") { _, _ ->
                            val next = JSONArray()
                            for (j in 0 until arr.length()) if (j != i) next.put(arr.getJSONObject(j))
                            prefs.edit().putString("personal_voice_commands", next.toString()).apply(); refresh()
                        }.show()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(buttons); list.addView(row)
        }
        if (arr.length() == 0) list.addView(TextView(this).apply { text = "Команд ещё нет." })
    }

    override fun onDestroy() {
        recording = false
        if (restartListener) {
            try { androidx.core.content.ContextCompat.startForegroundService(this, android.content.Intent(this, VoiceControlService::class.java)) } catch (_: Exception) {}
        }
        super.onDestroy()
    }
}