package com.ruslan.voicecontrol

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private var startRequestedAfterPermission = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && startRequestedAfterPermission) {
            startRequestedAfterPermission = false
            ContextCompat.startForegroundService(
                this,
                Intent(this, VoiceControlService::class.java)
            )
            statusView.text = "Микрофон разрешён. Запускаю голосовое управление…"
        } else {
            statusView.text = if (granted) {
                "Микрофон разрешён. Нажмите «Запустить управление»."
            } else {
                "Для голосового управления необходимо разрешить доступ к микрофону."
            }
        }
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val msg = intent?.getStringExtra(VoiceControlService.EXTRA_STATUS) ?: return
            statusView.text = msg
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val titleView = TextView(this).apply {
            text = "Голосовое управление телефоном"
            textSize = 22f
            setPadding(0, 0, 0, 20)
        }
        val helpView = TextView(this).apply {
            text = "Сначала обязательно запиши 10-секундный голосовой профиль владельца в настройках. Без совпадения голоса команды не выполняются. Выполняются только целиком записанные команды — например «громкость 50 процентов». Для приложений выбери установленное приложение, введи точную фразу и отдельно запиши её своим голосом."
            textSize = 16f
            setPadding(0, 0, 0, 24)
        }
        val startBtn = Button(this).apply {
            text = "Запустить управление телефоном"
        }
        val stopBtn = Button(this).apply {
            text = "Остановить управление"
        }
        val learnAppsBtn = Button(this).apply {
            text = "Обучить запуску приложений"
            setOnClickListener { startActivity(Intent(this@MainActivity, AppVoiceLearningActivity::class.java)) }
        }
        val settingsBtn = Button(this).apply {
            text = "Настроить приложения и функции"
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        statusView = TextView(this).apply {
            text = "Управление остановлено."
            textSize = 16f
            setPadding(0, 24, 0, 0)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 56, 40, 40)
            addView(titleView)
            addView(helpView)
            addView(startBtn)
            addView(stopBtn)
            addView(settingsBtn)
            addView(learnAppsBtn)
            addView(statusView)
        }
        setContentView(root)

        startBtn.setOnClickListener {
            if (getSharedPreferences("voice_settings", MODE_PRIVATE).getString("speaker_embedding", null).isNullOrBlank()) {
                statusView.text = "Сначала запиши голосовой профиль владельца. Без него управление не запустится."
                startActivity(Intent(this, VoiceProfileActivity::class.java))
                return@setOnClickListener
            }
            if (!hasMicPermission()) {
                startRequestedAfterPermission = true
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                return@setOnClickListener
            }
            val serviceIntent = Intent(this, VoiceControlService::class.java)
            ContextCompat.startForegroundService(this, serviceIntent)
            getSharedPreferences("voice_settings", MODE_PRIVATE).edit().putBoolean("voice_service_running", true).apply()
            statusView.text = "Запускаю микрофон. Сначала проверяется голос владельца, затем вся фраза сравнивается с сохранёнными командами."
        }

        stopBtn.setOnClickListener {
            stopService(Intent(this, VoiceControlService::class.java))
            getSharedPreferences("voice_settings", MODE_PRIVATE).edit().putBoolean("voice_service_running", false).apply()
            statusView.text = "Управление остановлено."
        }

        if (!hasMicPermission()) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(
            statusReceiver,
            IntentFilter(VoiceControlService.ACTION_STATUS),
            RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        unregisterReceiver(statusReceiver)
        super.onStop()
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
}
