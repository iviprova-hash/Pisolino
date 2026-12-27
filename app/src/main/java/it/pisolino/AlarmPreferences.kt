package it.pisolino

import android.content.Context
import android.media.RingtoneManager
import android.net.Uri

object AlarmPreferences {
    private const val PREFS = "alarm_preferences"
    private const val KEY_MODE = "mode"
    private const val KEY_SYSTEM_URI = "system_uri"
    private const val KEY_CUSTOM_URI = "custom_uri"
    private const val KEY_CUSTOM_NAME = "custom_name"

    enum class Mode(val label: String) {
        SOUND_AND_VIBRATE("Suono + vibrazione"),
        SOUND_ONLY("Solo suono"),
        VIBRATE_ONLY("Solo vibrazione"),
        SILENT("Silenziosa")
    }

    fun mode(context: Context): Mode = runCatching {
        Mode.valueOf(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MODE, Mode.SOUND_AND_VIBRATE.name)!!)
    }.getOrDefault(Mode.SOUND_AND_VIBRATE)

    fun setMode(context: Context, mode: Mode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_MODE, mode.name).apply()
        NapReminderScheduler.refreshChannel(context)
    }

    fun systemUri(context: Context): Uri =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SYSTEM_URI, null)?.let(Uri::parse)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

    fun setSystemUri(context: Context, uri: Uri?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SYSTEM_URI, uri?.toString()).remove(KEY_CUSTOM_URI).remove(KEY_CUSTOM_NAME).apply()
        NapReminderScheduler.refreshChannel(context)
    }

    fun customUri(context: Context): Uri? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CUSTOM_URI, null)?.let(Uri::parse)

    fun customName(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CUSTOM_NAME, null)

    fun setCustom(context: Context, uri: Uri, name: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CUSTOM_URI, uri.toString()).putString(KEY_CUSTOM_NAME, name)
            .remove(KEY_SYSTEM_URI).apply()
        NapReminderScheduler.refreshChannel(context)
    }

    fun selectedUri(context: Context): Uri? = customUri(context) ?: systemUri(context)
    fun selectedName(context: Context): String = customName(context)
        ?: if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY_SYSTEM_URI))
            "Suoneria di sistema" else "Suono sveglia predefinito"

    fun channelId(context: Context): String {
        val uri = selectedUri(context)?.toString().orEmpty()
        return "nap_alarm_${mode(context).name.lowercase()}_${uri.hashCode()}"
    }
}