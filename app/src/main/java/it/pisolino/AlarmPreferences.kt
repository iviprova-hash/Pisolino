package it.pisolino

import android.content.Context
import android.media.RingtoneManager
import android.net.Uri

object AlarmPreferences {
    private const val PREFS = "alarm_preferences"
    private const val KEY_MODE = "mode"
    private const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
    private const val KEY_RINGTONE_URI = "ringtone_uri"
    private const val KEY_VOLUME = "volume"
    private const val KEY_DURATION_SECONDS = "duration_seconds"

    enum class Mode(val label: String) {
        SOUND_AND_VIBRATE("Suono + vibrazione"),
        SOUND_ONLY("Solo suono"),
        VIBRATE_ONLY("Solo vibrazione"),
        SILENT("Silenziosa")
    }

    fun mode(context: Context): Mode = runCatching {
        Mode.valueOf(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MODE, Mode.VIBRATE_ONLY.name)!!)
    }.getOrDefault(Mode.VIBRATE_ONLY)

    fun setMode(context: Context, mode: Mode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MODE, mode.name).commit()
        NapReminderScheduler.refreshChannel(context)
    }

    fun notificationsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_NOTIFICATIONS_ENABLED, true)

    fun setNotificationsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_NOTIFICATIONS_ENABLED, enabled).commit()
        NapReminderScheduler.onNotificationPreferenceChanged(context, enabled)
    }

    fun defaultAlarmUri(): Uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        ?: Uri.EMPTY

    fun alarmUri(context: Context): Uri {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_RINGTONE_URI, null)
        return runCatching { if (raw.isNullOrBlank()) defaultAlarmUri() else Uri.parse(raw) }
            .getOrDefault(defaultAlarmUri())
    }

    fun setAlarmUri(context: Context, uri: Uri?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_RINGTONE_URI, uri?.toString() ?: "").commit()
    }

    fun volume(context: Context): Float =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_VOLUME, 85).coerceIn(0, 100) / 100f

    fun setVolume(context: Context, value: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_VOLUME, value.coerceIn(0, 100)).commit()
    }

    fun durationSeconds(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_DURATION_SECONDS, 60).coerceIn(10, 180)

    fun durationMs(context: Context): Long = durationSeconds(context) * 1000L

    fun setDurationSeconds(context: Context, value: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_DURATION_SECONDS, value.coerceIn(10, 180)).commit()
    }

    fun channelId(context: Context): String = "nap_alarm_${mode(context).name.lowercase()}"
}
