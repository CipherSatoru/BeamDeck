package com.beamdeck.app.cast

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.beamdeck.app.tv.TvBridgeBus
import com.beamdeck.app.tv.TvCompanionService
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max
import kotlin.math.min

/**
 * Fullscreen TV Live Phone Screen Mirror Receiver:
 * - Zero-lag binary length-prefixed JPEG stream over local LAN (/mirror/<token>)
 * - Decodes in RGB_565 (half memory footprint for 1 GB RAM TVs) and draws directly to SurfaceView
 * - All SurfaceHolder.lockCanvas() and Bitmap swap/recycle operations are serialized under renderLock
 * - True sticky immersive fullscreen (API 21-35) with 5% overscan >=16sp auto-hiding HUD
 */
class TvScreenMirrorActivity : ComponentActivity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var hudBar: LinearLayout
    private lateinit var hudTitle: TextView
    private lateinit var hudHint: TextView
    private lateinit var statusLabel: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val renderLock = Any()

    @Volatile
    private var surfaceReady = false

    @Volatile
    private var running = false

    @Volatile
    private var statusBannerVisible = true

    @Volatile
    private var activeUrl: String? = null

    @Volatile
    private var activeDeviceName: String = "Phone"

    @Volatile
    private var activeQuality: String = "720p"

    @Volatile
    private var currentConn: HttpURLConnection? = null

    private var lastFrameBitmap: Bitmap? = null
    private var readerThread: Thread? = null
    @Volatile
    private var audioTrack: android.media.AudioTrack? = null

    private val hideHudRunnable = Runnable {
        hudBar.animate().alpha(0f).setDuration(250L).start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0D0E11"))
        }

        surfaceView = SurfaceView(this).apply {
            holder.addCallback(this@TvScreenMirrorActivity)
        }
        root.addView(
            surfaceView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        statusLabel = TextView(this).apply {
            text = "Connecting to phone screen…"
            setTextColor(Color.parseColor("#F4F2EC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(14), dp(24), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC161920"))
                cornerRadius = dp(12).toFloat()
            }
        }
        root.addView(
            statusLabel,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        hudBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC161920"))
                cornerRadius = dp(999).toFloat()
            }
        }
        hudTitle = TextView(this).apply {
            text = "LIVE · Mirroring"
            setTextColor(Color.parseColor("#F4F2EC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        hudHint = TextView(this).apply {
            text = "  ·  Press BACK to stop"
            setTextColor(Color.parseColor("#A5A9B3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            maxLines = 1
        }
        hudBar.addView(hudTitle)
        hudBar.addView(hudHint)

        val hudLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        ).apply {
            setMargins(dp(48), dp(28), dp(48), 0)
        }
        root.addView(hudBar, hudLp)

        setContentView(root)

        lifecycleScope.launch {
            TvBridgeBus.mirrorStopEvents.collectLatest {
                finish()
            }
        }

        applyIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        hideSystemBars()
        applyIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        TvBridgeBus.setForegroundActivity(this)
        hideSystemBars()
    }

    override fun onPause() {
        TvBridgeBus.clearForegroundActivity(this)
        super.onPause()
    }

    override fun onDestroy() {
        stopReader()
        synchronized(renderLock) {
            surfaceReady = false
            runCatching { lastFrameBitmap?.recycle() }
            lastFrameBitmap = null
        }
        TvBridgeBus.updateState { it.copy(mirrorActive = false, mirrorUrl = null) }
        TvCompanionService.instance?.broadcastMirrorState(active = false, fps = 0)
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            finish()
            return true
        }
        showHudBriefly()
        return super.onKeyDown(keyCode, event)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        synchronized(renderLock) {
            surfaceReady = true
            drawBitmapLocked(lastFrameBitmap)
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        synchronized(renderLock) {
            surfaceReady = true
            drawBitmapLocked(lastFrameBitmap)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        synchronized(renderLock) {
            surfaceReady = false
        }
    }

    private fun applyIntent(intent: Intent?) {
        val st = TvBridgeBus.uiState.value
        val url = intent?.getStringExtra(EXTRA_URL) ?: st.mirrorUrl
        val device = intent?.getStringExtra(EXTRA_DEVICE_NAME) ?: st.mirrorDeviceName.ifBlank { "Phone" }
        val quality = intent?.getStringExtra(EXTRA_QUALITY) ?: st.mirrorQuality.ifBlank { "720p" }
        if (url.isNullOrBlank()) {
            finish()
            return
        }
        activeDeviceName = device
        activeQuality = quality
        hudTitle.text = "LIVE · $device · $quality"
        showStatusBanner("Connecting to $device…")
        showHudBriefly()

        activeUrl = url
        startReader(url)
    }

    private fun showStatusBanner(message: String) {
        statusBannerVisible = true
        mainHandler.post {
            statusLabel.text = message
            statusLabel.visibility = View.VISIBLE
        }
    }

    private fun hideStatusBannerIfShown() {
        if (!statusBannerVisible) return
        statusBannerVisible = false
        mainHandler.post {
            statusLabel.visibility = View.GONE
            showHudBriefly()
        }
    }

    private val audioLock = Object()
    @Volatile
    private var audioTrackFailed = false

    /** Caller MUST hold [audioLock]. */
    private fun ensureAudioTrackLocked(): android.media.AudioTrack? {
        if (audioTrackFailed) return null
        audioTrack?.let { if (it.state == android.media.AudioTrack.STATE_INITIALIZED) return it }
        var created: android.media.AudioTrack? = null
        return try {
            val sampleRate = ScreenMirrorBus.AUDIO_SAMPLE_RATE
            val minBuf = android.media.AudioTrack.getMinBufferSize(
                sampleRate,
                android.media.AudioFormat.CHANNEL_OUT_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                audioTrackFailed = true
                return null
            }
            val track = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                android.media.AudioTrack.Builder()
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build()
                    )
                    .setAudioFormat(
                        android.media.AudioFormat.Builder()
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                android.media.AudioTrack(
                    android.media.AudioManager.STREAM_MUSIC,
                    sampleRate,
                    android.media.AudioFormat.CHANNEL_OUT_MONO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2,
                    android.media.AudioTrack.MODE_STREAM
                )
            }
            created = track
            if (track.state != android.media.AudioTrack.STATE_INITIALIZED) {
                runCatching { track.release() }
                audioTrackFailed = true
                return null
            }
            track.play()
            audioTrack = track
            track
        } catch (_: Throwable) {
            runCatching { created?.release() }
            audioTrackFailed = true
            null
        }
    }

    private fun releaseAudioTrack() {
        synchronized(audioLock) {
            val tr = audioTrack
            audioTrack = null
            runCatching { tr?.pause() }
            runCatching { tr?.flush() }
            runCatching { tr?.release() }
        }
    }

    private fun startReader(url: String) {
        stopReader()
        audioTrackFailed = false
        running = true
        val thread = Thread({
            var frameBuf = ByteArray(192 * 1024)
            var audioBuf = ByteArray(8192)
            val decodeOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
                inTempStorage = ByteArray(32 * 1024)
            }
            var reconnectAttempts = 0
            var receivedAnyFrame = false

            try {
                while (running && activeUrl == url) {
                    var conn: HttpURLConnection? = null
                    try {
                        conn = (URL(url).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 5_000
                            readTimeout = 4_500
                            useCaches = false
                        }
                        currentConn = conn
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            throw RuntimeException("HTTP $code")
                        }

                        val input = DataInputStream(BufferedInputStream(conn.inputStream, 131072))
                        reconnectAttempts = 0
                        var fpsWindowStart = System.currentTimeMillis()
                        var fpsCount = 0

                        while (running && activeUrl == url) {
                            val rawLen = input.readInt()
                            if (rawLen == 0) {
                                // Keepalive on static phone screen
                                continue
                            }
                            if (rawLen < 0) {
                                // Live internal phone audio PCM packet (44.1 kHz 16-bit mono)
                                val audioLen = -rawLen
                                if (audioLen <= 0 || audioLen > 256 * 1024) {
                                    throw RuntimeException("Invalid audio chunk size: $audioLen")
                                }
                                if (audioBuf.size < audioLen) {
                                    audioBuf = ByteArray(audioLen)
                                }
                                input.readFully(audioBuf, 0, audioLen)
                                synchronized(audioLock) {
                                    if (running) {
                                        val tr = ensureAudioTrackLocked()
                                        if (tr != null) {
                                            runCatching {
                                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                                    tr.write(audioBuf, 0, audioLen, android.media.AudioTrack.WRITE_NON_BLOCKING)
                                                } else {
                                                    tr.write(audioBuf, 0, audioLen)
                                                }
                                            }
                                        }
                                    }
                                }
                                continue
                            }
                            val len = rawLen
                            if (len > 8 * 1024 * 1024) {
                                throw RuntimeException("Invalid frame size: $len")
                            }
                            if (frameBuf.size < len) {
                                frameBuf = ByteArray(max(len, frameBuf.size * 2))
                            }
                            input.readFully(frameBuf, 0, len)

                            val bmp = BitmapFactory.decodeByteArray(frameBuf, 0, len, decodeOpts)
                            if (bmp != null) {
                                synchronized(renderLock) {
                                    if (!running) {
                                        runCatching { bmp.recycle() }
                                    } else {
                                        drawBitmapLocked(bmp)
                                        val prev = lastFrameBitmap
                                        lastFrameBitmap = bmp
                                        if (prev != null && prev !== bmp && !prev.isRecycled) {
                                            runCatching { prev.recycle() }
                                        }
                                    }
                                }
                                if (!receivedAnyFrame) {
                                    receivedAnyFrame = true
                                    TvCompanionService.instance?.broadcastMirrorState(active = true, fps = 1)
                                }
                                hideStatusBannerIfShown()
                                fpsCount++
                                val now = System.currentTimeMillis()
                                if (now - fpsWindowStart >= 1_000L) {
                                    val fps = ((fpsCount * 1000L) / max(1L, now - fpsWindowStart)).toInt()
                                    fpsCount = 0
                                    fpsWindowStart = now
                                    TvCompanionService.instance?.broadcastMirrorState(active = true, fps = fps)
                                    mainHandler.post {
                                        hudTitle.text = "LIVE · $activeDeviceName · $activeQuality · $fps fps"
                                    }
                                }
                            }
                        }
                    } catch (_: Throwable) {
                        if (!running || activeUrl != url) break
                        if (!TvBridgeBus.uiState.value.mirrorActive) {
                            mainHandler.post { finish() }
                            break
                        }
                        reconnectAttempts++
                        if (reconnectAttempts > 6) {
                            showStatusBanner("Screen mirroring ended.")
                            runCatching { Thread.sleep(1_200L) }
                            mainHandler.post { finish() }
                            break
                        }
                        showStatusBanner(
                            if (receivedAnyFrame) "Reconnecting to $activeDeviceName…"
                            else "Waiting for $activeDeviceName…"
                        )
                        runCatching { Thread.sleep(450L) }
                    } finally {
                        runCatching { conn?.disconnect() }
                        if (currentConn === conn) currentConn = null
                    }
                }
            } finally {
                releaseAudioTrack()
            }
        }, "BeamDeck-TvMirrorReader")
        readerThread = thread
        thread.start()
    }

    private fun stopReader() {
        running = false
        runCatching { currentConn?.disconnect() }
        currentConn = null
        val t = readerThread
        readerThread = null
        runCatching { t?.interrupt() }
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(250L) }
        }
        releaseAudioTrack()
    }

    /** Caller MUST hold [renderLock]. */
    private fun drawBitmapLocked(bmp: Bitmap?) {
        if (!surfaceReady || bmp == null || bmp.isRecycled) return
        val holder = surfaceView.holder
        val canvas = runCatching { holder.lockCanvas() }.getOrNull() ?: return
        try {
            val cw = canvas.width
            val ch = canvas.height
            canvas.drawColor(Color.parseColor("#0D0E11"))
            val bw = bmp.width.coerceAtLeast(1)
            val bh = bmp.height.coerceAtLeast(1)
            val scale = min(cw.toFloat() / bw.toFloat(), ch.toFloat() / bh.toFloat())
            val dstW = (bw * scale).toInt()
            val dstH = (bh * scale).toInt()
            val left = (cw - dstW) / 2
            val top = (ch - dstH) / 2
            val dstRect = Rect(left, top, left + dstW, top + dstH)
            runCatching { canvas.drawBitmap(bmp, null, dstRect, drawPaint) }
        } finally {
            runCatching { holder.unlockCanvasAndPost(canvas) }
        }
    }

    private fun showHudBriefly() {
        mainHandler.removeCallbacks(hideHudRunnable)
        hudBar.animate().cancel()
        hudBar.alpha = 1f
        mainHandler.postDelayed(hideHudRunnable, 3_500L)
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        const val EXTRA_URL = "mirror_url"
        const val EXTRA_DEVICE_NAME = "mirror_device_name"
        const val EXTRA_QUALITY = "mirror_quality"
    }
}
