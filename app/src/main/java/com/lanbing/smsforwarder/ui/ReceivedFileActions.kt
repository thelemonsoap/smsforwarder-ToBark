package com.lanbing.smsforwarder.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.lanbing.smsforwarder.localsend.ReceivedFileOpener
import com.lanbing.smsforwarder.localsend.SharedResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Opening never browses a folder; Android asks the user to confirm every APK installation. */
@Composable
internal fun rememberReceivedFileOpener(): (SharedResult) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingUri by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingName by rememberSaveable { mutableStateOf("") }
    var pendingMime by rememberSaveable { mutableStateOf("") }
    var askPermission by rememberSaveable { mutableStateOf(false) }
    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    fun launch(result: SharedResult) {
        try { context.startActivity(ReceivedFileOpener.intent(result)) }
        catch (_: ActivityNotFoundException) { toast("没有可打开此格式的应用，请先安装对应的查看器。") }
        catch (_: Exception) { toast("无法打开文件，文件可能已移动、删除或失去访问权限。") }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val uri = pendingUri
        pendingUri = null
        if (uri != null && (Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls())) {
            launch(SharedResult(name = pendingName, mime = pendingMime, size = 0, uri = Uri.parse(uri)))
        } else if (uri != null) toast("未开启安装权限。可稍后再次点“安装”，接收文件仍会保留。")
    }
    if (askPermission) AlertDialog(
        onDismissRequest = { askPermission = false; pendingUri = null },
        title = { Text("允许安装收到的应用") },
        text = { Text("首次安装 APK 需要在系统设置中允许 iForwarder 安装应用。返回后会打开系统安装确认页，请确认文件来源可信。") },
        confirmButton = { TextButton(onClick = {
            askPermission = false
            try {
                if (Build.VERSION.SDK_INT >= 26) permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                else {
                    pendingUri?.let { launch(SharedResult(name = pendingName, mime = pendingMime, size = 0, uri = Uri.parse(it))) }
                    pendingUri = null
                }
            }
            catch (_: Exception) { pendingUri = null; toast("无法打开安装权限设置，请到系统应用设置中允许安装应用。") }
        }) { Text("前往设置") } },
        dismissButton = { TextButton(onClick = { askPermission = false; pendingUri = null }) { Text("取消") } }
    )
    return { result -> scope.launch {
        val readable = withContext(Dispatchers.IO) {
            try {
                result.uri?.takeIf { it.scheme == "content" }?.let { uri ->
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { true }
                } ?: false
            } catch (_: Exception) { false }
        }
        if (!readable) toast("无法打开文件，文件可能已移动、删除或失去访问权限。")
        else if (ReceivedFileOpener.isApk(result) && Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            pendingUri = result.uri.toString(); pendingName = result.name; pendingMime = result.mime
            askPermission = true
        } else launch(result)
    } }
}
