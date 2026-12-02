package com.lanbing.smsforwarder.ui

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.lanbing.smsforwarder.Channel
import com.lanbing.smsforwarder.ChannelType
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.SmsForegroundService
import com.lanbing.smsforwarder.utils.*

@Composable fun HotspotReminderCard(channels: List<Channel>) {
    val context = LocalContext.current
    val prefs = remember(context) { HotspotSettings.prefs(context) }
    var revision by remember { mutableIntStateOf(0) }
    var showProfile by remember { mutableStateOf(false) }
    var enableAfterSave by remember { mutableStateOf(false) }
    var includeOnEdit by remember { mutableStateOf(false) }
    var showChannels by remember { mutableStateOf(false) }
    var showTemplate by remember { mutableStateOf(false) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val enabled = remember(revision) { prefs.getBoolean(Constants.PREF_HOTSPOT_ENABLED, false) }
    val name = remember(revision) { HotspotSettings.name(prefs) }
    val includePassword = remember(revision) { prefs.getBoolean(Constants.PREF_HOTSPOT_INCLUDE_PASSWORD, false) }
    val selected = remember(revision) { prefs.getString(Constants.PREF_HOTSPOT_CHANNEL_ID, null) }
    fun refresh() {
        ForwardingServiceController.ensureRunning(context)
        context.sendBroadcast(Intent(SmsForegroundService.ACTION_UPDATE).setPackage(context.packageName))
    }
    fun editProfile(enable: Boolean = false, include: Boolean = includePassword) {
        enableAfterSave = enable; includeOnEdit = include; showProfile = true
    }
    LiquidCard(Modifier.fillMaxWidth().testTag("hotspot-reminder-card")) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Wi-Fi 热点提醒", style = MaterialTheme.typography.titleLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("热点开启时推送", Modifier.weight(1f))
                Switch(enabled || (showProfile && enableAfterSave), onCheckedChange = { value ->
                    if (value && !prefs.getBoolean(Constants.PREF_HOTSPOT_SETUP_OFFERED, false)) editProfile(enable = true)
                    else { prefs.edit().putBoolean(Constants.PREF_HOTSPOT_ENABLED, value).apply(); refresh() }
                }, modifier = Modifier.testTag("hotspot-enabled"))
            }
            Text("保持首页转发服务运行。系统确认 Wi-Fi 热点开启后提醒一次；重复广播不重复发送。USB、蓝牙共享和仅供应用使用的本地热点不触发。", style = MaterialTheme.typography.bodySmall)
            Text(if (name.isBlank()) "尚未填写热点资料，当前仅提醒热点已开启。可随时补充，也可以一直跳过。" else "已保存的热点名称：$name", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("hotspot-profile-status"))
            Text("普通应用通常读不到系统热点名称和密码，此处填写的资料仅用于提醒。系统热点改名或改密码后，请同步更新。", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { editProfile() }, modifier = Modifier.testTag("hotspot-edit-profile")) { Text("填写或修改热点资料") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("附带热点密码", Modifier.weight(1f))
                Switch(includePassword, onCheckedChange = { value ->
                    if (value) editProfile(include = true)
                    else prefs.edit().putBoolean(Constants.PREF_HOTSPOT_INCLUDE_PASSWORD, false).apply()
                }, modifier = Modifier.testTag("hotspot-include-password"))
            }
            Text("密码默认不附带。开启后会发送到下方所选通道；已存密码以本机密钥保护，不进入日志、小组件或业务配置导出。", style = MaterialTheme.typography.bodySmall)
            if (includePassword && channels.any { (selected == null || it.id == selected) && (it.type != ChannelType.GENERIC_WEBHOOK || !it.barkEncryptionEnabled) }) {
                Text("所选通道包含未启用端到端加密的通道，附带密码会让相应服务商看到密码。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            val channelName = if (selected == null) "全部通道" else channels.find { it.id == selected }?.name ?: "原通道已删除，请重新选择"
            OutlinedButton(onClick = { showChannels = true }) { Text("推送通道：$channelName") }
            OutlinedButton(onClick = { showTemplate = true }, modifier = Modifier.testTag("hotspot-edit-template")) { Text("编辑提醒内容") }
            Text("监听状态：${prefs.getString(Constants.PREF_HOTSPOT_STATUS, "开启后等待系统热点事件")}", style = MaterialTheme.typography.bodySmall)
            Text("应用未运行期间的开启事件不补发；若手机系统不发送热点事件，可能无法检测。无需为了更改设置关闭应用。", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (showProfile) HotspotProfileDialog(name, HotspotSettings.password(prefs) != null, includeOnEdit, enableAfterSave,
        onDismiss = { showProfile = false }, onSkip = {
            prefs.edit().putBoolean(Constants.PREF_HOTSPOT_SETUP_OFFERED, true).putBoolean(Constants.PREF_HOTSPOT_ENABLED, true)
                .putBoolean(Constants.PREF_HOTSPOT_INCLUDE_PASSWORD, false).apply()
            showProfile = false; refresh()
        }, onSave = { ssid, password, include ->
            try {
                HotspotSettings.save(context, ssid, password, include, if (enableAfterSave) true else null)
                showProfile = false; refresh()
            } catch (_: Exception) { Toast.makeText(context, "保存失败，可跳过资料填写后继续使用提醒", Toast.LENGTH_LONG).show() }
        })
    if (showChannels) AlertDialog(onDismissRequest = { showChannels = false }, title = { Text("热点提醒推送通道") }, text = {
        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            (listOf(null to "全部通道") + channels.map { it.id to it.name }).forEach { (id, label) ->
                Row(Modifier.fillMaxWidth().clickable {
                    prefs.edit().putString(Constants.PREF_HOTSPOT_CHANNEL_ID, id).apply(); showChannels = false
                }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(selected == id, null); Text(label) }
            }
        }
    }, confirmButton = { TextButton(onClick = { showChannels = false }) { Text("关闭") } })
    if (showTemplate) PushTemplateEditor(PushTemplateKind.HOTSPOT_ENABLED, null,
        PushTemplates.effective(prefs, PushTemplateKind.HOTSPOT_ENABLED) ?: PushTemplateKind.HOTSPOT_ENABLED.defaultTemplate, null,
        onDismiss = { showTemplate = false }, onCommit = {
            PushTemplates.save(prefs, PushTemplateKind.HOTSPOT_ENABLED, it); showTemplate = false
        })
}

@Composable internal fun HotspotProfileDialog(initialName: String, hasPassword: Boolean, initialInclude: Boolean,
    canSkip: Boolean, onDismiss: () -> Unit, onSkip: () -> Unit, onSave: (String, String, Boolean) -> Unit) {
    var name by remember { mutableStateOf(initialName) }
    // Password drafts stay in memory, never in saved-instance-state or the clipboard.
    var password by remember { mutableStateOf("") }
    var include by remember { mutableStateOf(initialInclude) }
    val valid = HotspotSettings.validName(name) && HotspotSettings.validPassword(password)
    AlertDialog(onDismissRequest = onDismiss, properties = DialogProperties(securePolicy = if (include) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit),
        title = { Text("热点资料（可跳过）") }, text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("未填写时仅提醒热点已开启。这里保存的是你手动填写的资料，不会修改系统热点。", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it }, label = { Text("热点名称（可选）") }, singleLine = true,
                    isError = !HotspotSettings.validName(name), supportingText = { Text("与系统热点名称一致，最多32字节") }, modifier = Modifier.fillMaxWidth().testTag("hotspot-name-input"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("附带密码", Modifier.weight(1f)); Switch(include, { include = it }, modifier = Modifier.testTag("hotspot-profile-include"))
                }
                if (include) OutlinedTextField(password, { password = it }, label = { Text("热点密码（可选）") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, autoCorrect = false),
                    visualTransformation = PasswordVisualTransformation(), isError = !HotspotSettings.validPassword(password),
                    supportingText = { Text(if (hasPassword) "已保存密码；留空保留原密码" else "可留空，未填写时不附带密码") },
                    modifier = Modifier.fillMaxWidth().testTag("hotspot-password-input"))
            }
        }, confirmButton = { TextButton(onClick = { onSave(name, password, include) }, enabled = valid, modifier = Modifier.testTag("hotspot-save-profile")) { Text("保存") } },
        dismissButton = { TextButton(onClick = if (canSkip) onSkip else onDismiss, modifier = Modifier.testTag("hotspot-skip-profile")) { Text(if (canSkip) "跳过，仅提醒开启" else "取消") } })
}
