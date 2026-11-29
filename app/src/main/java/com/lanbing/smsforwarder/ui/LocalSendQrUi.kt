package com.lanbing.smsforwarder.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.lanbing.smsforwarder.localsend.*

@Composable fun rememberLocalSendScanner(manager: LocalSendManager): () -> Unit {
    val context = LocalContext.current
    var denied by remember { mutableStateOf(false) }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result -> result.contents?.let(manager::connectQr) }
    val launch = { scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
        .setPrompt("对准接收设备生成的连接二维码").setBeepEnabled(false).setBarcodeImageEnabled(false)
        .setOrientationLocked(false).setCaptureActivity(LocalSendQrScannerActivity::class.java)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) launch() else denied = true }
    if (denied) AlertDialog(onDismissRequest = { denied = false }, title = { Text("相机权限未开启") },
        text = { Text("扫码连接需要相机权限。可以到系统设置允许，或使用手动 IP 连接。相机画面只在本机识别，不会上传。") },
        confirmButton = { TextButton(onClick = { denied = false; context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }) { Text("应用设置") } },
        dismissButton = { TextButton(onClick = { denied = false }) { Text("取消") } })
    return {
        when {
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) -> manager.showError("这台设备没有可用相机，请使用手动 IP 连接")
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> launch()
            else -> permission.launch(Manifest.permission.CAMERA)
        }
    }
}

internal fun connectionQrBitmap(payload: String): Bitmap {
    val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 512, 512,
        mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4))
    val pixels = IntArray(512 * 512) { i -> if (matrix[i % 512, i / 512]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, 512, 512, Bitmap.Config.ARGB_8888)
}

@Composable fun LocalSendReceiveCodeDialog(state: LocalSendState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val addresses = state.addresses.filter { runCatching { LocalSendConnectCode.localAddress(it) }.isSuccess }
    var selected by remember(addresses) { mutableStateOf(addresses.firstOrNull().orEmpty()) }
    var expanded by remember { mutableStateOf(false) }
    val payload = remember(selected, state.port, state.fingerprint, state.alias) { runCatching { LocalSendConnectCode.encode(selected, state.port, state.fingerprint, state.alias) }.getOrNull() }
    val ready = state.running && state.receiving && payload != null
    val bitmap = remember(payload, ready) { if (ready) connectionQrBitmap(payload!!).asImageBitmap() else null }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("接收二维码") }, text = {
        Column(Modifier.fillMaxWidth().heightIn(max = 490.dp).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (bitmap != null) {
                Text(state.alias, style = MaterialTheme.typography.titleMedium)
                Image(bitmap, contentDescription = "接收设备连接二维码", modifier = Modifier.fillMaxWidth().aspectRatio(1f).background(Color.White).testTag("localsend-receive-qr"))
                Text("$selected:${state.port}", style = MaterialTheme.typography.bodyMedium)
                if (addresses.size > 1) Box {
                    TextButton(onClick = { expanded = true }) { Text("更换网络地址") }
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) { addresses.forEach { ip -> DropdownMenuItem(text = { Text(ip) }, onClick = { selected = ip; expanded = false }) } }
                }
                Text("请用本应用发送页的“扫码连接”扫描；其他客户端需支持此设备连接码。按接收设置确认，默认逐次询问。", style = MaterialTheme.typography.bodySmall)
                Text("只包含连接地址和证书指纹，不包含 PIN、Bark 密钥或文件内容。", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("LocalSend 连接地址", "https://${if (':' in selected) "[$selected]" else selected}:${state.port}")) }) { Text("复制连接地址") }
            } else if (state.error != null) Text(state.error, color = MaterialTheme.colorScheme.error)
            else if (!state.running && state.fingerprint.isNotEmpty()) Text("接收已停止，请关闭后重新开启接收。")
            else if (addresses.isEmpty() && state.running) Text("当前没有可用的局域网地址，请先连接可互通的 Wi-Fi 或局域网。")
            else { CircularProgressIndicator(Modifier.size(28.dp)); Text("正在开启接收并准备二维码…", style = MaterialTheme.typography.bodyMedium) }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } })
}
