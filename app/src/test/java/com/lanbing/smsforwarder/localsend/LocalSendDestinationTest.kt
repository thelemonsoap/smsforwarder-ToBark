package com.lanbing.smsforwarder.localsend

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], shadows = [DocumentsQueryShadow::class])
class LocalSendDestinationTest {
    private lateinit var selectedProvider: LocalSendFolderTest.Provider
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE)
    @Before fun clear() { prefs.edit().clear().commit() }
    private fun manager() = LocalSendManager(context)
    private fun folder(): Pair<File, Uri> {
        val root = File(context.cacheDir, "接收目录-${UUID.randomUUID()}").apply { mkdirs() }
        val provider = LocalSendFolderTest.Provider().apply {
            this.root = root
            attachInfo(this@LocalSendDestinationTest.context, android.content.pm.ProviderInfo().apply {
                authority = "test.localsend.documents"; grantUriPermissions = true; exported = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = readPermission
                applicationInfo = this@LocalSendDestinationTest.context.applicationInfo
            })
        }
        ShadowContentResolver.registerProviderInternal("test.localsend.documents", provider)
        selectedProvider = provider
        return root to DocumentsContract.buildTreeDocumentUri("test.localsend.documents", "root")
    }

    @Test fun firstDirectoryChoicePersistsItsGrantAndWritesMediaToTheSelectedFolder() {
        val (directory, uri) = folder()
        val manager = manager()
        assertFalse(manager.state.value.destinationConfigured)
        manager.setDestination(uri)
        val restored = manager()
        assertTrue(restored.state.value.destinationConfigured)
        assertEquals(directory.name, restored.state.value.destination)
        assertEquals(uri.toString(), prefs.getString("destination", null))
        assertFalse(restored.state.value.gallery)
        assertTrue(context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission })
        val bytes = ByteArray(40_000) { (it % 251).toByte() }
        val part = restored.storage.temporary(UUID.randomUUID().toString(), "photo.jpg").apply { writeBytes(bytes) }
        val saved = restored.storage.finish(part, IncomingFile("photo", "photo.jpg", bytes.size.toLong(), "image/jpeg"), uri, restored.state.value.gallery)
        assertTrue("Destination: ${saved.uri}; note: ${saved.note}; provider: ${selectedProvider.failure?.stackTraceToString()}; files: ${directory.list()?.toList()}", File(directory, "photo.jpg").exists())
        assertArrayEquals(bytes, File(directory, "photo.jpg").readBytes())
    }

    @Test fun choosingPrivateInboxIsExplicitAndRememberedAfterRecreation() {
        val manager = manager()
        assertFalse(manager.state.value.destinationConfigured)
        manager.setDestination(null)
        assertFalse(prefs.contains("destination"))
        val restored = manager()
        assertTrue(restored.state.value.destinationConfigured)
        assertEquals("应用内接收文件夹", restored.state.value.destination)
        assertFalse(restored.state.value.gallery)
    }

    @Test fun anExistingDirectoryMigratesWithoutPromptingOrOverridingGalleryPreferences() {
        val (_, uri) = folder()
        prefs.edit().putString("destination", uri.toString()).putBoolean("gallery", true).commit()
        val manager = manager()
        assertTrue(manager.state.value.destinationConfigured)
        manager.setDestination(uri)
        assertTrue(manager.state.value.gallery)
        assertTrue(manager().state.value.gallery)
    }

    @Test fun invalidDirectoryDoesNotCompleteSetupOrChangeTheExistingChoice() {
        val manager = manager()
        listOf("https://example.com/folder", "file:///sdcard/Download", "content://test.localsend.documents/file/x").forEach {
            assertThrows(IllegalArgumentException::class.java) { manager.setDestination(Uri.parse(it)) }
        }
        assertFalse(manager.state.value.destinationConfigured)
        assertFalse(prefs.contains("destination_configured"))
        assertFalse(prefs.contains("destination"))
    }
}
