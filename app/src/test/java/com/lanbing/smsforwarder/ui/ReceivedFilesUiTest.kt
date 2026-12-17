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
import com.lanbing.smsforwarder.localsend.LocalSendState
import androidx.compose.runtime.mutableStateOf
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
            SharedResult(id = "$index", name = name, mime = "application/octet-stream", size = 123, uri = Uri.parse("content://files/$index"), receivedAt = 1_700_000_000_000L + index * 60_000)
        }
        val opened = mutableListOf<String>(); var shared = false
        rule.setContent { LiquidGlassTheme(dark = true) { ReceivedFilesCard(LocalSendState(results = files), { opened += it.name }, {}, {}, {}, { shared = true }) } }
        files.forEach { file ->
            val time = "接收于 ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(file.receivedAt))}"
            rule.onNodeWithText(time).assertIsDisplayed()
            val nameBounds = rule.onNodeWithText(file.name, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val timeBounds = rule.onNodeWithText(time, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("Receipt time belongs below the filename", timeBounds.top >= nameBounds.bottom)
        }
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
                Box(Modifier.width(280.dp)) { ReceivedFilesCard(LocalSendState(results = files), { opened = it.id }, {}, {}, {}, {}) }
            }
        } }
        rule.onNodeWithTag("received-file-60").assertIsDisplayed().performClick()
        assertEquals("60", opened)
        rule.onNodeWithTag("received-file-57").assertDoesNotExist()
        rule.onNodeWithText("查看全部").assertIsDisplayed()
    }
    @Test fun hideAndConfirmedDeleteKeepTheOriginalThreeSlotsAndViewAllRemainsAvailable() {
        val files = (0..4).map { index -> SharedResult(id = "$index", name = "文件$index.txt", mime = "text/plain", size = 2, uri = Uri.parse("content://files/$index")) }
        val state = mutableStateOf(LocalSendState(results = files)); var deleted = 0; var viewed = 0
        rule.setContent { LiquidGlassTheme(dark = true) { ReceivedFilesCard(state.value, {},
            { file -> state.value = state.value.copy(hiddenReceivedUris = state.value.hiddenReceivedUris + file.uri.toString()) },
            { file -> deleted++; state.value = state.value.copy(deletedReceivedUris = state.value.deletedReceivedUris + file.uri.toString()) },
            { viewed++ }, {}) } }
        rule.onNodeWithTag("received-file-4").performTouchInput { longClick() }
        rule.onNodeWithText("隐藏").performClick()
        rule.onNodeWithText("已接收的文件 · 2").assertExists()
        rule.onNodeWithTag("received-file-4").assertDoesNotExist()
        rule.onNodeWithTag("received-file-1").assertDoesNotExist()
        rule.onNodeWithTag("received-file-3").performTouchInput { longClick() }
        rule.onNodeWithText("删除").performClick()
        assertEquals(0, deleted)
        rule.onNodeWithText("取消").performClick(); assertEquals(0, deleted)
        rule.onNodeWithTag("received-file-3").performTouchInput { longClick() }
        rule.onNodeWithText("删除").performClick()
        rule.onNodeWithText("删除文件？").assertExists()
        rule.onNodeWithText("删除").performClick(); assertEquals(1, deleted)
        rule.onNodeWithText("已接收的文件 · 1").assertExists()
        rule.onNodeWithTag("received-file-1").assertDoesNotExist()
        rule.onNodeWithText("查看全部").performClick(); assertEquals(1, viewed)
    }
    @Test fun collapseAndExpandResizeTheCardOverTimeInsteadOfSnapping() {
        val file = SharedResult(id = "file", name = "测试.pdf", mime = "application/pdf", size = 3, uri = Uri.parse("content://files/pdf"))
        rule.setContent { LiquidGlassTheme(dark = true) { ReceivedFilesCard(LocalSendState(results = listOf(file)), {}, {}, {}, {}, {}) } }
        fun height() = rule.onNodeWithTag("received-files-card").fetchSemanticsNode().boundsInRoot.height
        val full = height()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("收起").performClick()
        rule.mainClock.advanceTimeBy(96); rule.waitForIdle(); val shrinking = height()
        rule.mainClock.advanceTimeBy(400); rule.waitForIdle(); val collapsed = height()
        assertTrue("Collapse must have an intermediate height", full > shrinking && shrinking > collapsed)
        rule.onNodeWithText("展开").performClick()
        rule.mainClock.advanceTimeBy(96); rule.waitForIdle(); val growing = height()
        rule.mainClock.advanceTimeBy(400); rule.waitForIdle()
        assertTrue("Expand must have an intermediate height", collapsed < growing && growing < height())
        rule.mainClock.autoAdvance = true
    }
}
