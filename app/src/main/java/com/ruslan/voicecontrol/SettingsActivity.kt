package com.ruslan.voicecontrol

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class SettingsActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("voice_settings", MODE_PRIVATE) }
    private val pendingCallEnable = mutableListOf<CheckBox>()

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
