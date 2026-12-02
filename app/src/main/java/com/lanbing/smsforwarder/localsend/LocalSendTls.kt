package com.lanbing.smsforwarder.localsend

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import okhttp3.OkHttpClient
import okhttp3.ConnectionSpec
import java.io.IOException
import java.math.BigInteger
import java.net.Proxy
import java.net.Socket
import java.net.InetAddress
import java.net.InetSocketAddress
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
        internal var protocols: List<String> = listOf("TLSv1.3", "TLSv1.2")
            private set
        internal fun useProtocols(verified: List<String>) { protocols = verified }
    }
    internal data class CheckFailure(val protocol: String, val stage: String, val error: Throwable)
    class IdentityUnavailable internal constructor(internal val failures: List<CheckFailure> = emptyList()) : IOException(
        "本机加密连接未就绪（${failures.joinToString("/") { it.protocol.removePrefix("TLSv").replace(".", "") + ":" + it.stage }.ifEmpty { "TLS" }}），可在本页重试，无需关闭应用。",
        failures.firstOrNull()?.error)
    // Android Conscrypt delegates RSA TLS signatures through RSA/ECB/NoPadding, even with
    // ECDHE/TLS 1.3. v2 authorized raw digests but not this private-key operation. Keep the
    // key non-exportable and signing-only; only rotate the independent transfer identity.
    private const val ALIAS = "smsforwarder.localsend.tls.v3"

    internal fun identitySpec(): KeyGenParameterSpec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
        .setKeySize(2048)
        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setUserAuthenticationRequired(false)
        .setCertificateSubject(X500Principal("CN=SMSForwarder LocalSend"))
        .setCertificateSerialNumber(BigInteger(120, SecureRandom()).add(BigInteger.ONE))
        .setCertificateNotBefore(Date(System.currentTimeMillis() - 86_400_000L))
        .setCertificateNotAfter(Date(System.currentTimeMillis() + 10L * 365 * 86_400_000L))
        .build()

    @Synchronized fun identity(): Identity {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply {
                initialize(identitySpec())
            }.generateKeyPair()
        }
        return Identity(store.getKey(ALIAS, null) as PrivateKey, store.getCertificate(ALIAS) as X509Certificate).also(::verifyIdentity)
    }

    /** Exercise the actual private-key provider in both TLS roles before advertising a device.
     * Some Android providers cannot perform TLS 1.3 RSA-PSS with a hardware key. TLS 1.2
     * with ephemeral key exchange remains encrypted and is used only if its own check passes.
     * No LAN address, user content or persistent identity is exposed by this loopback check.
     */
    internal fun verifyIdentity(identity: Identity) {
        val failures = mutableListOf<CheckFailure>()
        val verified = identity.protocols.filter { protocol ->
            var stage = "INIT"
            val serverError = java.util.concurrent.atomic.AtomicReference<Throwable>()
            runCatching {
                val context = serverContext(identity)
                (context.serverSocketFactory.createServerSocket() as SSLServerSocket).use { listener ->
                    stage = "BIND"
                    listener.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
                    listener.soTimeout = 4_000
                    listener.enabledProtocols = arrayOf(protocol)
                    listener.enabledCipherSuites = signingCipherSuites(listener.enabledCipherSuites)
                    listener.needClientAuth = true
                    Thread({
                        try {
                            (listener.accept() as SSLSocket).use { peer ->
                                peer.soTimeout = 4_000
                                peer.startHandshake()
                                val certificate = peer.session.peerCertificates.first() as X509Certificate
                                check(LocalSendProtocol.digest(certificate.encoded) == identity.fingerprint)
                                check(peer.inputStream.read() == 0x53)
                                peer.outputStream.write(0x4c); peer.outputStream.flush()
                            }
                        } catch (e: Exception) { serverError.set(e) }
                    }, "localsend-tls-check").apply { isDaemon = true; start() }
                    (context.socketFactory.createSocket() as SSLSocket).use { client ->
                        client.enabledProtocols = arrayOf(protocol)
                        client.enabledCipherSuites = signingCipherSuites(client.enabledCipherSuites)
                        client.soTimeout = 4_000
                        stage = "CONNECT"
                        client.connect(InetSocketAddress("127.0.0.1", listener.localPort), 4_000)
                        stage = "HANDSHAKE"
                        client.startHandshake()
                        stage = "IDENTITY"
                        val certificate = client.session.peerCertificates.first() as X509Certificate
                        check(LocalSendProtocol.digest(certificate.encoded) == identity.fingerprint)
                        client.outputStream.write(0x53); client.outputStream.flush()
                        stage = "EXCHANGE"
                        // The reply proves server-side authentication completed. Do not wait
                        // for server.close() here: TLS 1.3 close-notify needs this client to close.
                        check(client.inputStream.read() == 0x4c)
                    }
                }
            }.onFailure { error -> failures += CheckFailure(protocol, stage, serverError.get() ?: error) }.isSuccess
        }
        if (verified.isEmpty()) throw IdentityUnavailable(failures)
        identity.useProtocols(verified)
    }

    internal fun signingCipherSuites(suites: Array<String>): Array<String> = suites.filterNot {
        it.startsWith("TLS_RSA_") || it.startsWith("SSL_RSA_")
    }.toTypedArray()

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
    fun client(identity: Identity, pin: String?, waitingForAcceptance: Boolean = false,
        onVerifiedPeer: ((X509Certificate) -> Unit)? = null): OkHttpClient {
        require(pin == null || Regex("[a-fA-F0-9]{64}").matches(pin))
        val trust = trustManager(pin)
        val context = SSLContext.getInstance("TLS").apply {
            init(arrayOf(keyManager(identity)), arrayOf(trust), SecureRandom())
        }
        return OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .sslSocketFactory(context.socketFactory, trust)
            .connectionSpecs(listOf(ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                .tlsVersions(*identity.protocols.toTypedArray()).build()))
            .hostnameVerifier { _, session ->
                val cert = session.peerCertificates.firstOrNull() as? X509Certificate
                val verified = cert != null && (pin == null || LocalSendProtocol.digest(cert.encoded).equals(pin, true))
                if (verified) onVerifiedPeer?.invoke(cert!!)
                verified
            }
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(if (waitingForAcceptance) 130 else 60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
