package com.ruslan.voicecontrol

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class AppVoiceLearningActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("voice_settings", MODE_PRIVATE) }
    private var selectedPackage: String? = null
    private var selectedLabel: String? = null
    private lateinit var selectedView: TextView
    private lateinit var phraseInput: EditText
    private lateinit var savedView: TextView
    private lateinit var recordOwnVoiceButton: Button

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val phrases = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val phrase = phrases?.firstOrNull()?.trim().orEmpty()
            if (phrase.isNotBlank()) {
                phraseInput.setText(phrase)
                phraseInput.setSelection(phrase.length)
            } else {
                Toast.makeText(this, "Не удалось распознать фразу. Попробуй ещё раз.", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val title = TextView(this).apply {
            text = "Обучение запуску приложений"
            textSize = 22f
        }
        val help = TextView(this).apply {
            text = "1. Выбери установленное приложение. 2. Введи точную фразу команды. 3. Сохрани команду для приложения. 4. Нажми «Записать эту команду своим голосом» и сохрани полный голосовой образец. Выполняется только вся записанная фраза."
            textSize = 16f
        }
        val chooseButton = Button(this).apply {
            text = "Выбрать приложение"
            setOnClickListener { showAppPicker() }
        }
        selectedView = TextView(this).apply {
            text = "Приложение не выбрано"
            textSize = 16f
        }
        phraseInput = EditText(this).apply {
            hint = "Например: включи музыку"
            textSize = 18f
            isSingleLine = true
        }
        val recordButton = Button(this).apply {
            text = "Записать голосовую команду"
            setOnClickListener { startSpeechRecognition() }
        }
        val saveButton = Button(this).apply {
            text = "Сохранить команду для приложения"
            setOnClickListener { saveCommand() }
        }
        recordOwnVoiceButton = Button(this).apply {
            text = "Записать эту команду своим голосом"
            setOnClickListener {
                val phrase = normalizePhrase(phraseInput.text.toString())
                if (phrase.isBlank()) {
                    Toast.makeText(this@AppVoiceLearningActivity, "Сначала введи или распознай текст команды.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                startActivity(Intent(this@AppVoiceLearningActivity, VoiceCommandTrainingActivity::class.java)
                    .putExtra(VoiceCommandTrainingActivity.EXTRA_PHRASE, phrase))
            }
        }
        savedView = TextView(this).apply {
            textSize = 15f
        }
        val backButton = Button(this).apply {
            text = "Назад"
            setOnClickListener { finish() }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 36, 32, 32)
            addView(title)
            addView(help)
            addView(chooseButton)
            addView(selectedView)
            addView(phraseInput)
            addView(recordButton)
            addView(saveButton)
            addView(recordOwnVoiceButton)
            addView(savedView)
            addView(backButton)
        }
        setContentView(root)
        refreshSavedCommands()
    }

    private fun showAppPicker() {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
            .filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }
            .sortedBy {
                packageManager.getApplicationLabel(it.activityInfo.applicationInfo).toString()
                    .lowercase(Locale.getDefault())
            }

        if (apps.isEmpty()) {
            Toast.makeText(this, "Не удалось найти установленные приложения.", Toast.LENGTH_LONG).show()
            return
        }

        val labels = apps.map {
            packageManager.getApplicationLabel(it.activityInfo.applicationInfo).toString()
        }.toTypedArray()

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Выбери приложение")
            .setItems(labels) { _, which ->
                val info = apps[which].activityInfo
                selectedPackage = info.packageName
                selectedLabel = packageManager.getApplicationLabel(info.applicationInfo).toString()
                selectedView.text = "Выбрано: $selectedLabel"
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun startSpeechRecognition() {
        if (selectedPackage == null) {
            Toast.makeText(this, "Сначала выбери приложение.", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Произнеси команду для запуска приложения")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        }
        try {
            speechLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "На телефоне нет доступного распознавания речи.", Toast.LENGTH_LONG).show()
        }
    }

    private fun normalizePhrase(value: String): String =
        value.lowercase(Locale("ru", "RU"))
            .replace(Regex("[^а-яёa-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun saveCommand() {
        val pkg = selectedPackage
        val label = selectedLabel
        val phrase = normalizePhrase(phraseInput.text.toString())
        if (pkg.isNullOrBlank() || label.isNullOrBlank()) {
            Toast.makeText(this, "Сначала выбери приложение.", Toast.LENGTH_SHORT).show()
            return
        }
        if (phrase.isBlank()) {
            Toast.makeText(this, "Сначала произнеси или введи команду.", Toast.LENGTH_SHORT).show()
            return
        }

        val actions = try {
            JSONArray(prefs.getString("learned_app_commands", "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        val updated = JSONArray()
        for (i in 0 until actions.length()) {
            val old = actions.optJSONObject(i) ?: continue
            if (normalizePhrase(old.optString("phrase")) != phrase) updated.put(old)
        }
        updated.put(JSONObject().apply {
            put("phrase", phrase)
            put("packageName", pkg)
            put("label", label)
        })
        prefs.edit().putString("learned_app_commands", updated.toString()).apply()
        refreshSavedCommands()
        Toast.makeText(this, "Команда сохранена для приложения «$label».", Toast.LENGTH_LONG).show()
    }

    private fun refreshSavedCommands() {
        val actions = try {
            JSONArray(prefs.getString("learned_app_commands", "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        val lines = mutableListOf<String>()
        for (i in 0 until actions.length()) {
            val item = actions.optJSONObject(i) ?: continue
            lines.add("• ${item.optString("phrase")} → ${item.optString("label")}")
        }
        savedView.text = if (lines.isEmpty()) {
            "Сохранённых команд пока нет."
        } else {
            "Обученные команды:\n" + lines.joinToString("\n")
        }
    }
}
