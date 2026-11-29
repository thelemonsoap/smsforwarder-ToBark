package com.lanbing.smsforwarder.utils

import android.security.keystore.KeyGenParameterSpec
import java.io.InputStream
import java.io.OutputStream
import java.security.*
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey

/** Test-only key persistence. Production AES-GCM code is exercised using real JCA ciphers;
 * this substitutes the Android hardware/provider boundary unavailable on a desktop JVM. */
object TestAndroidKeyStore {
    private val keys = mutableMapOf<String, Key>()
    private var previous: Provider? = null
    private var installed = false

    fun install() {
        check(!installed)
        previous = Security.getProvider("AndroidKeyStore")
        Security.removeProvider("AndroidKeyStore")
        keys.clear()
        Security.addProvider(ProviderImpl())
        installed = true
    }

    fun uninstall() {
        if (!installed) return
        Security.removeProvider("AndroidKeyStore")
        previous?.let { Security.addProvider(it) }
        keys.clear()
        previous = null
        installed = false
    }

    class ProviderImpl : Provider("AndroidKeyStore", 1.0, "Local test provider only") {
        init {
            put("KeyStore.AndroidKeyStore", Store::class.java.name)
            put("KeyGenerator.AES", Generator::class.java.name)
        }
    }

    class Generator : KeyGeneratorSpi() {
        private var alias: String? = null
        override fun engineInit(random: SecureRandom?) { throw UnsupportedOperationException() }
        override fun engineInit(keysize: Int, random: SecureRandom?) { throw UnsupportedOperationException() }
        override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) {
            require(params is KeyGenParameterSpec)
            alias = params.keystoreAlias
        }
        override fun engineGenerateKey(): SecretKey {
            val key = KeyGenerator.getInstance("AES", "SunJCE").apply { init(256) }.generateKey()
            keys[checkNotNull(alias)] = key
            return key
        }
    }

    class Store : KeyStoreSpi() {
        override fun engineGetKey(alias: String, password: CharArray?): Key? = keys[alias]
        override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String): Certificate? = null
        override fun engineGetCreationDate(alias: String): Date? = null
        override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<out Certificate>?) { keys[alias] = key }
        override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<out Certificate>?) { throw UnsupportedOperationException() }
        override fun engineSetCertificateEntry(alias: String, cert: Certificate) { throw UnsupportedOperationException() }
        override fun engineDeleteEntry(alias: String) { keys.remove(alias) }
        override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
        override fun engineContainsAlias(alias: String): Boolean = keys.containsKey(alias)
        override fun engineSize(): Int = keys.size
        override fun engineIsKeyEntry(alias: String): Boolean = keys.containsKey(alias)
        override fun engineIsCertificateEntry(alias: String): Boolean = false
        override fun engineGetCertificateAlias(cert: Certificate): String? = null
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
    }
}
