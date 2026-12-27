package it.pisolino

import android.content.Context
import android.media.RingtoneManager

object AlarmPreferences {
    private const val PREFS = "alarm_preferences"
    private const val KEY_MODE = "mode"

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

    fun defaultAlarmUri() = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

    fun channelId(context: Context): String = "nap_alarm_${mode(context).name.lowercase()}"
}