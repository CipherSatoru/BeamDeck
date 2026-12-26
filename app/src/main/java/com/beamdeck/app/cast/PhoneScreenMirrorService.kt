package com.beamdeck.app.cast

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.Display
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.beamdeck.app.MainActivity
import com.beamdeck.app.R
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * High-Speed Live Phone Screen + Internal Audio Mirroring Service (API 21-35).
 * - Video: Adaptive Auto quality (adjusts JPEG quality dynamically based on real encode time for smooth 25 fps)
 *   + manual 360p / 540p / 720p / 1080p selection
 * - Audio: Captures internal app sound (44.1 kHz 16-bit mono PCM) via isolated API 29+ AudioPlaybackCaptureConfiguration
 *   when RECORD_AUDIO is granted; falls back smoothly to video-only if denied
 * - Android 14/15 compliant: conditional mediaProjection|microphone FGS type before getMediaProjection() + Callback before createVirtualDisplay()
 */
class PhoneScreenMirrorService : Service() {

    private val captureLock = Any()
    private val audioLock = Any()

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    @Volatile
    private var audioRecord: AudioRecord? = null
    @Volatile
    private var audioThread: Thread? = null
    @Volatile
    private var audioRunning: Boolean = false

    private var displayManager: DisplayManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var currentQuality: MirrorQuality = MirrorQuality.AUTO
    @Volatile
    private var dynamicJpegQuality: Int = MirrorQuality.AUTO.jpegQuality
    private var captureWidth: Int = 0
    private var captureHeight: Int = 0
    private var captureDpi: Int = 240

    private var frameBitmap: Bitmap? = null
    private var packedPixels: ByteArray? = null
    private val jpegOut = ByteArrayOutputStream(64 * 1024)

    @Volatile
    private var lastEncodedMs: Long = 0L
    private var fpsWindowStartMs: Long = 0L
    private var fpsCounter: Int = 0
    @Volatile
    private var notifyExternalOnStop: Boolean = true
    @Volatile
    private var capturing: Boolean = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopMirrorInternal(notifyExternal = true)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY && capturing) {
                captureHandler?.post { reconfigureSurfaceIfNeeded(force = false) }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                val notify = intent.getBooleanExtra(EXTRA_NOTIFY_TV, true)
                stopMirrorInternal(notifyExternal = notify)
                return START_NOT_STICKY
            }

            ACTION_SET_QUALITY -> {
                val q = MirrorQuality.fromId(intent.getStringExtra(EXTRA_QUALITY))
                currentQuality = q
                dynamicJpegQuality = q.jpegQuality
                ScreenMirrorBus.setState { it.copy(quality = q) }
                captureHandler?.post { reconfigureSurfaceIfNeeded(force = true) }
                return START_NOT_STICKY
            }
        }

        // CRITICAL for Android 10-14: MUST enter mediaProjection foreground mode BEFORE getMediaProjection()!
        val quality = MirrorQuality.fromId(intent?.getStringExtra(EXTRA_QUALITY))
        currentQuality = quality
        dynamicJpegQuality = quality.jpegQuality
        val streamUrl = intent?.getStringExtra(EXTRA_STREAM_URL)
        val notification = buildNotification("Mirroring phone screen (${quality.label})")
        val hasRecordAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val fgsType = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasRecordAudio ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            else -> 0
        }
        val fgsOk = runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, fgsType)
            true
        }.getOrElse {
            // Defensive fallback if OEM restricts combined FGS types
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    ServiceCompat.startForeground(this, NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                    true
                }.getOrDefault(false)
            } else false
        }
        if (!fgsOk) {
            ScreenMirrorBus.setState {
                it.copy(active = false, error = "Could not start screen capture service on this phone.")
            }
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            ScreenMirrorBus.setState {
                it.copy(active = false, error = "Screen mirroring permission was not granted.")
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        startCapturePipeline(resultCode, resultData, quality, streamUrl)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseCaptureResources()
        releaseLocks()
        PhoneMediaHostService.releaseServerIfUnused()
        super.onDestroy()
    }

    private fun startCapturePipeline(
        resultCode: Int,
        resultData: Intent,
        quality: MirrorQuality,
        streamUrl: String?
    ) {
        releaseCaptureResources()
        acquireLocks()
        notifyExternalOnStop = true

        val thread = HandlerThread("BeamDeck-ScreenMirror").apply { start() }
        val handler = Handler(thread.looper)

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        val projection = runCatching { mgr?.getMediaProjection(resultCode, resultData) }.getOrNull()
        if (projection == null) {
            runCatching { thread.quitSafely() }
            ScreenMirrorBus.setState {
                it.copy(active = false, error = "Phone rejected screen capture session. Try tapping Mirror again.")
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val (w, h, dpi) = computeTargetSize(quality)
        val reader = createImageReader(w, h, handler)

        // CRITICAL on Android 14 (API 34+): registerCallback BEFORE createVirtualDisplay!
        projection.registerCallback(projectionCallback, handler)

        val vd = runCatching {
            projection.createVirtualDisplay(
                "BeamDeck-Mirror",
                w,
                h,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
        }.getOrNull()

        if (vd == null) {
            runCatching { reader.close() }
            runCatching { projection.unregisterCallback(projectionCallback) }
            runCatching { projection.stop() }
            runCatching { thread.quitSafely() }
            ScreenMirrorBus.setState {
                it.copy(active = false, error = "Failed to initialize virtual display for screen mirroring.")
            }
            stopMirrorInternal(notifyExternal = true)
            return
        }

        synchronized(captureLock) {
            captureThread = thread
            captureHandler = handler
            mediaProjection = projection
            imageReader = reader
            virtualDisplay = vd
            captureWidth = w
            captureHeight = h
            captureDpi = dpi
            fpsWindowStartMs = System.currentTimeMillis()
            fpsCounter = 0
            capturing = true
        }
        runCatching { displayManager?.registerDisplayListener(displayListener, handler) }

        val audioStarted = startInternalAudioCapture(projection)

        ScreenMirrorBus.setState {
            it.copy(
                active = true,
                quality = quality,
                captureFps = 0,
                audioActive = audioStarted,
                streamUrl = streamUrl,
                error = null
            )
        }
    }

    private fun startInternalAudioCapture(projection: MediaProjection): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val hasPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return false

        synchronized(audioLock) {
            stopAudioCaptureLocked()
            val recorder = Api29AudioCapture.createRecorder(projection, ScreenMirrorBus.AUDIO_SAMPLE_RATE)
                ?: return false
            val started = runCatching {
                recorder.startRecording()
                true
            }.getOrDefault(false)
            if (!started) {
                runCatching { recorder.release() }
                return false
            }

            audioRecord = recorder
            audioRunning = true
            val t = Thread({
                // 20ms chunk at 44.1 kHz 16-bit mono = 1764 bytes (even, crisp low-latency packets)
                val chunk = ByteArray(1764)
                while (capturing && audioRunning) {
                    val read = runCatching { recorder.read(chunk, 0, chunk.size) }.getOrDefault(-1)
                    if (read > 0) {
                        ScreenMirrorBus.publishAudioPcm(chunk.copyOf(read))
                    } else if (read < 0) {
                        break
                    }
                }
            }, "BeamDeck-MirrorAudio")
            audioThread = t
            t.start()
            return true
        }
    }

    private fun stopAudioCapture() {
        synchronized(audioLock) {
            stopAudioCaptureLocked()
        }
    }

    /** Caller MUST hold [audioLock]. */
    private fun stopAudioCaptureLocked() {
        audioRunning = false
        val rec = audioRecord
        audioRecord = null
        val t = audioThread
        audioThread = null
        runCatching { rec?.stop() }
        runCatching { t?.interrupt() }
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(300L) }
        }
        runCatching { rec?.release() }
    }

    private fun reconfigureSurfaceIfNeeded(force: Boolean) {
        synchronized(captureLock) {
            if (!capturing) return
            val vd = virtualDisplay ?: return
            val handler = captureHandler ?: return
            val (newW, newH, newDpi) = computeTargetSize(currentQuality)
            if (!force && newW == captureWidth && newH == captureHeight) return

            captureWidth = newW
            captureHeight = newH
            captureDpi = newDpi

            val oldReader = imageReader
            runCatching { oldReader?.setOnImageAvailableListener(null, null) }
            val newReader = createImageReader(newW, newH, handler)
            imageReader = newReader
            runCatching {
                vd.surface = null
                vd.resize(newW, newH, newDpi)
                vd.surface = newReader.surface
            }
            runCatching { oldReader?.close() }
            runCatching { frameBitmap?.recycle() }
            frameBitmap = null
            packedPixels = null
        }
    }

    private fun createImageReader(width: Int, height: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                processLatestImage(reader)
            }, handler)
        }
    }

    private fun processLatestImage(reader: ImageReader) {
        synchronized(captureLock) {
            if (!capturing || reader !== imageReader) {
                runCatching { reader.acquireLatestImage()?.close() }
                return
            }
            val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
            try {
                val now = System.currentTimeMillis()
                val minIntervalMs = (1000L / currentQuality.targetFps.coerceAtLeast(10))
                if (now - lastEncodedMs < minIntervalMs && ScreenMirrorBus.getLatestFrame() != null) {
                    return
                }
                val plane = image.planes.firstOrNull() ?: return
                val buffer = plane.buffer ?: return
                val width = image.width
                val height = image.height
                if (width <= 0 || height <= 0) return

                val pixelStride = plane.pixelStride.coerceAtLeast(4)
                val rowStride = plane.rowStride
                val rowBytes = width * pixelStride
                val packedTotal = rowBytes * height
                val bmp = ensureBitmap(frameBitmap, width, height).also { frameBitmap = it }

                buffer.rewind()
                if (rowStride == rowBytes && buffer.remaining() >= packedTotal) {
                    bmp.copyPixelsFromBuffer(buffer)
                } else {
                    var packed = packedPixels
                    if (packed == null || packed.size < packedTotal) {
                        packed = ByteArray(packedTotal)
                        packedPixels = packed
                    }
                    val limit = buffer.limit()
                    for (row in 0 until height) {
                        val srcPos = row * rowStride
                        val copyLen = minOf(rowBytes, (limit - srcPos).coerceAtLeast(0))
                        if (copyLen <= 0) break
                        buffer.position(srcPos)
                        buffer.get(packed, row * rowBytes, copyLen)
                    }
                    bmp.copyPixelsFromBuffer(ByteBuffer.wrap(packed, 0, packedTotal))
                }

                val encStart = System.currentTimeMillis()
                val jpegQ = if (currentQuality == MirrorQuality.AUTO) dynamicJpegQuality else currentQuality.jpegQuality
                jpegOut.reset()
                bmp.compress(Bitmap.CompressFormat.JPEG, jpegQ, jpegOut)
                val encElapsed = System.currentTimeMillis() - encStart

                // Auto mode dynamically tunes JPEG compression to maintain snappy low-latency FPS
                if (currentQuality == MirrorQuality.AUTO) {
                    if (encElapsed > 28L || jpegOut.size() > 75_000) {
                        dynamicJpegQuality = (dynamicJpegQuality - 4).coerceAtLeast(44)
                    } else if (encElapsed < 14L && jpegOut.size() < 42_000) {
                        dynamicJpegQuality = (dynamicJpegQuality + 2).coerceAtMost(66)
                    }
                }

                val bytes = jpegOut.toByteArray()
                lastEncodedMs = now
                ScreenMirrorBus.publishFrame(bytes, width, height)

                fpsCounter++
                if (now - fpsWindowStartMs >= 1000L) {
                    val fps = ((fpsCounter * 1000L) / max(1L, now - fpsWindowStartMs)).toInt()
                    fpsCounter = 0
                    fpsWindowStartMs = now
                    ScreenMirrorBus.setState { st -> if (st.active) st.copy(captureFps = fps) else st }
                }
            } catch (_: Throwable) {
                // Skip malformed frame during rotation transition
            } finally {
                runCatching { image.close() }
            }
        }
    }

    private fun ensureBitmap(existing: Bitmap?, width: Int, height: Int): Bitmap {
        if (existing != null && !existing.isRecycled && existing.width == width && existing.height == height) {
            return existing
        }
        runCatching { existing?.recycle() }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    }

    private fun computeTargetSize(quality: MirrorQuality): Triple<Int, Int, Int> {
        var rawW = 0
        var rawH = 0
        var dpi = resources.displayMetrics.densityDpi.coerceIn(120, 480)

        runCatching {
            val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
            if (display != null) {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                display.getRealMetrics(dm)
                if (dm.widthPixels >= 240 && dm.heightPixels >= 240) {
                    rawW = dm.widthPixels
                    rawH = dm.heightPixels
                    dpi = dm.densityDpi.coerceIn(120, 480)
                }
            }
        }
        if (rawW < 240 || rawH < 240) {
            val fallback = resources.displayMetrics
            rawW = fallback.widthPixels.coerceAtLeast(360)
            rawH = fallback.heightPixels.coerceAtLeast(360)
        }

        val maxSide = max(rawW, rawH).toFloat()
        val scale = if (maxSide > quality.maxDim) quality.maxDim / maxSide else 1f
        val targetW = ((rawW * scale).roundToInt() and -2).coerceAtLeast(240)
        val targetH = ((rawH * scale).roundToInt() and -2).coerceAtLeast(240)
        val scaledDpi = (dpi * scale).roundToInt().coerceIn(120, 420)
        return Triple(targetW, targetH, scaledDpi)
    }

    private fun stopMirrorInternal(notifyExternal: Boolean) {
        val wasActive = ScreenMirrorBus.isActive
        releaseCaptureResources()
        releaseLocks()
        ScreenMirrorBus.setState {
            it.copy(active = false, captureFps = 0, audioActive = false, streamUrl = null)
        }
        PhoneMediaHostService.releaseServerIfUnused()
        if (wasActive && notifyExternal && notifyExternalOnStop) {
            notifyExternalOnStop = false
            runCatching { ScreenMirrorBus.onExternalStop?.invoke() }
        }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun releaseCaptureResources() {
        val threadToQuit: HandlerThread?
        capturing = false
        stopAudioCapture()
        synchronized(captureLock) {
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
            runCatching { imageReader?.setOnImageAvailableListener(null, null) }
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
            runCatching { imageReader?.close() }
            imageReader = null
            val mp = mediaProjection
            mediaProjection = null
            if (mp != null) {
                runCatching { mp.unregisterCallback(projectionCallback) }
                runCatching { mp.stop() }
            }
            runCatching { frameBitmap?.recycle() }
            frameBitmap = null
            packedPixels = null
            threadToQuit = captureThread
            captureThread = null
            captureHandler = null
        }
        runCatching { threadToQuit?.quitSafely() }
        ScreenMirrorBus.wakeAllWaiters()
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BeamDeck:ScreenMirrorWake")?.apply {
                setReferenceCounted(false)
                acquire(3 * 60 * 60 * 1000L)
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
            wifiLock = wm?.createWifiLock(mode, "BeamDeck:ScreenMirrorWifi")?.apply {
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
                "BeamDeck Screen Mirroring",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Live phone screen & audio mirroring to your TV over local Wi-Fi"
            }
            mgr?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(subtitle: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val openPi = PendingIntent.getActivity(this, 10, openIntent, piFlags)

        val stopIntent = Intent(this, PhoneScreenMirrorService::class.java).apply {
            action = ACTION_STOP
            putExtra(EXTRA_NOTIFY_TV, true)
        }
        val stopPi = PendingIntent.getService(this, 11, stopIntent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_beamdeck)
            .setContentTitle("BeamDeck Screen Mirroring")
            .setContentText(subtitle)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "beamdeck_screen_mirror"
        private const val NOTIF_ID = 2002
        private const val ACTION_STOP = "com.beamdeck.app.STOP_SCREEN_MIRROR"
        private const val ACTION_SET_QUALITY = "com.beamdeck.app.SET_MIRROR_QUALITY"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"
        private const val EXTRA_QUALITY = "quality"
        private const val EXTRA_STREAM_URL = "stream_url"
        private const val EXTRA_NOTIFY_TV = "notify_tv"

        fun start(
            context: Context,
            resultCode: Int,
            resultData: Intent,
            quality: MirrorQuality,
            streamUrl: String,
            onExternalStop: () -> Unit
        ) {
            ScreenMirrorBus.onExternalStop = onExternalStop
            val intent = Intent(context.applicationContext, PhoneScreenMirrorService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
                putExtra(EXTRA_QUALITY, quality.id)
                putExtra(EXTRA_STREAM_URL, streamUrl)
            }
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun updateQuality(context: Context, quality: MirrorQuality) {
            if (!ScreenMirrorBus.isActive) return
            val intent = Intent(context.applicationContext, PhoneScreenMirrorService::class.java).apply {
                action = ACTION_SET_QUALITY
                putExtra(EXTRA_QUALITY, quality.id)
            }
            runCatching { context.applicationContext.startService(intent) }
        }

        fun stop(context: Context, notifyTv: Boolean = true) {
            val intent = Intent(context.applicationContext, PhoneScreenMirrorService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_NOTIFY_TV, notifyTv)
            }
            runCatching { context.applicationContext.startService(intent) }
        }
    }
}

/**
 * Isolated API 29+ class so ART never resolves AudioPlaybackCaptureConfiguration or AudioRecord.Builder
 * on Android 5–9 (API 21–28) devices.
 */
@RequiresApi(Build.VERSION_CODES.Q)
private object Api29AudioCapture {
    @SuppressLint("MissingPermission")
    fun createRecorder(projection: MediaProjection, sampleRate: Int): AudioRecord? {
        return runCatching {
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) return null

            val config = android.media.AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            val recorder = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder.release() }
                null
            } else {
                recorder
            }
        }.getOrNull()
    }
}
