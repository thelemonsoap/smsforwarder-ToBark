package com.lanbing.smsforwarder.localsend

import android.content.Context
import android.content.Intent
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.MainActivity
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.KeyStore

/** Runs on Android's real TLS and AndroidKeyStore providers, never Robolectric. */
@RunWith(AndroidJUnit4::class)
class LocalSendNativeTlsTest {
    /** The host drives Android's real directory picker and then taps Receive. */
    @Test fun firstFileRemembersTheSystemChosenDirectory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE).edit().clear().commit()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        val manager = LocalSendManager.get(context)
        val alias = "localsend.test.first-directory-peer"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        fun waitFor(condition: () -> Boolean) {
            val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
            while (!condition()) {
                assertTrue("Receiver did not become ready", android.os.SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(30)
            }
        }
        try {
            assertFalse(manager.state.value.destinationConfigured)
            manager.setReceiving(true)
            waitFor { manager.state.value.receiving }
            val sender = testIdentity(alias, true)
            val client = LocalSendTls.client(sender, manager.state.value.fingerprint, true)
            val name = "iForwarder-first-${java.util.UUID.randomUUID().toString().take(8)}.bin"
            val bytes = ByteArray(70_000) { (it % 239).toByte() }
            val file = JSONObject().put("id", "file").put("fileName", name).put("size", bytes.size)
                .put("fileType", "application/octet-stream").put("sha256", LocalSendProtocol.digest(bytes))
            val metadata = JSONObject().put("info", JSONObject().put("alias", "目录设置测试设备").put("port", 53317).put("protocol", "https"))
                .put("files", JSONObject().put("file", file))
            val response = executor.submit<okhttp3.Response> {
                client.newCall(Request.Builder().url("https://127.0.0.1:${manager.state.value.port}/api/localsend/v2/prepare-upload")
                    .post(metadata.toString().toRequestBody()).build()).execute()
            }
            waitFor { manager.state.value.incoming != null }
            assertFalse(response.isDone)
            val session = response.get(140, java.util.concurrent.TimeUnit.SECONDS).use { assertEquals(200, it.code); JSONObject(it.body!!.string()) }
            assertTrue(manager.state.value.destinationConfigured)
            assertFalse(manager.state.value.gallery)
            val prefs = context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE)
            val selected = android.net.Uri.parse(checkNotNull(prefs.getString("destination", null)))
            assertTrue(context.contentResolver.persistedUriPermissions.any { it.uri == selected && it.isReadPermission && it.isWritePermission })
            val url = "https://127.0.0.1:${manager.state.value.port}/api/localsend/v2/upload?sessionId=${session.getString("sessionId")}&fileId=file&token=${session.getJSONObject("files").getString("file") }"
            client.newCall(Request.Builder().url(url).post(bytes.toRequestBody()).build()).execute().use { assertEquals(200, it.code) }
            val saved = manager.state.value.results.single()
            val savedUri = checkNotNull(saved.uri)
            assertEquals(selected.authority, savedUri.authority)
            assertArrayEquals(bytes, context.contentResolver.openInputStream(savedUri)!!.use { it.readBytes() })
            val restored = LocalSendManager(context)
            assertTrue(restored.state.value.destinationConfigured)
            assertEquals(manager.state.value.destination, restored.state.value.destination)
            val nonce = java.util.UUID.randomUUID().toString()
            val viewed = java.util.concurrent.CountDownLatch(1)
            val viewAction = context.packageName + ".NATIVE_DIRECTORY_VIEW"
            val viewReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.getStringExtra("nonce") == nonce) viewed.countDown()
                }
            }
            androidx.core.content.ContextCompat.registerReceiver(context, viewReceiver, android.content.IntentFilter(viewAction), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
            try {
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    context.startActivity(ReceivedDirectoryBrowser.viewIntent(context, selected).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
                    putString("directoryViewReady", nonce); putString("directoryViewFile", name)
                })
                assertTrue("System file manager did not open the selected folder", viewed.await(45, java.util.concurrent.TimeUnit.SECONDS))
                InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply { putBoolean("directoryViewVerified", true) })
            } finally { context.unregisterReceiver(viewReceiver) }
            kotlinx.coroutines.runBlocking { manager.deleteReceivedFile(saved).join() }
            assertTrue(manager.state.value.deletedReceivedUris.contains(savedUri.toString()))
            val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(selected, android.provider.DocumentsContract.getTreeDocumentId(selected))
            val removedId = android.provider.DocumentsContract.getDocumentId(savedUri)
            context.contentResolver.query(children, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)!!.use { cursor ->
                while (cursor.moveToNext()) assertNotEquals("The selected-directory file should have been deleted", removedId, cursor.getString(0))
            }
        } finally { manager.stop(); executor.shutdownNow(); store.deleteEntry(alias) }
    }
    private fun testIdentity(alias: String, rawPadding: Boolean): LocalSendTls.Identity {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setKeySize(2048).setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
            .setCertificateSubject(javax.security.auth.x500.X500Principal("CN=Native TLS regression fixture"))
        if (rawPadding) spec.setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply { initialize(spec.build()) }.generateKeyPair()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return LocalSendTls.Identity(store.getKey(alias, null) as java.security.PrivateKey, store.getCertificate(alias) as java.security.cert.X509Certificate)
    }
    @Test fun androidHardwareKeyCanCompleteNativeClientAndServerTlsRoles() {
        try {
            val identity = LocalSendTls.identity()
            repeat(3) {
                LocalSendTls.verifyIdentity(identity)
                assertEquals(listOf("TLSv1.3", "TLSv1.2"), identity.protocols)
            }
            assertNull("The private key must remain inside AndroidKeyStore", identity.privateKey.encoded)
        } catch (error: LocalSendTls.IdentityUnavailable) {
            error.failures.forEach { android.util.Log.e("LocalSendNativeTest", "${it.protocol}:${it.stage}", it.error) }
            throw error
        }
    }

    @Test fun previousSigningAuthorizationsReproduceTheAndroidHandshakeFailure() {
        val alias = "localsend.test.legacy-rsa"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            val identity = testIdentity(alias, false)
            var rejected = false
            try { LocalSendTls.verifyIdentity(identity) }
            catch (error: LocalSendTls.IdentityUnavailable) { rejected = true; assertTrue(error.failures.all { it.stage == "HANDSHAKE" }) }
            assertTrue("Native TLS must reject the old missing-padding authorizations", rejected)
        } finally { store.deleteEntry(alias) }
    }

    @Test fun nativeMutualTlsTransfersUnicodeTextAndExactFolderFileBytes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val receiverIdentity = LocalSendTls.identity()
        val alias = "localsend.test.file-peer"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            val sender = testIdentity(alias, true)
            val results = java.util.concurrent.atomic.AtomicReference<List<SharedResult>>(emptyList())
            val offered = java.util.concurrent.atomic.AtomicReference<IncomingOffer>()
            lateinit var receiver: LocalSendReceiver
            receiver = LocalSendReceiver(LocalSendStorage(context), { true }, { true }, { false }, { false }, { null }, { null }, { false },
                { offer -> if (offer != null) { offered.set(offer); receiver.accept(offer.files.map { it.id }.toSet()) } }, {},
                { _, received -> results.set(received) })
            receiver.use {
                LocalSendHttpServer(LocalSendTls.serverContext(receiverIdentity), 0, onRequest = { request ->
                    when (request.path.substringAfterLast('/')) {
                        "prepare-upload" -> receiver.prepare(request)
                        "upload" -> receiver.upload(request)
                        else -> LocalHttpResponse(404)
                    }
                }).use { server ->
                    server.start()
                    val client = LocalSendTls.client(sender, receiverIdentity.fingerprint)
                    val info = JSONObject().put("alias", "Native Android peer").put("protocol", "https").put("port", 53317).put("fingerprint", "0".repeat(64))
                    fun file(id: String, name: String, bytes: ByteArray) = JSONObject().put("id", id).put("fileName", name)
                        .put("size", bytes.size).put("fileType", "application/octet-stream").put("sha256", LocalSendProtocol.digest(bytes))
                    fun prepare(files: JSONObject): okhttp3.Response = client.newCall(Request.Builder()
                        .url("https://127.0.0.1:${server.port}/api/localsend/v2/prepare-upload")
                        .post(JSONObject().put("info", info).put("files", files).toString().toRequestBody()).build()).execute()
                    val text = "Android 原生加密连接：你好 🔑"
                    prepare(JSONObject().put("message", file("message", "message.txt", text.toByteArray()).put("fileType", "text/plain").put("preview", text))).use {
                        assertEquals(204, it.code)
                    }
                    assertEquals(text, results.get().single().text)
                    assertEquals(sender.fingerprint, offered.get().peer.fingerprint)
                    val bytes = ByteArray(260_000) { (it % 239).toByte() }
                    val session = prepare(JSONObject().put("data", file("data", "测试目录/原文件.bin", bytes))).use {
                        assertEquals(200, it.code); JSONObject(it.body!!.string())
                    }
                    val url = "https://127.0.0.1:${server.port}/api/localsend/v2/upload?sessionId=${session.getString("sessionId")}&fileId=data&token=${session.getJSONObject("files").getString("data") }"
                    client.newCall(Request.Builder().url(url).post(bytes.toRequestBody()).build()).execute().use { assertEquals(200, it.code) }
                    val saved = results.get().single()
                    assertEquals("测试目录/原文件.bin", saved.name)
                    assertArrayEquals(bytes, context.contentResolver.openInputStream(saved.uri!!)!!.use { it.readBytes() })
                }
            }
        } finally { store.deleteEntry(alias) }
    }

    @Test fun nativeServerAndPinnedDiscoveryWorkTogether() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        val identity = LocalSendTls.identity()
        val manager = LocalSendManager(context) { identity }
        try {
            manager.startBlocking()
            assertTrue(manager.state.value.running)
            val verified = java.util.concurrent.atomic.AtomicReference<java.security.cert.X509Certificate>()
            val request = Request.Builder().url("https://127.0.0.1:${manager.state.value.port}/api/localsend/v2/info").get().build()
            LocalSendTls.client(identity, identity.fingerprint, onVerifiedPeer = verified::set).newCall(request).execute().use {
                assertEquals(200, it.code)
                assertEquals(identity.fingerprint, LocalSendProtocol.digest(verified.get().encoded))
            }
        } finally { manager.stop() }
    }

    @Test fun connectionRetryPreservesTheProcessForwardingSettingsAndSelectedContent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        val forwarding = prefs.all.toMap()
        val pid = android.os.Process.myPid()
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val manager = LocalSendManager(context) {
            if (attempts.getAndIncrement() == 0) throw LocalSendTls.IdentityUnavailable()
            LocalSendTls.identity()
        }
        fun waitFor(condition: () -> Boolean) {
            val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
            while (!condition()) {
                assertTrue("Connection state did not settle", android.os.SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(20)
            }
        }
        try {
            manager.addText("content waiting for a device")
            manager.visible(true)
            waitFor { manager.state.value.error != null }
            manager.refresh()
            waitFor { manager.state.value.running }
            assertNull(manager.state.value.error)
            assertEquals(pid, android.os.Process.myPid())
            assertEquals(forwarding, prefs.all)
            assertEquals("content waiting for a device", manager.state.value.selected.single().text)
        } finally { manager.stop() }
    }
}
