package com.lanbing.smsforwarder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lanbing.smsforwarder.utils.ChargingReading
import com.lanbing.smsforwarder.utils.ChargingReminderMonitor
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ChargingNativeTest {
    @Test fun protectedBatteryBroadcastsAndRealTimerCoalesceContactFlapsWithoutRestart() {
        assumeTrue(Build.MODEL.contains("SDK", true) || Build.FINGERPRINT.startsWith("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        val pid = android.os.Process.myPid()
        val events = CopyOnWriteArrayList<Pair<ChargingReading, () -> Boolean>>()
        val observed = AtomicReference<Boolean?>()
        val window = 5_000L // Accelerated timer for this system integration check; production uses 300,000ms.
        lateinit var monitor: ChargingReminderMonitor
        var created = false
        fun shell(command: String) {
            val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
        fun waitFor(message: String, predicate: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 12_000
            while (!predicate()) { assertTrue(message, SystemClock.elapsedRealtime() < deadline); Thread.sleep(30) }
        }
        fun state(charging: Boolean) {
            shell("dumpsys battery set usb ${if (charging) 1 else 0}")
            shell("dumpsys battery set status ${if (charging) 2 else 3}")
            waitFor("System battery state did not arrive") { observed.get() == charging }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                observed.set(ChargingReading.from(intent)?.charging)
                monitor.observe(intent)
            }
        }
        var registered = false
        try {
            shell("dumpsys battery set ac 0"); shell("dumpsys battery set wireless 0")
            shell("dumpsys battery set usb 0"); shell("dumpsys battery set status 3"); shell("dumpsys battery set level 64")
            prefs.edit().putBoolean(Constants.PREF_ENABLED, true).putBoolean(Constants.PREF_PRIVACY_AGREED, true)
                .putBoolean(Constants.PREF_CHARGING_REMINDER_ENABLED, true).commit()
            instrumentation.runOnMainSync {
                monitor = ChargingReminderMonitor(context, windowMillis = window) { reading, valid -> events += reading to valid }
                created = true
                monitor.start()
                context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                registered = true
            }
            waitFor("Initial battery snapshot missing") { observed.get() == false }
            assertTrue(events.isEmpty())
            state(true); Thread.sleep(350); state(false); Thread.sleep(350); state(true)
            waitFor("Final charging transition missing") { events.size == 1 }
            assertTrue(events.single().first.charging); assertEquals(64, events.single().first.percent)
            assertTrue(events.single().second())
            instrumentation.sendStatus(2, Bundle().apply { putBoolean("chargingStartVerified", true) })

            state(false); Thread.sleep(350); state(true)
            Thread.sleep(window + 700)
            assertEquals("Transient unplug must remain silent", 1, events.size)
            instrumentation.sendStatus(2, Bundle().apply { putBoolean("chargingFlapSuppressed", true) })

            state(false)
            waitFor("Stable unplug transition missing") { events.size == 2 }
            assertFalse(events.last().first.charging); assertTrue(events.last().second())
            prefs.edit().putBoolean(Constants.PREF_CHARGING_REMINDER_ENABLED, false).commit()
            assertFalse("Queued notification survived disabling", events.last().second())
            assertEquals(pid, android.os.Process.myPid())
            instrumentation.sendStatus(2, Bundle().apply { putBoolean("chargingStopAndCancellationVerified", true) })
        } finally {
            instrumentation.runOnMainSync {
                if (registered) context.unregisterReceiver(receiver)
                if (created) monitor.stop()
            }
            prefs.edit().putBoolean(Constants.PREF_ENABLED, false).putBoolean(Constants.PREF_CHARGING_REMINDER_ENABLED, false).commit()
            shell("dumpsys battery reset")
        }
    }
}
