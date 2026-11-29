package com.lanbing.smsforwarder.ui

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.view.inspector.WindowInspector
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import com.lanbing.smsforwarder.*
import com.lanbing.smsforwarder.utils.BarkEncryption
import com.lanbing.smsforwarder.utils.ChannelLoader
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h840dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BarkEncryptionUiTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var root: View
    private fun openEncryptionEditor(fontScale: Float) {
        rule.setContent {
            val density = LocalDensity.current
            val view = LocalView.current
            var key by remember { mutableStateOf("") }
            SideEffect { root = view.rootView }
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                LiquidGlassTheme(dark = true, reducedTransparency = true) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Bark 加密设置")
                            BarkEncryptionSettings(key) { key = it }
                        }
                    }
                }
            }
        }
        rule.onNodeWithText("生成新密钥").performScrollTo()
        rule.onNodeWithText("生成新密钥").performClick()
        val field = rule.onNodeWithText("加密密钥")
        val first = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue(BarkEncryption.isValidKey(first))
        rule.onNodeWithText("生成新密钥").performClick()
        val second = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue(BarkEncryption.isValidKey(second))
        assertNotEquals(first, second)
        rule.onNodeWithText("隐藏").performScrollTo()
        rule.onNodeWithText("隐藏").performClick()
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        rule.onNodeWithText("复制").performScrollTo()
        rule.onNodeWithText("复制").assertIsDisplayed()
        // Ensure the key field and generation controls remain reachable in the scrollable dialog.
        field.performScrollTo()
        field.assertIsDisplayed()
        lateinit var bitmap: Bitmap
        rule.runOnIdle {
            val window = WindowInspector.getGlobalWindowViews().lastOrNull {
                it !== root && it.isAttachedToWindow && it.width > 0 && it.height > 0
            } ?: root
            bitmap = HardwareSnapshot.capture(window)
        }
        File("build/encryption-previews/editor-$fontScale.png").apply { parentFile!!.mkdirs() }
            .outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun editorGeneratesAndMasksIndependentKeys() = openEncryptionEditor(1f)
    @Test @Config(qualifiers = "zh-rCN-w264dp-h840dp-xhdpi")
    fun encryptionEditorRemainsUsableOnNarrowScreensWithLargeText() = openEncryptionEditor(1.5f)
}
