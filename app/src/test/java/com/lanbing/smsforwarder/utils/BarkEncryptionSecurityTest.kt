package com.lanbing.smsforwarder.utils

import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.ForwardErrorType
import okhttp3.mockwebserver.MockResponse
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.AEADBadTagException

class BarkEncryptionSecurityTest {
    private val key = EncryptedBarkFixture.key

    @Test fun freshIvAndCiphertextForIdenticalUnicodeMessages() {
        val content = JSONObject().put("body", "【银行】验证码 654321\n你好 🔑")
        val envelopes = (1..1000).map { BarkEncryption.encrypt(content, key) }
        assertEquals(1000, envelopes.map { it.getString("iv") }.toSet().size)
        assertEquals(1000, envelopes.map { it.getString("ciphertext") }.toSet().size)
        envelopes.forEach {
            assertFalse(it.has("body"))
            assertEquals(content.getString("body"), EncryptedBarkFixture.decrypt(it).getString("body"))
        }
    }

    @Test fun writeInteroperabilityVectorsForBarksSwiftDecryptor() {
        val vectors = org.json.JSONArray()
        listOf("", "hello", "【银行】验证码 654321\n你好 🔑", "x".repeat(1800)).forEach { text ->
            val json = JSONObject().put("body", text)
            val envelope = BarkEncryption.encrypt(json, key)
            vectors.put(envelope.put("key", key).put("plaintext", json.toString()))
        }
        val file = java.io.File("build/interop/bark-v3-vectors.json")
        file.parentFile!!.mkdirs()
        file.writeText(vectors.toString())
    }

    @Test fun tamperingAndWrongKeyFailAuthentication() {
        val envelope = BarkEncryption.encrypt(JSONObject().put("body", "secret"), key)
        try {
            EncryptedBarkFixture.decrypt(envelope, "abcdef0123456789abcdef0123456789")
            fail("Wrong key must not decrypt")
        } catch (_: AEADBadTagException) { }
        val bytes = envelope.getString("ciphertext").decodeBase64()!!.toByteArray()
        bytes[0] = (bytes[0].toInt() xor 1).toByte()
        envelope.put("ciphertext", bytes.toByteString().base64())
        try {
            EncryptedBarkFixture.decrypt(envelope)
            fail("Tampering must not decrypt")
        } catch (_: AEADBadTagException) { }
    }

    @Test fun invalidKeysAreRejected() {
        listOf(null, "", "short", "中".repeat(32), " ".repeat(32), "x".repeat(31), "x".repeat(33)).forEach {
            assertFalse(BarkEncryption.isValidKey(it))
        }
        repeat(100) { assertTrue(BarkEncryption.isValidKey(BarkEncryption.generateKey())) }
    }

    @Test fun missingKeyOrUnsafeUrlMakesNoNetworkRequest() {
        EncryptedBarkFixture().use { fixture ->
            val base = fixture.server.url("/device/").toString()
            val missing = WebhookSender.sendTextMessage(base, "secret", ChannelType.GENERIC_WEBHOOK)
            assertFalse(missing.success)
            assertEquals(ForwardErrorType.NON_RETRYABLE, missing.errorType)
            listOf(base.replace("https://", "http://"), "$base?body=secret", "$base#secret", "${base}secret/",
                base.replace("https://", "https://user:pass@")).forEach {
                assertFalse(WebhookSender.sendTextMessage(it, "secret", ChannelType.GENERIC_WEBHOOK, key).success)
            }
            assertEquals(0, fixture.server.requestCount)
        }
    }

    @Test fun redirectIsNotFollowedAndResponseEchoIsNotLogged() {
        EncryptedBarkFixture().use { fixture ->
            val url = fixture.server.url("/device/").toString()
            fixture.server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", fixture.server.url("/leak/"))
                .setBody("secret-key and original-sms"))
            val result = WebhookSender.sendTextMessage(url, "original-sms", ChannelType.GENERIC_WEBHOOK, key)
            assertFalse(result.success)
            assertEquals(1, fixture.server.requestCount)
            assertFalse(result.errorMessage.contains("original-sms"))
            assertFalse(result.errorMessage.contains("secret-key"))
        }
    }

    @Test fun http200WithoutBarkAcknowledgementIsNotSuccess() {
        EncryptedBarkFixture().use { fixture ->
            fixture.server.enqueue(MockResponse().setResponseCode(200).setBody("{\"code\":400}"))
            assertFalse(WebhookSender.sendTestMessage(fixture.server.url("/device/").toString(),
                ChannelType.GENERIC_WEBHOOK, encryptionKey = key).success)
        }
    }

    @Test fun oversizedEncryptedPayloadIsNotSent() {
        EncryptedBarkFixture().use { fixture ->
            assertFalse(WebhookSender.sendTextMessage(fixture.server.url("/device/").toString(),
                "短信".repeat(2000), ChannelType.GENERIC_WEBHOOK, key).success)
            assertEquals(0, fixture.server.requestCount)
        }
    }
    @Test fun barkAddressCannotBeUsedByAnUnencryptedChannel() {
        val previous = HttpClient.instance
        try {
            HttpClient.instance = previous.newBuilder().connectionPool(okhttp3.ConnectionPool())
                .dns(object : okhttp3.Dns {
                    override fun lookup(hostname: String): List<java.net.InetAddress> {
                        throw AssertionError("A rejected plaintext Bark request must never reach DNS")
                    }
                }).build()
            for (type in listOf(ChannelType.WECHAT, ChannelType.DINGTALK, ChannelType.FEISHU)) {
                val result = WebhookSender.sendTextMessage("https://api.day.app/device/", "test data", type)
                assertFalse(result.success)
                assertEquals(ForwardErrorType.NON_RETRYABLE, result.errorType)
            }
        } finally { HttpClient.instance = previous }
    }
}
