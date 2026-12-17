package com.lanbing.smsforwarder.utils

import org.junit.Assert.*
import org.junit.Test

class ChargingTransitionsTest {
    @Test fun firstReadingIsSilentAndOnlyChangesOpenAWindow() {
        val tracker = ChargingTransitionTracker()
        tracker.observe(null, 0); assertNull(tracker.deadline())
        tracker.observe(true, 50); assertTrue(tracker.stable!!); assertNull(tracker.deadline())
        tracker.observe(false, 100); assertEquals(300_100L, tracker.deadline())
    }
    @Test fun flappingUsesTheSameFixedFiveMinuteWindowAsSignalReminders() {
        val charging = ChargingTransitionTracker(false)
        val signal = SignalTransitionTracker(MobileSignal.LTE)
        listOf(0L to true, 90_000L to false, 170_000L to true, 299_999L to false).forEach { (time, state) ->
            charging.observe(state, time)
            signal.observe(if (state) MobileSignal.FIVE_G else MobileSignal.LTE, time)
            assertEquals(signal.deadline(), charging.deadline())
        }
        assertNull(charging.poll(300_000)); assertNull(signal.poll(300_000))
    }
    @Test fun finalDifferenceEmitsOnlyOnceWithoutExtendingForIntermediateFlaps() {
        val tracker = ChargingTransitionTracker(false)
        tracker.observe(true, 0); tracker.observe(false, 100_000); tracker.observe(true, 299_999)
        assertNull(tracker.poll(299_999)); assertEquals(true, tracker.poll(300_000))
        assertNull(tracker.poll(600_000)); tracker.observe(true, 600_001); assertNull(tracker.deadline())
    }
    @Test fun confirmedDisconnectGetsItsOwnWindow() {
        val tracker = ChargingTransitionTracker(true)
        tracker.observe(false, 0); assertEquals(false, tracker.poll(300_000))
        tracker.observe(true, 300_010); assertEquals(600_010L, tracker.deadline())
        assertNull(tracker.poll(600_009)); assertEquals(true, tracker.poll(600_010))
    }
    @Test fun unknownAtWindowEndIsNotTreatedAsUnplugged() {
        val tracker = ChargingTransitionTracker(true)
        tracker.observe(false, 0); tracker.observe(null, 10_000)
        assertNull(tracker.poll(300_000)); assertEquals(true, tracker.stable)
        tracker.observe(false, 400_000); assertEquals(false, tracker.poll(700_000))
    }
    @Test fun aLateTimerDoesNotReplayIntermediateStates() {
        val tracker = ChargingTransitionTracker(false)
        tracker.observe(true, 0); tracker.observe(false, 100_000)
        assertNull(tracker.poll(2_000_000)); assertNull(tracker.deadline())
    }
}
