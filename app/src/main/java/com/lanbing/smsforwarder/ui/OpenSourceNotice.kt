package com.lanbing.smsforwarder.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun OpenSourceNotice() {
    val context = LocalContext.current
    var showLicense by remember { mutableStateOf(false) }
    var showCryptoLicense by remember { mutableStateOf(false) }
    var showLocalSendLicense by remember { mutableStateOf(false) }
    var showQrLicense by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("开源来源与修改说明", fontWeight = FontWeight.Bold)
        Text("本应用基于开源项目 SmsForwarder.cn v2.9.8 修改，为 Bark 兼容定制版本，非原项目官方发布版本。", style = MaterialTheme.typography.bodySmall)
        Text("原项目：huahaotech/smsforwarder.cn\n原著作权人：华昊科技有限公司\n原开发者：王士辉\n原项目许可证：MIT License", style = MaterialTheme.typography.bodySmall)
        Text("本定制版修改：简洁应用图标与服务状态、最近发送消息桌面小组件（半透明黑底与细磨砂纹理，无定时刷新）、沉浸系统栏、紧凑滑块导航与应用内基于Haze的真实背景模糊、浅深色主题与减少透明效果、Bark 推送兼容、电话提醒与号码补全、应用通知转发、LTE／5G 信号提醒及5分钟波动过滤、Wi-Fi连接期间暂停信号检测、通话至结束后30秒的信号静默及每10%连续电量提醒；通讯录姓名匹配、按需失败重试、日志追加写入与电量信息按需获取。", style = MaterialTheme.typography.bodySmall)
        Text("本次扩展：短信、电话、应用通知、电量／充电及LTE／5G可分别编辑推送模板；支持按应用覆盖通用模板、变量插入与示例预览，配置可导入导出。", style = MaterialTheme.typography.bodySmall)
        Text("背景模糊：Haze 0.5.0 · Christopher Banes 及贡献者 · Apache License 2.0。许可文件随应用提供。", style = MaterialTheme.typography.bodySmall)
        Text("v3.0：Bark AES-256-GCM 端到端加密、系统密钥库保护、备份排除；v3.2.0 支持每个 Bark 通道主动确认风险后关闭加密，加密模式仍禁止失败回退。加密库：Bouncy Castle Java 1.87。", style = MaterialTheme.typography.bodySmall)
        Text("v3.2.0：Wi-Fi 热点开启提醒、可跳过的热点资料与可选密码；横屏紧凑顶栏及导航，媒体入口直达系统相册。", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { showCryptoLicense = true }) { Text("查看加密库许可") }
        Text("v3.1：内置 LocalSend 协议 v2 的局域网分享，支持媒体、文本、文件与文件夹。单色图标来自 LocalSend v1.19.0 官方素材 · LocalSend 贡献者 · Apache License 2.0；本应用为独立实现，非 LocalSend 官方客户端。", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { showLocalSendLicense = true }) { Text("查看 LocalSend 素材许可") }
        Text("扫码与二维码：ZXing Android Embedded 4.3.0、ZXing Core 3.5.3 · Apache License 2.0。扫码仅在本机识别。", style = MaterialTheme.typography.bodySmall)
        Text("Android 6 兼容运行库：desugar_jdk_libs 2.0.4 · GNU GPL v2 with Classpath Exception。许可与来源附于二维码组件许可。", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { showQrLicense = true }) { Text("查看二维码组件许可") }
        Text("查看原项目源码", color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/huahaotech/smsforwarder.cn")))
        })
        TextButton(onClick = { showLicense = true }) { Text("查看原项目版权与 MIT 许可全文") }
    }
    if (showLicense) {
        val license = remember { context.assets.open("upstream_license.txt").bufferedReader().use { it.readText() } }
        AlertDialog(onDismissRequest = { showLicense = false }, title = { Text("原项目版权与 MIT 许可证") },
            text = { SelectionContainer { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(license, style = MaterialTheme.typography.bodySmall)
            } } }, confirmButton = { TextButton(onClick = { showLicense = false }) { Text("关闭") } })
    }
    if (showCryptoLicense) {
        val license = remember { context.assets.open("bouncycastle_license.txt").bufferedReader().use { it.readText() } }
        AlertDialog(onDismissRequest = { showCryptoLicense = false }, title = { Text("Bouncy Castle 许可") },
            text = { SelectionContainer { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(license, style = MaterialTheme.typography.bodySmall)
            } } }, confirmButton = { TextButton(onClick = { showCryptoLicense = false }) { Text("关闭") } })
    }
    if (showLocalSendLicense) {
        val license = remember { context.assets.open("localsend_license.txt").bufferedReader().use { it.readText() } }
        AlertDialog(onDismissRequest = { showLocalSendLicense = false }, title = { Text("LocalSend · Apache License 2.0") },
            text = { SelectionContainer { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text("Source: https://github.com/localsend/localsend/tree/v1.19.0/app/assets/img\nThe white logo is tinted to match this application's dock.\n\n" + license, style = MaterialTheme.typography.bodySmall)
            } } }, confirmButton = { TextButton(onClick = { showLocalSendLicense = false }) { Text("关闭") } })
    }
    if (showQrLicense) {
        val license = remember { context.assets.open("zxing_license.txt").bufferedReader().use { it.readText() } }
        AlertDialog(onDismissRequest = { showQrLicense = false }, title = { Text("ZXing · Apache License 2.0") },
            text = { SelectionContainer { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(license, style = MaterialTheme.typography.bodySmall)
            } } }, confirmButton = { TextButton(onClick = { showQrLicense = false }) { Text("关闭") } })
    }
}
