package com.lanbing.smsforwarder.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.localsend.IncomingOffer
import com.lanbing.smsforwarder.localsend.LocalSendState

@Composable internal fun LocalSendIncomingDialog(
    incoming: IncomingOffer, state: LocalSendState,
    onChooseDirectory: () -> Unit, onUsePrivateDirectory: () -> Unit,
    onAccept: (Set<String>, Boolean) -> Unit, onReject: () -> Unit
) {
    var selected by rememberSaveable(incoming.id) { mutableStateOf(incoming.files.map { it.id }) }
    var rememberDevice by rememberSaveable(incoming.id) { mutableStateOf(false) }
    val needsDirectory = incoming.message == null && !state.destinationConfigured
    AlertDialog(onDismissRequest = onReject, title = { Text("${incoming.peer.alias} 想分享内容") }, text = {
        Column(Modifier.heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * .50f).coerceIn(80f, 420f).dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (incoming.peer.trusted) "HTTPS · 已确认设备" else "HTTPS · 首次连接，请核对来源", style = MaterialTheme.typography.bodySmall)
            if (!incoming.peer.trusted) Text(incoming.peer.fingerprint.chunked(8).joinToString(" "), style = MaterialTheme.typography.bodySmall)
            if (needsDirectory) {
                Column(Modifier.fillMaxWidth().testTag("localsend-destination-setup"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("首次接收文件，请先选择保存目录。", style = MaterialTheme.typography.titleSmall)
                    Text("以后会记住这个位置，图片和视频也使用此目录。可随时在“传输 → 接收 → 接收偏好”更改，或改为保存到相册。", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onChooseDirectory, modifier = Modifier.testTag("localsend-choose-directory")) { Text("选择保存目录") }
                    TextButton(onClick = onUsePrivateDirectory) { Text("使用应用内接收文件夹") }
                    Text("应用内文件随卸载删除；需要长期保存，建议选择手机文件夹。", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (incoming.message != null) Text("一段纯文本，接受后查看。", style = MaterialTheme.typography.bodyMedium)
            else {
                Text("${incoming.files.size} 个文件 · ${shareSize(incoming.files.sumOf { it.size })}", style = MaterialTheme.typography.bodyMedium)
                if (!needsDirectory) {
                    Text("保存到${state.destination}；同名文件另存副本。", style = MaterialTheme.typography.bodySmall)
                    if (state.gallery) Text("图片和视频按接收偏好保存到相册；目录内文件保留层级。", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onChooseDirectory) { Text("更改保存目录") }
                }
                incoming.files.forEach { file ->
                    Row(Modifier.fillMaxWidth().toggleable(file.id in selected, onValueChange = { value -> selected = if (value) selected + file.id else selected - file.id }), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(file.id in selected, null)
                        Column(Modifier.weight(1f).padding(vertical = 6.dp)) { Text(file.name, style = MaterialTheme.typography.bodyMedium); Text(shareSize(file.size), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            if (!incoming.peer.trusted) Row(Modifier.toggleable(rememberDevice, onValueChange = { rememberDevice = it }), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(rememberDevice, null); Text("我已核对并记住这台设备", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            }
        }
    }, confirmButton = { TextButton(onClick = { onAccept(selected.toSet(), rememberDevice) }, enabled = selected.isNotEmpty() && !needsDirectory) { Text("接收") } },
        dismissButton = { TextButton(onClick = onReject) { Text("拒绝") } })
}
