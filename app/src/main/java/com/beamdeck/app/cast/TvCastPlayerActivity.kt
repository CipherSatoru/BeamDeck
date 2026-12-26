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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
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
    private var showQualityPicker by mutableStateOf(false)
    private var activeDriveVariants: List<DriveStreamVariant> = emptyList()
    private var activeDriveHeaders: Map<String, String> = emptyMap()
    private var activeDriveVariantId: String? = null
    private val failedDriveVariantIds = HashSet<String>()
    private val rebufferTimestamps = ArrayList<Long>()
    private var lastUserSeekMs: Long = 0L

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
        TvBridgeBus.updateState { it.copy(pendingCastLaunchSeq = 0L) }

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
                    positionMs = player.currentPosition.coerceAtLeast(0L)
                    bufferedPositionMs = player.bufferedPosition.coerceAtLeast(positionMs)
                    durationMs = player.duration.coerceAtLeast(0L)
                    isPlaying = player.isPlaying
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
                if (current?.mediaType == CastMediaType.VIDEO && availableQualities.size > 1) {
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
        selectedQuality = "Auto"
        availableQualities = listOf("Auto")
        activeDriveVariants = emptyList()
        activeDriveHeaders = emptyMap()
        activeDriveVariantId = null
        failedDriveVariantIds.clear()
        rebufferTimestamps.clear()
        lastUserSeekMs = 0L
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
                val res = withContext(Dispatchers.IO) { GoogleDriveResolver.resolve(entry.url) }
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
                            internetMode = true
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

        startExoPlayer(
            streamUrl = entry.url,
            mediaType = entry.mediaType,
            requestHeaders = emptyMap(),
            resumeMs = resumeMs,
            internetMode = isNetworkStream
        )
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
                releasePlayer()
                isBuffering = true
                startExoPlayer(
                    streamUrl = targetVariant.url,
                    mediaType = current.mediaType,
                    requestHeaders = activeDriveHeaders,
                    resumeMs = resumePos,
                    internetMode = true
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
                    internetMode = true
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
        internetMode: Boolean
    ) {
        val lowRam = isLowRamTv()
        val targetBufferBytes = when {
            lowRam -> 24 * 1024 * 1024
            internetMode -> 72 * 1024 * 1024
            else -> 64 * 1024 * 1024
        }

        // Deep YouTube-style lookahead buffering for internet/Drive links (eliminates micro-stutter loops!)
        val loadControl = if (internetMode) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 2_500, 5_000)
                .setTargetBufferBytes(targetBufferBytes)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(3_000, 20_000, 600, 1_200)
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

        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(httpFactory)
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
                        if (!selectedQuality.equals("Auto", ignoreCase = true)) {
                            selectedQuality = orig.label
                        }
                        val pos = player.currentPosition.coerceAtLeast(0L)
                        lifecycleScope.launch {
                            releasePlayer()
                            isBuffering = true
                            startExoPlayer(orig.url, mediaType, activeDriveHeaders, pos, internetMode = true)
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
        player.setMediaItem(MediaItem.fromUri(streamUrl))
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
        1 -> "Fill Screen"
        2 -> "Stretch 16:9"
        else -> "Original Fit"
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

        // 10-Foot D-Pad Focusable Quality Picker Overlay (540dp-safe scrollable + 5% vertical overscan)
        if (showQualityPicker && errorMessage == null) {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                runCatching { firstFocus.requestFocus() }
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
                        .width(420.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(BeamColors.Surface1)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(16.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Video Quality", color = BeamColors.InkPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    Text("Pick Auto for smooth playback or choose a fixed resolution.", color = BeamColors.InkSecondary, fontSize = 16.sp)
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(availableQualities.size) { idx ->
                            val q = availableQualities[idx]
                            val isSel = q.equals(selectedQuality, ignoreCase = true)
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
                                    Text(
                                        text = if (q == "Auto" && height > 0) "Auto (${height}p)" else q,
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
                    }
                    TvFocusableSurface(
                        onClick = onDismissQualityPicker,
                        defaultFill = BeamColors.Surface2,
                        contentPadding = 11.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Close", color = BeamColors.InkPrimary, fontSize = 16.sp)
                    }
                }
            }
        }

        // TV-remote focusable Error Recovery Overlay with auto-focus on Try Again
        if (errorMessage != null) {
            val retryFocus = remember { FocusRequester() }
            LaunchedEffect(errorMessage) {
                runCatching { retryFocus.requestFocus() }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(BeamColors.Canvas.copy(alpha = 0.92f)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .width(560.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(BeamColors.Surface1)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(16.dp))
                        .padding(32.dp),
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
                            Text("Close", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

        // Calm Cinema OSD (5% overscan safe padding: 48dp H / 28dp V) with YouTube-style buffered progress bar
        if (showOsd && !showQualityPicker && errorMessage == null && entry != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 48.dp, vertical = 28.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(BeamColors.Surface1.copy(alpha = 0.94f))
                    .border(1.dp, BeamColors.Surface3, RoundedCornerShape(16.dp))
                    .padding(24.dp),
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
                        if (entry.mediaType == CastMediaType.VIDEO) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(BeamColors.Surface2)
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = aspectLabel,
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
                        text = "Technical: ${width}×${height} · ${codec.ifBlank { "Hardware" }}" +
                            (if (bitrateKbps > 0) " · ${"%.1f".format(bitrateKbps / 1000.0)} Mbps" else "") +
                            " · Loaded +${aheadSec}s",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // YouTube-style Dual-Layer Buffered Progress Bar
                if (durationMs > 0L) {
                    val playedFraction = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    val bufferedFraction = (bufferedPositionMs.toFloat() / durationMs.toFloat()).coerceIn(playedFraction, 1f)
                    val aheadSec = ((bufferedPositionMs - positionMs).coerceAtLeast(0L) / 1000L)
                    val trackBaseColor = BeamColors.Surface3
                    val trackLoadedColor = BeamColors.InkSecondary.copy(alpha = 0.58f)
                    val trackPlayedColor = BeamColors.Accent

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(16.dp)
                    ) {
                        val barH = 7.dp.toPx()
                        val barTop = (size.height - barH) / 2f
                        val radius = CornerRadius(barH / 2f, barH / 2f)

                        // 1. Base Track
                        drawRoundRect(
                            color = trackBaseColor,
                            topLeft = Offset(0f, barTop),
                            size = Size(size.width, barH),
                            cornerRadius = radius
                        )
                        // 2. Loaded / Buffered Segment (YouTube light-grey bar)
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
                        // 4. Playhead Dot
                        val knobX = (size.width * playedFraction).coerceIn(7.dp.toPx(), size.width - 7.dp.toPx())
                        drawCircle(
                            color = trackPlayedColor,
                            radius = 7.dp.toPx(),
                            center = Offset(knobX, size.height / 2f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(formatTime(positionMs), color = BeamColors.InkSecondary, fontSize = 16.sp, fontFamily = FontFamily.Monospace)
                        if (isNetworkStream && aheadSec > 0L) {
                            Text(
                                text = "Loaded +${aheadSec}s",
                                color = BeamColors.InkMuted,
                                fontSize = 16.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Text(formatTime(durationMs), color = BeamColors.InkSecondary, fontSize = 16.sp, fontFamily = FontFamily.Monospace)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = BeamColors.Accent,
                        modifier = Modifier.size(26.dp)
                    )
                    Text(
                        text = when {
                            entry.mediaType == CastMediaType.PHOTO ->
                                "OK: Slideshow · Left/Right: Previous/Next · Back: Hide/Exit"
                            availableQualities.size > 1 ->
                                "OK: Play/Pause · Left/Right: Seek · Up: Aspect · Down: Quality · Back: Hide"
                            else ->
                                "OK: Play/Pause · Left/Right: Seek 10s · Up: Aspect · Menu: Details · Back: Hide"
                        },
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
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
