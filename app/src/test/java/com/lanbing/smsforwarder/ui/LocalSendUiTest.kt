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
                    topBar = { LiquidAppHeader(false, {}) }, bottomBar = { LiquidNavigationBar(chrome, {}) }
                ) { padding -> CompositionLocalProvider(LocalGlassInsets provides padding) { Box(Modifier.fillMaxSize().liquidContentBackdrop()) { body() } } }
            }
        }
    }
    private fun capture(name: String) {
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
        content(chrome = 1) { LocalSendSendPage(manager) }
        listOf("媒体", "文本", "文件", "文件夹").forEach { rule.onNodeWithText(it).assertIsDisplayed() }
        rule.onNodeWithText("手动连接设备").assertExists()
        capture("send-native")
    }
    @Test fun nativeReceivePageKeepsReceptionOffUntilEnabled() {
        val manager = manager()
        manager.setAlias("我的 Android")
        content(chrome = 2) { LocalSendReceivePage(manager, {}) }
        rule.onNodeWithText("允许接收").assertIsDisplayed()
        assertFalse(manager.state.value.receiving)
        capture("receive-native")
    }
}
