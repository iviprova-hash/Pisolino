package it.pisolino

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shared state used by the app and the Wear OS Tile. */
object SleepState {
    private const val PREFS = "sonno"
    private const val KEY_START = "start"
    private const val KEY_END = "end"
    private const val KEY_LAST = "last"
    private const val KEY_HISTORY = "history"
    private const val NAP_HISTORY_LIMIT = 100

    private const val NEXT_EARLY_MS = 90L * 60L * 1000L
    private const val NEXT_LATE_MS = 120L * 60L * 1000L

    data class NapRecord(
        val start: Long,
        val end: Long,
        val duration: Long
    )

    data class Snapshot(
        val start: Long,
        val end: Long,
        val lastDuration: Long,
        val history: List<NapRecord>,
        val now: Long = System.currentTimeMillis()
    ) {
        val isRunning: Boolean get() = start != 0L
        val nextNapEarly: Long get() = if (end == 0L) 0L else end + NEXT_EARLY_MS
        val nextNapLate: Long get() = if (end == 0L) 0L else end + NEXT_LATE_MS
        val timeSinceLastNap: Long
            get() = if (end == 0L || isRunning) 0L else (now - end).coerceAtLeast(0L)

        // Kept for compatibility with the original stopwatch logic; it is no longer displayed.
        val elapsed: Long
            get() = when {
                isRunning -> (now - start).coerceAtLeast(0L)
                end != 0L -> (now - end).coerceAtLeast(0L)
                else -> 0L
            }
    }

    fun snapshot(context: Context): Snapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val start = prefs.getLong(KEY_START, 0L)
        val end = prefs.getLong(KEY_END, 0L)
        val lastDuration = prefs.getLong(KEY_LAST, 0L)
        return Snapshot(
            start = start,
            end = end,
            lastDuration = lastDuration,
            history = loadHistory(prefs, end, lastDuration)
        )
    }

    /** Starts a nap or ends it. Reminder scheduling is shared by the app and Tile. */
    fun toggle(context: Context, now: Long = System.currentTimeMillis()): Snapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val start = prefs.getLong(KEY_START, 0L)
        if (start == 0L) {
            // Persist the running state before cancelling alarms, so a racing receiver sees it.
            prefs.edit().putLong(KEY_START, now).commit()
            NapReminderScheduler.cancel(context)
        } else {
            val duration = (now - start).coerceAtLeast(0L)
            val history = loadHistory(prefs, prefs.getLong(KEY_END, 0L), prefs.getLong(KEY_LAST, 0L))
                .toMutableList()
            history.add(0, NapRecord(start = start, end = now, duration = duration))
            val historyJson = JSONArray()
            history.take(NAP_HISTORY_LIMIT).forEach { nap ->
                historyJson.put(
                    JSONObject()
                        .put("start", nap.start)
                        .put("end", nap.end)
                        .put("duration", nap.duration)
                )
            }
            // Commit the new STOP timestamp before scheduling alarms against it.
            prefs.edit()
                .putLong(KEY_START, 0L)
                .putLong(KEY_END, now)
                .putLong(KEY_LAST, duration)
                .putString(KEY_HISTORY, historyJson.toString())
                .commit()
            NapReminderScheduler.schedule(context, now)
        }
        return snapshot(context)
    }

    private fun loadHistory(
        prefs: android.content.SharedPreferences,
        lastEnd: Long,
        lastDuration: Long
    ): List<NapRecord> {
        val raw = prefs.getString(KEY_HISTORY, null)
        if (raw.isNullOrBlank()) {
            return if (lastEnd > 0L && lastDuration > 0L) {
                listOf(NapRecord((lastEnd - lastDuration).coerceAtLeast(0L), lastEnd, lastDuration))
            } else {
                emptyList()
            }
        }

        return try {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val napStart = item.optLong("start")
                    val napEnd = item.optLong("end")
                    val duration = item.optLong("duration")
                    if (napStart > 0L && napEnd >= napStart) {
                        add(NapRecord(napStart, napEnd, duration.coerceAtLeast(0L)))
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun formatClock(timestamp: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))

    fun formatSince(durationMs: Long): String {
        val totalMinutes = (durationMs / 60_000L).coerceAtLeast(0L)
        if (totalMinutes < 1L) return "Appena"
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return if (hours > 0L && minutes == 0L) {
            "${hours}h fa"
        } else if (hours > 0L) {
            "${hours}h ${minutes}m fa"
        } else {
            "${minutes}m fa"
        }
    }

    fun formatDuration(durationMs: Long): String {
        val totalMinutes = (durationMs / 60_000L).coerceAtLeast(0L)
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return if (hours > 0L) "${hours}h ${minutes}m" else "${minutes}m"
    }

    // Retained from the original stopwatch implementation for compatibility.
    fun format(durationMs: Long): String {
        val seconds = (durationMs / 1_000L).coerceAtLeast(0L)
        return "%d:%02d:%02d".format(seconds / 3_600L, seconds / 60L % 60L, seconds % 60L)
    }
}
