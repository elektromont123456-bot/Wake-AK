package com.ruslan.voicecontrol

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Bundle
import android.speech.RecognizerIntent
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
    private lateinit var dictateButton: Button
    private lateinit var recordButton: Button
    private lateinit var completeButton: Button
    @Volatile private var recording = false
    private var restartListener = false

    private val requestMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) recordSample() else status.text = "Нужно разрешение на микрофон."
    }
    private val speechLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotBlank()) {
                phrase.setText(spoken)
                phrase.setSelection(phrase.text.length)
                status.text = "Распознано «$spoken». Повтори эту фразу для записи голосового образца."
                ensureMicAndRecord()
            } else status.text = "Фраза не распознана. Попробуй ещё раз или введи её вручную."
        } else status.text = "Запись команды отменена."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.getString("speaker_embedding", null).isNullOrBlank()) {
            Toast.makeText(this, "Сначала запиши 10-секундный профиль владельца.", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, VoiceProfileActivity::class.java))
            finish()
            return
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(18, 18, 18, 18) }
        root.addView(TextView(this).apply { text = "МОИ ГОЛОСОВЫЕ КОМАНДЫ"; textSize = 22f })
        root.addView(TextView(this).apply {
            text = "Нажми «Сказать команду» и произнеси её. Телефон распознает текст, затем попросит повторить фразу для записи твоего голоса. После записи команда сразу появится в списке. Например: «Ютуб», «Громкость 50 процентов», «Следующее видео»."
            textSize = 14f; setPadding(0, 8, 0, 12)
        })
        phrase = EditText(this).apply { hint = "Точный текст команды"; isSingleLine = true; textSize = 17f }
        root.addView(phrase)
        dictateButton = Button(this).apply { text = "Сказать команду голосом"; setOnClickListener { startDictation() } }
        root.addView(dictateButton)
        recordButton = Button(this).apply {
            text = "Записать введённую фразу"
            setOnClickListener {
                if (phrase.text.toString().trim().isBlank()) phrase.error = "Введи точный текст команды"
                else ensureMicAndRecord()
            }
        }
        root.addView(recordButton)
        status = TextView(this).apply { text = "Готов к добавлению команд."; textSize = 14f; setPadding(0, 8, 0, 8) }
        root.addView(status)
        completeButton = Button(this).apply {
            setOnClickListener {
                val count = try { JSONArray(prefs.getString("personal_voice_commands", "[]")).length() } catch (_: Exception) { 0 }
                if (count == 0) {
                    status.text = "Сначала запиши хотя бы одну команду."
                    return@setOnClickListener
                }
                prefs.edit().putBoolean("voice_batch_complete", true).apply()
                refreshState()
            }
        }
        root.addView(completeButton)
        root.addView(Button(this).apply {
            text = "Добавить"
            setOnClickListener {
                prefs.edit().putBoolean("voice_batch_complete", false).apply()
                phrase.isEnabled = true
                phrase.text.clear()
                refreshState()
            }
        })
        root.addView(TextView(this).apply { text = "СПИСОК СОХРАНЁННЫХ КОМАНД"; textSize = 18f; setPadding(0, 14, 0, 6) })
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Button(this).apply {
            text = "Управление всеми командами"
            setOnClickListener { startActivity(Intent(this@VoiceCommandTrainingActivity, CommandManagerActivity::class.java)) }
        })
        root.addView(Button(this).apply { text = "Готово"; setOnClickListener { finish() } })
        setContentView(root)
        intent.getStringExtra(EXTRA_PHRASE)?.takeIf { it.isNotBlank() }?.let {
            phrase.setText(it); phrase.setSelection(phrase.text.length)
        }
        if (VoiceControlService.active) {
            restartListener = true
            stopService(Intent(this, VoiceControlService::class.java))
        }
        refresh()
        refreshState()
    }

    private fun startDictation() {
        if (prefs.getBoolean("voice_batch_complete", false)) {
            status.text = "Комплект закрыт. Нажми «Добавить», чтобы начать новый."
            return
        }
        val language = if (prefs.getString("recognition_language", "ru") == "uk") "uk-UA" else "ru-RU"
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Произнеси одну голосовую команду")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try { status.text = "Слушаю название команды…"; speechLauncher.launch(intent) }
        catch (_: Exception) { status.text = "Нет доступного сервиса распознавания речи. Введи фразу вручную." }
    }

    private fun ensureMicAndRecord() {
        if (prefs.getBoolean("voice_batch_complete", false)) {
            status.text = "Комплект закрыт. Нажми «Добавить», чтобы продолжить."
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) recordSample()
        else requestMic.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun recordSample() {
        if (recording || prefs.getBoolean("voice_batch_complete", false)) return
        val command = phrase.text.toString().trim()
        if (command.isBlank()) return
        dictateButton.isEnabled = false; recordButton.isEnabled = false
        status.text = "Повтори фразу «$command» сейчас. Записываю 4 секунды…"
        thread(name = "command-enrollment") {
            var audio: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            try {
                Thread.sleep(700)
                val rate = 16000
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (min <= 0) throw IllegalStateException("Микрофон не поддерживает нужный режим.")
                audio = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, rate))
                if (audio.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Не удалось открыть микрофон.")
                try { if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(audio.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
                try { if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(audio.audioSessionId)?.apply { enabled = true } } catch (_: Exception) {}
                val pcm = ShortArray(rate * 4)
                audio.startRecording(); recording = true
                var offset = 0
                while (offset < pcm.size && recording) {
                    val n = audio.read(pcm, offset, pcm.size - offset, AudioRecord.READ_BLOCKING)
                    if (n < 0) throw IllegalStateException("Ошибка записи: $n")
                    if (n > 0) offset += n
                }
                recording = false
                try { audio.stop() } catch (_: Exception) {}
                audio.release(); audio = null
                if (offset < pcm.size) throw IllegalStateException("Запись прервана.")
                val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
                val rms = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
                if (rms < 0.004) throw IllegalStateException("Голос слишком тихий. Повтори ближе к микрофону.")
                val features = PersonalCommandEngine.extract(samples)
                if (features.size < 5) throw IllegalStateException("Не удалось выделить речь. Повтори запись.")
                val encoded = PersonalCommandEngine.encode(features)
                runOnUiThread { saveRecordedCommand(command, encoded) }
            } catch (e: Exception) {
                recording = false
                runOnUiThread { status.text = "Не удалось записать «$command»: ${e.message}" }
            } finally {
                recording = false
                try { aec?.release() } catch (_: Exception) {}
                try { ns?.release() } catch (_: Exception) {}
                try { audio?.stop() } catch (_: Exception) {}
                try { audio?.release() } catch (_: Exception) {}
                runOnUiThread {
                    dictateButton.isEnabled = !prefs.getBoolean("voice_batch_complete", false)
                    recordButton.isEnabled = !prefs.getBoolean("voice_batch_complete", false)
                }
            }
        }
    }

    private fun saveRecordedCommand(command: String, encoded: String) {
        if (prefs.getBoolean("voice_batch_complete", false)) {
            status.text = "Комплект уже закрыт. Запись не добавлена."
            return
        }
        val arr = try { JSONArray(prefs.getString("personal_voice_commands", "[]")) } catch (_: Exception) { JSONArray() }
        var found: JSONObject? = null
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("phrase").equals(command, true)) { found = item; break }
        }
        val item = found ?: JSONObject().put("phrase", command).put("variants", JSONArray())
        item.optJSONArray("variants")?.put(encoded) ?: item.put("variants", JSONArray().put(encoded))
        if (found == null) arr.put(item)
        prefs.edit().putString("personal_voice_commands", arr.toString()).apply()
        PersonalCommandEngine.invalidateCache()
        phrase.text.clear()
        status.text = "Команда «$command» записана и добавлена в список."
        refresh()
    }

    private fun refreshState() {
        val locked = prefs.getBoolean("voice_batch_complete", false)
        dictateButton.isEnabled = !locked
        recordButton.isEnabled = !locked
        phrase.isEnabled = !locked
        val count = try { JSONArray(prefs.getString("personal_voice_commands", "[]")).length() } catch (_: Exception) { 0 }
        completeButton.text = if (locked) "Комплект завершён ✓" else "Комплект — завершить набор ($count)"
        status.text = if (locked) "Комплект закрыт. Новые команды не записываются. Нажми «Добавить», чтобы открыть следующий." else "Можно записывать команды. После каждой записи она появится в списке."
    }

    private fun refresh() {
        list.removeAllViews()
        val arr = try { JSONArray(prefs.getString("personal_voice_commands", "[]")) } catch (_: Exception) { JSONArray() }
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val phraseText = item.optString("phrase")
            val count = item.optJSONArray("variants")?.length() ?: 0
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(4, 8, 4, 8) }
            row.addView(TextView(this).apply { text = "✓ $phraseText  ($count образцов)"; textSize = 16f })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(Button(this@VoiceCommandTrainingActivity).apply {
                text = "Изменить текст"
                setOnClickListener { editCommand(i) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(Button(this@VoiceCommandTrainingActivity).apply {
                text = "Удалить"
                setOnClickListener { deleteCommand(i) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(actions); list.addView(row)
        }
        if (arr.length() == 0) list.addView(TextView(this).apply { text = "Команд пока нет. Нажми «Сказать команду голосом»." })
    }

    private fun editCommand(index: Int) {
        val arr = JSONArray(prefs.getString("personal_voice_commands", "[]"))
        val item = arr.optJSONObject(index) ?: return
        val input = EditText(this).apply { setText(item.optString("phrase")); setSelection(text.length) }
        AlertDialog.Builder(this).setTitle("Изменить текст команды").setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val updated = input.text.toString().trim()
                if (updated.isNotBlank()) {
                    item.put("phrase", updated); arr.put(index, item)
                    prefs.edit().putString("personal_voice_commands", arr.toString()).apply()
                    PersonalCommandEngine.invalidateCache(); refresh()
                }
            }.setNegativeButton("Отмена", null).show()
    }

    private fun deleteCommand(index: Int) {
        AlertDialog.Builder(this).setTitle("Удалить команду?")
            .setMessage("Её голосовые образцы тоже будут удалены.")
            .setNegativeButton("Отмена", null).setPositiveButton("Удалить") { _, _ ->
                val old = JSONArray(prefs.getString("personal_voice_commands", "[]"))
                val updated = JSONArray()
                for (i in 0 until old.length()) if (i != index) old.optJSONObject(i)?.let { updated.put(it) }
                prefs.edit().putString("personal_voice_commands", updated.toString()).apply()
                PersonalCommandEngine.invalidateCache(); refresh()
            }.show()
    }

    override fun onDestroy() {
        recording = false
        if (restartListener) {
            try { androidx.core.content.ContextCompat.startForegroundService(this, Intent(this, VoiceControlService::class.java)) } catch (_: Exception) {}
        }
        super.onDestroy()
    }
}
