package com.lanbing.smsforwarder.utils

import android.content.Context
import com.lanbing.smsforwarder.Constants
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class BatteryReminderSettingsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    @Before fun clear() { prefs.edit().clear().commit() }
    @Test fun upgrades94To95WithoutRearmingAnAlreadySentHighReminder() {
        prefs.edit().putInt(Constants.PREF_HIGH_BATTERY_THRESHOLD, 94).putInt(Constants.PREF_LAST_HIGH_BATTERY_REMIND_LEVEL, 96).commit()
        BatteryReminderSettings.migrate(prefs); BatteryReminderSettings.migrate(prefs)
        assertEquals(95, prefs.getInt(Constants.PREF_HIGH_BATTERY_THRESHOLD, -1))
        assertEquals(96, prefs.getInt(Constants.PREF_LAST_HIGH_BATTERY_REMIND_LEVEL, -1))
    }
    @Test fun newInstallsUse95AndOtherCustomThresholdsRemainIntact() {
        BatteryReminderSettings.migrate(prefs)
        assertEquals(95, prefs.getInt(Constants.PREF_HIGH_BATTERY_THRESHOLD, Constants.DEFAULT_HIGH_BATTERY_THRESHOLD))
        listOf(80, 90, 95, 100).forEach { value ->
            prefs.edit().putInt(Constants.PREF_HIGH_BATTERY_THRESHOLD, value).commit(); BatteryReminderSettings.migrate(prefs)
            assertEquals(value, prefs.getInt(Constants.PREF_HIGH_BATTERY_THRESHOLD, -1))
        }
    }
    @Test fun importingOld94AndMissingThresholdsAlsoUses95() {
        ConfigManager.importConfigFromJson(context, "{\"highBatteryThreshold\":94}") { }
        assertEquals(95, prefs.getInt(Constants.PREF_HIGH_BATTERY_THRESHOLD, -1))
        ConfigManager.importConfigFromJson(context, "{}") { }
        assertEquals(95, prefs.getInt(Constants.PREF_HIGH_BATTERY_THRESHOLD, -1))
    }
}
