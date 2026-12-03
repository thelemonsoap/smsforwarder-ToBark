package com.lanbing.smsforwarder

import android.Manifest
import android.content.Context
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Synthetic call states, real Android timer, TLS, AndroidKeyStore and encrypted Bark request. */
@RunWith(AndroidJUnit4::class)
class CallSpeedNativeTest {
    @Test fun fastModeRemovesTheThreeSecondAppWaitWithoutRestartOrDuplicateCalls() {
        assumeTrue(Build.MODEL.contains("SDK", true) || Build.FINGERPRINT.startsWith("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_PHONE_STATE)
        prefs.edit().clear().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        instrumentation.runOnMainSync { CallDispatcher.resetIfDisabled(context) }
        val originalClient = HttpClient.instance
        val identity = LocalSendTls.identity()
        val requests = ArrayBlockingQueue<Pair<Long, JSONObject>>(10)
        val server = LocalSendHttpServer(LocalSendTls.serverContext(identity), requestedPort = 0, onRequest = { request ->
            if (request.path == "/device/") requests.offer(SystemClock.elapsedRealtime() to request.json())
            LocalHttpResponse(200, "{\"code\":200}")
        }, allowedProtocols = identity.protocols)
        val key = "0123456789abcdef0123456789abcdef"
        fun body(wire: JSONObject): String {
            assertEquals(setOf("ciphertext", "iv"), wire.keys().asSequence().toSet())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"), GCMParameterSpec(128, wire.getString("iv").toByteArray()))
            return JSONObject(String(cipher.doFinal(Base64.decode(wire.getString("ciphertext"), Base64.DEFAULT)))).getString("body")
        }
        fun ring(number: String?, fast: Boolean, reset: Boolean = true): Pair<Long, String> {
            if (reset) instrumentation.runOnMainSync {
                prefs.edit().putBoolean(Constants.PREF_CALL_REMINDER_ENABLED, false).commit(); CallDispatcher.resetIfDisabled(context)
                prefs.edit().putBoolean(Constants.PREF_CALL_REMINDER_ENABLED, true).putBoolean(Constants.PREF_CALL_FAST_REMINDER_ENABLED, fast).commit()
            }
            val done = CountDownLatch(1)
            val start = SystemClock.elapsedRealtime()
            instrumentation.runOnMainSync { CallDispatcher.onEvent(context, 1, "SIM 1", CallState.RINGING, number, "系统广播") { done.countDown() } }
            val request = requests.poll(8, TimeUnit.SECONDS)
            assertNotNull("No encrypted Bark request", request); assertTrue(done.await(5, TimeUnit.SECONDS))
            return request!!.first - start to body(request.second)
        }
        try {
            server.start()
            HttpClient.instance = LocalSendTls.client(identity, identity.fingerprint)
            HttpClient.instance.newCall(Request.Builder().url("https://127.0.0.1:${server.port}/warmup").build()).execute().close()
            ChannelLoader.saveChannels(prefs, listOf(Channel("native-call", "隔离电话测试", ChannelType.GENERIC_WEBHOOK, "https://127.0.0.1:${server.port}/device/")))
            BarkKeyStore.save(context, "native-call", key)
            prefs.edit().putBoolean(Constants.PREF_ENABLED, true).commit()
            val pid = android.os.Process.myPid()
            val fast = ring(null, true); assertTrue(fast.second.contains("未知号码")); assertTrue(fast.first >= 250)
            val supplement = ring("10086", true, reset = false)
            assertTrue(supplement.second.contains("并非新来电")); assertTrue(supplement.second.contains("10086"))
            instrumentation.runOnMainSync { CallDispatcher.onEvent(context, 1, "SIM 1", CallState.RINGING, "10086", "系统广播") }
            assertNull(requests.poll(400, TimeUnit.MILLISECONDS))
            val full = ring(null, false); assertTrue(full.first >= 2_950); assertTrue(fast.first + 1_800 < full.first)
            val known = ring("10086", true); assertTrue(known.first < 1_500); assertTrue(known.second.contains("10086"))
            assertEquals(pid, android.os.Process.myPid())
            instrumentation.sendStatus(2, Bundle().apply { putLong("fastCallMs", fast.first); putLong("fullNumberCallMs", full.first); putLong("knownCallMs", known.first) })
        } finally {
            prefs.edit().putBoolean(Constants.PREF_ENABLED, false).commit()
            instrumentation.runOnMainSync { CallDispatcher.resetIfDisabled(context) }
            HttpClient.instance = originalClient; server.close()
        }
    }
}
