package com.lanbing.smsforwarder.ui

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.localsend.SharedResult
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w393dp-h852dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReceivedFilesUiTest {
    @get:Rule val rule = createComposeRule()
    @Test fun fileRowsOpenDirectlyAndCollapsingDoesNotDeleteThem() {
        val files = listOf("收到的应用.apk", "收到的文档.pdf").mapIndexed { index, name ->
            SharedResult(id = "$index", name = name, mime = "application/octet-stream", size = 123, uri = Uri.parse("content://files/$index"))
        }
        val opened = mutableListOf<String>(); var shared = false
        rule.setContent { LiquidGlassTheme(dark = true) { ReceivedFilesCard(files, { opened += it.name }, { shared = true }) } }
        rule.onNodeWithText("安装").performClick()
        rule.onNodeWithText("收到的文档.pdf").performClick()
        assertEquals(files.map { it.name }, opened)
        rule.onNodeWithText("收起").performClick()
        rule.onNodeWithText("收到的文档.pdf").assertDoesNotExist()
        rule.onNodeWithText("展开").performClick()
        rule.onNodeWithText("收到的文档.pdf").assertIsDisplayed()
        rule.onNodeWithText("添加到发送列表").performClick(); assertTrue(shared)
    }
    @Test fun longFileNamesAndManyResultsStillAllowOpeningWithLargeText() {
        val files = (0..60).map { index -> SharedResult(id = "$index", name = "很长的接收文件名称与子目录/$index.apk", mime = "application/zip", size = 100, uri = Uri.parse("content://files/$index")) }
        var opened: String? = null
        rule.setContent { LiquidGlassTheme(dark = true) {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                Box(Modifier.width(280.dp)) { ReceivedFilesCard(files, { opened = it.id }, {}) }
            }
        } }
        rule.onNodeWithTag("received-files-list").performScrollToIndex(60)
        rule.onNodeWithTag("received-file-60").assertIsDisplayed().performClick()
        assertEquals("60", opened)
    }
}
