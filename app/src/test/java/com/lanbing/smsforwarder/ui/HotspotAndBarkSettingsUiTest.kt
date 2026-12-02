package com.lanbing.smsforwarder.ui

import android.graphics.Bitmap
import android.view.View
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.utils.HotspotSettings
import com.lanbing.smsforwarder.utils.BarkEncryption
import com.lanbing.smsforwarder.utils.TestAndroidKeyStore
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w393dp-h852dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HotspotAndBarkSettingsUiTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var root: View
    private val context get() = RuntimeEnvironment.getApplication()
    @Before fun setup() { TestAndroidKeyStore.install(); HotspotSettings.prefs(context).edit().clear().commit() }
    @After fun cleanup() { TestAndroidKeyStore.uninstall() }
    private fun content(body: @Composable () -> Unit) {
        rule.setContent {
            val view = LocalView.current; SideEffect { root = view.rootView }
            LiquidGlassTheme(dark = true) { androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) { body() }
            } }
        }
    }
    private fun capture(name: String) {
        rule.waitForIdle()
        lateinit var bitmap: Bitmap
        rule.runOnIdle { bitmap = HardwareSnapshot.capture(root) }
        File("build/v320-previews/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
    @Test fun skippedDetailsRemainOptionalAndVisibleInSettings() {
        // The first-enable text-input dialog is exercised by the real Android UI driver;
        // Robolectric 4.12.2 loops while measuring that dialog with Compose 1.6.1.
        HotspotSettings.save(context, "", "", false, enable = true)
        content { HotspotReminderCard(emptyList()) }
        rule.onNodeWithTag("hotspot-enabled").assertIsOn()
        rule.onNodeWithTag("hotspot-profile-status").assertTextContains("尚未填写热点资料", substring = true)
        rule.onNodeWithTag("hotspot-include-password").assertIsOff()
        rule.onNodeWithTag("hotspot-edit-profile").performScrollTo().assertIsDisplayed()
        capture("hotspot-settings")
    }
    @Test fun plaintextModeRequiresRiskConfirmationAndCanBeSwitchedBackOn() {
        var mode = true
        content {
            var enabled by remember { mutableStateOf(true) }
            BarkEncryptionSettings("", enabled, { mode = it; enabled = it }) {}
        }
        rule.onNodeWithTag("bark-encryption-switch").performClick()
        assertTrue(mode)
        rule.onNodeWithText("保留加密").performClick()
        assertTrue(mode)
        rule.onNodeWithTag("bark-encryption-switch").performClick()
        rule.onNodeWithTag("confirm-bark-plaintext").performClick()
        assertFalse(mode)
        rule.onNodeWithTag("bark-plaintext-warning").assertExists()
        capture("bark-plaintext-settings")
        rule.onNodeWithTag("bark-encryption-switch").performClick()
        assertTrue(mode)
        rule.onNodeWithTag("bark-plaintext-warning").assertDoesNotExist()
    }
    @Test fun encryptionGuideExplainsLocalSendAndGeneratesAValidCopyableKey() {
        var generated = ""
        content {
            var key by remember { mutableStateOf("") }
            BarkEncryptionSettings(key) { key = it; generated = it }
        }
        rule.onNodeWithText("如何开启加密").assertExists()
        rule.onNodeWithText("传输 → 发送 → 文本", substring = true).assertExists()
        rule.onNodeWithText("生成新密钥").performScrollTo().performClick()
        assertTrue(BarkEncryption.isValidKey(generated))
        rule.onNodeWithText("复制").performScrollTo().performClick()
        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        assertEquals(generated, clipboard.primaryClip!!.getItemAt(0).text.toString())
    }
}
