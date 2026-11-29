package com.lanbing.smsforwarder.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.Channel
import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.localsend.*
import com.lanbing.smsforwarder.utils.BarkEncryption
import com.lanbing.smsforwarder.utils.WebhookSender
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Received text is interpreted only after explicit acceptance, never from an unsolicited preview. */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun LocalSendDialogs(
    manager: LocalSendManager, channels: List<Channel>,
    onImport: (String, String, String) -> Channel?, onOpenChannel: (Channel) -> Unit
) {
    val state by manager.state.collectAsState()
    var candidate by remember { mutableStateOf<BarkImportCandidate?>(null) }
    var stage by remember { mutableStateOf(0) }
    val handled = remember { mutableSetOf<String>() }
    val textResult = state.results.singleOrNull()?.takeIf { it.text != null }
    LaunchedEffect(textResult?.id) {
        if (textResult != null && handled.add(textResult.id)) {
            BarkImportParser.parse(textResult.text.orEmpty())?.let { candidate = it; stage = 0 }
        }
    }
    LaunchedEffect(state.importRequest) {
        state.importRequest?.let { candidate = it; stage = 0; manager.consumeBarkImport() }
    }
    val incoming = state.incoming
    if (incoming != null && candidate == null) {
        var selected by remember(incoming.id) { mutableStateOf(incoming.files.map { it.id }.toSet()) }
        var rememberDevice by remember(incoming.id) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = manager::reject, title = { Text("${incoming.peer.alias} 想分享内容") }, text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (incoming.peer.trusted) "HTTPS · 已确认设备" else "HTTPS · 首次连接，请核对来源", style = MaterialTheme.typography.bodySmall)
                if (!incoming.peer.trusted) Text(incoming.peer.fingerprint.chunked(8).joinToString(" "), style = MaterialTheme.typography.bodySmall)
                if (incoming.message != null) {
                    Text("一段纯文本，接受后查看。", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text("${incoming.files.size} 个文件 · ${shareSize(incoming.files.sumOf { it.size })}", style = MaterialTheme.typography.bodyMedium)
                    incoming.files.forEach { file -> Row(Modifier.fillMaxWidth().toggleable(file.id in selected, onValueChange = { value -> selected = if (value) selected + file.id else selected - file.id }), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(file.id in selected, null)
                        Column(Modifier.weight(1f).padding(vertical = 6.dp)) { Text(file.name, style = MaterialTheme.typography.bodyMedium); Text(shareSize(file.size), style = MaterialTheme.typography.bodySmall) }
                    } }
                }
                Text("保存到${state.destination}；同名文件另存副本。", style = MaterialTheme.typography.bodySmall)
                if (!incoming.peer.trusted) Row(Modifier.toggleable(rememberDevice, onValueChange = { rememberDevice = it }), verticalAlignment = Alignment.CenterVertically) { Checkbox(rememberDevice, null); Text("我已核对并记住这台设备", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f)) }
            }
        }, confirmButton = { TextButton(onClick = { if (rememberDevice) manager.trust(incoming.peer); manager.accept(selected) }, enabled = selected.isNotEmpty()) { Text("接收") } }, dismissButton = { TextButton(onClick = manager::reject) { Text("拒绝") } })
    }
    state.outboundPinRequired?.let { peer ->
        var value by remember(peer.id) { mutableStateOf("") }
        AlertDialog(onDismissRequest = manager::dismissPin, title = { Text("接收端需要 PIN") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Text("请输入 ${peer.alias} 的 LocalSend 接收 PIN。", style = MaterialTheme.typography.bodyMedium); OutlinedTextField(value, { value = it.take(16) }, visualTransformation = PasswordVisualTransformation(), label = { Text("接收 PIN") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        }, confirmButton = { TextButton(onClick = { manager.providePin(value) }, enabled = value.isNotBlank()) { Text("继续发送") } }, dismissButton = { TextButton(onClick = manager::dismissPin) { Text("取消") } })
    }
    candidate?.let { initial ->
        var name by remember(initial) { mutableStateOf("") }
        var server by remember(initial) { mutableStateOf(initial.server) }
        var deviceKey by remember(initial) { mutableStateOf(initial.deviceKey) }
        var encryptionKey by remember(initial) { mutableStateOf(initial.encryptionKey) }
        var role by remember(initial) { mutableStateOf("") }
        var saveError by remember(initial) { mutableStateOf<String?>(null) }
        var saved by remember(initial) { mutableStateOf<Channel?>(null) }
        var allowDuplicate by remember(initial) { mutableStateOf(false) }
        val target = runCatching { BarkImportCandidate(server.trim(), deviceKey.trim()).target() }.getOrNull()
        val cleanTarget = target?.takeIf { WebhookSender.isSecureBarkUrl(it) }
        val duplicate = cleanTarget?.let { address -> channels.find { it.type == ChannelType.GENERIC_WEBHOOK &&
            it.target.toHttpUrlOrNull()?.toString()?.trimEnd('/') == address.toHttpUrlOrNull()?.toString()?.trimEnd('/') } }
        val keyValid = encryptionKey.isEmpty() || BarkEncryption.isValidKey(encryptionKey)
        val nameConflict = channels.any { it.name.trim().equals(name.trim(), true) }
        val valid = name.isNotBlank() && !nameConflict && cleanTarget != null && keyValid && (initial.ambiguousKey.isEmpty() || role.isNotEmpty()) && (duplicate == null || allowDuplicate)
        val formHeight = (LocalConfiguration.current.screenHeightDp * .52f).coerceIn(160f, 420f).dp
        if (stage == 0) AlertDialog(onDismissRequest = { candidate = null }, title = { Text("检测到 Bark 配置") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("要把收到的文本添加为推送通道吗？")
                Text("服务器：${initial.server}", style = MaterialTheme.typography.bodyMedium)
                Text("设备 Key：${if (initial.deviceKey.isNotEmpty()) "已识别 · ••••••" else "需要补充"}", style = MaterialTheme.typography.bodySmall)
                Text("加密密钥：${if (initial.ambiguousKey.isNotEmpty()) "需要确认 Key 的用途" else if (initial.encryptionKey.isNotEmpty()) "已识别，默认遮蔽" else "未提供，可稍后配置"}", style = MaterialTheme.typography.bodySmall)
                Text("导入后先保存为待配置通道，不会自动创建转发规则或发送测试消息。", style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { TextButton(onClick = { stage = 1 }) { Text("导入通道") } }, dismissButton = { TextButton(onClick = { candidate = null }) { Text("仅查看文本") } })
        if (stage == 1) ModalBottomSheet(onDismissRequest = { candidate = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
            Column(Modifier.fillMaxWidth().imePadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("命名 Bark 通道", style = MaterialTheme.typography.headlineSmall)
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = formHeight).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                OutlinedTextField(name, { name = it.take(64); saveError = null }, label = { Text("通道名称 · 必填") }, placeholder = { Text("例如 我的 iPhone") }, singleLine = true, isError = name.isNotBlank() && nameConflict, modifier = Modifier.fillMaxWidth())
                if (name.isNotBlank() && nameConflict) Text("已有相同名称，请换一个名称。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(server, { server = it; saveError = null }, label = { Text("HTTPS 服务器") }, supportingText = { Text("例如 https://api.day.app，不含设备 Key 或其他路径") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                initial.warning?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (initial.ambiguousKey.isNotEmpty()) {
                    Text("收到的 Key 用于什么？", style = MaterialTheme.typography.titleSmall)
                    listOf("device" to "推送设备 Key", "encryption" to "正文加密密钥").forEach { (id, label) -> Row(Modifier.fillMaxWidth().selectable(role == id, role = Role.RadioButton, onClick = { role = id; if (id == "device") { deviceKey = initial.ambiguousKey; encryptionKey = initial.encryptionKey } else encryptionKey = initial.ambiguousKey }), verticalAlignment = Alignment.CenterVertically) { RadioButton(role == id, null); Text(label, Modifier.weight(1f)) } }
                }
                OutlinedTextField(deviceKey, { deviceKey = it; saveError = null }, label = { Text("设备 Key · 必填") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(encryptionKey, { encryptionKey = it; saveError = null }, label = { Text("加密密钥 · 可稍后配置") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, isError = !keyValid, modifier = Modifier.fillMaxWidth())
                if (!keyValid) Text("加密密钥需要 32 个可打印 ASCII 字符。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (cleanTarget == null) Text("请确认服务器和设备 Key，当前仅支持 HTTPS 根路径的 Bark 地址。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (duplicate != null && !allowDuplicate) {
                    Text("已有相同地址的通道：${duplicate.name}。不会覆盖原有密钥。", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { candidate = null; onOpenChannel(duplicate) }) { Text("查看现有通道") }
                    TextButton(onClick = { allowDuplicate = true }) { Text("仍要另存新通道") }
                }
                Text("保存后继续到通道设置，在 iPhone 设置相同密钥并测试，确认后再启用。", style = MaterialTheme.typography.bodySmall)
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { candidate = null }) { Text("取消") }
                TextButton(onClick = { val result = onImport(name.trim(), cleanTarget!!, encryptionKey); if (result == null) saveError = "保存失败，请检查系统密钥库后重试" else { saved = result; stage = 2 } }, enabled = valid) { Text("保存并继续配置") }
            }
            }
        }
        if (stage == 2) AlertDialog(onDismissRequest = { candidate = null }, title = { Text("通道已添加") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Text(saved?.name.orEmpty()); Text("通道当前暂停发送。请继续配置或核对加密密钥，主动测试并在 iPhone 确认正文解密，再保存启用。", style = MaterialTheme.typography.bodyMedium); Text("需要转发短信时，再到设置中的关键词规则关联此通道。", style = MaterialTheme.typography.bodySmall) }
        }, confirmButton = { TextButton(onClick = { saved?.let(onOpenChannel); candidate = null }) { Text("继续配置") } }, dismissButton = { TextButton(onClick = { candidate = null }) { Text("完成") } })
    }
}
