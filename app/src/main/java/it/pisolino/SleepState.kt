package it.pisolino

import android.content.Context

/** Single source of truth shared by the app Activity and the Wear OS Tile. */
object SleepState {
    private const val PREFS = "sonno"
    private const val KEY_START = "start"
    private const val KEY_END = "end"
    private const val KEY_LAST = "last"

    data class Snapshot(
        val start: Long,
        val end: Long,
        val lastDuration: Long,
        val now: Long = System.currentTimeMillis()
    ) {
        val isRunning: Boolean get() = start != 0L
        val headline: String
            get() = when {
                isRunning -> "Sta dormendo"
                end == 0L -> "Nessun pisolino"
                else -> "Sveglio da"
            }
        val elapsed: Long
            get() = when {
                isRunning -> now - start
                end != 0L -> now - end
                else -> 0L
            }
    }

    fun snapshot(context: Context): Snapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Snapshot(
            start = prefs.getLong(KEY_START, 0L),
            end = prefs.getLong(KEY_END, 0L),
            lastDuration = prefs.getLong(KEY_LAST, 0L)
        )
    }

    /** Starts a nap or ends the active one, preserving the original storage keys. */
    fun toggle(context: Context, now: Long = System.currentTimeMillis()): Snapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val start = prefs.getLong(KEY_START, 0L)
        if (start == 0L) {
            prefs.edit().putLong(KEY_START, now).apply()
        } else {
            prefs.edit()
                .putLong(KEY_START, 0L)
                .putLong(KEY_END, now)
                .putLong(KEY_LAST, (now - start).coerceAtLeast(0L))
                .apply()
        }
        return snapshot(context)
    }

    fun format(durationMs: Long): String {
        val seconds = (durationMs / 1_000L).coerceAtLeast(0L)
        return "%d:%02d:%02d".format(seconds / 3_600L, seconds / 60L % 60L, seconds % 60L)
    }
}
