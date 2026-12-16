package com.lanbing.smsforwarder.utils

import android.content.SharedPreferences
import com.lanbing.smsforwarder.Constants

object BatteryReminderSettings {
    fun highThreshold(value: Int): Int = if (value == 94) 95 else value

    /** Repair the old slider's 94% step without overwriting other custom thresholds. */
    fun migrate(prefs: SharedPreferences) {
        if (prefs.getInt(Constants.PREF_HIGH_BATTERY_THRESHOLD, Constants.DEFAULT_HIGH_BATTERY_THRESHOLD) == 94) {
            prefs.edit().putInt(Constants.PREF_HIGH_BATTERY_THRESHOLD, 95).apply()
        }
    }
}
