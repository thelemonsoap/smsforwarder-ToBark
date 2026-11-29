package com.lanbing.smsforwarder.localsend

import org.json.JSONObject
import java.io.*
import java.net.InetAddress
import java.net.Socket
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

class LocalHttpError(val status: Int, message: String) : IOException(message)
data class LocalHttpResponse(val status: Int = 200, val body: String = "")

class LocalHttpRequest(
    val method: String, val path: String, val query: Map<String, String>,
    val remote: String, val fingerprint: String, val body: InputStream,
    val contentLength: Long?
) {
    fun json(): JSONObject {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var count = 0
        while (true) {
            val size = body.read(buffer)
            if (size < 0) break
            count += size
            if (count > LocalSendProtocol.MAX_METADATA) throw LocalHttpError(413, "分享信息过大")
            output.write(buffer, 0, size)
        }
        return try { JSONObject(output.toString("UTF-8")) }
        catch (_: Exception) { throw LocalHttpError(400, "分享信息无效") }
    }
}

/** One bounded HTTP/1.1 request per TLS connection; no global server or Web UI. */
class LocalSendHttpServer(
    context: SSLContext, requestedPort: Int = LocalSendProtocol.PORT,
    private val onRequest: (LocalHttpRequest) -> LocalHttpResponse,
    private val allowAddress: (InetAddress) -> Boolean = LocalSendProtocol::isLocal,
    allowedProtocols: List<String> = listOf("TLSv1.3", "TLSv1.2")
) : Closeable {
    private val executor = ThreadPoolExecutor(2, 8, 30, TimeUnit.SECONDS,
        ArrayBlockingQueue(16), { task -> Thread(task, "localsend-http").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy())
    private val listener: SSLServerSocket
    val port: Int get() = listener.localPort
    @Volatile private var closed = false
    private val sockets = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Socket, Boolean>())
    init {
        var created: SSLServerSocket? = null
        if (requestedPort == 0) created = context.serverSocketFactory.createServerSocket(0) as SSLServerSocket
        else for (candidate in requestedPort until (requestedPort + 10).coerceAtMost(65536)) {
            try { created = context.serverSocketFactory.createServerSocket(candidate) as SSLServerSocket; break }
            catch (_: java.net.BindException) { }
        }
        listener = created ?: throw IOException("局域网端口被占用")
        listener.enabledProtocols = listener.supportedProtocols.filter { it in allowedProtocols && it in listOf("TLSv1.2", "TLSv1.3") }.toTypedArray()
        // The identity is a signing key. TLS 1.2 ECDHE and TLS 1.3 authenticate by signature;
        // legacy static-RSA suites would instead need private-key decryption authorization.
        listener.enabledCipherSuites = LocalSendTls.signingCipherSuites(listener.enabledCipherSuites)
        listener.wantClientAuth = true
    }
    fun start() {
        Thread({
            while (!closed) {
                val socket = try { listener.accept() as SSLSocket } catch (_: IOException) { break }
                if (!allowAddress(socket.inetAddress)) { socket.close(); continue }
                sockets += socket
                try { executor.execute { try { handle(socket) } finally { sockets.remove(socket) } } }
                catch (_: java.util.concurrent.RejectedExecutionException) { sockets.remove(socket); socket.close() }
            }
        }, "localsend-accept").apply { isDaemon = true; start() }
    }
    private fun handle(socket: SSLSocket) {
        socket.use {
            var output: OutputStream? = null
            try {
                socket.soTimeout = 60_000
                socket.startHandshake()
                val cert = try { socket.session.peerCertificates.firstOrNull() as? X509Certificate } catch (_: Exception) { null }
                val fingerprint = cert?.let { LocalSendProtocol.digest(it.encoded) }.orEmpty()
                val input = BufferedInputStream(socket.inputStream, 32 * 1024)
                output = BufferedOutputStream(socket.outputStream)
                val first = line(input, 4096)
                val pieces = first.split(' ')
                if (pieces.size != 3 || pieces[2] !in listOf("HTTP/1.1", "HTTP/1.0") || !pieces[1].startsWith('/')) throw LocalHttpError(400, "请求无效")
                val headers = linkedMapOf<String, String>()
                var headerBytes = first.length
                while (true) {
                    val header = line(input, 4096)
                    if (header.isEmpty()) break
                    headerBytes += header.length
                    if (headerBytes > 16384) throw LocalHttpError(431, "请求头过大")
                    val colon = header.indexOf(':')
                    if (colon <= 0) throw LocalHttpError(400, "请求头无效")
                    val key = header.substring(0, colon).lowercase(Locale.ROOT)
                    if (headers.containsKey(key)) throw LocalHttpError(400, "重复请求头")
                    headers[key] = header.substring(colon + 1).trim()
                }
                val length = headers["content-length"]?.toLongOrNull()
                if (headers.containsKey("content-length") && (length == null || length < 0)) throw LocalHttpError(400, "大小无效")
                val chunked = headers["transfer-encoding"]?.lowercase(Locale.ROOT)
                if (chunked != null && (chunked != "chunked" || length != null)) throw LocalHttpError(400, "传输格式无效")
                val body = when {
                    chunked != null -> ChunkedBody(input)
                    length != null -> FixedBody(input, length)
                    pieces[0] == "GET" -> ByteArrayInputStream(ByteArray(0))
                    else -> throw LocalHttpError(411, "缺少内容大小")
                }
                if (headers["expect"]?.equals("100-continue", true) == true) {
                    output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); output.flush()
                }
                val path = pieces[1].substringBefore('?')
                val query = linkedMapOf<String, String>()
                pieces[1].substringAfter('?', "").split('&').filter(String::isNotEmpty).forEach { entry ->
                    val key = java.net.URLDecoder.decode(entry.substringBefore('='), "UTF-8")
                    val value = java.net.URLDecoder.decode(entry.substringAfter('=', ""), "UTF-8")
                    if (query.put(key, value) != null) throw LocalHttpError(400, "重复参数")
                }
                val response = onRequest(LocalHttpRequest(pieces[0], path, query, socket.inetAddress.hostAddress!!, fingerprint, body, length))
                respond(output, response)
            } catch (error: LocalHttpError) {
                output?.let { runCatching { respond(it, LocalHttpResponse(error.status, JSONObject().put("message", error.message).toString())) } }
            } catch (_: Exception) {
                // Never echo URLs, PINs, tokens, received text or platform exception details.
                output?.let { runCatching { respond(it, LocalHttpResponse(400, "{\"message\":\"连接或数据无效\"}")) } }
            }
        }
    }
    private fun respond(output: OutputStream, response: LocalHttpResponse) {
        val bytes = if (response.status == 204) ByteArray(0) else response.body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 ${response.status} ${if (response.status in 200..299) "OK" else "Error"}\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n"
        output.write(header.toByteArray(Charsets.US_ASCII)); output.write(bytes); output.flush()
    }
    override fun close() { closed = true; runCatching { listener.close() }; sockets.forEach { runCatching { it.close() } }; sockets.clear(); executor.shutdownNow() }
    companion object {
        internal fun line(input: InputStream, max: Int): String {
            val out = ByteArrayOutputStream()
            while (out.size() <= max) {
                val b = input.read()
                if (b < 0) throw EOFException()
                if (b == 10) {
                    val value = out.toByteArray()
                    if (value.isEmpty() || value.last() != 13.toByte()) throw LocalHttpError(400, "换行无效")
                    return String(value, 0, value.size - 1, Charsets.ISO_8859_1)
                }
                out.write(b)
            }
            throw LocalHttpError(431, "请求行过长")
        }
    }
    internal class FixedBody(private val source: InputStream, private var remaining: Long) : InputStream() {
        override fun close() = source.close()
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining == 0L) return -1
            val n = source.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (n < 0) throw EOFException("Incomplete body")
            remaining -= n
            return n
        }
    }
    internal class ChunkedBody(private val source: InputStream) : InputStream() {
        override fun close() = source.close()
        private var remaining = 0L
        private var needDelimiter = false
        private var done = false
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (done) return -1
            if (remaining == 0L) {
                if (needDelimiter && line(source, 2).isNotEmpty()) throw LocalHttpError(400, "分块格式无效")
                remaining = line(source, 128).substringBefore(';').trim().toLongOrNull(16) ?: throw LocalHttpError(400, "分块大小无效")
                if (remaining < 0) throw LocalHttpError(400, "分块大小无效")
                if (remaining == 0L) {
                    var trailer = 0
                    while (true) { val value = line(source, 1024); trailer += value.length; if (trailer > 4096) throw LocalHttpError(400, "附加信息过大"); if (value.isEmpty()) break }
                    done = true; return -1
                }
                needDelimiter = true
            }
            val n = source.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (n < 0) throw EOFException("Incomplete chunk")
            remaining -= n
            return n
        }
    }
}
