package com.lanbing.smsforwarder.ui

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.lanbing.smsforwarder.localsend.LocalSendManager

/** System photo library with multi-select. AndroidX supplies a document fallback on old phones. */
@Composable internal fun rememberLocalSendMediaPicker(manager: LocalSendManager): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEach { uri -> runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        if (uris.isNotEmpty()) manager.addUris(uris)
    }
    return {
        try { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
        catch (_: android.content.ActivityNotFoundException) { Toast.makeText(context, "无法打开系统相册，可从文件入口选择媒体", Toast.LENGTH_LONG).show() }
    }
}
