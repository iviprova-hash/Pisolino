package it.pisolino

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryRulesTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val utc = TimeZone.getTimeZone("UTC")

    @Test fun editedTimesKeepMidnightCrossingNearOriginalDate() {
        val original = 10 * day - 10 * 60_000L
        val (start, end) = HistoryRules.editedTimes(original, 0, 10, 1, 0, utc)
        assertEquals(10 * day + 10 * 60_000L, start)
        assertEquals(10 * day + hour, end)
    }

    @Test fun rejectsNearlyFullDayNap() {
        val now = 20 * day
        assertFalse(HistoryRules.isValidEdit(10 * day, 10 * day + 23 * hour, now))
    }

    @Test fun rejectsFutureRecord() {
        val now = 10 * day
        assertFalse(HistoryRules.isValidStoredRecord(now, now + 2 * hour, now))
    }

    @Test fun overlappingHistoryIntervalsAreCountedOnlyOnce() {
        val start = 10 * day
        val total = HistoryRules.unionDuration(
            listOf(start to start + 2 * hour, start + hour to start + 3 * hour, start + 4 * hour to start + 5 * hour),
            start, start + 6 * hour
        )
        assertEquals(4 * hour, total)
    }

    @Test fun intervalsAreClippedToWindow() {
        val start = 10 * day
        val total = HistoryRules.unionDuration(
            listOf(start - hour to start + hour, start + 2 * hour to start + 4 * hour),
            start, start + 3 * hour
        )
        assertEquals(2 * hour, total)
    }
}
