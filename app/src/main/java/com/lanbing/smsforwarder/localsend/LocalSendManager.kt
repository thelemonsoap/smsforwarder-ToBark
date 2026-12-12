package com.lanbing.smsforwarder.localsend

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import androidx.core.content.ContextCompat
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.utils.DeviceNameSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.ForwardingSource
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.*
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class LocalSendManager internal constructor(
    private val context: Context,
    private val identityProvider: () -> LocalSendTls.Identity = LocalSendTls::identity
) {
    private val prefs = context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE)
    private val devicePrefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    private val stateLock = Any()
    private val _state = MutableStateFlow(LocalSendState(alias = DeviceNameSettings.read(context),
        destination = if (prefs.getString("destination", null) == null) "应用内接收文件夹" else prefs.getString("destination_name", "已授权的文件夹").orEmpty(),
        destinationConfigured = prefs.getBoolean("destination_configured", prefs.contains("destination")),
        gallery = prefs.getBoolean("gallery", true), autoTrusted = prefs.getBoolean("auto_trusted", false), pinEnabled = prefs.getBoolean("pin_enabled", false),
        hiddenReceivedUris = prefs.getStringSet("received_hidden", emptySet()).orEmpty().toSet(),
        deletedReceivedUris = prefs.getStringSet("received_deleted", emptySet()).orEmpty().toSet(),
        trustedDevices = prefs.all.filterKeys { it.startsWith("trusted_") }.mapKeys { it.key.removePrefix("trusted_") }.mapValues { it.value.toString() } ))
    val state = _state.asStateFlow()
    val storage = LocalSendStorage(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> error("局域网操作未完成，请重试") })
    private var identity: LocalSendTls.Identity? = null
    private var server: LocalSendHttpServer? = null
    private var receiver: LocalSendReceiver? = null
    private var multicast: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var discoveryJob: Job? = null
    private val refreshing = java.util.concurrent.atomic.AtomicBoolean(false)
    private val probing = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val outgoingCalls = java.util.Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())
    private var outgoingJob: Job? = null
    @Volatile private var cancelled = false
    @Volatile private var screenVisible = false
    private var retryItems: List<ShareItem> = emptyList()
    private var retryPeer: LocalPeer? = null
    private var pinPeers: List<LocalPeer> = emptyList()
    private var pinItems: List<ShareItem> = emptyList()
    private val pins = mutableMapOf<String, String>()

    private val nameListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == DeviceNameSettings.KEY) {
            patch { it.copy(alias = DeviceNameSettings.read(context)) }
            announce()
        }
    }
    init { loadHistory(); devicePrefs.registerOnSharedPreferenceChangeListener(nameListener) }

    private fun patch(change: (LocalSendState) -> LocalSendState) = synchronized(stateLock) { _state.value = change(_state.value) }
    private fun error(message: String?) { patch { it.copy(error = message, busy = false) } }
    fun clearError() = error(null)
    fun showError(message: String) = error(message)
    fun consumePreferredPeer(id: String) { patch { if (it.preferredPeerId == id) it.copy(preferredPeerId = null) else it } }
    private fun consent() = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).getBoolean(Constants.PREF_PRIVACY_AGREED, false)
    private fun trusted(fingerprint: String) = prefs.contains("trusted_$fingerprint")
    fun pinValue(): String = prefs.getString("pin", null) ?: (100000 + java.security.SecureRandom().nextInt(900000)).toString().also { prefs.edit().putString("pin", it).apply() }
    fun trust(peer: LocalPeer, value: Boolean = true) {
        prefs.edit().apply { if (value) putString("trusted_${peer.fingerprint}", peer.alias) else remove("trusted_${peer.fingerprint}") }.apply()
        patch { s -> s.copy(peers = s.peers.map { if (it.fingerprint == peer.fingerprint) it.copy(trusted = value) else it },
            trustedDevices = if (value) s.trustedDevices + (peer.fingerprint to peer.alias) else s.trustedDevices - peer.fingerprint) }
    }
    fun forget(fingerprint: String) = trust(LocalPeer("", alias = "", fingerprint = fingerprint), false)
    fun setAlias(alias: String) { val name = DeviceNameSettings.save(context, alias) ?: return; patch { it.copy(alias = name) } }
    fun setGallery(value: Boolean) { prefs.edit().putBoolean("gallery", value).apply(); patch { it.copy(gallery = value) } }
    fun setAutoTrusted(value: Boolean) { prefs.edit().putBoolean("auto_trusted", value).apply(); patch { it.copy(autoTrusted = value) } }
    fun setPinEnabled(value: Boolean) { if (value) pinValue(); prefs.edit().putBoolean("pin_enabled", value).apply(); patch { it.copy(pinEnabled = value) } }
    /** A null URI is an explicit choice of the private inbox, never a cancelled picker. */
    @Synchronized fun setDestination(uri: Uri?) {
        val firstChoice = !_state.value.destinationConfigured
        val name = if (uri == null) "应用内接收文件夹" else {
            // isTreeUri() was only made public in API24; use the same tree-URI shape on API23.
            require(uri.scheme == "content" && uri.pathSegments.size >= 2 && uri.pathSegments[0] == "tree") { "请选择系统文件夹" }
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            runCatching {
                val document = android.provider.DocumentsContract.buildDocumentUriUsingTree(uri, android.provider.DocumentsContract.getTreeDocumentId(uri))
                context.contentResolver.query(document, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0)?.filter { it.code >= 32 && it.code != 127 }?.take(96)?.takeIf(String::isNotBlank) else null
                }
            }.getOrNull() ?: "已选择的文件夹"
        }
        check(prefs.edit().apply {
            if (uri == null) remove("destination") else putString("destination", uri.toString())
            putString("destination_name", name).putBoolean("destination_configured", true)
            // The first destination choice applies to all files. The setup UI explains that
            // gallery saving can be re-enabled later; existing users' gallery choice is kept.
            if (firstChoice) putBoolean("gallery", false)
        }.commit()) { "无法保存目录设置" }
        patch { it.copy(destination = name, destinationConfigured = true, gallery = if (firstChoice) false else it.gallery,
            error = if (it.error == "请先选择文件保存目录") null else it.error) }
    }
    private fun destination(): Uri? = prefs.getString("destination", null)?.let(Uri::parse)
    internal fun receivedDirectory(): Uri? = destination()

    fun visible(value: Boolean) {
        screenVisible = value
        if (value) activate() else if (!_state.value.receiving && outgoingJob?.isActive != true) stopNetwork()
    }
    fun activate() { scope.launch { try { startBlocking() }
        catch (e: LocalSendTls.IdentityUnavailable) { error(e.message) }
        catch (_: Exception) { error("无法启动局域网分享，请检查系统密钥库和端口") } } }
    @Synchronized internal fun startBlocking() {
        check(consent()) { "需要同意隐私政策" }
        if (server != null) return
        val ownIdentity = identity ?: identityProvider().also { identity = it }
        val incoming = LocalSendReceiver(storage, { _state.value.receiving }, ::consent, ::trusted,
            { _state.value.autoTrusted && _state.value.destinationConfigured }, { if (_state.value.pinEnabled) pinValue() else null }, ::destination,
            { _state.value.gallery }, { offer -> patch { it.copy(incoming = offer) } },
            { progress -> patch { it.copy(progress = progress) } },
            { entry, results -> patch { it.copy(results = results, history = (listOf(entry) + it.history).take(50)) }; saveHistory() })
        receiver = incoming
        val created = LocalSendHttpServer(LocalSendTls.serverContext(ownIdentity), allowedProtocols = ownIdentity.protocols, onRequest = { request ->
            if (!consent()) throw LocalHttpError(403, "分享已停止")
            when {
                request.path == "/api/localsend/v2/info" && request.method == "GET" -> LocalHttpResponse(200, info().toString())
                request.path == "/api/localsend/v2/register" && request.method == "POST" -> {
                    val other = request.json()
                    if (request.fingerprint.isNotEmpty()) runCatching {
                        addPeer(LocalSendProtocol.peer(other, request.remote, request.fingerprint))
                    }
                    LocalHttpResponse(200, info().toString())
                }
                request.path == "/api/localsend/v2/prepare-upload" && request.method == "POST" -> {
                    if (outgoingJob?.isActive == true || _state.value.outboundPinRequired != null) throw LocalHttpError(409, "正在发送其他内容")
                    incoming.prepare(request)
                }
                request.path == "/api/localsend/v2/upload" && request.method == "POST" -> incoming.upload(request)
                request.path == "/api/localsend/v2/cancel" && request.method == "POST" -> incoming.cancel(request)
                else -> throw LocalHttpError(404, "不支持此接口")
            }
        })
        server = created
        patch { it.copy(running = true, port = created.port, fingerprint = ownIdentity.fingerprint,
            addresses = localInterfaces().flatMap { net -> net.inetAddresses.toList().filterIsInstance<Inet4Address>().map { address -> address.hostAddress.orEmpty() } }.filter { address -> address.isNotBlank() }, error = null) }
        created.start()
        startDiscovery()
        announce()
    }
    private fun info() = JSONObject().put("alias", _state.value.alias).put("version", "2.2")
        .put("deviceModel", android.os.Build.MODEL ?: "Android").put("deviceType", "mobile")
        .put("fingerprint", identity?.fingerprint.orEmpty()).put("port", server?.port ?: LocalSendProtocol.PORT)
        .put("protocol", "https").put("download", false)
    private fun localInterfaces(): List<NetworkInterface> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { net -> net.isUp && !net.isLoopback && net.inetAddresses.toList().any { it is Inet4Address && it.isSiteLocalAddress } }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("wifi")) 0 else if (it.name.startsWith("en") || it.name.startsWith("eth")) 1 else 2 }
    }.getOrDefault(emptyList())
    private fun startDiscovery() {
        try {
            val socket = MulticastSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(LocalSendProtocol.PORT)); timeToLive = 1 }
            multicast = socket
            val group = InetSocketAddress(InetAddress.getByName(LocalSendProtocol.GROUP), LocalSendProtocol.PORT)
            localInterfaces().forEach { net -> runCatching { socket.joinGroup(group, net) } }
            try { val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager; multicastLock = wifi?.createMulticastLock("smsforwarder.localsend").apply { this?.setReferenceCounted(false); this?.acquire() } } catch (_: Exception) { }
            scope.launch {
                val buffer = ByteArray(8192)
                while (multicast === socket && !socket.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try { socket.receive(packet) }
                    catch (e: Exception) {
                        if (!socket.isClosed) patch { it.copy(discoveryMessage = "局域网发现被系统或网络阻止，请检查网络权限、VPN 或使用扫码连接") }
                        break
                    }
                    try {
                        if (!LocalSendProtocol.isLocal(packet.address)) continue
                        val json = JSONObject(String(packet.data, packet.offset, packet.length, Charsets.UTF_8))
                        val fingerprint = json.optString("fingerprint").lowercase()
                        if (fingerprint == identity?.fingerprint || !Regex("[a-f0-9]{64}").matches(fingerprint) || json.optString("protocol") != "https") continue
                        val port = json.optInt("port", LocalSendProtocol.PORT)
                        if (port !in 1..65535) continue
                        probe(packet.address.hostAddress!!, port, fingerprint, false)
                    } catch (_: Exception) { /* Ignore malformed discovery packets. */ }
                }
                synchronized(this@LocalSendManager) {
                    if (multicast === socket) {
                        socket.close(); multicast = null
                        runCatching { multicastLock?.release() }; multicastLock = null
                    }
                }
            }
            discoveryJob?.cancel()
            discoveryJob = scope.launch {
                while (multicast === socket && !socket.isClosed) {
                    delay(30_000)
                    if (multicast === socket && !socket.isClosed) announce()
                }
            }
        } catch (_: Exception) {
            multicast?.close(); multicast = null
            runCatching { multicastLock?.release() }; multicastLock = null
            error("自动发现不可用，仍可通过扫码或手动地址连接")
        }
    }
    fun refresh() {
        if (!refreshing.compareAndSet(false, true)) return
        patch { it.copy(error = null) }
        scope.launch {
            try {
                startBlocking()
                val socket = multicast
                if (socket == null) startDiscovery() else {
                    val group = InetSocketAddress(InetAddress.getByName(LocalSendProtocol.GROUP), LocalSendProtocol.PORT)
                    localInterfaces().forEach { net -> runCatching { socket.joinGroup(group, net) } }
                }
                patch { s -> s.copy(peers = s.peers.filter { System.currentTimeMillis() - it.lastSeen < 120_000 },
                    addresses = localInterfaces().flatMap { net -> net.inetAddresses.toList().filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress } }, error = null) }
                announce()
            } catch (e: LocalSendTls.IdentityUnavailable) { error(e.message) }
            catch (_: Exception) { error("无法刷新附近设备，请检查网络连接") }
            finally { refreshing.set(false) }
        }
    }
    private fun announce() {
        scope.launch {
            val socket = multicast ?: return@launch
            val data = info().put("announce", true).toString().toByteArray()
            localInterfaces().forEach { net -> runCatching {
                synchronized(socket) {
                    socket.networkInterface = net
                    socket.send(DatagramPacket(data, data.size, InetAddress.getByName(LocalSendProtocol.GROUP), LocalSendProtocol.PORT))
                }
            } }
        }
    }
    fun manual(address: String) {
        scope.launch {
            try {
                startBlocking()
                val normalized = if (address.startsWith("https://")) address else "https://$address"
                val url = normalized.toHttpUrlOrNull() ?: throw IllegalArgumentException()
                require(url.scheme == "https" && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null && url.pathSegments.all { it.isEmpty() })
                val resolved = InetAddress.getAllByName(url.host).firstOrNull(LocalSendProtocol::isLocal) ?: throw IllegalArgumentException()
                val authority = normalized.substringAfter("://").substringBefore('/')
                val explicitPort = if (authority.startsWith('[')) authority.substringAfter(']', "").startsWith(':') else authority.contains(':')
                probe(resolved.hostAddress!!, if (explicitPort) url.port else LocalSendProtocol.PORT, null, true)
            } catch (e: LocalSendTls.IdentityUnavailable) { error(e.message) }
            catch (_: Exception) { error("请输入同一网络内设备的 IP 地址，可附加端口；仅支持 HTTPS") }
        }
    }
    fun connectQr(contents: String) {
        val connection = try { LocalSendConnectCode.parse(contents) } catch (_: Exception) {
            error("不是可用的加密设备连接码。请扫描本应用的接收码或 HTTPS 局域网地址码；对方需开启 HTTPS，Bark 地址不能用于连接。")
            return
        }
        scope.launch {
            try { startBlocking(); probe(connection.address, connection.port, connection.fingerprint, true) }
            catch (e: LocalSendTls.IdentityUnavailable) { error(e.message) }
            catch (_: Exception) { error("无法建立局域网连接，请检查网络和系统权限") }
        }
    }
    private fun probe(address: String, port: Int, expected: String?, showError: Boolean) {
        val key = "$address:$port"
        if (probing.size >= 8) return
        if (!probing.add(key)) return
        scope.launch {
            try {
                val own = identity ?: return@launch
                val url = endpoint(address, port, "register")
                val request = Request.Builder().url(url).post(info().toString().toRequestBody(JSON)).build()
                val verified = java.util.concurrent.atomic.AtomicReference<X509Certificate>()
                LocalSendTls.client(own, expected, onVerifiedPeer = verified::set).newCall(request).execute().use { response ->
                    require(response.isSuccessful)
                    // Response.handshake may hide self-signed certificates after platform chain
                    // cleaning. Capture the verified leaf directly from the TLS session instead.
                    val cert = verified.get() ?: throw IOException("Missing TLS identity")
                    val actual = LocalSendProtocol.digest(cert.encoded)
                    val json = readJson(response).put("port", port)
                    if (server != null) {
                        addPeer(LocalSendProtocol.peer(json, address, actual))
                        patch { it.copy(discoveryMessage = null, preferredPeerId = if (showError) key else it.preferredPeerId) }
                    }
                }
            } catch (e: Exception) {
                val message = if (e is javax.net.ssl.SSLException) "发现了设备，但 HTTPS 连接未完成。请确认对方开启加密，并重试或扫码连接。"
                    else "未能连接设备。请确认在同一网络、对方已打开 LocalSend，且局域网权限、VPN 与防火墙允许连接。"
                if (showError) error(message) else patch { it.copy(discoveryMessage = message) }
            }
            finally { probing.remove(key) }
        }
    }
    private fun addPeer(peer: LocalPeer) {
        if (peer.fingerprint == identity?.fingerprint) return
        patch { s -> s.copy(peers = (s.peers.filterNot { it.id == peer.id || it.fingerprint == peer.fingerprint } + peer.copy(trusted = trusted(peer.fingerprint))).takeLast(128).sortedWith(compareByDescending<LocalPeer> { it.trusted }.thenBy { it.alias })) }
    }
    fun addUris(uris: List<Uri>) { selectionWork { storage.selected(uris) } }
    fun addFolder(uri: Uri, zip: Boolean) { selectionWork { storage.folder(uri, zip) } }
    fun addText(text: String) {
        if (text.isBlank()) return
        if (text.toByteArray().size > 16 * 1024 * 1024) { error("文本过大，请选择文本文件发送"); return }
        patch { s ->
            if (s.selected.size >= LocalSendProtocol.MAX_FILES) s.copy(error = "文件数量超过限制，请分批分享")
            else s.copy(selected = s.selected + ShareItem(name = LocalSendStorage.uniqueName("文本消息.txt", s.selected.map { it.name }.toSet()), size = text.toByteArray().size.toLong(), mime = "text/plain", text = text))
        }
    }
    private fun selectionWork(work: () -> List<ShareItem>) {
        patch { it.copy(busy = true, error = null) }
        scope.launch {
            var added = emptyList<ShareItem>()
            try { added = work(); patch { s ->
                require(s.selected.size + added.size <= LocalSendProtocol.MAX_FILES)
                val names = s.selected.map { it.name }.toMutableSet()
                val unique = added.map { item -> val name = LocalSendStorage.uniqueName(item.name, names); LocalSendProtocol.safePath(name); names += name; item.copy(name = name) }
                val selected = s.selected + unique
                selected.fold(0L) { total, item -> require(item.size >= 0 && item.size <= Long.MAX_VALUE - total); total + item.size }
                s.copy(selected = selected, busy = false)
            } }
            catch (_: Exception) { added.forEach(storage::clearTemporary); error("无法读取所选内容，请检查目录授权、文件数量和可用空间；空文件夹请使用 ZIP") }
        }
    }
    fun removeItem(id: String) { val item = _state.value.selected.find { it.id == id }; patch { it.copy(selected = it.selected.filterNot { item -> item.id == id }) }; item?.let(storage::clearTemporary) }
    fun clearSelection() { _state.value.selected.forEach(storage::clearTemporary); patch { it.copy(selected = emptyList()) } }
    fun setReceiving(enabled: Boolean) {
        if (enabled) {
            if (!consent()) { error("请先同意应用隐私政策"); return }
            try { ContextCompat.startForegroundService(context, Intent(context, LocalSendTransferService::class.java)) }
            catch (_: Exception) { error("无法开启后台接收，请检查通知和后台运行设置"); return }
            scope.launch { try { startBlocking(); patch { it.copy(receiving = true) } }
                catch (e: LocalSendTls.IdentityUnavailable) { error(e.message); stopIfIdle() }
                catch (_: Exception) { error("无法开启局域网接收"); stopIfIdle() } }
        } else {
            patch { it.copy(receiving = false) }; receiver?.cancelByUser(); stopIfIdle()
        }
    }
    fun accept(ids: Set<String>) {
        val incoming = _state.value.incoming ?: return
        if (incoming.message == null && !_state.value.destinationConfigured) { error("请先选择文件保存目录"); return }
        receiver?.accept(ids)
    }
    fun reject() = receiver?.reject()
    fun send(peers: List<LocalPeer>) {
        val items = _state.value.selected
        if (items.isEmpty() || peers.isEmpty() || outgoingJob?.isActive == true) return
        sendItems(peers, items)
    }
    fun providePin(value: String) {
        val peer = _state.value.outboundPinRequired ?: return
        pins[peer.id] = value
        patch { it.copy(outboundPinRequired = null) }
        sendItems(pinPeers, pinItems)
    }
    fun dismissPin() { patch { it.copy(outboundPinRequired = null, progress = it.progress?.copy(finished = true, error = "已取消 PIN 输入")) }; stopIfIdle() }
    fun retry() { val peer = retryPeer ?: return; if (retryItems.isNotEmpty()) sendItems(listOf(peer), retryItems) }
    @Synchronized private fun sendItems(peers: List<LocalPeer>, items: List<ShareItem>) {
        if (outgoingJob?.isActive == true || _state.value.incoming != null || _state.value.progress?.let { it.incoming && !it.finished } == true) {
            error("请先完成或取消当前传输"); return
        }
        if (!consent()) { error("请先同意应用隐私政策"); return }
        try { ContextCompat.startForegroundService(context, Intent(context, LocalSendTransferService::class.java)) }
        catch (_: Exception) { error("无法启动传输任务，请检查后台运行设置"); return }
        cancelled = false
        outgoingJob = scope.launch {
            try {
                startBlocking()
                for ((index, peer) in peers.withIndex()) {
                    if (cancelled) break
                    if (!sendPeer(peer, items)) { pinPeers = peers.drop(index); pinItems = items; break }
                }
            } catch (_: Exception) { error("传输未完成，请重新连接设备") }
            finally { outgoingCalls.clear(); if (_state.value.outboundPinRequired == null) pins.clear(); outgoingJob = null; stopIfIdle() }
        }
    }
    private suspend fun sendPeer(peer: LocalPeer, items: List<ShareItem>): Boolean {
        val own = identity ?: return true
        val id = UUID.randomUUID().toString()
        var remoteSession: String? = null
        val done = hashSetOf<String>()
        val total = items.sumOf { it.size }
        val progress = TransferProgress(id, false, peer.alias, total)
        patch { it.copy(progress = progress, error = null) }
        val client = LocalSendTls.client(own, peer.fingerprint, true)
        try {
            val metadata = JSONObject()
            items.forEach { item ->
                val value = JSONObject().put("id", item.id).put("fileName", item.name).put("size", item.size).put("fileType", item.mime)
                if (items.size == 1 && item.text != null && item.size <= 16 * 1024) value.put("preview", item.text)
                metadata.put(item.id, value)
            }
            val prepareUrl = endpoint(peer.address, peer.port, "prepare-upload").newBuilder().apply { pins[peer.id]?.let { addQueryParameter("pin", it) } }.build()
            val payload = JSONObject().put("info", info()).put("files", metadata).toString()
            require(payload.toByteArray().size <= LocalSendProtocol.MAX_METADATA) { "分享文件列表过大，请分批发送" }
            val request = Request.Builder().url(prepareUrl).post(payload.toRequestBody(JSON)).build()
            val response = execute(client, request)
            val result = response.use {
                if (it.code == 401) {
                    patch { state -> state.copy(outboundPinRequired = peer, progress = progress.copy(state = "需要对方的接收 PIN")) }
                    return false
                }
                if (it.code == 204) {
                    completeOutgoing(peer, items, total, progress); return true
                }
                if (!it.isSuccessful) throw IOException("prepare ${it.code}")
                readJson(it)
            }
            remoteSession = result.getString("sessionId").also { require(it.length in 1..128) }
            val tokens = result.getJSONObject("files")
            val accepted = items.filter { tokens.has(it.id) }.onEach { require(tokens.getString(it.id).length in 1..256) }
            require(accepted.isNotEmpty())
            val acceptedTotal = accepted.sumOf { it.size }
            var completed = 0L
            var lastEmit = 0L
            for (item in accepted) {
                currentCoroutineContext().ensureActive()
                if (cancelled) throw CancellationException()
                val upload = endpoint(peer.address, peer.port, "upload").newBuilder().addQueryParameter("sessionId", remoteSession)
                    .addQueryParameter("fileId", item.id).addQueryParameter("token", tokens.getString(item.id)).build()
                val body = object : RequestBody() {
                    override fun contentType() = "application/octet-stream".toMediaType()
                    override fun contentLength() = item.size
                    override fun writeTo(sink: BufferedSink) {
                        storage.input(item).use { input ->
                            var left = item.size
                            val buffer = ByteArray(64 * 1024)
                            while (left > 0) {
                                if (cancelled || !consent()) throw IOException("Cancelled")
                                val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                                if (n < 0) throw IOException("File changed")
                                sink.write(buffer, 0, n); left -= n; completed += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 120) { lastEmit = now; patch { it.copy(progress = progress.copy(total = acceptedTotal, completed = completed, fileName = item.name, state = "正在发送")) } }
                            }
                            if (input.read() != -1) throw IOException("File changed")
                        }
                    }
                }
                execute(client, Request.Builder().url(upload).post(body).build()).use { if (!it.isSuccessful) throw IOException("upload ${it.code}") }
                done += item.id
            }
            completeOutgoing(peer, accepted, acceptedTotal, progress, if (accepted.size == items.size) "已完成" else "对方接收了部分文件")
            retryItems = items.filter { it.id !in done }; retryPeer = peer
        } catch (_: Exception) {
            retryItems = items.filter { it.id !in done }; retryPeer = peer
            val message = if (cancelled) "已取消发送" else "发送未完成，请检查设备连接、接收确认、PIN 或证书是否变化"
            patch { s -> s.copy(progress = progress.copy(finished = true, error = message), history = (listOf(TransferEntry(incoming = false, peer = peer.alias,
                names = items.map { if (it.text != null) "文本消息" else it.name }, bytes = items.filter { it.id in done }.sumOf { it.size }, status = message)) + s.history).take(50)) }
            if (remoteSession != null) runCatching {
                val url = endpoint(peer.address, peer.port, "cancel").newBuilder().addQueryParameter("sessionId", remoteSession).build()
                LocalSendTls.client(own, peer.fingerprint).newBuilder().callTimeout(3, java.util.concurrent.TimeUnit.SECONDS).build()
                    .newCall(Request.Builder().url(url).post(ByteArray(0).toRequestBody()).build()).execute().close()
            }
            saveHistory()
        }
        return true
    }
    private fun completeOutgoing(peer: LocalPeer, items: List<ShareItem>, bytes: Long, progress: TransferProgress, status: String = "已完成") {
        patch { s -> s.copy(progress = progress.copy(total = bytes, completed = bytes, state = status, finished = true), history = (listOf(TransferEntry(incoming = false,
            peer = peer.alias, names = items.map { if (it.text != null) "文本消息" else it.name }, bytes = bytes, status = status)) + s.history).take(50)) }
        saveHistory()
    }
    private fun execute(client: OkHttpClient, request: Request): Response {
        val call = client.newCall(request); outgoingCalls += call
        try {
            val response = call.execute()
            val original = response.body ?: return response.also { outgoingCalls.remove(call) }
            val stream = object : ForwardingSource(original.source()) {
                override fun close() { try { super.close() } finally { outgoingCalls.remove(call) } }
            }.buffer()
            return response.newBuilder().body(object : ResponseBody() {
                override fun contentType() = original.contentType()
                override fun contentLength() = original.contentLength()
                override fun source() = stream
            }).build()
        } catch (e: Exception) { outgoingCalls.remove(call); throw e }
    }
    fun cancelTransfer() { cancelled = true; outgoingCalls.forEach(Call::cancel); receiver?.cancelByUser(); patch { it.copy(outboundPinRequired = null) } }
    fun clearResults() { patch { it.copy(results = emptyList(), progress = it.progress?.takeUnless { progress -> progress.finished }) } }
    fun clearHistory() { patch { it.copy(history = emptyList()) }; prefs.edit().remove("history").apply() }
    fun hideReceivedFile(result: SharedResult) = synchronized(stateLock) {
        val uri = result.uri?.toString() ?: return@synchronized
        if (receivedFiles(_state.value).none { it.uri.toString() == uri }) return@synchronized
        val hidden = _state.value.hiddenReceivedUris + uri
        prefs.edit().putStringSet("received_hidden", hidden).apply()
        _state.value = _state.value.copy(hiddenReceivedUris = hidden)
    }
    internal fun markReceivedFileDeleted(uri: Uri) = synchronized(stateLock) {
        val deleted = _state.value.deletedReceivedUris + uri.toString()
        prefs.edit().putStringSet("received_deleted", deleted).apply()
        _state.value = _state.value.copy(deletedReceivedUris = deleted,
            selected = _state.value.selected.filterNot { it.uri == uri })
    }
    fun deleteReceivedFile(result: SharedResult, onFailure: ((String) -> Unit)? = null): Job = scope.launch {
        val uri = result.uri ?: return@launch
        var failure: String? = null
        val allowed = synchronized(stateLock) {
            val current = _state.value
            when {
                receivedFiles(current).none { it.uri == uri } || uri.toString() in current.deletedReceivedUris || uri.toString() in current.deletingReceivedUris -> false
                current.progress?.let { !it.incoming && !it.finished } == true && current.selected.any { it.uri == uri } -> {
                    failure = "文件正在发送，请完成或取消传输后再删除。"; false
                }
                else -> { _state.value = current.copy(deletingReceivedUris = current.deletingReceivedUris + uri.toString()); true }
            }
        }
        if (allowed) try {
            check(storage.deleteReceived(uri))
            markReceivedFileDeleted(uri)
        } catch (_: Exception) {
            failure = "无法删除文件，请检查保存目录授权，或在文件管理器中删除。"
        } finally {
            patch { it.copy(deletingReceivedUris = it.deletingReceivedUris - uri.toString()) }
        }
        if (failure != null && onFailure != null) withContext(Dispatchers.Main) { onFailure(checkNotNull(failure)) }
    }
    private fun pruneReceivedFileFlags() = synchronized(stateLock) {
        val known = receivedFiles(_state.value).map { it.uri.toString() }.toSet()
        val hidden = _state.value.hiddenReceivedUris.intersect(known)
        val deleted = _state.value.deletedReceivedUris.intersect(known)
        prefs.edit().putStringSet("received_hidden", hidden).putStringSet("received_deleted", deleted).apply()
        _state.value = _state.value.copy(hiddenReceivedUris = hidden, deletedReceivedUris = deleted)
    }
    fun addResultToSelection(result: SharedResult) { if (result.text != null) addText(result.text) else result.uri?.let { addUris(listOf(it)) } }
    fun receiveSharedText(text: String) { patch { it.copy(results = listOf(SharedResult(name = "系统分享文本", mime = "text/plain", size = text.toByteArray().size.toLong(), text = text))) } }
    fun requestBarkImport(text: String) { val parsed = BarkImportParser.parse(text, manual = true) ?: return; patch { it.copy(importRequest = parsed) } }
    fun consumeBarkImport() { patch { it.copy(importRequest = null) } }
    fun saveText(text: String, uri: Uri) { scope.launch { try { storage.saveText(text, uri) } catch (_: Exception) { error("无法保存文本，请重新选择位置") } } }
    private fun saveHistory() {
        val json = JSONArray()
        _state.value.history.forEach { entry ->
            val results = JSONArray()
            entry.results.filter { it.uri != null }.take(200).forEach { file -> results.put(JSONObject().put("id", file.id).put("name", file.name).put("size", file.size).put("mime", file.mime).put("uri", file.uri.toString()).put("note", file.note).put("receivedAt", file.receivedAt)) }
            json.put(JSONObject().put("id", entry.id).put("incoming", entry.incoming).put("peer", entry.peer).put("names", JSONArray(entry.names.take(200))).put("bytes", entry.bytes).put("status", entry.status).put("time", entry.time).put("results", results))
        }
        prefs.edit().putString("history", json.toString()).apply()
        pruneReceivedFileFlags()
    }
    private fun loadHistory() {
        if (_state.value.history.isNotEmpty()) return
        runCatching {
            val array = JSONArray(prefs.getString("history", "[]"))
            val entries = (0 until minOf(array.length(), 50)).map { i ->
                val o = array.getJSONObject(i); val names = o.getJSONArray("names"); val files = o.optJSONArray("results") ?: JSONArray()
                TransferEntry(o.getString("id"), o.getBoolean("incoming"), o.getString("peer"), (0 until names.length()).map(names::getString), o.getLong("bytes"), o.getString("status"), o.getLong("time"),
                    (0 until files.length()).map { j -> val f = files.getJSONObject(j); SharedResult(f.getString("id"), f.getString("name"), f.getString("mime"), f.getLong("size"), Uri.parse(f.getString("uri")), note = f.optString("note"), receivedAt = f.optLong("receivedAt", o.getLong("time"))) })
            }
            patch { it.copy(history = entries) }
            pruneReceivedFileFlags()
        }
    }
    private fun stopIfIdle() {
        if (!_state.value.receiving && outgoingJob?.isActive != true && _state.value.outboundPinRequired == null) {
            context.stopService(Intent(context, LocalSendTransferService::class.java))
            if (!screenVisible) stopNetwork()
        }
    }
    @Synchronized private fun stopNetwork() {
        discoveryJob?.cancel(); discoveryJob = null
        receiver?.close(); receiver = null
        server?.close(); server = null
        multicast?.close(); multicast = null
        runCatching { multicastLock?.release() }; multicastLock = null
        patch { it.copy(running = false, incoming = null, peers = emptyList(), preferredPeerId = null) }
    }
    fun stop() {
        cancelled = true; outgoingCalls.forEach(Call::cancel); outgoingJob?.cancel(); outgoingJob = null
        patch { it.copy(receiving = false, outboundPinRequired = null) }
        stopNetwork(); context.stopService(Intent(context, LocalSendTransferService::class.java))
    }
    internal fun serviceDestroyed() { if (_state.value.receiving || outgoingJob?.isActive == true || _state.value.outboundPinRequired != null) stop() }
    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        @Volatile private var instance: LocalSendManager? = null
        fun get(context: Context): LocalSendManager = instance ?: synchronized(this) { instance ?: LocalSendManager(context.applicationContext).also { instance = it } }
        internal fun endpoint(address: String, port: Int, method: String): HttpUrl = HttpUrl.Builder().scheme("https").host(address).port(port).addPathSegments("api/localsend/v2/$method").build()
        internal fun readJson(response: Response): JSONObject {
            val out = ByteArrayOutputStream()
            response.body?.byteStream()?.use { stream ->
                val buffer = ByteArray(8192)
                while (true) { val n = stream.read(buffer); if (n < 0) break; if (out.size() + n > LocalSendProtocol.MAX_METADATA) throw IOException("Response too large"); out.write(buffer, 0, n) }
            }
            return JSONObject(out.toString("UTF-8"))
        }
    }
}
