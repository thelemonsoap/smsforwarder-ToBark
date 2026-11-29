package com.lanbing.smsforwarder.localsend

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.lanbing.smsforwarder.utils.BarkEncryption

data class BarkImportCandidate(
    val server: String, val deviceKey: String, val encryptionKey: String = "",
    val ambiguousKey: String = "", val warning: String? = null
) {
    fun target(): String = (server.trimEnd('/') + "/" + deviceKey + "/").also {
        require(deviceKey.isNotBlank() && deviceKey.none { ch -> ch.code < 33 || ch.code == 127 || ch.isWhitespace() || ch in "/?#%\\" })
    }
}

object BarkImportParser {
    fun parse(text: String, manual: Boolean = false): BarkImportCandidate? {
        if (text.toByteArray().size > LocalSendProtocol.MAX_TEXT || text.any { it == '\u0000' }) return null
        val lines = text.trim().removePrefix("\uFEFF").lines().map(String::trim).filter(String::isNotEmpty)
        val urls = Regex("https://[^\\s<>\"']+", RegexOption.IGNORE_CASE).findAll(text).map { it.value }.toList()
        if (urls.size != 1) return null
        val url = urls.single().toHttpUrlOrNull() ?: return null
        if (url.scheme != "https" || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null || url.query != null) return null
        val labelled = lines.any { Regex("^(?:Bark(?:地址|服务器|URL)?|地址|Address|URL|服务器|Server|Device[_ ]?Key|设备\\s*Key|加密密钥|Encryption[_ ]?Key)\\s*[:：=]", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        if (url.host != "api.day.app" && !labelled && !manual) return null
        val fieldLine = Regex("^(?:Bark(?:地址|服务器|URL)?|地址|Address|URL|服务器|Server|Device[_ ]?Key|设备\\s*Key|加密密钥|Encryption[_ ]?Key|Key)\\s*[:：=]", RegexOption.IGNORE_CASE)
        val extraLines = lines.filterNot { it == urls.single() || fieldLine.containsMatchIn(it) }
        // A bare key after a URL is ambiguous. Ask what it means instead of guessing.
        val rawKey = extraLines.singleOrNull()?.takeIf { Regex("[A-Za-z0-9_-]{8,128}").matches(it) }.orEmpty()
        if (!manual && extraLines.isNotEmpty() && rawKey.isEmpty()) return null
        fun field(pattern: String): String = lines.firstNotNullOfOrNull { line ->
            Regex("^(?:$pattern)\\s*[:：=]\\s*(.+)$", RegexOption.IGNORE_CASE).matchEntire(line)?.groupValues?.get(1)?.trim()
        }.orEmpty()
        val explicitDevice = field("设备\\s*Key|Device[_ ]?Key")
        val encryption = field("加密密钥|Encryption[_ ]?Key")
        val generic = field("Key").ifBlank { rawKey }
        val parts = url.pathSegments.filter(String::isNotEmpty)
        val isServer = lines.any { Regex("^(?:Bark服务器|服务器|Server)\\s*[:：=]", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        val device = explicitDevice.ifBlank { if (!isServer) parts.firstOrNull().orEmpty() else "" }
        if (device.any { it.isWhitespace() || it in "/?#%\\" || it.code < 33 }) return null
        val base = url.newBuilder().encodedPath("/").build().toString().trimEnd('/')
        val extraPath = parts.size > 1 || (isServer && parts.isNotEmpty()) ||
            (explicitDevice.isNotEmpty() && parts.isNotEmpty() && parts.first() != explicitDevice)
        val warning = when {
            extraPath -> "地址包含设备 Key 之后的示例标题或正文。导入将只保留服务器与设备 Key，请确认。"
            encryption.isNotEmpty() && !BarkEncryption.isValidKey(encryption) -> "收到的加密密钥格式不正确，请修正后保存。"
            else -> null
        }
        if (device.isBlank() && generic.isBlank() && !labelled) return null
        return BarkImportCandidate(base, device, encryption, generic, warning)
    }
}
