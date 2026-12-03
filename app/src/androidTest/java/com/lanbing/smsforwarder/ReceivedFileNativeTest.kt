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
        val inbox = File(context.filesDir, "localsend/inbox").apply { mkdirs() }
        val apk = File(inbox, "直接安装测试.apk"); File(context.applicationInfo.sourceDir).copyTo(apk, overwrite = true)
        val pdf = File(inbox, "直接打开测试.pdf").apply { writeText("%PDF-1.4\niForwarder-Received-PDF-Fixture\n%%EOF") }
        val results = JSONArray()
        listOf(apk, pdf).forEach { file -> results.put(JSONObject().put("id", file.name).put("name", file.name)
            .put("mime", "application/octet-stream").put("size", file.length())
            .put("uri", FileProvider.getUriForFile(context, "${context.packageName}.localsend.files", file).toString())) }
        val entry = JSONObject().put("id", "received-native").put("incoming", true).put("peer", "测试设备")
            .put("names", JSONArray(listOf(apk.name, pdf.name))).put("bytes", apk.length() + pdf.length())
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
            assertEquals(2, LocalSendManager.get(context).state.value.history.single().results.size)
            assertFalse(context.packageManager.canRequestPackageInstalls())
            report("receivedFilesReady")
            // The host alone owns UI automation; two automation connections would conflict.
            waitFor("Installer confirmation never appeared") { "installer" in verified }
            assertTrue(context.packageManager.canRequestPackageInstalls())
            report("receivedInstallerVerified")
            waitFor("Cross-app PDF read grant failed") { "pdf" in verified }
            report("receivedPdfVerified")
            assertEquals(pid, android.os.Process.myPid())
            assertTrue(prefs.getBoolean(Constants.PREF_PRIVACY_AGREED, false))
            assertTrue(apk.exists() && pdf.exists())
        } finally {
            context.unregisterReceiver(receiver)
            LocalSendManager.get(context).setReceiving(false)
        }
    }
}
