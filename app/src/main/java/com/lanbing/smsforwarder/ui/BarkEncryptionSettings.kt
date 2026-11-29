package com.lanbing.smsforwarder.ui

import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.utils.BarkEncryption

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BarkEncryptionSettings(key: String, onKeyChange: (String) -> Unit) {
    val context = LocalContext.current
    var revealed by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("端到端加密 · AES-256-GCM", style = MaterialTheme.typography.titleSmall)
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
        Text("密钥只保存在本机，不随配置导出。保存并在 iPhone 设置同一密钥后，发送测试消息确认解密。密钥缺失或加密失败时停止发送。", style = MaterialTheme.typography.bodySmall)
    }
}
