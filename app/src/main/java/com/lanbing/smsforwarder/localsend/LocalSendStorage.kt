package com.lanbing.smsforwarder.localsend

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.*
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Only user-selected URIs are read; received paths never become arbitrary filesystem paths. */
class LocalSendStorage(private val context: Context) {
    private val resolver = context.contentResolver
    private val inbox = File(context.filesDir, "localsend/inbox").apply { mkdirs() }
    private val outgoing = File(context.cacheDir, "localsend/outgoing").apply { mkdirs() }
    private var documentSession = ""
    private val documentParents = mutableMapOf<String, Uri>()
    private data class Document(val uri: Uri, val name: String, val mime: String, val size: Long)

    private fun document(uri: Uri): Document {
        require(uri.scheme == "content") { "请选择系统文件提供者中的文件" }
        var name = "文件"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val ni = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0 && !cursor.isNull(ni)) name = cursor.getString(ni)
                if (si >= 0 && !cursor.isNull(si)) size = cursor.getLong(si)
            }
        }
        LocalSendProtocol.safePath(name)
        require(!name.contains('/')) { "文件名称无效" }
        if (size < 0) runCatching { resolver.openFileDescriptor(uri, "r")?.use { size = it.statSize } }
        return Document(uri, name, resolver.getType(uri) ?: "application/octet-stream", size)
    }
    fun selected(uris: List<Uri>): List<ShareItem> {
        require(uris.size <= LocalSendProtocol.MAX_FILES)
        val selected = mutableListOf<ShareItem>()
        try { uris.forEach { uri ->
            val doc = document(uri)
            selected += if (doc.size >= 0) ShareItem(name = doc.name, size = doc.size, mime = doc.mime, uri = uri)
            else {
                val spool = File(outgoing, UUID.randomUUID().toString())
                try {
                    resolver.openInputStream(uri)?.use { input -> spool.outputStream().use { output -> copyWithSpaceCheck(input, output) } }
                        ?: throw IOException("无法读取文件")
                    ShareItem(name = doc.name, size = spool.length(), mime = doc.mime, temporary = spool)
                } catch (e: Exception) { spool.delete(); throw e }
            }
        } } catch (e: Exception) { selected.forEach(::clearTemporary); throw e }
        return selected
    }
    fun folder(tree: Uri, zip: Boolean): List<ShareItem> {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val collected = mutableListOf<Pair<String, Document?>>()
        val visited = hashSetOf<String>()
        fun walk(uri: Uri, path: String, depth: Int) {
            require(depth <= 64 && collected.size <= LocalSendProtocol.MAX_FILES) { "文件夹层级或文件数量过多" }
            val id = DocumentsContract.getDocumentId(uri)
            require(visited.add(id)) { "文件夹存在循环引用" }
            val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val children = mutableListOf<Document>()
            resolver.query(childUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1)
                    require(!name.contains('/')) { "文件名称无效" }
                    LocalSendProtocol.safePath(name)
                    children += Document(DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)), name,
                        cursor.getString(2) ?: "application/octet-stream", if (cursor.isNull(3)) -1 else cursor.getLong(3))
                    require(children.size + collected.size <= LocalSendProtocol.MAX_FILES) { "文件数量超过限制" }
                }
            } ?: throw IOException("无法读取文件夹，请重新授权")
            if (children.isEmpty()) { require(collected.size < LocalSendProtocol.MAX_FILES); collected += "$path/" to null }
            children.forEach { doc ->
                val relative = "$path/${doc.name}"
                LocalSendProtocol.safePath(relative)
                if (doc.mime == DocumentsContract.Document.MIME_TYPE_DIR) walk(doc.uri, relative, depth + 1)
                else { require(collected.size < LocalSendProtocol.MAX_FILES); collected += relative to doc }
            }
        }
        val rootName = document(root).name
        walk(root, rootName, 0)
        if (zip) {
            val file = File(outgoing, UUID.randomUUID().toString() + ".zip")
            try {
                ZipOutputStream(BufferedOutputStream(file.outputStream())).use { output ->
                    collected.forEach { (path, doc) ->
                        output.putNextEntry(ZipEntry(path))
                        if (doc != null) resolver.openInputStream(doc.uri)?.use { copyWithSpaceCheck(it, output) }
                            ?: throw IOException("无法读取文件夹中的文件")
                        output.closeEntry()
                    }
                }
                return listOf(ShareItem(name = "$rootName.zip", size = file.length(), mime = "application/zip", temporary = file))
            } catch (e: Exception) { file.delete(); throw e }
        }
        val files = collected.filter { it.second != null }
        require(files.isNotEmpty()) { "空文件夹请启用打包 ZIP 后发送" }
        val selected = mutableListOf<ShareItem>()
        try { files.forEach { (path, doc) -> selected += selected(listOf(doc!!.uri)).map { it.copy(name = path) } } }
        catch (e: Exception) { selected.forEach(::clearTemporary); throw e }
        return selected
    }
    fun input(item: ShareItem): InputStream = when {
        item.text != null -> ByteArrayInputStream(item.text.toByteArray(Charsets.UTF_8))
        item.temporary != null -> item.temporary.inputStream()
        item.uri != null -> resolver.openInputStream(item.uri) ?: throw IOException("无法读取所选文件")
        else -> throw IOException("没有文件内容")
    }
    fun availableBytes(): Long = StatFs(context.filesDir.absolutePath).availableBytes
    fun deleteReceived(uri: Uri): Boolean {
        require(uri.scheme == "content")
        if (uri.authority == context.packageName + ".localsend.files") {
            require(uri.pathSegments.firstOrNull() == "received") { "只能删除已接收文件" }
        }
        return if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.deleteDocument(resolver, uri)
        else (resolver.delete(uri, null, null) > 0).also { if (it) ReceivedDocumentsProvider.notifyChanged(context) }
    }
    private fun copyWithSpaceCheck(input: InputStream, output: OutputStream) {
        val bytes = ByteArray(64 * 1024)
        var nextCheck = 0L
        while (true) {
            val n = input.read(bytes)
            if (n < 0) break
            if (nextCheck <= 0) { require(availableBytes() > 8 * 1024 * 1024) { "可用空间不足" }; nextCheck = 4 * 1024 * 1024 }
            output.write(bytes, 0, n); nextCheck -= n
        }
    }
    fun temporary(sessionId: String, relative: String): File {
        require(Regex("[0-9a-f-]{36}").matches(sessionId))
        val parts = LocalSendProtocol.safePath(relative)
        val root = File(inbox, sessionId).apply { mkdirs() }
        val file = File(File(root, parts.dropLast(1).joinToString("/")), ".part-" + UUID.randomUUID()).canonicalFile
        require(file.path.startsWith(root.canonicalPath + File.separator))
        file.parentFile!!.mkdirs()
        return file
    }
    fun finish(part: File, file: IncomingFile, destination: Uri?, gallery: Boolean): SharedResult {
        val originalName = file.name.substringAfterLast('/')
        val completed = File(part.parentFile, originalName)
        check(!completed.exists() && part.renameTo(completed)) { "无法保存接收文件" }
        var note = ""
        if (gallery && !file.name.contains('/') && Build.VERSION.SDK_INT >= 29 &&
            (file.mime.startsWith("image/") || file.mime.startsWith("video/"))) {
            try {
                val uri = saveMedia(completed, file)
                completed.delete()
                return SharedResult(name = file.name, mime = file.mime, size = file.size, uri = uri, note = "已保存到相册")
            } catch (_: Exception) { note = "相册不支持或保存失败，文件已保留" }
        }
        if (destination != null) {
            try {
                val uri = saveDocument(completed, file, destination)
                completed.delete()
                return SharedResult(name = file.name, mime = file.mime, size = file.size, uri = uri)
            } catch (_: Exception) { note = "指定目录无法写入，已保存在应用内，可重新导出" }
        }
        ReceivedDocumentsProvider.notifyChanged(context)
        return SharedResult(name = file.name, mime = file.mime, size = file.size,
            uri = FileProvider.getUriForFile(context, context.packageName + ".localsend.files", completed), note = note)
    }
    private fun saveMedia(source: File, file: IncomingFile): Uri {
        check(Build.VERSION.SDK_INT >= 29)
        val image = file.mime.startsWith("image/")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, file.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (image) "Pictures/LocalSend" else "Movies/LocalSend")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(if (image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("相册无法保存")
        try {
            resolver.openOutputStream(uri, "w")?.use { output -> source.inputStream().use { it.copyTo(output) } } ?: throw IOException()
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
    }
    private fun children(parent: Uri, tree: Uri): Map<String, Pair<Uri, String>> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val result = linkedMapOf<String, Pair<Uri, String>>()
        resolver.query(query, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) result[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)) to c.getString(2)
        } ?: throw IOException("无法读取保存目录")
        return result
    }
    @Synchronized private fun saveDocument(source: File, file: IncomingFile, tree: Uri): Uri {
        val parts = LocalSendProtocol.safePath(file.name)
        val session = source.relativeTo(inbox).invariantSeparatorsPath.substringBefore('/') + "|" + tree
        if (documentSession != session) { documentSession = session; documentParents.clear() }
        var parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        var prefix = ""
        for (part in parts.dropLast(1)) {
            prefix += "/$part"
            val cached = documentParents[prefix]
            if (cached != null) { parent = cached; continue }
            val existing = children(parent, tree)
            val found = existing[part]
            parent = if (found?.second == DocumentsContract.Document.MIME_TYPE_DIR) found.first else {
                val name = uniqueName(part, existing.keys)
                DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name) ?: throw IOException()
            }
            documentParents[prefix] = parent
        }
        val name = uniqueName(parts.last(), children(parent, tree).keys)
        val target = DocumentsContract.createDocument(resolver, parent, file.mime.ifBlank { "application/octet-stream" }, name) ?: throw IOException()
        try {
            resolver.openOutputStream(target, "w")?.use { out -> source.inputStream().use { it.copyTo(out) } } ?: throw IOException()
            return target
        } catch (e: Exception) { runCatching { DocumentsContract.deleteDocument(resolver, target) }; throw e }
    }
    fun saveText(text: String, output: Uri) {
        resolver.openOutputStream(output, "w")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: throw IOException("无法保存文本")
    }
    fun clearTemporary(item: ShareItem) { item.temporary?.takeIf { it.canonicalPath.startsWith(outgoing.canonicalPath + File.separator) }?.delete() }
    companion object {
        fun uniqueName(name: String, existing: Set<String>): String {
            if (name !in existing) return name
            val index = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            val base = name.substring(0, index)
            val extension = name.substring(index)
            var n = 2
            while ("$base ($n)$extension" in existing) n++
            return "$base ($n)$extension"
        }
    }
}
