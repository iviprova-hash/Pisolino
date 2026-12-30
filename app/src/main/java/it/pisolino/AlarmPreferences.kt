package it.pisolino

import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

object AlarmPreferences {
    private const val PREFS = "alarm_preferences"
    private const val KEY_MODE = "mode"
    private const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
    private const val KEY_RINGTONE_URI = "ringtone_uri"
    private const val KEY_BUILTIN_TONE = "builtin_tone"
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
            .putString(KEY_RINGTONE_URI, uri?.toString() ?: "")
            .putInt(KEY_BUILTIN_TONE, 0)
            .commit()
    }

    fun builtinToneId(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_BUILTIN_TONE, 0).coerceIn(0, 3)

    fun setBuiltinTone(context: Context, toneId: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_BUILTIN_TONE, toneId.coerceIn(1, 3)).commit()
    }

    /** Creates a short original WAV tone in the app cache for offline playback. */
    fun builtinToneFile(context: Context, toneId: Int): File? = runCatching {
        val id = toneId.coerceIn(1, 3)
        val file = File(context.cacheDir, "pisolino_alarm_tone_$id.wav")
        if (file.exists() && file.length() > 44L) return@runCatching file

        data class Note(val frequency: Double, val durationMs: Int, val gapMs: Int, val bell: Boolean = false)
        val notes = when (id) {
            1 -> listOf(Note(523.25, 420, 100), Note(659.25, 420, 100), Note(783.99, 650, 220), Note(659.25, 420, 100), Note(783.99, 720, 350))
            2 -> listOf(Note(659.25, 520, 130, true), Note(783.99, 520, 130, true), Note(987.77, 850, 300, true), Note(783.99, 520, 130, true), Note(987.77, 850, 350, true))
            else -> listOf(Note(440.00, 300, 120), Note(587.33, 300, 120), Note(440.00, 300, 360), Note(523.25, 300, 120), Note(659.25, 650, 400))
        }
        val sampleRate = 22050
        val samples = ArrayList<Short>(sampleRate * 6)
        for (note in notes) {
            val count = sampleRate * note.durationMs / 1000
            for (i in 0 until count) {
                val t = i.toDouble() / sampleRate
                val progress = i.toDouble() / count
                val attack = (progress / 0.08).coerceIn(0.0, 1.0)
                val release = ((1.0 - progress) / 0.18).coerceIn(0.0, 1.0)
                val envelope = minOf(attack, release)
                val fundamental = sin(2.0 * PI * note.frequency * t)
                val harmonic = if (note.bell) 0.34 * sin(2.0 * PI * note.frequency * 2.01 * t) + 0.13 * sin(2.0 * PI * note.frequency * 3.97 * t)
                    else 0.12 * sin(2.0 * PI * note.frequency * 2.0 * t)
                val decay = if (note.bell) (1.0 - progress * 0.38).coerceAtLeast(0.0) else 1.0
                samples.add((32767.0 * 0.22 * envelope * decay * (fundamental + harmonic) / 1.45)
                    .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
            repeat(sampleRate * note.gapMs / 1000) { samples.add(0) }
        }
        val pcmBytes = samples.size * 2
        val wav = ByteBuffer.allocate(44 + pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray(Charsets.US_ASCII)); wav.putInt(36 + pcmBytes)
        wav.put("WAVE".toByteArray(Charsets.US_ASCII)); wav.put("fmt ".toByteArray(Charsets.US_ASCII))
        wav.putInt(16); wav.putShort(1); wav.putShort(1)
        wav.putInt(sampleRate); wav.putInt(sampleRate * 2); wav.putShort(2); wav.putShort(16)
        wav.put("data".toByteArray(Charsets.US_ASCII)); wav.putInt(pcmBytes)
        samples.forEach { wav.putShort(it) }
        FileOutputStream(file).use { it.write(wav.array()) }
        file
    }.getOrNull()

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
