package com.lanbing.smsforwarder.localsend

import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** Explicit Android shares only; never watches the clipboard or automatically sends content. */
object LocalSendUiEvents {
    data class Event(val id: String = UUID.randomUUID().toString(), val receiveOnly: Boolean = false,
        val uris: List<Uri> = emptyList(), val text: String? = null)
    private val pending = MutableStateFlow<Event?>(null)
    val state = pending.asStateFlow()
    @Suppress("DEPRECATION") fun handle(intent: Intent?) {
        if (intent == null) return
        if (intent.action == LocalSendTransferService.OPEN) { pending.value = Event(receiveOnly = true); return }
        if (intent.action !in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return
        val uris = mutableListOf<Uri>()
        runCatching {
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let(uris::add)
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let(uris::addAll)
            intent.clipData?.let { clip -> for (i in 0 until minOf(clip.itemCount, LocalSendProtocol.MAX_FILES)) clip.getItemAt(i).uri?.let(uris::add) }
        }
        val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.toByteArray().size <= 16 * 1024 * 1024 } }.getOrNull()
        pending.value = Event(uris = uris.filter { it.scheme == "content" }.distinct().take(LocalSendProtocol.MAX_FILES), text = text)
    }
    fun consume(id: String) { if (pending.value?.id == id) pending.value = null }
}
