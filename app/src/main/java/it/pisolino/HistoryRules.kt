package it.pisolino

import java.util.Calendar
import java.util.TimeZone

/** Pure validation and interval rules for the nap history. */
internal object HistoryRules {
    private const val MINUTE_MS = 60_000L
    const val MAX_NAP_MS = 14L * 60L * MINUTE_MS

    fun isValidStoredRecord(start: Long, end: Long, now: Long): Boolean =
        start > 0L && end > start && end - start <= MAX_NAP_MS && end <= now + MINUTE_MS

    fun isValidEdit(start: Long, end: Long, now: Long): Boolean =
        isValidStoredRecord(start, end, now)

    fun editedTimes(
        originalStart: Long,
        startHour: Int,
        startMinute: Int,
        endHour: Int,
        endMinute: Int,
        zone: TimeZone = TimeZone.getDefault()
    ): Pair<Long, Long> {
        require(originalStart > 0L)
        require(startHour in 0..23 && endHour in 0..23)
        require(startMinute in 0..59 && endMinute in 0..59)
        fun at(base: Long, hour: Int, minute: Int, dayOffset: Int): Long =
            Calendar.getInstance(zone).apply {
                timeInMillis = base
                add(Calendar.DAY_OF_YEAR, dayOffset)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        val start = (-1..1).map { at(originalStart, startHour, startMinute, it) }
            .minBy { kotlin.math.abs(it - originalStart) }
        val sameDayEnd = at(start, endHour, endMinute, 0)
        val end = if (sameDayEnd > start) sameDayEnd else at(start, endHour, endMinute, 1)
        return start to end
    }

    fun unionDuration(intervals: List<Pair<Long, Long>>, windowStart: Long, windowEnd: Long): Long {
        if (windowEnd <= windowStart) return 0L
        val clipped = intervals.mapNotNull { (start, end) ->
            val left = maxOf(start, windowStart)
            val right = minOf(end, windowEnd)
            if (right > left) left to right else null
        }.sortedBy { it.first }
        if (clipped.isEmpty()) return 0L
        var mergedStart = clipped.first().first
        var mergedEnd = clipped.first().second
        var total = 0L
        for (index in 1 until clipped.size) {
            val (start, end) = clipped[index]
            if (start <= mergedEnd) mergedEnd = maxOf(mergedEnd, end)
            else {
                total += mergedEnd - mergedStart
                mergedStart = start
                mergedEnd = end
            }
        }
        return total + mergedEnd - mergedStart
    }
}
