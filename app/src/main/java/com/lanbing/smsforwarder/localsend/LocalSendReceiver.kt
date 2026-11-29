package com.lanbing.smsforwarder.localsend

import android.net.Uri
import org.json.JSONObject
import java.io.Closeable
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.ScheduledFuture

internal class LocalSendReceiver(
    private val storage: LocalSendStorage,
    private val receiving: () -> Boolean,
    private val consent: () -> Boolean,
    private val trusted: (String) -> Boolean,
    private val autoTrusted: () -> Boolean,
    private val pin: () -> String?,
    private val destination: () -> Uri?,
    private val gallery: () -> Boolean,
    private val onOffer: (IncomingOffer?) -> Unit,
    private val onProgress: (TransferProgress) -> Unit,
    private val onComplete: (TransferEntry, List<SharedResult>) -> Unit
) : Closeable {
    private class Pending(val offer: IncomingOffer) {
        val ready = CountDownLatch(1)
        @Volatile var selected: Set<String>? = null
    }
    private class Session(val offer: IncomingOffer, val files: List<IncomingFile>) {
        val tokens = files.associate { it.id to (UUID.randomUUID().toString() + UUID.randomUUID().toString()) }
        val active = mutableMapOf<String, InputStream>()
        val results = linkedMapOf<String, SharedResult>()
        val total = files.sumOf { it.size }
        var completed = 0L
        var cancelled = false
        var lastEmit = 0L
        val started = System.currentTimeMillis()
        var expiryTask: ScheduledFuture<*>? = null
    }
    private val lock = Any()
    private var pending: Pending? = null
    private var session: Session? = null
    private val expiry = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "localsend-expiry").apply { isDaemon = true } }
    private val pinAttempts = linkedMapOf<String, Pair<Long, Int>>()

    fun accept(ids: Set<String>) { synchronized(lock) { pending?.let { it.selected = ids; it.ready.countDown() } } }
    fun reject() { synchronized(lock) { pending?.ready?.countDown() } }

    fun prepare(request: LocalHttpRequest): LocalHttpResponse {
        if (!receiving() || !consent()) throw LocalHttpError(403, "接收未开启")
        if (request.fingerprint.isEmpty()) throw LocalHttpError(403, "发送设备需要提供证书")
        checkPin(request)
        val json = request.json()
        val peer = try { LocalSendProtocol.peer(json.getJSONObject("info"), request.remote, request.fingerprint).copy(trusted = trusted(request.fingerprint)) }
        catch (_: Exception) { throw LocalHttpError(400, "设备信息无效") }
        val files = try { LocalSendProtocol.files(json.getJSONObject("files")) } catch (_: Exception) { throw LocalHttpError(400, "文件列表或路径无效") }
        val message = try { LocalSendProtocol.inlineText(files) } catch (_: Exception) { throw LocalHttpError(400, "文本校验失败") }
        val offer = IncomingOffer(UUID.randomUUID().toString(), peer, files, message)
        val wait = Pending(offer)
        synchronized(lock) {
            if (pending != null || session != null) throw LocalHttpError(409, "正在处理其他分享")
            pending = wait
        }
        try {
            onOffer(offer)
            if (peer.trusted && autoTrusted() && message == null) {
                wait.selected = files.map { it.id }.toSet(); wait.ready.countDown()
            }
            if (!wait.ready.await(120, TimeUnit.SECONDS)) throw LocalHttpError(403, "接收确认已超时")
            val selection = wait.selected ?: throw LocalHttpError(403, "接收方已拒绝")
            if (!consent() || !receiving()) throw LocalHttpError(403, "接收已停止")
            if (message != null) {
                if (selection.isEmpty()) throw LocalHttpError(403, "接收方已拒绝")
                val result = SharedResult(name = "文本消息", mime = "text/plain", size = message.toByteArray().size.toLong(), text = message)
                onComplete(TransferEntry(incoming = true, peer = peer.alias, names = listOf("文本消息"), bytes = result.size, status = "已完成"), listOf(result))
                return LocalHttpResponse(204)
            }
            val accepted = files.filter { it.id in selection }
            if (accepted.isEmpty()) throw LocalHttpError(403, "未选择接收文件")
            val total = accepted.sumOf { it.size }
            if (total > storage.availableBytes() - 8L * 1024 * 1024) throw LocalHttpError(507, "接收设备空间不足")
            val created = Session(offer, accepted)
            synchronized(lock) { session = created }
            onProgress(progress(created, "准备接收"))
            scheduleExpiry(created)
            val tokens = JSONObject().apply { created.tokens.forEach { (id, token) -> put(id, token) } }
            return LocalHttpResponse(200, JSONObject().put("sessionId", offer.id).put("files", tokens).toString())
        } finally {
            synchronized(lock) { if (pending === wait) pending = null }
            onOffer(null)
        }
    }
    private fun checkPin(request: LocalHttpRequest) {
        val expected = pin() ?: return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val old = pinAttempts[request.remote]?.takeIf { now - it.first < 60_000 } ?: (now to 0)
            if (old.second >= 6) throw LocalHttpError(429, "尝试次数过多，请稍后再试")
            if (!MessageDigest.isEqual(expected.toByteArray(), request.query["pin"].orEmpty().toByteArray())) {
                if (pinAttempts.size >= 128) pinAttempts.remove(pinAttempts.keys.first())
                pinAttempts[request.remote] = old.first to (old.second + 1)
                throw LocalHttpError(401, "需要接收端 PIN")
            }
        }
    }
    fun upload(request: LocalHttpRequest): LocalHttpResponse {
        val current = synchronized(lock) { session } ?: throw LocalHttpError(403, "分享会话已结束")
        authenticate(current, request)
        val id = request.query["fileId"] ?: throw LocalHttpError(400, "缺少文件标识")
        val file = current.files.find { it.id == id } ?: throw LocalHttpError(403, "文件未被接受")
        val token = current.tokens[id].orEmpty()
        if (!MessageDigest.isEqual(token.toByteArray(), request.query["token"].orEmpty().toByteArray())) throw LocalHttpError(403, "文件凭据无效")
        if (request.contentLength != null && request.contentLength != file.size) throw LocalHttpError(400, "文件大小不匹配")
        synchronized(lock) {
            if (current.cancelled || id in current.active || id in current.results) throw LocalHttpError(409, "文件正在接收或已完成")
            current.active[id] = request.body
            current.expiryTask?.cancel(false)
        }
        var part: java.io.File? = null
        try {
            val temporary = storage.temporary(current.offer.id, file.name)
            part = temporary
            val hash = MessageDigest.getInstance("SHA-256")
            var remaining = file.size
            temporary.outputStream().buffered(64 * 1024).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (remaining > 0) {
                    if (current.cancelled || !consent()) throw LocalHttpError(403, "分享已停止")
                    val n = request.body.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (n < 0) throw LocalHttpError(400, "文件未完整收到")
                    output.write(buffer, 0, n); hash.update(buffer, 0, n); remaining -= n
                    var update: TransferProgress? = null
                    synchronized(lock) {
                        current.completed += n
                        val now = System.currentTimeMillis()
                        if (now - current.lastEmit >= 120) { current.lastEmit = now; update = progress(current, "正在接收", file.name) }
                    }
                    update?.let(onProgress)
                }
                if (request.body.read() != -1) throw LocalHttpError(400, "收到内容超出声明大小")
            }
            val actualHash = hash.digest().joinToString("") { "%02x".format(it) }
            if (file.sha256 != null && file.sha256 != actualHash) throw LocalHttpError(422, "文件校验不一致")
            if (current.cancelled || !consent()) throw LocalHttpError(403, "分享已停止")
            onProgress(progress(current, "正在保存", file.name))
            val result = storage.finish(temporary, file, destination(), gallery())
            var finished = false
            synchronized(lock) {
                current.results[id] = result
                current.active.remove(id)
                finished = current.results.size == current.files.size && !current.cancelled
                if (finished && session === current) { session = null; current.expiryTask?.cancel(false) }
            }
            if (finished) {
                val results = synchronized(lock) { current.results.values.toList() }
                onProgress(progress(current, "接收完成").copy(finished = true))
                onComplete(TransferEntry(incoming = true, peer = current.offer.peer.alias,
                    names = current.files.map { it.name }, bytes = current.total, status = "已完成", results = results), results)
            } else scheduleExpiry(current)
            return LocalHttpResponse()
        } catch (error: Exception) {
            // Keep this connection open long enough to return the protocol error.
            synchronized(lock) { current.active.remove(id) }
            abort(current, if (error is LocalHttpError && error.status == 422) "文件校验失败，未保存损坏文件" else "接收中断，已完成的文件保留")
            if (error is LocalHttpError) throw error
            throw LocalHttpError(500, "接收或保存失败").apply { initCause(error) }
        } finally {
            part?.delete()
            synchronized(lock) { current.active.remove(id) }
        }
    }
    private fun authenticate(current: Session, request: LocalHttpRequest) {
        if (current.cancelled || request.query["sessionId"] != current.offer.id ||
            request.remote != current.offer.peer.address || request.fingerprint != current.offer.peer.fingerprint) {
            throw LocalHttpError(403, "分享凭据无效")
        }
    }
    fun cancel(request: LocalHttpRequest): LocalHttpResponse {
        val current = synchronized(lock) { session } ?: return LocalHttpResponse()
        authenticate(current, request)
        abort(current, "对方已取消传输")
        return LocalHttpResponse()
    }
    fun cancelByUser() {
        reject()
        synchronized(lock) { session }?.let { abort(it, "已取消接收") }
    }
    private fun progress(current: Session, state: String, name: String = "") = TransferProgress(
        current.offer.id, true, current.offer.peer.alias, current.total, current.completed, name, state, started = current.started)
    private fun scheduleExpiry(current: Session) {
        synchronized(lock) {
            current.expiryTask?.cancel(false)
            if (session !== current || current.cancelled || current.active.isNotEmpty()) return
            current.expiryTask = expiry.schedule({
                val idle = synchronized(lock) { session === current && current.active.isEmpty() && !current.cancelled }
                if (idle) abort(current, "等待文件超时，分享已结束")
            }, 130, TimeUnit.SECONDS)
        }
    }
    private fun abort(current: Session, reason: String) {
        val streams: List<InputStream>
        val results: List<SharedResult>
        synchronized(lock) {
            if (current.cancelled) return
            current.cancelled = true
            current.expiryTask?.cancel(false)
            streams = current.active.values.toList()
            results = current.results.values.toList()
            if (session === current) session = null
        }
        streams.forEach { runCatching { it.close() } }
        onProgress(progress(current, "接收结束").copy(finished = true, error = reason))
        onComplete(TransferEntry(incoming = true, peer = current.offer.peer.alias, names = current.files.map { it.name },
            bytes = results.sumOf { it.size }, status = reason, results = results), results)
    }
    override fun close() { cancelByUser(); expiry.shutdownNow() }
}
