package it.pisolino

/**
 * Pure timing and identity rules for the two nap alarms.
 * Kept independent of Android so the edge cases can be unit-tested.
 */
internal object AlarmEventPolicy {
    fun effectiveTrigger(originalTrigger: Long, deferredTrigger: Long): Long =
        if (deferredTrigger > 0L) deferredTrigger else originalTrigger

    fun isDueWithinWindow(
        now: Long,
        originalTrigger: Long,
        deferredTrigger: Long,
        maxLateness: Long,
        earlyTolerance: Long = 30_000L
    ): Boolean {
        val trigger = effectiveTrigger(originalTrigger, deferredTrigger)
        val allowedEarly = if (deferredTrigger > 0L) 0L else earlyTolerance
        return now >= trigger - allowedEarly && now - trigger <= maxLateness
    }

    fun nextDeferredTrigger(now: Long, expectedStop: Long): Long =
        maxOf(now + 1_000L, expectedStop + 2_000L)

    fun nextStartupRetryCount(currentRetries: Int, maxRetries: Int): Int? {
        val next = currentRetries + 1
        return if (next <= maxRetries) next else null
    }

    fun isSameEvent(
        activeNapEnd: Long,
        activeSlot: Int,
        napEnd: Long,
        slot: Int
    ): Boolean = activeNapEnd == napEnd && activeSlot == slot
}
