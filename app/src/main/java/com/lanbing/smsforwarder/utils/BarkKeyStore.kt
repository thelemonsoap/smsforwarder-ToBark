package com.lanbing.smsforwarder.utils

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encryption keys never enter channel JSON, config exports, URLs, or logs. */
object BarkKeyStore {
    private const val alias = "smsforwarder.bark.v3.secrets"
    private const val prefsName = "bark_encryption_keys_v3"

    @Synchronized private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    fun read(context: Context, channelId: String): String? {
        val value = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).getString(channelId, null) ?: return null
        return try {
            open(value, "channel:$channelId").takeIf(BarkEncryption::isValidKey)
        } catch (_: Exception) {
            // Missing/invalidated key is treated as unconfigured. Sending must fail closed.
            null
        }
    }

    fun save(context: Context, channelId: String, key: String) {
        require(BarkEncryption.isValidKey(key))
        val encrypted = seal(key, "channel:$channelId")
        check(context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
            .putString(channelId, encrypted).commit())
    }

    private fun seal(value: String, purpose: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        cipher.updateAAD(purpose.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun open(value: String, purpose: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(purpose.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }

    internal fun protectRetryQueue(json: String): String = "bark-v3:" + seal(json, "local:sms-retry-queue-v3")
    internal fun readRetryQueue(value: String): String {
        require(value.startsWith("bark-v3:")) { "Unprotected retry queue" }
        return open(value.removePrefix("bark-v3:"), "local:sms-retry-queue-v3")
    }

    internal fun protectWidgetMessage(text: String): String = "widget-v1:" + seal(text, "local:widget-last-sent-v1")
    internal fun readWidgetMessage(value: String): String {
        require(value.startsWith("widget-v1:")) { "Unprotected widget snapshot" }
        return open(value.removePrefix("widget-v1:"), "local:widget-last-sent-v1")
    }

    internal fun migrateRetryQueue(context: Context) {
        val file = java.io.File(context.filesDir, com.lanbing.smsforwarder.Constants.FAILED_MESSAGES_FILE)
        if (!file.exists()) return
        val old = file.readText()
        if (old.startsWith("bark-v3:")) return
        // Validate before replacing. A failed migration keeps the old queue intact;
        // no network operation or plaintext retry can occur through this method.
        org.json.JSONArray(old)
        val temporary = java.io.File(file.parentFile, file.name + ".tmp")
        temporary.writeText(protectRetryQueue(old))
        check(temporary.renameTo(file)) { "Cannot protect retry queue" }
    }

    fun remove(context: Context, channelId: String) {
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().remove(channelId).apply()
    }
}
