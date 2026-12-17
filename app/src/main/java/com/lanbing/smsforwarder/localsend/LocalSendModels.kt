package com.lanbing.smsforwarder.localsend

import android.net.Uri
import java.io.File
import java.util.UUID

data class LocalPeer(
    val address: String, val port: Int = 53317, val alias: String,
    val fingerprint: String, val model: String = "", val deviceType: String = "desktop",
    val trusted: Boolean = false, val lastSeen: Long = System.currentTimeMillis()
) { val id: String get() = "$address:$port" }

data class ShareItem(
    val id: String = UUID.randomUUID().toString(), val name: String,
    val size: Long, val mime: String, val uri: Uri? = null,
    val text: String? = null, val temporary: File? = null
)

data class IncomingFile(
    val id: String, val name: String, val size: Long, val mime: String,
    val sha256: String? = null, val preview: String? = null
)

data class IncomingOffer(
    val id: String, val peer: LocalPeer, val files: List<IncomingFile>,
    val message: String? = null
)

data class SharedResult(
    val id: String = UUID.randomUUID().toString(), val name: String,
    val mime: String, val size: Long, val uri: Uri? = null, val text: String? = null,
    val note: String = "", val receivedAt: Long = System.currentTimeMillis()
)

data class TransferEntry(
    val id: String = UUID.randomUUID().toString(), val incoming: Boolean,
    val peer: String, val names: List<String>, val bytes: Long,
    val status: String, val time: Long = System.currentTimeMillis(),
    val results: List<SharedResult> = emptyList()
)

data class TransferProgress(
    val id: String, val incoming: Boolean, val peer: String, val total: Long,
    val completed: Long = 0, val fileName: String = "", val state: String = "等待对方接受",
    val finished: Boolean = false, val error: String? = null,
    val started: Long = System.currentTimeMillis()
)

data class LocalSendState(
    val running: Boolean = false, val receiving: Boolean = false,
    val alias: String = android.os.Build.MODEL ?: "我的 Android", val port: Int = 53317,
    val fingerprint: String = "", val addresses: List<String> = emptyList(),
    val peers: List<LocalPeer> = emptyList(), val selected: List<ShareItem> = emptyList(),
    val incoming: IncomingOffer? = null, val progress: TransferProgress? = null,
    val results: List<SharedResult> = emptyList(), val history: List<TransferEntry> = emptyList(),
    val hiddenReceivedUris: Set<String> = emptySet(), val deletedReceivedUris: Set<String> = emptySet(),
    val deletingReceivedUris: Set<String> = emptySet(),
    val busy: Boolean = false, val error: String? = null,
    val destination: String = "应用内接收文件夹", val gallery: Boolean = true,
    val destinationConfigured: Boolean = false,
    val autoTrusted: Boolean = false, val pinEnabled: Boolean = false,
    val outboundPinRequired: LocalPeer? = null,
    val trustedDevices: Map<String, String> = emptyMap(), val importRequest: BarkImportCandidate? = null,
    val discoveryMessage: String? = null, val preferredPeerId: String? = null
)
