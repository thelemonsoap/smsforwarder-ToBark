package com.lanbing.smsforwarder.utils

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Looper
import android.provider.ContactsContract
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
import org.robolectric.shadows.ShadowContentResolver
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallDispatcherDeliveryTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    @Before fun setup() {
        TestAndroidKeyStore.install()
        prefs.edit().clear().commit(); CallDispatcher.resetIfDisabled(context)
        shadowOf(context).grantPermissions(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CONTACTS)
    }
    @After fun cleanup() {
        prefs.edit().putBoolean(Constants.PREF_ENABLED, false).commit()
        CallDispatcher.resetIfDisabled(context); TestAndroidKeyStore.uninstall()
    }
    private fun enable(fixture: EncryptedBarkFixture, fast: Boolean = true) {
        prefs.edit().putBoolean(Constants.PREF_ENABLED, true).putBoolean(Constants.PREF_PRIVACY_AGREED, true)
            .putBoolean(Constants.PREF_CALL_REMINDER_ENABLED, true).putBoolean(Constants.PREF_CALL_FAST_REMINDER_ENABLED, fast).commit()
        ChannelLoader.saveChannels(prefs, listOf(Channel("call", "电话测试", ChannelType.GENERIC_WEBHOOK, fixture.server.url("/device/").toString())))
        BarkKeyStore.save(context, "call", EncryptedBarkFixture.key)
        repeat(4) { fixture.server.enqueue(MockResponse().setBody("{\"code\":200}")) }
    }
    private fun ring(number: String?, done: CountDownLatch) = CallDispatcher.onEvent(context, 1, "SIM 1", CallState.RINGING, number, "系统广播") { done.countDown() }
    private fun body(fixture: EncryptedBarkFixture): String {
        val request = fixture.server.takeRequest(4, TimeUnit.SECONDS)
        assertNotNull("Expected an actual HTTPS Bark request", request)
        return EncryptedBarkFixture.decrypt(JSONObject(request!!.body.readUtf8())).getString("body")
    }
    @Test fun fastModeSendsAt300msAndLateCallerProducesOneEncryptedSupplement() {
        EncryptedBarkFixture().use { fixture ->
            enable(fixture)
            val first = CountDownLatch(1); ring(null, first)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(299))
            assertEquals(0, fixture.server.requestCount)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
            assertTrue(body(fixture).contains("未知号码")); assertTrue(first.await(3, TimeUnit.SECONDS))
            val supplement = CountDownLatch(1); ring("10086", supplement)
            val text = body(fixture)
            assertTrue(text.contains("10086")); assertTrue(text.contains("并非新来电"))
            assertTrue(supplement.await(3, TimeUnit.SECONDS))
            ring("10086", CountDownLatch(1)); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
            assertNull(fixture.server.takeRequest(100, TimeUnit.MILLISECONDS))
        }
    }
    @Test fun fullNumberModeStillWaitsThreeSecondsAndDisablingCancelsPendingAlerts() {
        EncryptedBarkFixture().use { fixture ->
            enable(fixture, fast = false)
            val first = CountDownLatch(1); ring(null, first)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2999))
            assertEquals(0, fixture.server.requestCount)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
            assertTrue(body(fixture).contains("未知号码")); assertTrue(first.await(3, TimeUnit.SECONDS))
            prefs.edit().putBoolean(Constants.PREF_ENABLED, false).commit(); CallDispatcher.resetIfDisabled(context)
            prefs.edit().putBoolean(Constants.PREF_ENABLED, true).commit()
            val cancelled = CountDownLatch(1); ring(null, cancelled)
            prefs.edit().putBoolean(Constants.PREF_CALL_REMINDER_ENABLED, false).commit()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
            assertTrue(cancelled.await(3, TimeUnit.SECONDS))
            assertNull(fixture.server.takeRequest(100, TimeUnit.MILLISECONDS))
        }
    }
    @Test fun aContactProviderIgnoringCancellationCannotBlockTheCallRequest() {
        val provider = StalledContactsProvider()
        provider.attachInfo(context, ProviderInfo().apply { authority = ContactsContract.AUTHORITY; exported = true })
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, provider)
        try {
            EncryptedBarkFixture().use { fixture ->
                enable(fixture); prefs.edit().putBoolean(Constants.PREF_CONTACT_NAME_ENABLED, true).commit()
                val done = CountDownLatch(1); ring("10086", done)
                assertTrue(provider.entered.await(3, TimeUnit.SECONDS))
                assertTrue(body(fixture).contains("10086"))
                assertEquals("The query must still be blocked when the request arrives", 1L, provider.release.count)
                assertTrue(done.await(3, TimeUnit.SECONDS))
            }
        } finally { provider.release.countDown() }
    }

    private class StalledContactsProvider : ContentProvider() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor = query(uri, projection, selection, args, order, null)
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?, signal: CancellationSignal?): Cursor {
            entered.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            while (release.count > 0 && System.nanoTime() < deadline) {
                try { release.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }
            }
            return MatrixCursor(arrayOf(ContactsContract.PhoneLookup.NUMBER, ContactsContract.PhoneLookup.DISPLAY_NAME))
                .apply { addRow(arrayOf("10086", "通讯录姓名")) }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }
}
