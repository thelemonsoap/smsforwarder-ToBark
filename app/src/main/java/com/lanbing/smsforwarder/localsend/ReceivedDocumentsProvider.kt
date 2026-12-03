package com.lanbing.smsforwarder.localsend

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.lanbing.smsforwarder.R
import java.io.File
import java.io.FileNotFoundException

/** SAF access to completed inbox files only, protected by Android's MANAGE_DOCUMENTS permission. */
class ReceivedDocumentsProvider : DocumentsProvider() {
    companion object {
        const val ROOT_ID = "inbox"
        fun authority(context: Context) = context.packageName + ".localsend.documents"
        fun rootUri(context: Context) = DocumentsContract.buildDocumentUri(authority(context), ROOT_ID)
        fun notifyChanged(context: Context) {
            context.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority(context), ROOT_ID), null)
        }
        private val DOCUMENT_COLUMNS = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS)
        private val ROOT_COLUMNS = arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_TITLE, DocumentsContract.Root.COLUMN_FLAGS, DocumentsContract.Root.COLUMN_ICON,
            DocumentsContract.Root.COLUMN_MIME_TYPES, DocumentsContract.Root.COLUMN_AVAILABLE_BYTES)
        private val SESSION = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val PART = Regex("\\.part-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
    private lateinit var inbox: File
    override fun onCreate(): Boolean {
        inbox = File(checkNotNull(context).filesDir, "localsend/inbox").apply { mkdirs() }.canonicalFile
        return true
    }
    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: ROOT_COLUMNS).apply {
        val row = newRow()
        columnNames.forEach { column -> row.add(column, when (column) {
            DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_DOCUMENT_ID -> ROOT_ID
            DocumentsContract.Root.COLUMN_TITLE -> "iForwarder 接收文件"
            DocumentsContract.Root.COLUMN_FLAGS -> DocumentsContract.Root.FLAG_LOCAL_ONLY or DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD
            DocumentsContract.Root.COLUMN_ICON -> R.mipmap.ic_launcher
            DocumentsContract.Root.COLUMN_MIME_TYPES -> "*/*"
            DocumentsContract.Root.COLUMN_AVAILABLE_BYTES -> StatFs(inbox.path).availableBytes
            else -> null
        }) }
    }
    internal fun fileForId(documentId: String): File {
        if (documentId == ROOT_ID) return inbox
        if (!documentId.startsWith("$ROOT_ID:")) throw FileNotFoundException()
        val relative = documentId.removePrefix("$ROOT_ID:")
        val parts = relative.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || PART.matches(it) || '\u0000' in it || '\\' in it }) throw FileNotFoundException()
        val file = File(inbox, relative)
        val canonical = file.canonicalFile
        if (canonical.path != file.absolutePath || !canonical.path.startsWith(inbox.path + File.separator) || !canonical.exists()) throw FileNotFoundException()
        return canonical
    }
    internal fun idForFile(file: File): String {
        val canonical = file.canonicalFile
        if (canonical == inbox) return ROOT_ID
        val id = "$ROOT_ID:${canonical.relativeTo(inbox).invariantSeparatorsPath}"
        if (fileForId(id) != canonical) throw FileNotFoundException()
        return id
    }
    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply { include(this, fileForId(documentId)) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val parent = fileForId(parentDocumentId)
        if (!parent.isDirectory) throw FileNotFoundException()
        // Session IDs are a storage detail. Present their immediate contents at the inbox root.
        val children = parent.listFiles().orEmpty().flatMap { child ->
            if (parent == inbox && child.isDirectory && SESSION.matches(child.name) && child.canonicalPath == child.absolutePath)
                child.listFiles().orEmpty().toList() else listOf(child)
        }.filter { child -> runCatching { fileForId(idForFile(child)) == child.canonicalFile && child.canonicalPath == child.absolutePath }.getOrDefault(false) }
        return MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply {
            children.sortedByDescending { it.lastModified() }.forEach { include(this, it) }
            setNotificationUri(checkNotNull(context).contentResolver, DocumentsContract.buildChildDocumentsUri(authority(checkNotNull(context)), parentDocumentId))
        }
    }
    @RequiresApi(26)
    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, queryArgs: Bundle?): Cursor =
        queryChildDocuments(parentDocumentId, projection, null as String?)

    private fun include(cursor: MatrixCursor, file: File) {
        val directory = file.isDirectory
        val row = cursor.newRow()
        cursor.columnNames.forEach { column -> row.add(column, when (column) {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID -> idForFile(file)
            DocumentsContract.Document.COLUMN_DISPLAY_NAME -> if (file == inbox) "iForwarder 接收文件" else file.name
            DocumentsContract.Document.COLUMN_MIME_TYPE -> if (directory) DocumentsContract.Document.MIME_TYPE_DIR else
                ReceivedFileOpener.mime(SharedResult(name = file.name, mime = "application/octet-stream", size = file.length()))
            DocumentsContract.Document.COLUMN_SIZE -> if (directory) null else file.length()
            DocumentsContract.Document.COLUMN_LAST_MODIFIED -> file.lastModified()
            DocumentsContract.Document.COLUMN_FLAGS -> if (directory) 0 else DocumentsContract.Document.FLAG_SUPPORTS_DELETE
            else -> null
        }) }
    }
    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = runCatching {
        val parent = fileForId(parentDocumentId)
        val child = fileForId(documentId)
        parent.isDirectory && child.path.startsWith(parent.path + File.separator)
    }.getOrDefault(false)
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        signal?.throwIfCanceled()
        if (mode != "r") throw FileNotFoundException("接收文件仅提供读取访问")
        val file = fileForId(documentId)
        if (!file.isFile) throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun deleteDocument(documentId: String) {
        val file = fileForId(documentId)
        if (!file.isFile) throw FileNotFoundException("不能删除接收文件夹")
        val app = checkNotNull(context)
        val uri = FileProvider.getUriForFile(app, app.packageName + ".localsend.files", file)
        if (!file.delete()) throw FileNotFoundException("无法删除文件")
        LocalSendManager.get(app).markReceivedFileDeleted(uri)
        notifyChanged(app)
    }
}
