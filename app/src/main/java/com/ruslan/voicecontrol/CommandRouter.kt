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
        val cmd = normalizeSpeechCommand(rawCommand)

        // Сначала выполняем только действия, которые пользователь сохранил в обучении.
        runLearnedAppCommand(cmd)?.let { return it }
        runLearnedCommand(cmd)?.let { return it }

        // Встроенные функции тоже доступны только как точные фразы,
        // прошедшие распознавание по сохранённым голосовым образцам.
        return when {
            isCallCommand(cmd) -> if (enabled("feature_call")) handleCall(cmd) else "Функция звонков выключена в настройках."
            cmd in setOf("ютуб", "youtube", "открой ютуб", "запусти ютуб", "открой youtube", "запусти youtube") ->
                if (enabled("feature_apps", true) && isPackageEnabled("com.google.android.youtube")) startYouTube()
                else "YouTube выключен в настройках приложений."
            cmd.startsWith("найди на ютубе ") || cmd.startsWith("найди видео на ютубе ") ||
                cmd.startsWith("поиск на ютубе ") -> handleYouTubeControl(cmd)
            cmd in setOf("следующее видео", "следующий ролик", "другое видео", "стоп видео",
                "останови видео", "пауза видео", "воспроизведи видео", "продолжи видео",
                "закрой ютуб", "сверни ютуб") -> handleYouTubeControl(cmd)
            cmd in setOf("следующий трек", "следующая песня", "предыдущий трек", "предыдущая песня",
                "пауза", "продолжи музыку", "воспроизведи музыку", "останови музыку", "стоп музыка") ->
                handleMediaControl(cmd)
            cmd in setOf("громче", "прибавь громкость", "увеличь звук", "звук плюс") ->
                if (enabled("feature_volume", true)) adjustVolume(AudioManager.ADJUST_RAISE, "Громкость увеличена") else "Управление громкостью выключено."
            cmd in setOf("тише", "убавь громкость", "уменьши звук", "звук минус") ->
                if (enabled("feature_volume", true)) adjustVolume(AudioManager.ADJUST_LOWER, "Громкость уменьшена") else "Управление громкостью выключено."
            cmd in setOf("без звука", "выключи звук", "звук выключи") ->
                if (enabled("feature_volume", true)) adjustVolume(AudioManager.ADJUST_MUTE, "Звук выключен") else "Управление громкостью выключено."
            cmd in setOf("включи звук", "звук включи") ->
                if (enabled("feature_volume", true)) adjustVolume(AudioManager.ADJUST_UNMUTE, "Звук включён") else "Управление громкостью выключено."
            Regex("^громкость \\d{1,3} процентов?$").matches(cmd) -> {
                val percent = Regex("\\d{1,3}").find(cmd)?.value?.toIntOrNull() ?: return "Не удалось определить громкость."
                if (enabled("feature_volume", true)) setMusicVolume(percent) else "Управление громкостью выключено."
            }
            cmd in setOf("открой камеру", "запусти камеру", "фотоаппарат", "сделай фото", "сфотографируй") ->
                if (enabled("feature_camera", true)) openCamera("Открываю камеру") else "Камера выключена в настройках."
            cmd in setOf("телефон", "открой телефон", "запусти телефон") -> openDialer()
            cmd.startsWith("найди в гугле ") || cmd.startsWith("поиск в гугле ") ->
                if (enabled("feature_search", true)) handleGoogleSearch(cmd) else "Поиск выключен в настройках."
            cmd.startsWith("будильник ") || cmd == "будильник" ->
                if (enabled("feature_alarm", true)) handleAlarm(cmd) else "Будильник выключен в настройках."
            else -> "Команда «$rawCommand» не имеет назначенного действия. Добавь её в обучение."
        }
    }


    /**
     * Corrects common Russian Vosk spelling variants before command routing.
     * Vosk may transcribe the spoken brand "YouTube" as "ютюб".
     */
    private fun normalizeSpeechCommand(raw: String): String {
        var value = raw.lowercase(Locale("ru", "RU")).trim()
        value = value.replace("ютьюб", "ютуб")
            .replace("ютюб", "ютуб")
            .replace(Regex("\\s+"), " ")
        return value
    }


    private fun runLearnedAppCommand(cmd: String): String? {
        val actions = try {
            org.json.JSONArray(prefs.getString("learned_app_commands", "[]"))
        } catch (_: Exception) {
            return null
        }
        for (i in 0 until actions.length()) {
            val action = actions.optJSONObject(i) ?: continue
            val phrase = normalizeSpeechCommand(action.optString("phrase"))
            if (phrase.isNotBlank() && phrase == cmd) {
                val packageName = action.optString("packageName")
                val label = action.optString("label", packageName)
                if (packageName.isBlank()) continue
                return launchPackage(packageName, label)
            }
        }
        return null
    }

    private fun runLearnedCommand(cmd: String): String? {
        val actions = try { org.json.JSONArray(prefs.getString("learned_actions", "[]")) } catch (_: Exception) { return null }
        for (i in 0 until actions.length()) {
            val action = actions.optJSONObject(i) ?: continue
            val phrase = normalizeSpeechCommand(action.optString("phrase"))
            if (phrase.isNotBlank() && phrase == cmd) {
                return AppLearningAccessibilityService.performSavedAction(action.toString())
            }
        }
        return null
    }

    private fun isYouTubeControlCommand(cmd: String): Boolean =
        cmd.contains("ютуб") || cmd.contains("youtube") ||
            cmd.contains("следующее видео") || cmd.contains("следующий ролик") ||
            cmd.contains("другое видео") || cmd.contains("стоп видео") || cmd.contains("останови видео") ||
            cmd.contains("пауза видео") || cmd.contains("воспроизведи видео") ||
            cmd.contains("продолжи видео") || cmd.contains("воспроизвести видео") || cmd.contains("закрой ютуб") || cmd.contains("закрыть ютуб") ||
            cmd.contains("сверни ютуб") || cmd.contains("найди на ютубе")

    private fun handleYouTubeControl(cmd: String): String {
        if (!enabled("feature_apps", true) || !isPackageEnabled("com.google.android.youtube"))
            return "YouTube выключен в настройках приложений."
        return when {
            cmd.contains("следующее видео") || cmd.contains("следующий ролик") || cmd.contains("другое видео") ->
                if (enabled("feature_youtube_next", true)) dispatchMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_NEXT, "Переключаю на следующее видео") else "Переключение видео выключено в настройках."
            cmd.contains("стоп видео") || cmd.contains("пауза видео") || cmd.contains("останови видео") ->
                if (enabled("feature_youtube_play", true)) dispatchMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, "Останавливаю видео") else "Управление воспроизведением выключено в настройках."
            cmd.contains("воспроизведи видео") || cmd.contains("воспроизвести видео") || cmd.contains("продолжи видео") || cmd.contains("запусти видео") ->
                if (enabled("feature_youtube_play", true)) dispatchMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY, "Продолжаю воспроизведение") else "Управление воспроизведением выключено в настройках."
            cmd.contains("закрой ютуб") || cmd.contains("закрыть ютуб") || cmd.contains("выключи ютуб") || cmd.contains("сверни ютуб") || cmd.contains("закрыть youtube") ->
                if (enabled("feature_youtube_close", true)) goHome("Сворачиваю YouTube") else "Сворачивание YouTube выключено в настройках."
            cmd.contains("найди на ютубе") || cmd.contains("найди видео на ютубе") || cmd.contains("поиск на ютубе") || cmd.contains("поиск видео") -> {
                if (!enabled("feature_youtube_search", true)) return "Поиск видео на YouTube выключен в настройках."
                val query = cmd.replace("найди на ютубе", "").replace("найди видео на ютубе", "").replace("поиск на ютубе", "")
                    .replace("поиск видео", "").replace("найди", "").trim()
                if (query.isBlank()) return "Скажи, какое видео найти на YouTube."
                searchYouTube(query)
            }
            cmd.contains("ютуб") || cmd.contains("youtube") -> {
                val query = cmd.replace("открой", "").replace("запусти", "").replace("включи", "")
                    .replace("ютуб", "").replace("youtube", "").trim()
                if (query.isNotEmpty() && enabled("feature_youtube_search", true)) searchYouTube(query)
                else startYouTube()
            }
            else -> "Команда YouTube не распознана."
        }
    }

    private fun isGenericSearchPhrase(cmd: String): Boolean =
        cmd.startsWith("ищи ") || cmd.startsWith("найди ") ||
            cmd.startsWith("поиск ") || cmd.startsWith("поищи ")

    private fun extractSearchQuery(cmd: String): String =
        cmd.replace(Regex("^(ищи|найди|поиск|поищи)\\s+"), "").trim()

    private fun searchYouTube(query: String): String {
        if (query.isBlank()) return "Скажи, что найти на YouTube."
        prefs.edit().remove("youtube_search_until").apply()
        val intent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra("query", query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent, "Ищу на YouTube: $query")
    }

    private fun startYouTube(): String {
        prefs.edit().putLong("youtube_search_until", System.currentTimeMillis() + 120_000L).apply()
        val intent = context.packageManager.getLaunchIntentForPackage("com.google.android.youtube")
            ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return startSafely(intent, "Открываю YouTube")
    }

    private fun isMediaControlCommand(cmd: String): Boolean =
        cmd.contains("следующий трек") || cmd.contains("следующая песня") ||
            cmd.contains("предыдущий трек") || cmd.contains("предыдущая песня") ||
            cmd == "пауза" || cmd == "продолжи музыку" || cmd == "воспроизведи музыку" ||
            cmd == "останови музыку" || cmd == "стоп музыка"

    private fun handleMediaControl(cmd: String): String = when {
        cmd.contains("следующий") -> if (enabled("feature_media_next", true)) dispatchMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_NEXT, "Следующий трек") else "Следующий трек выключен в настройках."
        cmd.contains("предыдущий") -> if (enabled("feature_media_previous", true)) dispatchMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Предыдущий трек") else "Предыдущий трек выключен в настройках."
        else -> if (enabled("feature_media_play", true)) dispatchMediaKey(
            if (cmd.contains("пауза") || cmd.contains("останови") || cmd.contains("стоп")) android.view.KeyEvent.KEYCODE_MEDIA_PAUSE else android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
            "Отправляю команду воспроизведения"
        ) else "Управление воспроизведением выключено в настройках."
    }

    private fun dispatchMediaKey(keyCode: Int, message: String): String = try {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val down = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, keyCode)
        val up = android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, keyCode)
        audio.dispatchMediaKeyEvent(down)
        audio.dispatchMediaKeyEvent(up)
        message
    } catch (e: Exception) {
        "Не удалось управлять медиаплеером: ${e.localizedMessage ?: "ошибка"}"
    }

    private fun goHome(message: String): String {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafely(intent, message)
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
            "Не удалось начать звонок: ${e.localizedMessage ?: "ошибка"}"
        }
    }

    private fun findContactNumbers(spokenName: String): List<Pair<String, String>> {
        val results = mutableListOf<Pair<String, String>>()
        val wanted = normalize(spokenName)
        val wantedVariants = when (wanted) {
            "коля" -> setOf("коля", "николай")
            "саша" -> setOf("саша", "александр", "александра")
            "маша" -> setOf("маша", "мария")
            "петя" -> setOf("петя", "петр")
            "ваня" -> setOf("ваня", "иван")
            "вася" -> setOf("вася", "василий")
            "миша" -> setOf("миша", "михаил")
            "дима" -> setOf("дима", "дмитрий")
            "серёжа", "сережа" -> setOf("серёжа", "сережа", "сергей")
            "оля" -> setOf("оля", "ольга")
            "наташа" -> setOf("наташа", "наталья")
            else -> setOf(wanted)
        }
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
                val contactTokens = normalizedContact.split(" ").filter { it.isNotBlank() }
                val wantedTokens = wanted.split(" ").filter { it.isNotBlank() }
                val nameMatches = wantedVariants.any { variant ->
                    normalizedContact == variant || normalizedContact.contains(variant) ||
                        contactTokens.any { token -> token == variant || token.startsWith(variant) }
                } || normalizedContact.contains(wanted) ||
                    (wantedTokens.size > 1 && wantedTokens.all { token ->
                        contactTokens.any { it.startsWith(token) || token.startsWith(it) }
                    })
                if (nameMatches && results.none { it.second == number }) {
                    results.add(displayName to number)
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

    private fun handleYouTube(cmd: String): String = handleYouTubeControl(cmd)

    private fun handleGoogleSearch(cmd: String): String {
        val query = cmd.replace("поиск в гугл", "").replace("в гугле", "")
            .replace("гугл", "").replace("найди", "").replace("поиск", "").trim()
        val intent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(SearchManager.QUERY, query.ifEmpty { "Android" })
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent, "Ищу в Google: $query")
    }

    private fun openDialer(): String {
        val intent = Intent(Intent.ACTION_DIAL).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent, "Открываю телефон")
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

    private fun setMusicVolume(percent: Int): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val safePercent = percent.coerceIn(0, 100)
        val value = (maxVolume * safePercent / 100f).toInt().coerceIn(0, maxVolume)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, value, AudioManager.FLAG_SHOW_UI)
        return "Громкость установлена на $safePercent процентов."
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
