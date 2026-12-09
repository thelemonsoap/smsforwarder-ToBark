package com.lanbing.smsforwarder.utils

import android.content.Context
import android.os.Looper
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.Channel
import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.localsend.LocalSendManager
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class DeviceNameSettingsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    private val legacy get() = context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE)
    @Before fun setup() { prefs.edit().clear().commit(); legacy.edit().clear().commit(); TestAndroidKeyStore.install() }
    @After fun cleanup() { TestAndroidKeyStore.uninstall() }
    @Test fun upgradingPreservesTheOldLocalSendNameAndThenUsesOnlyTheGlobalName() {
        legacy.edit().putString("alias", "我的转发手机").commit()
        assertEquals("我的转发手机", DeviceNameSettings.read(context))
        DeviceNameSettings.save(context, "统一名称")
        legacy.edit().putString("alias", "过期的旧名称").commit()
        assertEquals("统一名称", DeviceNameSettings.read(context))
    }
    @Test fun eitherSettingsOrTheTransferPageUpdatesOneLiveIdentity() {
        val manager = LocalSendManager(context)
        DeviceNameSettings.save(context, "设置修改")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("设置修改", manager.state.value.alias)
        manager.setAlias("传输页修改")
        assertEquals("传输页修改", DeviceNameSettings.read(context))
        assertEquals("传输页修改", manager.state.value.alias)
        assertEquals("传输页修改", LocalSendManager(context).state.value.alias)
        manager.stop()
    }
    @Test fun blankAndControlOnlyNamesCannotReplaceAValidNameAndEmojiIsNotSplit() {
        DeviceNameSettings.save(context, "保留")
        assertNull(DeviceNameSettings.save(context, "\n\u0000\t "))
        assertEquals("保留", DeviceNameSettings.read(context))
        assertEquals("名字  后缀", DeviceNameSettings.normalize(" 名字\n\u0000后缀 "))
        val name = DeviceNameSettings.normalize("a".repeat(63) + "📱")
        assertEquals(63, name.length); assertFalse(name.last().isHighSurrogate())
    }
    @Test fun queuedReminderDefaultsAndBothTemplateAliasesUseTheLatestGlobalName() {
        val messages = PushTemplateKind.values().map { PushMessageFactory.example(it, device = "旧型号") }
        DeviceNameSettings.save(context, "统一手机")
        for (message in messages) {
            if (message.kind != PushTemplateKind.SMS) {
                assertTrue(message.kind.id, message.render(prefs, "Bark").contains("设备：统一手机"))
                assertFalse(message.kind.id, message.render(prefs, "Bark").contains("设备：旧型号"))
            }
            PushTemplates.save(prefs, message.kind, "{{Device}}/{device}")
            assertEquals(message.kind.id, "统一手机/统一手机", message.render(prefs, "Bark"))
        }
    }
    @Test fun changingTheDeviceNameNeverRewritesRemoteNotificationTextOrTheWifiSsid() {
        DeviceNameSettings.save(context, "新设备")
        val content = "来自旧设备，设备：旧型号，{{Device}}保留为原文"
        val app = PushMessageFactory.app(AppNotification("id", "com.example.chat", "微信", "标题", content, 0), "12:00", "旧型号")
        PushTemplates.save(prefs, app.kind, "{{Content}}")
        assertEquals(content, app.render(prefs, "Bark"))
        val hotspot = PushMessageFactory.hotspot("真实WiFi名称", null, device = "旧型号")
        assertTrue(hotspot.render(prefs, "Bark").contains("热点：真实WiFi名称"))
        assertTrue(hotspot.render(prefs, "Bark").contains("设备：新设备"))
        DeviceNameSettings.save(context, "{{HotspotPassword}}")
        PushTemplates.save(prefs, hotspot.kind, "{{Device}}")
        assertEquals("{{HotspotPassword}}", hotspot.render(prefs, "Bark"))
    }
    @Test fun realEncryptedSmsAndEveryReminderCarryTheSameDeviceName() {
        DeviceNameSettings.save(context, "加密统一手机")
        EncryptedBarkFixture().use { fixture ->
            val url = fixture.server.url("/device/").toString()
            fixture.server.enqueue(MockResponse().setBody("{\"code\":200}"))
            assertTrue(WebhookSender.sendSmsForward(url, "10086", "原始短信", null, ChannelType.GENERIC_WEBHOOK, false, false,
                encryptionKey = EncryptedBarkFixture.key, deviceName = DeviceNameSettings.read(context)).success)
            val sms = EncryptedBarkFixture.decrypt(JSONObject(fixture.server.takeRequest().body.readUtf8())).getString("body")
            assertTrue(sms.contains("设备：加密统一手机")); assertTrue(sms.contains("原始短信"))
            for (kind in PushTemplateKind.values().filter { it != PushTemplateKind.SMS }) {
                fixture.server.enqueue(MockResponse().setBody("{\"code\":200}"))
                val body = PushMessageFactory.example(kind).render(prefs, "Bark")
                assertTrue(WebhookSender.sendTextMessage(url, body, ChannelType.GENERIC_WEBHOOK, EncryptedBarkFixture.key).success)
                assertTrue(kind.id, EncryptedBarkFixture.decrypt(JSONObject(fixture.server.takeRequest().body.readUtf8())).getString("body").contains("设备：加密统一手机"))
            }
        }
    }
    @Test fun invalidImportedNameCannotPartiallyOverwriteExistingSettingsAndOlderBackupsKeepTheName() {
        DeviceNameSettings.save(context, "本机名称")
        val channel = Channel("keep", "保留通道", ChannelType.GENERIC_WEBHOOK, "https://example.test/device/")
        ChannelLoader.saveChannels(prefs, listOf(channel))
        var imported = false
        ConfigManager.importConfigFromJson(context, "{\"deviceName\":42,\"channels\":[]}") { imported = true }
        assertFalse(imported); assertEquals("本机名称", DeviceNameSettings.read(context))
        assertEquals("keep", ChannelLoader.loadChannels(prefs).single().id)
        ConfigManager.importConfigFromJson(context, "{\"channels\":[],\"keywordConfigs\":[]}") { imported = true }
        assertTrue(imported); assertEquals("本机名称", DeviceNameSettings.read(context))
        ConfigManager.importConfigFromJson(context, "{\"deviceName\":\"导入名称\",\"channels\":[],\"keywordConfigs\":[]}") { }
        assertEquals("导入名称", DeviceNameSettings.read(context))
    }
    @Test fun oldBatteryDefaultTemplatesUpgradeToTheSharedDeviceVariableWithoutChangingCustomText() {
        val kind = PushTemplateKind.BATTERY_LOW
        val legacyDefault = kind.defaultTemplate.replace("{{Device}}", "{{PhoneInfo}}")
        PushTemplates.save(prefs, kind, legacyDefault)
        PushTemplates.save(prefs, PushTemplateKind.BATTERY_HIGH, "我的自定义模板 {{PhoneInfo}}")
        DeviceNameSettings.read(context)
        assertEquals(kind.defaultTemplate, PushTemplates.saved(prefs, kind))
        assertEquals("我的自定义模板 {{PhoneInfo}}", PushTemplates.saved(prefs, PushTemplateKind.BATTERY_HIGH))
    }
}
