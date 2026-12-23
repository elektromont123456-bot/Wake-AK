package com.ruslan.voicecontrol

import android.os.Bundle
import android.net.Uri
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class CommandManagerActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences("voice_settings", MODE_PRIVATE) }
    private lateinit var list: LinearLayout

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) exportFile(uri)
    }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFile(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 24, 20, 20)
        }
        root.addView(TextView(this).apply {
            text = "Мои голосовые команды"
            textSize = 23f
            setPadding(0, 0, 0, 12)
        })
        root.addView(TextView(this).apply {
            text = "Здесь можно изменить фразу, удалить команду или перенести все команды на другой телефон."
            textSize = 15f
            setPadding(0, 0, 0, 12)
        })
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply {
            text = "Экспорт"
            setOnClickListener { exportLauncher.launch("Wake-AK-commands.json") }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(Button(this).apply {
            text = "Импорт"
            setOnClickListener { importLauncher.launch(arrayOf("application/json", "text/*", "*/*")) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(buttons)
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Button(this).apply { text = "Готово"; setOnClickListener { finish() } })
        setContentView(root)
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        addGroup("learned_actions", "Обученные кнопки других приложений")
        addGroup("learned_app_commands", "Команды запуска приложений")
        addVoiceCommandGroup()
        if (list.childCount == 0) list.addView(TextView(this).apply { text = "Команд пока нет." })
    }

    private fun addGroup(key: String, title: String) {
        val items = readArray(key)
        if (items.length() == 0) return
        list.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setPadding(0, 18, 0, 8)
        })
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(8, 8, 8, 8)
            }
            val detail = if (key == "learned_actions") {
                item.optString("phrase") + " — " + item.optString("label") + " (" + item.optString("package") + ")"
            } else {
                item.optString("phrase") + " → " + item.optString("label")
            }
            row.addView(TextView(this).apply { text = detail; textSize = 15f })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(Button(this@CommandManagerActivity).apply {
                text = "Редактировать"
                setOnClickListener { edit(key, i) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(Button(this@CommandManagerActivity).apply {
                text = "Удалить"
                setOnClickListener { delete(key, i) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(actions)
            list.addView(row)
        }
    }

    private fun addVoiceCommandGroup() {
        val items = readArray("personal_voice_commands")
        if (items.length() == 0) return
        list.addView(TextView(this).apply { text = "Записанные голосовые команды"; textSize = 18f; setPadding(0, 18, 0, 8) })
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(8, 8, 8, 8) }
            row.addView(TextView(this).apply { text = item.optString("phrase") + " — " + (item.optJSONArray("variants")?.length() ?: 0) + " голосовых образцов"; textSize = 15f })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(Button(this@CommandManagerActivity).apply { text = "Редактировать"; setOnClickListener { editVoiceCommand(i) } }, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(Button(this@CommandManagerActivity).apply { text = "Удалить"; setOnClickListener { deleteVoiceCommand(i) } }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(actions); list.addView(row)
        }
    }

    private fun editVoiceCommand(index: Int) {
        val items = readArray("personal_voice_commands")
        val item = items.optJSONObject(index) ?: return
        val input = EditText(this).apply { setText(item.optString("phrase")); setSelection(text.length) }
        AlertDialog.Builder(this).setTitle("Изменить текст голосовой команды").setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val value = input.text.toString().trim()
                if (value.isNotBlank()) {
                    item.put("phrase", value); items.put(index, item)
                    prefs.edit().putString("personal_voice_commands", items.toString()).apply()
                    PersonalCommandEngine.invalidateCache(); refresh()
                }
            }.setNegativeButton("Отмена", null).show()
    }

    private fun deleteVoiceCommand(index: Int) {
        AlertDialog.Builder(this).setTitle("Удалить голосовую команду?")
            .setMessage("Текст и все голосовые образцы этой команды будут удалены.")
            .setNegativeButton("Отмена", null).setPositiveButton("Удалить") { _, _ ->
                val old = readArray("personal_voice_commands")
                val updated = JSONArray()
                for (i in 0 until old.length()) if (i != index) old.optJSONObject(i)?.let { updated.put(it) }
                prefs.edit().putString("personal_voice_commands", updated.toString()).apply()
                PersonalCommandEngine.invalidateCache(); refresh()
            }.show()
    }

    private fun readArray(key: String): JSONArray =
        try { JSONArray(prefs.getString(key, "[]")) } catch (_: Exception) { JSONArray() }

    private fun edit(key: String, index: Int) {
        val items = readArray(key)
        val item = items.optJSONObject(index) ?: return
        val input = EditText(this).apply {
            setText(item.optString("phrase"))
            setSelection(text.length)
            hint = "Голосовая команда"
        }
        AlertDialog.Builder(this)
            .setTitle("Изменить голосовую фразу")
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val phrase = input.text.toString().trim().lowercase(Locale("ru", "RU"))
                if (phrase.isBlank()) {
                    Toast.makeText(this, "Фраза не может быть пустой.", Toast.LENGTH_SHORT).show()
                } else {
                    item.put("phrase", phrase)
                    items.put(index, item)
                    prefs.edit().putString(key, items.toString()).apply()
                    refresh()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun delete(key: String, index: Int) {
        AlertDialog.Builder(this)
            .setTitle("Удалить команду?")
            .setMessage("Это действие нельзя отменить.")
            .setPositiveButton("Удалить") { _, _ ->
                val old = readArray(key)
                val updated = JSONArray()
                for (i in 0 until old.length()) if (i != index) old.optJSONObject(i)?.let { updated.put(it) }
                prefs.edit().putString(key, updated.toString()).apply()
                refresh()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun exportFile(uri: Uri) {
        try {
            val data = JSONObject().apply {
                put("format", "Wake-AK-commands")
                put("version", 1)
                put("learned_actions", readArray("learned_actions"))
                put("learned_app_commands", readArray("learned_app_commands"))
                put("personal_voice_commands", readArray("personal_voice_commands"))
            }
            contentResolver.openOutputStream(uri)?.use {
                it.write(data.toString(2).toByteArray(Charsets.UTF_8))
            } ?: throw IllegalStateException()
            Toast.makeText(this, "Команды сохранены в файл.", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Не удалось экспортировать команды.", Toast.LENGTH_LONG).show()
        }
    }

    private fun importFile(uri: Uri) {
        try {
            val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException()
            val data = JSONObject(raw)
            val actions = merge(readArray("learned_actions"), data.optJSONArray("learned_actions") ?: JSONArray())
            val apps = merge(readArray("learned_app_commands"), data.optJSONArray("learned_app_commands") ?: JSONArray())
            val voice = mergeVoice(readArray("personal_voice_commands"), data.optJSONArray("personal_voice_commands") ?: JSONArray())
            prefs.edit()
                .putString("learned_actions", actions.toString())
                .putString("learned_app_commands", apps.toString())
                .putString("personal_voice_commands", voice.toString())
                .apply()
            refresh()
            Toast.makeText(this, "Команды импортированы. Совпадающие фразы обновлены.", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Файл не подходит. Нужен JSON-файл Wake-AK.", Toast.LENGTH_LONG).show()
        }
    }

    private fun mergeVoice(old: JSONArray, incoming: JSONArray): JSONArray {
        val map = linkedMapOf<String, JSONObject>()
        for (source in listOf(old, incoming)) for (i in 0 until source.length()) {
            val item = source.optJSONObject(i) ?: continue
            val phrase = item.optString("phrase").trim().lowercase(Locale("ru", "RU"))
            if (phrase.isNotBlank()) map[phrase] = item
        }
        return JSONArray().also { result -> map.values.forEach { result.put(it) } }
    }

    private fun merge(old: JSONArray, incoming: JSONArray): JSONArray {
        val map = linkedMapOf<String, JSONObject>()
        for (source in listOf(old, incoming)) {
            for (i in 0 until source.length()) {
                val item = source.optJSONObject(i) ?: continue
                val phrase = item.optString("phrase").trim().lowercase(Locale("ru", "RU"))
                if (phrase.isNotBlank()) map[phrase] = item
            }
        }
        val result = JSONArray()
        map.values.forEach { result.put(it) }
        return result
    }
}
