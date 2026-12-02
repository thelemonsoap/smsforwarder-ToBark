package com.lanbing.smsforwarder.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.lanbing.smsforwarder.Channel
import com.lanbing.smsforwarder.Constants
import com.lanbing.smsforwarder.ForwardErrorType
import com.lanbing.smsforwarder.ForwardResult
import com.lanbing.smsforwarder.ForwardedMessageKind
import com.lanbing.smsforwarder.LogStore
import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Passive system AP-state listener; never enables, disables or reconfigures a hotspot. */
class HotspotMonitor internal constructor(
    private val context: Context,
    private val executor: Executor = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8)),
    private val send: (Channel, PushMessage, SharedPreferences) -> ForwardResult = { channel, message, prefs ->
        WebhookSender.sendTextMessage(channel.target, message.render(prefs, channel.name), channel.type,
            BarkKeyStore.read(context, channel.id), messageKind = ForwardedMessageKind.HOTSPOT,
            localDisplayMessage = "Wi-Fi 热点已开启", encryptBark = BarkKeyStore.shouldEncrypt(context, channel))
    }
) : Closeable {
    companion object {
        // AOSP protected system broadcast; details and source links are documented in HOTSPOT_GUIDE.md.
        const val ACTION = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        const val EXTRA_MODE = "android.net.wifi.extra.WIFI_AP_MODE"
        const val EXTRA_STATE = "wifi_state"
    }
    private val prefs = HotspotSettings.prefs(context)
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var registered = false
    @Volatile private var active = false
    @Volatile private var epoch = 0L
    @Volatile private var closed = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION || !allowed()) return
            // Mode 2 is local-only sharing, not the user's internet-sharing Wi-Fi hotspot.
            if (intent.getIntExtra(EXTRA_MODE, 1) != 1) return
            when (intent.getIntExtra(EXTRA_STATE, -1)) {
                13 -> {
                    if (active) return
                    active = true
                    val event = ++epoch
                    status("已检测到 Wi-Fi 热点开启")
                    if (!isInitialStickyBroadcast) deliver(event, PushMessageFactory.now())
                }
                10, 11, 14 -> {
                    active = false; epoch++
                    handler.removeCallbacksAndMessages(null)
                    status(if (intent.getIntExtra(EXTRA_STATE, -1) == 14) "热点启动失败，未发送开启提醒" else "热点已关闭，等待下次开启")
                }
            }
        }
    }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in setOf(Constants.PREF_HOTSPOT_ENABLED, Constants.PREF_ENABLED, Constants.PREF_PRIVACY_AGREED)) {
            handler.post { if (!closed) updateRegistration() }
        }
    }
    init { prefs.registerOnSharedPreferenceChangeListener(listener) }
    private fun allowed() = !closed && prefs.getBoolean(Constants.PREF_HOTSPOT_ENABLED, false) &&
        prefs.getBoolean(Constants.PREF_ENABLED, false) && prefs.getBoolean(Constants.PREF_PRIVACY_AGREED, false)
    private fun status(value: String) {
        if (prefs.getString(Constants.PREF_HOTSPOT_STATUS, null) != value) prefs.edit().putString(Constants.PREF_HOTSPOT_STATUS, value).apply()
    }
    fun updateRegistration() {
        if (closed) return
        if (!allowed()) {
            unregister()
            status(if (prefs.getBoolean(Constants.PREF_HOTSPOT_ENABLED, false)) "请先开启首页转发服务并同意隐私政策" else "热点提醒未开启")
        } else if (!registered) {
            try {
                // Only this protected system action is exported; third-party apps cannot spoof it.
                ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_EXPORTED)
                registered = true
                status("正在监听，下次开启 Wi-Fi 热点时提醒")
            } catch (_: Exception) { status("无法监听系统热点事件，请检查系统限制") }
        }
    }
    private fun deliver(event: Long, time: String) {
        val selected = prefs.getString(Constants.PREF_HOTSPOT_CHANNEL_ID, null)
        val channels = ChannelLoader.loadChannels(prefs).filter { selected == null || it.id == selected }
        if (channels.isEmpty()) { status("已检测到热点开启，请配置推送通道"); return }
        channels.forEach { channel ->
            fun attempt(retry: Int) {
                try {
                    executor.execute {
                        if (!allowed() || !active || epoch != event || selected != prefs.getString(Constants.PREF_HOTSPOT_CHANNEL_ID, null)) return@execute
                        val current = ChannelLoader.loadChannels(prefs).find { it.id == channel.id } ?: return@execute
                        val result = try { send(current, HotspotSettings.message(prefs, time), prefs) }
                        catch (_: Exception) { ForwardResult.failure(ForwardErrorType.RETRYABLE, "发送失败") }
                        LogStore.append(context, "热点提醒 → ${current.name}：${if (result.success) "成功" else "失败"}")
                        if (!result.success && result.errorType == ForwardErrorType.RETRYABLE && retry < 2) {
                            handler.postDelayed({ if (allowed() && active && epoch == event) attempt(retry + 1) }, if (retry == 0) 5_000 else 15_000)
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) { status("热点提醒发送队列繁忙") }
            }
            attempt(0)
        }
    }
    private fun unregister() {
        if (registered) { try { context.unregisterReceiver(receiver) } catch (_: Exception) {} }
        registered = false; active = false; epoch++
        handler.removeCallbacksAndMessages(null)
    }
    override fun close() {
        closed = true; unregister(); prefs.unregisterOnSharedPreferenceChangeListener(listener)
        (executor as? ExecutorService)?.shutdownNow()
    }
}
