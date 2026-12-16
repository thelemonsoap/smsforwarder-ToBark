package com.lanbing.smsforwarder.utils

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import com.lanbing.smsforwarder.Constants
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
@LooperMode(LooperMode.Mode.PAUSED)
class ChargingReminderMonitorTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    private var sticky: Intent? = null
    private val emitted = mutableListOf<Pair<ChargingReading, () -> Boolean>>()
    private lateinit var monitor: ChargingReminderMonitor
    private fun intent(charging: Boolean, percent: Int = 60, plug: Int = BatteryManager.BATTERY_PLUGGED_USB) = Intent(Intent.ACTION_BATTERY_CHANGED)
        .putExtra(BatteryManager.EXTRA_LEVEL, percent).putExtra(BatteryManager.EXTRA_SCALE, 100)
        .putExtra(BatteryManager.EXTRA_PLUGGED, if (charging) plug else 0)
        .putExtra(BatteryManager.EXTRA_STATUS, if (charging) BatteryManager.BATTERY_STATUS_CHARGING else BatteryManager.BATTERY_STATUS_DISCHARGING)
    private fun observe(charging: Boolean, percent: Int = 60) { sticky = intent(charging, percent); monitor.observe(sticky) }
    private fun advance(ms: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }
    @Before fun setup() {
        prefs.edit().clear().putBoolean(Constants.PREF_ENABLED, true).putBoolean(Constants.PREF_PRIVACY_AGREED, true)
            .putBoolean(Constants.PREF_CHARGING_REMINDER_ENABLED, true).commit()
        sticky = intent(false)
        monitor = ChargingReminderMonitor(context, readBattery = { sticky }) { reading, valid -> emitted += reading to valid }
        monitor.start()
    }
    @After fun close() { monitor.stop() }

    @Test fun repeatedContactFlapsAreCoalescedAtTheOriginalDeadline() {
        observe(true); advance(100_000); observe(false); advance(100_000); observe(true, 64)
        advance(99_999); assertTrue(emitted.isEmpty()); advance(1)
        assertEquals(1, emitted.size); assertTrue(emitted.single().first.charging)
        assertEquals(64, emitted.single().first.percent); assertTrue(emitted.single().second())
        repeat(10) { observe(true, 64) }; advance(600_000); assertEquals(1, emitted.size)
        observe(false, 63); advance(300_000); assertEquals(2, emitted.size); assertFalse(emitted.last().first.charging)
    }
    @Test fun temporaryDisconnectAndReturnToBaselineRemainQuiet() {
        observe(true); advance(100_000); observe(false); advance(200_000)
        assertTrue(emitted.isEmpty()); assertFalse(prefs.getBoolean(Constants.PREF_LAST_CHARGING_STATE, true))
        observe(true); advance(300_000); assertEquals(1, emitted.size)
        emitted.clear(); observe(false); advance(20_000); observe(true); advance(280_000)
        assertTrue(emitted.isEmpty())
    }
    @Test fun finalStickySnapshotOverridesAnOutdatedBroadcast() {
        observe(true); advance(299_999); sticky = intent(false); advance(1)
        assertTrue(emitted.isEmpty())
        observe(true); advance(299_999); sticky = null; advance(1); assertTrue(emitted.isEmpty())
        observe(true); advance(300_000); assertEquals(1, emitted.size)
    }
    @Test fun togglingSettingsAndRestartingOnlySeedTheCurrentState() {
        observe(true); advance(299_999)
        prefs.edit().putBoolean(Constants.PREF_CHARGING_REMINDER_ENABLED, false).commit(); advance(1)
        prefs.edit().putBoolean(Constants.PREF_CHARGING_REMINDER_ENABLED, true).commit(); advance(600_000)
        assertTrue(emitted.isEmpty()); assertTrue(prefs.getBoolean(Constants.PREF_LAST_CHARGING_STATE, false))
        observe(false); advance(100_000); monitor.stop(); monitor.start(); advance(600_000)
        assertTrue(emitted.isEmpty()); assertFalse(prefs.getBoolean(Constants.PREF_LAST_CHARGING_STATE, true))
    }
    @Test fun queuedConfirmationIsInvalidatedEvenIfContactReturnsBeforeSending() {
        observe(true); advance(300_000); val valid = emitted.single().second
        assertTrue(valid()); observe(false); observe(true); assertFalse(valid())
        advance(300_000); assertEquals(1, emitted.size)
        monitor.stop(); assertFalse(valid())
    }
    @Test fun disablePrivacyOrServiceCancelsPendingAndQueuedNotifications() {
        observe(true); advance(300_000); val valid = emitted.single().second
        prefs.edit().putBoolean(Constants.PREF_PRIVACY_AGREED, false).commit(); assertFalse(valid())
        prefs.edit().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        emitted.clear(); observe(false); advance(299_999)
        prefs.edit().putBoolean(Constants.PREF_ENABLED, false).commit(); advance(1); assertTrue(emitted.isEmpty())
        prefs.edit().putBoolean(Constants.PREF_ENABLED, true).commit(); advance(600_000); assertTrue(emitted.isEmpty())
    }
    @Test fun fullButStillPluggedInDoesNotBecomeADisconnect() {
        val full = intent(true, 100).putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_FULL)
        assertTrue(ChargingReading.from(full)!!.charging)
        assertNull(ChargingReading.from(Intent(Intent.ACTION_BATTERY_CHANGED)))
        assertNull(ChargingReading.from(intent(false).putExtra(BatteryManager.EXTRA_SCALE, 0)))
        assertNull(ChargingReading.from(intent(false).putExtra(BatteryManager.EXTRA_PLUGGED, -1).putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)))
    }
    @Test fun steadyReadingsDoNotRewriteBaselinePreferences() {
        var writes = 0
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == Constants.PREF_LAST_CHARGING_STATE) writes++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        repeat(100) { observe(false) }; advance(600_000); assertEquals(0, writes)
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }
}
