package com.ruslan.voicecontrol

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import android.text.InputType
import org.json.JSONArray
import org.json.JSONObject
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class SettingsActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("voice_settings", MODE_PRIVATE) }
    private val pendingCallEnable = mutableListOf<CheckBox>()
    private var learningStatusView: TextView? = null
    private var learnedListView: TextView? = null

    private val callPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.READ_CONTACTS] == true &&
            result[Manifest.permission.CALL_PHONE] == true
        pendingCallEnable.forEach { it.isChecked = granted }
        pendingCallEnable.clear()
        if (!granted) {
            Toast.makeText(this, "Для звонков нужны разрешения Контакты и Телефон.", Toast.LENGTH_LONG).show()
        } else {
            prefs.edit().putBoolean("feature_call", true).apply()
            Toast.makeText(this, "Голосовые звонки включены.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        val scroll = ScrollView(this).apply { addView(content) }

        content.addView(TextView(this).apply {
            text = "Настройка голосового управления"
            textSize = 22f
            setPadding(0, 0, 0, 12)
        })
        content.addView(TextView(this).apply {
            text = "Выбери функции, которыми помощник сможет управлять. Для звонков Android запросит доступ к контактам и телефону."
            textSize = 15f
            setPadding(0, 0, 0, 16)
        })

        addFeature(content, "Звонки по имени контакта", "feature_call", false)
        addFeature(content, "Будильник", "feature_alarm", true)
        addFeature(content, "Поиск в интернете", "feature_search", true)
        addFeature(content, "Громкость", "feature_volume", true)
        addFeature(content, "Камера", "feature_camera", true)
        addFeature(content, "Запуск выбранных приложений", "feature_apps", true)

        content.addView(TextView(this).apply {
            text = "Личный облегчённый движок команд"
            textSize = 19f
            setPadding(0, 24, 0, 8)
        })
        content.addView(TextView(this).apply {
            text = "Без Whisper и облака. Распознаются фразы, которые ты сам запишешь. Можно добавлять варианты произношения, перезаписывать и удалять команды."
            textSize = 14f
            setPadding(0, 0, 0, 8)
        })
        content.addView(Button(this).apply {
            text = "Обучить мои голосовые команды"
            setOnClickListener { startActivity(Intent(this@SettingsActivity, VoiceCommandTrainingActivity::class.java)) }
        })

        content.addView(Button(this).apply {
            text = "Окно обработки команд / журнал"
            setOnClickListener { startActivity(Intent(this@SettingsActivity, CommandMonitorActivity::class.java)) }
        })

        content.addView(TextView(this).apply {
            text = "Язык голосового распознавания"
            textSize = 19f
            setPadding(0, 24, 0, 8)
        })
        val languageNames = listOf("Русский", "Українська")
        val languageCodes = listOf("ru", "uk")
        val languageSpinner = Spinner(this)
        languageSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, languageNames)
        val savedLanguage = prefs.getString("recognition_language", "ru") ?: "ru"
        languageSpinner.setSelection(if (savedLanguage == "uk") 1 else 0)
        languageSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parentView: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                val code = languageCodes.getOrElse(position) { "ru" }
                if (prefs.getString("recognition_language", "ru") != code) {
                    prefs.edit().putString("recognition_language", code).apply()
                    Toast.makeText(this@SettingsActivity, "Язык изменён. Перезапусти голосовое управление.", Toast.LENGTH_LONG).show()
                }
            }
            override fun onNothingSelected(parentView: android.widget.AdapterView<*>?) {}
        }
        content.addView(languageSpinner)
        content.addView(TextView(this).apply {
            text = "Личные команды не требуют языковой модели и работают локально. Настройка языка оставлена для совместимости."
            textSize = 13f
            setPadding(0, 4, 0, 12)
        })

        content.addView(TextView(this).apply {
            text = "Проверка владельца 3D-Speaker (обязательна)"
            textSize = 19f
            setPadding(0, 24, 0, 8)
        })
        content.addView(TextView(this).apply {
            text = if (!prefs.getString("speaker_embedding", null).isNullOrBlank()) "Голосовой профиль записан. Перед выполнением команд программа будет проверять говорящего." else "Голосовой профиль ещё не записан. Голосовое управление не запустится, пока ты не запишешь свой голос."
            textSize = 14f
            setPadding(0, 0, 0, 8)
        })
        content.addView(Button(this).apply {
            text = "Записать / обновить мой голос"
            setOnClickListener { startActivity(Intent(this@SettingsActivity, VoiceProfileActivity::class.java)) }
        })

        content.addView(TextView(this).apply {
            text = "Управление YouTube"
            textSize = 20f
            setPadding(0, 24, 0, 8)
        })
        addFeature(content, "Поиск видео на YouTube", "feature_youtube_search", true)
        addFeature(content, "Воспроизведение и пауза видео", "feature_youtube_play", true)
        addFeature(content, "Следующее видео / другой ролик", "feature_youtube_next", true)
        addFeature(content, "Сворачивание YouTube", "feature_youtube_close", true)

        content.addView(TextView(this).apply {
            text = "Управление другими медиаплеерами"
            textSize = 20f
            setPadding(0, 24, 0, 8)
        })
        addFeature(content, "Воспроизвести / пауза", "feature_media_play", true)
        addFeature(content, "Следующий трек", "feature_media_next", true)
        addFeature(content, "Предыдущий трек", "feature_media_previous", true)

        content.addView(Button(this).apply {
            text = "Редактировать, удалять, импортировать и экспортировать команды"
            setOnClickListener { startActivity(Intent(this@SettingsActivity, CommandManagerActivity::class.java)) }
        })

        addLearningControls(content)

        content.addView(TextView(this).apply {
            text = "Приложения"
            textSize = 20f
            setPadding(0, 24, 0, 8)
        })
        content.addView(TextView(this).apply {
            text = "Отметь приложения, которые разрешено запускать голосом."
            textSize = 14f
            setPadding(0, 0, 0, 8)
        })

        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcherIntent, 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != packageName }
            .sortedBy { packageManager.getApplicationLabel(it).toString().lowercase() }

        val saved = prefs.getStringSet("enabled_apps", null)
        apps.forEach { app ->
            val packageName = app.packageName
            val label = packageManager.getApplicationLabel(app).toString()
            val check = CheckBox(this).apply {
                text = label
                isChecked = saved?.contains(packageName) ?: true
                setOnCheckedChangeListener { _, checked ->
                    val current = prefs.getStringSet("enabled_apps", null)?.toMutableSet()
                        ?: apps.map { it.packageName }.toMutableSet()
                    if (checked) current.add(packageName) else current.remove(packageName)
                    prefs.edit().putStringSet("enabled_apps", current).apply()
                }
            }
            content.addView(check)
        }

        content.addView(Button(this).apply {
            text = "Готово"
            setOnClickListener { finish() }
        })
        setContentView(scroll)
    }


    private fun addLearningControls(parent: LinearLayout) {
        parent.addView(TextView(this).apply {
            text = "Запись кнопок сайтов, приложений и MP3-плееров"
            textSize = 20f
            setPadding(0, 24, 0, 8)
        })
        parent.addView(TextView(this).apply {
            text = "1. Выбери браузер, сайт через браузер или MP3-плеер. 2. Нажми «Сканировать нажатие». 3. Wake-AK попробует открыть компактную панель и выбранное приложение рядом друг с другом. 4. Нажми нужную кнопку в плеере, введи голосовую команду в панели и сохрани. Будут записаны доступные ID, подпись, описание и координаты элемента. Разделение экрана зависит от поддержки Android и самого приложения."
            textSize = 14f
            setPadding(0, 0, 0, 10)
        })
        parent.addView(Button(this).apply {
            text = "Включить управление экраном (спец. возможности)"
            setOnClickListener { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        val status = TextView(this).apply {
            textSize = 14f
            setPadding(0, 10, 0, 8)
        }
        learningStatusView = status
        parent.addView(status)
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val learningApps = packageManager.queryIntentActivities(launcherIntent, 0).map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }.filter { it.packageName != packageName }
            .sortedBy { packageManager.getApplicationLabel(it).toString().lowercase() }
        val learningPackages = learningApps.map { it.packageName }
        val learningLabels = learningApps.map { packageManager.getApplicationLabel(it).toString() }
        val targetSpinner = Spinner(this)
        targetSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, learningLabels)
        val savedTarget = getSharedPreferences("voice_settings", MODE_PRIVATE).getString("learning_target_package", "com.google.android.youtube")
        val selectedIndex = learningPackages.indexOf(savedTarget).let { if (it >= 0) it else 0 }
        if (learningLabels.isNotEmpty()) targetSpinner.setSelection(selectedIndex)
        targetSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parentView: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                if (position in learningPackages.indices) getSharedPreferences("voice_settings", MODE_PRIVATE).edit().putString("learning_target_package", learningPackages[position]).apply()
            }
            override fun onNothingSelected(parentView: android.widget.AdapterView<*>?) {}
        }
        parent.addView(TextView(this).apply { text = "В каком приложении или браузере записывать нажатия?"; textSize = 15f })
        parent.addView(targetSpinner)
        val phrase = android.widget.EditText(this).apply {
            hint = "Голосовая команда, например: Следующее видео"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        parent.addView(phrase)
        parent.addView(Button(this).apply {
            text = "Сканировать нажатие — открой сайт или плеер и нажми кнопку"
            setOnClickListener {
                if (learningPackages.isEmpty()) { Toast.makeText(this@SettingsActivity, "Не найдено приложений для обучения.", Toast.LENGTH_LONG).show(); return@setOnClickListener }
                val selectedPackage = learningPackages.getOrNull(targetSpinner.selectedItemPosition) ?: return@setOnClickListener
                getSharedPreferences("voice_settings", MODE_PRIVATE).edit()
                    .putString("learning_target_package", selectedPackage).putBoolean("learning_active", true).putBoolean("learning_panel_open", true).remove("pending_learning").apply()
                status.text = "Открываю выбранное приложение. Нажми нужную кнопку — Wake-AK запишет её автоматически."
                val panelIntent = Intent(this@SettingsActivity, LearningPanelActivity::class.java)
                    .putExtra("target_package", selectedPackage)
                    .putExtra("target_label", learningLabels.getOrNull(targetSpinner.selectedItemPosition) ?: "Приложение")
                try {
                    startActivity(panelIntent)
                } catch (_: Exception) {
                    getSharedPreferences("voice_settings", MODE_PRIVATE).edit().putBoolean("learning_active", false).apply()
                    Toast.makeText(this@SettingsActivity, "Не удалось открыть панель обучения.", Toast.LENGTH_LONG).show()
                }
            }
        })
        parent.addView(Button(this).apply {
            text = "Сохранить голосовую команду"
            setOnClickListener {
                val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
                val pending = prefs.getString("pending_learning", null)
                val command = phrase.text.toString().trim()
                if (pending.isNullOrBlank()) {
                    Toast.makeText(this@SettingsActivity, "Сначала запиши нажатие кнопки.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                if (command.isBlank()) {
                    phrase.error = "Введи голосовую команду"
                    return@setOnClickListener
                }
                try {
                    val item = JSONObject(pending)
                    item.put("phrase", command)
                    val actions = JSONArray(prefs.getString("learned_actions", "[]"))
                    var replaced = false
                    for (i in 0 until actions.length()) {
                        if (actions.getJSONObject(i).optString("phrase").equals(command, true)) {
                            actions.put(i, item)
                            replaced = true
                            break
                        }
                    }
                    if (!replaced) actions.put(item)
                    prefs.edit().putString("learned_actions", actions.toString()).remove("pending_learning").apply()
                    phrase.text.clear()
                    status.text = "Сохранено: «$command». Теперь произнеси эту команду."
                    refreshLearnedList()
                    Toast.makeText(this@SettingsActivity, "Обученное действие сохранено.", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(this@SettingsActivity, "Не удалось сохранить действие.", Toast.LENGTH_LONG).show()
                }
            }
        })
        parent.addView(TextView(this).apply {
            text = "Сохранённые команды"
            textSize = 17f
            setPadding(0, 12, 0, 4)
        })
        val list = TextView(this).apply { textSize = 14f }
        learnedListView = list
        parent.addView(list)
        refreshLearningStatus()
        refreshLearnedList()
    }

    private fun refreshLearningStatus() {
        val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
        val pending = prefs.getString("pending_learning", null)
        learningStatusView?.text = if (!pending.isNullOrBlank()) {
            try {
                val item = JSONObject(pending)
                "Кнопка записана: ${item.optString("label", "элемент интерфейса")}\nПриложение: ${item.optString("package")}. Введи команду и нажми «Сохранить»."
            } catch (_: Exception) { "Нажатие записано. Введи голосовую команду." }
        } else if (prefs.getBoolean("learning_active", false)) {
            "Ожидаю нажатие кнопки в другом приложении…"
        } else "Нажатие пока не записано."
    }

    private fun refreshLearnedList() {
        val prefs = getSharedPreferences("voice_settings", MODE_PRIVATE)
        val actions = try { JSONArray(prefs.getString("learned_actions", "[]")) } catch (_: Exception) { JSONArray() }
        learnedListView?.text = if (actions.length() == 0) "Пока нет обученных команд." else
            (0 until actions.length()).joinToString("\n") { i ->
                val item = actions.getJSONObject(i)
                "• ${item.optString("phrase")} — ${item.optString("label")} (${item.optString("package")})"
            }
    }

    override fun onResume() {
        super.onResume()
        refreshLearningStatus()
        refreshLearnedList()
    }

    private fun addFeature(parent: LinearLayout, title: String, key: String, defaultValue: Boolean) {
        val check = CheckBox(this).apply {
            text = title
            isChecked = prefs.getBoolean(key, defaultValue)
            setOnCheckedChangeListener { _, checked ->
                if (key == "feature_call" && checked) {
                    val hasContacts = ContextCompat.checkSelfPermission(this@SettingsActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                    val hasPhone = ContextCompat.checkSelfPermission(this@SettingsActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                    if (!hasContacts || !hasPhone) {
                        isChecked = false
                        pendingCallEnable.add(this)
                        callPermissionLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE))
                        return@setOnCheckedChangeListener
                    }
                }
                prefs.edit().putBoolean(key, checked).apply()
            }
        }
        parent.addView(check)
    }
}
