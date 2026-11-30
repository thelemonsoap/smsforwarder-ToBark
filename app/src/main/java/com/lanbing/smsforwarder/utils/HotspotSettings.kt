package com.lanbing.smsforwarder.utils

import android.content.Context
import android.content.SharedPreferences
import com.lanbing.smsforwarder.Constants

/** Optional, manually entered hotspot details. No privileged Wi-Fi configuration access. */
object HotspotSettings {
    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    fun name(prefs: SharedPreferences): String = prefs.getString(Constants.PREF_HOTSPOT_NAME, "").orEmpty()
    fun password(prefs: SharedPreferences): String? = try {
        prefs.getString(Constants.PREF_HOTSPOT_PASSWORD, null)?.let(BarkKeyStore::readHotspotPassword)?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) { null }
    fun validName(value: String) = value.toByteArray(Charsets.UTF_8).size <= 32 && value.none { it.code < 32 || it.code == 127 }
    fun validPassword(value: String) = value.length <= 128 && value.none { it.code < 32 || it.code == 127 }

    fun save(context: Context, name: String, newPassword: String, includePassword: Boolean, enable: Boolean? = null) {
        require(validName(name)) { "热点名称最多32字节，不能含换行" }
        require(validPassword(newPassword)) { "密码不能含换行，最多128字" }
        val prefs = prefs(context)
        val protected = newPassword.takeIf { it.isNotEmpty() }?.let(BarkKeyStore::protectHotspotPassword)
        val hasPassword = protected != null || password(prefs) != null
        check(prefs.edit().apply {
            putString(Constants.PREF_HOTSPOT_NAME, name)
            if (protected != null) putString(Constants.PREF_HOTSPOT_PASSWORD, protected)
            putBoolean(Constants.PREF_HOTSPOT_INCLUDE_PASSWORD, includePassword && hasPassword)
            putBoolean(Constants.PREF_HOTSPOT_SETUP_OFFERED, true)
            if (enable != null) putBoolean(Constants.PREF_HOTSPOT_ENABLED, enable)
        }.commit()) { "热点资料保存失败" }
    }

    fun message(prefs: SharedPreferences, time: String): PushMessage = PushMessageFactory.hotspot(name(prefs),
        if (prefs.getBoolean(Constants.PREF_HOTSPOT_INCLUDE_PASSWORD, false)) password(prefs) else null, time)
}
