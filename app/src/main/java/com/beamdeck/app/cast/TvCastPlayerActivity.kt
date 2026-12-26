package com.beamdeck.app.cast

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.beamdeck.app.R
import com.beamdeck.app.net.CastMediaType
import com.beamdeck.app.net.CastPlaybackState
import com.beamdeck.app.tv.CastPlayerCommand
import com.beamdeck.app.tv.CastQueueEntry
import com.beamdeck.app.tv.TvBridgeBus
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.TvFocusableSurface
import com.beamdeck.app.vitron.NightDimmerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Fullscreen TV Hardware Cast & Google Drive Player:
 * - Internet-tuned lookahead buffering (15-50s pre-buffer + 6x retry) for lag-free Google Drive & web links
 * - Multi-quality picker (Auto / Original / 1080p / 720p / 480p / 360p) with automatic rebuffer step-down
 * - YouTube-style dual-layer buffered progress bar (dark track + light-grey loaded bar + vermilion playhead)
 * - True sticky immersive fullscreen + Aspect Ratio switcher (Original Fit / Fill Screen / Stretch 16:9)
 */
class TvCastPlayerActivity : ComponentActivity() {

    private var exoPlayer by mutableStateOf<ExoPlayer?>(null)
    private var queue by mutableStateOf<List<CastQueueEntry>>(emptyList())
    private var currentIndex by mutableIntStateOf(0)

    private var isPlaying by mutableStateOf(false)
    private var isBuffering by mutableStateOf(true)
    private var loadingStatusText by mutableStateOf<String?>(null)
    private var resolvedTitleOverride by mutableStateOf<String?>(null)
    private var isGoogleDriveSource by mutableStateOf(false)
    private var isNetworkStream by mutableStateOf(false)
    private var resizeModeIndex by mutableIntStateOf(0) // 0=Fit, 1=Fill(Crop), 2=Stretch

    private var positionMs by mutableLongStateOf(0L)
    private var bufferedPositionMs by mutableLongStateOf(0L)
    private var durationMs by mutableLongStateOf(0L)
    private var videoWidth by mutableIntStateOf(0)
    private var videoHeight by mutableIntStateOf(0)
    private var videoCodec by mutableStateOf("")
    private var bitrateKbps by mutableIntStateOf(0)

    private var selectedQuality by mutableStateOf("Auto")
    private var availableQualities by mutableStateOf<List<String>>(listOf("Auto"))
    private var bufferMode by mutableStateOf("STANDARD")
    private var showQualityPicker by mutableStateOf(false)
    private var activeDriveVariants: List<DriveStreamVariant> = emptyList()
    private var activeDriveHeaders: Map<String, String> = emptyMap()
    private var activeDriveVariantId: String? = null
    private var activeStreamUrl: String? = null
    private var activeCacheKey: String? = null
    private var activeRequestHeaders: Map<String, String> = emptyMap()
    private var activeMediaType: CastMediaType = CastMediaType.VIDEO
    private var activeInternetMode: Boolean = false
    private val failedDriveVariantIds = HashSet<String>()
    private val rebufferTimestamps = ArrayList<Long>()
    private var lastUserSeekMs: Long = 0L
    private var cachedContiguousEndMs: Long = 0L
    private var cacheSizeMb by mutableLongStateOf(0L)

    private var showOsd by mutableStateOf(true)
    private var showTechInfo by mutableStateOf(false)
    private var slideshowActive by mutableStateOf(false)
    private var errorMessage by mutableStateOf<String?>(null)
    private var currentPhotoBitmap by mutableStateOf<Bitmap?>(null)

    private var osdHideJob: Job? = null
    private var slideshowJob: Job? = null
    private var resolveJob: Job? = null
    private var lastSavedPosMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        bufferMode = com.beamdeck.app.BeamDeckApp.instance.prefs.streamBufferMode
        TvBridgeBus.updateState { it.copy(pendingCastLaunchSeq = 0L) }

        // Pre-warm on-disk SimpleCache off the Main Thread so TV eMMC SQLite init never blocks UI
        lifecycleScope.launch(Dispatchers.IO) {
            VideoCacheStore.getOrCreate(applicationContext)
        }

        if (TvBridgeBus.latestCastQueue.isNotEmpty()) {
            queue = TvBridgeBus.latestCastQueue.toList()
            currentIndex = 0
        }

        lifecycleScope.launch {
            TvBridgeBus.castCommands.collect { cmd ->
                handleCommand(cmd)
            }
        }

        lifecycleScope.launch {
            while (isActive) {
                val player = exoPlayer
                if (player != null) {
                    val cur = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration.coerceAtLeast(0L)
                    val rawBuf = player.bufferedPosition.coerceAtLeast(cur)
                    if (isNetworkStream && VideoCacheStore.isReady() && cur <= cachedContiguousEndMs + 15_000L && rawBuf > cachedContiguousEndMs) {
                        cachedContiguousEndMs = rawBuf
                    }
                    val effectiveBuf = if (isNetworkStream && VideoCacheStore.isReady() && cur <= cachedContiguousEndMs) {
                        maxOf(rawBuf, cachedContiguousEndMs)
                    } else {
                        rawBuf
                    }
                    positionMs = cur
                    bufferedPositionMs = if (dur > 0L) effectiveBuf.coerceIn(cur, dur) else effectiveBuf
                    durationMs = dur
                    isPlaying = player.isPlaying
                }
                if (showTechInfo && VideoCacheStore.isReady()) {
                    cacheSizeMb = withContext(Dispatchers.IO) {
                        VideoCacheStore.cachedBytes() / (1024L * 1024L)
                    }
                }
                publishCastState()
                delay(500L)
            }
        }

        setContent {
            com.beamdeck.app.ui.theme.BeamDeckTheme(forceDark = true) {
                val tvUi by TvBridgeBus.uiState.collectAsState()
                val current = queue.getOrNull(currentIndex)
                Box(modifier = Modifier.fillMaxSize()) {
                CastPlayerScreen(
                    entry = current,
                    displayTitle = resolvedTitleOverride ?: current?.title.orEmpty(),
                    isGoogleDrive = isGoogleDriveSource,
                    isNetworkStream = isNetworkStream,
                    resizeModeIndex = resizeModeIndex,
                    selectedQuality = selectedQuality,
                    availableQualities = availableQualities,
                    bufferMode = bufferMode,
                    cacheSizeMb = cacheSizeMb,
                    showQualityPicker = showQualityPicker,
                    loadingStatusText = loadingStatusText,
                    exoPlayer = exoPlayer,
                    photoBitmap = currentPhotoBitmap,
                    isPlaying = isPlaying,
                    isBuffering = isBuffering,
                    positionMs = positionMs,
                    bufferedPositionMs = bufferedPositionMs,
                    durationMs = durationMs,
                    width = videoWidth,
                    height = videoHeight,
                    codec = videoCodec,
                    bitrateKbps = bitrateKbps,
                    queueSize = queue.size,
                    queueIndex = currentIndex,
                    showOsd = showOsd,
                    showTechInfo = showTechInfo,
                    slideshowActive = slideshowActive,
                    errorMessage = errorMessage,
                    onSelectQuality = { q ->
                        showQualityPicker = false
                        applyQualitySelection(q)
                    },
                    onSelectBufferMode = { mode ->
                        showQualityPicker = false
                        applyBufferMode(mode)
                    },
                    onDismissQualityPicker = {
                        showQualityPicker = false
                        revealOsd()
                    },
                    onRetry = { loadCurrentItem(resumeMs = lastSavedPosMs) },
                    onClose = { finishPlayback() }
                )

                // In-app Night Dimmer fallback scrim when system overlay isn't active (e.g. low-RAM Go TV)
                if (tvUi.dimmerLevel > 0.01f && !NightDimmerController.isSystemOverlayActive) {
                    val scrimColor = if (tvUi.warmFilter) {
                        Color(0xFF1C0C00).copy(alpha = tvUi.dimmerLevel)
                    } else {
                        Color.Black.copy(alpha = tvUi.dimmerLevel)
                    }
                    Box(modifier = Modifier.fillMaxSize().background(scrimColor))
                }
            }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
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

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        hideSystemBars()
        TvBridgeBus.updateState { it.copy(pendingCastLaunchSeq = 0L) }
        val latest = TvBridgeBus.latestCastQueue.toList()
        if (latest.isNotEmpty() && latest != queue) {
            queue = latest
            currentIndex = 0
            lastSavedPosMs = 0L
            loadCurrentItem(resumeMs = 0L)
        }
    }

    override fun onStart() {
        super.onStart()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val current = queue.getOrNull(currentIndex)
            val alreadyLoading = resolveJob?.isActive == true
            if (current != null && !alreadyLoading && (current.mediaType == CastMediaType.PHOTO && currentPhotoBitmap == null || current.mediaType != CastMediaType.PHOTO && exoPlayer == null)) {
                loadCurrentItem(resumeMs = lastSavedPosMs)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        TvBridgeBus.setForegroundActivity(this)
        hideSystemBars()
        val current = queue.getOrNull(currentIndex)
        val alreadyLoading = resolveJob?.isActive == true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            val needsPhoto = current?.mediaType == CastMediaType.PHOTO && currentPhotoBitmap == null
            val needsPlayer = current != null && current.mediaType != CastMediaType.PHOTO && exoPlayer == null && !alreadyLoading
            if (needsPhoto || needsPlayer) {
                loadCurrentItem(resumeMs = lastSavedPosMs)
            }
        } else if (current != null && current.mediaType != CastMediaType.PHOTO && exoPlayer == null && !alreadyLoading) {
            loadCurrentItem(resumeMs = lastSavedPosMs)
        }
        revealOsd()
    }

    override fun onPause() {
        TvBridgeBus.clearForegroundActivity(this)
        super.onPause()
        lastSavedPosMs = exoPlayer?.currentPosition ?: lastSavedPosMs
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            releasePlayer()
        }
    }

    override fun onStop() {
        super.onStop()
        lastSavedPosMs = exoPlayer?.currentPosition ?: lastSavedPosMs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            releasePlayer()
        }
    }

    override fun onDestroy() {
        resolveJob?.cancel()
        slideshowJob?.cancel()
        osdHideJob?.cancel()
        releasePlayer()
        TvBridgeBus.latestCastQueue = emptyList()
        TvBridgeBus.updateState { it.copy(castState = CastPlaybackState(active = false)) }
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // When Error or Quality Picker overlay is showing, let Compose D-pad focus navigate buttons!
        if (errorMessage != null) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                finishPlayback()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }
        if (showQualityPicker) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                showQualityPicker = false
                revealOsd()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }

        val current = queue.getOrNull(currentIndex)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                togglePlayPause()
                revealOsd()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (current?.mediaType == CastMediaType.PHOTO) {
                    prevItem()
                } else {
                    seekRelative(-10_000L)
                    revealOsd()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (current?.mediaType == CastMediaType.PHOTO) {
                    nextItem()
                } else {
                    seekRelative(10_000L)
                    revealOsd()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (current?.mediaType == CastMediaType.VIDEO) {
                    cycleAspectRatio()
                }
                revealOsd()
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (current?.mediaType == CastMediaType.VIDEO) {
                    showQualityPicker = true
                    osdHideJob?.cancel()
                } else {
                    revealOsd()
                }
                return true
            }
            KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_MENU -> {
                showTechInfo = !showTechInfo
                revealOsd()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (showOsd) {
                    showOsd = false
                } else {
                    finishPlayback()
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun cycleAspectRatio() {
        resizeModeIndex = (resizeModeIndex + 1) % 3
    }

    private fun handleCommand(cmd: CastPlayerCommand) {
        when (cmd) {
            is CastPlayerCommand.PlayQueue -> {
                queue = cmd.entries.toList()
                currentIndex = cmd.startIndex.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
                lastSavedPosMs = 0L
                loadCurrentItem(0L)
                revealOsd()
            }
            is CastPlayerCommand.Enqueue -> {
                if (queue.none { it.url == cmd.entry.url }) {
                    queue = queue + cmd.entry
                }
                publishCastState()
            }
            is CastPlayerCommand.Control -> {
                when (cmd.action) {
                    "PLAY" -> { exoPlayer?.play(); revealOsd() }
                    "PAUSE" -> { exoPlayer?.pause(); revealOsd() }
                    "TOGGLE_PLAY" -> { togglePlayPause(); revealOsd() }
                    "SEEK" -> {
                        lastUserSeekMs = System.currentTimeMillis()
                        exoPlayer?.seekTo(cmd.positionMs.coerceAtLeast(0L))
                        revealOsd()
                    }
                    "SEEK_REL" -> { seekRelative(cmd.positionMs); revealOsd() }
                    "NEXT" -> nextItem()
                    "PREV" -> prevItem()
                    "ASPECT_CYCLE" -> { cycleAspectRatio(); revealOsd() }
                    "SET_QUALITY" -> {
                        val target = cmd.stringValue.ifBlank { "Auto" }
                        applyQualitySelection(target)
                        revealOsd()
                    }
                    "SET_BUFFER_MODE" -> {
                        applyBufferMode(cmd.stringValue)
                        revealOsd()
                    }
                    "SUBTITLE_CYCLE" -> { toggleSubtitles(); revealOsd() }
                    "INFO_TOGGLE" -> { showTechInfo = !showTechInfo; revealOsd() }
                    "SLIDESHOW_TOGGLE" -> { toggleSlideshow(); revealOsd() }
                    "SLIDESHOW_ON" -> { if (!slideshowActive) toggleSlideshow(); revealOsd() }
                    "STOP" -> finishPlayback()
                }
            }
        }
    }

    private fun isLowRamTv(): Boolean {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        val lowTotalMem = runCatching {
            am?.getMemoryInfo(memInfo)
            memInfo.totalMem in 1L..1_600_000_000L
        }.getOrDefault(false)
        return am?.isLowRamDevice == true || lowTotalMem || (am?.memoryClass ?: 128) < 192
    }

    private fun isLocalLanUrl(url: String): Boolean {
        // Phone-proxied private Google Drive streams (/drive/) travel over the internet and need deep buffering!
        if (url.contains("/drive/")) return false
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return host.startsWith("192.168.") ||
            host.startsWith("10.") ||
            host == "localhost" ||
            host.startsWith("127.") ||
            Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(host)
    }

    @OptIn(UnstableApi::class)
    private fun loadCurrentItem(resumeMs: Long) {
        resolveJob?.cancel()
        if (TvBridgeBus.latestCastQueue.size > queue.size) {
            queue = TvBridgeBus.latestCastQueue.toList()
        }
        val entry = queue.getOrNull(currentIndex) ?: return
        errorMessage = null
        loadingStatusText = null
        resolvedTitleOverride = null
        showQualityPicker = false
        isGoogleDriveSource = GoogleDriveResolver.isGoogleDriveUrl(entry.url)
        isNetworkStream = isGoogleDriveSource || !isLocalLanUrl(entry.url)
        selectedQuality = if (isNetworkStream) "Auto" else "Original"
        availableQualities = if (isNetworkStream) listOf("Auto") else listOf("Original")
        activeDriveVariants = emptyList()
        activeDriveHeaders = emptyMap()
        activeDriveVariantId = null
        failedDriveVariantIds.clear()
        rebufferTimestamps.clear()
        lastUserSeekMs = 0L
        cachedContiguousEndMs = 0L
        videoWidth = 0
        videoHeight = 0
        videoCodec = ""
        bitrateKbps = 0
        bufferedPositionMs = 0L

        if (entry.mediaType == CastMediaType.PHOTO) {
            releasePlayer()
            isBuffering = true
            isPlaying = slideshowActive
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) { fetchPhotoBitmap(entry.url) }
                isBuffering = false
                if (bmp != null) {
                    currentPhotoBitmap = bmp
                } else {
                    errorMessage = "Could not load photo from your phone. Make sure both devices are on the same Wi-Fi."
                }
                publishCastState()
            }
            return
        }

        currentPhotoBitmap = null
        releasePlayer()
        isBuffering = true

        if (isGoogleDriveSource) {
            loadingStatusText = "Preparing Google Drive video & quality options…"
            resolveJob = lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    VideoCacheStore.getOrCreate(applicationContext)
                    GoogleDriveResolver.resolve(entry.url)
                }
                when (res) {
                    is GoogleDriveResolveResult.Success -> {
                        loadingStatusText = null
                        if (!res.media.title.isNullOrBlank()) {
                            resolvedTitleOverride = res.media.title
                        }
                        activeDriveVariants = res.media.variants
                        activeDriveHeaders = res.media.headers
                        availableQualities = if (res.media.variants.size > 1) {
                            buildList {
                                add("Auto")
                                res.media.variants.forEach { v -> add(v.label) }
                            }.distinct()
                        } else {
                            res.media.variants.map { it.label }.ifEmpty { listOf("Original") }
                        }
                        selectedQuality = if (res.media.variants.size > 1) "Auto" else availableQualities.first()
                        val initialVariant = pickAutoDriveVariant(res.media.variants)
                        activeDriveVariantId = initialVariant?.id
                        startExoPlayer(
                            streamUrl = initialVariant?.url ?: res.media.streamUrl,
                            mediaType = entry.mediaType,
                            requestHeaders = res.media.headers,
                            resumeMs = resumeMs,
                            internetMode = true,
                            cacheKey = computeCacheKey(entry.url, initialVariant?.url ?: res.media.streamUrl, initialVariant?.id, true)
                        )
                    }
                    is GoogleDriveResolveResult.Failure -> {
                        loadingStatusText = null
                        isBuffering = false
                        errorMessage = res.userMessage
                        publishCastState()
                    }
                }
            }
            return
        }

        if (isNetworkStream && !VideoCacheStore.isReady()) {
            resolveJob = lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    VideoCacheStore.getOrCreate(applicationContext)
                }
                startExoPlayer(
                    streamUrl = entry.url,
                    mediaType = entry.mediaType,
                    requestHeaders = emptyMap(),
                    resumeMs = resumeMs,
                    internetMode = true,
                    cacheKey = computeCacheKey(entry.url, entry.url, null, true)
                )
            }
            return
        }

        startExoPlayer(
            streamUrl = entry.url,
            mediaType = entry.mediaType,
            requestHeaders = emptyMap(),
            resumeMs = resumeMs,
            internetMode = isNetworkStream,
            cacheKey = computeCacheKey(entry.url, entry.url, null, isNetworkStream)
        )
    }

    private fun computeCacheKey(sourceUrl: String, resolvedStreamUrl: String, variantId: String?, internetMode: Boolean): String? {
        if (!internetMode) return null
        val lower = resolvedStreamUrl.lowercase()
        // Let Media3 cache individual HLS/DASH segments by segment URI instead of pinning a single manifest key
        if (lower.contains(".m3u8") || lower.contains(".mpd")) return null
        val driveId = GoogleDriveResolver.extractFileId(sourceUrl)
        if (!driveId.isNullOrBlank()) {
            return "gdrive_${driveId}_${variantId ?: "orig"}"
        }
        val proxyMatch = Regex("""/drive/[^/]+/([A-Za-z0-9_-]{10,})""").find(sourceUrl)
        if (proxyMatch != null) {
            return "gdrive_proxy_${proxyMatch.groupValues[1]}"
        }
        return "stream_${resolvedStreamUrl.hashCode()}"
    }

    private fun normalizeBufferMode(mode: String): String = when (mode.trim().uppercase()) {
        "ANTI_BUFFER" -> "ANTI_BUFFER"
        "FAST_START" -> "FAST_START"
        else -> "STANDARD"
    }

    @OptIn(UnstableApi::class)
    private fun applyBufferMode(rawMode: String) {
        val target = normalizeBufferMode(rawMode)
        com.beamdeck.app.BeamDeckApp.instance.prefs.streamBufferMode = target
        val changed = bufferMode != target
        bufferMode = target
        if (!changed) {
            publishCastState()
            return
        }
        val url = activeStreamUrl
        if (url != null && exoPlayer != null) {
            val resumePos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: lastSavedPosMs
            val headers = activeRequestHeaders
            val type = activeMediaType
            val net = activeInternetMode
            val key = activeCacheKey
            lifecycleScope.launch {
                releasePlayer()
                isBuffering = true
                startExoPlayer(
                    streamUrl = url,
                    mediaType = type,
                    requestHeaders = headers,
                    resumeMs = resumePos,
                    internetMode = net,
                    cacheKey = key
                )
            }
        } else {
            publishCastState()
        }
    }

    private fun pickAutoDriveVariant(variants: List<DriveStreamVariant>): DriveStreamVariant? {
        val eligible = variants.filterNot { it.id in failedDriveVariantIds }.ifEmpty { variants }
        if (eligible.isEmpty()) return null
        val lowRam = isLowRamTv()
        return if (lowRam) {
            eligible.firstOrNull { it.id == "720p" }
                ?: eligible.firstOrNull { it.id == "480p" }
                ?: eligible.firstOrNull { it.id == "1080p" }
                ?: eligible.first()
        } else {
            eligible.firstOrNull { it.id == "1080p" }
                ?: eligible.firstOrNull { it.id == "720p" }
                ?: eligible.first()
        }
    }

    @OptIn(UnstableApi::class)
    private fun applyQualitySelection(qualityLabel: String) {
        val current = queue.getOrNull(currentIndex) ?: return
        selectedQuality = qualityLabel

        // Case 1: Google Drive multi-variant switch (seamlessly preserves exact playback position!)
        if (activeDriveVariants.isNotEmpty()) {
            val targetVariant = if (qualityLabel.equals("Auto", ignoreCase = true)) {
                pickAutoDriveVariant(activeDriveVariants)
            } else {
                activeDriveVariants.firstOrNull { it.label.equals(qualityLabel, ignoreCase = true) }
            } ?: activeDriveVariants.first()

            if (targetVariant.id != activeDriveVariantId || exoPlayer == null) {
                val resumePos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: lastSavedPosMs
                activeDriveVariantId = targetVariant.id
                rebufferTimestamps.clear()
                cachedContiguousEndMs = 0L
                releasePlayer()
                isBuffering = true
                startExoPlayer(
                    streamUrl = targetVariant.url,
                    mediaType = current.mediaType,
                    requestHeaders = activeDriveHeaders,
                    resumeMs = resumePos,
                    internetMode = true,
                    cacheKey = computeCacheKey(current.url, targetVariant.url, targetVariant.id, true)
                )
            }
            publishCastState()
            return
        }

        // Case 2: HLS / DASH adaptive track constraint (zero restart!)
        val player = exoPlayer ?: return
        val builder = player.trackSelectionParameters.buildUpon()
        if (qualityLabel.equals("Auto", ignoreCase = true) || qualityLabel.equals("Original", ignoreCase = true)) {
            builder.clearVideoSizeConstraints()
        } else {
            val targetHeight = qualityLabel.filter { it.isDigit() }.toIntOrNull()
            if (targetHeight != null && targetHeight > 0) {
                builder.setMaxVideoSize(Int.MAX_VALUE, targetHeight)
                builder.setMinVideoSize(0, 0)
            } else {
                builder.clearVideoSizeConstraints()
            }
        }
        player.trackSelectionParameters = builder.build()
        publishCastState()
    }

    private fun maybeAutoStepDownDriveQuality() {
        if (!selectedQuality.equals("Auto", ignoreCase = true)) return
        if (activeDriveVariants.size <= 1) return
        val now = System.currentTimeMillis()
        // Never misinterpret user-initiated scrubbing/skipping as network stall!
        if (now - lastUserSeekMs < 4_000L) return

        rebufferTimestamps.add(now)
        rebufferTimestamps.removeAll { now - it > 25_000L }
        if (rebufferTimestamps.size < 3) return

        val curIdx = activeDriveVariants.indexOfFirst { it.id == activeDriveVariantId }
        val lower = if (curIdx >= 0) {
            activeDriveVariants.drop(curIdx + 1).firstOrNull { it.id !in failedDriveVariantIds }
        } else null
        if (lower != null) {
            rebufferTimestamps.clear()
            cachedContiguousEndMs = 0L
            val resumePos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: lastSavedPosMs
            val current = queue.getOrNull(currentIndex) ?: return
            activeDriveVariantId = lower.id
            // Defer player swap outside ExoPlayer listener dispatch!
            lifecycleScope.launch {
                releasePlayer()
                isBuffering = true
                startExoPlayer(
                    streamUrl = lower.url,
                    mediaType = current.mediaType,
                    requestHeaders = activeDriveHeaders,
                    resumeMs = resumePos,
                    internetMode = true,
                    cacheKey = computeCacheKey(current.url, lower.url, lower.id, true)
                )
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun startExoPlayer(
        streamUrl: String,
        mediaType: CastMediaType,
        requestHeaders: Map<String, String>,
        resumeMs: Long,
        internetMode: Boolean,
        cacheKey: String? = null
    ) {
        activeStreamUrl = streamUrl
        activeCacheKey = cacheKey
        activeRequestHeaders = requestHeaders
        activeMediaType = mediaType
        activeInternetMode = internetMode

        val lowRam = isLowRamTv()
        val targetBufferBytes = when {
            lowRam -> 24 * 1024 * 1024
            internetMode -> 80 * 1024 * 1024
            else -> 64 * 1024 * 1024
        }
        // Keep RAM back-buffer modest so forward buffer never starves on 1 GB TVs;
        // 180-360 MB persistent on-disk SimpleCache handles instant multi-minute rewind!
        val backBufferMs = if (lowRam) 8_000 else 15_000

        // Anti-stutter YouTube-style buffering + modest RAM back-buffer + disk cache
        val loadControl = if (internetMode) {
            val (minMs, maxMs, startMs, rebufMs) = when (bufferMode) {
                "ANTI_BUFFER" -> intArrayOf(45_000, 120_000, 6_000, 15_000)
                "FAST_START" -> intArrayOf(12_000, 50_000, 2_000, 5_000)
                else -> intArrayOf(25_000, 90_000, 4_000, 10_000)
            }
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(minMs, maxMs, startMs, rebufMs)
                .setBackBuffer(backBufferMs, false)
                .setTargetBufferBytes(targetBufferBytes)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(6_000, 30_000, 1_000, 2_000)
                .setBackBuffer(backBufferMs, false)
                .setTargetBufferBytes(targetBufferBytes)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
        }

        val renderersFactory = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableDecoderFallback(true)

        val trackSelector = DefaultTrackSelector(this).apply {
            parameters = buildUponParameters()
                .setAllowAudioMixedMimeTypeAdaptiveness(true)
                .setAllowAudioMixedDecoderSupportAdaptiveness(true)
                .setTunnelingEnabled(false)
                .build()
        }

        val httpFactory = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
            .setAllowCrossProtocolRedirects(true)
            .apply {
                if (requestHeaders.isNotEmpty()) {
                    setDefaultRequestProperties(requestHeaders)
                }
            }

        // Persistent on-disk SimpleCache (already pre-warmed on Dispatchers.IO; zero main-thread I/O)
        val dataSourceFactory = if (internetMode) {
            VideoCacheStore.wrapDataSourceFactoryIfReady(httpFactory)
        } else {
            httpFactory
        }

        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(if (internetMode) 6 else 3))

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(
                if (mediaType == CastMediaType.AUDIO) C.AUDIO_CONTENT_TYPE_MUSIC
                else C.AUDIO_CONTENT_TYPE_MOVIE
            )
            .build()

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttrs, true)
            .build()
        player.volume = 1.0f

        var hadReadyOnce = false
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                isBuffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_BUFFERING && hadReadyOnce) {
                    maybeAutoStepDownDriveQuality()
                }
                if (state == Player.STATE_READY) {
                    hadReadyOnce = true
                    val vf = player.videoFormat
                    if (vf != null) {
                        videoWidth = vf.width.coerceAtLeast(0)
                        videoHeight = vf.height.coerceAtLeast(0)
                        videoCodec = vf.sampleMimeType?.substringAfter('/')?.uppercase().orEmpty()
                        bitrateKbps = if (vf.bitrate > 0) vf.bitrate / 1000 else 0
                    }
                    durationMs = player.duration.coerceAtLeast(0L)
                    bufferedPositionMs = player.bufferedPosition.coerceAtLeast(player.currentPosition)
                    hideSystemBars()
                } else if (state == Player.STATE_ENDED) {
                    if (currentIndex + 1 < queue.size) {
                        nextItem()
                    }
                }
                publishCastState()
            }

            override fun onTracksChanged(tracks: Tracks) {
                // Populate real adaptive qualities for HLS / DASH streams!
                if (activeDriveVariants.isEmpty()) {
                    val heights = LinkedHashSet<Int>()
                    for (group in tracks.groups) {
                        if (group.type == C.TRACK_TYPE_VIDEO) {
                            for (i in 0 until group.length) {
                                val fmt = group.getTrackFormat(i)
                                if (fmt.height >= 240) {
                                    heights.add(normalizeQualityBucket(fmt.height))
                                }
                            }
                        }
                    }
                    if (heights.size > 1) {
                        availableQualities = listOf("Auto") + heights.sortedDescending().map { "${it}p" }
                        publishCastState()
                    }
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (playing) hideSystemBars()
                publishCastState()
            }

            override fun onPlayerError(error: PlaybackException) {
                // If a transcoded Drive variant expired/failed, mark it failed & fall back to Original asynchronously!
                val failedId = activeDriveVariantId
                if (isGoogleDriveSource && failedId != null && failedId != "Original") {
                    failedDriveVariantIds.add(failedId)
                    val orig = activeDriveVariants.firstOrNull { it.id == "Original" }
                    if (orig != null) {
                        activeDriveVariantId = orig.id
                        cachedContiguousEndMs = 0L
                        if (!selectedQuality.equals("Auto", ignoreCase = true)) {
                            selectedQuality = orig.label
                        }
                        val pos = player.currentPosition.coerceAtLeast(0L)
                        val curUrl = queue.getOrNull(currentIndex)?.url.orEmpty()
                        lifecycleScope.launch {
                            releasePlayer()
                            isBuffering = true
                            startExoPlayer(
                                streamUrl = orig.url,
                                mediaType = mediaType,
                                requestHeaders = activeDriveHeaders,
                                resumeMs = pos,
                                internetMode = true,
                                cacheKey = computeCacheKey(curUrl, orig.url, orig.id, true)
                            )
                        }
                        return
                    }
                }
                isBuffering = false
                errorMessage = if (isGoogleDriveSource) {
                    "Couldn't stream this Google Drive video. Connect your Google Account in BeamDeck Cast (or share the file), and check TV Wi-Fi."
                } else {
                    "Couldn't play this video. Make sure your phone is awake and connected to the same Wi-Fi."
                }
                publishCastState()
            }
        })

        exoPlayer = player
        val mediaItem = MediaItem.Builder()
            .setUri(streamUrl)
            .apply {
                if (!cacheKey.isNullOrBlank()) {
                    setCustomCacheKey(cacheKey)
                }
            }
            .build()
        player.setMediaItem(mediaItem)
        if (resumeMs > 0L) player.seekTo(resumeMs)
        player.prepare()
        player.playWhenReady = true
        publishCastState()
    }

    private fun normalizeQualityBucket(height: Int): Int = when {
        height >= 2000 -> 2160
        height >= 1350 -> 1440
        height >= 1000 -> 1080
        height >= 680 -> 720
        height >= 450 -> 480
        height >= 330 -> 360
        else -> 240
    }

    private fun releasePlayer() {
        runCatching {
            exoPlayer?.stop()
            exoPlayer?.release()
        }
        exoPlayer = null
    }

    private fun togglePlayPause() {
        val current = queue.getOrNull(currentIndex)
        if (current?.mediaType == CastMediaType.PHOTO) {
            toggleSlideshow()
            return
        }
        val p = exoPlayer ?: return
        if (p.isPlaying) p.pause() else p.play()
    }

    private fun seekRelative(deltaMs: Long) {
        val p = exoPlayer ?: return
        lastUserSeekMs = System.currentTimeMillis()
        val target = (p.currentPosition + deltaMs).coerceIn(0L, p.duration.coerceAtLeast(0L))
        p.seekTo(target)
        positionMs = target
    }

    private fun nextItem() {
        if (queue.isEmpty()) return
        currentIndex = (currentIndex + 1) % queue.size
        lastSavedPosMs = 0L
        loadCurrentItem(0L)
        revealOsd()
    }

    private fun prevItem() {
        if (queue.isEmpty()) return
        currentIndex = if (currentIndex > 0) currentIndex - 1 else queue.size - 1
        lastSavedPosMs = 0L
        loadCurrentItem(0L)
        revealOsd()
    }

    private fun toggleSubtitles() {
        val p = exoPlayer ?: return
        val params = p.trackSelectionParameters
        val currentlyDisabled = params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        p.trackSelectionParameters = params.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !currentlyDisabled)
            .build()
    }

    private fun toggleSlideshow() {
        slideshowActive = !slideshowActive
        slideshowJob?.cancel()
        if (slideshowActive && queue.size > 1) {
            slideshowJob = lifecycleScope.launch {
                while (isActive && slideshowActive) {
                    delay(6_000L)
                    if (queue.getOrNull(currentIndex)?.mediaType == CastMediaType.PHOTO) {
                        nextItem()
                    }
                }
            }
        }
        publishCastState()
    }

    private fun revealOsd() {
        showOsd = true
        osdHideJob?.cancel()
        osdHideJob = lifecycleScope.launch {
            delay(3_800L)
            if (isPlaying && errorMessage == null && !showQualityPicker) {
                showOsd = false
                hideSystemBars()
            }
        }
    }

    private fun finishPlayback() {
        resolveJob?.cancel()
        releasePlayer()
        TvBridgeBus.latestCastQueue = emptyList()
        TvBridgeBus.updateState { it.copy(castState = CastPlaybackState(active = false)) }
        finish()
    }

    private fun publishCastState() {
        val current = queue.getOrNull(currentIndex)
        TvBridgeBus.updateState {
            it.copy(
                castState = CastPlaybackState(
                    active = current != null,
                    playing = isPlaying,
                    title = resolvedTitleOverride ?: current?.title.orEmpty(),
                    mediaType = current?.mediaType ?: CastMediaType.VIDEO,
                    positionMs = positionMs,
                    bufferedPositionMs = bufferedPositionMs,
                    durationMs = durationMs,
                    width = videoWidth,
                    height = videoHeight,
                    videoCodec = videoCodec,
                    bitrateKbps = bitrateKbps,
                    queueSize = queue.size,
                    queueIndex = currentIndex,
                    slideshowActive = slideshowActive,
                    selectedQuality = selectedQuality,
                    availableQualities = availableQualities,
                    bufferMode = bufferMode,
                    isNetworkStream = isNetworkStream,
                    errorMessage = errorMessage
                )
            )
        }
    }

    private fun fetchPhotoBitmap(url: String): Bitmap? = runCatching {
        val lowRam = isLowRamTv()
        val maxW = if (lowRam) 1920 else 3840
        val maxH = if (lowRam) 1080 else 2160
        var conn: HttpURLConnection? = null
        val bytes = try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 15_000
            }
            conn.inputStream.use { it.readBytes() }
        } finally {
            runCatching { conn?.disconnect() }
        }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        while (opts.outWidth / sample > maxW || opts.outHeight / sample > maxH) {
            sample *= 2
        }
        BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                if (lowRam) inPreferredConfig = Bitmap.Config.RGB_565
            }
        )
    }.getOrNull()
}

@OptIn(UnstableApi::class)
@Composable
private fun CastPlayerScreen(
    entry: CastQueueEntry?,
    displayTitle: String,
    isGoogleDrive: Boolean,
    isNetworkStream: Boolean,
    resizeModeIndex: Int,
    selectedQuality: String,
    availableQualities: List<String>,
    bufferMode: String,
    cacheSizeMb: Long,
    showQualityPicker: Boolean,
    loadingStatusText: String?,
    exoPlayer: ExoPlayer?,
    photoBitmap: Bitmap?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    positionMs: Long,
    bufferedPositionMs: Long,
    durationMs: Long,
    width: Int,
    height: Int,
    codec: String,
    bitrateKbps: Int,
    queueSize: Int,
    queueIndex: Int,
    showOsd: Boolean,
    showTechInfo: Boolean,
    slideshowActive: Boolean,
    errorMessage: String?,
    onSelectQuality: (String) -> Unit,
    onSelectBufferMode: (String) -> Unit,
    onDismissQualityPicker: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit
) {
    val playerResizeMode = when (resizeModeIndex) {
        1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    }
    val aspectLabel = when (resizeModeIndex) {
        1 -> "Fill"
        2 -> "Stretch"
        else -> "Fit"
    }
    val bufferShortLabel = when (bufferMode) {
        "ANTI_BUFFER" -> "Max Buffer"
        "FAST_START" -> "Fast Start"
        else -> "Smooth"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        when {
            entry?.mediaType == CastMediaType.PHOTO && photoBitmap != null -> {
                Image(
                    bitmap = photoBitmap.asImageBitmap(),
                    contentDescription = displayTitle,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
            }
            entry?.mediaType == CastMediaType.AUDIO -> {
                Column(
                    modifier = Modifier.fillMaxSize().background(BeamColors.Canvas),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(120.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(BeamColors.Surface2)
                            .border(1.dp, BeamColors.Surface3, RoundedCornerShape(24.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Audiotrack,
                            contentDescription = null,
                            tint = BeamColors.Accent,
                            modifier = Modifier.size(56.dp)
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                    Text(
                        text = displayTitle,
                        color = BeamColors.InkPrimary,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Playing directly from your phone",
                        color = BeamColors.InkSecondary,
                        fontSize = 18.sp
                    )
                }
            }
            exoPlayer != null -> {
                AndroidView(
                    factory = { ctx ->
                        (LayoutInflater.from(ctx)
                            .inflate(R.layout.player_surface_view, null) as PlayerView)
                            .apply {
                                player = exoPlayer
                                resizeMode = playerResizeMode
                            }
                    },
                    update = { view ->
                        if (view.player !== exoPlayer) view.player = exoPlayer
                        if (view.resizeMode != playerResizeMode) view.resizeMode = playerResizeMode
                    },
                    onRelease = { view ->
                        view.player = null
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        if (isBuffering && errorMessage == null) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                CircularProgressIndicator(
                    color = BeamColors.Accent,
                    strokeWidth = 4.dp,
                    modifier = Modifier.size(52.dp)
                )
                val statusMsg = loadingStatusText ?: if (isNetworkStream) "Buffering stream…" else null
                if (!statusMsg.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(BeamColors.Surface1.copy(alpha = 0.92f))
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = statusMsg,
                            color = BeamColors.InkPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // 10-Foot D-Pad Focusable Quality & Buffering Picker Overlay (always accessible via Down key!)
        if (showQualityPicker && errorMessage == null) {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                runCatching { firstFocus.requestFocus() }
            }
            val displayQualities = remember(availableQualities) {
                if (availableQualities.isEmpty()) listOf("Original") else availableQualities
            }
            val bufferOptions = remember {
                listOf(
                    Triple("STANDARD", "Standard (Smooth)", "25–90s lookahead + disk cache"),
                    Triple("ANTI_BUFFER", "Max Anti-Buffer", "45–120s cushion for slower Wi-Fi"),
                    Triple("FAST_START", "Fast Start", "Starts quickest on fast Wi-Fi")
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(BeamColors.Canvas.copy(alpha = 0.86f))
                    .padding(horizontal = 48.dp, vertical = 28.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .width(460.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(BeamColors.Surface1)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(16.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Quality & Buffering",
                        color = BeamColors.InkPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        contentPadding = PaddingValues(6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item {
                            Text(
                                text = "Video Quality",
                                color = BeamColors.InkSecondary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        items(displayQualities.size) { idx ->
                            val q = displayQualities[idx]
                            val isSel = q.equals(selectedQuality, ignoreCase = true) ||
                                (displayQualities.size == 1 && idx == 0)
                            TvFocusableSurface(
                                onClick = { onSelectQuality(q) },
                                selected = isSel,
                                defaultFill = BeamColors.Surface2,
                                contentPadding = 11.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier)
                            ) { isFocused ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val label = when {
                                        q.equals("Auto", ignoreCase = true) && height > 0 -> "Auto (${height}p)"
                                        q.equals("Original", ignoreCase = true) && height > 0 -> "Original (${height}p)"
                                        else -> q
                                    }
                                    Text(
                                        text = label,
                                        color = if (isSel && !isFocused) BeamColors.Accent else BeamColors.InkPrimary,
                                        fontSize = 18.sp,
                                        fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium
                                    )
                                    if (isSel) {
                                        Text(
                                            text = "Active",
                                            color = if (isFocused) BeamColors.InkPrimary else BeamColors.Accent,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                        if (displayQualities.size <= 1) {
                            item {
                                Text(
                                    text = "This file only provides one resolution. Use Max Anti-Buffer below if playback pauses.",
                                    color = BeamColors.InkSecondary,
                                    fontSize = 16.sp
                                )
                            }
                        }
                        item {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Buffering Mode (Disk Cache On)",
                                color = BeamColors.InkSecondary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        items(bufferOptions.size) { idx ->
                            val (modeKey, modeTitle, modeSub) = bufferOptions[idx]
                            val isSel = bufferMode.equals(modeKey, ignoreCase = true)
                            TvFocusableSurface(
                                onClick = { onSelectBufferMode(modeKey) },
                                selected = isSel,
                                defaultFill = BeamColors.Surface2,
                                contentPadding = 11.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) { isFocused ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = modeTitle,
                                            color = if (isSel && !isFocused) BeamColors.Accent else BeamColors.InkPrimary,
                                            fontSize = 18.sp,
                                            fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium
                                        )
                                        Text(
                                            text = modeSub,
                                            color = if (isFocused) BeamColors.InkPrimary.copy(alpha = 0.88f) else BeamColors.InkSecondary,
                                            fontSize = 16.sp
                                        )
                                    }
                                    if (isSel) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "Active",
                                            color = if (isFocused) BeamColors.InkPrimary else BeamColors.Accent,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                    }
                    TvFocusableSurface(
                        onClick = onDismissQualityPicker,
                        defaultFill = BeamColors.Surface2,
                        contentPadding = 11.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Close",
                            color = BeamColors.InkPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // TV-remote focusable Error Recovery Overlay with auto-focus on Try Again (5% overscan safe)
        if (errorMessage != null) {
            val retryFocus = remember { FocusRequester() }
            LaunchedEffect(errorMessage) {
                runCatching { retryFocus.requestFocus() }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(BeamColors.Canvas.copy(alpha = 0.92f))
                    .padding(horizontal = 48.dp, vertical = 28.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(BeamColors.Surface1)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(16.dp))
                        .padding(28.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    Text("Unable to Play", color = BeamColors.InkPrimary, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                    Text(errorMessage, color = BeamColors.InkSecondary, fontSize = 18.sp, lineHeight = 26.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        TvFocusableSurface(
                            onClick = onRetry,
                            defaultFill = BeamColors.Accent,
                            contentPadding = 16.dp,
                            modifier = Modifier.focusRequester(retryFocus)
                        ) { isFocused ->
                            Text(
                                text = "Try Again",
                                color = if (isFocused) BeamColors.InkPrimary else BeamColors.OnAccent,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        TvFocusableSurface(
                            onClick = onClose,
                            defaultFill = BeamColors.Surface2,
                            contentPadding = 16.dp
                        ) {
                            Text(
                                text = "Close",
                                color = BeamColors.InkPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        // YouTube-style Cinema OSD (5% overscan safe padding: 48dp H / 28dp V)
        if (showOsd && !showQualityPicker && errorMessage == null && entry != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 48.dp, vertical = 28.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(BeamColors.Surface1.copy(alpha = 0.94f))
                    .border(1.dp, BeamColors.Surface3, RoundedCornerShape(16.dp))
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = displayTitle.ifBlank { entry.title },
                            color = BeamColors.InkPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (queueSize > 1) {
                            Text(
                                text = "Item ${queueIndex + 1} of $queueSize" +
                                    if (slideshowActive) " · Slideshow On" else "",
                                color = BeamColors.InkSecondary,
                                fontSize = 16.sp
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isNetworkStream && bufferMode != "STANDARD") {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(BeamColors.Surface2)
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = bufferShortLabel,
                                    color = BeamColors.InkPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        val sourceSuffix = when {
                            isGoogleDrive -> if (selectedQuality == "Auto") "Drive Auto" else "Drive $selectedQuality"
                            isNetworkStream -> if (selectedQuality == "Auto") "Stream Auto" else selectedQuality
                            else -> "Direct Wi-Fi"
                        }
                        val resTag = when {
                            height >= 2000 || width >= 3800 -> "4K"
                            height >= 1000 -> "1080p"
                            height >= 700 -> "720p"
                            height >= 450 -> "480p"
                            height >= 300 -> "360p"
                            else -> ""
                        }
                        val qualityLabel = when {
                            entry.mediaType == CastMediaType.PHOTO -> "Original Photo"
                            entry.mediaType == CastMediaType.AUDIO -> "Original Audio"
                            resTag.isNotEmpty() -> "$resTag · $sourceSuffix"
                            else -> sourceSuffix
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(BeamColors.StatusOkSoft)
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = qualityLabel,
                                color = BeamColors.StatusOk,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    }
                }

                if (showTechInfo && width > 0) {
                    val aheadSec = ((bufferedPositionMs - positionMs).coerceAtLeast(0L) / 1000L)
                    Text(
                        text = "Stats: ${width}×${height} · ${codec.ifBlank { "Hardware" }}" +
                            (if (bitrateKbps > 0) " · ${"%.1f".format(bitrateKbps / 1000.0)} Mbps" else "") +
                            " · +${aheadSec}s · ${cacheSizeMb}MB cache",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // YouTube-style Progress Bar: dark translucent rail + FAINT WHITE LOADED LINE + vermilion played bar
                if (durationMs > 0L) {
                    val playedFraction = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    val bufferedFraction = (bufferedPositionMs.toFloat() / durationMs.toFloat()).coerceIn(playedFraction, 1f)
                    val aheadSec = ((bufferedPositionMs - positionMs).coerceAtLeast(0L) / 1000L)
                    val trackBaseColor = Color.White.copy(alpha = 0.20f)
                    val trackLoadedColor = Color.White.copy(alpha = 0.58f)
                    val trackPlayedColor = BeamColors.Accent

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(22.dp)
                    ) {
                        val barH = 8.dp.toPx()
                        val barTop = (size.height - barH) / 2f
                        val radius = CornerRadius(barH / 2f, barH / 2f)

                        // 1. Base Track (subtle translucent rail)
                        drawRoundRect(
                            color = trackBaseColor,
                            topLeft = Offset(0f, barTop),
                            size = Size(size.width, barH),
                            cornerRadius = radius
                        )
                        // 2. Loaded / Buffered Segment (YouTube faint white line)
                        if (bufferedFraction > 0f) {
                            drawRoundRect(
                                color = trackLoadedColor,
                                topLeft = Offset(0f, barTop),
                                size = Size(size.width * bufferedFraction, barH),
                                cornerRadius = radius
                            )
                        }
                        // 3. Played Segment (Vermilion)
                        if (playedFraction > 0f) {
                            drawRoundRect(
                                color = trackPlayedColor,
                                topLeft = Offset(0f, barTop),
                                size = Size(size.width * playedFraction, barH),
                                cornerRadius = radius
                            )
                        }
                        // 4. Playhead Dot with crisp white ring
                        val knobRadius = 8.dp.toPx()
                        val knobX = (size.width * playedFraction).coerceIn(knobRadius, size.width - knobRadius)
                        val knobCenter = Offset(knobX, size.height / 2f)
                        drawCircle(
                            color = trackPlayedColor,
                            radius = knobRadius,
                            center = knobCenter
                        )
                        drawCircle(
                            color = Color.White,
                            radius = knobRadius,
                            center = knobCenter,
                            style = Stroke(width = 1.5.dp.toPx())
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${formatTime(positionMs)} / ${formatTime(durationMs)}",
                            color = BeamColors.InkPrimary,
                            fontSize = 16.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium
                        )
                        if (isNetworkStream) {
                            val loadedLabel = when {
                                aheadSec > 0L && VideoCacheStore.isReady() -> "Loaded +${aheadSec}s · Cached"
                                aheadSec > 0L -> "Loaded +${aheadSec}s"
                                VideoCacheStore.isReady() -> "Disk Cache On"
                                else -> ""
                            }
                            if (loadedLabel.isNotEmpty()) {
                                Text(
                                    text = loadedLabel,
                                    color = BeamColors.InkSecondary,
                                    fontSize = 16.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }

                // YouTube-style TV Control Strip (always shows Quality pill on videos!)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = BeamColors.Accent,
                            modifier = Modifier.size(26.dp)
                        )
                        Text(
                            text = if (entry.mediaType == CastMediaType.PHOTO) {
                                "OK: Slideshow · ◀▶ Prev/Next · Back: Exit"
                            } else {
                                "OK: Play · ◀▶ 10s"
                            },
                            color = BeamColors.InkSecondary,
                            fontSize = 16.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (entry.mediaType == CastMediaType.VIDEO) {
                        Spacer(Modifier.width(10.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(BeamColors.AccentSoft)
                                    .border(1.dp, BeamColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.Tune,
                                    contentDescription = null,
                                    tint = BeamColors.Accent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "▼ Quality",
                                    color = BeamColors.Accent,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(BeamColors.Surface2)
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "▲ $aspectLabel",
                                    color = BeamColors.InkPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
