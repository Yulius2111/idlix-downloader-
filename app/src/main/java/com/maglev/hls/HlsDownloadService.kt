package com.maglev.hls

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Menjaga proses tetap hidup selama ada unduhan aktif, dan menampilkan notifikasi progres. */
class HlsDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Unduhan", NotificationManager.IMPORTANCE_LOW))
        }
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification("Menyiapkan unduhan…", 0, 0, ""),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        )

        runCatching {
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Idlix:download")
                .apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
            @Suppress("DEPRECATION")
            wifi = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Idlix:wifi").apply { setReferenceCounted(false); acquire() }
        }
        nm.cancel(NOTIF_ID + 1)

        val manager = HlsDownloadManager.get(this)
        scope.launch {
            kotlinx.coroutines.delay(500) // tunggu onStartCommand (tombol Lanjutkan)
            manager.items.collect { list ->
                val active = list.filter { it.isActive }
                if (active.isEmpty()) {
                    manager.saveNow()
                    ServiceCompat.stopForeground(this@HlsDownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    if (list.any { it.status == Status.PAUSED }) {
                        nm.notify(NOTIF_ID + 1, buildNotification("Unduhan dijeda", 0, 1, "", RESUME))
                    }
                    stopSelf()
                } else {
                    val done = active.sumOf { it.done }
                    val total = active.sumOf { it.total }
                    val speed = active.sumOf { it.speedBps } / 1048576.0
                    val muxing = active.any { it.status == Status.MUXING }
                    val text = if (muxing) "Menggabung ke MP4…" else "$done/$total potongan · %.2f MB/s ".format(speed) + (active.singleOrNull()?.eta() ?: "")
                    nm.notify(NOTIF_ID, buildNotification("Mengunduh ${active.size} file", done, total, text))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PAUSE -> HlsDownloadManager.get(this).pauseAll()
            RESUME -> HlsDownloadManager.get(this).resumeAll()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        runCatching { wifi?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    private fun buildNotification(title: String, done: Int, total: Int, text: String, action: String = PAUSE): android.app.Notification {
        val open = (packageManager.getLaunchIntentForPackage(packageName) ?: Intent()).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_DOWNLOADS, true)
        }
        val pi = PendingIntent.getActivity(
            this, 0, open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val intent = Intent(this, HlsDownloadService::class.java).setAction(action)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val act = if (Build.VERSION.SDK_INT >= 26) PendingIntent.getForegroundService(this, 1, intent, flags)
            else PendingIntent.getService(this, 1, intent, flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(action == PAUSE)
            .addAction(0, if (action == PAUSE) "Jeda semua" else "Lanjutkan semua", act)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .setProgress(total, done, total == 0)
            .build()
    }

    companion object {
        private const val PAUSE = "pause_all"
        private const val RESUME = "resume_all"
        const val EXTRA_OPEN_DOWNLOADS = "open_downloads"
        private const val CHANNEL = "hls_downloads"
        private const val NOTIF_ID = 1001
    }
}
