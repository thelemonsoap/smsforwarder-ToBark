package com.lanbing.smsforwarder.localsend

import org.json.JSONObject
import java.net.InetAddress
import java.security.MessageDigest

/** Independent implementation of the published LocalSend v2 protocol. */
object LocalSendProtocol {
    const val PORT = 53317
    const val GROUP = "224.0.0.167"
    const val MAX_METADATA = 2 * 1024 * 1024
    const val MAX_TEXT = 64 * 1024
    const val MAX_FILES = 10_000

    fun safePath(path: String): List<String> {
        require(path.isNotBlank() && path.toByteArray().size <= 4096) { "文件路径无效" }
        require(!path.startsWith('/') && !path.contains('\\') && !path.contains(':')) { "不支持绝对路径" }
        val parts = path.split('/')
        require(parts.size <= 64 && parts.all { part ->
            part.isNotEmpty() && part != "." && part != ".." && part.toByteArray().size <= 255 &&
                part.none { it.code < 32 || it.code == 127 }
        }) { "文件路径无效" }
        return parts
    }

    fun files(json: JSONObject): List<IncomingFile> {
        require(json.length() in 1..MAX_FILES) { "文件数量超过限制" }
        val result = mutableListOf<IncomingFile>()
        val paths = hashSetOf<String>()
        var total = 0L
        json.keys().forEach { id ->
            require(id.length in 1..128 && id.none { it.code < 32 })
            val value = json.getJSONObject(id)
            require(value.optString("id", id) == id)
            val name = value.getString("fileName")
            safePath(name)
            require(paths.add(name)) { "同一次分享有重复路径" }
            val size = value.getLong("size")
            require(size >= 0 && size <= Long.MAX_VALUE - total) { "文件大小无效" }
            total += size
            val hash = value.optString("sha256").takeIf { it.isNotBlank() && it != "null" }
            require(hash == null || Regex("[a-fA-F0-9]{64}").matches(hash))
            val preview = value.optString("preview").takeIf { it != "null" && value.has("preview") && !value.isNull("preview") }
            require(preview == null || preview.toByteArray().size <= MAX_TEXT) { "文本预览过大，请作为文件发送" }
            result += IncomingFile(id, name, size, value.optString("fileType", "application/octet-stream").take(128), hash?.lowercase(), preview)
        }
        return result
    }

    /** Official short messages are complete in prepare-upload and accepted with 204. */
    fun inlineText(files: List<IncomingFile>): String? {
        val file = files.singleOrNull() ?: return null
        val text = file.preview ?: return null
        if (file.mime.substringBefore(';') != "text/plain") return null
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > 16 * 1024 || file.size > 16 * 1024) return null
        require(bytes.size.toLong() == file.size) { "文本大小不匹配" }
        require(file.sha256 == null || digest(bytes) == file.sha256) { "文本校验失败" }
        return text
    }

    fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    fun isLocal(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) return true
        val bytes = address.address
        return (bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc) ||
            (bytes.size == 4 && (bytes[0].toInt() and 255) == 100 && (bytes[1].toInt() and 0xc0) == 0x40)
    }
    fun peer(json: JSONObject, address: String, actualFingerprint: String): LocalPeer {
        require(json.optString("protocol", "https") == "https") { "仅支持 HTTPS 加密设备" }
        val port = json.optInt("port", PORT)
        require(port in 1..65535)
        require(Regex("[0-9a-fA-F]{64}").matches(actualFingerprint)) { "设备证书无效" }
        fun clean(value: String, max: Int) = value.filter { it.code >= 32 && it.code != 127 }.take(max)
        return LocalPeer(address, port, clean(json.optString("alias", "附近设备"), 80).ifBlank { "附近设备" }, actualFingerprint.lowercase(),
            clean(json.optString("deviceModel"), 100), json.optString("deviceType", "desktop").take(32))
    }
}
