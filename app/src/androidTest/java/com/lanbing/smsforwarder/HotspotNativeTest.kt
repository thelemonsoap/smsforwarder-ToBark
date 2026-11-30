package com.lanbing.smsforwarder

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lanbing.smsforwarder.utils.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

/** Host driver toggles only an isolated emulator's AP, using real protected system broadcasts. */
@RunWith(AndroidJUnit4::class)
class HotspotNativeTest {
    @Test fun realSystemHotspotEventsUseOptionalDetailsWithoutRestartingTheProcess() {
        assumeTrue("Requires the isolated SDK emulator", Build.MODEL.contains("SDK", true) || Build.FINGERPRINT.startsWith("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = HotspotSettings.prefs(context)
        prefs.edit().clear().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        instrumentation.runOnMainSync {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        instrumentation.sendStatus(2, Bundle().apply { putBoolean("hotspotUiReady", true) })
        val uiDeadline = android.os.SystemClock.elapsedRealtime() + 45_000
        while (!prefs.getBoolean(Constants.PREF_HOTSPOT_ENABLED, false)) {
            assertTrue("Optional settings UI was not completed", android.os.SystemClock.elapsedRealtime() < uiDeadline)
            Thread.sleep(50)
        }
        assertTrue(prefs.getBoolean(Constants.PREF_HOTSPOT_SETUP_OFFERED, false))
        assertEquals("", HotspotSettings.name(prefs))
        assertFalse(prefs.getBoolean(Constants.PREF_HOTSPOT_INCLUDE_PASSWORD, false))
        prefs.edit().putBoolean(Constants.PREF_ENABLED, true).commit()
        ChannelLoader.saveChannels(prefs, listOf(Channel("native-hotspot", "隔离测试通道", ChannelType.GENERIC_WEBHOOK, "https://example.test/device/")))
        val originalForwarding = prefs.all.filterKeys { !it.startsWith("hotspot_") }
        val pid = android.os.Process.myPid()
        val messages = CopyOnWriteArrayList<String>()
        val monitor = HotspotMonitor(context, Executor { it.run() }) { channel, message, prefs ->
            messages.add(message.render(prefs, channel.name)); ForwardResult.success()
        }
        fun ready(phase: String) { instrumentation.sendStatus(2, Bundle().apply { putString("hotspotReady", phase) }) }
        fun waitFor(count: Int) {
            val deadline = android.os.SystemClock.elapsedRealtime() + 45_000
            while (messages.size < count) {
                assertTrue("Real AP-state event did not arrive", android.os.SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(50)
            }
        }
        try {
            instrumentation.runOnMainSync { monitor.updateRegistration() }
            ready("first"); waitFor(1)
            assertTrue(messages.single().contains("Wi-Fi 热点已开启"))
            assertFalse(messages.single().contains("热点：")); assertFalse(messages.single().contains("密码："))
            HotspotSettings.save(context, "iForwarderNativeFixture", "NativeFixture472", true)
            assertFalse(prefs.all.toString().contains("NativeFixture472"))
            ready("second"); waitFor(2)
            assertTrue(messages.last().contains("热点：iForwarderNativeFixture"))
            assertTrue(messages.last().contains("密码：NativeFixture472"))
            assertEquals(2, messages.size)
            assertEquals(pid, android.os.Process.myPid())
            assertEquals(originalForwarding, prefs.all.filterKeys { !it.startsWith("hotspot_") })
        } finally {
            instrumentation.runOnMainSync { monitor.close() }
            ChannelLoader.saveChannels(prefs, emptyList())
            prefs.edit().putBoolean(Constants.PREF_ENABLED, false).putBoolean(Constants.PREF_HOTSPOT_ENABLED, false).commit()
        }
    }
}
