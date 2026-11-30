package com.lanbing.smsforwarder.localsend

import android.content.Context
import androidx.core.content.FileProvider
import com.lanbing.smsforwarder.Constants
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalSendFirstReceiveTest {
    private class Fixture : Closeable {
        val context = RuntimeEnvironment.getApplication()
        val sender = LocalSendSecurityTest.identity("first-receive-sender")
        val own = LocalSendSecurityTest.identity("first-receive-owner")
        val executor = Executors.newSingleThreadExecutor()
        val manager: LocalSendManager
        init {
            FileProvider().attachInfo(context, checkNotNull(context.packageManager.resolveContentProvider(context.packageName + ".localsend.files", android.content.pm.PackageManager.GET_META_DATA)))
            context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
            context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE).edit().clear()
                .putBoolean("auto_trusted", true).putString("trusted_${sender.fingerprint}", "Known sender").commit()
            ShadowStatFs.registerStats(context.filesDir.path, 4096, 1_000_000, 1_000_000)
            manager = LocalSendManager(context) { own }
            manager.startBlocking(); manager.setReceiving(true)
            waitFor { manager.state.value.receiving }
        }
        fun post(method: String, body: String): okhttp3.Response = LocalSendTls.client(sender, own.fingerprint).newCall(Request.Builder()
            .url("https://127.0.0.1:${manager.state.value.port}/api/localsend/v2/$method").post(body.toRequestBody()).build()).execute()
        fun prepare(text: String? = null) = executor.submit<okhttp3.Response> {
            val file = JSONObject().put("id", "file").put("fileName", "file.txt").put("size", text?.toByteArray()?.size ?: 3)
                .put("fileType", if (text == null) "application/octet-stream" else "text/plain")
            if (text != null) file.put("preview", text)
            post("prepare-upload", JSONObject().put("info", JSONObject().put("alias", "Known sender").put("port", 53317).put("protocol", "https"))
                .put("files", JSONObject().put("file", file)).toString())
        }
        override fun close() { manager.stop(); executor.shutdownNow() }
    }
    @Test fun evenTrustedFilesWaitForAChosenDirectoryAndManualAcceptanceTheFirstTime() {
        Fixture().use { f ->
            val response = f.prepare()
            waitFor { f.manager.state.value.incoming != null }
            assertFalse(response.isDone)
            f.manager.accept(setOf("file"))
            assertFalse(response.isDone)
            assertTrue(f.manager.state.value.results.isEmpty())
            f.manager.setDestination(null)
            assertFalse("Choosing a folder must not also accept files", response.isDone)
            f.manager.accept(setOf("file"))
            val session = response.get(10, TimeUnit.SECONDS).use { assertEquals(200, it.code); JSONObject(it.body!!.string()) }
            val query = "?sessionId=${session.getString("sessionId")}&fileId=file&token=${session.getJSONObject("files").getString("file") }"
            f.post("upload$query", "abc").use { assertEquals(200, it.code) }
            assertEquals("abc", f.context.contentResolver.openInputStream(f.manager.state.value.results.single().uri!!)!!.bufferedReader().use { it.readText() })
            // Subsequent files retain the user's already-enabled trusted-device policy.
            val next = f.prepare().get(10, TimeUnit.SECONDS).use { assertEquals(200, it.code); JSONObject(it.body!!.string()) }
            f.post("cancel?sessionId=${next.getString("sessionId")}", "").close()
        }
    }
    @Test fun aTextMessageCanBeAcceptedWithoutSelectingAFileDirectory() {
        Fixture().use { f ->
            val response = f.prepare("普通文本")
            waitFor { f.manager.state.value.incoming != null }
            assertFalse(f.manager.state.value.destinationConfigured)
            assertFalse(response.isDone)
            f.manager.accept(setOf("file"))
            response.get(10, TimeUnit.SECONDS).use { assertEquals(204, it.code) }
            assertEquals("普通文本", f.manager.state.value.results.single().text)
            assertFalse(f.manager.state.value.destinationConfigured)
        }
    }
    companion object {
        private fun waitFor(condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!condition()) { assertTrue("Receive state did not settle", System.nanoTime() < deadline); Thread.sleep(20) }
        }
    }
}
