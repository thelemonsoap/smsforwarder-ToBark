package com.lanbing.smsforwarder.utils

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.lanbing.smsforwarder.Constants
import java.util.concurrent.atomic.AtomicLong

data class ChargingReading(val charging: Boolean, val percent: Int, val chargeType: String) {
    companion object {
        fun from(intent: Intent?): ChargingReading? {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return null
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (scale <= 0 || level !in 0..scale) return null
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            val charging = when {
                plugged >= 0 -> plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING
                status == BatteryManager.BATTERY_STATUS_CHARGING -> true
                status == BatteryManager.BATTERY_STATUS_DISCHARGING -> false
                else -> return null
            }
            val type = when (plugged) {
                BatteryManager.BATTERY_PLUGGED_AC -> "AC充电"
                BatteryManager.BATTERY_PLUGGED_USB -> "USB充电"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "无线充电"
                else -> "充电"
            }
            return ChargingReading(charging, (level.toLong() * 100L / scale).toInt(), type)
        }
    }
}

/** One event-driven timer per observation window; enabling/restarting silently takes a fresh baseline. */
internal class ChargingReminderMonitor(
    context: Context,
    private val readBattery: () -> Intent? = { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) },
    private val windowMillis: Long = 300_000L,
    private val deliver: (ChargingReading, () -> Boolean) -> Unit
) {
    private val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val epoch = AtomicLong()
    private val settingsEpoch = AtomicLong()
    @Volatile private var active = false
    @Volatile private var latest: Boolean? = null
    private var tracker: ChargingTransitionTracker? = null
    private var pending: Runnable? = null
    private var pendingDeadline: Long? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Constants.PREF_ENABLED || key == Constants.PREF_PRIVACY_AGREED || key == Constants.PREF_CHARGING_REMINDER_ENABLED) {
            settingsEpoch.incrementAndGet()
            epoch.incrementAndGet() // Invalidate queued workers even if settings are changed off-main.
            if (Looper.myLooper() == Looper.getMainLooper()) rebase() else handler.post { rebase() }
        }
    }

    private fun allowed() = active && prefs.getBoolean(Constants.PREF_ENABLED, false) &&
        prefs.getBoolean(Constants.PREF_PRIVACY_AGREED, false) && prefs.getBoolean(Constants.PREF_CHARGING_REMINDER_ENABLED, false)

    private fun snapshot(): ChargingReading? = runCatching { ChargingReading.from(readBattery()) }.getOrNull()

    fun start() {
        if (active) return
        active = true
        settingsEpoch.incrementAndGet()
        prefs.registerOnSharedPreferenceChangeListener(listener)
        rebase()
    }

    fun stop() {
        active = false
        settingsEpoch.incrementAndGet()
        epoch.incrementAndGet()
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        handler.removeCallbacksAndMessages(null)
        pending = null; pendingDeadline = null; tracker = null; latest = null
    }

    private fun recordStable(charging: Boolean) {
        if (!prefs.getBoolean(Constants.PREF_LAST_CHARGING_STATE_INITIALIZED, false) ||
            prefs.getBoolean(Constants.PREF_LAST_CHARGING_STATE, !charging) != charging) {
            prefs.edit().putBoolean(Constants.PREF_LAST_CHARGING_STATE, charging)
                .putBoolean(Constants.PREF_LAST_CHARGING_STATE_INITIALIZED, true).apply()
        }
    }

    private fun rebase() {
        epoch.incrementAndGet()
        pending?.let(handler::removeCallbacks)
        pending = null; pendingDeadline = null; tracker = null; latest = null
        if (!allowed()) return
        val reading = snapshot() ?: return
        latest = reading.charging
        tracker = ChargingTransitionTracker(reading.charging, windowMillis)
        recordStable(reading.charging)
    }

    private fun updateLatest(reading: ChargingReading?) {
        if (latest != reading?.charging) epoch.incrementAndGet()
        latest = reading?.charging
    }

    fun observe(intent: Intent?) {
        if (!allowed()) return
        val reading = ChargingReading.from(intent)
        updateLatest(reading)
        if (tracker == null && reading != null) {
            tracker = ChargingTransitionTracker(reading.charging, windowMillis)
            recordStable(reading.charging)
        }
        tracker?.observe(reading?.charging, SystemClock.elapsedRealtime())
        schedule()
    }

    private fun schedule() {
        val deadline = tracker?.deadline()
        if (deadline == pendingDeadline && pending != null) return
        pending?.let(handler::removeCallbacks)
        pending = null; pendingDeadline = deadline
        if (deadline == null) return
        val windowSettings = settingsEpoch.get()
        val task = Runnable {
            pending = null; pendingDeadline = null
            if (!allowed() || settingsEpoch.get() != windowSettings) return@Runnable
            val state = tracker ?: return@Runnable
            // Query the latest sticky state, so a late timer never sends an obsolete transition.
            val reading = snapshot()
            updateLatest(reading)
            val now = SystemClock.elapsedRealtime()
            state.observe(reading?.charging, now)
            val confirmed = state.poll(now)
            schedule()
            if (confirmed != null && reading != null) {
                recordStable(confirmed)
                val eventEpoch = epoch.get()
                deliver(reading) {
                    allowed() && epoch.get() == eventEpoch && latest == confirmed &&
                        snapshot()?.charging == confirmed
                }
            }
        }
        pending = task
        handler.postDelayed(task, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }
}
