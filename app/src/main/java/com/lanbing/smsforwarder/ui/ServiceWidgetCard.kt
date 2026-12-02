package com.lanbing.smsforwarder.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lanbing.smsforwarder.widget.ServiceStatusWidget
import com.lanbing.smsforwarder.widget.SentMessageStore

@Composable
fun ServiceWidgetCard() {
    val context = LocalContext.current
    var showContent by remember { mutableStateOf(SentMessageStore.isContentVisible(context)) }
    LiquidCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("桌面小组件", style = MaterialTheme.typography.titleMedium)
            Text("显示服务状态和最近一次成功发送的消息。仅发送成功时更新消息，服务启停时同步状态，不定时刷新。点击卡片打开应用；系统意外强杀时状态可能暂时保留。", style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("显示最近推送正文", style = MaterialTheme.typography.bodyLarge)
                    Text("关闭后显示短信消息已发送、电话通知已发送等类型提示", style = MaterialTheme.typography.bodySmall)
                }
                Switch(modifier = Modifier.semantics { contentDescription = "显示最近推送正文" }, checked = showContent, onCheckedChange = {
                    SentMessageStore.setContentVisible(context, it)
                    showContent = it
                })
            }
            Text("正文在应用内加密保存。开启后桌面可看到内容；关闭会清除已保存正文，重新开启后从下一条成功推送开始显示。", style = MaterialTheme.typography.bodySmall)
            Button(onClick = {
                val manager = AppWidgetManager.getInstance(context)
                val supported = Build.VERSION.SDK_INT >= 26 && manager.isRequestPinAppWidgetSupported
                val requested = if (supported) try {
                    manager.requestPinAppWidget(ComponentName(context, ServiceStatusWidget::class.java), null, null)
                } catch (_: Exception) { false } else false
                if (!requested) Toast.makeText(context, "请长按桌面空白处 → 小组件 → iForwarder → 转发服务状态", Toast.LENGTH_LONG).show()
            }) { Text("添加到桌面") }
        }
    }
}
