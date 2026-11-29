package com.lanbing.smsforwarder.utils

import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.security.SecureRandom
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter

/** Bark uses a UTF-8 key and a 12-character UTF-8 IV, not hex-decoded strings. */
object BarkEncryption {
    private val random = SecureRandom()
    private const val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun generateKey(): String = randomText(32)
    private fun randomText(length: Int) = buildString {
        repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) }
    }

    fun isValidKey(key: String?): Boolean = key != null && key.length == 32 && key.all { it.code in 33..126 }

    fun encrypt(payload: JSONObject, key: String): JSONObject {
        require(isValidKey(key)) { "请设置 32 位 ASCII 加密密钥" }
        // Bark validates 12 Swift Characters, then passes their UTF-8 bytes to GCM.
        // Twelve random ASCII characters would have only 72 bits of entropy. Use
        // 12 independent CJK scalars (168 random bits, 36 UTF-8 bytes) instead.
        // Use BC's lightweight API: Android's default Conscrypt only accepts 12 bytes,
        // whereas Bark's CryptoSwift supports GCM's standard variable-length IV path.
        // These scalars do not combine into multi-scalar Swift Characters.
        val iv = buildString { repeat(12) { append((0x4e00 + random.nextInt(16384)).toChar()) } }
        val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance())
        cipher.init(true, AEADParameters(KeyParameter(key.toByteArray(Charsets.UTF_8)), 128, iv.toByteArray(Charsets.UTF_8)))
        val input = payload.toString().toByteArray(Charsets.UTF_8)
        val output = ByteArray(cipher.getOutputSize(input.size))
        val count = cipher.processBytes(input, 0, input.size, output, 0)
        val encrypted = output.copyOf(count + cipher.doFinal(output, count))
        // Both BC GCM and Bark's CryptoSwift .combined append the 16-byte tag.
        return JSONObject().put("ciphertext", encrypted.toByteString().base64()).put("iv", iv)
    }
}
