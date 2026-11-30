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
    private const val activationPrefs = "bark_import_activation_v1"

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

    @Synchronized fun read(context: Context, channelId: String, includePending: Boolean = false): String? {
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        if (!includePending && isPending(context, channelId)) return null
        val value = prefs.getString(channelId, null) ?: return null
        return try {
            open(value, "channel:$channelId").takeIf(BarkEncryption::isValidKey)
        } catch (_: Exception) {
            // Missing/invalidated key is treated as unconfigured. Sending must fail closed.
            null
        }
    }

    @Synchronized fun save(context: Context, channelId: String, key: String, activate: Boolean = true) {
        require(BarkEncryption.isValidKey(key))
        val encrypted = seal(key, "channel:$channelId")
        if (!activate) check(context.getSharedPreferences(activationPrefs, Context.MODE_PRIVATE).edit().putBoolean(channelId, true).commit())
        check(context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
            .putString(channelId, encrypted).commit())
        if (activate) check(context.getSharedPreferences(activationPrefs, Context.MODE_PRIVATE).edit().remove(channelId).commit())
    }

    fun isPending(context: Context, channelId: String): Boolean = context.getSharedPreferences(activationPrefs, Context.MODE_PRIVATE).getBoolean(channelId, false)
    fun shouldEncrypt(context: Context, channel: com.lanbing.smsforwarder.Channel): Boolean {
        if (channel.barkEncryptionEnabled || isPending(context, channel.id)) return true
        // A queued job must not keep an old plaintext choice after encryption is enabled,
        // the target changes, or the channel is deleted.
        val current = ChannelLoader.loadChannels(context.getSharedPreferences(com.lanbing.smsforwarder.Constants.PREFS_NAME, Context.MODE_PRIVATE))
            .find { it.id == channel.id } ?: return true
        return current.barkEncryptionEnabled || current.type != channel.type || current.target != channel.target
    }
    @Synchronized fun activate(context: Context, channelId: String) {
        check(context.getSharedPreferences(activationPrefs, Context.MODE_PRIVATE).edit().remove(channelId).commit())
    }
    @Synchronized fun markPending(context: Context, channelId: String) {
        check(context.getSharedPreferences(activationPrefs, Context.MODE_PRIVATE).edit().putBoolean(channelId, true).commit())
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
    internal fun protectHotspotPassword(text: String): String = "hotspot-v1:" + seal(text, "local:hotspot-password-v1")
    internal fun readHotspotPassword(value: String): String {
        require(value.startsWith("hotspot-v1:")) { "Unprotected hotspot password" }
        return open(value.removePrefix("hotspot-v1:"), "local:hotspot-password-v1")
    }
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
        context.getSharedPreferences(activationPrefs, Context.MODE_PRIVATE).edit().remove(channelId).apply()
    }
}
