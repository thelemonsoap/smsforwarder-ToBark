package com.lanbing.smsforwarder.widget

import android.content.Context
import android.util.Base64
import android.widget.FrameLayout
import android.widget.TextView
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.ForwardedMessageKind
import com.lanbing.smsforwarder.R
import com.lanbing.smsforwarder.utils.BarkKeyStore
import com.lanbing.smsforwarder.utils.TestAndroidKeyStore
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
class SentMessagePrivacyTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val store get() = context.getSharedPreferences("widget_last_sent", Context.MODE_PRIVATE)
    @Before fun setUp() {
        TestAndroidKeyStore.install()
        store.edit().clear().commit()
        context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).edit().clear()
            .putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
    }
    @After fun tearDown() { TestAndroidKeyStore.uninstall() }

    @Test fun contentIsEncryptedOnDiskAndSurvivesStartupMigration() {
        val text = "【银行】验证码 654321\n你好 🔑"
        SentMessageStore.record(context, text, 1234L, ForwardedMessageKind.SMS)
        assertFalse(store.contains("text"))
        assertFalse(store.all.toString().contains("654321"))
        assertTrue(store.getString("encrypted_text", "")!!.startsWith("widget-v1:"))
        assertEquals(text, SentMessageStore.read(context).text)
        assertFalse(SentMessageStore.migrateLegacySnapshot(context))
        assertEquals(text, SentMessageStore.read(context).text)
    }

    @Test fun hidingClearsBodyAndReenablingWaitsForNextSuccess() {
        SentMessageStore.record(context, "private old SMS", 10L, ForwardedMessageKind.SMS)
        SentMessageStore.setContentVisible(context, false)
        assertFalse(store.contains("encrypted_text"))
        assertFalse(store.all.toString().contains("private old SMS"))
        assertEquals("短信消息已发送", SentMessageStore.read(context).text)
        SentMessageStore.setContentVisible(context, true)
        assertEquals("短信消息已发送", SentMessageStore.read(context).text)
        SentMessageStore.record(context, "private new call", 20L, ForwardedMessageKind.PHONE)
        assertEquals("private new call", SentMessageStore.read(context).text)
        assertFalse(store.all.toString().contains("private new call"))
    }

    @Test fun everyHiddenKindUsesTheRequestedSummaryWithoutBrackets() {
        SentMessageStore.setContentVisible(context, false)
        val summaries = mapOf(ForwardedMessageKind.SMS to "短信消息已发送", ForwardedMessageKind.PHONE to "电话通知已发送",
            ForwardedMessageKind.APP_NOTIFICATION to "应用通知已发送", ForwardedMessageKind.BATTERY to "电量提醒已发送",
            ForwardedMessageKind.CHARGING to "充电提醒已发送", ForwardedMessageKind.SIGNAL to "信号提醒已发送",
            ForwardedMessageKind.TEST to "测试消息已发送", ForwardedMessageKind.OTHER to "消息已发送")
        for ((kind, summary) in summaries) {
            // Deliberately unrelated words: classification must come from metadata, not the template.
            SentMessageStore.record(context, "SMS phone battery private 654321", 30L, kind)
            val snapshot = SentMessageStore.read(context)
            assertEquals(summary, snapshot.text)
            assertEquals(kind, snapshot.kind)
            assertEquals(30L, snapshot.sentAt)
            assertFalse(store.contains("encrypted_text"))
            assertFalse(snapshot.text.any { it in "()（）[]【】" })
        }
    }

    @Test fun unavailableEncryptionDoesNotKeepThePreviousBody() {
        SentMessageStore.record(context, "old private SMS", 1L, ForwardedMessageKind.SMS)
        TestAndroidKeyStore.uninstall()
        SentMessageStore.record(context, "new private call", 2L, ForwardedMessageKind.PHONE)
        assertEquals(SentMessageStore.Snapshot("电话通知已发送", 2L, ForwardedMessageKind.PHONE), SentMessageStore.read(context))
        assertFalse(store.contains("encrypted_text"))
        assertFalse(store.contains("text"))
    }

    @Test fun tamperedCiphertextIsNeverDisplayed() {
        SentMessageStore.record(context, "private 654321", 1L, ForwardedMessageKind.SMS)
        val bytes = Base64.decode(store.getString("encrypted_text", "")!!.removePrefix("widget-v1:"), Base64.NO_WRAP)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        store.edit().putString("encrypted_text", "widget-v1:" + Base64.encodeToString(bytes, Base64.NO_WRAP)).commit()
        assertEquals("短信消息已发送", SentMessageStore.read(context).text)
    }

    @Test fun ciphertextCannotBeSwappedBetweenTheRetryQueueAndWidget() {
        val wrongPurpose = BarkKeyStore.protectRetryQueue("private 654321").removePrefix("bark-v3:")
        store.edit().putString("encrypted_text", "widget-v1:$wrongPurpose").putLong("sent_at", 1L)
            .putString("kind", "PHONE").commit()
        assertEquals("电话通知已发送", SentMessageStore.read(context).text)
    }

    @Test fun legacyRealBodyIsMigratedToEncryptedStorage() {
        store.edit().putString("text", "legacy private SMS").putLong("sent_at", 1234L).commit()
        assertTrue(SentMessageStore.migrateLegacySnapshot(context))
        assertFalse(store.contains("text"))
        assertFalse(store.all.toString().contains("legacy private SMS"))
        assertEquals("legacy private SMS", SentMessageStore.read(context).text)
    }

    @Test fun legacyStatusOnlyValueDoesNotBecomeAStoredMessageBody() {
        store.edit().putString("text", "消息已发送（正文不在小组件保存）").putLong("sent_at", 1234L).commit()
        assertTrue(SentMessageStore.migrateLegacySnapshot(context))
        assertFalse(store.contains("text"))
        assertFalse(store.contains("encrypted_text"))
        assertEquals("消息已发送", SentMessageStore.read(context).text)
    }

    @Test fun hidingAlsoSanitizesExplicitSnapshotsAndConsentGatesTheWidget() {
        SentMessageStore.setContentVisible(context, false)
        val snapshot = SentMessageStore.Snapshot("private OTP", 1L, ForwardedMessageKind.SMS)
        fun message(): String = ServiceStatusWidget.buildViews(context, false, snapshot).apply(context, FrameLayout(context))
            .findViewById<TextView>(R.id.widget_message).text.toString()
        assertEquals("短信消息已发送", message())
        context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(Constants.PREF_PRIVACY_AGREED, false).commit()
        assertFalse(message().contains("private OTP"))
        assertFalse(message().contains("短信消息已发送"))
    }
}
