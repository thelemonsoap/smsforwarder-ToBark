package com.lanbing.smsforwarder.utils

import android.content.Context
import com.lanbing.smsforwarder.Channel
import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.ForwardedMessageKind
import com.lanbing.smsforwarder.widget.SentMessageStore
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BarkOptionalEncryptionTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    @Before fun setup() { TestAndroidKeyStore.install(); prefs.edit().clear().commit() }
    @After fun cleanup() { TestAndroidKeyStore.uninstall() }
    @Test fun plaintextRequiresAnExplicitOptionAndOnlySendsTheVisibleBodyOverHttps() {
        EncryptedBarkFixture().use { fixture ->
            val url = fixture.server.url("/device/").toString()
            assertFalse(WebhookSender.sendTextMessage(url, "正文", ChannelType.GENERIC_WEBHOOK).success)
            assertEquals(0, fixture.server.requestCount)
            fixture.server.enqueue(MockResponse().setBody("{\"code\":200}"))
            assertTrue(WebhookSender.sendTextMessage(url, "正文", ChannelType.GENERIC_WEBHOOK, encryptBark = false).success)
            val body = JSONObject(fixture.server.takeRequest().body.readUtf8())
            assertEquals(setOf("body"), body.keys().asSequence().toSet()); assertEquals("正文", body.getString("body"))
        }
    }
    @Test fun enablingEncryptionNeverFallsBackToPlaintextAndPlaintextStillRequiresHttps() {
        EncryptedBarkFixture().use { fixture ->
            assertFalse(WebhookSender.sendTextMessage(fixture.server.url("/device/").toString(), "正文", ChannelType.GENERIC_WEBHOOK, "invalid", encryptBark = true).success)
            assertFalse(WebhookSender.sendTextMessage("http://127.0.0.1/device/", "正文", ChannelType.GENERIC_WEBHOOK, encryptBark = false).success)
            assertEquals(0, fixture.server.requestCount)
            fixture.server.enqueue(MockResponse().setBody("{\"code\":200}"))
            assertTrue(WebhookSender.sendTextMessage(fixture.server.url("/device/").toString(), "正文", ChannelType.GENERIC_WEBHOOK, EncryptedBarkFixture.key).success)
            val json = JSONObject(fixture.server.takeRequest().body.readUtf8())
            assertFalse(json.has("body")); assertEquals("正文", EncryptedBarkFixture.decrypt(json).getString("body"))
        }
    }
    @Test fun smsAndChannelTestsAlsoRespectTheChosenPlaintextMode() {
        EncryptedBarkFixture().use { fixture ->
            val url = fixture.server.url("/device/").toString()
            repeat(2) { fixture.server.enqueue(MockResponse().setBody("{\"code\":200}")) }
            assertTrue(WebhookSender.sendSmsForward(url, "10086", "短信", null, ChannelType.GENERIC_WEBHOOK, false, false,
                messageTemplate = "{{Content}}", encryptBark = false).success)
            assertEquals("短信", JSONObject(fixture.server.takeRequest().body.readUtf8()).getString("body"))
            assertTrue(WebhookSender.sendTestMessage(url, ChannelType.GENERIC_WEBHOOK, encryptBark = false).success)
            assertTrue(JSONObject(fixture.server.takeRequest().body.readUtf8()).getString("body").contains("测试消息"))
        }
    }
    @Test fun savedChannelsRetainTheModeAndLegacyOrPendingChannelsKeepEncryption() {
        val channel = Channel("plain", "不加密通道", ChannelType.GENERIC_WEBHOOK, "https://example.test/device/", barkEncryptionEnabled = false)
        ChannelLoader.saveChannels(prefs, listOf(channel)); ChannelLoader.clearCache()
        assertFalse(ChannelLoader.loadChannels(prefs).single().barkEncryptionEnabled)
        assertFalse(BarkKeyStore.shouldEncrypt(context, channel))
        BarkKeyStore.markPending(context, channel.id)
        assertTrue(BarkKeyStore.shouldEncrypt(context, channel)); BarkKeyStore.activate(context, channel.id)
        assertFalse(BarkKeyStore.shouldEncrypt(context, channel))
        ChannelLoader.saveChannels(prefs, listOf(channel.copy(barkEncryptionEnabled = true)))
        assertTrue("Queued jobs must respect a newer encryption choice", BarkKeyStore.shouldEncrypt(context, channel))
        ChannelLoader.saveChannels(prefs, listOf(channel))
        val legacy = JSONObject().put("id", "legacy").put("name", "旧通道").put("type", "GENERIC_WEBHOOK").put("target", channel.target)
        prefs.edit().putString(Constants.PREF_CHANNELS, org.json.JSONArray().put(legacy).toString()).commit(); ChannelLoader.clearCache()
        assertTrue(ChannelLoader.loadChannels(prefs).single().barkEncryptionEnabled)
    }
    @Test fun aSentHotspotPasswordNeverEntersTheWidgetSnapshot() {
        EncryptedBarkFixture().use { fixture ->
            fixture.server.enqueue(MockResponse().setBody("{\"code\":200}"))
            assertTrue(WebhookSender.sendTextMessage(fixture.server.url("/device/").toString(), "密码：SecretForHotspot47", ChannelType.GENERIC_WEBHOOK,
                EncryptedBarkFixture.key, ForwardedMessageKind.HOTSPOT, localDisplayMessage = "Wi-Fi 热点已开启").success)
            assertTrue(EncryptedBarkFixture.decrypt(JSONObject(fixture.server.takeRequest().body.readUtf8())).getString("body").contains("SecretForHotspot47"))
            assertEquals("Wi-Fi 热点已开启", SentMessageStore.read(context).text)
            assertEquals(ForwardedMessageKind.HOTSPOT, SentMessageStore.read(context).kind)
        }
    }
}
