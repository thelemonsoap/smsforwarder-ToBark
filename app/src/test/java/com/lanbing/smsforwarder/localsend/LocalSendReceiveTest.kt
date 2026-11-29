package com.lanbing.smsforwarder.localsend

import android.content.Context
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class LocalSendReceiveTest {
    private class Fixture : AutoCloseable {
        val context = RuntimeEnvironment.getApplication()
        val identity = LocalSendSecurityTest.identity("receiver")
        val sender = LocalSendSecurityTest.identity("sender")
        var offer: IncomingOffer? = null
        var peerFingerprint: String? = null
        var failure: Throwable? = null
        var results = emptyList<SharedResult>()
        var entries = emptyList<TransferEntry>()
        var selected: ((IncomingOffer) -> Set<String>)? = { it.files.map { file -> file.id }.toSet() }
        var pin: String? = null
        var consent = true
        var receiving = true
        lateinit var receiver: LocalSendReceiver
        val server: LocalSendHttpServer
        init {
            val authority = context.packageName + ".localsend.files"
            androidx.core.content.FileProvider().attachInfo(context, checkNotNull(context.packageManager.resolveContentProvider(authority, android.content.pm.PackageManager.GET_META_DATA)))
            ShadowStatFs.registerStats(context.filesDir.path, 4096, 1_000_000, 1_000_000)
            receiver = LocalSendReceiver(LocalSendStorage(context), { receiving }, { consent }, { false }, { false }, { pin }, { null }, { false },
                { incoming -> offer = incoming; if (incoming != null) { peerFingerprint = incoming.peer.fingerprint; selected?.invoke(incoming)?.let(receiver::accept) } }, {},
                { entry, received -> entries = entries + entry; results = received })
            server = LocalSendHttpServer(LocalSendTls.serverContext(identity), 0, onRequest = { request ->
                try { when (request.path.substringAfterLast('/')) {
                    "prepare-upload" -> receiver.prepare(request)
                    "upload" -> receiver.upload(request)
                    "cancel" -> receiver.cancel(request)
                    else -> LocalHttpResponse(200, "{}")
                } } catch (e: Exception) { failure = e.cause ?: e; throw e }
            })
            server.start()
        }
        fun request(method: String, body: RequestBody, identity: LocalSendTls.Identity = sender) = Request.Builder()
            .url("https://127.0.0.1:${server.port}/api/localsend/v2/$method").post(body).build().let {
                LocalSendTls.client(identity, this.identity.fingerprint).newCall(it).execute()
            }
        fun prepare(files: JSONObject, pinQuery: String = "") = request("prepare-upload$pinQuery", JSONObject()
            .put("info", JSONObject().put("alias", "Official Protocol Peer").put("fingerprint", "f".repeat(64)).put("protocol", "https").put("port", 53317))
            .put("files", files).toString().toRequestBody())
        override fun close() { receiver.close(); server.close() }
    }

    @Test fun shortTextAcceptsWith204AndNeverUploadsOrPersistsItsSecret() {
        Fixture().use { fixture ->
            val text = "https://api.day.app/example/\nKey: secret-example"
            val file = LocalSendSecurityTest.file("message", "message.txt", text.toByteArray().size.toLong()).put("fileType", "text/plain").put("preview", text)
            fixture.prepare(JSONObject().put("message", file)).use { assertEquals(204, it.code); assertEquals("", it.body!!.string()) }
            assertEquals(text, fixture.results.single().text)
            assertEquals(listOf("文本消息"), fixture.entries.single().names)
            assertFalse(fixture.entries.toString().contains(text))
            assertEquals(fixture.sender.fingerprint, fixture.peerFingerprint)
        }
    }

    @Test fun foldersPartialAcceptanceAndChunkedFilesPreserveExactBytes() {
        Fixture().use { fixture ->
            fixture.selected = { setOf("photo") }
            val bytes = ByteArray(250_000) { (it % 251).toByte() }
            val files = JSONObject().put("photo", LocalSendSecurityTest.file("photo", "旅行/照片/test.bin", bytes.size.toLong()).put("sha256", LocalSendProtocol.digest(bytes)))
                .put("skip", LocalSendSecurityTest.file("skip", "旅行/未选择.txt", 2))
            val prepared = fixture.prepare(files).use { assertEquals(200, it.code); JSONObject(it.body!!.string()) }
            assertEquals(setOf("photo"), prepared.getJSONObject("files").keys().asSequence().toSet())
            val query = "?sessionId=${prepared.getString("sessionId")}&fileId=photo&token=${prepared.getJSONObject("files").getString("photo")}"
            fixture.request("upload$query", LocalSendSecurityTest.chunked(bytes)).use { assertEquals(fixture.failure?.stackTraceToString(), 200, it.code) }
            val result = fixture.results.single()
            assertEquals("旅行/照片/test.bin", result.name)
            assertArrayEquals(bytes, fixture.context.contentResolver.openInputStream(result.uri!!)!!.use { it.readBytes() })
            assertEquals(bytes.size.toLong(), fixture.entries.single().bytes)
        }
    }

    @Test fun wrongDeviceAndWrongTokenCannotUploadIntoAcceptedSession() {
        Fixture().use { fixture ->
            val prepared = fixture.prepare(JSONObject().put("a", LocalSendSecurityTest.file("a", "test.txt", 3))).use { JSONObject(it.body!!.string()) }
            val query = "?sessionId=${prepared.getString("sessionId")}&fileId=a&token=${prepared.getJSONObject("files").getString("a")}"
            fixture.request("upload$query", "abc".toRequestBody(), LocalSendSecurityTest.identity("impostor")).use { assertEquals(403, it.code) }
            fixture.request("upload${query.substringBefore("&token=")}&token=wrong", "abc".toRequestBody()).use { assertEquals(403, it.code) }
            assertTrue(fixture.results.isEmpty())
            fixture.request("upload$query", "abc".toRequestBody()).use { assertEquals(200, it.code) }
            assertEquals("abc", fixture.context.contentResolver.openInputStream(fixture.results.single().uri!!)!!.bufferedReader().use { it.readText() })
        }
    }

    @Test fun digestFailureNeverPublishesCorruptFileAndCancelInvalidatesTokens() {
        Fixture().use { fixture ->
            fun prepare() = fixture.prepare(JSONObject().put("a", LocalSendSecurityTest.file("a", "test.txt", 3).put("sha256", "0".repeat(64))))
                .use { assertEquals(200, it.code); JSONObject(it.body!!.string()) }
            var prepared = prepare()
            fun query() = "?sessionId=${prepared.getString("sessionId")}&fileId=a&token=${prepared.getJSONObject("files").getString("a")}"
            fixture.request("upload${query()}", "abc".toRequestBody()).use { assertEquals(422, it.code) }
            assertTrue(fixture.results.isEmpty())
            prepared = prepare()
            fixture.request("cancel?sessionId=${prepared.getString("sessionId")}", ByteArray(0).toRequestBody()).use { assertEquals(200, it.code) }
            fixture.request("upload${query()}", "abc".toRequestBody()).use { assertEquals(403, it.code) }
            assertTrue(fixture.context.filesDir.resolve("localsend/inbox").walkTopDown().filter { it.isFile }.none { it.name.startsWith(".part-") })
        }
    }

    @Test fun disabledReceptionPinFailureAndTraversalMakeNoOffer() {
        Fixture().use { fixture ->
            val files = JSONObject().put("a", LocalSendSecurityTest.file("a", "ok.txt", 3))
            fixture.receiving = false
            fixture.prepare(files).use { assertEquals(403, it.code) }
            fixture.receiving = true; fixture.pin = "123456"
            fixture.prepare(files).use { assertEquals(401, it.code) }
            fixture.prepare(JSONObject().put("a", LocalSendSecurityTest.file("a", "../bad.txt", 3)), "?pin=123456").use { assertEquals(400, it.code) }
            assertNull(fixture.offer)
            assertTrue(fixture.entries.isEmpty())
        }
    }
}
