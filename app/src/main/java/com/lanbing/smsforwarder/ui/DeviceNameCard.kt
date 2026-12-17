package com.lanbing.smsforwarder.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.utils.DeviceNameSettings

@Composable
internal fun rememberDeviceName(): String {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE) }
    var current by remember { mutableStateOf(DeviceNameSettings.read(context)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == DeviceNameSettings.KEY) current = DeviceNameSettings.read(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return current
}

@Composable
fun DeviceNameCard() {
    val context = LocalContext.current
    val current = rememberDeviceName()
    var draft by remember(current) { mutableStateOf(current) }
    LiquidCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("统一设备名称", style = MaterialTheme.typography.titleLarge)
            Text("文件传输、短信、来电、应用通知、电量、信号和热点提醒共用此名称。", style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(draft, { draft = it.take(DeviceNameSettings.MAX_LENGTH) }, singleLine = true,
                label = { Text("设备名称") }, modifier = Modifier.fillMaxWidth().testTag("device-name-input"))
            Button(onClick = { DeviceNameSettings.save(context, draft) },
                enabled = DeviceNameSettings.normalize(draft).let { it.isNotBlank() && it != current },
                modifier = Modifier.fillMaxWidth().testTag("device-name-save")) { Text("保存名称") }
            Text("保存后立即生效，无需重启。自定义模板使用 {{Device}} 显示此名称；热点的 Wi-Fi 名称按实际网络资料单独填写。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
