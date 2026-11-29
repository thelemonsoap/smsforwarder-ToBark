package com.lanbing.smsforwarder.localsend

import android.net.Uri
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress

/** Connection metadata only: never contains a PIN, Bark address, encryption key or file content. */
data class LocalSendConnection(val address: String, val port: Int, val fingerprint: String? = null, val alias: String = "")

object LocalSendConnectCode {
    fun encode(address: String, port: Int, fingerprint: String, alias: String): String {
        val local = localAddress(address)
        require(port in 1..65535 && Regex("[a-fA-F0-9]{64}").matches(fingerprint))
        return Uri.Builder().scheme("localsend").authority("connect")
            .appendQueryParameter("v", "1").appendQueryParameter("ip", local)
            .appendQueryParameter("port", port.toString()).appendQueryParameter("fingerprint", fingerprint.lowercase())
            .appendQueryParameter("alias", alias.filter { it.code >= 32 && it.code != 127 }.take(64)).build().toString()
    }

    fun parse(value: String): LocalSendConnection {
        val text = value.trim()
        require(text.length in 1..2048 && text.none { it.code < 32 }) { "不是有效的设备连接码" }
        if (text.startsWith("localsend://", true)) {
            val uri = Uri.parse(text)
            require(uri.authority == "connect" && uri.path.orEmpty() in listOf("", "/") && uri.fragment == null)
            val keys = uri.queryParameterNames
            require(keys.containsAll(setOf("v", "ip", "port", "fingerprint")) && keys.all { it in setOf("v", "ip", "port", "fingerprint", "alias") })
            require(keys.all { uri.getQueryParameters(it).size == 1 } && uri.getQueryParameter("v") == "1")
            val port = uri.getQueryParameter("port")?.toIntOrNull() ?: error("端口无效")
            val fingerprint = uri.getQueryParameter("fingerprint").orEmpty()
            require(port in 1..65535 && Regex("[a-fA-F0-9]{64}").matches(fingerprint))
            return LocalSendConnection(localAddress(uri.getQueryParameter("ip").orEmpty()), port, fingerprint.lowercase(),
                uri.getQueryParameter("alias").orEmpty().filter { it.code >= 32 && it.code != 127 }.take(64))
        }
        // Plain HTTPS LAN device addresses are also accepted. HTTP web-share/download QR codes
        // have a different purpose and must not silently downgrade the transfer connection.
        val url = text.toHttpUrlOrNull() ?: error("不是设备接收码")
        // Upstream's encrypted web-receive QR may include ?pin=. Use only its address;
        // never store or auto-submit the QR's PIN. Normal send-time PIN confirmation remains.
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
            url.fragment == null && url.pathSegments.all { it.isEmpty() })
        require(url.query == null || (url.queryParameterNames == setOf("pin") && url.queryParameterValues("pin").size == 1 &&
            url.queryParameter("pin").orEmpty().matches(Regex("[0-9]{4,16}"))))
        val authority = text.substringAfter("://").substringBefore('/')
        val explicitPort = if (authority.startsWith('[')) authority.substringAfter(']', "").startsWith(':') else authority.contains(':')
        return LocalSendConnection(localAddress(url.host), if (explicitPort) url.port else LocalSendProtocol.PORT)
    }

    internal fun localAddress(value: String): String {
        val input = value.removePrefix("[").removeSuffix("]")
        require(input.length in 1..128)
        val address = if (':' in input) {
            require(Regex("[0-9a-fA-F:.]+").matches(input))
            InetAddress.getByName(input) // Numeric IPv6 only; never resolves a QR-provided hostname.
        } else {
            val parts = input.split('.')
            require(parts.size == 4 && parts.all { Regex("[0-9]{1,3}").matches(it) && it.toInt() in 0..255 })
            InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray())
        }
        require(LocalSendProtocol.isLocal(address) && !address.isAnyLocalAddress && !address.isMulticastAddress)
        return address.hostAddress.orEmpty()
    }
}
