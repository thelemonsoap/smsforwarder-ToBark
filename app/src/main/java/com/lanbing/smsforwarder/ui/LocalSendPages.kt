@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.lanbing.smsforwarder.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.R
import com.lanbing.smsforwarder.localsend.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable fun LocalSendLifecycle(manager: LocalSendManager, visible: Boolean) {
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    val latest by rememberUpdatedState(visible)
    LaunchedEffect(visible, owner) { manager.visible(visible && owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) }
    DisposableEffect(owner, manager) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) manager.visible(latest)
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) manager.visible(false)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); manager.visible(false) }
    }
}

@Composable fun LocalSendIcon(receiving: Boolean? = null, tint: Color = LocalContentColor.current, modifier: Modifier = Modifier) {
    Box(modifier.size(30.dp)) {
        Icon(painterResource(R.drawable.localsend_logo), contentDescription = null, tint = tint, modifier = Modifier.fillMaxSize())
        if (receiving != null) Surface(shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.align(Alignment.BottomEnd).size(11.dp)) {
            Icon(if (receiving) Icons.Outlined.CallReceived else Icons.Outlined.CallMade, contentDescription = null, tint = tint)
        }
    }
}

internal fun shareSize(size: Long): String = when {
    size >= 1_000_000_000 -> String.format(Locale.getDefault(), "%.1f GB", size / 1_000_000_000.0)
    size >= 1_000_000 -> String.format(Locale.getDefault(), "%.1f MB", size / 1_000_000.0)
    size >= 1000 -> String.format(Locale.getDefault(), "%.1f KB", size / 1000.0)
    else -> "$size B"
}
private fun mediaIcon(mime: String): ImageVector = when {
    mime.startsWith("image/") -> Icons.Outlined.Image
    mime.startsWith("video/") -> Icons.Outlined.Videocam
    mime.startsWith("audio/") -> Icons.Outlined.AudioFile
    mime == "text/plain" -> Icons.Outlined.TextFields
    else -> Icons.Outlined.InsertDriveFile
}
@Composable private fun ShareCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val compact = compactLandscape()
    LiquidCard(Modifier.fillMaxWidth().then(modifier)) { Column(Modifier.padding(if (compact) 12.dp else 17.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp), content = content) }
}
@Composable private fun ShareFileRow(name: String, detail: String, icon: ImageVector, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.size(40.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = MaterialTheme.typography.bodyMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}
@Composable private fun ShareError(state: LocalSendState, manager: LocalSendManager) {
    state.error?.let { message -> ShareCard {
        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!state.running) TextButton(onClick = manager::refresh, modifier = Modifier.testTag("localsend-retry-connection")) { Text("重试连接") }
            TextButton(onClick = manager::clearError) { Text("知道了") }
        }
    } }
}
@Composable fun LocalSendTransferPage(
    manager: LocalSendManager, receiving: Boolean,
    onReceivingChange: (Boolean) -> Unit, onSettings: () -> Unit
) {
    val insets = LocalGlassInsets.current
    Column(Modifier.fillMaxSize()) {
        val compact = compactLandscape()
        Column(Modifier.fillMaxWidth().padding(top = insets.calculateTopPadding() + if (compact) 2.dp else 12.dp,
            start = 16.dp, end = 16.dp, bottom = if (compact) 4.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (compact) Row(Modifier.fillMaxWidth().testTag("transfer-compact-heading"),
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("LocalSend · 分享给附近的设备", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text("对方设备需安装 LocalSend 或支持相关协议", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                LocalSendModeSwitch(receiving, onReceivingChange, Modifier.width(240.dp))
            } else {
                LiquidPageHeading("传输", "LocalSend · 分享给附近的设备\n对方设备需安装 LocalSend 或支持相关协议")
                LocalSendModeSwitch(receiving, onReceivingChange, Modifier.fillMaxWidth())
            }
        }
        Box(Modifier.weight(1f)) {
            CompositionLocalProvider(LocalGlassInsets provides PaddingValues(bottom = insets.calculateBottomPadding())) {
                if (receiving) LocalSendReceivePage(manager, onSettings, showHeading = false)
                else LocalSendSendPage(manager, showHeading = false)
            }
        }
    }
}

@Composable private fun LocalSendModeSwitch(receiving: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier) {
    Surface(modifier.testTag("file-transfer-mode-banner"), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(4.dp).selectableGroup()) {
            listOf(false to "发送", true to "接收").forEach { (mode, title) ->
                val selected = receiving == mode
                Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                    .selectable(selected, role = Role.Tab, onClick = { onChange(mode) })
                    .heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag(if (mode) "file-transfer-mode-receive" else "file-transfer-mode-send"), contentAlignment = Alignment.Center) {
                    Text(title, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable fun LocalSendSendPage(manager: LocalSendManager, showHeading: Boolean = true) {
    val context = LocalContext.current
    val state by manager.state.collectAsState()
    var peerIds by remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(state.preferredPeerId) { state.preferredPeerId?.let { peerIds = peerIds + it; manager.consumePreferredPeer(it) } }
    val scan = rememberLocalSendScanner(manager)
    var textDialog by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var folderDialog by remember { mutableStateOf(false) }
    var zip by remember { mutableStateOf(false) }
    var confirmPeers by remember { mutableStateOf<List<LocalPeer>>(emptyList()) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri -> runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        manager.addUris(uris)
    }
    val pickMedia = rememberLocalSendMediaPicker(manager)
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let {
        runCatching { context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        manager.addFolder(it, zip)
    } }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = glassPagePadding(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (showHeading) item { LiquidPageHeading("传输", "LocalSend · 分享给附近的设备\n对方设备需安装 LocalSend 或支持相关协议") }
        if (state.error != null) item { ShareError(state, manager) }
        state.progress?.takeIf { !it.incoming }?.let { progress -> item { LocalSendProgressCard(progress, manager) } }
        item { ShareCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("添加内容", style = MaterialTheme.typography.titleMedium)
                Text("发送原文件", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LocalSendContentChoices(onMedia = pickMedia,
                onText = { text = ""; textDialog = true }, onFile = { files.launch(arrayOf("*/*")) }, onFolder = { zip = false; folderDialog = true })
            TextButton(onClick = { files.launch(arrayOf("audio/*")) }, modifier = Modifier.testTag("localsend-pick-audio")) { Icon(Icons.Outlined.AudioFile, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("选择音频") }
            if (state.busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("正在读取所选内容…", style = MaterialTheme.typography.bodySmall) }
            if (state.selected.isEmpty()) Text("支持多选照片、视频、音频和文件。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else {
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("已选 ${state.selected.size} 项 · ${shareSize(state.selected.sumOf { it.size })}", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = manager::clearSelection, enabled = state.progress?.finished != false) { Text("清空") }
                }
                Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                    state.selected.forEach { item -> ShareFileRow(if (item.text != null) "文本消息" else item.name, shareSize(item.size), if (item.name.contains('/')) Icons.Outlined.Folder else mediaIcon(item.mime)) {
                        IconButton(onClick = { manager.removeItem(item.id) }, enabled = state.progress?.finished != false) { Icon(Icons.Outlined.Close, "移除 ${item.name}") }
                    } }
                }
            }
        } }
        item { ShareCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("附近的设备", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = manager::refresh) { Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp)); Text("查找") }
            }
            Text("设备需要处在可互通的同一网络，并打开 LocalSend。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!state.running && state.error == null) Text("正在准备 HTTPS 连接…", style = MaterialTheme.typography.bodySmall)
            state.peers.forEach { peer ->
                Row(Modifier.fillMaxWidth().toggleable(peer.id in peerIds, role = Role.Checkbox, onValueChange = { selected -> peerIds = if (selected) peerIds + peer.id else peerIds - peer.id }).padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(if (peer.deviceType == "mobile") Icons.Outlined.PhoneAndroid else Icons.Outlined.Computer, null, Modifier.size(27.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(1f)) { Text(peer.alias, style = MaterialTheme.typography.titleMedium); Text(if (peer.trusted) "已确认设备 · HTTPS" else "首次连接 · HTTPS", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Checkbox(peer.id in peerIds, null)
                }
            }
            if (state.peers.isEmpty() && state.running) Text("暂未发现设备，可刷新、扫码或手动输入地址。", style = MaterialTheme.typography.bodyMedium)
            state.discoveryMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            OutlinedButton(onClick = scan, modifier = Modifier.fillMaxWidth().testTag("localsend-scan-connect")) {
                Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("扫码连接")
            }
            OutlinedButton(onClick = { manual = true }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.AddLink, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("手动连接设备") }
        } }
        item {
            val peers = state.peers.filter { it.id in peerIds }
            Column(verticalArrangement = Arrangement.spacedBy(7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Button(onClick = { confirmPeers = peers }, enabled = state.selected.isNotEmpty() && peers.isNotEmpty() && !state.busy && state.progress?.finished != false,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (peers.isEmpty()) "选择设备后发送" else "发送到 ${peers.size} 台设备") }
                Text("对方接受后开始传输", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (textDialog) AlertDialog(onDismissRequest = { textDialog = false }, title = { Text("发送文本") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(text, { text = it }, label = { Text("文字或链接") }, modifier = Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 280.dp))
            TextButton(onClick = { val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager; clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.let { text = it } }) { Text("粘贴剪贴板") }
        }
    }, confirmButton = { TextButton(onClick = { manager.addText(text); textDialog = false }, enabled = text.isNotBlank()) { Text("添加文本") } }, dismissButton = { TextButton(onClick = { textDialog = false }) { Text("取消") } })
    if (manual) AlertDialog(onDismissRequest = { manual = false }, title = { Text("手动连接设备") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Text("输入对方 LocalSend 显示的局域网 IP，可附加端口。", style = MaterialTheme.typography.bodyMedium); OutlinedTextField(address, { address = it }, label = { Text("例如 192.168.1.24:53317") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
    }, confirmButton = { TextButton(onClick = { manager.manual(address.trim()); manual = false }, enabled = address.isNotBlank()) { Text("连接") } }, dismissButton = { TextButton(onClick = { manual = false }) { Text("取消") } })
    if (folderDialog) AlertDialog(onDismissRequest = { folderDialog = false }, title = { Text("分享文件夹") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Text("会递归读取你选择的文件夹，保留相对目录结构。官方协议不发送空目录。", style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth().toggleable(zip, onValueChange = { zip = it }), verticalAlignment = Alignment.CenterVertically) { Checkbox(zip, null); Text("打包 ZIP，保留空目录", modifier = Modifier.weight(1f)) }
        }
    }, confirmButton = { TextButton(onClick = { folderDialog = false; folder.launch(null) }) { Text("选择文件夹") } }, dismissButton = { TextButton(onClick = { folderDialog = false }) { Text("取消") } })
    if (confirmPeers.isNotEmpty()) {
        var confirmed by remember(confirmPeers) { mutableStateOf(confirmPeers.all { it.trusted }) }
        var rememberDevice by remember(confirmPeers) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { confirmPeers = emptyList() }, title = { Text("确认接收设备") }, text = {
            Column(Modifier.heightIn(max = 370.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                confirmPeers.forEach { peer -> Text(peer.alias, style = MaterialTheme.typography.titleMedium); Text(if (peer.trusted) "证书与已确认设备一致" else "首次连接，请与对方核对设备及证书指纹", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer { Text(peer.fingerprint.chunked(8).joinToString(" "), style = MaterialTheme.typography.bodySmall) }
                }
                if (confirmPeers.any { !it.trusted }) {
                    Row(Modifier.toggleable(confirmed, onValueChange = { confirmed = it }), verticalAlignment = Alignment.CenterVertically) { Checkbox(confirmed, null); Text("我已确认这些设备", Modifier.weight(1f)) }
                    Row(Modifier.toggleable(rememberDevice, onValueChange = { rememberDevice = it }), verticalAlignment = Alignment.CenterVertically) { Checkbox(rememberDevice, null); Text("记住已确认的设备", Modifier.weight(1f)) }
                }
            }
        }, confirmButton = { TextButton(onClick = { if (rememberDevice) confirmPeers.forEach { manager.trust(it) }; manager.send(confirmPeers); confirmPeers = emptyList() }, enabled = confirmed) { Text("确认发送") } }, dismissButton = { TextButton(onClick = { confirmPeers = emptyList() }) { Text("取消") } })
    }
}

@Composable internal fun LocalSendContentChoices(onMedia: () -> Unit, onText: () -> Unit, onFile: () -> Unit, onFolder: () -> Unit) {
    val density = LocalDensity.current
    BoxWithConstraints {
        val columns = if (maxWidth < 280.dp || density.fontScale > 1.2f) 2 else 4
        val options = listOf(Triple("媒体", Icons.Outlined.PermMedia, onMedia), Triple("文本", Icons.Outlined.TextFields, onText), Triple("文件", Icons.Outlined.InsertDriveFile, onFile), Triple("文件夹", Icons.Outlined.FolderOpen, onFolder))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            options.chunked(columns).forEach { row -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { (title, icon, click) -> Surface(onClick = click, modifier = Modifier.weight(1f).testTag("localsend-content-$title"), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.padding(horizontal = 5.dp, vertical = 14.dp).heightIn(min = 55.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) { Icon(icon, null, Modifier.size(25.dp)); Text(title, style = MaterialTheme.typography.bodySmall) }
                } }
            } }
        }
    }
}

@Composable fun LocalSendReceivePage(manager: LocalSendManager, onSettings: () -> Unit, showHeading: Boolean = true) {
    val state by manager.state.collectAsState()
    var aliasDialog by remember { mutableStateOf(false) }
    var showCode by remember { mutableStateOf(false) }
    if (showCode) LocalSendReceiveCodeDialog(state, onDismiss = { showCode = false })
    LaunchedEffect(state.incoming?.id) { if (state.incoming != null) showCode = false }
    var alias by remember(state.alias) { mutableStateOf(state.alias) }
    val chooseDestination = rememberLocalSendDestinationPicker(manager)
    val openFile = rememberReceivedFileOpener()
    val viewAll = rememberReceivedDirectoryOpener(manager, openFile)
    val files = remember(state.results, state.history) { recentReceivedFileSlots(state) }
    val texts = state.results.filter { it.text != null }
    val saveText = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = state.results.singleOrNull()?.text
        if (uri != null && text != null) manager.saveText(text, uri)
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = glassPagePadding(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (showHeading) item { LiquidPageHeading("传输", "LocalSend · 接收附近设备的分享\n对方设备需安装 LocalSend 或支持相关协议") }
        if (state.error != null) item { ShareError(state, manager) }
        item { ShareCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LocalSendIcon(true, tint = MaterialTheme.colorScheme.onSurface)
                Column(Modifier.weight(1f)) { Text(state.alias, style = MaterialTheme.typography.titleMedium); Text(if (state.receiving) "附近设备可以找到你" else "开启后允许附近设备分享", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                IconButton(onClick = { aliasDialog = true }) { Icon(Icons.Outlined.Edit, "修改设备名称") }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("允许接收", style = MaterialTheme.typography.titleMedium); Text("接收前会询问，可从通知中停止", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }; Switch(state.receiving, manager::setReceiving) }
            OutlinedButton(onClick = { manager.setReceiving(true); showCode = true }, modifier = Modifier.fillMaxWidth().testTag("localsend-show-receive-qr")) {
                Icon(Icons.Outlined.QrCode2, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(if (state.receiving) "显示接收二维码" else "开启接收并显示二维码")
            }
            state.addresses.take(2).forEach { Text("$it:${state.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (state.fingerprint.isNotEmpty()) SelectionContainer { Text("证书指纹：${state.fingerprint.chunked(8).joinToString(" ")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } }
        state.progress?.takeIf { it.incoming }?.let { progress -> item { LocalSendProgressCard(progress, manager) } }
        if (files.isNotEmpty()) item {
            val context = LocalContext.current
            ReceivedFilesCard(state, openFile, manager::hideReceivedFile,
                { file -> manager.deleteReceivedFile(file) { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() } },
                viewAll) { visibleRecentReceivedFiles(state).forEach(manager::addResultToSelection) }
        }
        if (texts.isNotEmpty()) {
            item { ShareCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text("最近收到的文本", style = MaterialTheme.typography.titleMedium); TextButton(onClick = manager::clearResults) { Text("收起") } }
                texts.forEach { result -> LocalSendReceivedText(result, manager) { saveText.launch("收到的文本.txt") } }
            } }
        }
        item { ShareCard {
            Text("接收偏好", style = MaterialTheme.typography.titleMedium)
            ListItem(headlineContent = { Text("保存位置") }, supportingContent = { Text(if (state.destinationConfigured) state.destination else "首次接收文件时选择") }, leadingContent = { Icon(Icons.Outlined.Folder, null) }, trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null) }, modifier = Modifier.clickable(onClick = chooseDestination), colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("媒体保存到相册"); Text(if (Build.VERSION.SDK_INT >= 29) "图片和视频；其他格式保存到文件夹" else "Android 9 及以下使用接收文件夹保存", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }; Switch(state.gallery && Build.VERSION.SDK_INT >= 29, manager::setGallery, enabled = Build.VERSION.SDK_INT >= 29) }
            TextButton(onClick = onSettings) { Text("设备、PIN 与接收确认设置") }
        } }
        item { Text("保持局域网接收会使用前台通知。iPhone 接收端请打开 LocalSend，不能保证锁屏后持续接收。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    if (aliasDialog) AlertDialog(onDismissRequest = { aliasDialog = false }, title = { Text("统一设备名称") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(alias, { alias = it.take(64) }, singleLine = true, label = { Text("设备名称") }, modifier = Modifier.fillMaxWidth())
            Text("文件传输与全部提醒共用此名称，保存后同步更新。", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(onClick = { manager.setAlias(alias); aliasDialog = false }, enabled = com.lanbing.smsforwarder.utils.DeviceNameSettings.normalize(alias).isNotBlank()) { Text("保存") } }, dismissButton = { TextButton(onClick = { aliasDialog = false }) { Text("取消") } })
}

@Composable private fun LocalSendReceivedText(result: SharedResult, manager: LocalSendManager, onSave: () -> Unit) {
    val context = LocalContext.current
    val text = result.text.orEmpty()
    val candidate = remember(result.id) { BarkImportParser.parse(text) }
    var reveal by remember(result.id) { mutableStateOf(candidate == null) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (candidate != null) "收到 Bark 配置文本" else "文本消息", style = MaterialTheme.typography.titleMedium)
        if (reveal) SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState())) }
        else Text("地址和密钥已遮蔽，可在导入时确认。", style = MaterialTheme.typography.bodySmall)
        if (candidate != null) TextButton(onClick = { reveal = !reveal }) { Text(if (reveal) "隐藏原文" else "查看原文") }
        if (remember(result.id) { BarkImportParser.parse(text, manual = true) } != null) TextButton(onClick = { manager.requestBarkImport(text) }) { Text("导入 Bark 通道") }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = {
                val clip = ClipData.newPlainText("LocalSend 文本", text)
                if (candidate != null && Build.VERSION.SDK_INT >= 24) clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
            }) { Text("复制") }
            TextButton(onClick = onSave) { Text("另存文本") }
            TextButton(onClick = { manager.addText(text) }) { Text("再次分享") }
        }
    }
}

@Composable internal fun ReceivedFilesCard(state: LocalSendState, onOpen: (SharedResult) -> Unit,
    onHide: (SharedResult) -> Unit, onDelete: (SharedResult) -> Unit, onViewAll: () -> Unit, onShare: () -> Unit) {
    val slots = remember(state.results, state.history) { recentReceivedFileSlots(state) }
    val removed = state.hiddenReceivedUris + state.deletedReceivedUris
    val count = slots.count { it.uri.toString() !in removed }
    var expanded by rememberSaveable { mutableStateOf(true) }
    var actions by remember { mutableStateOf<SharedResult?>(null) }
    var deleting by remember { mutableStateOf<SharedResult?>(null) }
    val enter = expandVertically(tween(240, easing = FastOutSlowInEasing), expandFrom = Alignment.Top) + fadeIn(tween(180))
    val exit = shrinkVertically(tween(240, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Top) + fadeOut(tween(140))
    ShareCard(Modifier.testTag("received-files-card")) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("已接收的文件 · $count", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "展开") }
        }
        AnimatedVisibility(expanded, enter = enter, exit = exit, label = "received-files-expansion") {
            Column(Modifier.fillMaxWidth().testTag("received-files-list"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("最近接收的三个文件，长按可隐藏或删除。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                slots.forEach { result -> key(result.uri.toString()) {
                    AnimatedVisibility(result.uri.toString() !in removed, enter = enter, exit = exit, label = "received-file-visibility") {
                        val busy = result.uri.toString() in state.deletingReceivedUris
                        Row(Modifier.fillMaxWidth().testTag("received-file-${result.id}")
                            .combinedClickable(enabled = !busy, onClick = { onOpen(result) }, onLongClickLabel = "隐藏或删除", onLongClick = { actions = result })
                            .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (ReceivedFileOpener.isApk(result)) Icons.Outlined.Android else mediaIcon(ReceivedFileOpener.mime(result)), null, Modifier.size(26.dp))
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(result.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Text("接收于 ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(result.receivedAt))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(result.note.ifBlank { shareSize(result.size) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                            TextButton(enabled = !busy, onClick = { onOpen(result) }) { Text(if (busy) "删除中" else if (ReceivedFileOpener.isApk(result)) "安装" else "打开") }
                        }
                    }
                } }
                if (count == 0) Text("最近三个文件已隐藏或删除。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (count > 0) TextButton(onClick = onShare, modifier = Modifier.fillMaxWidth()) { Text("添加到发送列表") }
                OutlinedButton(onClick = onViewAll, modifier = Modifier.fillMaxWidth().testTag("received-view-all")) {
                    Icon(Icons.Outlined.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("查看全部")
                }
            }
        }
    }
    actions?.let { file -> AlertDialog(onDismissRequest = { actions = null }, title = { Text(file.name, maxLines = 3) }, text = {
        Column {
            ListItem(headlineContent = { Text("隐藏") }, supportingContent = { Text("仅从最近列表隐藏，文件仍保留，不补入更早的文件。") }, leadingContent = { Icon(Icons.Outlined.VisibilityOff, null) },
                modifier = Modifier.clickable { actions = null; onHide(file) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            ListItem(headlineContent = { Text("删除", color = MaterialTheme.colorScheme.error) }, supportingContent = { Text("删除实际文件") }, leadingContent = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                modifier = Modifier.clickable { actions = null; deleting = file }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
        }
    }, confirmButton = { TextButton(onClick = { actions = null }) { Text("取消") } }) }
    deleting?.let { file -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除文件？") },
        text = { Text("${file.name}\n\n这会删除实际文件，无法撤销。") },
        confirmButton = { TextButton(onClick = { deleting = null; onDelete(file) }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } }) }
}

@Composable fun LocalSendProgressCard(progress: TransferProgress, manager: LocalSendManager) {
    ShareCard {
        Text(if (progress.error != null) "传输未完成" else progress.state, style = MaterialTheme.typography.titleMedium)
        Text(progress.peer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val ratio = if (progress.total > 0) (progress.completed.toDouble() / progress.total).coerceIn(0.0, 1.0).toFloat() else if (progress.finished) 1f else 0f
        LinearProgressIndicator(progress = ratio, modifier = Modifier.fillMaxWidth())
        Text("${shareSize(progress.completed)} / ${shareSize(progress.total)} · ${(ratio * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
        if (!progress.finished && progress.completed > 0) {
            val seconds = ((System.currentTimeMillis() - progress.started) / 1000.0).coerceAtLeast(1.0)
            val speed = (progress.completed / seconds).toLong().coerceAtLeast(1)
            val left = ((progress.total - progress.completed).coerceAtLeast(0) / speed).coerceAtMost(99 * 3600)
            Text("${shareSize(speed)}/s · 预计剩余 ${if (left >= 60) "${left / 60} 分 ${left % 60} 秒" else "$left 秒"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (progress.fileName.isNotBlank()) Text(progress.fileName, style = MaterialTheme.typography.bodySmall)
        progress.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!progress.finished) TextButton(onClick = manager::cancelTransfer) { Text("取消传输") }
            else { TextButton(onClick = manager::clearResults) { Text("收起进度") }; if (progress.error != null && !progress.incoming) TextButton(onClick = manager::retry) { Text("重试未完成项目") } }
        }
    }
}

@Composable fun LocalSendSettingsPage(manager: LocalSendManager) {
    val state by manager.state.collectAsState()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = glassPagePadding(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { LiquidPageHeading("局域网分享", "设备、接收与隐私") }
        item { DeviceNameCard() }
        item { ShareCard {
            Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("已确认设备自动接收"); Text("仅对核验并记住的设备有效，文本始终询问", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }; Switch(state.autoTrusted, manager::setAutoTrusted) }
            Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("接收需要 PIN"); Text("对方需要输入本机显示的 PIN", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }; Switch(state.pinEnabled, manager::setPinEnabled) }
            if (state.pinEnabled) SelectionContainer { Text("接收 PIN：${manager.pinValue()}", style = MaterialTheme.typography.titleMedium) }
        } }
        item { ShareCard {
            Text("已确认的设备", style = MaterialTheme.typography.titleMedium)
            val trusted = state.trustedDevices
            if (trusted.isEmpty()) Text("在发送确认中核对指纹后，可以记住设备。", style = MaterialTheme.typography.bodySmall)
            trusted.forEach { (fingerprint, alias) -> ShareFileRow(alias, fingerprint.take(16), Icons.Outlined.Devices) { TextButton(onClick = { manager.forget(fingerprint) }) { Text("忘记") } } }
        } }
        item { ShareCard { Text("HTTPS 连接独立于 Bark 推送。开启分享后会在局域网广播设备别名、型号和证书标识；所选内容只发送到确认的设备。", style = MaterialTheme.typography.bodySmall); Text("本应用实现 LocalSend 局域网协议，图标来自官方单色素材。许可可在关于页查看。", style = MaterialTheme.typography.bodySmall) } }
    }
}

@Composable fun LocalSendLogHost(manager: LocalSendManager, forwarding: @Composable () -> Unit) {
    var transfers by remember { mutableStateOf(false) }
    val insets = LocalGlassInsets.current
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(top = insets.calculateTopPadding() + 12.dp, start = 16.dp, end = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !transfers, onClick = { transfers = false }, label = { Text("转发日志") })
            FilterChip(selected = transfers, onClick = { transfers = true }, label = { Text("传输记录") })
        }
        Box(Modifier.weight(1f)) { CompositionLocalProvider(LocalGlassInsets provides PaddingValues(bottom = insets.calculateBottomPadding())) {
            if (transfers) LocalSendHistoryPage(manager) else forwarding()
        } }
    }
}
@Composable fun LocalSendHistoryPage(manager: LocalSendManager) {
    val state by manager.state.collectAsState()
    val openFile = rememberReceivedFileOpener()
    var selected by remember { mutableStateOf<TransferEntry?>(null) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = glassPagePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("传输记录", style = MaterialTheme.typography.titleLarge); TextButton(onClick = manager::clearHistory) { Text("清空记录") } } }
        if (state.history.isEmpty()) item { ShareCard { Text("还没有传输记录"); Text("这里记录收发结果，不保存文本正文和 Bark 密钥。", style = MaterialTheme.typography.bodySmall) } }
        items(state.history, key = { it.id }) { entry -> LiquidCard(Modifier.fillMaxWidth(), onClick = { selected = entry }) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${if (entry.incoming) "接收自" else "发送到"} ${entry.peer}", style = MaterialTheme.typography.titleMedium)
                Text("${entry.names.size} 项 · ${shareSize(entry.bytes)} · ${entry.status}", style = MaterialTheme.typography.bodyMedium)
                Text(SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(entry.time)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } }
    }
    selected?.let { entry -> AlertDialog(onDismissRequest = { selected = null }, title = { Text(if (entry.incoming) "接收详情" else "发送详情") }, text = {
        Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(entry.peer); Text(entry.status)
            entry.names.forEach { name -> Text(name, style = MaterialTheme.typography.bodySmall) }
            entry.results.filterNot { it.uri.toString() in state.deletedReceivedUris }.forEach { result -> TextButton(onClick = { openFile(result) }) { Text("${if (ReceivedFileOpener.isApk(result)) "安装" else "打开"} ${result.name}") } }
        }
    }, confirmButton = { TextButton(onClick = { selected = null }) { Text("关闭") } }) }
}
