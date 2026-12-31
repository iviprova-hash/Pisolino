package it.pisolino

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import androidx.wear.tiles.TileService

/** Shared state used by the app and the Wear OS Tile. */
object SleepState {
    private const val PREFS = "sonno"
    private const val KEY_START = "start"
    private const val KEY_END = "end"
    private const val KEY_LAST = "last"
    private const val KEY_HISTORY = "history"
    private const val KEY_DIAPER_LAST = "diaper_last"
    private const val NAP_HISTORY_LIMIT = 100
    private const val HISTORY_RETENTION_MS = 48L * 60L * 60L * 1000L

    data class NapRecord(val start: Long, val end: Long, val duration: Long)

    data class Snapshot(
        val start: Long,
        val end: Long,
        val lastDuration: Long,
        val history: List<NapRecord>,
        val diaperLast: Long = 0L,
        val now: Long = System.currentTimeMillis(),
        val firstWindowMinutes: Int = 90,
        val secondWindowMinutes: Int = 120
    ) {
        val isRunning: Boolean get() = start != 0L
        val nextNapEarly: Long get() = if (end == 0L) 0L else end + firstWindowMinutes * 60_000L
        val nextNapLate: Long get() = if (end == 0L) 0L else end + secondWindowMinutes * 60_000L
        val timeSinceLastNap: Long
            get() = if (end == 0L || isRunning) 0L else (now - end).coerceAtLeast(0L)
        val elapsed: Long
            get() = when {
                isRunning -> (now - start).coerceAtLeast(0L)
                end != 0L -> (now - end).coerceAtLeast(0L)
                else -> 0L
            }
    }

    fun snapshot(context: Context): Snapshot = snapshot(context, System.currentTimeMillis())

    fun snapshot(context: Context, now: Long): Snapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        cleanupExpiredHistory(prefs, now)
        val start = prefs.getLong(KEY_START, 0L)
        val end = prefs.getLong(KEY_END, 0L)
        val lastDuration = prefs.getLong(KEY_LAST, 0L)
        val windows = NapReminderScheduler.configuredWindowMinutes(context)
        return Snapshot(
            start = start,
            end = end,
            lastDuration = lastDuration,
            history = loadHistory(prefs, end, lastDuration, now),
            diaperLast = prefs.getLong(KEY_DIAPER_LAST, 0L),
            now = now,
            firstWindowMinutes = windows.first,
            secondWindowMinutes = windows.second
        )
    }

    /** Sum of sleep overlapping the rolling daily window 07:00–07:00. */
    fun totalSleepInCurrentWindow(snapshot: Snapshot): Long {
        val calendar = Calendar.getInstance().apply { timeInMillis = snapshot.now }
        if (calendar.get(Calendar.HOUR_OF_DAY) < 7) calendar.add(Calendar.DAY_OF_YEAR, -1)
        calendar.set(Calendar.HOUR_OF_DAY, 7)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        val windowStart = calendar.timeInMillis
        val endCalendar = calendar.clone() as Calendar
        endCalendar.add(Calendar.DAY_OF_YEAR, 1)
        val windowEnd = endCalendar.timeInMillis

        val intervals = snapshot.history.map { it.start to it.end }.toMutableList()
        if (snapshot.isRunning) intervals.add(snapshot.start to snapshot.now)

        return HistoryRules.unionDuration(intervals, windowStart, windowEnd)
    }

    /** Starts or ends a nap. Kept for the app's single toggle control. */
    @Synchronized
    fun toggle(context: Context, now: Long = System.currentTimeMillis()): Snapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.getLong(KEY_START, 0L) == 0L) {
            startNap(context, now)
            snapshot(context, now)
        } else {
            stopNap(context, now)
            snapshot(context, now)
        }
    }

    /** Idempotent start operation for Tile clicks: duplicate requests cannot stop a nap. */
    @Synchronized
    fun startNap(context: Context, now: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY_START, 0L) != 0L) return
        // Commit running state before cancellation so racing receivers suppress delivery.
        prefs.edit().putLong(KEY_START, now).commit()
        NapReminderScheduler.cancel(context)
        requestTileUpdate(context)
    }

    /** Idempotent stop operation for Tile clicks: duplicate requests cannot restart a nap. */
    @Synchronized
    fun stopNap(context: Context, now: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val start = prefs.getLong(KEY_START, 0L)
        if (start == 0L) return

        cleanupExpiredHistory(prefs, now)
        val duration = (now - start).coerceAtLeast(0L)
        val history = loadHistory(
            prefs,
            prefs.getLong(KEY_END, 0L),
            prefs.getLong(KEY_LAST, 0L),
            now
        ).toMutableList()
        history.add(0, NapRecord(start = start, end = now, duration = duration))
        val historyJson = JSONArray()
        history.take(NAP_HISTORY_LIMIT).forEach { nap ->
            historyJson.put(
                JSONObject().put("start", nap.start).put("end", nap.end).put("duration", nap.duration)
            )
        }
        prefs.edit()
            .putLong(KEY_START, 0L)
            .putLong(KEY_END, now)
            .putLong(KEY_LAST, duration)
            .putString(KEY_HISTORY, historyJson.toString())
            .commit()
        NapReminderScheduler.schedule(context, now)
        requestTileUpdate(context)
    }

    /** Records a diaper change immediately from the Tile baby-face button. */
    fun recordDiaperNow(context: Context, now: Long = System.currentTimeMillis()) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_DIAPER_LAST, now)
            .commit()
        requestTileUpdate(context)
    }

    /** Stores a manually selected elapsed time since the last diaper change. */
    fun setDiaperElapsed(context: Context, elapsedMs: Long, now: Long = System.currentTimeMillis()) {
        val safeElapsed = elapsedMs.coerceAtLeast(0L)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_DIAPER_LAST, (now - safeElapsed).coerceAtLeast(0L))
            .commit()
        requestTileUpdate(context)
    }

    /** Replaces one completed nap record after the user confirms edited timestamps. */
    fun updateHistoryRecord(context: Context, original: NapRecord, updated: NapRecord): Boolean {
        val now = System.currentTimeMillis()
        if (!HistoryRules.isValidEdit(updated.start, updated.end, now)) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastEnd = prefs.getLong(KEY_END, 0L)
        val lastDuration = prefs.getLong(KEY_LAST, 0L)
        val records = loadHistory(prefs, lastEnd, lastDuration, now).toMutableList()
        val index = records.indexOfFirst { it.start == original.start && it.end == original.end }
        if (index < 0) return false

        val isLatest = lastEnd == original.end
        if (isLatest && !NapReminderScheduler.canRescheduleHistoryEdit(context, lastEnd)) return false
        val normalized = NapRecord(updated.start, updated.end, updated.end - updated.start)
        if (records.withIndex().any { (otherIndex, other) ->
                otherIndex != index && normalized.start < other.end && normalized.end > other.start
            }) return false

        records[index] = normalized
        val json = JSONArray()
        records.sortedByDescending { it.end }.take(NAP_HISTORY_LIMIT).forEach { nap ->
            json.put(JSONObject().put("start", nap.start).put("end", nap.end).put("duration", nap.end - nap.start))
        }
        val editor = prefs.edit().putString(KEY_HISTORY, json.toString())
        if (isLatest) editor.putLong(KEY_END, normalized.end).putLong(KEY_LAST, normalized.duration)
        val saved = editor.commit()
        if (saved && isLatest) NapReminderScheduler.rescheduleAfterHistoryEdit(context, original.end, normalized.end)
        if (saved) requestTileUpdate(context)
        return saved
    }

    /** Deletes completed nap records and last-nap summary, but never stops a running nap. */
    fun clearHistory(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_HISTORY).remove(KEY_END).remove(KEY_LAST).commit()
        NapReminderScheduler.cancel(context)
        requestTileUpdate(context)
    }

    fun cleanupExpiredHistory(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        cleanupExpiredHistory(prefs, System.currentTimeMillis())
    }

    private fun cleanupExpiredHistory(prefs: android.content.SharedPreferences, now: Long) {
        val lastEnd = prefs.getLong(KEY_END, 0L)
        val lastDuration = prefs.getLong(KEY_LAST, 0L)
        val records = loadHistory(prefs, lastEnd, lastDuration, now)
        val raw = prefs.getString(KEY_HISTORY, null)
        if (!raw.isNullOrBlank() && historyNeedsBackup(raw, now)) {
            prefs.edit().putString("history_backup", raw).putLong("history_backup_at", now).commit()
        }
        val shouldPersist = raw != null || (lastEnd > 0L && lastDuration > 0L)
        if (shouldPersist) {
            val json = JSONArray()
            records.take(NAP_HISTORY_LIMIT).forEach { nap ->
                json.put(JSONObject().put("start", nap.start).put("end", nap.end).put("duration", nap.duration))
            }
            val cleaned = json.toString()
            if (cleaned != raw) {
                prefs.edit().putString(KEY_HISTORY, cleaned).apply()
            }
        }
        if (lastEnd > 0L && now - lastEnd >= HISTORY_RETENTION_MS) {
            prefs.edit().remove(KEY_END).remove(KEY_LAST).commit()
        }
    }

    private fun loadHistory(
        prefs: android.content.SharedPreferences,
        lastEnd: Long,
        lastDuration: Long,
        now: Long
    ): List<NapRecord> {
        val cutoff = now - HISTORY_RETENTION_MS
        val raw = prefs.getString(KEY_HISTORY, null)
        if (raw.isNullOrBlank()) {
            val start = lastEnd - lastDuration
            return if (lastEnd > cutoff && HistoryRules.isValidStoredRecord(start, lastEnd, now)) {
                listOf(NapRecord(start, lastEnd, lastEnd - start))
            } else emptyList()
        }

        return try {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val napStart = item.optLong("start")
                    val napEnd = item.optLong("end")
                    if (napEnd > cutoff && HistoryRules.isValidStoredRecord(napStart, napEnd, now)) {
                        add(NapRecord(napStart, napEnd, napEnd - napStart))
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun historyNeedsBackup(raw: String, now: Long): Boolean = runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).any { index ->
            val item = array.optJSONObject(index) ?: return@any true
            val start = item.optLong("start")
            val end = item.optLong("end")
            val duration = item.optLong("duration", -1L)
            !HistoryRules.isValidStoredRecord(start, end, now) || duration != end - start
        }
    }.getOrDefault(true)

    private fun requestTileUpdate(context: Context) {
        runCatching { TileService.getUpdater(context).requestUpdate(PisolinoTileService::class.java) }
    }

    fun formatClock(timestamp: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))

    fun formatSince(durationMs: Long): String {
        val totalMinutes = (durationMs / 60_000L).coerceAtLeast(0L)
        if (totalMinutes < 1L) return "Appena"
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return if (hours > 0L && minutes == 0L) "${hours}h fa"
        else if (hours > 0L) "${hours}h ${minutes}m fa"
        else "${minutes}m fa"
    }

    fun formatDuration(durationMs: Long): String {
        val totalMinutes = (durationMs / 60_000L).coerceAtLeast(0L)
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return if (hours > 0L) "${hours}h ${minutes}m" else "${minutes}m"
    }

    fun format(durationMs: Long): String {
        val seconds = (durationMs / 1_000L).coerceAtLeast(0L)
        return "%d:%02d:%02d".format(seconds / 3_600L, seconds / 60L % 60L, seconds % 60L)
    }
}
