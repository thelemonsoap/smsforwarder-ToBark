package com.lanbing.smsforwarder

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lanbing.smsforwarder.localsend.*
import com.lanbing.smsforwarder.utils.*
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Host edits the real shared settings page; verify live TLS identity and encrypted output. */
@RunWith(AndroidJUnit4::class)
class DeviceNameNativeTest {
    @Test fun sharedNameChangesLiveWithoutRestartAndMatchesEveryReminder() {
        assumeTrue(Build.MODEL.contains("SDK", true) || Build.FINGERPRINT.startsWith("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE).edit().putString("alias", "legacy-device-fixture").commit()
        instrumentation.runOnMainSync { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
        val manager = LocalSendManager.get(context)
        assertEquals("legacy-device-fixture", DeviceNameSettings.read(context))
        val staged = PushTemplateKind.values().filter { it != PushTemplateKind.SMS }.map { PushMessageFactory.example(it, device = "legacy-device-fixture") }
        val pid = android.os.Process.myPid()
        val clientBefore = HttpClient.instance
        var server: LocalSendHttpServer? = null
        fun waitFor(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 75_000
            while (!condition()) { assertTrue(message, SystemClock.elapsedRealtime() < deadline); Thread.sleep(60) }
        }
        try {
            manager.setReceiving(true)
            waitFor("LocalSend TLS did not start") { manager.state.value.running && manager.state.value.receiving }
            val fingerprint = manager.state.value.fingerprint
            val identity = LocalSendTls.identity()
            val peer = LocalSendTls.client(identity, fingerprint)
            fun alias() = peer.newCall(Request.Builder().url("https://127.0.0.1:${manager.state.value.port}/api/localsend/v2/info").build()).execute().use {
                assertEquals(200, it.code); JSONObject(it.body!!.string()).getString("alias")
            }
            assertEquals("legacy-device-fixture", alias())
            instrumentation.sendStatus(2, Bundle().apply { putBoolean("deviceNameUiReady", true) })
            val expected = "iForwarder-native-unified"
            waitFor("Shared settings UI was not saved") { DeviceNameSettings.read(context) == expected }
            waitFor("Live transfer alias was not updated") { manager.state.value.alias == expected }
            assertEquals(expected, alias())
            assertEquals(fingerprint, manager.state.value.fingerprint)
            assertTrue(manager.state.value.receiving)
            assertEquals(pid, android.os.Process.myPid())
            val requests = ArrayBlockingQueue<JSONObject>(20)
            val endpoint = LocalSendHttpServer(LocalSendTls.serverContext(identity), requestedPort = 0, onRequest = { request ->
                requests.offer(request.json()); LocalHttpResponse(200, "{\"code\":200}")
            }, allowedProtocols = identity.protocols).also { server = it; it.start() }
            HttpClient.instance = LocalSendTls.client(identity, identity.fingerprint)
            val key = "0123456789abcdef0123456789abcdef"
            fun decoded(): String {
                val wire = checkNotNull(requests.poll(4, TimeUnit.SECONDS))
                assertEquals(setOf("ciphertext", "iv"), wire.keys().asSequence().toSet())
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"), GCMParameterSpec(128, wire.getString("iv").toByteArray()))
                return JSONObject(String(cipher.doFinal(Base64.decode(wire.getString("ciphertext"), Base64.DEFAULT)))).getString("body")
            }
            val url = "https://127.0.0.1:${endpoint.port}/device/"
            for (message in staged) {
                val body = message.render(prefs, "隔离测试")
                assertTrue(message.kind.id, body.contains("设备：$expected"))
                assertFalse(body.contains("设备：legacy-device-fixture"))
                assertTrue(WebhookSender.sendTextMessage(url, body, ChannelType.GENERIC_WEBHOOK, key).success)
                assertTrue(decoded().contains("设备：$expected"))
            }
            assertTrue(WebhookSender.sendSmsForward(url, "10086", "原始短信", null, ChannelType.GENERIC_WEBHOOK, false, false,
                encryptionKey = key, deviceName = DeviceNameSettings.read(context)).success)
            assertTrue(decoded().contains("设备：$expected"))
            assertEquals(pid, android.os.Process.myPid())
            instrumentation.sendStatus(2, Bundle().apply { putBoolean("unifiedDeviceNameVerified", true); putInt("encryptedMessageKinds", staged.size + 1) })
        } finally { HttpClient.instance = clientBefore; server?.close(); manager.stop() }
    }
}
