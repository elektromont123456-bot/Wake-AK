package com.ruslan.voicecontrol

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.text.Normalizer
import java.util.Locale
import java.util.regex.Pattern

class CommandRouter(private val context: Context) {

    private val prefs = context.getSharedPreferences("voice_settings", Context.MODE_PRIVATE)

    fun execute(rawCommand: String): String {
        val cmd = rawCommand.lowercase(Locale("ru", "RU")).trim()

        return when {
            isCallCommand(cmd) -> if (enabled("feature_call")) handleCall(cmd) else "Функция звонков выключена в настройках."
            cmd.contains("будильник") -> if (enabled("feature_alarm", true)) handleAlarm(cmd) else "Будильник выключен в настройках."
            cmd.contains("youtube") || cmd.contains("ютуб") -> if (enabled("feature_apps", true) && isPackageEnabled("com.google.android.youtube")) handleYouTube(cmd) else "YouTube выключен в настройках приложений."
            cmd.contains("гугл") || cmd.contains("найди") || cmd.contains("поиск") -> if (enabled("feature_search", true)) handleGoogleSearch(cmd) else "Поиск выключен в настройках."
            cmd.contains("громче") || cmd.contains("прибавь громкость") -> if (enabled("feature_volume", true)) adjustVolume(AudioManager.ADJUST_RAISE, "Громкость увеличена") else "Управление громкостью выключено."
            cmd.contains("тише") || cmd.contains("убавь громкость") -> if (enabled("feature_volume", true)) adjustVolume(AudioManager.ADJUST_LOWER, "Громкость уменьшена") else "Управление громкостью выключено."
            cmd.contains("без звука") -> if (enabled("feature_volume", true)) adjustVolume(AudioManager.ADJUST_MUTE, "Звук выключен") else "Управление громкостью выключено."
            cmd.contains("фотоаппарат") || cmd.contains("камер") -> if (enabled("feature_camera", true)) openCamera("Открываю камеру") else "Камера выключена в настройках."
            enabled("feature_apps", true) -> launchSelectedApp(cmd) ?: "Команда не распознана: $rawCommand"
            else -> "Запуск приложений выключен в настройках."
        }
    }

    private fun isCallCommand(cmd: String): Boolean =
        Regex("^(позвони|позвонить|набери|вызови)\\s+.+").containsMatchIn(cmd) ||
            Regex("^.+\\s+(позвони|позвонить|набери|вызови)$").containsMatchIn(cmd)

    private fun handleCall(cmd: String): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            return "Нет разрешений на контакты и телефон. Включи звонки в настройках Wake-AK."
        }
        val prefix = Regex("^(позвони|позвонить|набери|вызови)\\s+(.+)$").find(cmd)
        val suffix = Regex("^(.+?)\\s+(позвони|позвонить|набери|вызови)$").find(cmd)
        val name = (prefix?.groupValues?.get(2) ?: suffix?.groupValues?.get(1))
            ?.replace(Regex("\\s+(пожалуйста|сейчас)$"), "")
            ?.trim().orEmpty()
        if (name.isBlank()) return "Скажи имя контакта и слово «позвони»."
        val matches = findContactNumbers(name)
        if (matches.isEmpty()) return "Контакт «$name» не найден в телефонной книге."
        if (matches.size > 1) return "Найдено несколько контактов «$name». Уточни имя или фамилию."
        val (displayName, number) = matches.first()
        return try {
            val intent = Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Звоню: $displayName"
        } catch (e: SecurityException) {
            "Android не разрешил звонок. Проверь разрешение Телефон."
        } catch (e: Exception) {
            "Не удалось начать звонок: \${e.localizedMessage ?: "ошибка"}"
        }
    }

    private fun findContactNumbers(spokenName: String): List<Pair<String, String>> {
        val results = mutableListOf<Pair<String, String>>()
        val wanted = normalize(spokenName)
        val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE"
        )?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val displayName = cursor.getString(nameIndex) ?: continue
                val number = cursor.getString(numberIndex) ?: continue
                val normalizedContact = normalize(displayName)
                if (normalizedContact.contains(wanted) || wanted.contains(normalizedContact)) {
                    if (results.none { it.second == number }) results.add(displayName to number)
                }
            }
        }
        return results
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(Locale("ru", "RU")), Normalizer.Form.NFD)
            .replace(Regex("[\\p{InCombiningDiacriticalMarks}]"), "")
            .replace(Regex("[^а-яёa-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun launchSelectedApp(command: String): String? {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = context.packageManager.queryIntentActivities(launcherIntent, 0)
        val enabledPackages = prefs.getStringSet("enabled_apps", null)
        val cleaned = command
            .replace(Regex("^(открой|запусти|включи|открывай)\\s+"), "")
            .trim()
        if (cleaned.isBlank()) return null

        val match = apps.firstOrNull { info ->
            val pkg = info.activityInfo.packageName
            val label = context.packageManager.getApplicationLabel(info.activityInfo.applicationInfo).toString()
            (enabledPackages == null || enabledPackages.contains(pkg)) &&
                normalize(label) == normalize(cleaned)
        } ?: apps.firstOrNull { info ->
            val pkg = info.activityInfo.packageName
            val label = context.packageManager.getApplicationLabel(info.activityInfo.applicationInfo).toString()
            (enabledPackages == null || enabledPackages.contains(pkg)) &&
                normalize(label).contains(normalize(cleaned))
        } ?: return null

        val packageName = match.activityInfo.packageName
        val label = context.packageManager.getApplicationLabel(match.activityInfo.applicationInfo).toString()
        return launchPackage(packageName, label)
    }

    private fun enabled(key: String, default: Boolean = false) = prefs.getBoolean(key, default)

    private fun isPackageEnabled(packageName: String): Boolean =
        prefs.getStringSet("enabled_apps", null)?.contains(packageName) ?: true

    private fun handleAlarm(cmd: String): String {
        val matcher = Pattern.compile("(\\d{1,2})(?::(\\d{2}))?").matcher(cmd)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (matcher.find()) {
                val hour = matcher.group(1)?.toIntOrNull()?.coerceIn(0, 23) ?: 7
                val minute = matcher.group(2)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
            }
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }
        return startSafely(intent, "Открываю будильник")
    }

    private fun handleYouTube(cmd: String): String {
        val query = cmd.replace("открой", "").replace("включи", "")
            .replace("ютуб", "").replace("youtube", "").trim()
        val intent = if (query.isNotEmpty()) {
            Intent(Intent.ACTION_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra("query", query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            context.packageManager.getLaunchIntentForPackage("com.google.android.youtube")
                ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
        }
        return startSafely(intent, if (query.isEmpty()) "Открываю YouTube" else "Ищу в YouTube: $query")
    }

    private fun handleGoogleSearch(cmd: String): String {
        val query = cmd.replace("поиск в гугл", "").replace("в гугле", "")
            .replace("гугл", "").replace("найди", "").replace("поиск", "").trim()
        val intent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(SearchManager.QUERY, query.ifEmpty { "Android" })
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent, "Ищу в Google: $query")
    }

    private fun launchPackage(packageName: String, title: String): String {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return "$title не установлен на устройстве"
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafely(intent, "Открываю $title")
    }

    private fun adjustVolume(direction: Int, message: String): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        audioManager.adjustStreamVolume(AudioManager.STREAM_RING, direction, 0)
        return message
    }

    private fun openCamera(message: String): String {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent, message)
    }

    private fun startSafely(intent: Intent, successMessage: String): String =
        try {
            context.startActivity(intent)
            successMessage
        } catch (e: Exception) {
            "Ошибка запуска: ${e.localizedMessage ?: "неизвестно"}"
        }
}
