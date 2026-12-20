package com.ruslan.voicecontrol

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.MediaStore
import java.util.regex.Pattern

class CommandRouter(private val context: Context) {

    fun execute(rawCommand: String): String {
        val cmd = rawCommand.lowercase().trim()

        return when {
            cmd.contains("будильник") -> handleAlarm(cmd)
            cmd.contains("youtube") || cmd.contains("ютуб") -> handleYouTube(cmd)
            cmd.contains("гугл") || cmd.contains("найди") || cmd.contains("поиск") -> handleGoogleSearch(cmd)
            cmd.contains("телеграм") || cmd.contains("telegram") -> launchPackage("org.telegram.messenger", "Telegram")
            cmd.contains("вайбер") || cmd.contains("viber") -> launchPackage("com.viber.voip", "Viber")
            cmd.contains("фейсбук") || cmd.contains("facebook") -> launchPackage("com.facebook.katana", "Facebook")
            cmd.contains("тик ток") || cmd.contains("tiktok") || cmd.contains("тикток") ->
                launchPackage("com.zhiliaoapp.musically", "TikTok")
            cmd.contains("громче") || cmd.contains("прибавь громкость") -> adjustVolume(AudioManager.ADJUST_RAISE, "Громкость увеличена")
            cmd.contains("тише") || cmd.contains("убавь громкость") -> adjustVolume(AudioManager.ADJUST_LOWER, "Громкость уменьшена")
            cmd.contains("без звука") -> adjustVolume(AudioManager.ADJUST_MUTE, "Звук выключен")
            cmd.contains("фотоаппарат") -> openCamera("Открываю фотоаппарат")
            cmd.contains("камер") -> openCamera("Открываю камеру")
            else -> "Команда не распознана: $rawCommand"
        }
    }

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
        return startSafely(intent, "Открываю будильник") //
    }

    private fun handleYouTube(cmd: String): String {
        val query = cmd
            .replace("открой", "")
            .replace("включи", "")
            .replace("ютуб", "")
            .replace("youtube", "")
            .trim()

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
        val query = cmd
            .replace("поиск в гугл", "")
            .replace("в гугле", "")
            .replace("гугл", "")
            .replace("найди", "")
            .replace("поиск", "")
            .trim()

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

    private fun startSafely(intent: Intent, successMessage: String): String {
        return try {
            context.startActivity(intent)
            successMessage
        } catch (e: Exception) {
            "Ошибка запуска: ${e.localizedMessage ?: "неизвестно"}"
        }
    }
}
