package com.lanbing.smsforwarder.ui

import android.graphics.Bitmap
import android.view.View
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.Channel
import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.localsend.LocalSendManager
import com.lanbing.smsforwarder.localsend.LocalSendState
import com.lanbing.smsforwarder.localsend.LocalPeer
import com.lanbing.smsforwarder.localsend.IncomingFile
import com.lanbing.smsforwarder.localsend.IncomingOffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w393dp-h852dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalSendUiTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var root: View
    private fun manager() = LocalSendManager(RuntimeEnvironment.getApplication())
    private fun content(chrome: Int? = null, body: @Composable () -> Unit) {
        rule.setContent {
            val view = LocalView.current
            SideEffect { root = view.rootView }
            LiquidGlassTheme(dark = true) {
                if (chrome == null) body() else androidx.compose.material3.Scaffold(
                    modifier = Modifier.liquidBackdrop(), containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    topBar = { LiquidAppHeader(false, {}, localSend = chrome == 1) }, bottomBar = { LiquidNavigationBar(chrome, {}) }
                ) { padding -> CompositionLocalProvider(LocalGlassInsets provides padding) { Box(Modifier.fillMaxSize().liquidContentBackdrop()) { body() } } }
            }
        }
    }
    private fun capture(name: String) {
        rule.mainClock.advanceTimeBy(700)
        rule.waitForIdle()
        lateinit var image: Bitmap
        rule.runOnIdle {
            val window = android.view.inspector.WindowInspector.getGlobalWindowViews().lastOrNull { it !== root && it.isAttachedToWindow && it.width > 0 && it.height > 0 } ?: root
            image = HardwareSnapshot.capture(window)
        }
        File("build/localsend-previews/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Test fun fourContentTypesRemainTappableWithLargeTextOnNarrowScreens() {
        val pressed = mutableSetOf<String>()
        content {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                Box(Modifier.width(264.dp).padding(12.dp)) { LocalSendContentChoices({ pressed += "media" }, { pressed += "text" }, { pressed += "file" }, { pressed += "folder" }) }
            }
        }
        listOf("媒体", "文本", "文件", "文件夹").forEach { rule.onNodeWithText(it).assertIsDisplayed().performClick() }
        assertEquals(setOf("media", "text", "file", "folder"), pressed)
        capture("content-choices-narrow-large-text")
    }
    @Test fun barkImportRequiresNamingAndExplicitKeyRoleBeforeSaving() {
        val manager = manager()
        manager.receiveSharedText("https://api.day.app/demo/\nKey: 0123456789abcdef0123456789abcdef")
        var imported: Triple<String, String, String>? = null
        content { LocalSendDialogs(manager, emptyList(), { name, target, key -> imported = Triple(name, target, key); Channel("new", name, ChannelType.GENERIC_WEBHOOK, target) }, {}) }
        rule.onNodeWithText("检测到 Bark 配置").assertExists()
        capture("bark-import-prompt")
        rule.onNodeWithText("导入通道").performClick()
        rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithText("保存并继续配置").assertIsNotEnabled()
        rule.onNode(hasSetTextAction() and hasText("通道名称 · 必填")).performTextReplacement("我的 iPhone")
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("保存并继续配置").assertIsNotEnabled()
        rule.onNodeWithText("正文加密密钥").performScrollTo().performClick()
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("保存并继续配置").assertIsEnabled()
        capture("bark-import-naming")
        rule.onNodeWithText("保存并继续配置").performClick()
        rule.mainClock.advanceTimeBy(300)
        assertEquals("我的 iPhone", imported!!.first)
        assertEquals("https://api.day.app/demo/", imported!!.second)
        assertEquals("0123456789abcdef0123456789abcdef", imported!!.third)
        rule.onNodeWithText("通道已添加").assertExists()
    }
    @Test fun ordinaryTextDoesNotOpenBarkImport() {
        val manager = manager()
        manager.receiveSharedText("明天十点见")
        content { LocalSendDialogs(manager, emptyList(), { _, _, _ -> fail("No import expected"); null }, {}) }
        rule.onNodeWithText("检测到 Bark 配置").assertDoesNotExist()
    }
    @Test fun nativeSendPageShowsMediaTextFilesAndFolders() {
        val manager = manager()
        manager.addText("要分享的普通文本")
        content(chrome = 1) { LocalSendTransferPage(manager, false, {}, {}) }
        listOf("媒体", "文本", "文件", "文件夹").forEach { rule.onNodeWithText(it).assertIsDisplayed() }
        rule.onNodeWithText("手动连接设备").assertExists()
        rule.onNodeWithTag("localsend-scan-connect").assertExists()
        capture("send-native")
    }
    @Test fun nativeReceivePageKeepsReceptionOffUntilEnabled() {
        val manager = manager()
        manager.setAlias("我的 Android")
        content(chrome = 1) { LocalSendTransferPage(manager, true, {}, {}) }
        rule.onNodeWithText("允许接收").assertIsDisplayed()
        rule.onNodeWithTag("localsend-show-receive-qr").assertExists()
        assertFalse(manager.state.value.receiving)
        capture("receive-native")
    }
    @Test fun receiveQrExplainsConnectionScopeAndKeepsThePinAndContentOut() {
        val state = LocalSendState(alias = "我的 Android", running = true, receiving = true,
            port = 53317, addresses = listOf("192.168.1.4"), fingerprint = "a".repeat(64), pinEnabled = true)
        content { LocalSendReceiveCodeDialog(state, {}) }
        rule.onNodeWithTag("localsend-receive-qr").assertIsDisplayed()
        rule.onNodeWithText("192.168.1.4:53317").assertIsDisplayed()
        rule.onNodeWithText("其他客户端需支持此设备连接码", substring = true).assertExists()
        capture("receive-qr-native")
        rule.onNodeWithText("复制连接地址").performScrollTo().assertIsDisplayed()
    }
    @Test fun mergedTransferPageSwitchesModesAndKeepsSelectedFiles() {
        val manager = manager()
        manager.addText("待发送内容")
        content(chrome = 1) {
            var receiving by remember { mutableStateOf(false) }
            LocalSendTransferPage(manager, receiving, { receiving = it }, {})
        }
        rule.onNodeWithText("对方设备需安装 LocalSend 或支持相关协议", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("file-transfer-mode-send").assertIsSelected()
        rule.onNodeWithTag("file-transfer-mode-receive").performClick().assertIsSelected()
        rule.onNodeWithText("允许接收").assertIsDisplayed()
        assertFalse(manager.state.value.receiving)
        rule.onNodeWithTag("file-transfer-mode-send").performClick().assertIsSelected()
        rule.onNodeWithText("添加内容").assertIsDisplayed()
        assertEquals("待发送内容", manager.state.value.selected.single().text)
        rule.onNodeWithTag("dock-tab-1", useUnmergedTree = true).assertIsSelected()
        rule.onNodeWithTag("dock-tab-4", useUnmergedTree = true).assertDoesNotExist()
    }
    @Test fun firstFileNeedsAnExplicitDirectoryChoiceAndStillAsksForAcceptance() {
        val offer = IncomingOffer("first-file", LocalPeer("192.168.1.2", alias = "我的 Mac", fingerprint = "a".repeat(64)),
            listOf(IncomingFile("file", "资料/说明.txt", 8, "text/plain")))
        var accepted: Set<String>? = null
        var pickerOpened = false
        content {
            var state by remember { mutableStateOf(LocalSendState()) }
            LocalSendIncomingDialog(offer, state, { pickerOpened = true },
                { state = state.copy(destinationConfigured = true, gallery = false) },
                { ids, _ -> accepted = ids }, {})
        }
        rule.onNodeWithTag("localsend-destination-setup").assertIsDisplayed()
        rule.onNodeWithText("接收").assertIsNotEnabled()
        capture("first-receive-directory")
        rule.onNodeWithText("选择保存目录").performClick()
        assertTrue(pickerOpened)
        // A cancelled picker returns no directory and leaves the original confirmation pending.
        rule.onNodeWithText("接收").assertIsNotEnabled()
        rule.onNodeWithText("使用应用内接收文件夹").performScrollTo().performClick()
        rule.onNodeWithTag("localsend-destination-setup").assertDoesNotExist()
        rule.onNodeWithText("接收").assertIsEnabled()
        assertNull(accepted)
        rule.onNodeWithText("接收").performClick()
        assertEquals(setOf("file"), accepted)
    }

    @Test fun plainTextDoesNotAskForAFileDirectory() {
        val offer = IncomingOffer("text", LocalPeer("192.168.1.2", alias = "我的 Mac", fingerprint = "a".repeat(64)),
            listOf(IncomingFile("message", "message.txt", 5, "text/plain")), message = "hello")
        var accepted = false
        content { LocalSendIncomingDialog(offer, LocalSendState(), { fail("No picker expected") }, { fail("No directory choice expected") }, { _, _ -> accepted = true }, {}) }
        rule.onNodeWithTag("localsend-destination-setup").assertDoesNotExist()
        rule.onNodeWithText("接收").assertIsEnabled().performClick()
        assertTrue(accepted)
    }
    @Test @Config(qualifiers = "zh-rCN-w840dp-h360dp-land-xhdpi")
    fun landscapeKeepsTheHeaderAndModeBannerCompactWhileBothModesRemainUsable() {
        val manager = manager()
        content(chrome = 1) {
            var receiving by remember { mutableStateOf(false) }
            LocalSendTransferPage(manager, receiving, { receiving = it }, {})
        }
        rule.onNodeWithTag("transfer-compact-heading").assertIsDisplayed()
        rule.onNodeWithText("允许接收").assertDoesNotExist()
        rule.onNodeWithText("添加内容").assertIsDisplayed()
        val header = rule.onNodeWithTag("app-header").fetchSemanticsNode().boundsInRoot
        val banner = rule.onNodeWithTag("file-transfer-mode-banner").fetchSemanticsNode().boundsInRoot
        val dock = rule.onNodeWithTag("navigation-dock", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(header.height < 130f); assertTrue(banner.height < 110f); assertTrue(dock.height < 130f)
        val icons = (0..3).map { rule.onNodeWithTag("dock-icon-$it", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.size }
        assertEquals(1, icons.toSet().size)
        capture("landscape-send")
        rule.onNodeWithTag("file-transfer-mode-receive").performClick()
        rule.onNodeWithText("允许接收").assertIsDisplayed()
        capture("landscape-receive")
    }
    @Test fun mediaOpensTheSystemPhotoPickerDirectlyAndAudioHasItsOwnPicker() {
        var launched: android.content.Intent? = null
        val context = RuntimeEnvironment.getApplication()
        val owner = object : androidx.activity.result.ActivityResultRegistryOwner {
            override val activityResultRegistry = object : androidx.activity.result.ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: androidx.activity.result.contract.ActivityResultContract<I, O>, input: I,
                    options: androidx.core.app.ActivityOptionsCompat?) { launched = contract.createIntent(context, input) }
            }
        }
        val manager = manager()
        content { CompositionLocalProvider(androidx.activity.compose.LocalActivityResultRegistryOwner provides owner) { LocalSendSendPage(manager) } }
        rule.onNodeWithTag("localsend-content-媒体").performClick()
        assertEquals(android.provider.MediaStore.ACTION_PICK_IMAGES, launched?.action)
        assertTrue(launched!!.getIntExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX, 0) > 1)
        launched = null
        rule.onNodeWithTag("localsend-pick-audio").performClick()
        assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT, launched?.action)
        assertEquals("audio/*", launched?.getStringArrayExtra(android.content.Intent.EXTRA_MIME_TYPES)?.single())
    }
}
