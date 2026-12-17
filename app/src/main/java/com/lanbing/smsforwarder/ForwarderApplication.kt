package com.lanbing.smsforwarder

import com.lanbing.smsforwarder.utils.BarkKeyStore

import android.app.Application
import com.lanbing.smsforwarder.utils.WebhookSender
import com.lanbing.smsforwarder.widget.SentMessageStore

class ForwarderApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        com.lanbing.smsforwarder.utils.BatteryReminderSettings.migrate(getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE))
        com.lanbing.smsforwarder.utils.DeviceNameSettings.read(this)
        if (SentMessageStore.migrateLegacySnapshot(this)) {
            com.lanbing.smsforwarder.widget.ServiceStatusWidget.updateAll(this, force = true)
        }
        try { BarkKeyStore.migrateRetryQueue(this) }
        catch (_: Exception) { LogStore.append(this, "重试队列保护未完成，请检查设备密钥库；不会明文重试") }
        // Remember only successful messages; migration is the only startup widget refresh.
        WebhookSender.onMessageSent = { message, kind -> SentMessageStore.record(this, message, kind = kind) }
    }
}
