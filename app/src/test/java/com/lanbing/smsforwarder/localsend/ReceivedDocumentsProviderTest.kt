package com.lanbing.smsforwarder.localsend

import android.content.pm.ProviderInfo
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class ReceivedDocumentsProviderTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var provider: ReceivedDocumentsProvider
    private val inbox get() = File(context.filesDir, "localsend/inbox")
    @Before fun setup() {
        registerReceivedFileProvider(context)
        inbox.deleteRecursively()
        provider = Robolectric.buildContentProvider(ReceivedDocumentsProvider::class.java).create().get()
    }
    @Test fun filesManagerSeesCompletedSessionContentsButNotStagingOrPrivateAppData() {
        val session = File(inbox, UUID.randomUUID().toString()).apply { mkdirs() }
        File(session, "完整文件.pdf").writeText("pdf bytes")
        File(session, ".part-${UUID.randomUUID()}").writeText("partial bytes")
        File(context.filesDir, "private-key-fixture").writeText("not exposed")
        val names = mutableListOf<String>()
        provider.queryChildDocuments(ReceivedDocumentsProvider.ROOT_ID, null, null as String?).use { cursor ->
            while (cursor.moveToNext()) names += cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME))
        }
        assertEquals(listOf("完整文件.pdf"), names)
        provider.queryRoots(null).use { cursor -> assertTrue(cursor.moveToFirst()); assertEquals("iForwarder 接收文件", cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Root.COLUMN_TITLE))) }
    }
    @Test fun traversalOtherRootsStagingAndSymbolicLinksCannotBeOpened() {
        val part = File(inbox, ".part-${UUID.randomUUID()}").apply { writeText("partial") }
        val outside = File(context.filesDir, "outside-fixture").apply { writeText("private") }
        Files.createSymbolicLink(File(inbox, "alias.txt").toPath(), outside.toPath())
        listOf("inbox:../outside-fixture", "inbox:/outside-fixture", "other:outside-fixture", "inbox:${part.name}", "inbox:alias.txt", "inbox:missing.txt").forEach { id ->
            try { provider.openDocument(id, "r", null); fail("Should reject $id") } catch (_: FileNotFoundException) { }
        }
        assertFalse(provider.isChildDocument("inbox", "inbox:alias.txt"))
    }
    @Test fun readOnlyFilesCanBeReadAndDeletedWithoutAllowingRootDeletionOrWrites() {
        val file = File(inbox, "测试.txt").apply { writeText("exact bytes") }
        val id = provider.idForFile(file)
        assertTrue(provider.isChildDocument("inbox", id))
        ParcelFileDescriptor.AutoCloseInputStream(provider.openDocument(id, "r", null)).use { assertEquals("exact bytes", String(it.readBytes())) }
        try { provider.openDocument(id, "rw", null); fail("No writes") } catch (_: FileNotFoundException) { }
        try { provider.deleteDocument("inbox"); fail("No root deletion") } catch (_: FileNotFoundException) { }
        provider.deleteDocument(id); assertFalse(file.exists())
    }
}
