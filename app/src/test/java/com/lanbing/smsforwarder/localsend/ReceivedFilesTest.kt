package com.lanbing.smsforwarder.localsend

import android.content.Intent
import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class ReceivedFilesTest {
    private fun file(name: String, mime: String = "application/octet-stream", id: String = name) =
        SharedResult(id = id, name = name, mime = mime, size = 5, uri = Uri.parse("content://files/$id"))

    @Suppress("DEPRECATION")
    @Test fun genericOrMislabelledApkGoesToInstallerWithOnlyAReadGrant() {
        listOf("app.apk" to "application/octet-stream", "目录/APP.APK" to "application/zip").forEach { (name, mime) ->
            val result = file(name, mime)
            val intent = ReceivedFileOpener.intent(result)
            assertEquals(Intent.ACTION_INSTALL_PACKAGE, intent.action)
            assertEquals(ReceivedFileOpener.APK_MIME, intent.type)
            assertEquals(result.uri, intent.data)
            assertEquals(result.uri, intent.clipData!!.getItemAt(0).uri)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        }
    }
    @Test fun pdfPhotosVideosAndTextUseTheirViewersInsteadOfGenericFiles() {
        mapOf("notes.pdf" to "application/pdf", "photo.JPG" to "image/jpeg", "clip.mp4" to "video/mp4", "readme.txt" to "text/plain").forEach { (name, mime) ->
            val intent = ReceivedFileOpener.intent(file(name))
            assertEquals(Intent.ACTION_VIEW, intent.action); assertEquals(mime, intent.type)
        }
        assertEquals("audio/flac", ReceivedFileOpener.mime(file("song.unknown", "audio/flac; foo=bar")))
        assertEquals("application/octet-stream", ReceivedFileOpener.mime(file("unknown", "invalid\nvalue")))
        assertFalse(ReceivedFileOpener.isApk(file("bundle.apks", "application/zip")))
    }
    @Test fun noLocalFileOrNetworkUriCanBeOpenedFromReceivedHistory() {
        listOf("file:///private/secret.apk", "https://example.test/app.apk", "intent://install").forEach { uri ->
            try { ReceivedFileOpener.intent(file("app.apk").copy(uri = Uri.parse(uri))); fail("must reject $uri") }
            catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun receiveListIncludesOlderIncomingFilesOnceNewestFirstWithoutTextOrOutgoingEntries() {
        val newest = file("new.apk"); val old = file("old.pdf"); val sent = file("sent.jpg")
        fun entry(time: Long, incoming: Boolean, vararg results: SharedResult) = TransferEntry(incoming = incoming,
            peer = "设备", names = results.map { it.name }, bytes = 5, status = "成功", time = time, results = results.toList())
        val state = LocalSendState(results = listOf(newest, SharedResult(name = "文本", mime = "text/plain", size = 3, text = "不保存的密钥")),
            history = listOf(entry(1, true, old), entry(3, false, sent), entry(2, true, newest)))
        assertEquals(listOf(newest, old), receivedFiles(state))
        assertEquals(listOf(newest, old), receivedFiles(state.copy(results = emptyList())))
    }
}
