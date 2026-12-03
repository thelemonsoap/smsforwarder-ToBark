package com.lanbing.smsforwarder.utils

import android.content.Context
import com.lanbing.smsforwarder.Channel
import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.ExportConfig
import com.lanbing.smsforwarder.widget.SentMessageStore
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class PushTemplateDeliveryTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(Constants.PREFS_NAME,Context.MODE_PRIVATE)
    @Before fun clear() {
        TestAndroidKeyStore.install()
        prefs.edit().clear().commit()
        context.getSharedPreferences("widget_last_sent", Context.MODE_PRIVATE).edit().clear().commit()
    }
    @After fun clearProvider() { TestAndroidKeyStore.uninstall() }
    @Test fun actualBarkRequestAndWidgetSnapshotUseTheRenderedBody() {
        val fixture=EncryptedBarkFixture();val server=fixture.server
        try {
            PushTemplates.save(prefs,PushTemplateKind.APP_NOTIFICATION,"{{Content}}\n[{{AppName}}] {{Channel}}")
            server.enqueue(MockResponse().setResponseCode(200).setBody("{\"code\":200}"))
            val text=PushMessageFactory.example(PushTemplateKind.APP_NOTIFICATION).render(prefs,"Bark")
            assertTrue(WebhookSender.sendTextMessage(server.url("/device/").toString(),text,ChannelType.GENERIC_WEBHOOK,encryptionKey=EncryptedBarkFixture.key).success)
            val json=EncryptedBarkFixture.decrypt(JSONObject(server.takeRequest().body.readUtf8()))
            assertEquals("会议改到下午三点。\n[微信] Bark",json.getString("body"))
            assertEquals(text,SentMessageStore.read(context).text)
        } finally { fixture.close() }
    }
    private fun config()=ExportConfig(emptyList(),emptyList(),true,true,true,
        batteryReminderEnabled=false,lowBatteryReminderEnabled=true,highBatteryReminderEnabled=true,
        chargingReminderEnabled=true,batteryReminderChannelId=null,lowBatteryThreshold=20,highBatteryThreshold=90,
        customSim1Phone=null,customSim2Phone=null,startOnBoot=false,
        globalMessageTemplate="{{Sender}}：{{Content}}",
        pushTemplates=mapOf("app_notification" to "{{Content}}\n来自 {{AppName}}","signal_lte" to "LTE {{Time}}"),
        appNotificationTemplates=mapOf("com.example.chat" to "专属 {{Title}}"))
    @Test fun exportAndImportRoundTripBothSharedAndPerAppTemplates() {
        val json=ConfigManager.generateConfigJson(config())
        var completed=false
        ConfigManager.importConfigFromJson(context,json) { completed=true }
        assertTrue(completed)
        assertEquals(config().pushTemplates,PushTemplates.readMap(prefs,Constants.PREF_PUSH_TEMPLATES))
        assertEquals(config().appNotificationTemplates,PushTemplates.readMap(prefs,Constants.PREF_APP_PUSH_TEMPLATES))
        assertEquals(config().globalMessageTemplate,prefs.getString(Constants.PREF_GLOBAL_MESSAGE_TEMPLATE,null))
    }
    @Test fun callSpeedPreferenceRoundTripsAndOldBackupsUseFastMode() {
        val slow = config().copy(callFastReminderEnabled = false)
        val json = ConfigManager.generateConfigJson(slow)
        assertFalse(JSONObject(json).getBoolean("callFastReminderEnabled"))
        ConfigManager.importConfigFromJson(context, json) { }
        assertFalse(prefs.getBoolean(Constants.PREF_CALL_FAST_REMINDER_ENABLED, true))
        val legacy = JSONObject(json).apply { remove("callFastReminderEnabled") }
        ConfigManager.importConfigFromJson(context, legacy.toString()) { }
        assertTrue(prefs.getBoolean(Constants.PREF_CALL_FAST_REMINDER_ENABLED, false))
    }
    @Test fun importingAnOlderBackupDoesNotEraseNewTemplates() {
        PushTemplates.save(prefs,PushTemplateKind.SIGNAL_5G,"5G {{Time}}")
        val json=JSONObject(ConfigManager.generateConfigJson(config())).apply { remove("pushTemplates");remove("appNotificationTemplates") }
        var completed=false;ConfigManager.importConfigFromJson(context,json.toString()) { completed=true }
        assertTrue(completed);assertEquals("5G {{Time}}",PushTemplates.saved(prefs,PushTemplateKind.SIGNAL_5G))
    }
    @Test fun invalidTemplateImportCannotPartlyOverwriteExistingChannels() {
        val channel=Channel("old","原通道",ChannelType.GENERIC_WEBHOOK,"https://example.invalid/")
        ChannelLoader.saveChannels(prefs,listOf(channel))
        val json=JSONObject(ConfigManager.generateConfigJson(config())).put("pushTemplates",JSONObject().put("signal_lte",42))
        var completed=false;ConfigManager.importConfigFromJson(context,json.toString()) { completed=true }
        assertFalse(completed);assertEquals(listOf(channel),ChannelLoader.loadChannels(prefs))
    }
    @Test fun exportedConfigDoesNotContainEncryptionKeys() {
        val channel = Channel("secret-channel", "Bark", ChannelType.GENERIC_WEBHOOK, "https://example.invalid/device/")
        val key = "DoNotExportThisSecretKey0123456789"
        context.getSharedPreferences("bark_encryption_keys_v3", Context.MODE_PRIVATE)
            .edit().putString(channel.id, key).commit()
        val json = ConfigManager.generateConfigJson(config().copy(channels = listOf(channel)))
        assertFalse(json.contains(key))
        assertFalse(JSONObject(json).getJSONArray("channels").getJSONObject(0).has("encryptionKey"))
        assertNull(BarkKeyStore.read(context, channel.id)) // A corrupt/local plaintext value is not accepted as a key.
    }
    @Test fun importsKeepBarkEncryptionEnabledAndRequireFreshConsentToShareHotspotPasswords() {
        HotspotSettings.save(context, "我的热点", "HotspotPrivate472", true)
        val plain = Channel("plain", "不加密通道", ChannelType.GENERIC_WEBHOOK, "https://example.invalid/device/", barkEncryptionEnabled = false)
        val json = ConfigManager.generateConfigJson(config().copy(channels = listOf(plain)))
        assertFalse(json.contains("HotspotPrivate472")); assertFalse(json.contains("我的热点"))
        assertFalse(JSONObject(json).getJSONArray("channels").getJSONObject(0).getBoolean("barkEncryptionEnabled"))
        var completed = false
        ConfigManager.importConfigFromJson(context, json) { completed = true }
        assertTrue(completed)
        assertTrue(ChannelLoader.loadChannels(prefs).single().barkEncryptionEnabled)
        assertFalse(prefs.getBoolean(Constants.PREF_HOTSPOT_INCLUDE_PASSWORD, true))
        assertEquals("HotspotPrivate472", HotspotSettings.password(prefs))
    }
    @Test fun mergedApplicationManifestDisablesSystemBackup() {
        assertEquals(0, context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP)
    }
    @Test fun legacyPlaintextCannotBeUsedAsAnEncryptedRetryQueue() {
        try {
            BarkKeyStore.readRetryQueue("[{\"content\":\"private SMS\"}]")
            fail("A legacy queue must be migrated before reading")
        } catch (_: IllegalArgumentException) { }
    }
    @Test fun unknownImportedChannelTypeDoesNotDowngradeToPlaintext() {
        val channel = Channel("existing", "Bark", ChannelType.GENERIC_WEBHOOK, "https://example.invalid/device/")
        ChannelLoader.saveChannels(prefs, listOf(channel))
        val json = JSONObject(ConfigManager.generateConfigJson(config().copy(channels = listOf(channel))))
        json.getJSONArray("channels").getJSONObject(0).put("type", "UNKNOWN_BARK_TYPE")
        var completed = false
        ConfigManager.importConfigFromJson(context, json.toString()) { completed = true }
        assertFalse(completed)
        assertEquals(listOf(channel), ChannelLoader.loadChannels(prefs))
    }
}
