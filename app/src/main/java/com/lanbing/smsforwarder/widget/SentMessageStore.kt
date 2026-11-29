package com.lanbing.smsforwarder.widget

import android.content.Context
import com.lanbing.smsforwarder.ForwardedMessageKind
import com.lanbing.smsforwarder.utils.BarkKeyStore

/** Local snapshot of the last HTTP-successful outgoing message; no history scan or polling. */
object SentMessageStore {
    private const val PREFS = "widget_last_sent"
    private const val SHOW_CONTENT = "show_content"
    private const val ENCRYPTED_TEXT = "encrypted_text"
    private val lock = Any()
    data class Snapshot(val text: String = "", val sentAt: Long = 0L,
                        val kind: ForwardedMessageKind = ForwardedMessageKind.OTHER)

    fun isContentVisible(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(SHOW_CONTENT, true)

    fun setContentVisible(context: Context, visible: Boolean) {
        synchronized(lock) {
            val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(SHOW_CONTENT, visible)
            // Hiding discards the cached body, including previously persisted legacy text.
            if (!visible) editor.remove(ENCRYPTED_TEXT).remove("text")
            editor.apply()
        }
        ServiceStatusWidget.updateAll(context, force = true)
    }

    /** Protect old plaintext once; the v3.0 status-only value contains no recoverable body. */
    fun migrateLegacySnapshot(context: Context): Boolean = synchronized(lock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains("text")) return@synchronized false
        val old = prefs.getString("text", "").orEmpty()
        val editor = prefs.edit().remove("text").remove(ENCRYPTED_TEXT)
        if (isContentVisible(context) && old.isNotBlank() && old != "消息已发送（正文不在小组件保存）" && old != "消息已发送") {
            try { editor.putString(ENCRYPTED_TEXT, BarkKeyStore.protectWidgetMessage(bounded(old))) }
            catch (_: Exception) { /* Never keep plaintext if local encryption is unavailable. */ }
        }
        editor.apply()
        true
    }

    fun read(context: Context): Snapshot = synchronized(lock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sentAt = prefs.getLong("sent_at", 0L)
        val kind = try { ForwardedMessageKind.valueOf(prefs.getString("kind", "OTHER").orEmpty()) }
            catch (_: IllegalArgumentException) { ForwardedMessageKind.OTHER }
        val body = if (sentAt > 0L && isContentVisible(context)) {
            try { prefs.getString(ENCRYPTED_TEXT, null)?.let(BarkKeyStore::readWidgetMessage) }
            catch (_: Exception) { null }
        } else null
        Snapshot(body ?: if (sentAt > 0L) kind.sentSummary else "", sentAt, kind)
    }

    private fun bounded(message: String): String = message.take(1200).let {
        if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it
    }

    fun record(context: Context, message: String, sentAt: Long = System.currentTimeMillis(),
               kind: ForwardedMessageKind = ForwardedMessageKind.OTHER) {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val encrypted = if (isContentVisible(context)) {
                try { BarkKeyStore.protectWidgetMessage(bounded(message)) }
                catch (_: Exception) { null }
            } else null
            val editor = prefs.edit().remove("text").remove(ENCRYPTED_TEXT)
                .putLong("sent_at", sentAt).putString("kind", kind.name)
            if (encrypted != null) editor.putString(ENCRYPTED_TEXT, encrypted)
            editor.apply()
        }
        ServiceStatusWidget.updateAll(context)
    }
}
