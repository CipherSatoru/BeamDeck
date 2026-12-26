package com.beamdeck.app.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.beamdeck.app.MainActivity
import com.beamdeck.app.R
import com.beamdeck.app.net.LanNetworkUtil

/**
 * Keeps the Phone's 4K local LAN HTTP streaming server alive even when the phone screen turns off,
 * using ForegroundService (mediaPlayback) + PARTIAL_WAKE_LOCK + API-guarded WifiLock.
 */
class PhoneMediaHostService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        createChannel()
        getOrStartServer(applicationContext)
        acquireLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Streaming to TV on local Wi-Fi"
        val notification = buildNotification(title)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, fgsType)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isServiceRunning = false
        releaseLocks()
        releaseServerIfUnused()
        super.onDestroy()
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BeamDeck:MediaHostWake")?.apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L) // 4h max safety timeout
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "BeamDeck:MediaHostWifi")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wakeLock = null
        wifiLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "BeamDeck Casting",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps high-speed local Wi-Fi movie casting active while screen is off"
            }
            mgr?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(subtitle: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val openPi = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val stopIntent = Intent(this, PhoneMediaHostService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_beamdeck)
            .setContentTitle("BeamDeck Casting")
            .setContentText(subtitle)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "beamdeck_media_host"
        private const val NOTIF_ID = 2001
        private const val ACTION_STOP = "com.beamdeck.app.STOP_MEDIA_HOST"
        private const val EXTRA_TITLE = "title"

        @Volatile
        private var isServiceRunning: Boolean = false

        @Volatile
        private var mediaServer: LanMediaServer? = null
        private val serverLock = Any()

        private fun getOrStartServer(appCtx: Context): LanMediaServer = synchronized(serverLock) {
            val srv = mediaServer ?: LanMediaServer(appCtx).also { mediaServer = it }
            srv.start()
            srv
        }

        fun releaseServerIfUnused() = synchronized(serverLock) {
            if (!isServiceRunning && !ScreenMirrorBus.isActive) {
                mediaServer?.stop()
                mediaServer = null
            }
        }

        fun ensureHostingAndRegister(
            context: Context,
            uri: Uri,
            title: String,
            fileName: String,
            mimeType: String,
            knownSize: Long = -1L,
            preferredLocalIp: String? = null
        ): Pair<HostedMediaItem, String>? {
            val appCtx = context.applicationContext
            val server = getOrStartServer(appCtx)

            runCatching {
                val intent = Intent(appCtx, PhoneMediaHostService::class.java).apply {
                    putExtra(EXTRA_TITLE, "Playing: $title")
                }
                ContextCompat.startForegroundService(appCtx, intent)
            }

            val localIp = preferredLocalIp?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
                ?: LanNetworkUtil.getLocalNetworkInfo(appCtx).ipAddress
            if (localIp == "0.0.0.0") return null
            val item = server.registerMedia(uri, title, fileName, mimeType, knownSize)
            val url = server.buildMediaUrl(localIp, item.id)
            return item to url
        }

        fun ensureMirrorStreamUrl(
            context: Context,
            preferredLocalIp: String? = null
        ): String? {
            val appCtx = context.applicationContext
            val server = getOrStartServer(appCtx)
            val localIp = preferredLocalIp?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
                ?: LanNetworkUtil.getLocalNetworkInfo(appCtx).ipAddress
            if (localIp == "0.0.0.0") return null
            return server.buildMirrorUrl(localIp)
        }

        fun ensureSpeedTestUrl(context: Context, preferredLocalIp: String? = null): String? {
            val appCtx = context.applicationContext
            val server = getOrStartServer(appCtx)
            val localIp = preferredLocalIp?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
                ?: LanNetworkUtil.getLocalNetworkInfo(appCtx).ipAddress
            if (localIp == "0.0.0.0") return null
            return server.buildSpeedTestUrl(localIp)
        }

        fun ensureDriveProxyUrl(
            context: Context,
            fileId: String,
            title: String = "Google Drive Video",
            preferredLocalIp: String? = null
        ): String? {
            if (!DriveOAuthManager.isValidDriveFileId(fileId)) return null
            val appCtx = context.applicationContext
            val server = getOrStartServer(appCtx)
            runCatching {
                val intent = Intent(appCtx, PhoneMediaHostService::class.java).apply {
                    putExtra(EXTRA_TITLE, "Streaming: $title")
                }
                ContextCompat.startForegroundService(appCtx, intent)
            }
            val localIp = preferredLocalIp?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
                ?: LanNetworkUtil.getLocalNetworkInfo(appCtx).ipAddress
            if (localIp == "0.0.0.0") return null
            return server.buildDriveProxyUrl(localIp, fileId)
        }

        fun stopHosting(context: Context) {
            runCatching {
                context.stopService(Intent(context, PhoneMediaHostService::class.java))
            }
        }
    }
}
