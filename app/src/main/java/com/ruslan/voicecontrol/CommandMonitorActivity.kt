package com.ruslan.voicecontrol

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CommandMonitorActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var history: TextView
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent?.getStringExtra(VoiceControlService.EXTRA_STATUS) ?: return
            status.text = message
            refreshHistory()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 18)
        }
        root.addView(TextView(this).apply {
            text = "ОБРАБОТКА ГОЛОСОВЫХ КОМАНД"
            textSize = 20f
            setPadding(0, 0, 0, 12)
        })
        status = TextView(this).apply {
            textSize = 16f
            setPadding(12, 14, 12, 14)
            setBackgroundColor(0xFFE8F2FF.toInt())
            text = "Ожидаю состояние голосового управления…"
        }
        root.addView(status)
        root.addView(TextView(this).apply {
            text = "ЭТАПЫ И РЕЗУЛЬТАТЫ"
            textSize = 17f
            setPadding(0, 18, 0, 8)
        })
        val scroll = ScrollView(this)
        history = TextView(this).apply {
            textSize = 15f
            setTextIsSelectable(true)
            setPadding(4, 4, 4, 4)
        }
        scroll.addView(history)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        buttons.addView(Button(this).apply {
            text = "Очистить журнал"
            setOnClickListener {
                getSharedPreferences("voice_settings", MODE_PRIVATE).edit().putString("command_processing_log", "[]").apply()
                refreshHistory()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(Button(this).apply {
            text = "Закрыть"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(buttons)
        setContentView(root)
        refreshHistory()
    }

    override fun onStart() {
        super.onStart()
        if (!registered) {
            ContextCompat.registerReceiver(this, receiver, IntentFilter(VoiceControlService.ACTION_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
        status.text = if (VoiceControlService.active) "Голосовое управление запущено. Жду команды…" else "Сервис сейчас не запущен. Здесь будут видны этапы после его включения."
        refreshHistory()
    }

    private fun refreshHistory() {
        val array = try {
            JSONArray(getSharedPreferences("voice_settings", MODE_PRIVATE).getString("command_processing_log", "[]"))
        } catch (_: Exception) { JSONArray() }
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val lines = ArrayList<String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val time = formatter.format(Date(item.optLong("time")))
            lines.add("$time   ${item.optString("message")}")
        }
        history.text = if (lines.isEmpty()) "Пока нет обработанных событий. Включи голосовое управление и произнеси одну из сохранённых команд." else lines.joinToString("\n\n")
    }

    override fun onStop() {
        if (registered) {
            try { unregisterReceiver(receiver) } catch (_: Exception) {}
            registered = false
        }
        super.onStop()
    }
}