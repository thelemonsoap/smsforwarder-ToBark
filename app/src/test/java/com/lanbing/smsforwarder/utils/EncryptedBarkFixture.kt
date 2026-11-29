package com.lanbing.smsforwarder.utils

import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.ByteString.Companion.decodeBase64
import org.json.JSONObject
import org.junit.Assert.*
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Actual HTTPS requests; independently decrypt the wire envelope as Bark does. */
class EncryptedBarkFixture : AutoCloseable {
    val server = MockWebServer()
    private val previousClient = HttpClient.instance
    init {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server.useHttps(serverTls.sslSocketFactory(), false)
        HttpClient.instance = previousClient.newBuilder()
            .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
        server.start()
    }
    override fun close() {
        HttpClient.instance = previousClient
        server.shutdown()
    }
    companion object {
        const val key = "0123456789abcdef0123456789abcdef"
        fun decrypt(wire: JSONObject, secret: String = key): JSONObject {
            assertEquals(setOf("ciphertext", "iv"), wire.keys().asSequence().toSet())
            assertEquals(12, wire.getString("iv").length)
            assertEquals(36, wire.getString("iv").toByteArray(Charsets.UTF_8).size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(secret.toByteArray(), "AES"),
                GCMParameterSpec(128, wire.getString("iv").toByteArray()))
            return JSONObject(String(cipher.doFinal(wire.getString("ciphertext").decodeBase64()!!.toByteArray()), Charsets.UTF_8))
        }
    }
}
