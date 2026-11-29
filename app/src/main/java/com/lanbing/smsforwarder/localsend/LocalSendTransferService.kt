package com.lanbing.smsforwarder.localsend

import android.app.*
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.lanbing.smsforwarder.MainActivity
import com.lanbing.smsforwarder.R
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/** Explicit file-transfer foreground task, independent of SMS forwarding and boot receivers. */
class LocalSendTransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: android.os.PowerManager.WakeLock? = null
    private var acquiredAt = 0L
    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) notifications.createNotificationChannel(NotificationChannel(CHANNEL, "局域网分享", NotificationManager.IMPORTANCE_LOW))
        startForeground(ID, notification(LocalSendManager.get(this).state.value))
        scope.launch { LocalSendManager.get(this@LocalSendTransferService).state.collectLatest { state ->
            val active = state.progress?.finished == false && state.outboundPinRequired == null
            if (active) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (wake?.isHeld != true || now - acquiredAt >= 9 * 60_000) {
                    releaseWake()
                    runCatching {
                        wake = (getSystemService(POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "$packageName:localsend-transfer").apply { setReferenceCounted(false); acquire(10 * 60_000L) }
                        acquiredAt = now
                    }
                }
            } else releaseWake()
            notifications.notify(ID, notification(state))
        } }
    }
    private fun notification(state: LocalSendState): Notification {
        val open = PendingIntent.getActivity(this, 41,
            Intent(this, MainActivity::class.java).setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 42, Intent(this, LocalSendTransferService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val progress = state.progress?.takeUnless { it.finished }
        val text = when {
            state.incoming != null -> "收到分享请求，请打开应用确认"
            progress != null -> progress.state
            state.receiving -> "接收已开启，等待附近设备"
            else -> "正在准备局域网传输"
        }
        val builder = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_notification)
            .setContentTitle("局域网分享").setContentText(text).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, "停止分享", stop)
        if (progress != null && progress.total > 0) builder.setProgress(100, ((progress.completed.coerceAtMost(progress.total).toDouble() / progress.total) * 100).toInt(), false)
        return builder.build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { LocalSendManager.get(this).stop(); stopSelf() }
        return START_NOT_STICKY
    }
    private fun releaseWake() { runCatching { wake?.takeIf { it.isHeld }?.release() }; wake = null }
    override fun onDestroy() { scope.cancel(); releaseWake(); LocalSendManager.get(this).serviceDestroyed(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
    companion object {
        const val OPEN = "com.lanbing.smsforwarder.OPEN_LOCAL_SEND"
        private const val STOP = "com.lanbing.smsforwarder.STOP_LOCAL_SEND"
        private const val CHANNEL = "localsend_transfer_v1"
        private const val ID = 3002
    }
}
