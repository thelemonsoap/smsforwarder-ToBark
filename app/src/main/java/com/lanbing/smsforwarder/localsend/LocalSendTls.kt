package com.lanbing.smsforwarder.localsend

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import okhttp3.OkHttpClient
import java.math.BigInteger
import java.net.Proxy
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.*
import javax.security.auth.x500.X500Principal

/** Local self-signed identities are isolated from the application's Bark HTTP client. */
object LocalSendTls {
    class Identity(val privateKey: PrivateKey, val certificate: X509Certificate) {
        val fingerprint: String get() = LocalSendProtocol.digest(certificate.encoded)
    }
    private const val ALIAS = "smsforwarder.localsend.tls.v1"

    @Synchronized fun identity(): Identity {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setCertificateSubject(X500Principal("CN=SMSForwarder LocalSend"))
                    .setCertificateSerialNumber(BigInteger(120, SecureRandom()).add(BigInteger.ONE))
                    .setCertificateNotBefore(Date(System.currentTimeMillis() - 86_400_000L))
                    .setCertificateNotAfter(Date(System.currentTimeMillis() + 10L * 365 * 86_400_000L))
                    .build())
            }.generateKeyPair()
        }
        return Identity(store.getKey(ALIAS, null) as PrivateKey, store.getCertificate(ALIAS) as X509Certificate)
    }

    private fun keyManager(identity: Identity) = object : X509ExtendedKeyManager() {
        private fun matches(type: String?) = type?.startsWith(identity.privateKey.algorithm, true) == true
        override fun getPrivateKey(alias: String?) = identity.privateKey
        override fun getCertificateChain(alias: String?) = arrayOf(identity.certificate)
        override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = if (matches(keyType)) arrayOf("local") else emptyArray()
        override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = if (matches(keyType)) arrayOf("local") else emptyArray()
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: Socket?) = if (keyType?.any(::matches) == true) "local" else null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: Socket?) = if (matches(keyType)) "local" else null
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, engine: SSLEngine?) = if (keyType?.any(::matches) == true) "local" else null
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, engine: SSLEngine?) = if (matches(keyType)) "local" else null
    }

    private fun trustManager(pin: String?) = object : X509TrustManager {
        private fun check(chain: Array<out X509Certificate>?) {
            require(!chain.isNullOrEmpty()) { "设备未提供证书" }
            chain[0].checkValidity()
            if (pin != null && !java.security.MessageDigest.isEqual(
                    pin.lowercase().toByteArray(), LocalSendProtocol.digest(chain[0].encoded).toByteArray())) {
                throw java.security.cert.CertificateException("LocalSend device certificate changed")
            }
        }
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    fun serverContext(identity: Identity): SSLContext = SSLContext.getInstance("TLS").apply {
        init(arrayOf(keyManager(identity)), arrayOf(trustManager(null)), SecureRandom())
    }

    /** null pin is only used to probe public discovery metadata, never to send user content. */
    fun client(identity: Identity, pin: String?, waitingForAcceptance: Boolean = false): OkHttpClient {
        require(pin == null || Regex("[a-fA-F0-9]{64}").matches(pin))
        val trust = trustManager(pin)
        val context = SSLContext.getInstance("TLS").apply {
            init(arrayOf(keyManager(identity)), arrayOf(trust), SecureRandom())
        }
        return OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .sslSocketFactory(context.socketFactory, trust)
            .hostnameVerifier { _, session ->
                val cert = session.peerCertificates.firstOrNull() as? X509Certificate
                cert != null && (pin == null || LocalSendProtocol.digest(cert.encoded).equals(pin, true))
            }
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(if (waitingForAcceptance) 130 else 60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
