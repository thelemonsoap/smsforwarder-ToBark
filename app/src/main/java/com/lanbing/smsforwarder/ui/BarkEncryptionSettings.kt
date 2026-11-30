package com.lanbing.smsforwarder.ui

import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.utils.BarkEncryption

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BarkEncryptionSettings(key: String, enabled: Boolean = true, onEnabledChange: (Boolean) -> Unit = {}, onKeyChange: (String) -> Unit) {
    val context = LocalContext.current
    var revealed by remember { mutableStateOf(false) }
    var confirmPlaintext by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("端到端加密（推荐）", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Switch(enabled, onCheckedChange = { if (it) onEnabledChange(true) else confirmPlaintext = true }, modifier = Modifier.testTag("bark-encryption-switch"))
        }
        if (!enabled) Text("当前不加密：正文会经 Bark 服务器及 Apple APNs 以可读内容转发。HTTPS 仍然启用，但不提供端到端保密。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("bark-plaintext-warning"))
        Text("如何开启加密", style = MaterialTheme.typography.titleSmall)
        Text("""1. 开启上方开关，点击“生成新密钥”，复制密钥后保存通道。
2. 进入“传输 → 发送 → 文本”粘贴密钥。接收设备打开 LocalSend，核对设备后发送；只发给自己的接收设备。
3. 在接收设备的 Bark 首页找到“推送加密”，设置下面的算法和相同密钥。此处生成的是正文加密密钥，不是 Bark 地址里的设备 Key。
4. 返回通道设置，发送测试消息，在接收设备确认正文正常解密。""", style = MaterialTheme.typography.bodySmall)
        if (enabled) {
        Text("在 iPhone Bark 的推送加密中选择 AES256 / GCM / noPadding，并设置相同密钥。IV 填任意 12 位 ASCII；发送时会自动使用新的随机 IV。", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = key,
            onValueChange = onKeyChange,
            label = { Text("加密密钥") },
            supportingText = { Text("32 位英文、数字或符号，不含空格") },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, autoCorrect = false),
            visualTransformation = if (revealed) androidx.compose.ui.text.input.VisualTransformation.None
                else androidx.compose.ui.text.input.PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            isError = key.isNotEmpty() && !BarkEncryption.isValidKey(key)
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onKeyChange(BarkEncryption.generateKey()); revealed = true }) { Text("生成新密钥") }
            TextButton(onClick = { revealed = !revealed }) { Text(if (revealed) "隐藏" else "显示") }
            TextButton(enabled = BarkEncryption.isValidKey(key), onClick = {
                val clip = android.content.ClipData.newPlainText("Bark 加密密钥", key)
                if (Build.VERSION.SDK_INT >= 33) clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
                Toast.makeText(context, "密钥已复制，请仅粘贴到自己的 iPhone Bark", Toast.LENGTH_LONG).show()
            }) { Text("复制") }
        }
        Text("密钥只保存在本机，不随业务配置导出。开启加密后，密钥缺失或加密失败时停止发送；关闭加密需要确认风险。", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (confirmPlaintext) AlertDialog(onDismissRequest = { confirmPlaintext = false },
        title = { Text("关闭端到端加密？") },
        text = { Text("关闭后，短信、验证码、应用通知和选择附带的热点密码等内容，将以可读正文经过 Bark 服务器和 Apple APNs。HTTPS 无法替代端到端加密。你可以随时按本页步骤重新开启。") },
        confirmButton = { TextButton(onClick = { confirmPlaintext = false; onEnabledChange(false) }, modifier = Modifier.testTag("confirm-bark-plaintext")) { Text("了解风险，使用不加密推送") } },
        dismissButton = { TextButton(onClick = { confirmPlaintext = false }) { Text("保留加密") } })
}
