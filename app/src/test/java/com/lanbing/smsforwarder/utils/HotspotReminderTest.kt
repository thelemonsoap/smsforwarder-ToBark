package com.lanbing.smsforwarder.utils

import android.content.Context
import android.content.Intent
import android.os.Looper
import com.lanbing.smsforwarder.Channel
import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.ForwardResult
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class HotspotReminderTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = HotspotSettings.prefs(context)
    private val queued = mutableListOf<Runnable>()
    private val delivered = mutableListOf<String>()
    private lateinit var monitor: HotspotMonitor
    @Before fun setup() {
        TestAndroidKeyStore.install()
        prefs.edit().clear().putBoolean(Constants.PREF_ENABLED, true).putBoolean(Constants.PREF_PRIVACY_AGREED, true)
            .putBoolean(Constants.PREF_HOTSPOT_ENABLED, true).commit()
        ChannelLoader.saveChannels(prefs, listOf(Channel("bark", "测试通道", ChannelType.GENERIC_WEBHOOK, "https://example.test/device/")))
        monitor = HotspotMonitor(context, Executor { queued.add(it) }) { channel, message, prefs ->
            delivered.add(message.render(prefs, channel.name)); ForwardResult.success()
        }
        monitor.updateRegistration()
    }
    @After fun cleanup() { monitor.close(); TestAndroidKeyStore.uninstall() }
    private fun state(value: Int, mode: Int = 1) {
        context.sendBroadcast(Intent(HotspotMonitor.ACTION).putExtra(HotspotMonitor.EXTRA_STATE, value).putExtra(HotspotMonitor.EXTRA_MODE, mode))
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun drain() { while (queued.isNotEmpty()) queued.removeAt(0).run() }

    @Test fun skippingAllDetailsStillSendsOneReminderPerHotspotEnable() {
        state(12); state(13); state(13); drain()
        assertEquals(1, delivered.size)
        assertTrue(delivered.single().contains("Wi-Fi 热点已开启"))
        assertFalse(delivered.single().contains("热点：")); assertFalse(delivered.single().contains("密码："))
        state(11); state(13); drain(); assertEquals(2, delivered.size)
    }
    @Test fun localOnlyHotspotsAndFailedStartsDoNotTriggerAHotspotReminder() {
        state(13, 2); state(14); state(12); drain(); assertTrue(delivered.isEmpty())
        state(13); drain(); assertEquals(1, delivered.size)
    }
    @Test fun closingTheHotspotOrDisablingRemindersCancelsQueuedSends() {
        state(13); state(10); drain(); assertTrue(delivered.isEmpty())
        state(13); prefs.edit().putBoolean(Constants.PREF_HOTSPOT_ENABLED, false).commit()
        shadowOf(Looper.getMainLooper()).idle(); drain(); assertTrue(delivered.isEmpty())
    }
    @Test fun turningPasswordOffBeforeDeliveryAlsoRemovesItFromCustomTemplateVariables() {
        HotspotSettings.save(context, "我的热点", "SecretForHotspot47", true)
        PushTemplates.save(prefs, PushTemplateKind.HOTSPOT_ENABLED, "{{HotspotName}}|{{HotspotPassword}}|{{PasswordLine}}|{{Content}}|{{DefaultMessage}}")
        state(13)
        prefs.edit().putBoolean(Constants.PREF_HOTSPOT_INCLUDE_PASSWORD, false).commit()
        drain()
        assertTrue(delivered.single().contains("我的热点")); assertFalse(delivered.single().contains("SecretForHotspot47"))
        assertFalse(delivered.single().contains("密码："))
    }
    @Test fun passwordIsStoredEncryptedAndInvalidStoredSecretsDoNotBlockGenericReminders() {
        HotspotSettings.save(context, "我的热点", "SecretForHotspot47", true)
        assertEquals("SecretForHotspot47", HotspotSettings.password(prefs))
        assertFalse(prefs.all.toString().contains("SecretForHotspot47"))
        state(13); drain(); assertTrue(delivered.single().contains("密码：SecretForHotspot47"))
        prefs.edit().putString(Constants.PREF_HOTSPOT_PASSWORD, "broken-secret").commit()
        state(11); state(13); drain()
        assertEquals(2, delivered.size); assertFalse(delivered.last().contains("密码："))
    }
    @Test fun onlySelectedChannelIsUsedAndPrivacyRevocationCancelsQueuedDelivery() {
        ChannelLoader.saveChannels(prefs, ChannelLoader.loadChannels(prefs) + Channel("other", "其他通道", ChannelType.WECHAT, "https://example.test/"))
        prefs.edit().putString(Constants.PREF_HOTSPOT_CHANNEL_ID, "bark").commit()
        state(13); assertEquals(1, queued.size)
        prefs.edit().putBoolean(Constants.PREF_PRIVACY_AGREED, false).commit()
        drain(); assertTrue(delivered.isEmpty())
    }
}
