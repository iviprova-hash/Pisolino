package it.pisolino

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmEventPolicyTest {
    private val fiveMinutes = 5L * 60L * 1000L

    @Test fun originalAlarmIsAcceptedAtItsScheduledTime() {
        val trigger = 10_000_000L
        assertTrue(AlarmEventPolicy.isDueWithinWindow(trigger, trigger, 0L, fiveMinutes))
    }

    @Test fun originalAlarmIsRejectedAfterFiveMinutes() {
        val trigger = 10_000_000L
        assertFalse(AlarmEventPolicy.isDueWithinWindow(trigger + fiveMinutes + 1L, trigger, 0L, fiveMinutes))
    }

    @Test fun deferredSecondAlarmIsNotRejectedByItsOldOriginalDeadline() {
        val original = 10_000_000L
        val deferred = original + 20L * 60L * 1000L
        assertTrue(AlarmEventPolicy.isDueWithinWindow(deferred, original, deferred, fiveMinutes))
    }

    @Test fun deferredAlarmExpiresFiveMinutesAfterItsDeferredDeadline() {
        val original = 10_000_000L
        val deferred = original + 20L * 60L * 1000L
        assertFalse(AlarmEventPolicy.isDueWithinWindow(deferred + fiveMinutes + 1L, original, deferred, fiveMinutes))
    }

    @Test fun deferredAlarmCannotFireBeforeItsDeferredDeadline() {
        val original = 10_000_000L
        val deferred = original + 20L * 60L * 1000L
        assertFalse(AlarmEventPolicy.isDueWithinWindow(deferred - 1L, original, deferred, fiveMinutes))
    }

    @Test fun deferredDeadlineIsAfterExpectedFirstAlarmStop() {
        val now = 20_000_000L
        val expectedStop = now + 60_000L
        assertEquals(expectedStop + 2_000L, AlarmEventPolicy.nextDeferredTrigger(now, expectedStop))
    }

    @Test fun deferredDeadlineNeverMovesIntoThePast() {
        val now = 20_000_000L
        assertEquals(now + 1_000L, AlarmEventPolicy.nextDeferredTrigger(now, now - 60_000L))
    }

    @Test fun startupRetryPolicyAllowsOnlyTwoRetries() {
        assertEquals(1, AlarmEventPolicy.nextStartupRetryCount(0, 2))
        assertEquals(2, AlarmEventPolicy.nextStartupRetryCount(1, 2))
        assertEquals(null, AlarmEventPolicy.nextStartupRetryCount(2, 2))
    }

    @Test fun eventIdentityIncludesNapAndSlot() {
        assertTrue(AlarmEventPolicy.isSameEvent(100L, 1, 100L, 1))
        assertFalse(AlarmEventPolicy.isSameEvent(100L, 0, 100L, 1))
        assertFalse(AlarmEventPolicy.isSameEvent(100L, 1, 200L, 1))
    }
}
