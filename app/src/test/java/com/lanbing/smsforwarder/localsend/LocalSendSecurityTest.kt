package com.lanbing.smsforwarder.localsend

import com.lanbing.smsforwarder.utils.HttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.tls.HeldCertificate
import okio.BufferedSink
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

class LocalSendSecurityTest {
    @Test fun folderPathsCannotEscapeTheInboxOrOverwriteEachOther() {
        listOf("../secret", "/tmp/file", "a/../../b", "a//b", "a/./b", "C:/x", "a\\b", "a\u0000b", "a\nb", "a/" ).forEach { path ->
            assertThrows(IllegalArgumentException::class.java) { LocalSendProtocol.safePath(path) }
        }
        assertEquals(listOf("照片", "旅行", "IMG.jpg"), LocalSendProtocol.safePath("照片/旅行/IMG.jpg"))
        val duplicate = JSONObject().put("a", file("a", "folder/a.txt", 1)).put("b", file("b", "folder/a.txt", 1))
        assertThrows(IllegalArgumentException::class.java) { LocalSendProtocol.files(duplicate) }
        val overflow = JSONObject().put("a", file("a", "a", Long.MAX_VALUE)).put("b", file("b", "b", 1))
        assertThrows(IllegalArgumentException::class.java) { LocalSendProtocol.files(overflow) }
    }

    @Test fun officialShortTextUsesUtf8BytesAndOnlyCompletePreviewBecomesAMessage() {
        val text = "你好 🔑\nhttps://api.day.app/demo/"
        val bytes = text.toByteArray()
        val parsed = LocalSendProtocol.files(JSONObject().put("a", file("a", "message.txt", bytes.size.toLong())
            .put("fileType", "text/plain").put("preview", text).put("sha256", LocalSendProtocol.digest(bytes))))
        assertEquals(text, LocalSendProtocol.inlineText(parsed))
        assertThrows(IllegalArgumentException::class.java) { LocalSendProtocol.inlineText(listOf(parsed.single().copy(size = 1))) }
        assertThrows(IllegalArgumentException::class.java) { LocalSendProtocol.inlineText(listOf(parsed.single().copy(sha256 = "0".repeat(64)))) }
        assertNull(LocalSendProtocol.inlineText(listOf(parsed.single().copy(size = 20_000, preview = "x".repeat(20_000)))))
        assertNull(LocalSendProtocol.inlineText(listOf(parsed.single().copy(mime = "image/png"))))
    }

    @Test fun peerIdentityComesFromTlsInsteadOfSelfDeclaredJson() {
        val json = JSONObject().put("alias", "Device\n\u0000").put("fingerprint", "f".repeat(64)).put("protocol", "https")
        val peer = LocalSendProtocol.peer(json, "192.168.1.2", "a".repeat(64))
        assertEquals("a".repeat(64), peer.fingerprint)
        assertEquals("Device", peer.alias)
        assertThrows(IllegalArgumentException::class.java) { LocalSendProtocol.peer(json.put("protocol", "http"), "192.168.1.2", peer.fingerprint) }
        assertTrue(LocalSendProtocol.isLocal(InetAddress.getByName("192.168.0.1")))
        assertTrue(LocalSendProtocol.isLocal(InetAddress.getByName("100.64.0.1")))
        assertFalse(LocalSendProtocol.isLocal(InetAddress.getByName("8.8.8.8")))
    }

    @Test fun fixedAndChunkedBodiesRejectTruncationAndMalformedDelimiters() {
        val chunked = LocalSendHttpServer.ChunkedBody(ByteArrayInputStream("3;ext=yes\r\nabc\r\n2\r\nde\r\n0\r\nDigest: test\r\n\r\n".toByteArray()))
        assertEquals("abcde", String(chunked.readBytes()))
        assertThrows(java.io.EOFException::class.java) { LocalSendHttpServer.FixedBody(ByteArrayInputStream(byteArrayOf(1)), 5).readBytes() }
        assertThrows(java.io.EOFException::class.java) { LocalSendHttpServer.ChunkedBody(ByteArrayInputStream("5\r\nx".toByteArray())).readBytes() }
        assertThrows(LocalHttpError::class.java) { LocalSendHttpServer.ChunkedBody(ByteArrayInputStream("-1\r\n".toByteArray())).readBytes() }
        assertThrows(LocalHttpError::class.java) { LocalSendHttpServer.line(ByteArrayInputStream("bad\n".toByteArray()), 32) }
    }

    @Test fun mutualTlsAndCertificatePinningWorkWithoutChangingBarkClient() {
        val original = HttpClient.instance
        val receiver = identity("receiver")
        val sender = identity("sender")
        val calls = AtomicInteger()
        LocalSendHttpServer(LocalSendTls.serverContext(receiver), 0, onRequest = { request ->
            assertEquals(sender.fingerprint, request.fingerprint)
            calls.incrementAndGet()
            LocalHttpResponse(200, "{\"ok\":true}")
        }).use { server ->
            server.start()
            val request = Request.Builder().url("https://127.0.0.1:${server.port}/api/localsend/v2/register").post("{}".toRequestBody()).build()
            LocalSendTls.client(sender, receiver.fingerprint).newCall(request).execute().use { assertEquals(200, it.code) }
            val unverified = java.util.concurrent.atomic.AtomicReference<java.security.cert.X509Certificate>()
            assertThrows(java.io.IOException::class.java) { LocalSendTls.client(sender, "0".repeat(64), onVerifiedPeer = unverified::set).newCall(request).execute().close() }
            assertNull("A rejected pin must never be exposed as a verified identity", unverified.get())
            assertEquals(1, calls.get())
        }
        assertSame(original, HttpClient.instance)
    }

    @Test fun oversizedMetadataIsBoundedBeforeJsonParsing() {
        val request = LocalHttpRequest("POST", "/", emptyMap(), "127.0.0.1", "", ByteArrayInputStream(ByteArray(LocalSendProtocol.MAX_METADATA + 1)), null)
        val error = assertThrows(LocalHttpError::class.java) { request.json() }
        assertEquals(413, error.status)
    }
    @Test fun discoveryCanReadPeerIdentityAfterSelfSignedTlsHandshake() {
        val receiver = identity("discovery-peer")
        val sender = identity("discovery-client")
        LocalSendHttpServer(LocalSendTls.serverContext(receiver), 0, onRequest = { LocalHttpResponse(200, "{}") }).use { server ->
            server.start()
            val request = Request.Builder().url("https://127.0.0.1:${server.port}/api/localsend/v2/info").get().build()
            val verified = java.util.concurrent.atomic.AtomicReference<java.security.cert.X509Certificate>()
            LocalSendTls.client(sender, receiver.fingerprint, onVerifiedPeer = verified::set).newCall(request).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals("Discovery must retain the verified peer identity despite chain-cleaner behavior",
                    receiver.fingerprint, LocalSendProtocol.digest(verified.get().encoded))
            }
        }
    }

    @Test fun loopbackSelfCheckProvesBothTlsRolesBeforeUsingAnIdentity() {
        val own = identity("loopback-check")
        val fingerprint = own.fingerprint
        LocalSendTls.verifyIdentity(own)
        assertEquals(listOf("TLSv1.3", "TLSv1.2"), own.protocols)
        assertEquals(fingerprint, own.fingerprint)
        assertEquals(own.protocols, LocalSendTls.client(own, fingerprint).connectionSpecs.single().tlsVersions!!.map { it.javaName })
    }

    @Test fun loopbackSelfCheckRejectsAnUnusablePrivateKeyWithoutDowngradingEncryption() {
        val broken = LocalSendTls.Identity(identity("different-key").privateKey, identity("certificate").certificate)
        assertThrows(LocalSendTls.IdentityUnavailable::class.java) { LocalSendTls.verifyIdentity(broken) }
        assertTrue(LocalSendTls.signingCipherSuites(arrayOf("TLS_RSA_WITH_AES_128_GCM_SHA256", "SSL_RSA_WITH_3DES_EDE_CBC_SHA")).isEmpty())
    }

    companion object {
        fun file(id: String, name: String, size: Long) = JSONObject().put("id", id).put("fileName", name).put("size", size).put("fileType", "application/octet-stream")
        internal fun identity(name: String): LocalSendTls.Identity {
            val held = HeldCertificate.Builder().commonName(name).rsa2048().build()
            return LocalSendTls.Identity(held.keyPair.private, held.certificate)
        }
        fun chunked(bytes: ByteArray) = object : RequestBody() {
            override fun contentType() = null
            override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
        }
    }
}
