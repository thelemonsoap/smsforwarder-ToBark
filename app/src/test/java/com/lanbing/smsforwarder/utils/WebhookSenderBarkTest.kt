package com.lanbing.smsforwarder.utils

import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.ForwardErrorType
import com.lanbing.smsforwarder.ForwardedMessageKind
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Exercise the public send paths and inspect the actual HTTP JSON payload. */
class WebhookSenderBarkTest {
    private lateinit var server: MockWebServer
    private lateinit var fixture: EncryptedBarkFixture
    private val key = EncryptedBarkFixture.key

    @Before
    fun setUp() {
        fixture = EncryptedBarkFixture()
        server = fixture.server
    }

    @After
    fun tearDown() {
        WebhookSender.onMessageSent = null
        fixture.close()
    }

    private fun reply(code: Int = 200) {
        server.enqueue(MockResponse().setResponseCode(code).setBody("{\"code\":$code}"))
    }

    private fun takeJson(): JSONObject {
        val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("POST", request.method)
        assertEquals("/example-device-key/", request.path)
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))
        val wire = JSONObject(request.body.readUtf8())
        return if (wire.has("ciphertext")) EncryptedBarkFixture.decrypt(wire) else wire
    }

    private fun url() = server.url("/example-device-key/").toString()

    @Test fun customTextCannotChangeTheActualMessageKind() {
        val delivered = mutableListOf<Pair<String, ForwardedMessageKind>>()
        WebhookSender.onMessageSent = { text, kind -> delivered += text to kind }
        reply()
        assertTrue(WebhookSender.sendSmsForward(url(), "10086", "电话通知文字", null,
            ChannelType.GENERIC_WEBHOOK, false, false, "{content}", encryptionKey = key).success)
        takeJson()
        assertEquals("电话通知文字" to ForwardedMessageKind.SMS, delivered.last())
        reply()
        assertTrue(WebhookSender.sendTextMessage(url(), "验证码 654321", ChannelType.GENERIC_WEBHOOK,
            key, messageKind = ForwardedMessageKind.PHONE).success)
        takeJson()
        assertEquals("验证码 654321" to ForwardedMessageKind.PHONE, delivered.last())
        reply()
        assertTrue(WebhookSender.sendTestMessage(url(), ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
        takeJson()
        assertEquals(ForwardedMessageKind.TEST, delivered.last().second)
    }

    @Test fun allNotificationTemplateKindsKeepTheirLocalCategory() {
        for (kind in PushTemplateKind.values()) {
            val expected = when (kind) {
                PushTemplateKind.SMS -> ForwardedMessageKind.SMS
                PushTemplateKind.CALL_INCOMING, PushTemplateKind.CALL_MISSED, PushTemplateKind.CALL_SUPPLEMENT -> ForwardedMessageKind.PHONE
                PushTemplateKind.APP_NOTIFICATION -> ForwardedMessageKind.APP_NOTIFICATION
                PushTemplateKind.CHARGING_START, PushTemplateKind.CHARGING_STOP -> ForwardedMessageKind.CHARGING
                PushTemplateKind.SIGNAL_LTE, PushTemplateKind.SIGNAL_5G -> ForwardedMessageKind.SIGNAL
                PushTemplateKind.HOTSPOT_ENABLED -> ForwardedMessageKind.HOTSPOT
                else -> ForwardedMessageKind.BATTERY
            }
            assertEquals(expected, kind.forwardedMessageKind)
        }
    }

    @Test fun successfulOutgoingMessageUpdatesObserverForEveryChannel() {
        val delivered = mutableListOf<String>()
        WebhookSender.onMessageSent = { text, _ -> delivered += text }
        for (type in ChannelType.values()) {
            reply()
            assertTrue(WebhookSender.sendTextMessage(url(), "【来电提醒】张三", type, encryptionKey = key).success)
            takeJson()
            assertEquals("【来电提醒】张三", delivered.last())
        }
        assertEquals(ChannelType.values().size, delivered.size)
    }

    @Test fun failuresDoNotReplaceLastSuccessfulMessageAndRetrySuccessDoes() {
        val delivered = mutableListOf<String>()
        WebhookSender.onMessageSent = { text, _ -> delivered += text }
        reply()
        assertTrue(WebhookSender.sendTextMessage(url(), "成功消息", ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
        takeJson()
        reply(500)
        assertFalse(WebhookSender.sendTextMessage(url(), "失败消息", ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
        takeJson()
        assertEquals(listOf("成功消息"), delivered)
        reply()
        assertTrue(WebhookSender.sendTextMessage(url(), "失败消息", ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
        takeJson()
        assertEquals(listOf("成功消息", "失败消息"), delivered)
    }

    @Test fun widgetFailureNeverTurnsSuccessfulDeliveryIntoRetry() {
        WebhookSender.onMessageSent = { _, _ -> throw IllegalStateException("launcher unavailable") }
        reply()
        assertTrue(WebhookSender.sendTextMessage(url(), "成功", ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
        takeJson()
    }

    @Test fun widgetGetsRenderedSmsBodyIncludingContactAndTemplate() {
        var visible = ""
        WebhookSender.onMessageSent = { text, _ -> visible = text }
        reply()
        assertTrue(WebhookSender.sendSmsForward(url(), "13800138000", "正文内容", null,
            ChannelType.GENERIC_WEBHOOK, true, false, "{sender}：{content}", senderContactName = "张三", encryptionKey = key).success)
        val payload = takeJson()
        assertEquals(payload.getString("body"), visible)
        assertTrue(visible.contains("张三"))
        assertFalse(visible.contains("13800138000"))
    }

    @Test
    fun continuousBatteryAlertsHaveVisibleBarkBodyBothDirections() {
        for (charging in listOf(true, false)) {
            reply()
            val text = formatBatteryStepReminder(50, BatteryStep(50, charging), charging, "SIM 1")
            assertTrue(WebhookSender.sendTextMessage(url(), text, ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
            val json = takeJson()
            assertEquals(text, json.getString("body"))
        }
    }

    @Test
    fun callNumberSupplementIsSentAsVisibleBarkBody() {
        reply()
        val text = formatCallNumberSupplement(CallAlert(CallAlertKind.INCOMING, "10086", 100L), "12:51", "SIM 1")
        assertTrue(WebhookSender.sendTextMessage(url(), text, ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
        val json = takeJson()
        assertEquals(text, json.getString("body"))
        assertTrue(json.getString("body").contains("来电号码补充"))
    }

    @Test
    fun signalAlertsHaveNonemptyBarkBody() {
        for (signal in MobileSignal.values()) {
            reply()
            val message = formatSignalAlert(signal, "SIM 1")
            assertTrue(WebhookSender.sendTextMessage(url(), message, ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
            val json = takeJson()
            assertEquals(message, json.getString("body"))
        }
    }

    @Test
    fun smsBodyPreservesUnicodeWithoutRedundantMetadata() {
        reply()
        val message = "【银行】验证码654321。\n引号：\"中文\"；路径：C:\\短信；emoji：🔑"
        val result = WebhookSender.sendSmsForward(
            url(), "10086", message, "13800000000", ChannelType.GENERIC_WEBHOOK,
            showSenderPhone = true, highlightVerificationCode = true,
            matchedKeyword = "银行", channelName = "Bark"
        , encryptionKey = key)
        assertTrue(result.success)
        val json = takeJson()
        assertTrue(json.getString("body").endsWith(message))
        assertTrue(json.getString("body").contains("来自: 10086"))
    }

    @Test
    fun customTemplateIsRenderedAsTextInBarkBody() {
        reply()
        val result = WebhookSender.sendSmsForward(
            url(), "10086", "短信正文", "13800000000", ChannelType.GENERIC_WEBHOOK,
            showSenderPhone = false, highlightVerificationCode = false,
            messageTemplate = "来自 {sender}\n本机 {sim}\n{content}", channelName = "Bark"
        , encryptionKey = key)
        assertTrue(result.success)
        val json = takeJson()
        assertEquals("来自 10086\n本机 13800000000\n短信正文", json.getString("body"))
        assertFalse(json.has("sender"))
        assertFalse(json.has("verificationCode"))
    }

    @Test
    fun whitespaceTemplateUsesOriginalSms() {
        reply()
        assertTrue(WebhookSender.sendSmsForward(
            url(), "10086", "原短信", null, ChannelType.GENERIC_WEBHOOK,
            false, false, messageTemplate = " \n\t"
        , encryptionKey = key).success)
        assertEquals("原短信", takeJson().getString("body"))
    }

    @Test fun missingCodeStopsInsteadOfDisclosingOriginalSms() {
        val result = WebhookSender.sendSmsForward(url(), "10086", "没有验证码的短信", null,
            ChannelType.GENERIC_WEBHOOK, false, true, messageTemplate = "{code}", encryptionKey = key)
        assertFalse(result.success)
        assertEquals(ForwardErrorType.NON_RETRYABLE, result.errorType)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun channelTestSendsAVisibleBarkBody() {
        reply()
        assertTrue(WebhookSender.sendTestMessage(url(), ChannelType.GENERIC_WEBHOOK, "Bark", encryptionKey = key).success)
        assertTrue(takeJson().getString("body").contains("这是一条测试消息"))
    }

    @Test
    fun batteryAndChargingMessagesKeepMessageAndAddBody() {
        for (message in listOf("电量低于20%", "设备开始充电", "设备结束充电")) {
            reply()
            assertTrue(WebhookSender.sendTextMessage(url(), message, ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
            val json = takeJson()
            assertEquals(message, json.getString("body"))
        }
    }

    @Test
    fun otherChannelProtocolsKeepTheirExistingJsonShape() {
        for (type in listOf(ChannelType.WECHAT, ChannelType.DINGTALK, ChannelType.FEISHU)) {
            reply()
            assertTrue(WebhookSender.sendTextMessage(url(), "通道正文", type, encryptionKey = key).success)
            val json = takeJson()
            assertFalse(json.has("body"))
            if (type == ChannelType.FEISHU) {
                assertEquals("text", json.getString("msg_type"))
                assertEquals("通道正文", json.getJSONObject("content").getString("text"))
            } else {
                assertEquals("text", json.getString("msgtype"))
                assertEquals("通道正文", json.getJSONObject("text").getString("content"))
            }
        }
    }

    @Test
    fun invalidDeviceKeyResponseRemainsNonRetryable() {
        server.enqueue(MockResponse().setResponseCode(400).setBody("{\"code\":400,\"message\":\"failed to get device token\"}"))
        val result = WebhookSender.sendTestMessage(url(), ChannelType.GENERIC_WEBHOOK, encryptionKey = key)
        assertFalse(result.success)
        assertEquals(ForwardErrorType.NON_RETRYABLE, result.errorType)
        assertTrue(result.errorMessage.contains("HTTP 400"))
        takeJson()
    }
    @Test
    fun incomingCallTextIsSentAsBarkBody() {
        reply()
        val message = formatCallAlert(CallAlert(CallAlertKind.INCOMING, "10086", 100L), "2026-10-03 12:00:00", "Phone", "SIM 1")
        assertTrue(WebhookSender.sendTextMessage(url(), message, ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
        val json = takeJson()
        assertEquals(message, json.getString("body"))
    }

    @Test
    fun unknownMissedCallTextIsSentAsNonemptyBarkBody() {
        reply()
        val message = formatCallAlert(CallAlert(CallAlertKind.MISSED, "", 100L), "12:00", "Phone", "")
        assertTrue(WebhookSender.sendTextMessage(url(), message, ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
        assertTrue(takeJson().getString("body").contains("未知号码"))
    }
    @Test
    fun applicationNotificationIsPostedWithVisibleBarkBody() {
        reply()
        val notification = AppNotification("chat-1", "com.tencent.mm", "微信", "张三", "新消息\n引号：\"中文\"", 100L)
        val message = formatAppNotification(notification, "2026-10-03 11:00", "Samsung")
        assertTrue(WebhookSender.sendTextMessage(url(), message, ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
        val json = takeJson()
        assertEquals(message, json.getString("body"))
        assertTrue(json.getString("body").contains("新消息"))
    }
    @Test fun matchedContactIsVisibleInBarkBodyWithoutRawSenderNumber() {
        reply()
        assertTrue(WebhookSender.sendSmsForward(url(), "13800138000", "你好", null,
            ChannelType.GENERIC_WEBHOOK, true, false, senderContactName = "张三", encryptionKey = key).success)
        val json = takeJson()
        assertEquals("来自: 张三\n你好", json.getString("body"))
        assertFalse(json.toString().contains("13800138000"))
    }

    @Test fun customSmsTemplateReceivesContactNameWithoutRawNumber() {
        reply()
        assertTrue(WebhookSender.sendSmsForward(url(), "13800138000", "你好", null,
            ChannelType.GENERIC_WEBHOOK, true, false, messageTemplate = "{sender}：{content}", senderContactName = "张三", encryptionKey = key).success)
        assertEquals("张三：你好", takeJson().getString("body"))
    }

    @Test fun hidingSenderPreventsBothNameAndNumberInDefaultBarkPayload() {
        reply()
        assertTrue(WebhookSender.sendSmsForward(url(), "13800138000", "你好", null,
            ChannelType.GENERIC_WEBHOOK, false, false, senderContactName = "张三", encryptionKey = key).success)
        val json = takeJson()
        assertEquals("你好", json.getString("body"))
        assertFalse(json.has("sender"))
        assertFalse(json.toString().contains("13800138000"))
        assertFalse(json.toString().contains("张三"))
    }

    @Test fun enterpriseWechatSmsAlsoDisplaysContactNameOnly() {
        reply()
        assertTrue(WebhookSender.sendSmsForward(url(), "13800138000", "你好", null,
            ChannelType.WECHAT, true, false, senderContactName = "张三", encryptionKey = key).success)
        val json = takeJson()
        assertEquals("来自: 张三\n你好", json.getJSONObject("text").getString("content"))
        assertFalse(json.toString().contains("13800138000"))
    }

}
