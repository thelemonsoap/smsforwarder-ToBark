package com.lanbing.smsforwarder.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.lanbing.smsforwarder.Constants

/** One local identity for discovery, connection codes and all reminder templates. */
object DeviceNameSettings {
    const val KEY = "device_display_name"
    const val MAX_LENGTH = 64
    fun normalize(raw: String): String = raw.map { if (it.isISOControl()) ' ' else it }.joinToString("")
        .trim().take(MAX_LENGTH).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
    fun configured(prefs: SharedPreferences): String? = prefs.getString(KEY, null)?.let(::normalize)?.takeIf { it.isNotBlank() }
    @Synchronized fun read(context: Context): String {
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("device_name_template_migration", false)) {
            val saved = PushTemplates.readMap(prefs, Constants.PREF_PUSH_TEMPLATES)
            val updated = migrateTemplates(saved)
            prefs.edit().putString(Constants.PREF_PUSH_TEMPLATES, org.json.JSONObject(updated as Map<*, *>).toString())
                .putBoolean("device_name_template_migration", true).apply()
        }
        configured(prefs)?.let { return it }
        val legacy = context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE).getString("alias", "").orEmpty()
        val name = normalize(legacy).ifBlank { normalize(Build.MODEL.orEmpty()).ifBlank { "我的 Android" } }
        prefs.edit().putString(KEY, name).apply()
        return name
    }
    fun save(context: Context, raw: String): String? {
        val name = normalize(raw).takeIf { it.isNotBlank() } ?: return null
        context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY, name).apply()
        return name
    }
    /** Only exact earlier app defaults are upgraded; user-written templates stay untouched. */
    fun migrateTemplates(templates: Map<String, String>): Map<String, String> = templates.mapValues { (id, template) ->
        val kind = PushTemplateKind.values().firstOrNull { it.id == id }
        if (kind != null && (id.startsWith("battery_") || id.startsWith("charging_")) &&
            template == kind.defaultTemplate.replace("设备：{{Device}}", "设备：{{PhoneInfo}}")) kind.defaultTemplate else template
    }
}
