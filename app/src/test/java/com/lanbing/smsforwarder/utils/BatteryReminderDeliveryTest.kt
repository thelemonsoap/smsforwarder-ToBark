package com.lanbing.smsforwarder.utils

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import com.lanbing.smsforwarder.Channel
import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.Constants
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
import org.robolectric.annotation.LooperMode
import java.time.Duration
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
@LooperMode(LooperMode.Mode.PAUSED)
class BatteryReminderDeliveryTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    private lateinit var fixture: EncryptedBarkFixture
    private lateinit var monitor: BatteryMonitor
    private val queued = mutableListOf<Runnable>()
    @Before fun setup() {
        TestAndroidKeyStore.install(); prefs.edit().clear().putBoolean(Constants.PREF_ENABLED, true)
            .putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        DeviceNameSettings.save(context, "充电测试设备")
        fixture = EncryptedBarkFixture()
        ChannelLoader.saveChannels(prefs, listOf(Channel("battery", "Bark", ChannelType.GENERIC_WEBHOOK, fixture.server.url("/device/").toString())))
        BarkKeyStore.save(context, "battery", EncryptedBarkFixture.key)
        monitor = BatteryMonitor(context, Executor { queued += it })
    }
    @After fun close() { monitor.unregister(); fixture.close(); TestAndroidKeyStore.uninstall() }
    @Suppress("DEPRECATION") private fun state(charging: Boolean, percent: Int = 60) {
        context.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, percent)
            .putExtra(BatteryManager.EXTRA_SCALE, 100).putExtra(BatteryManager.EXTRA_PLUGGED, if (charging) BatteryManager.BATTERY_PLUGGED_USB else 0)
            .putExtra(BatteryManager.EXTRA_STATUS, if (charging) BatteryManager.BATTERY_STATUS_CHARGING else BatteryManager.BATTERY_STATUS_DISCHARGING))
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun advance(ms: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }
    private fun sendOne(): String {
        assertEquals(1, queued.size)
        fixture.server.enqueue(MockResponse().setBody("{\"code\":200}"))
        queued.removeAt(0).run()
        return EncryptedBarkFixture.decrypt(JSONObject(fixture.server.takeRequest().body.readUtf8())).getString("body")
    }
    @Test fun highBatteryStartsAt95AndDoesNotDuplicateAtTheSameReading() {
        prefs.edit().putBoolean(Constants.PREF_BATTERY_REMINDER_ENABLED, true).putInt(Constants.PREF_HIGH_BATTERY_THRESHOLD, 94).commit()
        BatteryReminderSettings.migrate(prefs)
        state(true, 94); monitor.register(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(queued.isEmpty()); assertEquals(0, fixture.server.requestCount)
        state(true, 95)
        val body = sendOne(); assertTrue(body.contains("95%")); assertTrue(body.contains("电量充足")); assertTrue(body.contains("充电测试设备"))
        state(true, 95); state(true, 96); assertTrue(queued.isEmpty()); assertEquals(1, fixture.server.requestCount)
    }
    @Test fun realBatteryReceiverOnlyQueuesTheFinalChargingChangeAndEncryptsIt() {
        prefs.edit().putBoolean(Constants.PREF_CHARGING_REMINDER_ENABLED, true).commit()
        state(false); monitor.register(); shadowOf(Looper.getMainLooper()).idle()
        state(true); advance(100_000); state(false); advance(100_000); state(true, 64)
        advance(99_999); assertTrue(queued.isEmpty()); advance(1)
        val start = sendOne(); assertTrue(start.contains("已开始USB充电")); assertTrue(start.contains("64%")); assertTrue(start.contains("充电测试设备"))
        state(false); advance(20_000); state(true); advance(280_000); assertTrue(queued.isEmpty())
        state(false, 63); advance(300_000)
        assertTrue(sendOne().contains("已结束充电")); assertEquals(2, fixture.server.requestCount)
    }
    @Test fun queuedChargingWorkCannotSendAfterTheSettingIsDisabled() {
        prefs.edit().putBoolean(Constants.PREF_CHARGING_REMINDER_ENABLED, true).commit()
        state(false); monitor.register(); shadowOf(Looper.getMainLooper()).idle()
        state(true); advance(300_000); assertEquals(1, queued.size)
        prefs.edit().putBoolean(Constants.PREF_CHARGING_REMINDER_ENABLED, false).commit()
        queued.removeAt(0).run(); assertEquals(0, fixture.server.requestCount)
    }
}
