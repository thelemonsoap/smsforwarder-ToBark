package com.lanbing.smsforwarder.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.lanbing.smsforwarder.localsend.LocalSendManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only a successful system directory selection is remembered. Cancel keeps setup pending. */
@Composable internal fun rememberLocalSendDestinationPicker(manager: LocalSendManager): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            try { withContext(Dispatchers.IO) { manager.setDestination(uri) } }
            catch (_: Exception) { Toast.makeText(context, "目录授权或保存失败，请重新选择", Toast.LENGTH_LONG).show() }
        }
    }
    return {
        try { picker.launch(null) }
        catch (_: android.content.ActivityNotFoundException) { Toast.makeText(context, "设备没有系统文件夹选择器，可先使用应用内接收文件夹", Toast.LENGTH_LONG).show() }
    }
}
