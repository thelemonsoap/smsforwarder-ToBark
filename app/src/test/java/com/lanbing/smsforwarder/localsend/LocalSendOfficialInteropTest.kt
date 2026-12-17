package com.lanbing.smsforwarder.localsend

import android.content.Context
import androidx.core.content.FileProvider
import com.lanbing.smsforwarder.Constants
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.util.concurrent.TimeUnit

/** Uses the unmodified upstream binary, not another copy of this implementation.
 * Set LOCALSEND_CLI to an official CLI executable to enable these desktop checks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [DocumentsQueryShadow::class])
class LocalSendOfficialInteropTest {
    private fun binary(): String {
        val path = System.getenv("LOCALSEND_CLI").orEmpty()
        assumeTrue("Optional official CLI executable is not configured", File(path).isFile)
        return path
    }
    private val context get() = RuntimeEnvironment.getApplication()
    private fun manager(): LocalSendManager {
        val authority = context.packageName + ".localsend.files"
        FileProvider().attachInfo(context, checkNotNull(context.packageManager.resolveContentProvider(authority, android.content.pm.PackageManager.GET_META_DATA)))
        context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(Constants.PREF_PRIVACY_AGREED, true).commit()
        val alias = "SMSForwarder-Interop-${java.util.UUID.randomUUID().toString().take(8)}"
        com.lanbing.smsforwarder.utils.DeviceNameSettings.save(context, alias)
        context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE).edit().clear().putString("alias", alias).putBoolean("gallery", false).commit()
        ShadowStatFs.registerStats(context.filesDir.path, 4096, 1_000_000, 1_000_000)
        return LocalSendManager(context) { LocalSendSecurityTest.identity("SMSForwarder-Interop") }.also { it.setDestination(null); it.startBlocking() }
    }
    private fun waitFor(reason: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40)
        while (!condition()) { if (System.nanoTime() > deadline) fail(reason); Thread.sleep(50) }
    }
    private fun output(name: String) = File("build/localsend-interop/$name").absoluteFile.apply { parentFile!!.mkdirs() }

    @Test fun officialClientSendsUnicodeTextAndAFolderToAndroidCore() {
        val cli = binary()
        val manager = manager()
        manager.setReceiving(true)
        waitFor("Reception did not start") { manager.state.value.receiving }
        val processes = mutableListOf<Process>()
        try {
            fun send(vararg arguments: String) {
                val log = output("official-to-android-${processes.size}.log")
                val builder = ProcessBuilder(listOf(cli, "--alias", "Official-Sender-Interop", "--port", "54832", "send", "--to", manager.state.value.alias) + arguments)
                builder.environment()["XDG_CONFIG_HOME"] = output("sender-config").path
                val process = builder.redirectErrorStream(true).redirectOutput(log).start().also(processes::add)
                waitFor("Official sender did not offer: ${log.readText()}") { manager.state.value.incoming != null || !process.isAlive }
                val incoming = manager.state.value.incoming
                assertNotNull("${log.readText()}", incoming)
                manager.accept(incoming!!.files.map { it.id }.toSet())
                assertTrue("${log.readText()}", process.waitFor(40, TimeUnit.SECONDS))
                assertEquals(log.readText(), 0, process.exitValue())
            }
            val text = "你好，LocalSend 🔑\nhttps://api.day.app/interop-example/"
            send("--text", text)
            assertEquals(text, manager.state.value.results.single().text)
            manager.clearResults()
            val folder = output("fixture-official/旅行").apply { mkdirs() }
            val bytes = ByteArray(300_000) { (it % 251).toByte() }
            File(folder, "照片").mkdirs()
            File(folder, "照片/original.jpg").writeBytes(bytes)
            File(folder, "说明.txt").writeText("保持文件夹结构")
            val beforeReceiving = System.currentTimeMillis()
            send(folder.path)
            val results = manager.state.value.results
            assertEquals(setOf("旅行/照片/original.jpg", "旅行/说明.txt"), results.map { it.name }.toSet())
            assertArrayEquals(bytes, context.contentResolver.openInputStream(results.first { it.name.endsWith(".jpg") }.uri!!)!!.use { it.readBytes() })
            assertTrue(manager.state.value.history.take(2).all { it.status == "已完成" })
            assertTrue(results.all { it.receivedAt in beforeReceiving..System.currentTimeMillis() })
            waitFor("Per-file receive times were not saved") {
                val saved = org.json.JSONArray(context.getSharedPreferences("localsend_preferences_v1", Context.MODE_PRIVATE).getString("history", "[]"))
                    .optJSONObject(0)?.optJSONArray("results")
                saved != null && saved.length() == results.size && (0 until saved.length()).all { saved.getJSONObject(it).has("receivedAt") }
            }
            val restored = LocalSendManager(context).state.value.history.first().results
            assertEquals(results.associate { it.uri to it.receivedAt }, restored.associate { it.uri to it.receivedAt })
        } finally { processes.filter { it.isAlive }.forEach { it.destroyForcibly() }; manager.stop() }
    }

    @Test fun androidCoreSendsTextAndFolderFilesToOfficialClient() {
        val cli = binary()
        val destination = output("official-received-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val peerLog = output("official-receiver.log")
        val helper = File("../scripts/localsend-test-peer.py").absoluteFile
        val peer = ProcessBuilder("/usr/bin/python3", helper.path, cli, output("receiver-config").path, destination.path, peerLog.path)
            .redirectErrorStream(true).redirectOutput(output("peer-driver.log")).start()
        val manager = manager()
        try {
            waitFor("Official receiver did not start") { peerLog.exists() && peerLog.readText().contains("Official-CLI-Interop") }
            manager.manual("127.0.0.1:54831")
            waitFor("Official receiver was not registered: ${peerLog.readText()}") { manager.state.value.peers.any { it.port == 54831 } }
            val target = manager.state.value.peers.first { it.port == 54831 }
            val text = "Android 到官方客户端：你好 🔑"
            manager.addText(text)
            manager.send(listOf(target))
            waitFor("Text send did not finish") { manager.state.value.progress?.finished == true }
            assertNull(peerLog.readText(), manager.state.value.progress?.error)
            assertTrue(peerLog.readText().contains(text))
            manager.clearSelection()
            val folder = File(context.cacheDir, "interop-outgoing").apply { mkdirs() }
            val bytes = ByteArray(260_000) { (it % 239).toByte() }
            File(folder, "media").mkdirs()
            File(folder, "media/original.mp4").writeBytes(bytes)
            File(folder, "readme.txt").writeText("原文件与目录结构")
            val provider = LocalSendFolderTest.Provider().apply { root = folder; attachInfo(context, android.content.pm.ProviderInfo().apply { authority = "test.localsend.documents"; exported = true; grantUriPermissions = true; readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = readPermission; applicationInfo = RuntimeEnvironment.getApplication().applicationInfo }) }
            org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("test.localsend.documents", provider)
            val tree = android.provider.DocumentsContract.buildTreeDocumentUri("test.localsend.documents", "root")
            manager.addFolder(tree, false)
            waitFor("File selection did not finish") { !manager.state.value.busy && manager.state.value.selected.isNotEmpty() }
            var previous = manager.state.value.progress?.id
            manager.send(listOf(target))
            waitFor("File send did not finish") { manager.state.value.progress?.let { it.id != previous && it.finished } == true }
            assertNull(peerLog.readText(), manager.state.value.progress?.error)
            // CLI 1.19.0 intentionally flattens save paths; the wire paths must still be intact.
            assertTrue(peerLog.readText().contains("interop-outgoing/media/original.mp4"))
            val received = destination.resolve("original.mp4")
            waitFor("Official receiver did not save the original bytes") { received.isFile }
            assertArrayEquals(bytes, received.readBytes())
            assertEquals("原文件与目录结构", destination.resolve("readme.txt").readText())
            manager.clearSelection()
            val largeText = "长文本 🔑\n".repeat(3000)
            manager.addText(largeText)
            previous = manager.state.value.progress?.id
            manager.send(listOf(target))
            waitFor("Large text send did not finish") { manager.state.value.progress?.let { it.id != previous && it.finished } == true }
            assertNull(peerLog.readText(), manager.state.value.progress?.error)
            assertEquals(largeText, destination.resolve("文本消息.txt").readText())
        } finally { manager.stop(); peer.destroy(); peer.waitFor(5, TimeUnit.SECONDS); if (peer.isAlive) peer.destroyForcibly() }
    }
}
