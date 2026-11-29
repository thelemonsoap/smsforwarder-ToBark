package com.lanbing.smsforwarder.localsend

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], shadows = [DocumentsQueryShadow::class])
class LocalSendFolderTest {
    class Provider : DocumentsProvider() {
        lateinit var root: File
        var failure: Throwable? = null
        override fun onCreate() = true
        private fun file(id: String): File = if (id == "root") root else File(root, id.removePrefix("root/"))
        override fun isChildDocument(parentDocumentId: String, documentId: String) = file(documentId).canonicalPath.startsWith(file(parentDocumentId).canonicalPath + File.separator)
        private fun id(file: File) = if (file == root) "root" else "root/" + file.relativeTo(root).invariantSeparatorsPath
        private fun cursor(files: List<File>, projection: Array<out String>?): Cursor {
            val columns = projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE)
            return MatrixCursor(columns).apply { files.forEach { f -> addRow(columns.map { column -> when (column) {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> id(f)
                DocumentsContract.Document.COLUMN_DISPLAY_NAME -> f.name
                DocumentsContract.Document.COLUMN_MIME_TYPE -> if (f.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"
                DocumentsContract.Document.COLUMN_SIZE -> if (f.isDirectory) 0L else f.length()
                else -> 0
            } }.toTypedArray()) } }
        }
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))
        override fun queryDocument(documentId: String, projection: Array<out String>?) = cursor(listOf(file(documentId)), projection)
        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?) = cursor(file(parentDocumentId).listFiles()?.toList().orEmpty(), projection)
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?) = ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
            val target = File(file(parentDocumentId), displayName)
            if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) check(target.mkdir()) else check(target.createNewFile())
            return id(target)
        }
        override fun deleteDocument(documentId: String) { file(documentId).deleteRecursively() }
        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? =
            try { super.call(method, arg, extras) } catch (e: Exception) { failure = e; throw e }
    }
    private fun provider(): Pair<Provider, Uri> {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.cacheDir, "shared-${UUID.randomUUID()}").apply { mkdirs() }
        val provider = Provider().apply {
            this.root = root
            attachInfo(context, android.content.pm.ProviderInfo().apply { authority = "test.localsend.documents"; grantUriPermissions = true; exported = true; readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = readPermission; applicationInfo = context.applicationInfo })
        }
        ShadowContentResolver.registerProviderInternal("test.localsend.documents", provider)
        ShadowStatFs.registerStats(context.filesDir.path, 4096, 1_000_000, 1_000_000)
        return provider to DocumentsContract.buildTreeDocumentUri("test.localsend.documents", "root")
    }
    @Test fun selectedFolderPreservesNestedPathsAndZipIncludesEmptyDirectories() {
        val (provider, tree) = provider()
        File(provider.root, "nested").mkdirs()
        File(provider.root, "empty").mkdirs()
        val bytes = ByteArray(130_000) { (it % 251).toByte() }
        File(provider.root, "nested/original.bin").writeBytes(bytes)
        val storage = LocalSendStorage(RuntimeEnvironment.getApplication())
        val selected = storage.folder(tree, false)
        assertEquals(listOf("${provider.root.name}/nested/original.bin"), selected.map { it.name })
        assertArrayEquals(bytes, storage.input(selected.single()).use { it.readBytes() })
        val zip = storage.folder(tree, true).single()
        val names = mutableListOf<String>()
        ZipInputStream(storage.input(zip)).use { input -> while (true) { val entry = input.nextEntry ?: break; names += entry.name; if (!entry.isDirectory) assertArrayEquals(bytes, input.readBytes()) } }
        assertTrue(names.contains("${provider.root.name}/empty/"))
        assertTrue(names.contains("${provider.root.name}/nested/original.bin"))
        storage.clearTemporary(zip)
        assertFalse(zip.temporary!!.exists())
    }
    @Test fun destinationNameConflictsKeepOneFolderAndDoNotOverwriteFiles() {
        val (provider, tree) = provider()
        File(provider.root, "trip").writeText("existing file")
        val storage = LocalSendStorage(RuntimeEnvironment.getApplication())
        val session = UUID.randomUUID().toString()
        listOf("trip/one.txt", "trip/two.txt", "trip/one.txt").forEachIndexed { index, name ->
            val part = storage.temporary(session, name).apply { writeText("content-$index") }
            val result = storage.finish(part, IncomingFile("file-$index", name, part.length(), "text/plain"), tree, false)
            assertEquals(provider.failure?.stackTraceToString(), "", result.note)
        }
        assertEquals("existing file", File(provider.root, "trip").readText())
        assertEquals("content-0", File(provider.root, "trip (2)/one.txt").readText())
        assertEquals("content-1", File(provider.root, "trip (2)/two.txt").readText())
        assertEquals("content-2", File(provider.root, "trip (2)/one (2).txt").readText())
    }
}

/** Robolectric calls the provider directly, skipping Android's legacy-to-Bundle transport bridge. */
@org.robolectric.annotation.Implements(DocumentsProvider::class)
class DocumentsQueryShadow : org.robolectric.shadows.ShadowContentProvider() {
    @org.robolectric.annotation.RealObject lateinit var provider: DocumentsProvider
    @org.robolectric.annotation.Implementation(minSdk = 26)
    fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? =
        provider.query(uri, projection, android.os.Bundle().apply { sortOrder?.let { putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, it) } }, null)
}
