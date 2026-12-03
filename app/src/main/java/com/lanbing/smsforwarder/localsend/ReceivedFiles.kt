package com.lanbing.smsforwarder.localsend

import android.content.ClipData
import android.content.Intent
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import java.util.Locale

/** Files remain available on Receive after another transfer, using the saved content grants. */
fun receivedFiles(state: LocalSendState): List<SharedResult> =
    (state.results.asReversed().asSequence() + state.history.asSequence().filter { it.incoming }
        .sortedByDescending { it.time }.flatMap { it.results.asReversed().asSequence() })
        .filter { it.text == null && it.uri?.scheme == "content" }
        .distinctBy { it.uri.toString() }.toList()

/** Choose the three newest slots first. Hiding/deleting a slot must never backfill older files. */
fun recentReceivedFileSlots(state: LocalSendState): List<SharedResult> = receivedFiles(state).take(3)
fun visibleRecentReceivedFiles(state: LocalSendState): List<SharedResult> = recentReceivedFileSlots(state)
    .filterNot { it.uri.toString() in state.hiddenReceivedUris || it.uri.toString() in state.deletedReceivedUris }

object ReceivedDirectoryBrowser {
    private fun tree(context: Context, destination: Uri?): Uri = (destination ?:
        DocumentsContract.buildTreeDocumentUri(ReceivedDocumentsProvider.authority(context), ReceivedDocumentsProvider.ROOT_ID)).also {
        require(it.scheme == "content" && it.pathSegments.firstOrNull() == "tree")
    }
    fun viewIntent(context: Context, destination: Uri?): Intent {
        // Directory VIEW can silently open a provider's root instead of the chosen subfolder.
        // The system document browser has a supported initial-location contract for tree URIs.
        if (destination != null) return pickerIntent(context, destination)
        val tree = tree(context, destination)
        val uri = DocumentsContract.buildRootUri(ReceivedDocumentsProvider.authority(context), ReceivedDocumentsProvider.ROOT_ID)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri,
            "vnd.android.document/root")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("接收文件夹", tree) }
    }
    fun pickerIntent(context: Context, destination: Uri?): Intent {
        val tree = tree(context, destination)
        return Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
            if (Build.VERSION.SDK_INT >= 26) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, if (destination == null)
                    DocumentsContract.buildRootUri(ReceivedDocumentsProvider.authority(context), ReceivedDocumentsProvider.ROOT_ID)
                    else DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)))
            }
        }
    }
}

object ReceivedFileOpener {
    const val APK_MIME = "application/vnd.android.package-archive"
    private val commonTypes = mapOf(
        "pdf" to "application/pdf", "txt" to "text/plain", "md" to "text/plain", "csv" to "text/csv",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif", "webp" to "image/webp", "heic" to "image/heic",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime", "mkv" to "video/x-matroska",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "wav" to "audio/wav", "flac" to "audio/flac",
        "zip" to "application/zip", "json" to "application/json",
        "doc" to "application/msword", "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel", "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint", "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    )

    fun mime(result: SharedResult): String {
        val extension = result.name.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)
        // A sender may report an APK as application/octet-stream or even application/zip.
        if (extension == "apk") return APK_MIME
        val byName = commonTypes[extension] ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        if (!byName.isNullOrBlank()) return byName
        val supplied = result.mime.substringBefore(';').trim().lowercase(Locale.ROOT)
        return supplied.takeIf { it.matches(Regex("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+")) }
            ?: "application/octet-stream"
    }

    fun isApk(result: SharedResult) = mime(result) == APK_MIME

    @Suppress("DEPRECATION")
    fun intent(result: SharedResult): Intent {
        val uri = requireNotNull(result.uri) { "Missing received file" }
        require(uri.scheme == "content") { "Only granted content URIs may be opened" }
        return Intent(if (isApk(result)) Intent.ACTION_INSTALL_PACKAGE else Intent.ACTION_VIEW)
            .setDataAndType(uri, mime(result))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("收到的文件", uri) }
    }
}
