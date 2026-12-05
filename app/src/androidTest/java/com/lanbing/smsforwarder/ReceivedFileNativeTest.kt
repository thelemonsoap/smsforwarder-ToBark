package com.lanbing.smsforwarder

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lanbing.smsforwarder.localsend.LocalSendManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ReceivedFileNativeTest {
    @Test fun receiveHistoryOpensApkInstallerAndPdfViewerWithoutBrowsingFolders() {
        assumeTrue(Build.MODEL.contains("SDK", true) || Build.FINGERPRINT.startsWith("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        val inbox = File(context.filesDir, "localsend/inbox").apply { deleteRecursively(); mkdirs() }
        val older = (1..2).map { File(inbox, "更早的文件$it.txt").apply { writeText("older fixture") } }
        val hidden = File(inbox, "可隐藏的文件.txt").apply { writeText("hidden fixture") }
        File(inbox, ".part-${java.util.UUID.randomUUID()}").writeText("unfinished fixture")
        File(context.filesDir, "private-sentinel-test.txt").writeText("must not be exposed")
        val apk = File(inbox, "直接安装测试.apk"); File(context.applicationInfo.sourceDir).copyTo(apk, overwrite = true)
        val pdf = File(inbox, "直接打开测试.pdf").apply { writeText("%PDF-1.4\niForwarder-Received-PDF-Fixture\n%%EOF") }
        val results = JSONArray()
        val allFiles = older + listOf(hidden, apk, pdf)
        allFiles.forEach { file -> results.put(JSONObject().put("id", file.name).put("name", file.name)
            .put("mime", "application/octet-stream").put("size", file.length())
            .put("uri", FileProvider.getUriForFile(context, "${context.packageName}.localsend.files", file).toString())) }
        val entry = JSONObject().put("id", "received-native").put("incoming", true).put("peer", "测试设备")
            .put("names", JSONArray(allFiles.map { it.name })).put("bytes", allFiles.sumOf { it.length() })
            .put("status", "接收完成").put("time", System.currentTimeMillis()).put("results", results)
        context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE).edit().clear().putString("history", JSONArray().put(entry).toString()).commit()
        val pid = android.os.Process.myPid()
        val session = checkNotNull(InstrumentationRegistry.getArguments().getString("session"))
        val verified = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val action = "${context.packageName}.NATIVE_RECEIVED_FLOW"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getStringExtra("session") == session) intent.getStringExtra("phase")?.let { verified.add(it) }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_EXPORTED)
        fun report(key: String) = instrumentation.sendStatus(2, Bundle().apply { putBoolean(key, true) })
        fun waitFor(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 80_000
            while (!condition()) { assertTrue(message, SystemClock.elapsedRealtime() < deadline); Thread.sleep(100) }
        }
        try {
            instrumentation.runOnMainSync { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
            val manager = LocalSendManager.get(context)
            assertEquals(5, manager.state.value.history.single().results.size)
            assertFalse(context.packageManager.canRequestPackageInstalls())
            report("receivedFilesReady")
            // The host alone owns UI automation; two automation connections would conflict.
            waitFor("Installer confirmation never appeared") { "installer" in verified }
            assertTrue(context.packageManager.canRequestPackageInstalls())
            report("receivedInstallerVerified")
            waitFor("Cross-app PDF read grant failed") { "pdf" in verified }
            report("receivedPdfVerified")
            report("receivedManageReady")
            waitFor("Hidden file did not leave two fixed recent slots") { "hidden" in verified }
            assertTrue(hidden.exists())
            assertEquals(listOf(pdf.name, apk.name), com.lanbing.smsforwarder.localsend.visibleRecentReceivedFiles(manager.state.value).map { it.name })
            waitFor("Confirmed deletion failed") { "deleted" in verified }
            assertFalse(apk.exists())
            assertEquals(listOf(pdf.name), com.lanbing.smsforwarder.localsend.visibleRecentReceivedFiles(manager.state.value).map { it.name })
            waitFor("File manager did not show all retained files") { "all" in verified }
            val restored = LocalSendManager(context)
            assertEquals(listOf(pdf.name), com.lanbing.smsforwarder.localsend.visibleRecentReceivedFiles(restored.state.value).map { it.name })
            report("receivedManagementVerified")
            assertEquals(pid, android.os.Process.myPid())
            assertTrue(prefs.getBoolean(Constants.PREF_PRIVACY_AGREED, false))
            assertTrue(hidden.exists() && pdf.exists() && older.all { it.exists() })
        } finally {
            context.unregisterReceiver(receiver)
            LocalSendManager.get(context).setReceiving(false)
        }
    }
}
