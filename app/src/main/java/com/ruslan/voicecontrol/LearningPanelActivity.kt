package com.ruslan.voicecontrol

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

/**
 * Compact companion panel for learning while the selected app is open in the adjacent split-screen task.
 */
class LearningPanelActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences("voice_settings", MODE_PRIVATE) }
    private lateinit var status: TextView
    private lateinit var phrase: EditText
    private var targetLaunched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 20, 20, 16)
        }
        root.addView(TextView(this).apply {
            text = "WAKE-AK • ОБУЧЕНИЕ КНОПКИ"
            textSize = 19f
            setPadding(0, 0, 0, 10)
        })
        status = TextView(this).apply {
            textSize = 15f
            text = "Открой приложение справа и нажми нужную кнопку."
            setPadding(0, 0, 0, 12)
        }
        root.addView(status)
        phrase = EditText(this).apply {
            hint = "Голосовая команда, например: Следующая песня"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            textSize = 16f
            isSingleLine = true
        }
        root.addView(phrase)
        root.addView(Button(this).apply {
            text = "Сохранить обученную команду"
            setOnClickListener { saveAction() }
        })
        root.addView(Button(this).apply {
            text = "Открыть приложение ещё раз"
            setOnClickListener { launchTargetAdjacent() }
        })
        root.addView(Button(this).apply {
            text = "Завершить обучение"
            setOnClickListener {
                prefs.edit().putBoolean("learning_active", false).putBoolean("learning_panel_open", false).apply()
                finish()
            }
        })
        setContentView(root)

        if (savedInstanceState == null) {
            Handler(Looper.getMainLooper()).postDelayed({ launchTargetAdjacent() }, 350)
        }
        refreshStatus()
    }

    private fun launchTargetAdjacent() {
        val packageName = intent.getStringExtra("target_package") ?: prefs.getString("learning_target_package", null)
        if (packageName.isNullOrBlank()) {
            status.text = "Не выбрано приложение для обучения."
            return
        }
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch == null) {
            status.text = "Не удалось открыть выбранное приложение."
            prefs.edit().putBoolean("learning_active", false).apply()
            return
        }
        try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            startActivity(launch)
            targetLaunched = true
            status.text = "Нажми кнопку в открытом приложении. Wake-AK запишет её автоматически. Затем введи фразу и сохрани."
        } catch (_: Exception) {
            status.text = "Android не разрешил открыть приложение рядом. Попробуй включить разделение экрана на телефоне."
        }
    }

    private fun saveAction() {
        val raw = prefs.getString("pending_learning", null)
        val command = phrase.text.toString().trim()
        if (raw.isNullOrBlank()) {
            Toast.makeText(this, "Сначала нажми нужную кнопку в приложении.", Toast.LENGTH_LONG).show()
            refreshStatus()
            return
        }
        if (command.isBlank()) {
            phrase.error = "Введи голосовую команду"
            return
        }
        try {
            val item = JSONObject(raw)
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
            status.text = "Сохранено: «$command». Можешь нажать следующую кнопку или закончить обучение."
            Toast.makeText(this, "Команда сохранена.", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Не удалось сохранить команду.", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshStatus() {
        val raw = prefs.getString("pending_learning", null)
        status.text = if (!raw.isNullOrBlank()) {
            try {
                val item = JSONObject(raw)
                "Кнопка записана: ${item.optString("label", "элемент интерфейса")}\nТеперь введи фразу и нажми «Сохранить обученную команду»."
            } catch (_: Exception) {
                "Кнопка записана. Введи фразу и сохрани."
            }
        } else {
            "Открой приложение справа и нажми нужную кнопку. После нажатия введи голосовую команду."
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }
}
