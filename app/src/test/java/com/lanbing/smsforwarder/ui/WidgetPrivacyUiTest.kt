package com.lanbing.smsforwarder.ui

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.widget.SentMessageStore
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
@Config(sdk = [34], qualifiers = "zh-rCN-w264dp-h840dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetPrivacyUiTest {
    @get:Rule val rule = createComposeRule()
    @Test fun visibilitySwitchPersistsAndRemainsAccessibleWithLargeText() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("widget_last_sent", Context.MODE_PRIVATE).edit().clear().commit()
        lateinit var root: View
        rule.setContent {
            val density = LocalDensity.current
            val view = LocalView.current
            SideEffect { root = view.rootView }
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                LiquidGlassTheme(dark = true, reducedTransparency = true) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                            ServiceWidgetCard()
                        }
                    }
                }
            }
        }
        val toggle = rule.onNodeWithContentDescription("显示最近推送正文")
        toggle.performScrollTo().assertIsOn().performClick()
        toggle.assertIsOff()
        assertFalse(SentMessageStore.isContentVisible(context))
        toggle.performClick().assertIsOn()
        assertTrue(SentMessageStore.isContentVisible(context))
        toggle.performClick().assertIsOff()
        rule.runOnIdle {
            val bitmap = HardwareSnapshot.capture(root)
            File("build/widget-previews/privacy-settings.png").apply { parentFile!!.mkdirs() }
                .outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
    }
}
