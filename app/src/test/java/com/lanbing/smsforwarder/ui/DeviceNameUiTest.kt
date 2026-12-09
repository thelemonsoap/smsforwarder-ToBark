package com.lanbing.smsforwarder.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.lanbing.smsforwarder.localsend.LocalSendManager
import com.lanbing.smsforwarder.utils.DeviceNameSettings
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w393dp-h852dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceNameUiTest {
    @get:Rule val rule = createComposeRule()
    @Test fun theSharedSettingsEditorSavesToTheLiveTransferNameAndRejectsBlankInput() {
        val context = RuntimeEnvironment.getApplication()
        DeviceNameSettings.save(context, "原名称")
        val manager = LocalSendManager(context)
        rule.setContent { LiquidGlassTheme(dark = true) { DeviceNameCard() } }
        rule.onNodeWithTag("device-name-save").assertIsNotEnabled()
        rule.onNodeWithTag("device-name-input").performTextReplacement(" ")
        rule.onNodeWithTag("device-name-save").assertIsNotEnabled()
        rule.onNodeWithTag("device-name-input").performTextReplacement("统一设备")
        rule.onNodeWithTag("device-name-save").performClick()
        rule.runOnIdle {
            assertEquals("统一设备", DeviceNameSettings.read(context))
            assertEquals("统一设备", manager.state.value.alias)
        }
        rule.onNodeWithTag("device-name-save").assertIsNotEnabled()
    }
}
