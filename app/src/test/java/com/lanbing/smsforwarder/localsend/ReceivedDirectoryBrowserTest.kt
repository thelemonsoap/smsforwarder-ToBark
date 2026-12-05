package com.lanbing.smsforwarder.localsend

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class ReceivedDirectoryBrowserTest {
    @Test fun privateInboxUsesTheSystemRootIntentInsteadOfOpeningDownloads() {
        val context = RuntimeEnvironment.getApplication()
        val intent = ReceivedDirectoryBrowser.viewIntent(context, null)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(DocumentsContract.Root.MIME_TYPE_ITEM, intent.type)
        assertEquals(listOf("root", "inbox"), intent.data!!.pathSegments)
        assertEquals(ReceivedDocumentsProvider.authority(context), intent.data!!.authority)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }
    @Test fun selectedDirectoryAndPickerKeepTheExactTreeScope() {
        val context = RuntimeEnvironment.getApplication()
        val tree = Uri.parse("content://files.documents/tree/primary%3ADocuments")
        val intent = ReceivedDirectoryBrowser.viewIntent(context, tree)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertEquals("*/*", intent.type)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val picker = ReceivedDirectoryBrowser.pickerIntent(context, tree)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.action)
        if (Build.VERSION.SDK_INT >= 26) {
            val initial = picker.getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI)!!
            assertEquals(tree, DocumentsContract.buildTreeDocumentUri(initial.authority!!, DocumentsContract.getTreeDocumentId(initial)))
            assertEquals("primary:Documents", DocumentsContract.getDocumentId(initial))
        }
        try { ReceivedDirectoryBrowser.viewIntent(context, Uri.parse("https://example.test")); fail("Only content tree URIs") }
        catch (_: IllegalArgumentException) { }
    }
}
