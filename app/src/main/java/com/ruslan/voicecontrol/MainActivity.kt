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
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var verifier: VoiceprintVerifier

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        statusView.text = if (granted) {
            "Микрофон разрешён. Запишите голос или запустите сервис."
        } else {
            "Нужно разрешение на микрофон."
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
        verifier = VoiceprintVerifier(this)

        val enrollBtn = Button(this).apply { text = "Записать голос владельца (2.5 сек)" }
        val startBtn = Button(this).apply { text = "Запустить сервис («Руслан»)" }
        val stopBtn = Button(this).apply { text = "Остановить сервис" }
        statusView = TextView(this).apply {
            text = if (verifier.hasOwnerProfile()) "Эталон голоса найден" else "Эталон голоса не задан"
            textSize = 16f
            setPadding(0, 32, 0, 0)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
            addView(enrollBtn)
            addView(startBtn)
            addView(stopBtn)
            addView(statusView)
        }
        setContentView(root)

        ensureMicPermission()

        enrollBtn.setOnClickListener {
            if (!hasMicPermission()) return@setOnClickListener ensureMicPermission()
            statusView.text = "Говорите в микрофон для записи эталона..."
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    verifier.enrollOwnerVoice { msg ->
                        runOnUiThread { statusView.text = msg }
                    }
                }
                if (!ok) statusView.text = "Не удалось записать эталон голоса"
            }
        }

        startBtn.setOnClickListener {
            if (!hasMicPermission()) return@setOnClickListener ensureMicPermission()
            val intent = Intent(this, VoiceControlService::class.java)
            ContextCompat.startForegroundService(this, intent)
            statusView.text = "Сервис запущен. Скажите «Руслан»"
        }

        stopBtn.setOnClickListener {
            stopService(Intent(this, VoiceControlService::class.java))
            statusView.text = "Сервис остановлен"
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
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun ensureMicPermission() {
        if (!hasMicPermission()) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}
