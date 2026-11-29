package com.lanbing.smsforwarder.localsend

import android.content.Context
import com.lanbing.smsforwarder.Constants
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalSendQrConnectionTest {
    private fun manager(): LocalSendManager {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE).edit().clear().putString("alias", "QR-Connection-Test").commit()
        return LocalSendManager(context) { LocalSendSecurityTest.identity("qr-client") }
    }
    private fun waitFor(reason: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (!condition()) { if (System.nanoTime() >= deadline) fail(reason); Thread.sleep(20) }
    }

    @Test fun scanningConnectsToThePinnedIdentityAndSelectsItWithoutSendingContent() {
        val receiver = LocalSendSecurityTest.identity("qr-receiver")
        val calls = AtomicInteger()
        LocalSendHttpServer(LocalSendTls.serverContext(receiver), 0, onRequest = { request ->
            assertEquals("/api/localsend/v2/register", request.path)
            val metadata = request.json()
            assertFalse(metadata.has("files"))
            assertFalse(metadata.toString().contains("private selected text"))
            calls.incrementAndGet()
            // A claimed JSON fingerprint can never replace the verified TLS identity.
            LocalHttpResponse(200, JSONObject().put("alias", "QR Receiver").put("version", "2.2")
                .put("protocol", "https").put("fingerprint", "f".repeat(64)).toString())
        }).use { server ->
            server.start()
            val manager = manager()
            try {
                manager.addText("private selected text")
                manager.connectQr(LocalSendConnectCode.encode("127.0.0.1", server.port, receiver.fingerprint, "QR Receiver"))
                waitFor("QR target was not selected") { manager.state.value.preferredPeerId == "127.0.0.1:${server.port}" }
                val peer = manager.state.value.peers.single { it.port == server.port }
                assertEquals(receiver.fingerprint, peer.fingerprint)
                assertFalse(peer.trusted)
                assertEquals(1, calls.get())
                assertNull(manager.state.value.progress)
                assertEquals("private selected text", manager.state.value.selected.single().text)
                assertTrue(manager.state.value.results.isEmpty())
            } finally { manager.stop() }
        }
    }

    @Test fun aChangedQrCertificateCannotRegisterOrSelectTheClaimedTarget() {
        val receiver = LocalSendSecurityTest.identity("changed-qr-receiver")
        val calls = AtomicInteger()
        LocalSendHttpServer(LocalSendTls.serverContext(receiver), 0, onRequest = { calls.incrementAndGet(); LocalHttpResponse(200, "{}") }).use { server ->
            server.start()
            val manager = manager()
            try {
                manager.connectQr(LocalSendConnectCode.encode("127.0.0.1", server.port, "0".repeat(64), "Wrong identity"))
                waitFor("Certificate failure was not surfaced") { manager.state.value.error != null }
                assertEquals(0, calls.get())
                assertFalse(manager.state.value.peers.any { it.port == server.port })
                assertNull(manager.state.value.preferredPeerId)
                assertNull(manager.state.value.progress)
            } finally { manager.stop() }
        }
    }
}
