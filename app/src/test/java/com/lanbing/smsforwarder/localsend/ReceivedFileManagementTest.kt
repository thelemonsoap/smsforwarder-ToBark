package com.lanbing.smsforwarder.localsend

import android.content.Context
import androidx.core.content.FileProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class ReceivedFileManagementTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE)
    private lateinit var files: List<File>
    @Before fun setup() {
        registerReceivedFileProvider(context)
        prefs.edit().clear().commit()
        val inbox = File(context.filesDir, "localsend/inbox").apply { mkdirs() }
        files = (0..4).map { File(inbox, "$it.txt").apply { writeText("file $it") } }
        val results = JSONArray()
        files.forEachIndexed { index, file -> results.put(JSONObject().put("id", "$index").put("name", file.name).put("mime", "text/plain").put("size", file.length())
            .put("uri", FileProvider.getUriForFile(context, "${context.packageName}.localsend.files", file).toString())) }
        prefs.edit().putString("history", JSONArray().put(JSONObject().put("id", "history").put("incoming", true).put("peer", "测试设备")
            .put("names", JSONArray(files.map { it.name })).put("bytes", 20).put("status", "已完成").put("time", 100).put("results", results)).toString()).commit()
    }
    @Test fun hidingPersistsWithoutDeletingAFileOrBackfillingTheRecentWindow() {
        val manager = LocalSendManager(context)
        val recent = recentReceivedFileSlots(manager.state.value)
        assertTrue("Old files use their saved transfer time", recent.all { it.receivedAt == 100L })
        manager.hideReceivedFile(recent[1])
        assertEquals(listOf("4.txt", "2.txt"), visibleRecentReceivedFiles(manager.state.value).map { it.name })
        assertTrue(files[3].exists())
        assertEquals(listOf("4.txt", "2.txt"), visibleRecentReceivedFiles(LocalSendManager(context).state.value).map { it.name })
        assertTrue(recentReceivedFileSlots(LocalSendManager(context).state.value).all { it.receivedAt == 100L })
    }
    @Test fun deletingRemovesTheActualFileAndKeepsItsSlotAcrossReopening() = runBlocking {
        val manager = LocalSendManager(context)
        manager.deleteReceivedFile(recentReceivedFileSlots(manager.state.value).first()).join()
        assertFalse(files[4].exists())
        assertEquals(listOf("3.txt", "2.txt"), visibleRecentReceivedFiles(manager.state.value).map { it.name })
        assertEquals(listOf("3.txt", "2.txt"), visibleRecentReceivedFiles(LocalSendManager(context).state.value).map { it.name })
        assertTrue(manager.state.value.deletingReceivedUris.isEmpty())
    }
    @Test fun failedDeletionDoesNotHideAStillRecordedFile() = runBlocking {
        val manager = LocalSendManager(context)
        files[4].delete()
        manager.deleteReceivedFile(recentReceivedFileSlots(manager.state.value).first()).join()
        assertTrue(manager.state.value.deletedReceivedUris.isEmpty())
        assertEquals(3, visibleRecentReceivedFiles(manager.state.value).size)
        assertTrue(manager.state.value.deletingReceivedUris.isEmpty())
    }
}
