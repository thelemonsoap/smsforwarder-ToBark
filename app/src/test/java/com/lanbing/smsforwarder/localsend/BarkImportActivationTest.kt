package com.lanbing.smsforwarder.localsend

import android.content.Context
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
@Config(sdk = [23, 34])
class BarkImportActivationTest {
    @Before fun install() = TestAndroidKeyStore.install()
    @After fun uninstall() = TestAndroidKeyStore.uninstall()
    @Test fun importedKeyCannotBeUsedByForwardingUntilTheUserActivatesIt() {
        val context = RuntimeEnvironment.getApplication()
        val key = "0123456789abcdef0123456789abcdef"
        BarkKeyStore.save(context, "imported-channel", key, activate = false)
        assertTrue(BarkKeyStore.isPending(context, "imported-channel"))
        assertNull(BarkKeyStore.read(context, "imported-channel"))
        assertEquals(key, BarkKeyStore.read(context, "imported-channel", includePending = true))
        assertFalse(context.getSharedPreferences("bark_encryption_keys_v3", Context.MODE_PRIVATE).all.values.toString().contains(key))
        BarkKeyStore.save(context, "imported-channel", key)
        assertFalse(BarkKeyStore.isPending(context, "imported-channel"))
        assertEquals(key, BarkKeyStore.read(context, "imported-channel"))
        BarkKeyStore.remove(context, "imported-channel")
        assertNull(BarkKeyStore.read(context, "imported-channel", includePending = true))
    }
}
